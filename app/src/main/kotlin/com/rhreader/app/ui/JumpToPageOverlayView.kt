package com.rhreader.app.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.TextWatcher
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.rhreader.app.ReadingMode
import kotlin.math.roundToInt

/** Draws subtle vertical bookmark markers along the PDF scrubber track. */
private class BookmarkTicksView(context: Context) : View(context) {
  private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG)
  private var totalPages = 1
  private var bookmarks: List<Int> = emptyList()
  private val tickW = context.dpF(2.2f).coerceAtLeast(2f)

  fun setData(total: Int, pagesZeroBased: List<Int>, color: Int) {
    totalPages = total.coerceAtLeast(1)
    bookmarks = pagesZeroBased
    tickPaint.color = color
    invalidate()
  }

  override fun onDraw(canvas: Canvas) {
    if (bookmarks.isEmpty() || totalPages <= 1 || width <= 0 || height <= 0) return
    val w = width.toFloat()
    val h = height.toFloat()
    val denom = (totalPages - 1).toFloat()
    for (p in bookmarks) {
      if (p !in 0 until totalPages) continue
      val x = ((p.toFloat() / denom) * w).coerceIn(tickW, w - tickW)
      canvas.drawRoundRect(x - tickW * 0.5f, 0f, x + tickW * 0.5f, h, tickW * 0.5f, tickW * 0.5f, tickPaint)
    }
  }
}

/**
 * Unified floating bottom-docked Liquid Glass Navigation & Tools Sheet:
 * - Row 1 (drag handle + title bar): Document filename + quiet Bookmark / Share icons
 * - Row 2 (primary bar): Single-line tabular counter + Scroll/Single or A-/100%/A+ switcher
 * - PDF mode: Scrubber with bookmark ticks, 1-gesture scrub-release, saved bookmark chips, numeric jump
 * - Office / Markdown / Text mode: Native zero-dep Find-in-Document with live match stepping
 */
