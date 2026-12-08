package com.rhreader.app.ui

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.os.Build
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.rhreader.app.data.CacheStorageHelper
import com.rhreader.app.data.DeviceDocument
import com.rhreader.app.data.DeviceDocumentScanner
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import com.rhreader.app.data.LibraryDbStats
import com.rhreader.app.pdf.NativeDarkMode
import com.rhreader.app.pdf.PdfDocumentController

/**
 * Frosted-glass modal bottom sheet overlay matching JumpToPageOverlayView:
 * - Physical swipe-down-to-dismiss handle + scrim tap dismiss + Back-gesture dismiss.
 * - Hosts both the Clear Reading History confirmation dialog and the read-only Engine Info sheet.
 */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
internal class SettingsSheetOverlay(
  context: Context,
  private val onDismissed: () -> Unit,
) : FrameLayout(context) {

  private val sheet: LinearLayout
  private val handleView: View
  private val contentHost: LinearLayout
  private var isDismissing = false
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

    contentHost = LinearLayout(context).apply {
      orientation = LinearLayout.VERTICAL
    }
    val contentScroll = ScrollView(context).apply {
      isVerticalScrollBarEnabled = false
      overScrollMode = OVER_SCROLL_IF_CONTENT_SCROLLS
      addView(contentHost, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }
    sheet.addView(contentScroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

    addView(
      sheet,
      LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL),
    )
    updateOuterPadding()
  }

  fun setBottomInset(px: Int) {
    if (bottomInsetPx != px) {
      bottomInsetPx = px
      updateOuterPadding()
    }
  }

  private fun updateOuterPadding() {
    val h = context.dp(14f)
    setPadding(h, 0, h, bottomInsetPx + context.dp(14f))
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

  private fun styleSheetSurface(dark: Boolean) {
    val fill = if (dark) 0xFF1B1917.toInt() else 0xFFFFFFFF.toInt()
    val border = if (dark) 0x22F2E7D8 else 0x1C3B342E
    val shadow = if (dark) 0x80000000.toInt() else 0x22000000
    val stroke1 = context.dp(1f).coerceAtLeast(1)

    sheet.background = roundRect(fill, context.dpF(18f), border, stroke1)
    sheet.setTintedElevation(6f, shadow)
    handleView.background = roundRect(
      if (dark) 0x34F2E7D8 else 0x263B342E,
      context.dpF(2f),
    )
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

  fun showClearHistoryDialog(
    dark: Boolean,
    stats: LibraryDbStats,
    onConfirmClear: (includeStarred: Boolean) -> Unit,
  ) {
    styleSheetSurface(dark)
    contentHost.removeAllViews()

    val primaryText = if (dark) 0xFFF5EFE6.toInt() else 0xFF1C1917.toInt()
    val secondaryText = if (dark) 0xFFB8AEA2.toInt() else 0xFF57534E.toInt()
    val garnet = if (dark) 0xFF9C203B.toInt() else 0xFF6D1226.toInt()
    val borderCol = if (dark) 0x26F2E7D8 else 0x225C4B3B
    val cancelBg = if (dark) 0x1CF2E7D8 else 0x145C4B3B
    val ripple = if (dark) 0x24F2E7D8 else 0x166D1226
    val stroke1 = context.dp(1f).coerceAtLeast(1)

    var includeStarred = false

    val title = TextView(context).apply {
      text = "Clear Reading History"
      setTextColor(primaryText)
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
      typeface = TypefaceMediumBold
    }
    contentHost.addView(title)

    val subtitle = TextView(context).apply {
      text = "Starred files and bookmarks are kept unless selected below."
      setTextColor(secondaryText)
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
    }
    contentHost.addView(
      subtitle,
      LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
        topMargin = context.dp(4f)
        bottomMargin = context.dp(14f)
      },
    )

    // Row 1: Checked by default — Recent history & reading positions (N)
    contentHost.addView(
      buildCheckRow(
        label = "Recent history & reading positions (${stats.unpinnedCount})",
        checked = true,
        locked = true,
        primaryText = primaryText,
        accent = garnet,
        borderCol = borderCol,
        ripple = ripple,
        stroke1 = stroke1,
        onToggle = {},
      ),
    )

    // Row 2: Unchecked by default — Also remove starred files & bookmarks (M)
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
        primaryText = primaryText,
        accent = garnet,
        borderCol = borderCol,
        ripple = ripple,
        stroke1 = stroke1,
        onToggle = { next -> includeStarred = next },
      ),
      LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
        topMargin = context.dp(8f)
      },
    )

    val btnRow = LinearLayout(context).apply {
      orientation = LinearLayout.HORIZONTAL
      gravity = Gravity.END or Gravity.CENTER_VERTICAL
    }
    val cancelBtn = TextView(context).apply {
      text = "Cancel"
      setTextColor(primaryText)
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
      typeface = TypefaceMedium
      gravity = Gravity.CENTER
      setPadding(context.dp(18f), context.dp(10f), context.dp(18f), context.dp(10f))
      background = withRipple(roundRect(cancelBg, context.dpF(10f), borderCol, stroke1), ripple)
      isClickable = true
      attachPressScale(0.95f)
      setOnClickListener {
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        dismissOverlay()
      }
    }
    val clearBtn = TextView(context).apply {
      text = "Clear"
      setTextColor(Color.WHITE)
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
      typeface = TypefaceMediumBold
      gravity = Gravity.CENTER
      setPadding(context.dp(22f), context.dp(10f), context.dp(22f), context.dp(10f))
      background = withRipple(roundRect(garnet, context.dpF(10f)), 0x33FFFFFF)
      isClickable = true
      attachPressScale(0.95f)
      setOnClickListener {
        if (isDismissing) return@setOnClickListener
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        val shouldIncludeStarred = includeStarred
        dismissOverlay()
        onConfirmClear(shouldIncludeStarred)
      }
    }
    btnRow.addView(cancelBtn)
    btnRow.addView(
      clearBtn,
      LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
        marginStart = context.dp(10f)
      },
    )
    contentHost.addView(
      btnRow,
      LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
        topMargin = context.dp(18f)
      },
    )

    animateIn()
  }

  private fun buildCheckRow(
    label: String,
    checked: Boolean,
    locked: Boolean,
    primaryText: Int,
    accent: Int,
    borderCol: Int,
    ripple: Int,
    stroke1: Int,
    onToggle: (Boolean) -> Unit,
  ): LinearLayout {
    var state = checked
    val checkIcon = VectorIconView(context, IconKind.CHECK, Color.WHITE)
    val box = FrameLayout(context).apply {
      addView(checkIcon, LayoutParams(context.dp(14f), context.dp(14f), Gravity.CENTER))
    }

    fun renderBox() {
      box.background = roundRect(
        if (state) accent else Color.TRANSPARENT,
        context.dpF(6f),
        if (state) Color.TRANSPARENT else borderCol,
        stroke1,
      )
      checkIcon.visibility = if (state) VISIBLE else GONE
    }
    renderBox()

    val row = LinearLayout(context).apply {
      orientation = LinearLayout.HORIZONTAL
      gravity = Gravity.CENTER_VERTICAL
      setPadding(context.dp(10f), context.dp(10f), context.dp(10f), context.dp(10f))
      background = withRipple(roundRect(Color.TRANSPARENT, context.dpF(12f)), ripple)
      alpha = if (locked) 0.92f else 1f
      isClickable = !locked
      addView(box, LinearLayout.LayoutParams(context.dp(20f), context.dp(20f)))
      val tv = TextView(context).apply {
        text = label
        setTextColor(primaryText)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.2f)
        typeface = TypefaceMedium
      }
      addView(
        tv,
        LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
          marginStart = context.dp(12f)
        },
      )
    }
    if (!locked) {
      row.setOnClickListener {
        row.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        state = !state
        renderBox()
        onToggle(state)
      }
    }
    return row
  }

  fun showEngineInfoSheet(
    dark: Boolean,
    stats: LibraryDbStats,
    activePdfCacheBytes: Int,
    coverAndTempBytes: Long,
    onCopied: () -> Unit,
  ) {
    styleSheetSurface(dark)
    contentHost.removeAllViews()

    val primaryText = if (dark) 0xFFF5EFE6.toInt() else 0xFF1C1917.toInt()
    val secondaryText = if (dark) 0xFFB8AEA2.toInt() else 0xFF57534E.toInt()
    val mutedText = if (dark) 0xFF8A8076.toInt() else 0xFF78716C.toInt()
    val dividerCol = if (dark) 0x18F2E7D8 else 0x145C4B3B
    val garnet = if (dark) 0xFF9C203B.toInt() else 0xFF6D1226.toInt()
    val borderCol = if (dark) 0x26F2E7D8 else 0x225C4B3B
    val cancelBg = if (dark) 0x1CF2E7D8 else 0x145C4B3B
    val ripple = if (dark) 0x24F2E7D8 else 0x166D1226
    val stroke1 = context.dp(1f).coerceAtLeast(1)

    val primaryAbi = Build.SUPPORTED_ABIS.firstOrNull() ?: "unknown"
    val nativeLoaded = NativeDarkMode.isAvailable
    val kernelText = if (nativeLoaded) "rh_darkmode.c (C11 NEON)" else "Kotlin Fallback"
    val lruCeilingBytes = PdfDocumentController.computeCacheBytes().toLong()
    val lruSummary = "${CacheStorageHelper.formatByteSize(activePdfCacheBytes.toLong())} / ${CacheStorageHelper.formatByteSize(lruCeilingBytes)}"
    val coverCacheSummary = CacheStorageHelper.formatByteSize(coverAndTempBytes)
    val sqliteSummary = "WAL v${stats.schemaVersion} · ${stats.recentCount} recents · ${stats.starredCount} starred · ${stats.bookmarkCount} bookmarks"

    val title = TextView(context).apply {
      text = "Engine Info"
      setTextColor(primaryText)
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
      typeface = TypefaceMediumBold
    }
    contentHost.addView(title)

    val sub = TextView(context).apply {
      text = "RH-Reader v8.33 (79)  ·  Created by Jasim Ashabja"
      setTextColor(secondaryText)
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.2f)
    }
    contentHost.addView(
      sub,
      LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
        topMargin = context.dp(3f)
        bottomMargin = context.dp(12f)
      },
    )

    val rows = listOf(
      "Creator" to "Jasim Ashabja",
      "Version & Build" to "v8.33 (79)",
      "Primary ABI" to "$primaryAbi · 16 KB ELF W^X",
      "Dark / Paper Kernel" to kernelText,
      "PDF LRU Memory" to lruSummary,
      "Cover & Temp Cache" to coverCacheSummary,
      "SQLite Storage" to sqliteSummary,
    )

    val dividerH = context.dp(0.8f).coerceAtLeast(1)
    for ((idx, pair) in rows.withIndex()) {
      if (idx > 0) {
        val d = View(context).apply { setBackgroundColor(dividerCol) }
        contentHost.addView(d, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dividerH))
      }
      val row = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, context.dp(9f), 0, context.dp(9f))
        val k = TextView(context).apply {
          text = pair.first
          setTextColor(mutedText)
          setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.2f)
          typeface = TypefaceMedium
        }
        val v = TextView(context).apply {
          text = pair.second
          setTextColor(primaryText)
          setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.4f)
          typeface = TypefaceMedium
          fontFeatureSettings = "tnum"
          gravity = Gravity.END
        }
        addView(k, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        addView(
          v,
          LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = context.dp(12f)
          },
        )
      }
      contentHost.addView(row)
    }

    val plainReport = buildString {
      append("RH-Reader v8.33 (79)\n")
      for ((k, v) in rows) {
        append(k).append(": ").append(v).append('\n')
      }
    }.trimEnd()

    val btnRow = LinearLayout(context).apply {
      orientation = LinearLayout.HORIZONTAL
      gravity = Gravity.END or Gravity.CENTER_VERTICAL
    }
    val closeBtn = TextView(context).apply {
      text = "Close"
      setTextColor(primaryText)
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
      typeface = TypefaceMedium
      gravity = Gravity.CENTER
      setPadding(context.dp(18f), context.dp(10f), context.dp(18f), context.dp(10f))
      background = withRipple(roundRect(cancelBg, context.dpF(10f), borderCol, stroke1), ripple)
      isClickable = true
      attachPressScale(0.95f)
      setOnClickListener {
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        dismissOverlay()
      }
    }
    val copyBtn = TextView(context).apply {
      text = "Copy Info"
      setTextColor(Color.WHITE)
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
      typeface = TypefaceMediumBold
      gravity = Gravity.CENTER
      setPadding(context.dp(20f), context.dp(10f), context.dp(20f), context.dp(10f))
      background = withRipple(roundRect(garnet, context.dpF(10f)), 0x33FFFFFF)
      isClickable = true
      attachPressScale(0.95f)
      setOnClickListener {
        if (isDismissing) return@setOnClickListener
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        runCatching {
          val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
          cm?.setPrimaryClip(ClipData.newPlainText("RH-Reader Engine Info", plainReport))
        }
        dismissOverlay()
        onCopied()
      }
    }
    btnRow.addView(closeBtn)
    btnRow.addView(
      copyBtn,
      LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
        marginStart = context.dp(10f)
      },
    )
    contentHost.addView(
      btnRow,
      LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
        topMargin = context.dp(14f)
      },
    )

    animateIn()
  }

  fun showFileDetailsSheet(
    dark: Boolean,
    doc: DeviceDocument,
    onCopied: () -> Unit,
  ) {
    styleSheetSurface(dark)
    contentHost.removeAllViews()

    val primaryText = if (dark) 0xFFF5EFE6.toInt() else 0xFF1C1917.toInt()
    val secondaryText = if (dark) 0xFFB8AEA2.toInt() else 0xFF57534E.toInt()
    val mutedText = if (dark) 0xFF8A8076.toInt() else 0xFF78716C.toInt()
    val dividerCol = if (dark) 0x18F2E7D8 else 0x145C4B3B
    val garnet = if (dark) 0xFF9C203B.toInt() else 0xFF6D1226.toInt()
    val borderCol = if (dark) 0x26F2E7D8 else 0x225C4B3B
    val cancelBg = if (dark) 0x1CF2E7D8 else 0x145C4B3B
    val ripple = if (dark) 0x24F2E7D8 else 0x166D1226
    val stroke1 = context.dp(1f).coerceAtLeast(1)

    val title = TextView(context).apply {
      text = "File Details"
      setTextColor(primaryText)
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
      typeface = TypefaceMediumBold
    }
    contentHost.addView(title)

    val sub = TextView(context).apply {
      text = doc.displayName
      setTextColor(secondaryText)
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.6f)
    }
    contentHost.addView(
      sub,
      LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
        topMargin = context.dp(4f)
        bottomMargin = context.dp(12f)
      },
    )

    val dateStr = if (doc.lastModifiedMs > 0L) {
      SimpleDateFormat("MMM d, yyyy · HH:mm", Locale.getDefault()).format(Date(doc.lastModifiedMs))
    } else {
      "Unknown"
    }
    val displayPath = if (doc.uriKey.startsWith("file://")) {
      runCatching { android.net.Uri.parse(doc.uriKey).path }.getOrNull()
        ?.takeIf { it.isNotBlank() }
        ?: runCatching { android.net.Uri.decode(doc.uriKey.removePrefix("file://")) }.getOrDefault(doc.folderPath)
    } else {
      doc.folderPath.ifBlank { doc.folderName }
    }
    val rows = listOf(
      "Format" to doc.extension.uppercase(Locale.ROOT),
      "Folder" to doc.folderName,
      "Size" to CacheStorageHelper.formatByteSize(doc.sizeBytes),
      "Modified" to dateStr,
      "Location" to displayPath,
    )

    val dividerH = context.dp(0.8f).coerceAtLeast(1)
    for ((idx, pair) in rows.withIndex()) {
      if (idx > 0) {
        val d = View(context).apply { setBackgroundColor(dividerCol) }
        contentHost.addView(d, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dividerH))
      }
      val row = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.TOP
        setPadding(0, context.dp(9f), 0, context.dp(9f))
        val k = TextView(context).apply {
          text = pair.first
          setTextColor(mutedText)
          setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.2f)
          typeface = TypefaceMedium
        }
        val v = TextView(context).apply {
          text = pair.second
          setTextColor(primaryText)
          setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.4f)
          typeface = TypefaceMedium
          fontFeatureSettings = "tnum"
          gravity = Gravity.END
        }
        addView(k, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        addView(
          v,
          LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = context.dp(12f)
          },
        )
      }
      contentHost.addView(row)
    }

    val btnRow = LinearLayout(context).apply {
      orientation = LinearLayout.HORIZONTAL
      gravity = Gravity.END or Gravity.CENTER_VERTICAL
    }
    val closeBtn = TextView(context).apply {
      text = "Close"
      setTextColor(primaryText)
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
      typeface = TypefaceMedium
      gravity = Gravity.CENTER
      setPadding(context.dp(18f), context.dp(10f), context.dp(18f), context.dp(10f))
      background = withRipple(roundRect(cancelBg, context.dpF(10f), borderCol, stroke1), ripple)
      isClickable = true
      attachPressScale(0.95f)
      setOnClickListener {
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        dismissOverlay()
      }
    }
    val copyBtn = TextView(context).apply {
      text = "Copy Path"
      setTextColor(Color.WHITE)
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
      typeface = TypefaceMediumBold
      gravity = Gravity.CENTER
      setPadding(context.dp(18f), context.dp(10f), context.dp(18f), context.dp(10f))
      background = withRipple(roundRect(garnet, context.dpF(10f)), 0x33FFFFFF)
      isClickable = true
      attachPressScale(0.95f)
      setOnClickListener {
        if (isDismissing) return@setOnClickListener
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        runCatching {
          val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
          cm?.setPrimaryClip(ClipData.newPlainText("File Path", displayPath))
        }
        dismissOverlay()
        onCopied()
      }
    }
    btnRow.addView(closeBtn)
    btnRow.addView(
      copyBtn,
      LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
        marginStart = context.dp(10f)
      },
    )
    contentHost.addView(
      btnRow,
      LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
        topMargin = context.dp(14f)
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
    styleSheetSurface(dark)
    contentHost.removeAllViews()

    val primaryText = if (dark) 0xFFF5EFE6.toInt() else 0xFF1C1917.toInt()
    val secondaryText = if (dark) 0xFFB8AEA2.toInt() else 0xFF57534E.toInt()
    val mutedText = if (dark) 0xFF8A8076.toInt() else 0xFF78716C.toInt()
    val dividerCol = if (dark) 0x18F2E7D8 else 0x145C4B3B
    val garnet = if (dark) 0xFF9C203B.toInt() else 0xFF6D1226.toInt()
    val borderCol = if (dark) 0x26F2E7D8 else 0x225C4B3B
    val cancelBg = if (dark) 0x1CF2E7D8 else 0x145C4B3B
    val ripple = if (dark) 0x24F2E7D8 else 0x166D1226
    val stroke1 = context.dp(1f).coerceAtLeast(1)

    val title = TextView(context).apply {
      text = "Linked Folders"
      setTextColor(primaryText)
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
      typeface = TypefaceMediumBold
    }
    contentHost.addView(title)

    val sub = TextView(context).apply {
      text = "Extra folders included when scanning Files."
      setTextColor(secondaryText)
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
    }
    contentHost.addView(
      sub,
      LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
        topMargin = context.dp(3f)
        bottomMargin = context.dp(12f)
      },
    )

    if (linkedUris.isEmpty()) {
      val emptyTv = TextView(context).apply {
        text = "No extra folders linked yet."
        setTextColor(mutedText)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        setPadding(0, context.dp(8f), 0, context.dp(8f))
      }
      contentHost.addView(emptyTv)
    } else {
      val dividerH = context.dp(0.8f).coerceAtLeast(1)
      for ((idx, rawUri) in linkedUris.withIndex()) {
        if (idx > 0) {
          val d = View(context).apply { setBackgroundColor(dividerCol) }
          contentHost.addView(d, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dividerH))
        }
        val decoded = runCatching { android.net.Uri.decode(rawUri) }.getOrDefault(rawUri)
        val folderName = DeviceDocumentScanner.friendlySafFolderName(decoded.substringAfterLast("/tree/", decoded))
        val row = LinearLayout(context).apply {
          orientation = LinearLayout.HORIZONTAL
          gravity = Gravity.CENTER_VERTICAL
          setPadding(0, context.dp(10f), 0, context.dp(10f))
          addView(
            VectorIconView(context, IconKind.FOLDER_OPEN, secondaryText),
            LinearLayout.LayoutParams(context.dp(18f), context.dp(18f)),
          )
          val nameTv = TextView(context).apply {
            text = folderName
            setTextColor(primaryText)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.8f)
            typeface = TypefaceMedium
          }
          addView(
            nameTv,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
              marginStart = context.dp(10f)
              marginEnd = context.dp(10f)
            },
          )
          val removeTv = TextView(context).apply {
            text = "Remove"
            setTextColor(garnet)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.2f)
            typeface = TypefaceMediumBold
            setPadding(context.dp(12f), context.dp(6f), context.dp(12f), context.dp(6f))
            background = withRipple(roundRect(cancelBg, context.dpF(9f), borderCol, stroke1), ripple)
            isClickable = true
            attachPressScale(0.95f)
            setOnClickListener {
              if (isDismissing) return@setOnClickListener
              performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
              dismissOverlay()
              onUnlinkFolder(rawUri)
            }
          }
          addView(removeTv)
        }
        contentHost.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
      }
    }

    val btnRow = LinearLayout(context).apply {
      orientation = LinearLayout.HORIZONTAL
      gravity = Gravity.END or Gravity.CENTER_VERTICAL
    }
    val closeBtn = TextView(context).apply {
      text = "Close"
      setTextColor(primaryText)
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
      typeface = TypefaceMedium
      gravity = Gravity.CENTER
      setPadding(context.dp(18f), context.dp(10f), context.dp(18f), context.dp(10f))
      background = withRipple(roundRect(cancelBg, context.dpF(10f), borderCol, stroke1), ripple)
      isClickable = true
      attachPressScale(0.95f)
      setOnClickListener {
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        dismissOverlay()
      }
    }
    val addBtn = TextView(context).apply {
      text = "Add Folder"
      setTextColor(Color.WHITE)
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
      typeface = TypefaceMediumBold
      gravity = Gravity.CENTER
      setPadding(context.dp(18f), context.dp(10f), context.dp(18f), context.dp(10f))
      background = withRipple(roundRect(garnet, context.dpF(10f)), 0x33FFFFFF)
      isClickable = true
      attachPressScale(0.95f)
      setOnClickListener {
        if (isDismissing) return@setOnClickListener
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        dismissOverlay()
        onAddFolder()
      }
    }
    btnRow.addView(closeBtn)
    btnRow.addView(
      addBtn,
      LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
        marginStart = context.dp(10f)
      },
    )
    contentHost.addView(
      btnRow,
      LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
        topMargin = context.dp(14f)
      },
    )
    animateIn()
  }
}
