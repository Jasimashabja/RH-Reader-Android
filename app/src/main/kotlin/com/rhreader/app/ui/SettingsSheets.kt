package com.rhreader.app.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.rhreader.app.R
import com.rhreader.app.data.AppBuildInfo
import com.rhreader.app.data.CacheStorageHelper
import com.rhreader.app.data.DeviceDocument
import com.rhreader.app.data.DeviceDocumentScanner
import com.rhreader.app.data.DocumentAccessHelper
import com.rhreader.app.data.LibraryDbStats
import com.rhreader.app.pdf.NativeDarkMode
import com.rhreader.app.pdf.PdfDocumentController
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Editorial Matte modal bottom sheet host for Settings, File Details, Linked Folders,
 * Engine Diagnostics, Supported Formats, Privacy & License, and Unsupported Files.
 */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
internal class SettingsSheetOverlay(
  context: Context,
  private val onDismissed: () -> Unit,
) : FrameLayout(context) {

  private data class SheetPalette(
    val primaryText: Int,
    val secondaryText: Int,
    val mutedText: Int,
    val insetBg: Int,
    val badgeBg: Int,
    val borderCol: Int,
    val dividerCol: Int,
    val cancelBg: Int,
    val garnet: Int,
    val ripple: Int,
    val stroke1: Int,
  )

  private val sheet: LinearLayout
  private val handleView: View
  private val contentHost: LinearLayout
  private var isDismissing = false
  private var leftInsetPx = 0
  private var topInsetPx = 0
  private var rightInsetPx = 0
  private var bottomInsetPx = 0
  private var dragStartRawY = 0f
  private var dragOffsetY = 0f

  init {
    setBackgroundColor(0x47000000)
    isClickable = true
    visibility = GONE
    setOnClickListener { dismissOverlay() }

    sheet = LinearLayout(context).apply {
      orientation = LinearLayout.VERTICAL
      setPadding(context.dp(18f), context.dp(10f), context.dp(18f), context.dp(18f))
      isClickable = true
    }

    handleView = View(context)
    val handleWrap = FrameLayout(context).apply {
      setPadding(0, context.dp(4f), 0, context.dp(10f))
      addView(handleView, LayoutParams(context.dp(36f), context.dp(4f), Gravity.CENTER))
      setOnTouchListener { _, ev ->
        if (isDismissing) return@setOnTouchListener false
        when (ev.actionMasked) {
          MotionEvent.ACTION_DOWN -> {
            sheet.animate().cancel()
            this@SettingsSheetOverlay.animate().cancel()
            dragStartRawY = ev.rawY
            dragOffsetY = sheet.translationY
            true
          }
          MotionEvent.ACTION_MOVE -> {
            val dy = (ev.rawY - dragStartRawY).coerceAtLeast(0f)
            sheet.translationY = dragOffsetY + dy
            val frac = (sheet.translationY / context.dpF(180f)).coerceIn(0f, 1f)
            this@SettingsSheetOverlay.alpha = 1f - frac * 0.65f
            true
          }
          MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
            if (sheet.translationY > context.dpF(54f)) {
              dismissOverlay()
            } else {
              sheet.animate().translationY(0f).setDuration(180L).setInterpolator(SnappyOutInterpolator).start()
              this@SettingsSheetOverlay.animate().alpha(1f).setDuration(150L).setInterpolator(SnappyOutInterpolator).start()
            }
            true
          }
          else -> false
        }
      }
    }
    sheet.addView(handleWrap, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

    contentHost = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    val contentScroll = ScrollView(context).apply {
      isVerticalScrollBarEnabled = false
      overScrollMode = OVER_SCROLL_IF_CONTENT_SCROLLS
      addView(contentHost, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }
    sheet.addView(contentScroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

    addView(sheet, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))
    updateOuterPadding()
  }

  fun setInsets(bottomPx: Int, leftPx: Int = leftInsetPx, rightPx: Int = rightInsetPx, topPx: Int = topInsetPx) {
    if (bottomInsetPx != bottomPx || leftInsetPx != leftPx || rightInsetPx != rightPx || topInsetPx != topPx) {
      bottomInsetPx = bottomPx
      leftInsetPx = leftPx
      rightInsetPx = rightPx
      topInsetPx = topPx
      updateOuterPadding()
    }
  }

  private fun updateOuterPadding() {
    val h = context.dp(14f)
    setPadding(leftInsetPx + h, topInsetPx + h, rightInsetPx + h, bottomInsetPx + h)
  }

  override fun onDetachedFromWindow() {
    super.onDetachedFromWindow()
    animate().cancel()
    sheet.animate().cancel()
    isDismissing = false
  }

  fun isShowing(): Boolean = visibility == VISIBLE && !isDismissing

  fun dismissOverlay() {
    if (visibility != VISIBLE || isDismissing) return
    isDismissing = true
    animate().cancel()
    sheet.animate().cancel()
    val exitY = maxOf(sheet.translationY + context.dpF(34f), context.dpF(34f))
    animate()
      .alpha(0f)
      .setDuration(140L)
      .setInterpolator(SnappyOutInterpolator)
      .withEndAction {
        if (isDismissing) {
          isDismissing = false
          visibility = GONE
          alpha = 1f
          sheet.translationY = 0f
          contentHost.removeAllViews()
        }
      }
      .start()
    sheet.animate()
      .translationY(exitY)
      .setDuration(150L)
      .setInterpolator(SnappyOutInterpolator)
      .withEndAction(null)
      .start()
    onDismissed()
  }

  private fun paletteFor(dark: Boolean): SheetPalette =
    SheetPalette(
      primaryText = if (dark) 0xFFF4EFE8.toInt() else 0xFF1A1816.toInt(),
      secondaryText = if (dark) 0xFFB0A79D.toInt() else 0xFF5C5650.toInt(),
      mutedText = if (dark) 0xFF81786F.toInt() else 0xFF837C75.toInt(),
      insetBg = if (dark) 0xFF141210.toInt() else 0xFFF5F2ED.toInt(),
      badgeBg = if (dark) 0xFF25221F.toInt() else 0xFFF0ECE5.toInt(),
      borderCol = if (dark) 0xFF2B2825.toInt() else 0xFFE6E1D9.toInt(),
      dividerCol = if (dark) 0xFF25221F.toInt() else 0xFFE9E4DC.toInt(),
      cancelBg = if (dark) 0xFF24211E.toInt() else 0xFFF3EFEA.toInt(),
      garnet = if (dark) 0xFF9C203B.toInt() else 0xFF6D1226.toInt(),
      ripple = if (dark) 0x22F2E7D8 else 0x146D1226,
      stroke1 = context.dp(1f).coerceAtLeast(1),
    )

  private fun prepareSheet(dark: Boolean): SheetPalette {
    val p = paletteFor(dark)
    val fill = if (dark) 0xFF1B1917.toInt() else 0xFFFFFFFF.toInt()
    val border = if (dark) 0x22F2E7D8 else 0x1C3B342E
    val shadow = if (dark) 0x80000000.toInt() else 0x22000000
    sheet.background = roundRect(fill, context.dpF(18f), border, p.stroke1)
    sheet.setTintedElevation(6f, shadow)
    handleView.background = roundRect(if (dark) 0x34F2E7D8 else 0x263B342E, context.dpF(2f))
    contentHost.removeAllViews()
    return p
  }

  private fun animateIn() {
    isDismissing = false
    animate().cancel()
    sheet.animate().cancel()
    alpha = 0f
    sheet.translationY = context.dpF(34f)
    visibility = VISIBLE
    animate().alpha(1f).setDuration(165L).setInterpolator(SnappyOutInterpolator).withEndAction(null).start()
    sheet.animate().translationY(0f).setDuration(210L).setInterpolator(SnappyOutInterpolator).withEndAction(null).start()
  }

  private fun buildCloseIconBtn(p: SheetPalette): FrameLayout =
    FrameLayout(context).apply {
      background = withRipple(roundRect(Color.TRANSPARENT, context.dpF(16f)), p.ripple)
      isClickable = true
      contentDescription = "Close"
      setOnClickListener {
        triggerHaptic(HapticFeedbackConstants.CLOCK_TICK)
        dismissOverlay()
      }
      addView(VectorIconView(context, IconKind.CLOSE, p.mutedText), LayoutParams(context.dp(16f), context.dp(16f), Gravity.CENTER))
    }

  private fun addSheetHeader(
    p: SheetPalette,
    title: String,
    subtitle: String,
    leading: View? = null,
    leadingSizeDp: Float = 40f,
    subtitleEllipsize: TextUtils.TruncateAt = TextUtils.TruncateAt.END,
    showCloseX: Boolean = true,
  ) {
    val row = LinearLayout(context).apply {
      orientation = LinearLayout.HORIZONTAL
      gravity = Gravity.CENTER_VERTICAL
    }
    if (leading != null) {
      val sz = context.dp(leadingSizeDp)
      row.addView(leading, LinearLayout.LayoutParams(sz, sz))
    }
    val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    col.addView(
      TextView(context).apply {
        text = title
        setTextColor(p.primaryText)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 16.5f)
        typeface = TypefaceMediumBold
        letterSpacing = -0.015f
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
      },
    )
    col.addView(
      TextView(context).apply {
        text = subtitle
        setTextColor(p.secondaryText)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.2f)
        fontFeatureSettings = "tnum"
        maxLines = 1
        ellipsize = subtitleEllipsize
      },
      LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
        topMargin = context.dp(2f)
      },
    )
    row.addView(
      col,
      LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
        if (leading != null) marginStart = context.dp(12f)
        if (showCloseX) marginEnd = context.dp(6f)
      },
    )
    if (showCloseX) {
      row.addView(buildCloseIconBtn(p), LinearLayout.LayoutParams(context.dp(32f), context.dp(32f)))
    }
    contentHost.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
  }

  private fun buildSheetButton(
    label: String,
    primary: Boolean,
    p: SheetPalette,
    onClick: () -> Unit,
  ): TextView =
    TextView(context).apply {
      text = label
      setTextColor(if (primary) Color.WHITE else p.primaryText)
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
      typeface = if (primary) TypefaceMediumBold else TypefaceMedium
      gravity = Gravity.CENTER
      setPadding(context.dp(16f), context.dp(11f), context.dp(16f), context.dp(11f))
      background = withRipple(
        if (primary) roundRect(p.garnet, context.dpF(10f)) else roundRect(p.cancelBg, context.dpF(10f), p.borderCol, p.stroke1),
        if (primary) 0x2CFFFFFF else p.ripple,
      )
      isClickable = true
      attachPressScale(0.96f)
      setOnClickListener {
        if (isDismissing) return@setOnClickListener
        triggerHaptic(HapticFeedbackConstants.CLOCK_TICK)
        onClick()
      }
    }

  private fun addActionRow(
    p: SheetPalette,
    secondaryLabel: String,
    primaryLabel: String? = null,
    topMarginDp: Float = 15f,
    onSecondary: () -> Unit = { dismissOverlay() },
    onPrimary: (() -> Unit)? = null,
  ) {
    if (primaryLabel == null || onPrimary == null) {
      val single = buildSheetButton(secondaryLabel, primary = false, p = p, onClick = onSecondary).apply {
        typeface = TypefaceMediumBold
      }
      contentHost.addView(
        single,
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
          topMargin = context.dp(topMarginDp)
        },
      )
      return
    }
    val row = LinearLayout(context).apply {
      orientation = LinearLayout.HORIZONTAL
      gravity = Gravity.CENTER_VERTICAL
      addView(buildSheetButton(secondaryLabel, primary = false, p = p, onClick = onSecondary), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
      addView(
        buildSheetButton(primaryLabel, primary = true, p = p, onClick = onPrimary),
        LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
          marginStart = context.dp(10f)
        },
      )
    }
    contentHost.addView(
      row,
      LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
        topMargin = context.dp(topMarginDp)
      },
    )
  }

  private fun addKeyValueCard(
    p: SheetPalette,
    sectionHeader: String?,
    rows: List<Pair<String, String>>,
    topMarginDp: Float,
    topAlign: Boolean = false,
  ) {
    val box = LinearLayout(context).apply {
      orientation = LinearLayout.VERTICAL
      background = roundRect(p.insetBg, context.dpF(10f), p.borderCol, p.stroke1)
      setPadding(context.dp(13f), context.dp(if (sectionHeader != null) 10f else 4f), context.dp(13f), context.dp(4f))
    }
    if (sectionHeader != null) {
      box.addView(
        TextView(context).apply {
          text = sectionHeader
          setTextColor(p.mutedText)
          setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
          typeface = TypefaceMediumBold
          letterSpacing = 0.06f
        },
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
          bottomMargin = context.dp(3f)
        },
      )
    }
    val dividerH = context.dp(0.8f).coerceAtLeast(1)
    for ((idx, pair) in rows.withIndex()) {
      if (idx > 0) {
        box.addView(View(context).apply { setBackgroundColor(p.dividerCol) }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dividerH))
      }
      val r = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = if (topAlign) Gravity.TOP else Gravity.CENTER_VERTICAL
        setPadding(0, context.dp(8f), 0, context.dp(8f))
        addView(
          TextView(context).apply {
            text = pair.first
            setTextColor(p.mutedText)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = TypefaceMedium
          },
          LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT),
        )
        addView(
          TextView(context).apply {
            text = pair.second
            setTextColor(p.primaryText)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.1f)
            typeface = TypefaceMedium
            fontFeatureSettings = "tnum"
            gravity = Gravity.END
          },
          LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = context.dp(12f)
          },
        )
      }
      box.addView(r, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
    }
    contentHost.addView(
      box,
      LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
        topMargin = context.dp(topMarginDp)
      },
    )
  }

  fun showClearHistoryDialog(
    dark: Boolean,
    stats: LibraryDbStats,
    onConfirmClear: (includeStarred: Boolean) -> Unit,
  ) {
    val p = prepareSheet(dark)
    var includeStarred = false

    addSheetHeader(
      p = p,
      title = "Clear Reading History",
      subtitle = "Starred files and bookmarks are kept unless selected.",
      showCloseX = false,
    )

    contentHost.addView(
      buildCheckRow(
        label = "Recent history & reading positions (${stats.unpinnedCount})",
        checked = true,
        locked = true,
        p = p,
        onToggle = {},
      ),
      LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
        topMargin = context.dp(14f)
      },
    )

    val starredLabel = if (stats.bookmarkCount > 0) {
      "Also remove starred files & bookmarks (${stats.starredCount} starred, ${stats.bookmarkCount} bookmarks)"
    } else {
      "Also remove starred files & bookmarks (${stats.starredCount})"
    }
    contentHost.addView(
      buildCheckRow(
        label = starredLabel,
        checked = false,
        locked = false,
        p = p,
        onToggle = { next -> includeStarred = next },
      ),
      LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
        topMargin = context.dp(8f)
      },
    )

    addActionRow(
      p = p,
      secondaryLabel = "Cancel",
      primaryLabel = "Clear",
      topMarginDp = 16f,
      onPrimary = {
        val shouldIncludeStarred = includeStarred
        dismissOverlay()
        onConfirmClear(shouldIncludeStarred)
      },
    )
    animateIn()
  }

  private fun buildCheckRow(
    label: String,
    checked: Boolean,
    locked: Boolean,
    p: SheetPalette,
    onToggle: (Boolean) -> Unit,
  ): LinearLayout {
    var state = checked
    val box = FrameLayout(context)
    val checkIcon = VectorIconView(context, IconKind.CHECK, Color.WHITE)
    box.addView(checkIcon, LayoutParams(context.dp(13f), context.dp(13f), Gravity.CENTER))

    fun renderBox() {
      box.background = roundRect(
        if (state) p.garnet else Color.TRANSPARENT,
        context.dpF(6f),
        if (state) p.garnet else p.borderCol,
        p.stroke1,
      )
      checkIcon.visibility = if (state) VISIBLE else INVISIBLE
    }
    renderBox()

    val row = LinearLayout(context).apply {
      orientation = LinearLayout.HORIZONTAL
      gravity = Gravity.CENTER_VERTICAL
      setPadding(context.dp(12f), context.dp(11f), context.dp(12f), context.dp(11f))
      background = withRipple(roundRect(p.insetBg, context.dpF(10f), p.borderCol, p.stroke1), p.ripple)
      alpha = if (locked) 0.72f else 1f
      isClickable = !locked
      addView(box, LinearLayout.LayoutParams(context.dp(20f), context.dp(20f)))
      addView(
        TextView(context).apply {
          text = label
          setTextColor(p.primaryText)
          setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.2f)
          typeface = TypefaceMedium
        },
        LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
          marginStart = context.dp(12f)
        },
      )
    }
    if (!locked) {
      row.setOnClickListener {
        row.triggerHaptic(HapticFeedbackConstants.CLOCK_TICK)
        state = !state
        renderBox()
        onToggle(state)
      }
    }
    return row
  }

  private fun resolveApkSignatureSummary(): String {
    val certBytes = runCatching {
      val pm = context.packageManager
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        val info = pm.getPackageInfo(
          context.packageName,
          PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong()),
        )
        val si = info.signingInfo
        val signers = if (si != null && si.hasMultipleSigners()) si.apkContentsSigners else si?.signingCertificateHistory ?: si?.apkContentsSigners
        signers?.firstOrNull()?.toByteArray()
      } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        @Suppress("DEPRECATION")
        val info = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        val si = info.signingInfo
        val signers = if (si != null && si.hasMultipleSigners()) si.apkContentsSigners else si?.signingCertificateHistory ?: si?.apkContentsSigners
        signers?.firstOrNull()?.toByteArray()
      } else {
        @Suppress("DEPRECATION")
        val info = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES)
        @Suppress("DEPRECATION")
        info.signatures?.firstOrNull()?.toByteArray()
      }
    }.getOrNull() ?: return "Unverified"
    val digest = runCatching { MessageDigest.getInstance("SHA-256").digest(certBytes) }.getOrNull() ?: return "Signed"
    return AppBuildInfo.formatShortCertFingerprint(digest)
  }

  fun showEngineInfoSheet(
    dark: Boolean,
    stats: LibraryDbStats,
    activePdfCacheBytes: Int,
    coverAndTempBytes: Long,
    onCopied: () -> Unit,
  ) {
    val p = prepareSheet(dark)
    val primaryAbi = Build.SUPPORTED_ABIS.firstOrNull() ?: "unknown"
    val kernelText = if (NativeDarkMode.isAvailable) "rh_darkmode.c (C11 NEON)" else "Kotlin Fallback"
    val osText = "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})"
    val lruCeilingBytes = PdfDocumentController.computeCacheBytes().toLong()
    val lruSummary = "${CacheStorageHelper.formatByteSize(activePdfCacheBytes.toLong())} / ${CacheStorageHelper.formatByteSize(lruCeilingBytes)}"
    val coverCacheSummary = CacheStorageHelper.formatByteSize(coverAndTempBytes)
    val sqliteSummary = "WAL v${stats.schemaVersion} · ${stats.recentCount} recents · ${stats.starredCount} starred · ${stats.bookmarkCount} bookmarks"

    val logoView = ImageView(context).apply {
      setImageResource(R.drawable.rh_logo)
      scaleType = ImageView.ScaleType.CENTER_CROP
      contentDescription = AppBuildInfo.APP_NAME
      clipRoundRect(context.dpF(10f))
    }
    addSheetHeader(
      p = p,
      title = "Engine & Diagnostics",
      subtitle = "${AppBuildInfo.APP_NAME} ${AppBuildInfo.versionBuildDisplay} · ${AppBuildInfo.CREATOR}",
      leading = logoView,
    )

    val runtimeRows = listOf(
      "Kernel" to kernelText,
      "ABI & Alignment" to "$primaryAbi · 16 KB ELF W^X",
      "APK Signature" to resolveApkSignatureSummary(),
      "Android OS" to osText,
      "Haptics" to if (AppHaptics.enabled) "Enabled" else "Off",
    )
    val storageRows = listOf(
      "PDF LRU Memory" to lruSummary,
      "Temp Cache" to coverCacheSummary,
      "SQLite Library" to sqliteSummary,
    )
    addKeyValueCard(p, "RUNTIME", runtimeRows, topMarginDp = 14f)
    addKeyValueCard(p, "STORAGE & MEMORY", storageRows, topMarginDp = 10f)

    val plainReport = AppBuildInfo.formatDiagnosticReport(
      listOf("Creator" to AppBuildInfo.CREATOR, "Version & Build" to AppBuildInfo.versionBuildDisplay) + runtimeRows + storageRows,
    )
    addActionRow(
      p = p,
      secondaryLabel = "Close",
      primaryLabel = "Copy Report",
      onPrimary = {
        context.copyToClipboard("RH-Reader Diagnostics", plainReport)
        dismissOverlay()
        onCopied()
      },
    )
    animateIn()
  }

  fun showSupportedFormatsSheet(dark: Boolean) {
    val p = prepareSheet(dark)
    val iconTheme = if (dark) FolderSurfaceTheme.DARK else FolderSurfaceTheme.PAPER
    addSheetHeader(
      p = p,
      title = "Supported Formats",
      subtitle = "${DocumentAccessHelper.SUPPORTED_EXTENSIONS.size} formats rendered 100% offline",
    )

    val specs = listOf(
      Triple(FolderCategory.PDF, "PDF", "Native PdfRenderer · C11 Dark & Paper"),
      Triple(FolderCategory.WORD, "DOCX · DOC · RTF", "Native OOXML, OLE2 & Rich Text"),
      Triple(FolderCategory.PRESENTATIONS, "PPTX · PPSX · PPT · ODP · OTP · PPSM · POTX · PPTM · PPS", "Slide decks & Shows with Single-Slide Focus"),
      Triple(FolderCategory.SPREADSHEETS, "XLSX · XLSM · XLS · CSV · TSV", "Multi-sheet tables & number formats"),
      Triple(FolderCategory.NOTES, "MD · MARKDOWN · TXT · LOG", "Markdown, syntax code & plain text"),
    )

    val listBox = LinearLayout(context).apply {
      orientation = LinearLayout.VERTICAL
      background = roundRect(p.insetBg, context.dpF(12f), p.borderCol, p.stroke1)
      setPadding(context.dp(13f), context.dp(4f), context.dp(13f), context.dp(4f))
    }
    val dividerH = context.dp(0.8f).coerceAtLeast(1)
    for ((idx, item) in specs.withIndex()) {
      val (category, extsLabel, engineNote) = item
      if (idx > 0) {
        listBox.addView(
          View(context).apply { setBackgroundColor(p.dividerCol) },
          LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dividerH).apply {
            marginStart = context.dp(44f)
          },
        )
      }
      val row = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, context.dp(10f), 0, context.dp(10f))
        addView(FolderCategoryIconView(context, category, iconTheme, compact = true), LinearLayout.LayoutParams(context.dp(32f), context.dp(32f)))
        val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        col.addView(
          TextView(context).apply {
            text = category.displayName
            setTextColor(p.primaryText)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.4f)
            typeface = TypefaceMediumBold
          },
        )
        col.addView(
          TextView(context).apply {
            text = extsLabel
            setTextColor(p.secondaryText)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.4f)
            typeface = TypefaceMedium
            letterSpacing = 0.02f
          },
          LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = context.dp(2f)
          },
        )
        col.addView(
          TextView(context).apply {
            text = engineNote
            setTextColor(p.mutedText)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.2f)
          },
          LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = context.dp(1.5f)
          },
        )
        addView(col, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = context.dp(12f) })
      }
      listBox.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
    }
    contentHost.addView(
      listBox,
      LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
        topMargin = context.dp(14f)
      },
    )
    addActionRow(p = p, secondaryLabel = "Done", topMarginDp = 14f)
    animateIn()
  }

  fun showPrivacyAndLicenseSheet(dark: Boolean) {
    val p = prepareSheet(dark)
    addSheetHeader(
      p = p,
      title = "Privacy & License",
      subtitle = "${AppBuildInfo.APP_NAME} ${AppBuildInfo.versionDisplay} · Copyright \u00A9 ${AppBuildInfo.COPYRIGHT_YEAR} ${AppBuildInfo.CREATOR}",
    )

    val privacyBox = LinearLayout(context).apply {
      orientation = LinearLayout.VERTICAL
      background = roundRect(p.insetBg, context.dpF(10f), p.borderCol, p.stroke1)
      setPadding(context.dp(13f), context.dp(10f), context.dp(13f), context.dp(6f))
      addView(
        TextView(context).apply {
          text = "OFFLINE PRIVACY"
          setTextColor(p.mutedText)
          setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
          typeface = TypefaceMediumBold
          letterSpacing = 0.06f
        },
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
          bottomMargin = context.dp(4f)
        },
      )
    }
    val privacyPoints = listOf(
      "Zero network access" to "No INTERNET permission. Your documents never leave this device.",
      "Local SQLite only" to "Reading progress, stars, and bookmarks stay stored locally.",
      "Zero third-party SDKs" to "Built strictly on Android OS APIs, Kotlin, and a local C11 kernel.",
    )
    val dividerH = context.dp(0.8f).coerceAtLeast(1)
    for ((idx, pt) in privacyPoints.withIndex()) {
      if (idx > 0) {
        privacyBox.addView(View(context).apply { setBackgroundColor(p.dividerCol) }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dividerH))
      }
      val rowCol = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(0, context.dp(7.5f), 0, context.dp(7.5f))
        addView(
          TextView(context).apply {
            text = pt.first
            setTextColor(p.primaryText)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.6f)
            typeface = TypefaceMediumBold
          },
        )
        addView(
          TextView(context).apply {
            text = pt.second
            setTextColor(p.secondaryText)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.8f)
            setLineSpacing(context.dpF(2.5f), 1f)
          },
          LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = context.dp(2f)
          },
        )
      }
      privacyBox.addView(rowCol, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
    }
    contentHost.addView(
      privacyBox,
      LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
        topMargin = context.dp(14f)
      },
    )

    val licenseBox = LinearLayout(context).apply {
      orientation = LinearLayout.VERTICAL
      background = roundRect(p.insetBg, context.dpF(10f), p.borderCol, p.stroke1)
      setPadding(context.dp(13f), context.dp(10f), context.dp(13f), context.dp(11f))
      addView(
        TextView(context).apply {
          text = AppBuildInfo.LICENSE_NAME.uppercase(Locale.ROOT)
          setTextColor(p.mutedText)
          setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
          typeface = TypefaceMediumBold
          letterSpacing = 0.06f
        },
      )
      addView(
        TextView(context).apply {
          text = "Permission is hereby granted, free of charge, to use, copy, modify, merge, publish, and distribute this software subject to the MIT License. Provided \"as is\", without warranty of any kind."
          setTextColor(p.secondaryText)
          setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.8f)
          setLineSpacing(context.dpF(3f), 1f)
        },
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
          topMargin = context.dp(5f)
        },
      )
    }
    contentHost.addView(
      licenseBox,
      LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
        topMargin = context.dp(10f)
      },
    )
    addActionRow(p = p, secondaryLabel = "Done", topMarginDp = 14f)
    animateIn()
  }

  fun showFileDetailsSheet(
    dark: Boolean,
    doc: DeviceDocument,
    onCopied: () -> Unit,
  ) {
    val p = prepareSheet(dark)
    addSheetHeader(
      p = p,
      title = "File Details",
      subtitle = doc.displayName,
      subtitleEllipsize = TextUtils.TruncateAt.MIDDLE,
    )

    val dateStr = if (doc.lastModifiedMs > 0L) {
      SimpleDateFormat("MMM d, yyyy · HH:mm", Locale.getDefault()).format(Date(doc.lastModifiedMs))
    } else {
      "Unknown"
    }
    val displayPath = if (doc.uriKey.startsWith("file://")) {
      runCatching { Uri.parse(doc.uriKey).path }.getOrNull()
        ?.takeIf { it.isNotBlank() }
        ?: runCatching { Uri.decode(doc.uriKey.removePrefix("file://")) }.getOrDefault(doc.folderPath)
    } else {
      doc.folderPath.ifBlank { doc.folderName }
    }
    addKeyValueCard(
      p = p,
      sectionHeader = null,
      rows = listOf(
        "Format" to doc.extension.uppercase(Locale.ROOT),
        "Folder" to doc.folderName,
        "Size" to CacheStorageHelper.formatByteSize(doc.sizeBytes),
        "Modified" to dateStr,
        "Location" to displayPath,
      ),
      topMarginDp = 13f,
      topAlign = true,
    )

    addActionRow(
      p = p,
      secondaryLabel = "Close",
      primaryLabel = "Copy Path",
      onPrimary = {
        context.copyToClipboard("File Path", displayPath)
        dismissOverlay()
        onCopied()
      },
    )
    animateIn()
  }

  fun showLinkedFoldersSheet(
    dark: Boolean,
    linkedUris: List<String>,
    onAddFolder: () -> Unit,
    onUnlinkFolder: (String) -> Unit,
  ) {
    val p = prepareSheet(dark)
    addSheetHeader(
      p = p,
      title = "Linked Folders",
      subtitle = "Extra folders included when scanning Files.",
    )

    if (linkedUris.isEmpty()) {
      contentHost.addView(
        TextView(context).apply {
          text = "No extra folders linked yet."
          setTextColor(p.mutedText)
          setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
          setPadding(0, context.dp(14f), 0, context.dp(6f))
        },
      )
    } else {
      val listBox = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        background = roundRect(p.insetBg, context.dpF(10f), p.borderCol, p.stroke1)
        setPadding(context.dp(13f), context.dp(2f), context.dp(10f), context.dp(2f))
      }
      val dividerH = context.dp(0.8f).coerceAtLeast(1)
      for ((idx, rawUri) in linkedUris.withIndex()) {
        if (idx > 0) {
          listBox.addView(View(context).apply { setBackgroundColor(p.dividerCol) }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dividerH))
        }
        val decoded = runCatching { Uri.decode(rawUri) }.getOrDefault(rawUri)
        val folderName = DeviceDocumentScanner.friendlySafFolderName(decoded.substringAfterLast("/tree/", decoded))
        val row = LinearLayout(context).apply {
          orientation = LinearLayout.HORIZONTAL
          gravity = Gravity.CENTER_VERTICAL
          setPadding(0, context.dp(9f), 0, context.dp(9f))
          addView(VectorIconView(context, IconKind.FOLDER_OPEN, p.secondaryText), LinearLayout.LayoutParams(context.dp(18f), context.dp(18f)))
          addView(
            TextView(context).apply {
              text = folderName
              setTextColor(p.primaryText)
              setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.6f)
              typeface = TypefaceMedium
              maxLines = 1
              ellipsize = TextUtils.TruncateAt.END
            },
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
              marginStart = context.dp(10f)
              marginEnd = context.dp(10f)
            },
          )
          addView(
            TextView(context).apply {
              text = "Remove"
              setTextColor(p.garnet)
              setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.2f)
              typeface = TypefaceMediumBold
              setPadding(context.dp(12f), context.dp(6f), context.dp(12f), context.dp(6f))
              background = withRipple(roundRect(p.cancelBg, context.dpF(9f), p.borderCol, p.stroke1), p.ripple)
              isClickable = true
              attachPressScale(0.95f)
              setOnClickListener {
                if (isDismissing) return@setOnClickListener
                triggerHaptic(HapticFeedbackConstants.CLOCK_TICK)
                dismissOverlay()
                onUnlinkFolder(rawUri)
              }
            },
          )
        }
        listBox.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
      }
      contentHost.addView(
        listBox,
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
          topMargin = context.dp(13f)
        },
      )
    }

    addActionRow(
      p = p,
      secondaryLabel = "Close",
      primaryLabel = "Add Folder",
      onPrimary = {
        dismissOverlay()
        onAddFolder()
      },
    )
    animateIn()
  }

  fun showUnsupportedFileSheet(
    dark: Boolean,
    displayName: String,
    extension: String,
    mimeType: String? = null,
    sizeBytes: Long = -1L,
    onOpenWithOtherApp: (() -> Unit)? = null,
    onChooseAnother: () -> Unit,
  ) {
    val p = prepareSheet(dark)
    val cleanExt = extension.trim().removePrefix(".").lowercase(Locale.ROOT)
    val badgeLabel = cleanExt.uppercase(Locale.ROOT).take(4)
    val copy = DocumentAccessHelper.describeUnsupportedFile(
      extension = cleanExt,
      mimeType = mimeType,
      canOpenExternally = onOpenWithOtherApp != null,
    )

    val badgeBox = FrameLayout(context).apply {
      background = roundRect(p.badgeBg, context.dpF(11f), p.borderCol, p.stroke1)
      if (badgeLabel.isNotEmpty()) {
        addView(
          TextView(context).apply {
            text = badgeLabel
            setTextColor(p.secondaryText)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (badgeLabel.length >= 4) 10.4f else 11.6f)
            typeface = TypefaceMediumBold
            letterSpacing = 0.04f
            gravity = Gravity.CENTER
            maxLines = 1
          },
          LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER),
        )
      } else {
        addView(VectorIconView(context, IconKind.FILE_OFF, p.secondaryText), LayoutParams(context.dp(20f), context.dp(20f), Gravity.CENTER))
      }
    }
    val metaLine = buildString {
      append(displayName.ifBlank { "Selected file" })
      if (sizeBytes > 0L) append("  ·  ").append(CacheStorageHelper.formatByteSize(sizeBytes))
    }
    addSheetHeader(
      p = p,
      title = copy.title,
      subtitle = metaLine,
      leading = badgeBox,
      leadingSizeDp = 44f,
      subtitleEllipsize = TextUtils.TruncateAt.MIDDLE,
    )

    contentHost.addView(
      TextView(context).apply {
        text = copy.body
        setTextColor(p.secondaryText)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.8f)
        setLineSpacing(context.dpF(3f), 1f)
      },
      LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
        topMargin = context.dp(12f)
      },
    )

    val specBox = LinearLayout(context).apply {
      orientation = LinearLayout.VERTICAL
      background = roundRect(p.insetBg, context.dpF(10f), p.borderCol, p.stroke1)
      setPadding(context.dp(13f), context.dp(10f), context.dp(13f), context.dp(10f))
      addView(
        TextView(context).apply {
          text = "SUPPORTED FORMATS"
          setTextColor(p.mutedText)
          setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
          typeface = TypefaceMediumBold
          letterSpacing = 0.06f
        },
      )
      addView(
        TextView(context).apply {
          text = "PDF · DOCX · DOC · RTF · PPTX · PPSX · PPT · ODP\nXLSX · XLS · CSV · TSV · MD · TXT · LOG"
          setTextColor(p.primaryText)
          setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.8f)
          typeface = TypefaceMedium
          letterSpacing = 0.015f
          setLineSpacing(context.dpF(4f), 1f)
        },
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
          topMargin = context.dp(5f)
        },
      )
    }
    contentHost.addView(
      specBox,
      LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
        topMargin = context.dp(13f)
      },
    )

    addActionRow(
      p = p,
      secondaryLabel = if (onOpenWithOtherApp != null) "Open With" else "Close",
      primaryLabel = "Choose File",
      topMarginDp = 16f,
      onSecondary = {
        dismissOverlay()
        onOpenWithOtherApp?.invoke()
      },
      onPrimary = {
        dismissOverlay()
        onChooseAnother()
      },
    )
    animateIn()
  }
}
