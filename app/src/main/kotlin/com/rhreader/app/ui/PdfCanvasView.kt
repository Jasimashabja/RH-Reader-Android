package com.rhreader.app.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Shader
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.GestureDetector
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.widget.EdgeEffect
import android.widget.OverScroller
import com.rhreader.app.ReadingMode
import com.rhreader.app.pdf.PdfDocumentController
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Zero-dependency, 120Hz hardware-accelerated PDF canvas view.
 * - Identical page width between Continuous & Single-Page Focus modes -> ZERO resize jump on toggle.
 * - Smooth vertical glide on both entering AND leaving Single-Page mode (even on Page 1 & last page).
 * - Zero-flash Dark/Light mode transition with instant visible-page priority re-render.
 * - Exact safe-area focal-point elastic rubber-band pinch-to-zoom (0.88x..4.95x -> 1x..4.5x),
 *   glitch-free 2->1 finger handoff (both pointers), and 1-finger post-pinch fling momentum.
 * - Rapid Single-Page swipe snap commits cleanly on touch interrupt.
 * - Native Android 12+ EdgeEffect overscroll stretch + auto-fading hairline scroll thumb.
 */
@SuppressLint("ViewConstructor")
internal class PdfCanvasView(
  context: Context,
  private val controller: PdfDocumentController,
  initialReadingMode: ReadingMode,
  initialSinglePageMode: Boolean,
  initialPage: Int,
  initialZoom: Float,
  private val paperAutoTrim: Boolean = true,
  private val onPageChanged: (Int) -> Unit,
  private val onZoomChanged: (Float) -> Unit,
  private val onSinglePageModeChanged: (Boolean) -> Unit,
  private val onSingleTap: () -> Unit,
) : View(context) {

  private val mainHandler = Handler(Looper.getMainLooper())
  private val pageGapPx = context.dpF(10f)
  private val sideMarginPx = context.dpF(8f)
  private val paperSidePadPx = context.dpF(16f)
  private val paperPageGapPx = context.dpF(26f)
  private val baseTopPadPx = context.dpF(8f)
  private val baseBottomPadPx = context.dpF(40f)
  private val shadowOffsetPx = context.dpF(2.0f)
  private val ambientSpreadPx = context.dpF(2.5f)
  private val basePageRadiusPx = context.dpF(4f)
  private val scrubberTouchZonePx = context.dpF(28f)
  private var isScrubbingFastBar = false
  private var scrubTouchY = 0f
  private val scrubBubbleRect = RectF()
  private val scrubBubbleBgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
  private val scrubBubbleRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.STROKE
    strokeWidth = context.dpF(1f).coerceAtLeast(1f)
  }
  private val scrubBubbleTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    textSize = context.dpF(12.5f)
    textAlign = Paint.Align.CENTER
    typeface = TypefaceMediumBold
  }
  private val scrollbarWidthPx = context.dpF(3f)
  private val scrollbarMarginPx = context.dpF(4f)
  private val scrollbarMinHeightPx = context.dpF(30f)
  private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
  private val minFlingVel = ViewConfiguration.get(context).scaledMinimumFlingVelocity.toFloat()
  private val maxFlingVel = ViewConfiguration.get(context).scaledMaximumFlingVelocity.toFloat()

  private var readingMode = initialReadingMode
  private var bookmarkedPages: Set<Int> = emptySet()
  private val darkMode: Boolean get() = readingMode == ReadingMode.DARK
  private val isPaperMode: Boolean get() = readingMode == ReadingMode.PAPER
  @Volatile private var singlePageMode = initialSinglePageMode
  @Volatile private var currentPage = initialPage.coerceIn(0, (controller.pageCount - 1).coerceAtLeast(0))
  private var zoom = initialZoom.coerceIn(1f, 4.5f)
  private var renderScale = tierScaleForZoom(zoom)

  private var leftInsetPx = 0
  private var topInsetPx = 0
  private var rightInsetPx = 0
  private var bottomInsetPx = 0
  private var initialScrollPending = true

  // Continuous-mode layout & scroll coordinates
  private val pageTops = FloatArray(controller.pageCount)
  private val pageHeights = FloatArray(controller.pageCount)
  private var totalContentHeight = 0f
  private var scrollYPos = 0f
  private var panX = 0f
  private var panY = 0f

  // Single-page horizontal swipe drag & smooth mode-transition vertical glide
  private var pagerDragX = 0f
  private var pendingSnapPage = -1
  private val pagerSpring = SwipeSpringPhysics.Spring1D()
  private var pagerSpringActive = false
  private var pagerHapticFired = false
  private var modeGlideY = 0f
  private var modeGlideFromY = 0f
  private var modeGlideStartMs = 0L
  private var modeGlideActive = false

  // Preserved anchor when rubber-band pinching below 1.0x so spring-back lands on exact pixel
  private var preRubberAnchorPage = -1
  private var preRubberAnchorFrac = 0.5f

  // Subtle auto-fading scrollbar thumb (Continuous mode, multi-page PDFs)
  private var lastScrollActivityMs = 0L

  // Gesture tracking
  private val scroller = OverScroller(context).apply {
    setFriction(ViewConfiguration.getScrollFriction() * 0.85f)
  }
  private var scrollerMode = SCROLLER_NONE
  private var lastScrollX = 0
  private var lastScrollY = 0
  private var velocityTracker: VelocityTracker? = null
  private var activePointerId = MotionEvent.INVALID_POINTER_ID
  private var lastTouchX = 0f
  private var lastTouchY = 0f
  private var downX = 0f
  private var downY = 0f
  private var isDragging = false
  private var hadMultiTouch = false
  private var pannedAfterScale = false
  private var isScaling = false
  private var suppressAfterDoubleTap = false
  private var stoppedFlingOnDown = false
  private var prevScaleFocusX = 0f
  private var prevScaleFocusY = 0f

  // Smooth zoom animation (double-tap reset AND elastic rubber-band spring-back)
  private var zoomAnimActive = false
  private var zoomAnimStartMs = 0L
  private var zoomAnimDurationMs = 190L
  private var zoomAnimFromZoom = 1f
  private var zoomAnimTargetZoom = 1f
  private var zoomAnimFromPanX = 0f
  private var zoomAnimTargetPanX = 0f
  private var zoomAnimFromPanY = 0f
  private var zoomAnimTargetPanY = 0f
  private var zoomAnimAnchorPage = 0
  private var zoomAnimAnchorFrac = 0.5f

  // Native EdgeEffect stretch (API 31+) / glow (API 26-30)
  private val topEdge = EdgeEffect(context)
  private val bottomEdge = EdgeEffect(context)
  private val leftEdge = EdgeEffect(context)
  private val rightEdge = EdgeEffect(context)

  // Pre-allocated Paints & RectFs (ZERO allocations in onDraw!)
  private val cardPaint = Paint()
  private val shadowPaint = Paint()
  private val ambientShadowPaint = Paint()
  private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.STROKE
    strokeWidth = context.dpF(1f).coerceAtLeast(1f)
  }
  private val scrollbarPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.FILL
  }
  private val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG)
  // Exact linear Color Math fallback (Red s=0.808 b=38, Green s=0.800 b=33, Blue s=0.765 b=29):
  // Provides 0ms instant #FFFFFF->#F4EDE0 / #000000->#26211D preview while true gamma-1.18 LUT renders (~2ms).
  private val paperFallbackColorFilter = ColorMatrixColorFilter(
    ColorMatrix(
      floatArrayOf(
        0.808f, 0f, 0f, 0f, 38f,
        0f, 0.800f, 0f, 0f, 33f,
        0f, 0f, 0.765f, 0f, 29f,
        0f, 0f, 0f, 1f, 0f,
      ),
    ),
  )
  private val paperSeamPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.STROKE
    strokeWidth = context.dpF(1f).coerceAtLeast(1f)
    color = 0xFFE5DCD0.toInt()
  }
  private val paperFooterNumPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    textSize = context.dpF(10.5f)
    textAlign = Paint.Align.CENTER
    color = 0xFF9C8E7E.toInt()
    typeface = TypefaceSerifNormal
  }
  private val cropSrcRect = Rect()
  private val bookmarkRibbonPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.FILL
  }
  private val bookmarkRibbonShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.FILL
    color = 0x26000000
  }
  private val bookmarkRibbonPath = Path()
  private val ribbonBaseW = context.dpF(11.5f)
  private val ribbonBaseH = context.dpF(20f)
  private val ribbonRightInset = context.dpF(14f)
  private val ribbonShadowOffsetPx = context.dpF(1.2f)
  private val spinnerTrackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.STROKE
    strokeWidth = context.dpF(2f)
    color = 0x339C8468
  }
  private val spinnerArcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.STROKE
    strokeWidth = context.dpF(2f)
    strokeCap = Paint.Cap.ROUND
    color = 0xFF9C8468.toInt()
  }
  private val errorTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    textSize = context.dpF(12.5f)
    textAlign = Paint.Align.CENTER
  }
  private val drawRect = RectF()
  private val shadowRect = RectF()
  private val ambientShadowRect = RectF()
  private val pageClipPath = Path()
  private val pageRevealMs = HashMap<Int, Long>(16)
  private val displayedPages = HashSet<Int>(16)
  private val spinnerRect = RectF()
  private val scrollbarRect = RectF()

  @Volatile private var visibleStartPage = currentPage
  @Volatile private var visibleEndPage = currentPage

  private val settleRenderRunnable = Runnable {
    if (isScaling) return@Runnable
    val targetTier = tierScaleForZoom(zoom)
    if (renderScale != targetTier) {
      renderScale = targetTier
      invalidate()
    }
  }

  private val scaleDetector =
    ScaleGestureDetector(
      context,
      object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
          isScaling = true
          mainHandler.removeCallbacks(settleRenderRunnable)
          hadMultiTouch = true
          pannedAfterScale = false
          pagerDragX = 0f
          prevScaleFocusX = detector.focusX
          prevScaleFocusY = detector.focusY
          cancelFlingAndAnimations()
          releaseAllEdges()
          return true
        }

        override fun onScale(detector: ScaleGestureDetector): Boolean {
          val factor = detector.scaleFactor
          if (!factor.isFinite() || factor <= 0f) return false
          val fx = detector.focusX
          val fy = detector.focusY
          val panDx = fx - prevScaleFocusX
          val panDy = fy - prevScaleFocusY
          prevScaleFocusX = fx
          prevScaleFocusY = fy

          val rawNext = zoom * factor
          if (!singlePageMode && rawNext < 1f && preRubberAnchorPage < 0) {
            captureContinuousAnchor(height * 0.5f)?.let { (pg, fr) ->
              preRubberAnchorPage = pg
              preRubberAnchorFrac = fr
            }
          } else if (rawNext >= 1f) {
            preRubberAnchorPage = -1
          }

          val dampedNext = when {
            rawNext < 1f -> (1f - (1f - rawNext) * 0.45f).coerceAtLeast(MIN_RUBBER_ZOOM)
            rawNext > 4.5f -> (4.5f + (rawNext - 4.5f) * 0.35f).coerceAtMost(MAX_RUBBER_ZOOM)
            else -> rawNext
          }
          applyZoomAndPan(
            targetZoom = dampedNext,
            focusX = fx,
            focusY = fy,
            panDx = panDx,
            panDy = panDy,
          )
          return true
        }

        override fun onScaleEnd(detector: ScaleGestureDetector) {
          isScaling = false
          when {
            zoom < 1.07f -> startSmoothZoomTo(1f, durationMs = 175L)
            zoom > 4.5f -> startSmoothZoomTo(4.5f, durationMs = 175L)
            else -> scheduleRenderScaleUpdate()
          }
        }
      },
    ).apply {
      isQuickScaleEnabled = false
    }

  private val gestureDetector =
    GestureDetector(
      context,
      object : GestureDetector.SimpleOnGestureListener() {
        override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
          if (!hadMultiTouch && !isDragging && !stoppedFlingOnDown) {
            if (singlePageMode && zoom <= 1.05f && width > 0 && controller.pageCount > 1) {
              val xFrac = e.x / width.toFloat()
              when {
                xFrac >= 0.80f && currentPage < controller.pageCount - 1 -> {
                  stepPage(1)
                  return true
                }
                xFrac <= 0.20f && currentPage > 0 -> {
                  stepPage(-1)
                  return true
                }
              }
            }
            onSingleTap()
          }
          return true
        }

        override fun onDoubleTap(e: MotionEvent): Boolean {
          if (hadMultiTouch) return false
          suppressAfterDoubleTap = true
          cancelFlingAndAnimations()
          if (zoom > 1.25f) {
            startSmoothZoomTo(1f, durationMs = 190L)
          } else {
            val tappedPage =
              if (!singlePageMode && controller.pageCount > 0 && width > 0 && height > 0) {
                findPageAtY(scrollYPos + e.y)
              } else {
                currentPage
              }
            toggleSinglePageMode(focusPage = tappedPage)
          }
          return true
        }
      },
    )

  init {
    pageRevealMs[currentPage] = 0L
    displayedPages.add(currentPage)
    applyThemeColors()
    controller.onPageSizeRefined = { refinedIdx, _ ->
      if (width > 0 && height > 0) {
        onPageAspectRefined(refinedIdx)
      }
    }
    controller.onPageCropRefined = { refinedIdx ->
      if (isPaperMode && paperAutoTrim && width > 0 && height > 0) {
        onPageAspectRefined(refinedIdx)
      }
    }
  }

  private fun applyThemeColors() {
    when (readingMode) {
      ReadingMode.WHITE -> {
        setBackgroundColor(0xFFECEDF0.toInt())
        cardPaint.color = Color.WHITE
        shadowPaint.color = 0x140F172A
        ambientShadowPaint.color = 0x0A0F172A
        rimPaint.color = 0x120F172A
        errorTextPaint.color = 0xFF4B5563.toInt()
        val edgeColor = 0x449C8468
        topEdge.color = edgeColor; bottomEdge.color = edgeColor
        leftEdge.color = edgeColor; rightEdge.color = edgeColor
      }
      ReadingMode.PAPER -> {
        // Flat, seamless edge-to-edge warm daytime natural paper (#F4EDE0) — zero drop shadows or outlines.
        setBackgroundColor(0xFFF4EDE0.toInt())
        cardPaint.color = 0xFFF4EDE0.toInt()
        shadowPaint.color = Color.TRANSPARENT
        ambientShadowPaint.color = Color.TRANSPARENT
        rimPaint.color = Color.TRANSPARENT
        errorTextPaint.color = 0xFF6B5E52.toInt()
        val edgeColor = 0x368C7B68
        topEdge.color = edgeColor; bottomEdge.color = edgeColor
        leftEdge.color = edgeColor; rightEdge.color = edgeColor
      }
      ReadingMode.DARK -> {
        setBackgroundColor(0xFF0D0C0B.toInt())
        cardPaint.color = 0xFF0E1016.toInt()
        shadowPaint.color = 0x42000000
        ambientShadowPaint.color = 0x20000000
        rimPaint.color = 0x18E8DAC6
        errorTextPaint.color = 0xFFB8AEA0.toInt()
        val edgeColor = 0x55E5D6C0
        topEdge.color = edgeColor; bottomEdge.color = edgeColor
        leftEdge.color = edgeColor; rightEdge.color = edgeColor
      }
    }
  }

  fun setSystemInsets(topPx: Int, bottomPx: Int, leftPx: Int = 0, rightPx: Int = 0) {
    if (topInsetPx == topPx && bottomInsetPx == bottomPx && leftInsetPx == leftPx && rightInsetPx == rightPx) return
    val deltaTop = topPx - topInsetPx
    leftInsetPx = leftPx
    topInsetPx = topPx
    rightInsetPx = rightPx
    bottomInsetPx = bottomPx
    if (width > 0 && height > 0) {
      if (!singlePageMode) {
        val anchor = captureContinuousAnchor(height * 0.5f)
        rebuildContinuousLayout()
        if (!initialScrollPending) {
          scrollYPos = clampScrollY(
            if (anchor != null) anchorToScrollY(anchor.first, anchor.second, height * 0.5f)
            else scrollYPos + deltaTop,
          )
        }
      } else {
        clampPanInPlace()
      }
      invalidate()
    }
  }

  /**
   * Switches Dark <-> Light mode with ZERO resizing and ZERO spinner flash:
   * prioritizes immediate off-thread re-render of visible pages while displaying the existing bitmap.
   */
  fun setReadingMode(mode: ReadingMode) {
    if (readingMode == mode) return
    val prevPaper = isPaperMode
    val anchor = if (!singlePageMode && width > 0 && height > 0 && !initialScrollPending) {
      captureContinuousAnchor(height * 0.5f)
    } else {
      null
    }
    readingMode = mode
    applyThemeColors()
    if (prevPaper != isPaperMode && width > 0 && height > 0 && controller.pageCount > 0) {
      if (!singlePageMode) {
        rebuildContinuousLayout()
        if (anchor != null) {
          scrollYPos = clampScrollY(anchorToScrollY(anchor.first, anchor.second, height * 0.5f))
        }
      } else {
        clampPanInPlace()
      }
    }
    if (width > 0 && height > 0 && controller.pageCount > 0) {
      val start = if (singlePageMode) currentPage.coerceIn(0, controller.pageCount - 1) else visibleStartPage.coerceIn(0, controller.pageCount - 1)
      val end = if (singlePageMode) start else visibleEndPage.coerceIn(start, controller.pageCount - 1)
      for (i in start..end) {
        val reqW = renderWidthForPage(i, renderScale)
        if (controller.getSufficientCachedPage(i, reqW, readingMode) == null) {
          controller.requestPage(
            pageIndex = i,
            requestedWidthPx = reqW,
            mode = readingMode,
            isStillRelevant = { i == currentPage || i in (visibleStartPage - 1)..(visibleEndPage + 1) },
            onReady = { invalidate() },
          )
        }
      }
    }
    triggerPrefetch()
    invalidate()
  }

  fun setBookmarkedPages(pages: Set<Int>) {
    if (bookmarkedPages != pages) {
      bookmarkedPages = pages
      invalidate()
    }
  }

  fun jumpToPage(pageIndex: Int) {
    if (controller.pageCount <= 0) return
    val target = pageIndex.coerceIn(0, controller.pageCount - 1)
    cancelFlingAndAnimations()
    releaseAllEdges()
    pagerDragX = 0f
    panX = 0f
    panY = 0f
    currentPage = target
    if (!singlePageMode && width > 0 && height > 0) {
      if (pageHeights[0] <= 0f) rebuildContinuousLayout()
      val topMargin = topInsetPx + baseTopPadPx
      scrollYPos = clampScrollY(pageTops[target] - topMargin)
      initialScrollPending = false
      noteScrollActivity()
    }
    onPageChanged(currentPage)
    triggerPrefetch()
    invalidate()
  }

  /**
   * Toggles Single-Page View Mode with ZERO resizing and seamless visual handoff:
   * - Entering glides the tapped/current page smoothly from its continuous screen Y into vertical center.
   * - Leaving locks scrollYPos to the page's exact screen Y (gliding smoothly on edge pages 0 / last).
   */
  fun stepPage(delta: Int): Boolean {
    if (controller.pageCount <= 1 || delta == 0) return false
    val target = (currentPage + delta).coerceIn(0, controller.pageCount - 1)
    if (target == currentPage) return false
    if (singlePageMode && width > 0 && zoom <= 1.05f) {
      cancelFlingAndAnimations()
      releaseAllEdges()
      startPagerSnap(target)
      invalidate()
      return true
    }
    jumpToPage(target)
    triggerHaptic(HapticFeedbackConstants.CLOCK_TICK)
    return true
  }

  fun toggleSinglePageMode(focusPage: Int = currentPage) {
    if (controller.pageCount <= 0) return
    isScrubbingFastBar = false
    triggerHaptic(HapticFeedbackConstants.CLOCK_TICK)
    cancelFlingAndAnimations()
    releaseAllEdges()

    val pageIdx = focusPage.coerceIn(0, (controller.pageCount - 1).coerceAtLeast(0))
    if (pageIdx != currentPage) {
      currentPage = pageIdx
      onPageChanged(pageIdx)
    }
    val hadLayout = width > 0 && height > 0 && controller.pageCount > 0
    val prevContinuousScreenTop =
      if (hadLayout && !singlePageMode) pageTops[pageIdx] - scrollYPos else 0f
    val prevSingleScreenTop =
      if (hadLayout && singlePageMode) singlePageCenteredTop(pageIdx, width, height) else 0f

    zoom = 1f
    renderScale = 1f
    panX = 0f
    panY = 0f
    pagerDragX = 0f
    preRubberAnchorPage = -1
    singlePageMode = !singlePageMode
    onZoomChanged(1f)
    onSinglePageModeChanged(singlePageMode)

    if (hadLayout) {
      rebuildContinuousLayout()
      if (!singlePageMode) {
        val idealScrollY = pageTops[pageIdx] - prevSingleScreenTop
        scrollYPos = clampScrollY(idealScrollY)
        initialScrollPending = false
        // On Page 0 or the last page where clamping occurs, smoothly glide the residual offset!
        val actualScreenTop = pageTops[pageIdx] - scrollYPos
        val residualY = prevSingleScreenTop - actualScreenTop
        if (abs(residualY) > 2f && abs(residualY) < height * 0.9f) {
          modeGlideFromY = residualY
          modeGlideY = residualY
          modeGlideStartMs = SystemClock.uptimeMillis()
          modeGlideActive = true
        }
      } else {
        val targetCenterTop = singlePageCenteredTop(pageIdx, width, height)
        val deltaY = prevContinuousScreenTop - targetCenterTop
        if (abs(deltaY) > 2f && abs(deltaY) < height * 0.9f) {
          modeGlideFromY = deltaY
          modeGlideY = deltaY
          modeGlideStartMs = SystemClock.uptimeMillis()
          modeGlideActive = true
        }
      }
    }
    triggerPrefetch()
    invalidate()
  }

  override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
    super.onSizeChanged(w, h, oldw, oldh)
    if (w <= 0 || h <= 0 || controller.pageCount == 0) return
    val hadPreviousLayout = oldw > 0 && oldh > 0 && !initialScrollPending
    val anchor = if (!singlePageMode && hadPreviousLayout) captureContinuousAnchor(oldh * 0.5f) else null
    isScrubbingFastBar = false
    cancelFlingAndAnimations()
    pagerDragX = 0f
    rebuildContinuousLayout()
    if (w != oldw) {
      panX = 0f
      panY = 0f
    } else {
      clampPanInPlace()
    }
    if (!singlePageMode) {
      if (anchor != null) {
        scrollYPos = clampScrollY(anchorToScrollY(anchor.first, anchor.second, h * 0.5f))
      } else {
        val topMargin = topInsetPx + baseTopPadPx
        scrollYPos = clampScrollY(pageTops[currentPage] - topMargin)
      }
      initialScrollPending = false
    }
    triggerPrefetch()
  }

  private fun activeSideInsetPx(): Float = maxOf(leftInsetPx, rightInsetPx).toFloat() + (if (isPaperMode) paperSidePadPx else sideMarginPx)

  private fun activePageGapPx(): Float = if (isPaperMode) paperPageGapPx else pageGapPx

  private fun effectiveAspectForMode(pageIndex: Int): Float {
    val raw = controller.getPageSize(pageIndex).aspectRatio.coerceIn(0.08f, 12.0f)
    if (!isPaperMode || !paperAutoTrim) return raw
    val crop = controller.getPageCrop(pageIndex)
    return (raw * (crop.widthFrac / crop.heightFrac)).coerceIn(0.08f, 12.0f)
  }

  private fun basePageWidthPx(): Float = (width - activeSideInsetPx() * 2f).coerceAtLeast(180f)

  /** Zero-allocation Single-Page fitted width matching [basePageWidthPx] so portrait PDFs never resize on toggle. */
  private fun singlePageFittedWidth(pageIndex: Int, vpW: Int, vpH: Int): Float {
    val aspect = effectiveAspectForMode(pageIndex)
    val contentW = (vpW - activeSideInsetPx() * 2f).coerceAtLeast(180f)
    val availH = (vpH - topInsetPx - bottomInsetPx - baseTopPadPx * 2f).coerceAtLeast(180f)
    return minOf(contentW, availH * aspect)
  }

  private fun singlePageFittedHeight(pageIndex: Int, vpW: Int, vpH: Int): Float {
    val aspect = effectiveAspectForMode(pageIndex)
    return singlePageFittedWidth(pageIndex, vpW, vpH) / aspect
  }

  private fun singlePageCenterY(vpH: Int): Float {
    val safeH = (vpH - topInsetPx - bottomInsetPx).toFloat().coerceAtLeast(1f)
    return topInsetPx + safeH * 0.5f
  }

  private fun singlePageCenteredTop(pageIndex: Int, vpW: Int, vpH: Int): Float =
    singlePageCenterY(vpH) - singlePageFittedHeight(pageIndex, vpW, vpH) * 0.5f

  private fun rebuildContinuousLayout() {
    if (width <= 0 || controller.pageCount == 0) return
    val scaledW = basePageWidthPx() * zoom
    val gap = activePageGapPx()
    var pagesTotalH = 0f
    for (i in 0 until controller.pageCount) {
      val h = scaledW / effectiveAspectForMode(i)
      pageHeights[i] = h
      pagesTotalH += h + if (i > 0) gap else 0f
    }
    val safeH = (height - topInsetPx - bottomInsetPx).toFloat().coerceAtLeast(1f)
    val startY = if (height > 0 && pagesTotalH + baseTopPadPx * 2f < safeH) {
      topInsetPx + (safeH - pagesTotalH) * 0.5f
    } else {
      topInsetPx + baseTopPadPx
    }
    var y = startY
    for (i in 0 until controller.pageCount) {
      pageTops[i] = y
      y += pageHeights[i] + gap
    }
    totalContentHeight = maxOf((y - gap) + bottomInsetPx + baseBottomPadPx, height.toFloat())
  }

  private fun onPageAspectRefined(refinedIdx: Int) {
    if (singlePageMode) {
      clampPanInPlace()
      invalidate()
      return
    }
    val anchor = captureContinuousAnchor(height * 0.5f)
    rebuildContinuousLayout()
    if (anchor != null && !initialScrollPending) {
      scrollYPos = clampScrollY(anchorToScrollY(anchor.first, anchor.second, height * 0.5f))
    }
    invalidate()
  }

  private fun captureContinuousAnchor(focusY: Float): Pair<Int, Float>? {
    if (controller.pageCount == 0 || pageHeights[0] <= 0f) return null
    val docY = scrollYPos + focusY
    val idx = findPageAtY(docY)
    val h = pageHeights[idx].coerceAtLeast(1f)
    val frac = ((docY - pageTops[idx]) / h).coerceIn(-0.5f, 1.5f)
    return idx to frac
  }

  private fun anchorToScrollY(pageIdx: Int, frac: Float, focusY: Float): Float {
    val idx = pageIdx.coerceIn(0, controller.pageCount - 1)
    return pageTops[idx] + frac * pageHeights[idx] - focusY
  }

  private fun maxScrollY(): Float = (totalContentHeight - height).coerceAtLeast(0f)

  private fun clampScrollY(v: Float): Float = v.coerceIn(0f, maxScrollY())

  private fun maxPanXForZoom(z: Float): Float {
    if (z <= 1.02f || width <= 0 || height <= 0) return 0f
    return if (singlePageMode) {
      val fittedW = singlePageFittedWidth(currentPage, width, height)
      ((fittedW * z - width) * 0.5f).coerceAtLeast(0f)
    } else {
      ((basePageWidthPx() * z - width) * 0.5f).coerceAtLeast(0f)
    }
  }

  private fun maxPanYForZoom(z: Float): Float {
    if (z <= 1.02f || !singlePageMode || width <= 0 || height <= 0) return 0f
    val fittedH = singlePageFittedHeight(currentPage, width, height)
    val safeH = (height - topInsetPx - bottomInsetPx).toFloat().coerceAtLeast(180f)
    return ((fittedH * z - safeH) * 0.5f).coerceAtLeast(0f)
  }

  private fun clampPanInPlace() {
    val mx = maxPanXForZoom(zoom)
    val my = maxPanYForZoom(zoom)
    panX = panX.coerceIn(-mx, mx)
    panY = panY.coerceIn(-my, my)
  }

  private fun applyZoomAndPan(
    targetZoom: Float,
    focusX: Float,
    focusY: Float,
    panDx: Float,
    panDy: Float,
  ) {
    val oldZoom = zoom
    val zoomChanged = abs(targetZoom - oldZoom) >= 0.0005f
    val scaleRatio = if (zoomChanged) targetZoom / oldZoom else 1f
    val cxOff = focusX - width * 0.5f
    val cyOff = focusY - singlePageCenterY(height)

    if (singlePageMode) {
      zoom = targetZoom
      if (zoom <= 1.02f) {
        panX = 0f
        panY = 0f
      } else {
        val mx = maxPanXForZoom(zoom)
        val my = maxPanYForZoom(zoom)
        panX = ((panX - cxOff) * scaleRatio + cxOff + panDx).coerceIn(-mx, mx)
        panY = ((panY - cyOff) * scaleRatio + cyOff + panDy).coerceIn(-my, my)
      }
    } else {
      val anchor = if (zoomChanged) captureContinuousAnchor(focusY) else null
      zoom = targetZoom
      if (zoomChanged) {
        rebuildContinuousLayout()
        if (anchor != null) {
          scrollYPos = clampScrollY(anchorToScrollY(anchor.first, anchor.second, focusY) - panDy)
        }
      } else if (panDy != 0f) {
        scrollYPos = clampScrollY(scrollYPos - panDy)
      }
      if (zoom <= 1.02f) {
        panX = 0f
      } else {
        val mx = maxPanXForZoom(zoom)
        panX = ((panX - cxOff) * scaleRatio + cxOff + panDx).coerceIn(-mx, mx)
      }
      noteScrollActivity()
    }

    if (zoomChanged) {
      onZoomChanged(zoom.coerceIn(1f, 4.5f))
    }
    updateActiveContinuousPage()
    invalidate()
  }

  private fun startSmoothZoomTo(targetZoom: Float, durationMs: Long = 190L) {
    zoomAnimActive = true
    zoomAnimStartMs = SystemClock.uptimeMillis()
    zoomAnimDurationMs = durationMs.coerceAtLeast(1L)
    zoomAnimFromZoom = zoom
    zoomAnimTargetZoom = targetZoom.coerceIn(1f, 4.5f)
    zoomAnimFromPanX = panX
    zoomAnimFromPanY = panY
    val mx = maxPanXForZoom(zoomAnimTargetZoom)
    val my = maxPanYForZoom(zoomAnimTargetZoom)
    zoomAnimTargetPanX = if (zoomAnimTargetZoom <= 1.02f) 0f else panX.coerceIn(-mx, mx)
    zoomAnimTargetPanY = if (zoomAnimTargetZoom <= 1.02f) 0f else panY.coerceIn(-my, my)
    if (!singlePageMode) {
      if (preRubberAnchorPage >= 0 && zoom < 1f) {
        zoomAnimAnchorPage = preRubberAnchorPage
        zoomAnimAnchorFrac = preRubberAnchorFrac
        preRubberAnchorPage = -1
      } else {
        val anchor = captureContinuousAnchor(height * 0.5f)
        zoomAnimAnchorPage = anchor?.first ?: currentPage
        zoomAnimAnchorFrac = anchor?.second ?: 0.5f
      }
    }
    postInvalidateOnAnimation()
  }

  private fun stepSmoothAnimations(): Boolean {
    var active = false

    if (modeGlideActive) {
      val elapsed = (SystemClock.uptimeMillis() - modeGlideStartMs).coerceAtLeast(0L)
      val t = (elapsed.toFloat() / 180f).coerceIn(0f, 1f)
      val eased = 1f - (1f - t) * (1f - t) * (1f - t)
      modeGlideY = modeGlideFromY * (1f - eased)
      if (t >= 1f) {
        modeGlideY = 0f
        modeGlideActive = false
      } else {
        active = true
      }
    }

    if (zoomAnimActive) {
      val elapsed = (SystemClock.uptimeMillis() - zoomAnimStartMs).coerceAtLeast(0L)
      val t = (elapsed.toFloat() / zoomAnimDurationMs.toFloat()).coerceIn(0f, 1f)
      val eased = 1f - (1f - t) * (1f - t) * (1f - t)

      zoom = zoomAnimFromZoom + (zoomAnimTargetZoom - zoomAnimFromZoom) * eased
      panX = zoomAnimFromPanX + (zoomAnimTargetPanX - zoomAnimFromPanX) * eased
      panY = zoomAnimFromPanY + (zoomAnimTargetPanY - zoomAnimFromPanY) * eased

      if (!singlePageMode) {
        rebuildContinuousLayout()
        scrollYPos = clampScrollY(anchorToScrollY(zoomAnimAnchorPage, zoomAnimAnchorFrac, height * 0.5f))
      }

      if (t >= 1f) {
        zoomAnimActive = false
        zoom = zoomAnimTargetZoom
        renderScale = tierScaleForZoom(zoomAnimTargetZoom)
        panX = zoomAnimTargetPanX
        panY = zoomAnimTargetPanY
        if (!singlePageMode) {
          rebuildContinuousLayout()
          scrollYPos = clampScrollY(anchorToScrollY(zoomAnimAnchorPage, zoomAnimAnchorFrac, height * 0.5f))
        }
        onZoomChanged(zoom)
        updateActiveContinuousPage()
        triggerPrefetch()
      } else {
        onZoomChanged(zoom.coerceIn(1f, 4.5f))
        active = true
      }
    }

    return active
  }

  private fun scheduleRenderScaleUpdate() {
    mainHandler.removeCallbacks(settleRenderRunnable)
    mainHandler.postDelayed(settleRenderRunnable, 85L)
  }

  private fun cancelFlingAndAnimations() {
    // Commit any in-flight Single-Page snap before aborting so programmatic transitions never stick halfway.
    if (scrollerMode == SCROLLER_PAGER_SNAP) {
      val target = pendingSnapPage
      pendingSnapPage = -1
      pagerSpringActive = false
      pagerSpring.abort()
      pagerHapticFired = false
      pagerDragX = 0f
      if (target in 0 until controller.pageCount && target != currentPage) {
        currentPage = target
        onPageChanged(currentPage)
        triggerPrefetch()
      }
    }
    if (!scroller.isFinished) scroller.abortAnimation()
    scrollerMode = SCROLLER_NONE
    zoomAnimActive = false
    modeGlideActive = false
    modeGlideY = 0f
  }

  /**
   * Catches an in-flight Single-Page spring right under the user's thumb with ZERO visual jump:
   * if already past 50%, commits the incoming page and adjusts `pagerDragX` by one slide step so
   * the page remains locked to the exact pixel on screen.
   */
  private fun catchPagerSpringOnTouchDown(): Boolean {
    if (scrollerMode != SCROLLER_PAGER_SNAP || !pagerSpringActive) return false
    pagerSpringActive = false
    pagerSpring.abort()
    pagerHapticFired = false
    scrollerMode = SCROLLER_NONE
    val target = pendingSnapPage
    pendingSnapPage = -1
    val slideStep = (width + pageGapPx).coerceAtLeast(1f)
    if (target in 0 until controller.pageCount && target != currentPage && abs(pagerDragX) >= slideStep * 0.5f) {
      val delta = target - currentPage
      currentPage = target
      pagerDragX += if (delta > 0) slideStep else -slideStep
      onPageChanged(currentPage)
      triggerPrefetch()
    }
    return abs(pagerDragX) > 1f
  }

  private fun noteScrollActivity() {
    lastScrollActivityMs = SystemClock.uptimeMillis()
  }

  private fun tierScaleForZoom(z: Float): Float =
    if (z > ZOOM_HI_RES_THRESHOLD) 2.0f else 1.0f

  /**
   * 2-tier resolution strategy:
   * - Base Tier (zoom <= 1.45x): 1.25x in Paper Mode (compensates for auto-crop on Render #1 with
   *   zero post-crop re-render!) or 1.12x in White/Dark Mode.
   * - Zoom Tier (zoom > 1.45x): single Hi-Res 2048px tier covering 1.45x..4.5x.
   */
  private fun renderWidthForPage(pageIndex: Int, scale: Float = renderScale): Int {
    if (width <= 0 || height <= 0) return 1024
    val rawAspect = controller.getPageSize(pageIndex).aspectRatio.coerceIn(0.08f, 12.0f)
    val availH = (height - topInsetPx - bottomInsetPx - (baseTopPadPx * 2f).roundToInt()).coerceAtLeast(180)
    return PdfDocumentController.tierWidthPx(
      viewportWidthPx = width,
      viewportHeightPx = availH,
      aspectRatio = rawAspect,
      singlePageMode = singlePageMode,
      horizontalInsetPx = (activeSideInsetPx() * 2f).roundToInt(),
      scale = scale,
      isPaperMode = isPaperMode,
    )
  }

  private fun triggerPrefetch() {
    if (width <= 0 || height <= 0 || controller.pageCount <= 1) return
    controller.prefetchAround(
      centerPage = currentPage,
      widthProvider = { idx -> renderWidthForPage(idx, 1f) },
      singlePageMode = singlePageMode,
      mode = readingMode,
      onReady = { idx ->
        if (idx in (visibleStartPage - 1)..(visibleEndPage + 1)) invalidate()
      },
    )
  }

  /** O(log N) binary search for the page intersecting [docY]. */
  private fun findPageAtY(docY: Float): Int {
    val n = controller.pageCount
    if (n <= 1) return 0
    if (docY <= pageTops[0]) return 0
    if (docY >= pageTops[n - 1]) return n - 1
    var lo = 0
    var hi = n - 1
    while (lo <= hi) {
      val mid = (lo + hi) ushr 1
      val top = pageTops[mid]
      val bottom = top + pageHeights[mid] + activePageGapPx()
      when {
        docY < top -> hi = mid - 1
        docY >= bottom -> lo = mid + 1
        else -> return mid
      }
    }
    return lo.coerceIn(0, n - 1)
  }

  private fun updateActiveContinuousPage() {
    if (singlePageMode || controller.pageCount == 0 || height <= 0) return
    val centerY = scrollYPos + height * 0.5f
    val next = findPageAtY(centerY)
    if (next != currentPage) {
      currentPage = next
      onPageChanged(next)
      triggerPrefetch()
    }
  }

  override fun computeScroll() {
    var needsNextFrame = stepSmoothAnimations()

    if (scrollerMode == SCROLLER_PAGER_SNAP && pagerSpringActive) {
      val running = pagerSpring.step(SystemClock.uptimeMillis())
      pagerDragX = pagerSpring.position
      SwipeSpringPhysics.reportFrameVelocity(this, pagerSpring.velocity)
      if (!running) {
        if (pendingSnapPage in 0 until controller.pageCount && pendingSnapPage != currentPage) {
          currentPage = pendingSnapPage
          if (!pagerHapticFired) {
            triggerHaptic(HapticFeedbackConstants.CLOCK_TICK)
          }
          onPageChanged(currentPage)
          triggerPrefetch()
        }
        pendingSnapPage = -1
        pagerDragX = 0f
        pagerSpringActive = false
        pagerHapticFired = false
        scrollerMode = SCROLLER_NONE
      } else {
        needsNextFrame = true
      }
    } else if (scroller.computeScrollOffset()) {
      val cx = scroller.currX
      val cy = scroller.currY
      val dx = cx - lastScrollX
      val dy = cy - lastScrollY
      lastScrollX = cx
      lastScrollY = cy

      when (scrollerMode) {
        SCROLLER_CONTINUOUS -> {
          noteScrollActivity()
          val maxY = maxScrollY()
          val rawY = scrollYPos + dy
          if (rawY < 0f && scrollYPos > 0f) {
            scrollYPos = 0f
            val absorbVel = scroller.currVelocity.let { if (it.isFinite()) it.roundToInt() else 0 }.coerceAtLeast(150)
            topEdge.onAbsorb(absorbVel)
          } else if (rawY > maxY && scrollYPos < maxY) {
            scrollYPos = maxY
            val absorbVel = scroller.currVelocity.let { if (it.isFinite()) it.roundToInt() else 0 }.coerceAtLeast(150)
            bottomEdge.onAbsorb(absorbVel)
          } else {
            scrollYPos = rawY.coerceIn(0f, maxY)
          }
          if (zoom > 1.02f && dx != 0) {
            val mx = maxPanXForZoom(zoom)
            panX = (panX - dx).coerceIn(-mx, mx)
          }
          updateActiveContinuousPage()
          val hitYEdge = (rawY < 0f || rawY > maxY)
          val hitXEdge = zoom <= 1.02f || abs(panX) >= maxPanXForZoom(zoom) - 0.5f
          if (hitYEdge && hitXEdge) {
            scroller.abortAnimation()
            scrollerMode = SCROLLER_NONE
          } else {
            needsNextFrame = true
          }
        }
        SCROLLER_SINGLE_PAN -> {
          val mx = maxPanXForZoom(zoom)
          val my = maxPanYForZoom(zoom)
          val nextX = (panX - dx).coerceIn(-mx, mx)
          val nextY = (panY - dy).coerceIn(-my, my)
          if (nextX == panX && nextY == panY && (dx != 0 || dy != 0)) {
            scroller.abortAnimation()
            scrollerMode = SCROLLER_NONE
          } else {
            panX = nextX
            panY = nextY
            needsNextFrame = true
          }
        }
      }
    } else if (scrollerMode == SCROLLER_PAGER_SNAP) {
      if (pendingSnapPage in 0 until controller.pageCount && pendingSnapPage != currentPage) {
        currentPage = pendingSnapPage
        onPageChanged(currentPage)
        triggerPrefetch()
      }
      pendingSnapPage = -1
      pagerDragX = 0f
      pagerSpringActive = false
      pagerHapticFired = false
      scrollerMode = SCROLLER_NONE
    }

    if (needsNextFrame) {
      postInvalidateOnAnimation()
    }
  }

  override fun onDraw(canvas: Canvas) {
    val w = width
    val h = height
    if (w <= 0 || h <= 0) return

    if (controller.pageCount == 0) {
      canvas.drawText("This PDF has no readable pages.", w * 0.5f, h * 0.5f, errorTextPaint)
      return
    }

    if (initialScrollPending && !singlePageMode) {
      rebuildContinuousLayout()
      val topMargin = topInsetPx + baseTopPadPx
      scrollYPos = clampScrollY(pageTops[currentPage] - topMargin)
      initialScrollPending = false
    }

    var needsAnim = false

    if (singlePageMode) {
      visibleStartPage = (currentPage - 1).coerceAtLeast(0)
      visibleEndPage = (currentPage + 1).coerceAtMost(controller.pageCount - 1)
      val slideStep = w + pageGapPx

      if (drawSinglePage(canvas, currentPage, pagerDragX, w, h)) needsAnim = true
      if (pagerDragX > 1f && currentPage > 0) {
        if (drawSinglePage(canvas, currentPage - 1, pagerDragX - slideStep, w, h)) needsAnim = true
      } else if (pagerDragX < -1f && currentPage + 1 < controller.pageCount) {
        if (drawSinglePage(canvas, currentPage + 1, pagerDragX + slideStep, w, h)) needsAnim = true
      }
    } else {
      val gap = activePageGapPx()
      val firstIdx = findPageAtY(scrollYPos - gap - abs(modeGlideY))
      val lastIdx = findPageAtY(scrollYPos + h + gap + abs(modeGlideY))
      visibleStartPage = firstIdx
      visibleEndPage = lastIdx

      val scaledW = basePageWidthPx() * zoom
      val leftX = (w - scaledW) * 0.5f + panX

      for (i in firstIdx..lastIdx) {
        val top = pageTops[i] - scrollYPos + modeGlideY
        val pageH = pageHeights[i]
        drawRect.set(leftX, top, leftX + scaledW, top + pageH)
        val cornerR = if (isPaperMode) 0f else currentPageCornerRadius(zoom)
        if (!isPaperMode) {
          drawPageFrame(canvas, drawRect, cornerR)
        }

        val reqW = renderWidthForPage(i, renderScale)
        val exactModeBmp = controller.getBestCachedPage(i, reqW, readingMode)
        val secondaryMode = when (readingMode) {
          ReadingMode.WHITE -> ReadingMode.PAPER
          ReadingMode.PAPER -> ReadingMode.WHITE
          ReadingMode.DARK -> ReadingMode.WHITE
        }
        val tertiaryMode = when (readingMode) {
          ReadingMode.WHITE -> ReadingMode.DARK
          ReadingMode.PAPER -> ReadingMode.DARK
          ReadingMode.DARK -> ReadingMode.PAPER
        }
        val secondaryBmp = if (exactModeBmp == null) controller.getBestCachedPage(i, reqW, secondaryMode) else null
        val fallbackBmp = exactModeBmp ?: secondaryBmp ?: controller.getBestCachedPage(i, reqW, tertiaryMode)
        val useLinearPaperPreview = isPaperMode && exactModeBmp == null && secondaryBmp != null
        if (fallbackBmp != null && !fallbackBmp.isRecycled) {
          val fadeAlpha = computeRevealAlpha(i, exactModeBmp != null)
          if (fadeAlpha < 255) needsAnim = true
          val crop = if (isPaperMode && paperAutoTrim) controller.getPageCrop(i) else null
          drawRoundedBitmap(
            canvas = canvas,
            bmp = fallbackBmp,
            rect = drawRect,
            cornerR = cornerR,
            alpha = fadeAlpha,
            useLinearPaperFallback = useLinearPaperPreview,
            crop = crop,
            isBookmarked = (i in bookmarkedPages),
          )
        } else if (controller.isPageFailed(i, reqW, readingMode)) {
          canvas.drawText("Unable to render page ${i + 1}", drawRect.centerX(), drawRect.centerY(), errorTextPaint)
        } else {
          drawLoadingSpinner(canvas, drawRect.centerX(), drawRect.centerY())
          needsAnim = true
        }
        if (!isPaperMode) {
          if (cornerR > 0.5f) {
            canvas.drawRoundRect(drawRect, cornerR, cornerR, rimPaint)
          } else {
            canvas.drawRect(drawRect, rimPaint)
          }
        } else if (i + 1 < controller.pageCount) {
          // Whisper-faint centered sepia page numeral + hairline between seamless natural-paper pages
          val seamY = drawRect.bottom + gap * 0.5f
          val numStr = "${i + 1}"
          val textY = seamY - (paperFooterNumPaint.descent() + paperFooterNumPaint.ascent()) * 0.5f
          val halfNumW = paperFooterNumPaint.measureText(numStr) * 0.5f + context.dpF(10f)
          val cx = w * 0.5f
          val marginLine = context.dpF(32f)
          if (cx - halfNumW > marginLine) {
            canvas.drawLine(marginLine, seamY, cx - halfNumW, seamY, paperSeamPaint)
            canvas.drawLine(cx + halfNumW, seamY, w - marginLine, seamY, paperSeamPaint)
          }
          canvas.drawText(numStr, cx, textY, paperFooterNumPaint)
        }

        if (controller.getSufficientCachedPage(i, reqW, readingMode) == null && !controller.isPageFailed(i, reqW, readingMode)) {
          controller.requestPage(
            pageIndex = i,
            requestedWidthPx = reqW,
            mode = readingMode,
            isStillRelevant = { !singlePageMode && i in (visibleStartPage - 1)..(visibleEndPage + 1) },
            onReady = { invalidate() },
          )
        }
      }

      if (drawFloatingScrollbar(canvas, w, h)) {
        needsAnim = true
      }
    }

    if (isPaperMode) {
      // Seamless edge-to-edge microscopic organic paper grain across the entire screen (scroll-anchored).
      val grainScale = zoom.coerceIn(1f, 2.5f)
      val offX = if (singlePageMode) (panX + pagerDragX) else panX
      val offY = if (singlePageMode) (panY + modeGlideY) else (-scrollYPos + modeGlideY)
      val tileSpan = 256f * grainScale
      val modX = ((offX % tileSpan) + tileSpan) % tileSpan
      val modY = ((offY % tileSpan) + tileSpan) % tileSpan
      val gSave = canvas.save()
      canvas.translate(modX - tileSpan, modY - tileSpan)
      canvas.scale(grainScale, grainScale)
      canvas.drawRect(0f, 0f, (w + tileSpan * 2f) / grainScale, (h + tileSpan * 2f) / grainScale, paperGrainPaint)
      canvas.restoreToCount(gSave)
    }

    if (isScrubbingFastBar && controller.pageCount > 1) {
      drawScrubBubble(canvas, w, h)
    }
    if (drawEdgeEffects(canvas, w, h)) {
      needsAnim = true
    }

    if (needsAnim || zoomAnimActive || modeGlideActive || !scroller.isFinished) {
      postInvalidateOnAnimation()
    }
  }

  private fun drawFloatingScrollbar(canvas: Canvas, w: Int, h: Int): Boolean {
    if (controller.pageCount <= 1 || lastScrollActivityMs == 0L) return false
    val maxY = maxScrollY()
    if (maxY <= 1f) return false

    val elapsed = SystemClock.uptimeMillis() - lastScrollActivityMs
    if (!isScrubbingFastBar && elapsed >= 1300L) return false
    val alphaFactor = when {
      isScrubbingFastBar -> 1f
      elapsed <= 1050L -> 1f
      else -> (1f - (elapsed - 1050f) / 250f).coerceIn(0f, 1f)
    }

    val trackTop = topInsetPx + baseTopPadPx
    val trackBottom = (h - bottomInsetPx - baseTopPadPx).coerceAtLeast(trackTop + 40f)
    val trackH = trackBottom - trackTop
    val thumbH = ((h.toFloat() / totalContentHeight.coerceAtLeast(h.toFloat())) * trackH)
      .coerceIn(scrollbarMinHeightPx, trackH * 0.45f)
    val progress = (scrollYPos / maxY).coerceIn(0f, 1f)
    val thumbTop = trackTop + (trackH - thumbH) * progress

    val baseAlpha = if (isScrubbingFastBar) 235 else if (darkMode) 170 else 155
    val a = (baseAlpha * alphaFactor).roundToInt().coerceIn(0, 255)
    val sbRgb = when (readingMode) { ReadingMode.DARK -> 0x00E6D6C0; ReadingMode.PAPER -> 0x008C765C; ReadingMode.WHITE -> 0x009C8468 }
    scrollbarPaint.color = (a shl 24) or sbRgb

    val activeBarW = if (isScrubbingFastBar) scrollbarWidthPx * 1.65f else scrollbarWidthPx
    val right = w - rightInsetPx - scrollbarMarginPx
    val left = right - activeBarW
    scrollbarRect.set(left, thumbTop, right, thumbTop + thumbH)
    canvas.drawRoundRect(scrollbarRect, scrollbarWidthPx, scrollbarWidthPx, scrollbarPaint)
    return true
  }

  private fun currentPageCornerRadius(z: Float): Float {
    if (z >= 1.4f) return 0f
    val t = ((1.4f - z.coerceAtLeast(1f)) / 0.4f).coerceIn(0f, 1f)
    return basePageRadiusPx * t
  }

  private fun computeRevealAlpha(pageIndex: Int, isTargetMode: Boolean): Int {
    if (!isTargetMode) {
      if (displayedPages.size >= 64) displayedPages.clear()
      displayedPages.add(pageIndex)
      return 255
    }
    if (pageIndex in displayedPages && pageIndex !in pageRevealMs) {
      return 255
    }
    val now = SystemClock.uptimeMillis()
    val start = pageRevealMs[pageIndex]
    if (start == null) {
      if (pageRevealMs.size >= 48) pageRevealMs.clear()
      pageRevealMs[pageIndex] = now
      if (displayedPages.size >= 64) displayedPages.clear()
      displayedPages.add(pageIndex)
      return 210
    }
    val elapsed = now - start
    if (elapsed >= 90L) return 255
    return (210 + ((elapsed.toFloat() / 90f) * 45f).roundToInt()).coerceIn(210, 255)
  }

  private fun drawPageFrame(canvas: Canvas, rect: RectF, cornerR: Float) {
    ambientShadowRect.set(
      rect.left - ambientSpreadPx * 0.5f,
      rect.top + shadowOffsetPx,
      rect.right + ambientSpreadPx * 0.5f,
      rect.bottom + shadowOffsetPx + ambientSpreadPx,
    )
    shadowRect.set(
      rect.left,
      rect.top + shadowOffsetPx * 0.75f,
      rect.right,
      rect.bottom + shadowOffsetPx,
    )
    if (cornerR > 0.5f) {
      val ambR = cornerR + ambientSpreadPx * 0.4f
      canvas.drawRoundRect(ambientShadowRect, ambR, ambR, ambientShadowPaint)
      canvas.drawRoundRect(shadowRect, cornerR, cornerR, shadowPaint)
      canvas.drawRoundRect(rect, cornerR, cornerR, cardPaint)
    } else {
      canvas.drawRect(ambientShadowRect, ambientShadowPaint)
      canvas.drawRect(shadowRect, shadowPaint)
      canvas.drawRect(rect, cardPaint)
    }
  }

  private fun drawRoundedBitmap(
    canvas: Canvas,
    bmp: Bitmap,
    rect: RectF,
    cornerR: Float,
    alpha: Int,
    useLinearPaperFallback: Boolean = false,
    crop: com.rhreader.app.pdf.PdfContentCrop? = null,
    isBookmarked: Boolean = false,
  ) {
    bmpPaint.alpha = alpha
    bmpPaint.colorFilter = if (useLinearPaperFallback) paperFallbackColorFilter else null
    val save = if (cornerR > 0.5f) canvas.save() else 0
    if (cornerR > 0.5f) {
      pageClipPath.reset()
      pageClipPath.addRoundRect(rect, cornerR, cornerR, Path.Direction.CW)
      canvas.clipPath(pageClipPath)
    }
    if (crop != null && crop.isCropped) {
      val bw = bmp.width
      val bh = bmp.height
      val sx0 = (crop.leftFrac * bw).roundToInt().coerceIn(0, (bw - 2).coerceAtLeast(0))
      val sy0 = (crop.topFrac * bh).roundToInt().coerceIn(0, (bh - 2).coerceAtLeast(0))
      val sx1 = (crop.rightFrac * bw).roundToInt().coerceIn(sx0 + 1, bw)
      val sy1 = (crop.bottomFrac * bh).roundToInt().coerceIn(sy0 + 1, bh)
      cropSrcRect.set(sx0, sy0, sx1, sy1)
      canvas.drawBitmap(bmp, cropSrcRect, rect, bmpPaint)
    } else {
      canvas.drawBitmap(bmp, null, rect, bmpPaint)
    }
    if (isBookmarked && rect.width() > ribbonBaseW * 3f && rect.height() > ribbonBaseH * 2f) {
      drawBookmarkRibbon(canvas, rect, alpha)
    }
    if (cornerR > 0.5f) {
      canvas.restoreToCount(save)
    }
    bmpPaint.colorFilter = null
    bmpPaint.alpha = 255
  }

  private fun drawBookmarkRibbon(canvas: Canvas, rect: RectF, alpha: Int) {
    val scale = (0.85f + 0.15f * zoom.coerceIn(1f, 2f))
    val rw = ribbonBaseW * scale
    val rh = ribbonBaseH * scale
    val rx = rect.right - ribbonRightInset * scale - rw
    val ry = rect.top

    bookmarkRibbonPath.reset()
    bookmarkRibbonPath.moveTo(rx, ry)
    bookmarkRibbonPath.lineTo(rx + rw, ry)
    bookmarkRibbonPath.lineTo(rx + rw, ry + rh)
    bookmarkRibbonPath.lineTo(rx + rw * 0.5f, ry + rh - rw * 0.34f)
    bookmarkRibbonPath.lineTo(rx, ry + rh)
    bookmarkRibbonPath.close()

    val baseCol = if (darkMode) 0x00E6D6C0 else 0x006D1226
    bookmarkRibbonPaint.color = (alpha shl 24) or baseCol
    val shAlpha = (alpha * 38) / 255
    bookmarkRibbonShadowPaint.color = shAlpha shl 24

    canvas.save()
    canvas.translate(0f, ribbonShadowOffsetPx)
    canvas.drawPath(bookmarkRibbonPath, bookmarkRibbonShadowPaint)
    canvas.restore()
    canvas.drawPath(bookmarkRibbonPath, bookmarkRibbonPaint)
  }

  private fun drawSinglePage(canvas: Canvas, pageIndex: Int, offsetX: Float, vpW: Int, vpH: Int): Boolean {
    val aspect = effectiveAspectForMode(pageIndex)
    val fittedW = singlePageFittedWidth(pageIndex, vpW, vpH)
    val fittedH = fittedW / aspect
    val isCurrent = pageIndex == currentPage
    val z = if (isCurrent) zoom else 1f
    val px = if (isCurrent) panX else 0f
    val py = if (isCurrent) panY + modeGlideY else 0f

    // Cohesive 120 Hz carousel depth applied symmetrically to both outgoing and incoming pages.
    val slideStep = (vpW.toFloat() + pageGapPx).coerceAtLeast(1f)
    val pageTransform = if (z <= 1.02f && vpW > 0 && abs(pagerDragX) > 0.5f) {
      SwipeSpringPhysics.computePageTransform(offsetX, slideStep)
    } else {
      SwipeSpringPhysics.PageTransform(1f, 1f)
    }
    val depthScale = pageTransform.scale
    val swipeAlpha = (pageTransform.alpha * 255f).roundToInt().coerceIn(214, 255)

    val scaledW = fittedW * z * depthScale
    val scaledH = fittedH * z * depthScale
    val left = (vpW - scaledW) * 0.5f + px + offsetX
    val top = singlePageCenterY(vpH) - scaledH * 0.5f + py
    drawRect.set(left, top, left + scaledW, top + scaledH)
    val cornerR = if (isPaperMode) 0f else currentPageCornerRadius(z)
    if (!isPaperMode) {
      drawPageFrame(canvas, drawRect, cornerR)
    }

    val reqW = renderWidthForPage(pageIndex, if (isCurrent) renderScale else 1f)
    val exactModeBmp = controller.getBestCachedPage(pageIndex, reqW, readingMode)
    val secondaryMode = when (readingMode) {
      ReadingMode.WHITE -> ReadingMode.PAPER
      ReadingMode.PAPER -> ReadingMode.WHITE
      ReadingMode.DARK -> ReadingMode.WHITE
    }
    val tertiaryMode = when (readingMode) {
      ReadingMode.WHITE -> ReadingMode.DARK
      ReadingMode.PAPER -> ReadingMode.DARK
      ReadingMode.DARK -> ReadingMode.PAPER
    }
    val secondaryBmp = if (exactModeBmp == null) controller.getBestCachedPage(pageIndex, reqW, secondaryMode) else null
    val fallbackBmp = exactModeBmp ?: secondaryBmp ?: controller.getBestCachedPage(pageIndex, reqW, tertiaryMode)
    val useLinearPaperPreview = isPaperMode && exactModeBmp == null && secondaryBmp != null
    var needsAnim = false

    if (fallbackBmp != null && !fallbackBmp.isRecycled) {
      val fadeAlpha = computeRevealAlpha(pageIndex, exactModeBmp != null)
      if (fadeAlpha < 255) needsAnim = true
      val finalAlpha = (fadeAlpha * swipeAlpha) / 255
      val crop = if (isPaperMode && paperAutoTrim) controller.getPageCrop(pageIndex) else null
      drawRoundedBitmap(
        canvas = canvas,
        bmp = fallbackBmp,
        rect = drawRect,
        cornerR = cornerR,
        alpha = finalAlpha,
        useLinearPaperFallback = useLinearPaperPreview,
        crop = crop,
        isBookmarked = (pageIndex in bookmarkedPages),
      )
    } else if (controller.isPageFailed(pageIndex, reqW, readingMode)) {
      canvas.drawText("Unable to render page ${pageIndex + 1}", drawRect.centerX(), drawRect.centerY(), errorTextPaint)
    } else {
      drawLoadingSpinner(canvas, drawRect.centerX(), drawRect.centerY())
      needsAnim = true
    }
    if (!isPaperMode) {
      if (cornerR > 0.5f) {
        canvas.drawRoundRect(drawRect, cornerR, cornerR, rimPaint)
      } else {
        canvas.drawRect(drawRect, rimPaint)
      }
    }

    if (controller.getSufficientCachedPage(pageIndex, reqW, readingMode) == null && !controller.isPageFailed(pageIndex, reqW, readingMode)) {
      controller.requestPage(
        pageIndex = pageIndex,
        requestedWidthPx = reqW,
        mode = readingMode,
        isStillRelevant = { singlePageMode && abs(pageIndex - currentPage) <= 1 },
        onReady = { invalidate() },
      )
    }
    return needsAnim
  }

  private fun drawLoadingSpinner(canvas: Canvas, cx: Float, cy: Float) {
    val r = context.dpF(11f)
    spinnerRect.set(cx - r, cy - r, cx + r, cy + r)
    val angle = ((SystemClock.uptimeMillis() % 800L) / 800f) * 360f
    canvas.drawArc(spinnerRect, 0f, 360f, false, spinnerTrackPaint)
    canvas.drawArc(spinnerRect, angle, 100f, false, spinnerArcPaint)
  }

  private fun scrubToTouchY(y: Float) {
    val maxScroll = maxScrollY()
    if (maxScroll <= 1f || height <= 0) return
    val trackTop = topInsetPx + context.dpF(16f)
    val trackBottom = (height - bottomInsetPx - context.dpF(16f)).coerceAtLeast(trackTop + 1f)
    val frac = ((y - trackTop) / (trackBottom - trackTop)).coerceIn(0f, 1f)
    scrubTouchY = y.coerceIn(trackTop, trackBottom)
    scrollYPos = clampScrollY(frac * maxScroll)
    noteScrollActivity()
    updateActiveContinuousPage()
    triggerPrefetch()
    invalidate()
  }

  private fun drawScrubBubble(canvas: Canvas, vpW: Int, vpH: Int) {
    val label = "${currentPage + 1} / ${controller.pageCount}"
    val textW = scrubBubbleTextPaint.measureText(label)
    val padH = context.dpF(12f)
    val bubbleW = (textW + padH * 2f).coerceAtLeast(context.dpF(64f))
    val bubbleH = context.dpF(30f)
    val right = vpW - rightInsetPx - context.dpF(20f)
    val left = right - bubbleW
    val minTop = topInsetPx + context.dpF(12f)
    val maxTop = (vpH - bottomInsetPx - bubbleH - context.dpF(12f)).coerceAtLeast(minTop)
    val top = (scrubTouchY - bubbleH * 0.5f).coerceIn(minTop, maxTop)
    scrubBubbleRect.set(left, top, right, top + bubbleH)

    scrubBubbleBgPaint.color = when (readingMode) {
      ReadingMode.DARK -> 0xFF191715.toInt()
      ReadingMode.PAPER -> 0xFFF4EDE0.toInt()
      ReadingMode.WHITE -> 0xFFFFFFFF.toInt()
    }
    scrubBubbleRimPaint.color = when (readingMode) {
      ReadingMode.DARK -> 0xFF332E2A.toInt()
      ReadingMode.PAPER -> 0xFFD6C9B8.toInt()
      ReadingMode.WHITE -> 0xFFE2DCD3.toInt()
    }
    scrubBubbleTextPaint.color = when (readingMode) {
      ReadingMode.DARK -> 0xFFF4EFE8.toInt()
      ReadingMode.PAPER -> 0xFF26211D.toInt()
      ReadingMode.WHITE -> 0xFF1A1816.toInt()
    }

    val r = context.dpF(10f)
    canvas.drawRoundRect(scrubBubbleRect, r, r, scrubBubbleBgPaint)
    canvas.drawRoundRect(scrubBubbleRect, r, r, scrubBubbleRimPaint)
    val textY = scrubBubbleRect.centerY() - (scrubBubbleTextPaint.descent() + scrubBubbleTextPaint.ascent()) * 0.5f
    canvas.drawText(label, scrubBubbleRect.centerX(), textY, scrubBubbleTextPaint)
  }

  private fun drawEdgeEffects(canvas: Canvas, w: Int, h: Int): Boolean {
    var active = false
    if (!topEdge.isFinished) {
      val save = canvas.save()
      topEdge.setSize(w, h)
      if (topEdge.draw(canvas)) active = true
      canvas.restoreToCount(save)
    }
    if (!bottomEdge.isFinished) {
      val save = canvas.save()
      canvas.translate(-w.toFloat(), h.toFloat())
      canvas.rotate(180f, w.toFloat(), 0f)
      bottomEdge.setSize(w, h)
      if (bottomEdge.draw(canvas)) active = true
      canvas.restoreToCount(save)
    }
    if (!leftEdge.isFinished) {
      val save = canvas.save()
      canvas.rotate(270f)
      canvas.translate(-h.toFloat(), 0f)
      leftEdge.setSize(h, w)
      if (leftEdge.draw(canvas)) active = true
      canvas.restoreToCount(save)
    }
    if (!rightEdge.isFinished) {
      val save = canvas.save()
      canvas.rotate(90f)
      canvas.translate(0f, -w.toFloat())
      rightEdge.setSize(h, w)
      if (rightEdge.draw(canvas)) active = true
      canvas.restoreToCount(save)
    }
    return active
  }

  private fun edgeDistance(edge: EdgeEffect): Float =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) edge.distance else 0f

  private fun pullEdge(edge: EdgeEffect, deltaDistance: Float, displacement: Float): Float =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
      edge.onPullDistance(deltaDistance, displacement)
    } else {
      edge.onPull(deltaDistance, displacement)
      deltaDistance
    }

  private fun releaseAllEdges() {
    var changed = false
    if (!topEdge.isFinished) { topEdge.onRelease(); changed = true }
    if (!bottomEdge.isFinished) { bottomEdge.onRelease(); changed = true }
    if (!leftEdge.isFinished) { leftEdge.onRelease(); changed = true }
    if (!rightEdge.isFinished) { rightEdge.onRelease(); changed = true }
    if (changed) postInvalidateOnAnimation()
  }

  @SuppressLint("ClickableViewAccessibility")
  override fun onTouchEvent(event: MotionEvent): Boolean {
    if (controller.pageCount == 0) return false

    if (velocityTracker == null) velocityTracker = VelocityTracker.obtain()
    velocityTracker?.addMovement(event)

    // Right-edge fast-scrubber drag on long PDFs (8+ pages in Continuous mode at 1x).
    if (isScrubbingFastBar || (!singlePageMode && controller.pageCount >= 8 && zoom <= 1.05f && width > 0)) {
      when (event.actionMasked) {
        MotionEvent.ACTION_DOWN -> {
          val canGrab = lastScrollActivityMs > 0L &&
            (SystemClock.uptimeMillis() - lastScrollActivityMs < 1400L) &&
            event.x >= width - rightInsetPx - scrubberTouchZonePx
          if (canGrab) {
            isScrubbingFastBar = true
            cancelFlingAndAnimations()
            scrubToTouchY(event.y)
            return true
          }
        }
        MotionEvent.ACTION_POINTER_DOWN -> if (isScrubbingFastBar) {
          isScrubbingFastBar = false
          recycleVelocityTracker()
          invalidate()
          return true
        }
        MotionEvent.ACTION_MOVE -> if (isScrubbingFastBar) {
          scrubToTouchY(event.y)
          return true
        }
        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (isScrubbingFastBar) {
          isScrubbingFastBar = false
          recycleVelocityTracker()
          invalidate()
          return true
        }
      }
    }

    // Initialize ACTION_DOWN BEFORE gestureDetector so onDoubleTap animations are NEVER killed!
    if (event.actionMasked == MotionEvent.ACTION_DOWN) {
      stoppedFlingOnDown = !scroller.isFinished && scrollerMode != SCROLLER_PAGER_SNAP
      val caughtPagerMidFlight = catchPagerSpringOnTouchDown()
      if (!caughtPagerMidFlight) {
        cancelFlingAndAnimations()
      }
      activePointerId = event.getPointerId(0)
      downX = event.x
      downY = event.y
      lastTouchX = downX
      lastTouchY = downY
      isDragging = caughtPagerMidFlight
      hadMultiTouch = false
      pannedAfterScale = false
      suppressAfterDoubleTap = false
    }

    scaleDetector.onTouchEvent(event)
    gestureDetector.onTouchEvent(event)

    if (suppressAfterDoubleTap) {
      if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
        suppressAfterDoubleTap = false
        recycleVelocityTracker()
        activePointerId = MotionEvent.INVALID_POINTER_ID
      }
      return true
    }

    when (event.actionMasked) {
      MotionEvent.ACTION_POINTER_DOWN -> {
        hadMultiTouch = true
        pannedAfterScale = false
        velocityTracker?.clear()
        releaseAllEdges()
      }

      MotionEvent.ACTION_MOVE -> {
        if (isScaling || zoomAnimActive || event.pointerCount >= 2) {
          if (event.pointerCount >= 2) hadMultiTouch = true
          return true
        }
        val ptrIdx = event.findPointerIndex(activePointerId)
        if (ptrIdx < 0) return true
        val x = event.getX(ptrIdx)
        val y = event.getY(ptrIdx)
        val dx = x - lastTouchX
        val dy = y - lastTouchY

        if (!isDragging) {
          val totalDx = x - downX
          val totalDy = y - downY
          val distSq = totalDx * totalDx + totalDy * totalDy
          if (distSq > touchSlop * touchSlop) {
            if (singlePageMode && zoom <= 1.02f) {
              // Require clear horizontal intent in Single-Page mode so vertical system gestures never wiggle the page.
              if (abs(totalDx) <= abs(totalDy) * 1.1f) {
                return true
              }
              isDragging = true
              lastTouchX = x
              lastTouchY = y
              return true
            }
            isDragging = true
          }
        }

        if (isDragging) {
          if (hadMultiTouch && abs(dx) + abs(dy) > 1.5f) {
            pannedAfterScale = true
          }
          handleDragDelta(dx, dy, x, y)
          lastTouchX = x
          lastTouchY = y
          invalidate()
        }
      }

      MotionEvent.ACTION_POINTER_UP -> {
        // ALWAYS re-sync remaining pointer coordinates so lifting EITHER finger never teleports!
        val upIdx = event.actionIndex
        val upId = event.getPointerId(upIdx)
        val keepIdx = if (upId == activePointerId) {
          if (upIdx == 0) 1 else 0
        } else {
          event.findPointerIndex(activePointerId).takeIf { it >= 0 && it != upIdx }
            ?: (if (upIdx == 0) 1 else 0)
        }
        if (keepIdx in 0 until event.pointerCount) {
          activePointerId = event.getPointerId(keepIdx)
          lastTouchX = event.getX(keepIdx)
          lastTouchY = event.getY(keepIdx)
          downX = lastTouchX
          downY = lastTouchY
        }
        velocityTracker?.clear()
      }

      MotionEvent.ACTION_UP -> {
        isScaling = false
        handleRelease()
        recycleVelocityTracker()
        activePointerId = MotionEvent.INVALID_POINTER_ID
      }

      MotionEvent.ACTION_CANCEL -> {
        isScaling = false
        val wasScrubbing = isScrubbingFastBar
        isScrubbingFastBar = false
        mainHandler.removeCallbacks(settleRenderRunnable)
        releaseAllEdges()
        if (zoom < 1f) {
          startSmoothZoomTo(1f, durationMs = 175L)
        } else if (zoom > 4.5f) {
          startSmoothZoomTo(4.5f, durationMs = 175L)
        }
        if (singlePageMode && pagerDragX != 0f) {
          startPagerSnap(currentPage)
        }
        recycleVelocityTracker()
        activePointerId = MotionEvent.INVALID_POINTER_ID
        isDragging = false
        hadMultiTouch = false
        pannedAfterScale = false
        suppressAfterDoubleTap = false
        if (wasScrubbing) invalidate()
      }
    }
    return true
  }

  private fun handleDragDelta(dx: Float, dy: Float, touchX: Float, touchY: Float) {
    val w = width.toFloat().coerceAtLeast(1f)
    val h = height.toFloat().coerceAtLeast(1f)

    if (!singlePageMode) {
      noteScrollActivity()
      if (zoom > 1.02f) {
        val mx = maxPanXForZoom(zoom)
        panX = (panX + dx).coerceIn(-mx, mx)
      }

      var remDy = dy
      if (edgeDistance(topEdge) > 0f && remDy < 0f) {
        val released = pullEdge(topEdge, remDy / h, touchX / w) * h
        remDy -= released
      } else if (edgeDistance(bottomEdge) > 0f && remDy > 0f) {
        val released = pullEdge(bottomEdge, -remDy / h, 1f - touchX / w) * h
        remDy += released
      }

      val maxY = maxScrollY()
      val nextY = scrollYPos - remDy
      if (nextY < 0f) {
        val over = -nextY
        scrollYPos = 0f
        pullEdge(topEdge, over / h, touchX / w)
      } else if (nextY > maxY) {
        val over = nextY - maxY
        scrollYPos = maxY
        pullEdge(bottomEdge, over / h, 1f - touchX / w)
      } else {
        scrollYPos = nextY
      }
      updateActiveContinuousPage()
    } else if (zoom > 1.02f) {
      val mx = maxPanXForZoom(zoom)
      val my = maxPanYForZoom(zoom)
      panX = (panX + dx).coerceIn(-mx, mx)
      panY = (panY + dy).coerceIn(-my, my)
    } else {
      var remDx = dx
      if (edgeDistance(leftEdge) > 0f && remDx < 0f) {
        val released = pullEdge(leftEdge, remDx / w, 1f - touchY / h) * w
        remDx -= released
      } else if (edgeDistance(rightEdge) > 0f && remDx > 0f) {
        val released = pullEdge(rightEdge, -remDx / w, touchY / h) * w
        remDx += released
      }

      val nextDrag = pagerDragX + remDx
      if (nextDrag > 0f && currentPage == 0) {
        pagerDragX = 0f
        pullEdge(leftEdge, nextDrag / w, 1f - touchY / h)
      } else if (nextDrag < 0f && currentPage >= controller.pageCount - 1) {
        pagerDragX = 0f
        pullEdge(rightEdge, -nextDrag / w, touchY / h)
      } else {
        pagerDragX = nextDrag
      }
    }
  }

  private fun handleRelease() {
    releaseAllEdges()

    if (zoom < 1.07f && abs(zoom - 1f) > 0.001f && !zoomAnimActive) {
      if (singlePageMode && pagerDragX != 0f) pagerDragX = 0f
      startSmoothZoomTo(1f, durationMs = 175L)
      return
    }
    if (zoom > 4.5f && !zoomAnimActive) {
      if (singlePageMode && pagerDragX != 0f) pagerDragX = 0f
      startSmoothZoomTo(4.5f, durationMs = 175L)
      return
    }
    if (singlePageMode && pagerDragX != 0f && hadMultiTouch) {
      startPagerSnap(currentPage)
      return
    }

    val allowFling = isDragging && (!hadMultiTouch || pannedAfterScale)
    if (!allowFling) {
      if (singlePageMode && pagerDragX != 0f) {
        startPagerSnap(currentPage)
      }
      return
    }

    val vt = velocityTracker
    var vx = 0f
    var vy = 0f
    if (vt != null && activePointerId != MotionEvent.INVALID_POINTER_ID) {
      vt.computeCurrentVelocity(1000, maxFlingVel)
      vx = vt.getXVelocity(activePointerId).takeIf { it.isFinite() } ?: 0f
      vy = vt.getYVelocity(activePointerId).takeIf { it.isFinite() } ?: 0f
    }

    if (!singlePageMode) {
      if (abs(vy) > minFlingVel || (zoom > 1.02f && abs(vx) > minFlingVel)) {
        scrollerMode = SCROLLER_CONTINUOUS
        lastScrollX = 0
        lastScrollY = 0
        val flingVx = if (zoom > 1.02f) (-vx).roundToInt() else 0
        val flingVy = (-vy).roundToInt()
        scroller.fling(
          0,
          0,
          flingVx,
          flingVy,
          -100_000,
          100_000,
          -1_000_000,
          1_000_000,
        )
        postInvalidateOnAnimation()
      }
    } else if (zoom > 1.02f) {
      if (abs(vx) > minFlingVel || abs(vy) > minFlingVel) {
        scrollerMode = SCROLLER_SINGLE_PAN
        lastScrollX = 0
        lastScrollY = 0
        scroller.fling(
          0,
          0,
          (-vx).roundToInt(),
          (-vy).roundToInt(),
          -100_000,
          100_000,
          -100_000,
          100_000,
        )
        postInvalidateOnAnimation()
      }
    } else if (pagerDragX != 0f) {
      val stepDir = SwipeSpringPhysics.resolveSwipeStep(
        dragX = pagerDragX,
        velocityX = vx,
        pageWidth = width.toFloat(),
        canGoPrev = currentPage > 0,
        canGoNext = currentPage + 1 < controller.pageCount,
        density = resources.displayMetrics.density,
      )
      val target = (currentPage + stepDir).coerceIn(0, (controller.pageCount - 1).coerceAtLeast(0))
      if (target != currentPage) {
        triggerHaptic(HapticFeedbackConstants.CLOCK_TICK)
        pagerHapticFired = true
      } else {
        pagerHapticFired = false
      }
      startPagerSnap(target, initialVelocity = vx)
    }
  }

  private fun startPagerSnap(targetPage: Int, initialVelocity: Float = 0f) {
    val slideStep = (width + pageGapPx).coerceAtLeast(1f)
    val targetOffset = when {
      targetPage > currentPage -> -slideStep
      targetPage < currentPage -> slideStep
      else -> 0f
    }
    pendingSnapPage = targetPage
    scrollerMode = SCROLLER_PAGER_SNAP
    pagerSpring.start(
      startPos = pagerDragX,
      targetPos = targetOffset,
      initialVelocity = initialVelocity,
      nowMs = SystemClock.uptimeMillis(),
    )
    if (pagerSpring.isFinished) {
      pagerSpringActive = false
      if (targetPage in 0 until controller.pageCount && targetPage != currentPage) {
        currentPage = targetPage
        onPageChanged(currentPage)
        triggerPrefetch()
      }
      pendingSnapPage = -1
      pagerDragX = 0f
      pagerHapticFired = false
      scrollerMode = SCROLLER_NONE
      invalidate()
      return
    }
    pagerSpringActive = true
    SwipeSpringPhysics.reportFrameVelocity(this, pagerSpring.velocity)
    postInvalidateOnAnimation()
  }

  private fun recycleVelocityTracker() {
    velocityTracker?.recycle()
    velocityTracker = null
  }

  override fun onDetachedFromWindow() {
    super.onDetachedFromWindow()
    isScrubbingFastBar = false
    isScaling = false
    controller.onPageSizeRefined = null
    controller.onPageCropRefined = null
    pageRevealMs.clear()
    displayedPages.clear()
    mainHandler.removeCallbacks(settleRenderRunnable)
    cancelFlingAndAnimations()
    recycleVelocityTracker()
  }

  private companion object {
    const val MIN_RUBBER_ZOOM = 0.88f
    const val ZOOM_HI_RES_THRESHOLD = 1.45f
    const val MAX_RUBBER_ZOOM = 4.95f
    const val SCROLLER_NONE = 0
    const val SCROLLER_CONTINUOUS = 1
    const val SCROLLER_SINGLE_PAN = 2
    const val SCROLLER_PAGER_SNAP = 3

    // Process-wide lazily-allocated seamless 256x256 3-layer matte cotton-rag paper texture:
    // Layer 1: Soft organic pulp density clouding (32px seamless bilinear field)
    // Layer 2: Fine velvety matte mineral tooth (eliminates glossy OLED look)
    // Layer 3: Subtle wispy cotton-rag paper filaments (420 organic threads, zero yellow specks)
    val paperGrainPaint: Paint by lazy {
      val sz = 256
      val mask = 255
      val bmp = Bitmap.createBitmap(sz, sz, Bitmap.Config.ARGB_8888)
      val raw = IntArray(sz * sz)
      var s = 0x7A4D19E5
      for (i in raw.indices) {
        s = s * 1664525 + 1013904223
        raw[i] = (s ushr 24) and 0xFF
      }

      // Coarse 8x8 seamless pulp-density lattice (each cell spans 32px)
      val coarse = IntArray(64)
      for (i in coarse.indices) {
        s = s * 1664525 + 1013904223
        coarse[i] = ((s ushr 24) and 0xFF) - 128
      }

      // Signed matte height field (-128..+127)
      val field = IntArray(sz * sz)
      for (y in 0 until sz) {
        val yPrev = ((y - 1) and mask) * sz
        val yCur = y * sz
        val yNext = ((y + 1) and mask) * sz
        val cy0 = (y ushr 5) and 7
        val cy1 = (cy0 + 1) and 7
        val fy = y and 31
        val iy = 32 - fy

        for (x in 0 until sz) {
          val xPrev = (x - 1) and mask
          val xNext = (x + 1) and mask
          val xPrev2 = (x - 2) and mask
          val xNext2 = (x + 2) and mask

          // Bilinear seamless pulp clouding
          val cx0 = (x ushr 5) and 7
          val cx1 = (cx0 + 1) and 7
          val fx = x and 31
          val ix = 32 - fx
          val c00 = coarse[(cy0 shl 3) or cx0]
          val c10 = coarse[(cy0 shl 3) or cx1]
          val c01 = coarse[(cy1 shl 3) or cx0]
          val c11 = coarse[(cy1 shl 3) or cx1]
          val pulpCloud = ((c00 * ix + c10 * fx) * iy + (c01 * ix + c11 * fx) * fy) shr 10

          // Laid horizontal cotton weave + fine isotropic matte mineral tooth
          val fine = raw[yCur + x]
          val laid = (raw[yCur + xPrev2] + raw[yCur + xPrev] * 2 + fine * 2 + raw[yCur + xNext] * 2 + raw[yCur + xNext2]) ushr 3
          val vert = (raw[yPrev + x] + fine * 2 + raw[yNext + x]) ushr 2
          val microTooth = ((laid * 4 + vert * 3 + fine * 3) / 10) - 128

          field[yCur + x] = ((microTooth * 7 + pulpCloud * 3) / 10).coerceIn(-120, 120)
        }
      }

      // Layer 3: Scatter 420 subtle seamless cotton-rag micro-filaments (3-9px long)
      for (f in 0 until 420) {
        s = s * 1664525 + 1013904223
        var fx = (s ushr 24) and mask
        var fy = (s ushr 16) and mask
        val len = 3 + ((s ushr 12) and 7)
        val dx = if (((s ushr 11) and 1) == 0) 1 else -1
        val dyStep = ((s ushr 9) and 3) - 1 // -1, 0, 1, or 2
        val bright = ((s ushr 8) and 1) == 0
        val delta = if (bright) 28 else -26
        for (step in 0 until len) {
          val idx = (fy and mask) * sz + (fx and mask)
          field[idx] = (field[idx] + delta).coerceIn(-128, 127)
          fx += dx
          if (step % 3 == 1 && dyStep != 2) fy += dyStep
        }
      }

      val px = IntArray(sz * sz)
      for (i in px.indices) {
        val v = field[i]
        px[i] = when {
          v >= 6 -> {
            // Soft pale matte cotton catchlight (#FDFBF5)
            val a = (5 + (v - 6) / 4).coerceIn(5, 22)
            (a shl 24) or 0x00FDFBF5
          }
          v <= -6 -> {
            // Warm neutral mineral paper pore / cotton fiber shadow (#5B4F42)
            val a = (5 + (-v - 6) / 4).coerceIn(5, 24)
            (a shl 24) or 0x005B4F42
          }
          else -> 0
        }
      }

      bmp.setPixels(px, 0, sz, 0, 0, sz, sz)
      Paint(Paint.FILTER_BITMAP_FLAG).apply {
        shader = BitmapShader(bmp, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
      }
    }
  }
}