@SuppressLint("ClickableViewAccessibility")
internal class JumpToPageOverlayView(
  context: Context,
  private val onDismiss: () -> Unit,
  private val onJumpToPage: (Int) -> Unit,
  private val onToggleSinglePageMode: () -> Unit,
  private val onToggleBookmark: (pageZeroBased: Int) -> List<Int>,
  private val onShareDocument: () -> Unit,
  private val onFindQuery: (query: String, onResult: (active: Int, total: Int) -> Unit) -> Unit,
  private val onFindStep: (forward: Boolean) -> Unit,
  private val onClearFind: () -> Unit,
  private val onFindActiveChanged: (active: Boolean) -> Unit,
  private val onAdjustTextZoom: (deltaPercent: Int) -> Int,
) : FrameLayout(context) {

  private val accentSand = 0xFF9C8468.toInt()
  private val accentBeige = 0xFFE6D6C0.toInt()
  private val espressoOnBeige = 0xFF241E19.toInt()
  private val dismissThresholdPx = context.dpF(56f)

  private val sheet: LinearLayout
  private val dragZone: LinearLayout
  private val handleBar: View
  private val docTitleView: TextView
  private val bookmarkBtn: FrameLayout
  private val bookmarkIcon: VectorIconView
  private val shareBtn: FrameLayout
  private val shareIcon: VectorIconView

  private val counterView: TextView
  private val segmentTrack: LinearLayout
  private val segScrollBtn: TextView
  private val segSingleBtn: TextView
  private val textScaleGroup: LinearLayout
  private val textMinusBtn: TextView
  private val textScaleLabel: TextView
  private val textPlusBtn: TextView

  // PDF section
  private val pdfSection: LinearLayout
  private val scrubContainer: FrameLayout
  private val scrubTrack: FrameLayout
  private val scrubFill: View
  private val bookmarkTicks: BookmarkTicksView
  private val scrubThumb: View
  private val thumbSizePx = context.dp(18f)
  private val bookmarksScroll: HorizontalScrollView
  private val bookmarksRow: LinearLayout
  private val pdfActionRow: LinearLayout
  private val inputField: EditText
  private val goButton: FrameLayout
  private val goIcon: VectorIconView
  private val returnChip: TextView

  // Document Find section (Office / Markdown / Text / Slides)
  private val docFindSection: LinearLayout
  private val findBar: LinearLayout
  private val findIcon: VectorIconView
  private val findInput: EditText
  private val findCountLabel: TextView
  private val findPrevBtn: FrameLayout
  private val findPrevIcon: VectorIconView
  private val findNextBtn: FrameLayout
  private val findNextIcon: VectorIconView
  private val findClearBtn: FrameLayout
  private val findClearIcon: VectorIconView

  private var isPdfSheet = true
  private var isSlideDeckSheet = false
  private var totalPages = 1
  private var initialPageOnOpen = 1
  private var selectedPage = 1
  private var docProgressPct = 0
  private var slideTotalCount = 0
  private var docTextZoomPct = 100
  private var scrubChangedPage = false
  private var returnTargetPage: Int? = null
  private var singlePageActive = false
  private var currentMode = ReadingMode.WHITE
  private var currentBookmarks: List<Int> = emptyList()
  private var updatingTextInternally = false
  private var leftInsetPx = 0
  private var topInsetPx = 0
  private var rightInsetPx = 0
  private var bottomImeInsetPx = 0
  private var isDismissing = false
  private var findActive = false

  private var sheetDragStartRawY = 0f
  private var sheetDragOffsetY = 0f

  init {
    setBackgroundColor(0x47000000)
    isClickable = true
    setOnClickListener { dismissOverlay() }

    sheet = LinearLayout(context).apply {
      orientation = LinearLayout.VERTICAL
      setPadding(context.dp(18f), context.dp(10f), context.dp(18f), context.dp(16f))
      isClickable = true
    }

    // Physical swipe-down-to-dismiss handle zone
    dragZone = LinearLayout(context).apply {
      orientation = LinearLayout.VERTICAL
      gravity = Gravity.CENTER_HORIZONTAL
      setPadding(0, context.dp(2f), 0, context.dp(8f))
      setOnTouchListener { _, ev ->
        if (isDismissing) return@setOnTouchListener false
        when (ev.actionMasked) {
          MotionEvent.ACTION_DOWN -> {
            sheet.animate().cancel()
            this@JumpToPageOverlayView.animate().cancel()
            sheetDragStartRawY = ev.rawY
            sheetDragOffsetY = 0f
            true
          }
          MotionEvent.ACTION_MOVE -> {
            val rawDy = ev.rawY - sheetDragStartRawY
            sheetDragOffsetY = if (rawDy >= 0f) rawDy else rawDy * 0.22f
            sheet.translationY = sheetDragOffsetY
            val fadeFrac = (1f - (sheetDragOffsetY / (dismissThresholdPx * 2.8f)).coerceIn(0f, 0.7f))
            this@JumpToPageOverlayView.alpha = fadeFrac
            true
          }
          MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
            if (sheetDragOffsetY >= dismissThresholdPx) {
              dismissOverlay()
            } else {
              sheet.animate().translationY(0f).setDuration(190L).setInterpolator(SnappyOutInterpolator).start()
              this@JumpToPageOverlayView.animate().alpha(1f).setDuration(150L).setInterpolator(SnappyOutInterpolator).start()
            }
            true
          }
          else -> false
        }
      }
    }

    handleBar = View(context)
    dragZone.addView(
      handleBar,
      LinearLayout.LayoutParams(context.dp(34f), context.dp(3.5f).coerceAtLeast(3)).apply {
        gravity = Gravity.CENTER_HORIZONTAL
      },
    )
    sheet.addView(dragZone, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

    val sheetBody = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    val sheetScroll = ScrollView(context).apply {
      isVerticalScrollBarEnabled = false
      overScrollMode = OVER_SCROLL_IF_CONTENT_SCROLLS
      addView(sheetBody, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }
    sheet.addView(sheetScroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

    // Row 1: Quiet document filename on left + subtle utility icons (Bookmark / Share) on right
    val titleToolsRow = LinearLayout(context).apply {
      orientation = LinearLayout.HORIZONTAL
      gravity = Gravity.CENTER_VERTICAL
    }

    docTitleView = TextView(context).apply {
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
      typeface = TypefaceMedium
      maxLines = 1
      ellipsize = TextUtils.TruncateAt.MIDDLE
    }
    titleToolsRow.addView(
      docTitleView,
      LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
        marginEnd = context.dp(8f)
      },
    )

    bookmarkIcon = VectorIconView(context, IconKind.BOOKMARK)
    bookmarkBtn = FrameLayout(context).apply {
      isClickable = true
      contentDescription = "Bookmark page"
      attachPressScale(0.9f)
      addView(bookmarkIcon, LayoutParams(context.dp(16.5f), context.dp(16.5f), Gravity.CENTER))
      setOnClickListener {
        triggerHaptic(HapticFeedbackConstants.CLOCK_TICK)
        currentBookmarks = onToggleBookmark(selectedPage - 1)
        updateBookmarkUi()
      }
    }
    titleToolsRow.addView(bookmarkBtn, LinearLayout.LayoutParams(context.dp(32f), context.dp(32f)))

    shareIcon = VectorIconView(context, IconKind.SHARE)
    shareBtn = FrameLayout(context).apply {
      isClickable = true
      contentDescription = "Share document"
      attachPressScale(0.9f)
      addView(shareIcon, LayoutParams(context.dp(16f), context.dp(16f), Gravity.CENTER))
      setOnClickListener {
        triggerHaptic(HapticFeedbackConstants.CLOCK_TICK)
        onShareDocument()
      }
    }
    titleToolsRow.addView(
      shareBtn,
      LinearLayout.LayoutParams(context.dp(32f), context.dp(32f)).apply {
        marginStart = context.dp(2f)
      },
    )
    sheetBody.addView(
      titleToolsRow,
      LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
        bottomMargin = context.dp(6f)
      },
    )

    // Row 2: Crisp single-line counter on left + Scroll/Single or Text Scale switcher on right (never wraps!)
    val headerRow = LinearLayout(context).apply {
      orientation = LinearLayout.HORIZONTAL
      gravity = Gravity.CENTER_VERTICAL
    }

    counterView = TextView(context).apply {
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 18.5f)
      typeface = TypefaceSansNormal
      fontFeatureSettings = "tnum"
      letterSpacing = -0.015f
      maxLines = 1
      ellipsize = TextUtils.TruncateAt.END
    }
    headerRow.addView(
      counterView,
      LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
        marginEnd = context.dp(8f)
      },
    )

    segmentTrack = LinearLayout(context).apply {
      orientation = LinearLayout.HORIZONTAL
      gravity = Gravity.CENTER_VERTICAL
      val p = context.dp(2.5f).coerceAtLeast(2)
      setPadding(p, p, p, p)
    }
    segScrollBtn = TextView(context).apply {
      text = "Scroll"
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.4f)
      typeface = TypefaceMedium
      setPadding(context.dp(10.5f), context.dp(5f), context.dp(10.5f), context.dp(5f))
      isClickable = true
      setOnClickListener {
        if (singlePageActive) {
          triggerHaptic(HapticFeedbackConstants.CLOCK_TICK)
          singlePageActive = false
          updateSegmentAppearance()
          onToggleSinglePageMode()
        }
      }
    }
    segSingleBtn = TextView(context).apply {
      text = "Single"
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.4f)
      typeface = TypefaceMedium
      setPadding(context.dp(10.5f), context.dp(5f), context.dp(10.5f), context.dp(5f))
      isClickable = true
      setOnClickListener {
        if (!singlePageActive) {
          triggerHaptic(HapticFeedbackConstants.CLOCK_TICK)
          singlePageActive = true
          updateSegmentAppearance()
          onToggleSinglePageMode()
        }
      }
    }
    segmentTrack.addView(segScrollBtn)
    segmentTrack.addView(segSingleBtn)
    headerRow.addView(segmentTrack)

    textScaleGroup = LinearLayout(context).apply {
      orientation = LinearLayout.HORIZONTAL
      gravity = Gravity.CENTER_VERTICAL
      val p = context.dp(2.5f).coerceAtLeast(2)
      setPadding(p, p, p, p)
      visibility = GONE
    }
    textMinusBtn = TextView(context).apply {
      text = "A-"
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
      typeface = TypefaceMediumBold
      setPadding(context.dp(9.5f), context.dp(4.5f), context.dp(9.5f), context.dp(4.5f))
      isClickable = true
      attachPressScale(0.92f)
      setOnClickListener {
        triggerHaptic(HapticFeedbackConstants.CLOCK_TICK)
        docTextZoomPct = onAdjustTextZoom(-10)
        textScaleLabel.text = "$docTextZoomPct%"
      }
    }
    textScaleLabel = TextView(context).apply {
      text = "100%"
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
      typeface = TypefaceMedium
      fontFeatureSettings = "tnum"
      setPadding(context.dp(5f), 0, context.dp(5f), 0)
    }
    textPlusBtn = TextView(context).apply {
      text = "A+"
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
      typeface = TypefaceMediumBold
      setPadding(context.dp(9.5f), context.dp(4.5f), context.dp(9.5f), context.dp(4.5f))
      isClickable = true
      attachPressScale(0.92f)
      setOnClickListener {
        triggerHaptic(HapticFeedbackConstants.CLOCK_TICK)
        docTextZoomPct = onAdjustTextZoom(10)
        textScaleLabel.text = "$docTextZoomPct%"
      }
    }
    textScaleGroup.addView(textMinusBtn)
    textScaleGroup.addView(textScaleLabel)
    textScaleGroup.addView(textPlusBtn)
    headerRow.addView(textScaleGroup)

    sheetBody.addView(headerRow)

    // ==================== PDF SECTION ====================
    pdfSection = LinearLayout(context).apply {
      orientation = LinearLayout.VERTICAL
    }

    scrubContainer = FrameLayout(context)
    scrubTrack = FrameLayout(context)
    scrubFill = View(context)
    scrubTrack.addView(scrubFill, LayoutParams(context.dp(8f), LayoutParams.MATCH_PARENT))
    bookmarkTicks = BookmarkTicksView(context)
    scrubTrack.addView(bookmarkTicks, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    scrubContainer.addView(
      scrubTrack,
      LayoutParams(LayoutParams.MATCH_PARENT, context.dp(5f), Gravity.CENTER_VERTICAL),
    )
    scrubThumb = View(context).apply { elevation = context.dpF(3f) }
    scrubContainer.addView(scrubThumb, LayoutParams(thumbSizePx, thumbSizePx, Gravity.CENTER_VERTICAL))
    scrubContainer.setOnTouchListener { v, ev ->
      when (ev.actionMasked) {
        MotionEvent.ACTION_DOWN -> {
          scrubChangedPage = false
          scrubThumb.animate().scaleX(1.24f).scaleY(1.24f).setDuration(90L)
            .setInterpolator(SnappyOutInterpolator).start()
          updatePageFromScrubX(v, ev.x)
          true
        }
        MotionEvent.ACTION_MOVE -> {
          updatePageFromScrubX(v, ev.x)
          true
        }
        MotionEvent.ACTION_UP -> {
          scrubThumb.animate().scaleX(1f).scaleY(1f).setDuration(140L)
            .setInterpolator(SnappyOutInterpolator).start()
          if (scrubChangedPage && selectedPage != initialPageOnOpen) {
            submit()
          }
          true
        }
        MotionEvent.ACTION_CANCEL -> {
          scrubThumb.animate().scaleX(1f).scaleY(1f).setDuration(140L)
            .setInterpolator(SnappyOutInterpolator).start()
          true
        }
        else -> true
      }
    }
    scrubTrack.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updateScrubFill() }
    pdfSection.addView(
      scrubContainer,
      LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, context.dp(36f)).apply {
        topMargin = context.dp(8f)
      },
    )

    // Saved bookmarks horizontal strip (visible only when 1+ bookmarks exist)
    bookmarksRow = LinearLayout(context).apply {
      orientation = LinearLayout.HORIZONTAL
      gravity = Gravity.CENTER_VERTICAL
    }
    bookmarksScroll = HorizontalScrollView(context).apply {
      isHorizontalScrollBarEnabled = false
      visibility = GONE
      addView(bookmarksRow, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
    }
    pdfSection.addView(
      bookmarksScroll,
      LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
        topMargin = context.dp(4f)
        bottomMargin = context.dp(4f)
      },
    )

    // Numeric page input + return chip + Go arrow
    pdfActionRow = LinearLayout(context).apply {
      orientation = LinearLayout.HORIZONTAL
      gravity = Gravity.CENTER_VERTICAL
    }
    inputField = EditText(context).apply {
      hint = "Page number"
      inputType = InputType.TYPE_CLASS_NUMBER
      imeOptions = EditorInfo.IME_ACTION_GO
      isSingleLine = true
      setSelectAllOnFocus(true)
      filters = arrayOf(InputFilter.LengthFilter(6))
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
      typeface = TypefaceMedium
      fontFeatureSettings = "tnum"
      val ph = context.dp(14f)
      val pv = context.dp(10f)
      setPadding(ph, pv, ph, pv)
      setOnEditorActionListener { _, actionId, _ ->
        if (actionId == EditorInfo.IME_ACTION_GO || actionId == EditorInfo.IME_ACTION_DONE) {
          submit()
          false
        } else {
          false
        }
      }
      addTextChangedListener(object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
        override fun afterTextChanged(s: Editable?) {
          if (updatingTextInternally) return
          s?.toString()?.trim()?.toIntOrNull()?.let { n ->
            selectedPage = n.coerceIn(1, totalPages)
            updateScrubFill()
            updateBookmarkUi()
          }
        }
      })
    }
    pdfActionRow.addView(inputField, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

    returnChip = TextView(context).apply {
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
      typeface = TypefaceMedium
      fontFeatureSettings = "tnum"
      setPadding(context.dp(12f), context.dp(10f), context.dp(12f), context.dp(10f))
      isClickable = true
      attachPressScale(0.95f)
      visibility = GONE
      setOnClickListener {
        val target = returnTargetPage ?: return@setOnClickListener
        triggerHaptic(HapticFeedbackConstants.CLOCK_TICK)
        completeJumpAndClose(target)
      }
    }
    pdfActionRow.addView(
      returnChip,
      LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
        marginStart = context.dp(8f)
      },
    )

    goButton = FrameLayout(context).apply {
      isClickable = true
      contentDescription = "Go to page"
      attachPressScale(0.94f)
      setOnClickListener { submit() }
    }
    goIcon = VectorIconView(context, IconKind.ARROW_RIGHT, espressoOnBeige)
    goButton.addView(goIcon, LayoutParams(context.dp(18f), context.dp(18f), Gravity.CENTER))
    pdfActionRow.addView(
      goButton,
      LinearLayout.LayoutParams(context.dp(44f), context.dp(40f)).apply {
        marginStart = context.dp(8f)
      },
    )
    pdfSection.addView(
      pdfActionRow,
      LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
        topMargin = context.dp(6f)
      },
    )
    sheetBody.addView(pdfSection, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

    // ==================== DOCUMENT FIND SECTION (Office / Markdown / Text) ====================
    docFindSection = LinearLayout(context).apply {
      orientation = LinearLayout.VERTICAL
      visibility = GONE
    }
    findBar = LinearLayout(context).apply {
      orientation = LinearLayout.HORIZONTAL
      gravity = Gravity.CENTER_VERTICAL
      setPadding(context.dp(12f), context.dp(5f), context.dp(6f), context.dp(5f))
    }
    findIcon = VectorIconView(context, IconKind.SEARCH)
    findBar.addView(findIcon, LinearLayout.LayoutParams(context.dp(16f), context.dp(16f)))

    findInput = EditText(context).apply {
      hint = "Find in document"
      background = null
      isSingleLine = true
      imeOptions = EditorInfo.IME_ACTION_SEARCH
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
      setPadding(context.dp(9f), context.dp(6f), context.dp(6f), context.dp(6f))
      setOnEditorActionListener { _, actionId, _ ->
        if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE) {
          hideKeyboard()
          onFindStep(true)
          false
        } else {
          false
        }
      }
      addTextChangedListener(object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
        override fun afterTextChanged(s: Editable?) {
          if (updatingTextInternally) return
          val q = s?.toString()?.trim().orEmpty()
          val nowActive = q.isNotEmpty()
          if (findActive != nowActive) {
            findActive = nowActive
            this@JumpToPageOverlayView.setBackgroundColor(if (nowActive) 0x16000000 else 0x47000000)
            onFindActiveChanged(nowActive)
          }
          findClearBtn.visibility = if (nowActive) VISIBLE else GONE
          if (!nowActive) {
            findCountLabel.visibility = GONE
            findPrevBtn.visibility = GONE
            findNextBtn.visibility = GONE
            onClearFind()
          } else {
            onFindQuery(q) { active, total ->
              findCountLabel.text = if (total > 0) "$active/$total" else "0"
              findCountLabel.visibility = VISIBLE
              findPrevBtn.visibility = if (total > 1) VISIBLE else GONE
              findNextBtn.visibility = if (total > 1) VISIBLE else GONE
            }
          }
        }
      })
    }
    findBar.addView(findInput, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

    findCountLabel = TextView(context).apply {
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
      typeface = TypefaceMedium
      fontFeatureSettings = "tnum"
      setPadding(context.dp(4f), 0, context.dp(4f), 0)
      visibility = GONE
    }
    findBar.addView(findCountLabel)

    findPrevIcon = VectorIconView(context, IconKind.CHEVRON_UP)
    findPrevBtn = FrameLayout(context).apply {
      isClickable = true
      contentDescription = "Previous match"
      visibility = GONE
      addView(findPrevIcon, LayoutParams(context.dp(16f), context.dp(16f), Gravity.CENTER))
      setOnClickListener {
        triggerHaptic(HapticFeedbackConstants.CLOCK_TICK)
        hideKeyboard()
        onFindStep(false)
      }
    }
    findBar.addView(findPrevBtn, LinearLayout.LayoutParams(context.dp(32f), context.dp(32f)))

    findNextIcon = VectorIconView(context, IconKind.CHEVRON_DOWN)
    findNextBtn = FrameLayout(context).apply {
      isClickable = true
      contentDescription = "Next match"
      visibility = GONE
      addView(findNextIcon, LayoutParams(context.dp(16f), context.dp(16f), Gravity.CENTER))
      setOnClickListener {
        triggerHaptic(HapticFeedbackConstants.CLOCK_TICK)
        hideKeyboard()
        onFindStep(true)
      }
    }
    findBar.addView(findNextBtn, LinearLayout.LayoutParams(context.dp(32f), context.dp(32f)))

    findClearIcon = VectorIconView(context, IconKind.CLOSE)
    findClearBtn = FrameLayout(context).apply {
      isClickable = true
      contentDescription = "Clear search"
      visibility = GONE
      addView(findClearIcon, LayoutParams(context.dp(15f), context.dp(15f), Gravity.CENTER))
      setOnClickListener { clearFindFieldQuietly() }
    }
    findBar.addView(findClearBtn, LinearLayout.LayoutParams(context.dp(30f), context.dp(30f)))

    docFindSection.addView(
      findBar,
      LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
        topMargin = context.dp(10f)
      },
    )
    sheetBody.addView(docFindSection, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

    addView(
      sheet,
      LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL),
    )
    updateOuterPadding()
    visibility = GONE
  }

  private fun clearFindFieldQuietly() {
    updatingTextInternally = true
    findInput.setText("")
    updatingTextInternally = false
    findCountLabel.visibility = GONE
    findPrevBtn.visibility = GONE
    findNextBtn.visibility = GONE
    findClearBtn.visibility = GONE
    if (findActive) {
      findActive = false
      setBackgroundColor(0x47000000)
      onFindActiveChanged(false)
    }
    onClearFind()
  }

  private fun updatePageFromScrubX(v: View, x: Float) {
    val w = v.width.toFloat().coerceAtLeast(1f)
    val f = (x / w).coerceIn(0f, 1f)
    val page = (1 + (f * (totalPages - 1)).roundToInt()).coerceIn(1, totalPages)
    if (page != selectedPage) {
      selectedPage = page
      scrubChangedPage = true
      v.triggerHaptic(HapticFeedbackConstants.CLOCK_TICK)
      if (isPdfSheet) setTextQuietly(page.toString())
      updateScrubFill()
      if (isPdfSheet) updateBookmarkUi()
    }
  }

  fun showPdf(
    currentPageOneBased: Int,
    total: Int,
    readingMode: ReadingMode,
    singlePageMode: Boolean = false,
    previousPageOneBased: Int? = null,
    documentTitle: String? = null,
    bookmarksZeroBased: List<Int> = emptyList(),
    canShare: Boolean = true,
  ) {
    isPdfSheet = true
    isSlideDeckSheet = false
    isDismissing = false
    findActive = false
    setBackgroundColor(0x47000000)

    totalPages = total.coerceAtLeast(1)
    selectedPage = currentPageOneBased.coerceIn(1, totalPages)
    initialPageOnOpen = selectedPage
    scrubChangedPage = false
    singlePageActive = singlePageMode
    currentBookmarks = bookmarksZeroBased

    setTitleText(documentTitle)

    val multiPage = totalPages > 1
    bookmarkBtn.visibility = VISIBLE
    shareBtn.visibility = if (canShare) VISIBLE else GONE
    segmentTrack.visibility = if (multiPage) VISIBLE else GONE
    textScaleGroup.visibility = GONE
    pdfSection.visibility = VISIBLE
    docFindSection.visibility = GONE

    scrubContainer.visibility = if (multiPage) VISIBLE else GONE
    pdfActionRow.visibility = if (multiPage) VISIBLE else GONE

    val validReturn = previousPageOneBased?.takeIf { it in 1..totalPages && it != selectedPage }
    returnTargetPage = validReturn
    if (validReturn != null) {
      returnChip.text = "↩ p. $validReturn"
      returnChip.visibility = VISIBLE
    } else {
      returnChip.visibility = GONE
    }

    setTextQuietly(selectedPage.toString())
    applyReadingMode(readingMode)
    updateBookmarkUi()
    animateSheetIn()
    post { updateScrubFill() }
  }

  fun showDocument(
    progressFraction: Float,
    readingMode: ReadingMode,
    isSlideDeck: Boolean,
    singlePageMode: Boolean,
    textZoomPercent: Int,
    documentTitle: String? = null,
    canShare: Boolean = true,
    currentSlideOneBased: Int = 0,
    totalSlides: Int = 0,
  ) {
    isPdfSheet = false
    isSlideDeckSheet = isSlideDeck
    isDismissing = false
    findActive = false
    setBackgroundColor(0x47000000)

    val multiSlide = isSlideDeck && totalSlides > 1
    slideTotalCount = totalSlides
    totalPages = totalSlides.coerceAtLeast(1)
    selectedPage = if (totalSlides > 0) currentSlideOneBased.coerceIn(1, totalPages) else 1
    initialPageOnOpen = selectedPage
    scrubChangedPage = false
    currentBookmarks = emptyList()
    docProgressPct = (progressFraction.coerceIn(0f, 1f) * 100f).roundToInt()
    singlePageActive = singlePageMode
    docTextZoomPct = textZoomPercent.coerceIn(80, 150)
    textScaleLabel.text = "$docTextZoomPct%"

    setTitleText(documentTitle)

    bookmarkBtn.visibility = GONE
    shareBtn.visibility = if (canShare) VISIBLE else GONE
    segmentTrack.visibility = if (isSlideDeck) VISIBLE else GONE
    textScaleGroup.visibility = if (isSlideDeck) GONE else VISIBLE
    pdfSection.visibility = if (multiSlide) VISIBLE else GONE
    scrubContainer.visibility = if (multiSlide) VISIBLE else GONE
    bookmarksScroll.visibility = GONE
    pdfActionRow.visibility = GONE
    docFindSection.visibility = VISIBLE

    updatingTextInternally = true
    findInput.setText("")
    updatingTextInternally = false
    findCountLabel.visibility = GONE
    findPrevBtn.visibility = GONE
    findNextBtn.visibility = GONE
    findClearBtn.visibility = GONE

    applyReadingMode(readingMode)
    animateSheetIn()
    if (multiSlide) post { updateScrubFill() }
  }

  private fun setTitleText(documentTitle: String?) {
    docTitleView.text = documentTitle?.trim().orEmpty()
  }

  private fun animateSheetIn() {
    isDismissing = false
    animate().cancel()
    sheet.animate().cancel()
    alpha = 0f
    sheet.translationY = context.dpF(34f)
    visibility = VISIBLE
    animate().alpha(1f).setDuration(170L).setInterpolator(SnappyOutInterpolator).withEndAction(null).start()
    sheet.animate().translationY(0f).setDuration(220L).setInterpolator(SnappyOutInterpolator).withEndAction(null).start()
  }

  fun applyReadingMode(mode: ReadingMode) {
    currentMode = mode
    val isDark = mode == ReadingMode.DARK
    val isPaper = mode == ReadingMode.PAPER
    val stroke1 = context.dp(1f).coerceAtLeast(1)

    val sheetBg = when (mode) {
      ReadingMode.DARK -> 0xFF1B1917.toInt()
      ReadingMode.PAPER -> 0xFFF4EDE0.toInt()
      ReadingMode.WHITE -> 0xFFFFFFFF.toInt()
    }
    val sheetBorder = when (mode) {
      ReadingMode.DARK -> 0x22F2E7D8
      ReadingMode.PAPER -> 0x226E5E4B
      ReadingMode.WHITE -> 0x1A3B342E
    }
    val shadow = if (isDark) 0x80000000.toInt() else 0x22000000

    sheet.background = roundRect(sheetBg, context.dpF(18f), sheetBorder, stroke1)
    sheet.setTintedElevation(6f, shadow)

    handleBar.background = roundRect(
      when (mode) {
        ReadingMode.DARK -> 0x3AE8DAC6
        ReadingMode.PAPER -> 0x2E6E5E4B
        ReadingMode.WHITE -> 0x286E5E4B
      },
      context.dpF(2f),
    )
    docTitleView.setTextColor(
      when (mode) {
        ReadingMode.DARK -> 0xA6E8DAC6.toInt()
        ReadingMode.PAPER -> 0xFF6B6256.toInt()
        ReadingMode.WHITE -> 0xFF6E6256.toInt()
      },
    )

    val accent = if (isPaper) 0xFF8C765C.toInt() else accentSand
    val fieldBg = when (mode) {
      ReadingMode.DARK -> 0xFF28231E.toInt()
      ReadingMode.PAPER -> 0xFFEFE5D9.toInt()
      ReadingMode.WHITE -> 0xFFEEE7DC.toInt()
    }
    val fieldBorder = when (mode) {
      ReadingMode.DARK -> 0x24E8DAC6
      ReadingMode.PAPER -> 0x226E5E4B
      ReadingMode.WHITE -> 0x1C6E5E4B
    }
    val primaryText = when (mode) {
      ReadingMode.DARK -> 0xFFF2E8DA.toInt()
      ReadingMode.PAPER -> 0xFF26211D.toInt()
      ReadingMode.WHITE -> 0xFF241E19.toInt()
    }
    val secondaryText = when (mode) {
      ReadingMode.DARK -> 0xBBE5D7C3.toInt()
      ReadingMode.PAPER -> 0xFF635A4F.toInt()
      ReadingMode.WHITE -> 0xFF685C50.toInt()
    }
    val hintText = when (mode) {
      ReadingMode.DARK -> 0x8CE5D7C3.toInt()
      ReadingMode.PAPER -> 0x80635A4F.toInt()
      ReadingMode.WHITE -> 0x80685C50.toInt()
    }
    val iconRipple = if (isDark) 0x24E8DAC6 else 0x1A6E5E4B
    val trackBg = when (mode) {
      ReadingMode.DARK -> 0x24E8DAC6
      ReadingMode.PAPER -> 0x246E5E4B
      ReadingMode.WHITE -> 0x206E5E4B
    }
    val fillCol = if (isDark) accentBeige else accent
    val thumbFill = when (mode) {
      ReadingMode.DARK -> accentBeige
      ReadingMode.PAPER -> 0xFFFCF9F4.toInt()
      ReadingMode.WHITE -> 0xFFFFFDF9.toInt()
    }

    bookmarkBtn.background = withRipple(roundRect(Color.TRANSPARENT, context.dpF(16f)), iconRipple)
    shareBtn.background = withRipple(roundRect(Color.TRANSPARENT, context.dpF(16f)), iconRipple)
    shareIcon.setTint(secondaryText)

    inputField.background = roundRect(fieldBg, context.dpF(13f), fieldBorder, stroke1)
    inputField.setTextColor(primaryText)
    inputField.setHintTextColor(hintText)

    findBar.background = roundRect(fieldBg, context.dpF(13f), fieldBorder, stroke1)
    findIcon.setTint(secondaryText)
    findInput.setTextColor(primaryText)
    findInput.setHintTextColor(hintText)
    findCountLabel.setTextColor(secondaryText)
    findPrevBtn.background = withRipple(roundRect(Color.TRANSPARENT, context.dpF(16f)), iconRipple)
    findNextBtn.background = withRipple(roundRect(Color.TRANSPARENT, context.dpF(16f)), iconRipple)
    findClearBtn.background = withRipple(roundRect(Color.TRANSPARENT, context.dpF(15f)), iconRipple)
    findPrevIcon.setTint(primaryText)
    findNextIcon.setTint(primaryText)
    findClearIcon.setTint(secondaryText)

    scrubTrack.background = roundRect(trackBg, context.dpF(3f))
    scrubFill.background = roundRect(fillCol, context.dpF(3f))
    scrubThumb.background = roundRect(thumbFill, thumbSizePx * 0.5f, accent, context.dp(2.5f).coerceAtLeast(2))

    // Tactile Warm Beige Go button with crisp espresso arrow
    val goFill = when (mode) {
      ReadingMode.DARK -> accentBeige
      ReadingMode.PAPER -> 0xFFDFD2BE.toInt()
      ReadingMode.WHITE -> 0xFFE5D8C5.toInt()
    }
    val goBorder = if (isDark) 0 else 0x2C6E5E4B
    goButton.background = withRipple(roundRect(goFill, context.dpF(13f), goBorder, stroke1), if (isDark) 0x24241E19 else 0x226E5E4B)
    goIcon.setTint(espressoOnBeige)

    val chipBg = when (mode) {
      ReadingMode.DARK -> 0x22E8DAC6
      ReadingMode.PAPER -> 0x1A6E5E4B
      ReadingMode.WHITE -> 0x186E5E4B
    }
    val chipBorder = when (mode) {
      ReadingMode.DARK -> 0x34E8DAC6
      ReadingMode.PAPER -> 0x2E6E5E4B
      ReadingMode.WHITE -> 0x286E5E4B
    }
    val chipText = if (isDark) 0xFFF0E6D8.toInt() else 0xFF4A3F34.toInt()
    returnChip.setTextColor(chipText)
    returnChip.background = withRipple(roundRect(chipBg, context.dpF(13f), chipBorder, stroke1), iconRipple)

    val segBg = when (mode) {
      ReadingMode.DARK -> 0x1EE8DAC6
      ReadingMode.PAPER -> 0x1A6E5E4B
      ReadingMode.WHITE -> 0x166E5E4B
    }
    segmentTrack.background = roundRect(segBg, context.dpF(12f))
    textScaleGroup.background = roundRect(segBg, context.dpF(12f))
    val pillBtnBg = when (mode) {
      ReadingMode.DARK -> 0x26E8DAC6
      ReadingMode.PAPER -> 0xFFFCF9F4.toInt()
      ReadingMode.WHITE -> 0xFFFFFDF9.toInt()
    }
    textMinusBtn.setTextColor(primaryText)
    textMinusBtn.background = withRipple(roundRect(pillBtnBg, context.dpF(9f)), iconRipple)
    textPlusBtn.setTextColor(primaryText)
    textPlusBtn.background = withRipple(roundRect(pillBtnBg, context.dpF(9f)), iconRipple)
    textScaleLabel.setTextColor(secondaryText)

    updateSegmentAppearance()
    updateCounterText()
    if (isPdfSheet) updateBookmarkUi()
  }

  private fun updateBookmarkUi() {
    val isDark = currentMode == ReadingMode.DARK
    val isPaper = currentMode == ReadingMode.PAPER
    val accent = if (isDark) accentBeige else if (isPaper) 0xFF8C765C.toInt() else accentSand
    val muted = when (currentMode) {
      ReadingMode.DARK -> 0xBBE5D7C3.toInt()
      ReadingMode.PAPER -> 0xFF6B5443.toInt()
      ReadingMode.WHITE -> 0xFF5A6270.toInt()
    }
    val isBookmarked = (selectedPage - 1) in currentBookmarks
    bookmarkIcon.setKind(if (isBookmarked) IconKind.BOOKMARK_FILLED else IconKind.BOOKMARK)
    bookmarkIcon.setTint(if (isBookmarked) accent else muted)

    val tickCol = if (isDark) 0xCCE8DAC6.toInt() else 0xCC8C765C.toInt()
    bookmarkTicks.setData(totalPages, currentBookmarks, tickCol)

    bookmarksRow.removeAllViews()
    if (currentBookmarks.isEmpty()) {
      bookmarksScroll.visibility = GONE
      return
    }

    val chipBg = when (currentMode) {
      ReadingMode.DARK -> 0x22E8DAC6
      ReadingMode.PAPER -> 0x1A6E5E4B
      ReadingMode.WHITE -> 0x186E5E4B
    }
    val chipBorder = when (currentMode) {
      ReadingMode.DARK -> 0x34E8DAC6
      ReadingMode.PAPER -> 0x2E6E5E4B
      ReadingMode.WHITE -> 0x286E5E4B
    }
    val activeBg = accent
    val activeText = if (isDark) 0xFF231D18.toInt() else 0xFFFFFDF9.toInt()
    val idleText = if (isDark) 0xFFF0E6D8.toInt() else 0xFF4A3F34.toInt()
    val stroke1 = context.dp(1f).coerceAtLeast(1)
    val gap = context.dp(6f)

    for ((idx, zeroPage) in currentBookmarks.withIndex()) {
      val oneBased = (zeroPage + 1).coerceIn(1, totalPages)
      val isCur = oneBased == selectedPage
      val chip = TextView(context).apply {
        text = "p. $oneBased"
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
        typeface = if (isCur) TypefaceMediumBold else TypefaceMedium
        fontFeatureSettings = "tnum"
        setTextColor(if (isCur) activeText else idleText)
        setPadding(context.dp(10f), context.dp(4.5f), context.dp(10f), context.dp(4.5f))
        background = withRipple(
          roundRect(
            if (isCur) activeBg else chipBg,
            context.dpF(11f),
            if (isCur) Color.TRANSPARENT else chipBorder,
            stroke1,
          ),
          if (isDark) 0x24E8DAC6 else 0x1A6E5E4B,
        )
        isClickable = true
        isLongClickable = true
        isHapticFeedbackEnabled = AppHaptics.enabled
        attachPressScale(0.95f)
        setOnClickListener {
          triggerHaptic(HapticFeedbackConstants.CLOCK_TICK)
          completeJumpAndClose(oneBased)
        }
        setOnLongClickListener {
          triggerHaptic(HapticFeedbackConstants.LONG_PRESS)
          currentBookmarks = onToggleBookmark(zeroPage)
          updateBookmarkUi()
          true
        }
      }
      bookmarksRow.addView(
        chip,
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
          if (idx > 0) marginStart = gap
        },
      )
    }
    bookmarksScroll.visibility = VISIBLE
  }

  private fun updateSegmentAppearance() {
    val isDark = currentMode == ReadingMode.DARK
    val isPaper = currentMode == ReadingMode.PAPER
    val activeBg = when (currentMode) {
      ReadingMode.DARK -> accentBeige
      ReadingMode.PAPER -> 0xFFFCF7EE.toInt()
      ReadingMode.WHITE -> 0xFFFFFFFF.toInt()
    }
    val activeText = when (currentMode) {
      ReadingMode.DARK -> 0xFF231D18.toInt()
      ReadingMode.PAPER -> 0xFF26211D.toInt()
      ReadingMode.WHITE -> 0xFF181014.toInt()
    }
    val inactiveText = when (currentMode) {
      ReadingMode.DARK -> 0xBBE5D7C3.toInt()
      ReadingMode.PAPER -> 0xFF6B5443.toInt()
      ReadingMode.WHITE -> 0xFF6B7280.toInt()
    }
    val activeStroke = if (isDark) 0 else if (isPaper) 0x1E6E5233 else 0x140F172A
    val stroke1 = context.dp(1f).coerceAtLeast(1)
    val r = context.dpF(9.5f)

    if (!singlePageActive) {
      segScrollBtn.background = roundRect(activeBg, r, activeStroke, stroke1)
      segScrollBtn.setTextColor(activeText)
      segScrollBtn.typeface = TypefaceMediumBold
      segSingleBtn.background = null
      segSingleBtn.setTextColor(inactiveText)
      segSingleBtn.typeface = TypefaceMedium
    } else {
      segSingleBtn.background = roundRect(activeBg, r, activeStroke, stroke1)
      segSingleBtn.setTextColor(activeText)
      segSingleBtn.typeface = TypefaceMediumBold
      segScrollBtn.background = null
      segScrollBtn.setTextColor(inactiveText)
      segScrollBtn.typeface = TypefaceMedium
    }
  }

  private fun updateCounterText() {
    val primary = when (currentMode) {
      ReadingMode.DARK -> 0xFFF2E8DA.toInt()
      ReadingMode.PAPER -> 0xFF26211D.toInt()
      ReadingMode.WHITE -> 0xFF181014.toInt()
    }
    val secondary = when (currentMode) {
      ReadingMode.DARK -> 0x9CE5D7C3.toInt()
      ReadingMode.PAPER -> 0xFF7B6452.toInt()
      ReadingMode.WHITE -> 0xFF6B7280.toInt()
    }

    val ssb = SpannableStringBuilder()
    if (isPdfSheet) {
      val pct = ((selectedPage.toFloat() / totalPages.toFloat()) * 100f).roundToInt().coerceIn(0, 100)
      val curStr = selectedPage.toString()
      ssb.append(curStr)
      ssb.setSpan(StyleSpan(Typeface.BOLD), 0, curStr.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
      ssb.setSpan(ForegroundColorSpan(primary), 0, curStr.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)

      val tailStart = ssb.length
      ssb.append(" / ").append(totalPages.toString()).append("  ·  ").append("$pct%")
      ssb.setSpan(RelativeSizeSpan(0.72f), tailStart, ssb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
      ssb.setSpan(ForegroundColorSpan(secondary), tailStart, ssb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    } else if (isSlideDeckSheet && slideTotalCount > 0) {
      val curStr = selectedPage.coerceIn(1, slideTotalCount).toString()
      ssb.append(curStr)
      ssb.setSpan(StyleSpan(Typeface.BOLD), 0, curStr.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
      ssb.setSpan(ForegroundColorSpan(primary), 0, curStr.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
      val tailStart = ssb.length
      ssb.append(" / ").append(slideTotalCount.toString()).append("  ·  Slides")
      ssb.setSpan(RelativeSizeSpan(0.72f), tailStart, ssb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
      ssb.setSpan(ForegroundColorSpan(secondary), tailStart, ssb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    } else {
      val pctStr = "$docProgressPct%"
      ssb.append(pctStr)
      ssb.setSpan(StyleSpan(Typeface.BOLD), 0, pctStr.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
      ssb.setSpan(ForegroundColorSpan(primary), 0, pctStr.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
      val tailStart = ssb.length
      ssb.append(if (isSlideDeckSheet) "  ·  Slides" else "  ·  Read")
      ssb.setSpan(RelativeSizeSpan(0.72f), tailStart, ssb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
      ssb.setSpan(ForegroundColorSpan(secondary), tailStart, ssb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }
    counterView.text = ssb
  }

  fun setImeBottomInset(px: Int, leftPx: Int = leftInsetPx, rightPx: Int = rightInsetPx, topPx: Int = topInsetPx) {
    if (bottomImeInsetPx != px || leftInsetPx != leftPx || rightInsetPx != rightPx || topInsetPx != topPx) {
      bottomImeInsetPx = px
      leftInsetPx = leftPx
      rightInsetPx = rightPx
      topInsetPx = topPx
      updateOuterPadding()
    }
  }

  private fun updateOuterPadding() {
    val padH = context.dp(14f)
    setPadding(leftInsetPx + padH, topInsetPx + padH, rightInsetPx + padH, bottomImeInsetPx + padH)
  }

  override fun onDetachedFromWindow() {
    super.onDetachedFromWindow()
    animate().cancel()
    sheet.animate().cancel()
    isDismissing = false
  }

  fun dismissOverlay() {
    if (visibility != VISIBLE || isDismissing) return
    isDismissing = true
    hideKeyboard()
    if (!isPdfSheet && findActive) {
      findActive = false
      onClearFind()
    }
    animate().cancel()
    sheet.animate().cancel()
    val exitY = maxOf(sheet.translationY + context.dpF(36f), context.dpF(36f))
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
        }
      }
      .start()
    sheet.animate()
      .translationY(exitY)
      .setDuration(150L)
      .setInterpolator(SnappyOutInterpolator)
      .withEndAction(null)
      .start()
    onDismiss()
  }

  private fun completeJumpAndClose(targetOneBased: Int) {
    if (isDismissing) return
    val clamped = targetOneBased.coerceIn(1, totalPages)
    hideKeyboard()
    if (!isPdfSheet && findActive) {
      findActive = false
      onClearFind()
    }
    animate().cancel()
    sheet.animate().cancel()
    visibility = GONE
    alpha = 1f
    sheet.translationY = 0f
    onJumpToPage(clamped)
  }

  private fun submit() {
    val parsed = if (isPdfSheet) {
      inputField.text?.toString()?.trim()?.toIntOrNull() ?: selectedPage
    } else {
      selectedPage
    }
    completeJumpAndClose(parsed)
  }

  private fun setTextQuietly(text: String) {
    updatingTextInternally = true
    inputField.setText(text)
    inputField.setSelection(text.length)
    updatingTextInternally = false
  }

  private fun updateScrubFill() {
    val trackW = scrubTrack.width
    if (trackW <= 0) return
    val fraction = ((selectedPage - 1).toFloat() / (totalPages - 1).coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)
    val fillW = (trackW * fraction.coerceAtLeast(0.02f)).roundToInt().coerceAtLeast(4)
    val lp = scrubFill.layoutParams
    if (lp.width != fillW) {
      lp.width = fillW
      scrubFill.layoutParams = lp
    }
    val maxThumbX = (trackW - thumbSizePx).coerceAtLeast(0).toFloat()
    scrubThumb.translationX = maxThumbX * fraction
    updateCounterText()
  }

  private fun hideKeyboard() {
    val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
    imm?.hideSoftInputFromWindow(windowToken, 0)
    inputField.clearFocus()
    findInput.clearFocus()
  }
}
