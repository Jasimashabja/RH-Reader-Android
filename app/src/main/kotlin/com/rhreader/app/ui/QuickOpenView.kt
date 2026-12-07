package com.rhreader.app.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.rhreader.app.R
import com.rhreader.app.data.SavedDocumentState
import java.util.Calendar
import kotlin.math.roundToInt

private data class LibraryPalette(
  val canvasBg: Int,
  val surfaceBg: Int,
  val surfaceBorder: Int,
  val dividerColor: Int,
  val spotlightBorder: Int,
  val textPrimary: Int,
  val textSecondary: Int,
  val textMuted: Int,
  val controlBg: Int,
  val controlBorder: Int,
  val controlText: Int,
  val activeChipBg: Int,
  val activeChipText: Int,
  val ripple: Int,
  val progressTrack: Int,
  val pagePaperBg: Int,
  val pageFoldFill: Int,
  val pageStroke: Int,
)

private data class FormatInk(
  val ink: Int,
  val bar: Int,
  val tintFill: Int,
)

private val LightLibraryPalette = LibraryPalette(
  canvasBg = 0xFFF6F6F5.toInt(),
  surfaceBg = 0xFFFFFFFF.toInt(),
  surfaceBorder = 0x165C4D3C,
  dividerColor = 0x145C4D3C,
  spotlightBorder = 0x308C765C,
  textPrimary = 0xFF221D18.toInt(),
  textSecondary = 0xFF665C51.toInt(),
  textMuted = 0xFF8E8274.toInt(),
  controlBg = 0x168C765C,
  controlBorder = 0x268C765C,
  controlText = 0xFF4F4336.toInt(),
  activeChipBg = 0xFFE5D8C5.toInt(),
  activeChipText = 0xFF241E19.toInt(),
  ripple = 0x165C4D3C,
  progressTrack = 0x185C4D3C,
  pagePaperBg = 0xFFFFFFFF.toInt(),
  pageFoldFill = 0x1C8C765C,
  pageStroke = 0x225C4D3C,
)

private val DarkLibraryPalette = LibraryPalette(
  canvasBg = 0xFF0E0D0C.toInt(),
  surfaceBg = 0xFF181614.toInt(),
  surfaceBorder = 0x1CE8DAC6,
  dividerColor = 0x14E8DAC6,
  spotlightBorder = 0x38E8DAC6,
  textPrimary = 0xFFF2E8DA.toInt(),
  textSecondary = 0xFFB8ACA0.toInt(),
  textMuted = 0xFF8C8175.toInt(),
  controlBg = 0x1AE8DAC6,
  controlBorder = 0x28E8DAC6,
  controlText = 0xFFE6D6C0.toInt(),
  activeChipBg = 0xFFE6D6C0.toInt(),
  activeChipText = 0xFF231D18.toInt(),
  ripple = 0x1EE8DAC6,
  progressTrack = 0x1EE8DAC6,
  pagePaperBg = 0xFF211E1B.toInt(),
  pageFoldFill = 0x26E8DAC6,
  pageStroke = 0x24E8DAC6,
)

/**
 * Handcrafted portrait page-sheet icon with a subtle folded top-right dog-ear and tinted format band.
 */
private class MiniPageBadgeView(
  context: Context,
  private val label: String,
  paperBg: Int,
  foldFill: Int,
  strokeColor: Int,
  inkColor: Int,
  tintBand: Int,
  textSp: Float = 9.0f,
) : View(context) {
  private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = paperBg }
  private val bandPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = tintBand }
  private val foldPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = foldFill }
  private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.STROKE
    strokeWidth = context.dpF(1f).coerceAtLeast(1f)
    color = strokeColor
  }
  private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    color = inkColor
    textAlign = Paint.Align.CENTER
    textSize = context.dpF(textSp)
    typeface = Typeface.create("sans-serif", Typeface.BOLD)
    letterSpacing = 0.04f
  }
  private val sheetPath = Path()
  private val foldPath = Path()
  private val bandRect = RectF()
  private val r = context.dpF(5f)

  override fun onDraw(canvas: Canvas) {
    val w = width.toFloat()
    val h = height.toFloat()
    if (w <= 4f || h <= 4f) return
    val pad = strokePaint.strokeWidth * 0.5f + 0.5f
    val fold = w * 0.27f

    sheetPath.reset()
    sheetPath.moveTo(pad + r, pad)
    sheetPath.lineTo(w - pad - fold, pad)
    sheetPath.lineTo(w - pad, pad + fold)
    sheetPath.lineTo(w - pad, h - pad - r)
    sheetPath.quadTo(w - pad, h - pad, w - pad - r, h - pad)
    sheetPath.lineTo(pad + r, h - pad)
    sheetPath.quadTo(pad, h - pad, pad, h - pad - r)
    sheetPath.lineTo(pad, pad + r)
    sheetPath.quadTo(pad, pad, pad + r, pad)
    sheetPath.close()

    canvas.drawPath(sheetPath, fillPaint)

    val bandH = h * 0.37f
    bandRect.set(pad + 1f, h - pad - bandH, w - pad - 1f, h - pad - 1f)
    canvas.save()
    canvas.clipPath(sheetPath)
    canvas.drawRect(bandRect, bandPaint)
    canvas.restore()

    foldPath.reset()
    foldPath.moveTo(w - pad - fold, pad)
    foldPath.lineTo(w - pad - fold, pad + fold)
    foldPath.lineTo(w - pad, pad + fold)
    foldPath.close()
    canvas.drawPath(foldPath, foldPaint)

    canvas.drawPath(sheetPath, strokePaint)

    val textY = bandRect.centerY() - (textPaint.descent() + textPaint.ascent()) * 0.5f
    canvas.drawText(label, w * 0.5f, textY, textPaint)
  }
}

