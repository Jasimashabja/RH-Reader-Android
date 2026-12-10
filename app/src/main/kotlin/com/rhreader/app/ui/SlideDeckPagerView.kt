package com.rhreader.app.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.os.Build
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.ViewConfiguration
import android.widget.EdgeEffect
import android.widget.FrameLayout
import com.rhreader.app.ReadingMode
import com.rhreader.app.converter.CompiledHtml
import kotlin.math.abs

/**
 * 120 Hz pre-warmed 3-slot GPU slide pager for Single-Slide Focus mode (PPTX, PPSX, ODP, PPT):
 * - Keeps `prev`, `current`, and `next` slides already rasterized in offscreen GPU RenderNodes
 *   (zero reload flash, zero blank frames, side-by-side 1:1 finger tracking with a 14dp card gap).
 * - Uses [SwipeSpringPhysics.Spring1D] critically-damped harmonic spring physics with exact finger
 *   velocity carry-through and mid-flight touch catch for effortless rapid multi-slide swiping.
 * - Preserves pinch-to-zoom, zoomed 1-finger panning, double-tap zoom reset / mode toggle,
 *   single-tap HUD toggle, find-in-page, and Android 15+ Adaptive Refresh Rate velocity hints.
 */
@SuppressLint("ClickableViewAccessibility")
internal class SlideDeckPagerView(
  context: Context,
  private val compiled: CompiledHtml,
  initialSlideIndex: Int,
  initialReadingMode: ReadingMode,
  private val onSingleTap: () -> Unit,
  private val onDoubleTapExit: () -> Unit,
  private val onSlideChanged: (slideIndex: Int) -> Unit,
) : FrameLayout(context) {

  private class SlideSlot(val webView: ReaderWebView) {
    var loadedSlideIndex: Int = -1
    var loadedMode: ReadingMode? = null
  }

  private val totalSlides = compiled.slides.size.coerceAtLeast(1)
  private var readingMode: ReadingMode = initialReadingMode
  private var currentSlide: Int = initialSlideIndex.coerceIn(0, totalSlides - 1)

  private var prevSlot: SlideSlot? = null
  private var currSlot: SlideSlot
  private var nextSlot: SlideSlot? = null

  private val pageGapPx = context.dpF(14f)
  private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
  private val maxFlingVel = ViewConfiguration.get(context).scaledMaximumFlingVelocity.toFloat()

  private val leftEdge = EdgeEffect(context)
  private val rightEdge = EdgeEffect(context)

  private val spring = SwipeSpringPhysics.Spring1D()
  private var springActive = false
  private var pendingTargetDelta = 0
  private var dragX = 0f

  private var downRawX = 0f
  private var downRawY = 0f
  private var dragStartRawX = 0f
  private var dragBaseOffset = 0f
  private var lastMoveRawX = 0f
  private var lastMoveTimeMs = 0L
  private var isDragging = false
  private var multiTouch = false
  private var velocityTracker: VelocityTracker? = null
  private var pendingPreloadRunnable: Runnable? = null
  private var destroyed = false

  private val springFrameRunnable = object : Runnable {
    override fun run() {
      if (destroyed || !springActive) return
      val now = SystemClock.uptimeMillis()
      val running = spring.step(now)
      dragX = spring.position
      applySlotTransforms()
      SwipeSpringPhysics.reportFrameVelocity(this@SlideDeckPagerView, spring.velocity)
      if (running) {
        postOnAnimation(this)
      } else {
        springActive = false
        val delta = pendingTargetDelta
        pendingTargetDelta = 0
        if (delta != 0) {
          commitSlideRotation(delta, notify = true)
        } else {
          dragX = 0f
          applySlotTransforms()
        }
      }
    }
  }

  init {
    clipChildren = true
    clipToPadding = true
    setWillNotDraw(false)
    setBackgroundColor(backdropColorFor(readingMode))
    updateEdgeColors()

    currSlot = createSlot()
    if (totalSlides >= 2) {
      if (currentSlide + 1 < totalSlides) {
        nextSlot = createSlot()
      } else {
        prevSlot = createSlot()
      }
    }
    if (totalSlides >= 3) {
      if (prevSlot == null) prevSlot = createSlot()
      if (nextSlot == null) nextSlot = createSlot()
    }

    // Load active slide immediately so frame 1 paints with zero contention; warm neighbors on next frame.
    loadSlotIfNeeded(currSlot, currentSlide, force = true)
    applySlotTransforms()
    scheduleNeighborPreload()
  }

  private fun createSlot(): SlideSlot {
    val wv = ReaderWebView(
      context = context,
      onScrollChangedCallback = { _, _ -> },
      onSingleTapCallback = { onSingleTap() },
      onDoubleTapCallback = { _ -> onDoubleTapExit() },
      onSlideSwipeCallback = null,
    )
    wv.setMediaAssets(compiled.mediaAssets)
    wv.visibility = INVISIBLE
    addView(wv, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    return SlideSlot(wv)
  }

  private fun slideStepPx(): Float = (width.toFloat() + pageGapPx).coerceAtLeast(1f)

  private fun backdropColorFor(mode: ReadingMode): Int =
    when (mode) {
      ReadingMode.WHITE -> Color.parseColor("#ECEDF0")
      ReadingMode.PAPER -> Color.parseColor("#EBE2D4")
      ReadingMode.DARK -> Color.parseColor("#0C0E14")
    }

  private fun updateEdgeColors() {
    val c = when (readingMode) {
      ReadingMode.WHITE -> 0x2A334155
      ReadingMode.PAPER -> 0x2A6B5C4E
      ReadingMode.DARK -> 0x33CBD5E1
    }
    leftEdge.color = c
    rightEdge.color = c
  }

  private fun loadSlotIfNeeded(slot: SlideSlot?, slideIdx: Int, force: Boolean = false) {
    if (destroyed || slot == null) return
    if (slideIdx !in 0 until totalSlides) {
      slot.loadedSlideIndex = -1
      slot.webView.visibility = INVISIBLE
      return
    }
    if (!force && slot.loadedSlideIndex == slideIdx && slot.loadedMode == readingMode) return
    slot.loadedSlideIndex = slideIdx
    slot.loadedMode = readingMode
    val html = compiled.renderSingleSlideForWebView(slideIdx, readingMode)
    slot.webView.loadSingleSlideHtml(html, readingMode)
  }

  private fun cancelPendingPreload() {
    pendingPreloadRunnable?.let { removeCallbacks(it) }
    pendingPreloadRunnable = null
  }

  private fun scheduleNeighborPreload() {
    cancelPendingPreload()
    if (destroyed || totalSlides <= 1) return
    val task = Runnable {
      pendingPreloadRunnable = null
      if (destroyed) return@Runnable
      if (currentSlide + 1 < totalSlides) {
        loadSlotIfNeeded(nextSlot, currentSlide + 1)
      }
      if (currentSlide - 1 >= 0) {
        loadSlotIfNeeded(prevSlot, currentSlide - 1)
      }
      applySlotTransforms()
    }
    pendingPreloadRunnable = task
    post(task)
  }

  private fun applySlotTransforms() {
    val w = width
    val step = slideStepPx()

    // Position current slide cleanly at dragX with subtle depth transform.
    val currWv = currSlot.webView
    if (currWv.visibility != VISIBLE) currWv.visibility = VISIBLE
    currWv.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
    currWv.translationZ = 2f
    if (w <= 0) {
      currWv.translationX = 0f
      currWv.scaleX = 1f
      currWv.scaleY = 1f
      currWv.alpha = 1f
      // Keep neighbors hidden until layout width is known so they can never cover slide 1 at x=0.
      prevSlot?.webView?.visibility = INVISIBLE
      nextSlot?.webView?.visibility = INVISIBLE
      return
    }

    val currT = SwipeSpringPhysics.computePageTransform(dragX, step)
    currWv.translationX = dragX
    currWv.scaleX = currT.scale
    currWv.scaleY = currT.scale
    currWv.alpha = currT.alpha

    val prev = prevSlot
    val hasPrev = currentSlide > 0 && prev != null && prev.loadedSlideIndex == currentSlide - 1
    if (prev != null) {
      val wv = prev.webView
      wv.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
      wv.translationZ = 1f
      if (hasPrev) {
        val px = dragX - step
        val t = SwipeSpringPhysics.computePageTransform(px, step)
        wv.translationX = px
        wv.scaleX = t.scale
        wv.scaleY = t.scale
        wv.alpha = t.alpha
        if (wv.visibility != VISIBLE) wv.visibility = VISIBLE
      } else {
        wv.translationX = -step
        wv.scaleX = 1f
        wv.scaleY = 1f
        wv.alpha = 1f
        if (wv.visibility != INVISIBLE) wv.visibility = INVISIBLE
      }
    }

    val next = nextSlot
    val hasNext = currentSlide + 1 < totalSlides && next != null && next.loadedSlideIndex == currentSlide + 1
    if (next != null) {
      val wv = next.webView
      wv.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
      wv.translationZ = 1f
      if (hasNext) {
        val nx = dragX + step
        val t = SwipeSpringPhysics.computePageTransform(nx, step)
        wv.translationX = nx
        wv.scaleX = t.scale
        wv.scaleY = t.scale
        wv.alpha = t.alpha
        if (wv.visibility != VISIBLE) wv.visibility = VISIBLE
      } else {
        wv.translationX = step
        wv.scaleX = 1f
        wv.scaleY = 1f
        wv.alpha = 1f
        if (wv.visibility != INVISIBLE) wv.visibility = INVISIBLE
      }
    }
  }

  private fun commitSlideRotation(delta: Int, notify: Boolean) {
    if (delta == 1 && currentSlide + 1 < totalSlides) {
      val incoming = nextSlot
      if (incoming != null) {
        val oldPrev = prevSlot
        currSlot.webView.resetZoomIfNeeded()
        prevSlot = currSlot
        currSlot = incoming
        nextSlot = oldPrev
        currentSlide++
      }
    } else if (delta == -1 && currentSlide > 0) {
      val incoming = prevSlot
      if (incoming != null) {
        val oldNext = nextSlot
        currSlot.webView.resetZoomIfNeeded()
        nextSlot = currSlot
        currSlot = incoming
        prevSlot = oldNext
        currentSlide--
      }
    }
    dragX = 0f
    // Guarantee active slot matches currentSlide even under rapid multi-flick chaining.
    loadSlotIfNeeded(currSlot, currentSlide)
    applySlotTransforms()
    scheduleNeighborPreload()
    if (notify) {
      onSlideChanged(currentSlide)
    }
  }

  private fun startSpringTo(delta: Int, initialVelocity: Float) {
    if (delta == 1 && currentSlide + 1 < totalSlides) {
      loadSlotIfNeeded(nextSlot, currentSlide + 1)
    } else if (delta == -1 && currentSlide > 0) {
      loadSlotIfNeeded(prevSlot, currentSlide - 1)
    }
    val step = slideStepPx()
    val targetX = when (delta) {
      1 -> -step
      -1 -> step
      else -> 0f
    }
    pendingTargetDelta = delta
    removeCallbacks(springFrameRunnable)
    spring.start(
      startPos = dragX,
      targetPos = targetX,
      initialVelocity = initialVelocity,
      nowMs = SystemClock.uptimeMillis(),
    )
    if (spring.isFinished) {
      springActive = false
      pendingTargetDelta = 0
      if (delta != 0) {
        commitSlideRotation(delta, notify = true)
      } else {
        dragX = 0f
        applySlotTransforms()
      }
      return
    }
    springActive = true
    SwipeSpringPhysics.reportFrameVelocity(this, spring.velocity)
    postOnAnimation(springFrameRunnable)
  }

  private fun stopSpringAndCatchIfMidFlight(): Boolean {
    if (!springActive) return false
    springActive = false
    removeCallbacks(springFrameRunnable)
    spring.abort()
    val pending = pendingTargetDelta
    pendingTargetDelta = 0
    val step = slideStepPx()
    if (pending == 1 && dragX <= -step * 0.5f && currentSlide + 1 < totalSlides && nextSlot != null) {
      val rem = dragX + step
      commitSlideRotation(1, notify = true)
      dragX = rem
      applySlotTransforms()
    } else if (pending == -1 && dragX >= step * 0.5f && currentSlide > 0 && prevSlot != null) {
      val rem = dragX - step
      commitSlideRotation(-1, notify = true)
      dragX = rem
      applySlotTransforms()
    }
    return abs(dragX) > 1f
  }

  fun currentSlideIndex(): Int = currentSlide

  fun activeWebView(): ReaderWebView = currSlot.webView

  fun playFocusEnterAnimation() {
    if (destroyed) return
    animate().cancel()
    scaleX = 0.965f
    scaleY = 0.965f
    alpha = 0.55f
    animate()
      .scaleX(1f)
      .scaleY(1f)
      .alpha(1f)
      .setDuration(155L)
      .setInterpolator(SnappyOutInterpolator)
      .start()
  }

  fun setReadingMode(mode: ReadingMode) {
    if (destroyed || readingMode == mode) return
    readingMode = mode
    setBackgroundColor(backdropColorFor(mode))
    updateEdgeColors()
    loadSlotIfNeeded(currSlot, currentSlide, force = true)
    scheduleNeighborPreload()
    invalidate()
  }

  fun jumpToSlide(targetIndex: Int, animate: Boolean = true) {
    if (destroyed) return
    val safeTarget = targetIndex.coerceIn(0, totalSlides - 1)
    if (safeTarget == currentSlide) {
      if (abs(dragX) > 0.5f || springActive) {
        startSpringTo(0, 0f)
      }
      return
    }
    if (!springActive && animate && width > 0) {
      if (safeTarget == currentSlide + 1 && nextSlot?.loadedSlideIndex == safeTarget) {
        triggerHaptic(HapticFeedbackConstants.CLOCK_TICK)
        startSpringTo(1, -width * 2.1f)
        return
      }
      if (safeTarget == currentSlide - 1 && prevSlot?.loadedSlideIndex == safeTarget) {
        triggerHaptic(HapticFeedbackConstants.CLOCK_TICK)
        startSpringTo(-1, width * 2.1f)
        return
      }
    }
    springActive = false
    removeCallbacks(springFrameRunnable)
    spring.abort()
    pendingTargetDelta = 0
    dragX = 0f
    currentSlide = safeTarget
    currSlot.webView.resetZoomIfNeeded()
    loadSlotIfNeeded(currSlot, currentSlide, force = true)
    applySlotTransforms()
    scheduleNeighborPreload()
    if (animate) {
      currSlot.webView.alpha = 0.82f
      currSlot.webView.animate().alpha(1f).setDuration(110L).setInterpolator(SnappyOutInterpolator).start()
    }
    onSlideChanged(currentSlide)
  }

  override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
    super.onSizeChanged(w, h, oldw, oldh)
    if (w > 0 && h > 0) {
      if (oldw > 0 && w != oldw && (springActive || abs(dragX) > 0.5f)) {
        springActive = false
        removeCallbacks(springFrameRunnable)
        spring.abort()
        val delta = pendingTargetDelta
        pendingTargetDelta = 0
        if (delta != 0) {
          commitSlideRotation(delta, notify = true)
        } else {
          dragX = 0f
        }
      }
      leftEdge.setSize(h, w)
      rightEdge.setSize(h, w)
      applySlotTransforms()
    }
  }

  private fun trackRawMovement(ev: MotionEvent) {
    val vt = velocityTracker ?: return
    val copy = MotionEvent.obtain(ev)
    copy.setLocation(ev.rawX, ev.rawY)
    vt.addMovement(copy)
    copy.recycle()
  }

  private fun recycleVelocityTracker() {
    velocityTracker?.recycle()
    velocityTracker = null
  }

  private fun pullEdge(edge: EdgeEffect, deltaFraction: Float, displacement: Float) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
      edge.onPullDistance(deltaFraction, displacement)
    } else {
      edge.onPull(deltaFraction, displacement)
    }
    postInvalidateOnAnimation()
  }

  private fun releaseEdges() {
    var released = false
    if (!leftEdge.isFinished) {
      leftEdge.onRelease()
      released = true
    }
    if (!rightEdge.isFinished) {
      rightEdge.onRelease()
      released = true
    }
    if (released) postInvalidateOnAnimation()
  }

  override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
    if (destroyed || totalSlides <= 1 || width <= 0) return false
    when (ev.actionMasked) {
      MotionEvent.ACTION_DOWN -> {
        multiTouch = false
        isDragging = false
        downRawX = ev.rawX
        downRawY = ev.rawY
        lastMoveRawX = ev.rawX
        lastMoveTimeMs = ev.eventTime
        if (velocityTracker == null) velocityTracker = VelocityTracker.obtain()
        velocityTracker?.clear()
        trackRawMovement(ev)

        // Catch an in-flight slide right under the user's thumb with zero jump!
        if (stopSpringAndCatchIfMidFlight()) {
          isDragging = true
          dragStartRawX = ev.rawX
          dragBaseOffset = dragX
          return true
        }
        return false
      }
      MotionEvent.ACTION_POINTER_DOWN -> {
        multiTouch = true
        if (isDragging) {
          isDragging = false
          releaseEdges()
          startSpringTo(0, 0f)
        }
        return false
      }
      MotionEvent.ACTION_MOVE -> {
        if (multiTouch || ev.pointerCount >= 2 || currSlot.webView.isZoomedIn()) {
          return false
        }
        trackRawMovement(ev)
        val dx = ev.rawX - downRawX
        val dy = ev.rawY - downRawY
        if (abs(dx) > touchSlop && abs(dx) > abs(dy) * 1.15f) {
          isDragging = true
          // Start smoothly from 0px at slop crossing (zero initial jump!).
          dragStartRawX = ev.rawX
          dragBaseOffset = dragX
          lastMoveRawX = ev.rawX
          lastMoveTimeMs = ev.eventTime
          return true
        }
        return false
      }
      MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
        if (!isDragging) {
          recycleVelocityTracker()
        }
        return false
      }
    }
    return false
  }

  override fun onTouchEvent(ev: MotionEvent): Boolean {
    if (destroyed || totalSlides <= 1 || width <= 0) return false
    when (ev.actionMasked) {
      MotionEvent.ACTION_DOWN -> {
        return true
      }
      MotionEvent.ACTION_POINTER_DOWN -> {
        multiTouch = true
        if (isDragging) {
          isDragging = false
          releaseEdges()
          startSpringTo(0, 0f)
        }
        recycleVelocityTracker()
        return true
      }
      MotionEvent.ACTION_MOVE -> {
        if (!isDragging || multiTouch || ev.pointerCount >= 2) return true
        trackRawMovement(ev)
        val deltaRawX = ev.rawX - lastMoveRawX
        val rawDrag = dragBaseOffset + (ev.rawX - dragStartRawX)
        val step = slideStepPx()
        val w = width.toFloat().coerceAtLeast(1f)
        val h = height.toFloat().coerceAtLeast(1f)
        val dispY = (ev.y / h).coerceIn(0f, 1f)
        val dtMs = (ev.eventTime - lastMoveTimeMs).coerceAtLeast(1L)
        val instVel = (deltaRawX * 1000f) / dtMs.toFloat()
        lastMoveRawX = ev.rawX
        lastMoveTimeMs = ev.eventTime

        if (rawDrag > 0f && currentSlide == 0) {
          dragX = SwipeSpringPhysics.rubberBand(rawDrag, w)
          if (deltaRawX > 0f) {
            pullEdge(leftEdge, deltaRawX / (w * 2.5f), 1f - dispY)
          }
        } else if (rawDrag < 0f && currentSlide >= totalSlides - 1) {
          dragX = SwipeSpringPhysics.rubberBand(rawDrag, w)
          if (deltaRawX < 0f) {
            pullEdge(rightEdge, -deltaRawX / (w * 2.5f), dispY)
          }
        } else {
          // Immediately warm incoming neighbor if rapid multi-flick caught before post() ran.
          if (rawDrag < -2f && currentSlide + 1 < totalSlides) {
            loadSlotIfNeeded(nextSlot, currentSlide + 1)
          } else if (rawDrag > 2f && currentSlide > 0) {
            loadSlotIfNeeded(prevSlot, currentSlide - 1)
          }
          dragX = rawDrag.coerceIn(-step * 1.04f, step * 1.04f)
        }
        applySlotTransforms()
        SwipeSpringPhysics.reportFrameVelocity(this, instVel)
        return true
      }
      MotionEvent.ACTION_UP -> {
        if (!isDragging) {
          recycleVelocityTracker()
          return false
        }
        isDragging = false
        releaseEdges()
        var vx = 0f
        velocityTracker?.let { vt ->
          vt.computeCurrentVelocity(1000, maxFlingVel)
          vx = vt.xVelocity.takeIf { it.isFinite() } ?: 0f
        }
        recycleVelocityTracker()

        val canPrev = currentSlide > 0 && prevSlot != null
        val canNext = currentSlide + 1 < totalSlides && nextSlot != null
        val stepDir = SwipeSpringPhysics.resolveSwipeStep(
          dragX = dragX,
          velocityX = vx,
          pageWidth = width.toFloat(),
          canGoPrev = canPrev,
          canGoNext = canNext,
          density = resources.displayMetrics.density,
        )
        if (stepDir != 0) {
          triggerHaptic(HapticFeedbackConstants.CLOCK_TICK)
        }
        startSpringTo(stepDir, vx)
        return true
      }
      MotionEvent.ACTION_CANCEL -> {
        isDragging = false
        releaseEdges()
        recycleVelocityTracker()
        startSpringTo(0, 0f)
        return true
      }
    }
    return super.onTouchEvent(ev)
  }

  override fun draw(canvas: Canvas) {
    super.draw(canvas)
    var needsInvalidate = false
    val w = width
    val h = height
    if (w > 0 && h > 0) {
      if (!leftEdge.isFinished) {
        val save = canvas.save()
        canvas.rotate(270f)
        canvas.translate(-h.toFloat(), 0f)
        leftEdge.setSize(h, w)
        if (leftEdge.draw(canvas)) needsInvalidate = true
        canvas.restoreToCount(save)
      }
      if (!rightEdge.isFinished) {
        val save = canvas.save()
        canvas.rotate(90f)
        canvas.translate(0f, -w.toFloat())
        rightEdge.setSize(h, w)
        if (rightEdge.draw(canvas)) needsInvalidate = true
        canvas.restoreToCount(save)
      }
    }
    if (needsInvalidate) {
      postInvalidateOnAnimation()
    }
  }

  fun destroySafely() {
    if (destroyed) return
    destroyed = true
    springActive = false
    removeCallbacks(springFrameRunnable)
    cancelPendingPreload()
    animate().cancel()
    recycleVelocityTracker()
    val slots = listOfNotNull(prevSlot, currSlot, nextSlot)
    prevSlot = null
    nextSlot = null
    for (s in slots) {
      s.webView.destroySafely()
    }
    removeAllViews()
  }
}