internal class QuickOpenView(
  context: Context,
  initialDarkMode: Boolean,
  initialHistoryLimit: Int,
  private val onPickDocument: () -> Unit,
  private val onOpenRecent: (SavedDocumentState) -> Unit,
  private val onTogglePin: (SavedDocumentState) -> Unit,
  private val onDeleteRecent: (SavedDocumentState) -> Unit,
  private val onRestoreRecent: (SavedDocumentState) -> Unit,
  private val onClearAllRecent: () -> Unit,
  private val onChangeHistoryLimit: (Int) -> Unit,
  private val onToggleTheme: () -> Unit,
  private val onSearchStateChanged: () -> Unit = {},
) : FrameLayout(context) {

  private val espressoOnBeige = 0xFF241E19.toInt()
  private val limitPresets = intArrayOf(5, 10, 20, 50, 0)
  private val mainHandler = Handler(Looper.getMainLooper())

  private var darkTheme = initialDarkMode
  private var historyLimit = initialHistoryLimit
  private var recents: List<SavedDocumentState> = emptyList()
  private var searchExpanded = false
  private var searchQuery = ""
  private var activeFilter = "All"
  private var topInsetPx = 0
  private var bottomInsetPx = 0
  private var imeBottomPx = 0
  private var updatingSearchInternally = false
  private var lastListBuildMs = 0L
  private var hasAnimatedInitialList = false
  private var pendingUndoItem: SavedDocumentState? = null
  private var toastShown = false

  private val hideToastRunnable = Runnable { setToastVisible(false) }

  private val scrollView: ScrollView
  private val contentCol: LinearLayout
  private val brandTitle: TextView
  private val searchToggleBtn: FrameLayout
  private val searchToggleIcon: VectorIconView
  private val themeBtn: FrameLayout
  private val themeIcon: VectorIconView
  private val controlsRow: LinearLayout
  private val librarySummaryText: TextView
  private val limitChipBtn: TextView
  private val clearAllBtn: TextView
  private val searchBar: LinearLayout
  private val searchIcon: VectorIconView
  private val searchInput: EditText
  private val searchClearBtn: VectorIconView
  private val filterScroll: HorizontalScrollView
  private val filterRow: LinearLayout
  private val recentsContainer: LinearLayout
  private val openFab: LinearLayout
  private val openFabIcon: VectorIconView
  private val openFabLabel: TextView
  private val toastPill: LinearLayout
  private val toastMessage: TextView
  private val toastActionBtn: TextView

  init {
    scrollView = ScrollView(context).apply {
      isVerticalScrollBarEnabled = false
      clipToPadding = false
    }

    contentCol = LinearLayout(context).apply {
      orientation = LinearLayout.VERTICAL
      isFocusableInTouchMode = true
      descendantFocusability = ViewGroup.FOCUS_BEFORE_DESCENDANTS
    }

    // Editorial top bar: quiet RH emblem + crisp wordmark on left, Search + Theme buttons on right
    val topBar = LinearLayout(context).apply {
      orientation = LinearLayout.HORIZONTAL
      gravity = Gravity.CENTER_VERTICAL
      setPadding(0, context.dp(4f), 0, context.dp(12f))
    }

    val logoImg = ImageView(context).apply {
      setImageResource(R.drawable.rh_logo)
      scaleType = ImageView.ScaleType.CENTER_CROP
      contentDescription = "RH-Reader"
      outlineProvider = object : ViewOutlineProvider() {
        override fun getOutline(view: View, outline: android.graphics.Outline) {
          outline.setRoundRect(0, 0, view.width, view.height, context.dpF(9f))
        }
      }
      clipToOutline = true
    }
    topBar.addView(logoImg, LinearLayout.LayoutParams(context.dp(32f), context.dp(32f)))

    brandTitle = TextView(context).apply {
      text = "RH-Reader"
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
      typeface = Typeface.create("sans-serif", Typeface.BOLD)
      letterSpacing = -0.025f
    }
    topBar.addView(
      brandTitle,
      LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
        marginStart = context.dp(11f)
      },
    )

    searchToggleIcon = VectorIconView(context, IconKind.SEARCH)
    searchToggleBtn = FrameLayout(context).apply {
      isClickable = true
      contentDescription = "Search documents"
      attachPressScale(0.92f)
      visibility = GONE
      addView(searchToggleIcon, LayoutParams(context.dp(17f), context.dp(17f), Gravity.CENTER))
      setOnClickListener {
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        if (searchExpanded) {
          collapseSearch()
        } else {
          expandSearch()
        }
      }
    }
    topBar.addView(
      searchToggleBtn,
      LinearLayout.LayoutParams(context.dp(36f), context.dp(36f)).apply {
        marginEnd = context.dp(8f)
      },
    )

    themeIcon = VectorIconView(context, if (darkTheme) IconKind.MOON else IconKind.SUN)
    themeBtn = FrameLayout(context).apply {
      isClickable = true
      contentDescription = "Toggle Light or Dark mode"
      attachPressScale(0.92f)
      addView(themeIcon, LayoutParams(context.dp(17.5f), context.dp(17.5f), Gravity.CENTER))
      setOnClickListener {
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        themeIcon.animate().cancel()
        themeIcon.rotation = -35f
        themeIcon.animate().rotation(0f).setDuration(220L).setInterpolator(SnappyOutInterpolator).start()
        onToggleTheme()
      }
    }
    topBar.addView(themeBtn, LinearLayout.LayoutParams(context.dp(36f), context.dp(36f)))
    contentCol.addView(topBar, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

    // Collapsible search input (only visible when expanded)
    searchBar = LinearLayout(context).apply {
      orientation = LinearLayout.HORIZONTAL
      gravity = Gravity.CENTER_VERTICAL
      setPadding(context.dp(13f), context.dp(9f), context.dp(11f), context.dp(9f))
      visibility = GONE
    }
    searchIcon = VectorIconView(context, IconKind.SEARCH)
    searchBar.addView(searchIcon, LinearLayout.LayoutParams(context.dp(15.5f), context.dp(15.5f)))

    searchInput = EditText(context).apply {
      hint = "Search documents"
      background = null
      isSingleLine = true
      imeOptions = EditorInfo.IME_ACTION_SEARCH
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
      setOnEditorActionListener { _, actionId, _ ->
        if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE) {
          hideKeyboard()
          true
        } else {
          false
        }
      }
      setPadding(context.dp(9f), 0, context.dp(6f), 0)
      addTextChangedListener(object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
        override fun afterTextChanged(s: Editable?) {
          if (updatingSearchInternally) return
          searchQuery = s?.toString() ?: ""
          rebuildRecentsList()
        }
      })
    }
    searchBar.addView(searchInput, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

    searchClearBtn = VectorIconView(context, IconKind.CLOSE).apply {
      setOnClickListener {
        if (searchQuery.isNotEmpty()) {
          clearSearchQuietly()
          rebuildRecentsList()
        } else {
          collapseSearch()
        }
      }
    }
    searchBar.addView(searchClearBtn, LinearLayout.LayoutParams(context.dp(17f), context.dp(17f)))
    contentCol.addView(
      searchBar,
      LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
        bottomMargin = context.dp(12f)
      },
    )

    // Quiet library controls row: count summary + Keep limit + Clear
    controlsRow = LinearLayout(context).apply {
      orientation = LinearLayout.HORIZONTAL
      gravity = Gravity.CENTER_VERTICAL
      setPadding(context.dp(2f), context.dp(0f), context.dp(2f), context.dp(10f))
    }

    librarySummaryText = TextView(context).apply {
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
      typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
      fontFeatureSettings = "tnum"
    }
    controlsRow.addView(librarySummaryText, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

    limitChipBtn = TextView(context).apply {
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.2f)
      typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
      setPadding(context.dp(9.5f), context.dp(4f), context.dp(9.5f), context.dp(4f))
      isClickable = true
      attachPressScale(0.95f)
      setOnClickListener {
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        val curIdx = limitPresets.indexOf(historyLimit)
        val next = limitPresets[(curIdx + 1) % limitPresets.size]
        historyLimit = next
        updateLimitChipText()
        showGlassToast(if (next <= 0) "Keeping all files" else "Keeping last $next files", durationMs = 1500L)
        onChangeHistoryLimit(next)
      }
    }
    updateLimitChipText()
    controlsRow.addView(
      limitChipBtn,
      LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
        marginEnd = context.dp(4f)
      },
    )

    clearAllBtn = TextView(context).apply {
      text = "Clear"
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.8f)
      typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
      setPadding(context.dp(8f), context.dp(4f), context.dp(4f), context.dp(4f))
      visibility = GONE
      setOnClickListener {
        setToastVisible(false)
        collapseSearch()
        onClearAllRecent()
      }
    }
    controlsRow.addView(clearAllBtn)
    contentCol.addView(controlsRow)

    // Adaptive format filter strip (shown only when 4+ docs span 2+ format types)
    filterRow = LinearLayout(context).apply {
      orientation = LinearLayout.HORIZONTAL
      gravity = Gravity.CENTER_VERTICAL
    }
    filterScroll = HorizontalScrollView(context).apply {
      isHorizontalScrollBarEnabled = false
      visibility = GONE
      addView(filterRow, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
    }
    contentCol.addView(
      filterScroll,
      LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
        bottomMargin = context.dp(12f)
      },
    )

    recentsContainer = LinearLayout(context).apply {
      orientation = LinearLayout.VERTICAL
    }
    contentCol.addView(
      recentsContainer,
      LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT),
    )

    scrollView.addView(contentCol, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    addView(scrollView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

    // Floating Liquid-Glass "+ Open" thumb capsule at bottom-right
    openFabIcon = VectorIconView(context, IconKind.PLUS, espressoOnBeige)
    openFabLabel = TextView(context).apply {
      text = "Open"
      setTextColor(espressoOnBeige)
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
      typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
      letterSpacing = 0.01f
    }
    openFab = LinearLayout(context).apply {
      orientation = LinearLayout.HORIZONTAL
      gravity = Gravity.CENTER_VERTICAL
      setPadding(context.dp(16f), context.dp(12f), context.dp(20f), context.dp(12f))
      isClickable = true
      attachPressScale(0.95f)
      addView(openFabIcon, LinearLayout.LayoutParams(context.dp(18f), context.dp(18f)))
      addView(
        openFabLabel,
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
          marginStart = context.dp(7f)
        },
      )
      setOnClickListener {
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        hideKeyboard()
        onPickDocument()
      }
      visibility = GONE
    }
    addView(
      openFab,
      LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.END).apply {
        marginEnd = context.dp(20f)
        bottomMargin = context.dp(22f)
      },
    )

    // Non-blocking Liquid Glass feedback / Undo capsule (bottom-start so it never overlaps + Open)
    toastMessage = TextView(context).apply {
      setTextColor(espressoOnBeige)
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
      typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
    toastActionBtn = TextView(context).apply {
      text = "Undo"
      setTextColor(0xFFF3DEC8.toInt())
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
      typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
      setPadding(context.dp(12f), context.dp(2f), context.dp(2f), context.dp(2f))
      isClickable = true
      visibility = GONE
      setOnClickListener {
        val item = pendingUndoItem ?: return@setOnClickListener
        pendingUndoItem = null
        setToastVisible(false)
        onRestoreRecent(item)
      }
    }
    toastPill = LinearLayout(context).apply {
      orientation = LinearLayout.HORIZONTAL
      gravity = Gravity.CENTER_VERTICAL
      setPadding(context.dp(16f), context.dp(10f), context.dp(16f), context.dp(10f))
      addView(toastMessage)
      addView(toastActionBtn)
      alpha = 0f
      visibility = GONE
    }
    addView(
      toastPill,
      LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.START).apply {
        marginStart = context.dp(20f)
        bottomMargin = context.dp(22f)
      },
    )

    updateScrollPadding()
    applyTheme(initialDarkMode)
    rebuildRecentsList()
  }

  fun isSearchOpen(): Boolean = searchExpanded || searchQuery.isNotEmpty()

  fun dismissSearchIfOpen(): Boolean {
    if (!isSearchOpen()) return false
    collapseSearch()
    return true
  }

  private fun expandSearch() {
    searchExpanded = true
    onSearchStateChanged()
    searchBar.visibility = VISIBLE
    searchBar.alpha = 0f
    searchBar.translationY = -context.dpF(6f)
    searchBar.animate().alpha(1f).translationY(0f).setDuration(170L).setInterpolator(SnappyOutInterpolator).start()
    updateFabVisibility()
    searchInput.requestFocus()
    val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
    imm?.showSoftInput(searchInput, InputMethodManager.SHOW_IMPLICIT)
  }

  private fun collapseSearch() {
    if (!searchExpanded && searchQuery.isEmpty()) return
    searchExpanded = false
    hideKeyboard()
    clearSearchQuietly()
    searchBar.animate().cancel()
    searchBar.visibility = GONE
    onSearchStateChanged()
    updateFabVisibility()
    rebuildRecentsList()
  }

  private fun showGlassToast(message: String, undoItem: SavedDocumentState? = null, durationMs: Long = 1800L) {
    pendingUndoItem = undoItem
    toastMessage.text = message
    toastActionBtn.isEnabled = undoItem != null
    toastActionBtn.visibility = if (undoItem != null) VISIBLE else GONE
    mainHandler.removeCallbacks(hideToastRunnable)
    setToastVisible(true)
    mainHandler.postDelayed(hideToastRunnable, durationMs)
  }

  private fun setToastVisible(show: Boolean) {
    if (toastShown == show) return
    toastShown = show
    toastPill.animate().cancel()
    val offset = context.dpF(12f)
    if (show) {
      if (toastPill.visibility != VISIBLE) {
        toastPill.alpha = 0f
        toastPill.translationY = offset
        toastPill.visibility = VISIBLE
      }
      toastPill.animate()
        .alpha(1f)
        .translationY(0f)
        .setDuration(180L)
        .setInterpolator(SnappyOutInterpolator)
        .withEndAction(null)
        .start()
    } else {
      mainHandler.removeCallbacks(hideToastRunnable)
      pendingUndoItem = null
      toastActionBtn.isEnabled = false
      toastPill.animate()
        .alpha(0f)
        .translationY(offset)
        .setDuration(190L)
        .setInterpolator(SnappyOutInterpolator)
        .withEndAction {
          if (!toastShown) {
            toastPill.visibility = GONE
          }
        }
        .start()
    }
  }

  private fun updateFabVisibility() {
    val show = recents.isNotEmpty() && imeBottomPx == 0 && !searchExpanded
    openFab.visibility = if (show) VISIBLE else GONE
  }

  private fun updateLimitChipText() {
    limitChipBtn.text = if (historyLimit <= 0) "Keep: All" else "Keep: $historyLimit"
  }

  fun setHistoryLimit(limit: Int) {
    if (historyLimit != limit) {
      historyLimit = limit
      updateLimitChipText()
    }
  }

  fun setSystemInsets(topPx: Int, bottomPx: Int, imePx: Int) {
    if (topInsetPx == topPx && bottomInsetPx == bottomPx && imeBottomPx == imePx) return
    topInsetPx = topPx
    bottomInsetPx = bottomPx
    imeBottomPx = imePx
    updateScrollPadding()
    updateFabVisibility()
  }

  private fun updateScrollPadding() {
    val hPad = context.dp(18f)
    val topPad = topInsetPx + context.dp(12f)
    val extraFabSpace = if (recents.isNotEmpty()) context.dp(82f) else context.dp(24f)
    scrollView.setPadding(
      hPad,
      topPad,
      hPad,
      maxOf(bottomInsetPx, imeBottomPx) + extraFabSpace,
    )
    val bottomBarMargin = maxOf(bottomInsetPx, imeBottomPx) + context.dp(20f)
    (openFab.layoutParams as? LayoutParams)?.let { lp ->
      lp.bottomMargin = bottomBarMargin
      openFab.layoutParams = lp
    }
    (toastPill.layoutParams as? LayoutParams)?.let { lp ->
      lp.bottomMargin = bottomBarMargin
      toastPill.layoutParams = lp
    }
  }

  fun applyTheme(dark: Boolean) {
    darkTheme = dark
    val p = if (dark) DarkLibraryPalette else LightLibraryPalette
    val stroke1 = context.dp(1f).coerceAtLeast(1)

    setBackgroundColor(p.canvasBg)
    brandTitle.setTextColor(p.textPrimary)

    searchToggleBtn.background = withRipple(roundRect(p.controlBg, context.dpF(18f), p.controlBorder, stroke1), p.ripple)
    searchToggleIcon.setTint(p.controlText)

    themeBtn.background = withRipple(roundRect(p.controlBg, context.dpF(18f), p.controlBorder, stroke1), p.ripple)
    themeIcon.setKind(if (dark) IconKind.MOON else IconKind.SUN)
    themeIcon.setTint(p.controlText)

    librarySummaryText.setTextColor(p.textMuted)
    limitChipBtn.setTextColor(p.controlText)
    limitChipBtn.background = withRipple(roundRect(p.controlBg, context.dpF(11f), p.controlBorder, stroke1), p.ripple)
    clearAllBtn.setTextColor(p.textSecondary)
    clearAllBtn.background = withRipple(roundRect(Color.TRANSPARENT, context.dpF(8f)), p.ripple)

    searchBar.background = roundRect(p.surfaceBg, context.dpF(13f), p.surfaceBorder, stroke1)
    searchIcon.setTint(p.textMuted)
    searchInput.setTextColor(p.textPrimary)
    searchInput.setHintTextColor(p.textMuted)
    searchClearBtn.setTint(p.textMuted)

    val fabTop = if (dark) 0xF2EADCC8.toInt() else 0xF2EDE3D4.toInt()
    val fabBot = if (dark) 0xF5DAC7AD.toInt() else 0xF5DFD2BE.toInt()
    val fabRimTop = if (dark) 0xCCFFFDF9.toInt() else 0xDEFFFFFF.toInt()
    val fabRimBot = if (dark) 0x36241E19 else 0x386E5E4B
    val fabShadow = if (dark) 0xCC000000.toInt() else 0x383A2F22
    openFab.background = withRipple(
      liquidGlassPanel(fabTop, fabBot, context.dpF(24f), fabRimTop, fabRimBot, 0x3CFFFFFF, context.dpF(0.9f)),
      0x245C4D3C,
    )
    openFab.setTintedElevation(9f, fabShadow)

    val toastTop = if (dark) 0xE6221E1A.toInt() else 0xF2EDE4D6.toInt()
    val toastBot = if (dark) 0xF0161310.toInt() else 0xF5E1D5C3.toInt()
    val toastRimTop = if (dark) 0x52E8DAC6 else 0xCCFFFFFF.toInt()
    val toastRimBot = if (dark) 0x1AE8DAC6 else 0x386E5E4B
    toastMessage.setTextColor(if (dark) 0xFFF0E6D8.toInt() else 0xFF241E19.toInt())
    toastActionBtn.setTextColor(if (dark) 0xFFE6D6C0.toInt() else 0xFF705B42.toInt())
    toastPill.background = liquidGlassPanel(toastTop, toastBot, context.dpF(20f), toastRimTop, toastRimBot, if (dark) 0x16E8DAC6 else 0x38FFFFFF, context.dpF(0.85f))
    toastPill.setTintedElevation(8f, fabShadow)

    rebuildRecentsList()
  }

  fun setRecentDocuments(list: List<SavedDocumentState>) {
    recents = list
    if (list.isEmpty()) {
      activeFilter = "All"
      if (searchExpanded || searchQuery.isNotEmpty()) collapseSearch()
    }
    updateScrollPadding()
    updateFabVisibility()
    rebuildRecentsList()
    if (!hasAnimatedInitialList && list.isNotEmpty()) {
      hasAnimatedInitialList = true
      recentsContainer.alpha = 0f
      recentsContainer.translationY = context.dpF(8f)
      recentsContainer.animate()
        .alpha(1f)
        .translationY(0f)
        .setDuration(200L)
        .setInterpolator(SnappyOutInterpolator)
        .start()
    }
  }

  fun refreshRelativeTimes() {
    if (recents.isNotEmpty() && System.currentTimeMillis() - lastListBuildMs >= 30_000L) {
      rebuildRecentsList()
    }
  }

  override fun onDetachedFromWindow() {
    super.onDetachedFromWindow()
    mainHandler.removeCallbacks(hideToastRunnable)
  }

  private fun clearSearchQuietly() {
    searchQuery = ""
    updatingSearchInternally = true
    searchInput.setText("")
    updatingSearchInternally = false
  }

  private fun categoryFor(ext: String): String =
    when (ext.lowercase()) {
      "pdf" -> "PDF"
      "docx", "doc", "rtf" -> "Docs"
      "pptx", "ppt" -> "Slides"
      "xlsx", "xlsm", "xls", "csv", "tsv" -> "Sheets"
      else -> "Text"
    }

  private fun formatInkFor(ext: String, dark: Boolean): FormatInk =
    when (ext.lowercase()) {
      "pdf" -> if (dark) {
        FormatInk(0xFFE6D6C0.toInt(), 0xFFD9C5A9.toInt(), 0x28B89F80)
      } else {
        FormatInk(0xFF6B5640.toInt(), 0xFF9C8468.toInt(), 0x1E9C8468)
      }
      "docx", "doc" -> if (dark) {
        FormatInk(0xFFA8C7FA.toInt(), 0xFF7AA7F5.toInt(), 0x223B82F6)
      } else {
        FormatInk(0xFF234B96.toInt(), 0xFF3262BA.toInt(), 0x142563EB)
      }
      "xlsx", "xlsm", "xls", "csv", "tsv" -> if (dark) {
        FormatInk(0xFF8AD8B6.toInt(), 0xFF5FC69A.toInt(), 0x2210B981)
      } else {
        FormatInk(0xFF1A6B4F.toInt(), 0xFF258563.toInt(), 0x14059669)
      }
      "pptx", "ppt" -> if (dark) {
        FormatInk(0xFFF3CA8C.toInt(), 0xFFE5AE5E.toInt(), 0x22D97706)
      } else {
        FormatInk(0xFF9A5512.toInt(), 0xFFC2701E.toInt(), 0x14D97706)
      }
      else -> if (dark) {
        FormatInk(0xFFCBB8EE.toInt(), 0xFFA890DA.toInt(), 0x228B5CF6)
      } else {
        FormatInk(0xFF5A3E8C.toInt(), 0xFF7252AD.toInt(), 0x147C3AED)
      }
    }

  private fun rebuildFilterChips(p: LibraryPalette, stroke1: Int) {
    val presentCategories = LinkedHashSet<String>()
    for (item in recents) presentCategories.add(categoryFor(item.extension))

    if (recents.size < 4 || presentCategories.size < 2) {
      activeFilter = "All"
      filterScroll.visibility = GONE
      return
    }
    if (activeFilter != "All" && activeFilter !in presentCategories) {
      activeFilter = "All"
    }

    filterRow.removeAllViews()
    val ordered = ArrayList<String>(presentCategories.size + 1)
    ordered.add("All")
    for (cat in listOf("PDF", "Docs", "Slides", "Sheets", "Text")) {
      if (cat in presentCategories) ordered.add(cat)
    }

    val chipGap = context.dp(7f)
    for ((idx, label) in ordered.withIndex()) {
      val selected = label == activeFilter
      val chip = TextView(context).apply {
        text = label
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        typeface = Typeface.create("sans-serif-medium", if (selected) Typeface.BOLD else Typeface.NORMAL)
        setTextColor(if (selected) p.activeChipText else p.textSecondary)
        setPadding(context.dp(12f), context.dp(5.5f), context.dp(12f), context.dp(5.5f))
        background = withRipple(
          roundRect(
            if (selected) p.activeChipBg else p.surfaceBg,
            context.dpF(13f),
            if (selected) Color.TRANSPARENT else p.surfaceBorder,
            stroke1,
          ),
          p.ripple,
        )
        isClickable = true
        attachPressScale(0.95f)
        setOnClickListener {
          if (activeFilter != label) {
            activeFilter = label
            rebuildRecentsList()
          }
        }
      }
      filterRow.addView(
        chip,
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
          if (idx > 0) marginStart = chipGap
        },
      )
    }
    filterScroll.visibility = VISIBLE
  }

  private fun rebuildRecentsList() {
    val p = if (darkTheme) DarkLibraryPalette else LightLibraryPalette
    val stroke1 = context.dp(1f).coerceAtLeast(1)

    val hasDocs = recents.isNotEmpty()
    controlsRow.visibility = if (hasDocs) VISIBLE else GONE
    clearAllBtn.visibility = if (recents.size >= 2) VISIBLE else GONE
    searchToggleBtn.visibility = if (recents.size >= 3 || searchExpanded) VISIBLE else GONE
    librarySummaryText.text = if (recents.size == 1) "1 document" else "${recents.size} documents"
    updateFabVisibility()

    rebuildFilterChips(p, stroke1)
    recentsContainer.removeAllViews()

    if (!hasDocs) {
      recentsContainer.addView(buildEmptyState(p))
      return
    }

    val q = searchQuery.trim()
    val filtered = recents.filter { item ->
      val matchCat = activeFilter == "All" || categoryFor(item.extension) == activeFilter
      val matchQuery = q.isEmpty() ||
        item.displayName.contains(q, ignoreCase = true) ||
        item.extension.contains(q, ignoreCase = true)
      matchCat && matchQuery
    }

    if (filtered.isEmpty()) {
      val emptyMsg = if (q.isNotEmpty()) {
        "No matches for \"$searchQuery\""
      } else {
        "No $activeFilter files yet"
      }
      recentsContainer.addView(buildQuietNotice(emptyMsg, p, stroke1))
      return
    }

    val nowMs = System.currentTimeMillis()
    lastListBuildMs = nowMs
    val isUnfiltered = q.isEmpty() && activeFilter == "All"

    // 1. Resume Spotlight Card for the #1 most recent document when browsing unfiltered
    var remaining = filtered
    if (isUnfiltered && filtered.isNotEmpty()) {
      val topDoc = filtered.first()
      addSectionLabel(if (topDoc.pinned) "PINNED  ·  CONTINUE" else "CONTINUE", p, topMarginDp = 2f)
      recentsContainer.addView(buildSpotlightCard(topDoc, nowMs, p, stroke1))
      remaining = filtered.drop(1)
    }

    if (remaining.isEmpty()) return

    // 2. Group remaining documents cleanly into Inset-Grouped Surfaces (Pinned / Today / Earlier)
    val startOfTodayMs = Calendar.getInstance().apply {
      set(Calendar.HOUR_OF_DAY, 0)
      set(Calendar.MINUTE, 0)
      set(Calendar.SECOND, 0)
      set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    val pinnedDocs = remaining.filter { it.pinned }
    val unpinnedDocs = remaining.filter { !it.pinned }
    val todayDocs = unpinnedDocs.filter { it.lastOpenedMs >= startOfTodayMs }
    val earlierDocs = unpinnedDocs.filter { it.lastOpenedMs < startOfTodayMs }

    if (pinnedDocs.isNotEmpty()) {
      addSectionLabel("PINNED", p, topMarginDp = 18f)
      recentsContainer.addView(buildGroupedCard(pinnedDocs, nowMs, p, stroke1))
    }

    if (todayDocs.isNotEmpty() && earlierDocs.isNotEmpty()) {
      addSectionLabel("TODAY", p, topMarginDp = 18f)
      recentsContainer.addView(buildGroupedCard(todayDocs, nowMs, p, stroke1))
      addSectionLabel("EARLIER", p, topMarginDp = 18f)
      recentsContainer.addView(buildGroupedCard(earlierDocs, nowMs, p, stroke1))
    } else if (unpinnedDocs.isNotEmpty()) {
      val header = if (todayDocs.isNotEmpty() && isUnfiltered) "TODAY" else if (isUnfiltered) "LIBRARY" else "RESULTS"
      addSectionLabel(header, p, topMarginDp = if (isUnfiltered || pinnedDocs.isNotEmpty()) 18f else 4f)
      recentsContainer.addView(buildGroupedCard(unpinnedDocs, nowMs, p, stroke1))
    }
  }

  private fun addSectionLabel(text: String, p: LibraryPalette, topMarginDp: Float) {
    val tv = TextView(context).apply {
      this.text = text
      setTextColor(p.textMuted)
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.8f)
      typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
      letterSpacing = 0.08f
    }
    recentsContainer.addView(
      tv,
      LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
        marginStart = context.dp(4f)
        topMargin = context.dp(topMarginDp)
        bottomMargin = context.dp(8f)
      },
    )
  }

  private fun buildSpotlightCard(
    item: SavedDocumentState,
    nowMs: Long,
    p: LibraryPalette,
    stroke1: Int,
  ): LinearLayout {
    val extUpper = item.extension.uppercase().ifBlank { "DOC" }.take(4)
    val ink = formatInkFor(item.extension, darkTheme)
    val isPdf = item.extension.equals("pdf", ignoreCase = true)
    val progressFrac = if (isPdf && item.totalPages > 0) {
      ((item.pageIndex + 1).toFloat() / item.totalPages.toFloat()).coerceIn(0.03f, 1f)
    } else {
      0f
    }

    val meta = buildString {
      if (isPdf && item.totalPages > 0) {
        val pct = (progressFrac * 100f).roundToInt().coerceIn(0, 100)
        append("Page ${item.pageIndex + 1} of ${item.totalPages}  ·  $pct%")
      } else {
        append("Saved position")
      }
      val rel = formatRelativeTime(item.lastOpenedMs, nowMs)
      if (rel.isNotEmpty()) append("  ·  ").append(rel)
    }

    return LinearLayout(context).apply {
      orientation = LinearLayout.VERTICAL
      background = withRipple(roundRect(p.surfaceBg, context.dpF(18f), p.spotlightBorder, stroke1), p.ripple)
      setTintedElevation(3f, if (darkTheme) 0x80000000.toInt() else 0x1F3A2F22)
      isClickable = true
      isLongClickable = true
      attachPressScale(0.986f)
      setOnClickListener { hideKeyboard(); onOpenRecent(item) }
      setOnLongClickListener {
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        showGlassToast(if (item.pinned) "Unpinned" else "Pinned", durationMs = 1500L)
        onTogglePin(item)
        true
      }

      val row = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(context.dp(15f), context.dp(15f), context.dp(8f), context.dp(13f))

        val pageBadge = MiniPageBadgeView(
          context = context,
          label = extUpper,
          paperBg = p.pagePaperBg,
          foldFill = p.pageFoldFill,
          strokeColor = p.pageStroke,
          inkColor = ink.ink,
          tintBand = ink.tintFill,
          textSp = 9.5f,
        )
        addView(pageBadge, LinearLayout.LayoutParams(context.dp(40f), context.dp(50f)))

        val textCol = LinearLayout(context).apply {
          orientation = LinearLayout.VERTICAL
        }
        val nameTv = TextView(context).apply {
          text = item.displayName
          setTextColor(p.textPrimary)
          setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.2f)
          typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
          letterSpacing = -0.01f
          maxLines = 2
          ellipsize = TextUtils.TruncateAt.END
          setLineSpacing(context.dpF(2f), 1f)
        }
        val subTv = TextView(context).apply {
          text = meta
          setTextColor(p.textSecondary)
          setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
          fontFeatureSettings = "tnum"
          maxLines = 1
          ellipsize = TextUtils.TruncateAt.END
        }
        textCol.addView(nameTv)
        textCol.addView(
          subTv,
          LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = context.dp(4f)
          },
        )
        addView(
          textCol,
          LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = context.dp(14f)
          },
        )

        val trashBtn = FrameLayout(context).apply {
          background = withRipple(roundRect(Color.TRANSPARENT, context.dpF(18f)), p.ripple)
          isClickable = true
          contentDescription = "Remove from history"
          setOnClickListener {
            showGlassToast("Removed", undoItem = item, durationMs = 3600L)
            onDeleteRecent(item)
          }
          val icon = VectorIconView(context, IconKind.TRASH, p.textMuted)
          addView(icon, LayoutParams(context.dp(16f), context.dp(16f), Gravity.CENTER))
        }
        addView(trashBtn, LinearLayout.LayoutParams(context.dp(36f), context.dp(36f)))
      }
      addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

      if (progressFrac > 0f) {
        val barH = context.dp(2.5f).coerceAtLeast(2)
        val track = LinearLayout(context).apply {
          orientation = LinearLayout.HORIZONTAL
          background = roundRect(p.progressTrack, barH.toFloat())
        }
        val fill = View(context).apply {
          background = roundRect(ink.bar, barH.toFloat())
        }
        val rem = View(context)
        track.addView(fill, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, progressFrac))
        track.addView(rem, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, (1f - progressFrac).coerceAtLeast(0.001f)))
        addView(
          track,
          LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, barH).apply {
            marginStart = context.dp(15f)
            marginEnd = context.dp(15f)
            bottomMargin = context.dp(12f)
          },
        )
      }
    }
  }

  /**
   * Unified inset-grouped card holding multiple documents separated by subtle 0.75dp inset hairlines.
   */
  private fun buildGroupedCard(
    items: List<SavedDocumentState>,
    nowMs: Long,
    p: LibraryPalette,
    stroke1: Int,
  ): LinearLayout {
    val card = LinearLayout(context).apply {
      orientation = LinearLayout.VERTICAL
      background = roundRect(p.surfaceBg, context.dpF(16f), p.surfaceBorder, stroke1)
      outlineProvider = object : ViewOutlineProvider() {
        override fun getOutline(view: View, outline: android.graphics.Outline) {
          outline.setRoundRect(0, 0, view.width, view.height, context.dpF(16f))
        }
      }
      clipToOutline = true
    }

    val dividerH = context.dp(0.75f).coerceAtLeast(1)
    for ((idx, item) in items.withIndex()) {
      if (idx > 0) {
        val divider = View(context).apply { setBackgroundColor(p.dividerColor) }
        card.addView(
          divider,
          LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dividerH).apply {
            marginStart = context.dp(60f)
            marginEnd = context.dp(14f)
          },
        )
      }
      card.addView(buildGroupedRow(item, nowMs, p))
    }
    return card
  }

  private fun buildGroupedRow(
    item: SavedDocumentState,
    nowMs: Long,
    p: LibraryPalette,
  ): LinearLayout {
    val extUpper = item.extension.uppercase().ifBlank { "DOC" }.take(4)
    val ink = formatInkFor(item.extension, darkTheme)
    val isPdf = item.extension.equals("pdf", ignoreCase = true)
    val progressFrac = if (isPdf && item.totalPages > 0) {
      ((item.pageIndex + 1).toFloat() / item.totalPages.toFloat()).coerceIn(0.03f, 1f)
    } else {
      0f
    }

    val meta = buildString {
      if (isPdf && item.totalPages > 0) {
        append("p. ${item.pageIndex + 1} / ${item.totalPages}")
      } else {
        append("Saved")
      }
      val rel = formatRelativeTime(item.lastOpenedMs, nowMs)
      if (rel.isNotEmpty()) append("  ·  ").append(rel)
    }

    return LinearLayout(context).apply {
      orientation = LinearLayout.HORIZONTAL
      gravity = Gravity.CENTER_VERTICAL
      background = withRipple(roundRect(Color.TRANSPARENT, 0f), p.ripple)
      setPadding(context.dp(14f), context.dp(11f), context.dp(6f), context.dp(11f))
      isClickable = true
      isLongClickable = true
      setOnClickListener { hideKeyboard(); onOpenRecent(item) }
      setOnLongClickListener {
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        showGlassToast(if (item.pinned) "Unpinned" else "Pinned", durationMs = 1500L)
        onTogglePin(item)
        true
      }

      val pageBadge = MiniPageBadgeView(
        context = context,
        label = extUpper,
        paperBg = p.pagePaperBg,
        foldFill = p.pageFoldFill,
        strokeColor = p.pageStroke,
        inkColor = ink.ink,
        tintBand = ink.tintFill,
      )
      addView(pageBadge, LinearLayout.LayoutParams(context.dp(32f), context.dp(40f)))

      val textCol = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
      }
      val nameTv = TextView(context).apply {
        text = item.displayName
        setTextColor(p.textPrimary)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
      }
      val subTv = TextView(context).apply {
        text = meta
        setTextColor(p.textSecondary)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.6f)
        fontFeatureSettings = "tnum"
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
      }
      textCol.addView(nameTv)
      textCol.addView(
        subTv,
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
          topMargin = context.dp(2f)
        },
      )

      if (progressFrac > 0f) {
        val barH = context.dp(1.75f).coerceAtLeast(2)
        val track = LinearLayout(context).apply {
          orientation = LinearLayout.HORIZONTAL
          background = roundRect(p.progressTrack, barH.toFloat())
        }
        val fill = View(context).apply {
          background = roundRect(ink.bar, barH.toFloat())
        }
        val rem = View(context)
        track.addView(fill, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, progressFrac))
        track.addView(rem, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, (1f - progressFrac).coerceAtLeast(0.001f)))
        textCol.addView(
          track,
          LinearLayout.LayoutParams(context.dp(84f), barH).apply {
            topMargin = context.dp(5f)
          },
        )
      }

      addView(
        textCol,
        LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
          marginStart = context.dp(14f)
        },
      )

      val trashBtn = FrameLayout(context).apply {
        background = withRipple(roundRect(Color.TRANSPARENT, context.dpF(18f)), p.ripple)
        isClickable = true
        contentDescription = "Remove from history"
        setOnClickListener {
          showGlassToast("Removed", undoItem = item, durationMs = 3600L)
          onDeleteRecent(item)
        }
        val icon = VectorIconView(context, IconKind.TRASH, p.textMuted)
        addView(icon, LayoutParams(context.dp(15.5f), context.dp(15.5f), Gravity.CENTER))
      }
      addView(trashBtn, LinearLayout.LayoutParams(context.dp(36f), context.dp(36f)))
    }
  }

  private fun buildEmptyState(p: LibraryPalette): LinearLayout =
    LinearLayout(context).apply {
      orientation = LinearLayout.VERTICAL
      gravity = Gravity.CENTER_HORIZONTAL
      setPadding(context.dp(20f), context.dp(88f), context.dp(20f), context.dp(32f))

      val mark = ImageView(context).apply {
        setImageResource(R.drawable.rh_logo)
        scaleType = ImageView.ScaleType.CENTER_CROP
        contentDescription = "RH-Reader"
        outlineProvider = object : ViewOutlineProvider() {
          override fun getOutline(view: View, outline: android.graphics.Outline) {
            outline.setRoundRect(0, 0, view.width, view.height, context.dpF(16f))
          }
        }
        clipToOutline = true
      }
      addView(mark, LinearLayout.LayoutParams(context.dp(60f), context.dp(60f)))

      val heading = TextView(context).apply {
        text = "No documents yet"
        setTextColor(p.textPrimary)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        letterSpacing = -0.015f
      }
      addView(
        heading,
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
          topMargin = context.dp(18f)
        },
      )

      val caption = TextView(context).apply {
        text = "PDF, Word, PowerPoint, Excel, Markdown, and text files open offline and save your place automatically."
        setTextColor(p.textSecondary)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
        gravity = Gravity.CENTER
        setLineSpacing(context.dpF(4f), 1f)
      }
      addView(
        caption,
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
          topMargin = context.dp(8f)
          marginStart = context.dp(12f)
          marginEnd = context.dp(12f)
        },
      )

      val openBtn = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        setPadding(context.dp(22f), context.dp(13f), context.dp(24f), context.dp(13f))
        val topFill = if (darkTheme) 0xF2EADCC8.toInt() else 0xF2EDE3D4.toInt()
        val botFill = if (darkTheme) 0xF5DAC7AD.toInt() else 0xF5DFD2BE.toInt()
        background = withRipple(
          liquidGlassPanel(topFill, botFill, context.dpF(24f), 0xCCFFFDF9.toInt(), 0x366E5E4B, 0x3CFFFFFF, context.dpF(0.9f)),
          0x245C4D3C,
        )
        setTintedElevation(8f, if (darkTheme) 0xCC000000.toInt() else 0x343A2F22)
        isClickable = true
        attachPressScale(0.96f)
        setOnClickListener {
          performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
          hideKeyboard()
          onPickDocument()
        }

        val icon = VectorIconView(context, IconKind.FOLDER_OPEN, espressoOnBeige)
        addView(icon, LinearLayout.LayoutParams(context.dp(18f), context.dp(18f)))

        val lbl = TextView(context).apply {
          text = "Open Document"
          setTextColor(espressoOnBeige)
          setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
          typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        }
        addView(
          lbl,
          LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            marginStart = context.dp(9f)
          },
        )
      }
      addView(
        openBtn,
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
          topMargin = context.dp(24f)
        },
      )
    }

  private fun buildQuietNotice(text: String, p: LibraryPalette, stroke1: Int): TextView =
    TextView(context).apply {
      this.text = text
      setTextColor(p.textSecondary)
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
      gravity = Gravity.CENTER
      setPadding(context.dp(18f), context.dp(26f), context.dp(18f), context.dp(26f))
      background = roundRect(p.surfaceBg, context.dpF(14f), p.surfaceBorder, stroke1)
    }

  fun hideKeyboard() {
    val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
    imm?.hideSoftInputFromWindow(windowToken, 0)
    searchInput.clearFocus()
  }

  private fun formatRelativeTime(timestampMs: Long, nowMs: Long): String {
    if (timestampMs <= 0L) return ""
    val diffSec = ((nowMs - timestampMs) / 1000L).coerceAtLeast(0L)
    return when {
      diffSec < 60L -> "Just now"
      diffSec < 3600L -> "${diffSec / 60L}m ago"
      diffSec < 86_400L -> "${diffSec / 3600L}h ago"
      diffSec < 172_800L -> "Yesterday"
      diffSec < 2_592_000L -> "${diffSec / 86_400L}d ago"
      else -> "${diffSec / 2_592_000L}mo ago"
    }
  }
}
