package com.rhreader.app.ui

import android.os.Build
import android.view.View
import kotlin.math.abs
import kotlin.math.exp

/**
 * Pure-Kotlin, zero-dependency 120 Hz swipe physics shared by both [SlideDeckPagerView]
 * (PPTX / PPSX / ODP / PPT Single-Slide Focus mode) and [PdfCanvasView] (PDF Single-Page mode).
 *
 * Uses the exact closed-form analytical solution of a critically-damped harmonic oscillator
 * (`zeta = 1.0`) so motion is 100% refresh-rate independent (60/90/120/144 Hz), carries thumb
 * release velocity seamlessly with zero hitch, and mathematically guarantees zero overshoot past
 * the resting page slot.
 */
internal object SwipeSpringPhysics {

  const val BASE_OMEGA = 19.5f
  const val MAX_OMEGA = 36.0f
  const val SETTLE_POS_PX = 0.45f
  const val SETTLE_VEL_PX_PER_SEC = 10.0f
  private const val VELOCITY_PROJECTION_SEC = 0.14f
  private const val COMMIT_DISTANCE_FRAC = 0.30f

  data class PageTransform(
    val scale: Float,
    val alpha: Float,
  )

  /**
   * Closed-form critically-damped 1D spring:
   *   `x(t) = (x0 + (v0 + omega * x0) * t) * exp(-omega * t)`
   *   `v(t) = (v0 - omega * (v0 + omega * x0) * t) * exp(-omega * t)`
   */
  class Spring1D {
    private var target = 0f
    private var x0 = 0f
    private var v0 = 0f
    private var omega = BASE_OMEGA
    private var startTimeMs = 0L

    var position: Float = 0f
      private set
    var velocity: Float = 0f
      private set
    var isFinished: Boolean = true
      private set

    fun start(
      startPos: Float,
      targetPos: Float,
      initialVelocity: Float,
      nowMs: Long,
    ) {
      target = targetPos
      x0 = startPos - targetPos
      val rawV0 = if (initialVelocity.isFinite()) initialVelocity.coerceIn(-18000f, 18000f) else 0f

      if (abs(x0) <= SETTLE_POS_PX && abs(rawV0) <= SETTLE_VEL_PX_PER_SEC) {
        position = targetPos
        velocity = 0f
        isFinished = true
        return
      }

      // Dynamically tighten omega for fast power-flicks toward target and cap v0 at omega * |x0|
      // so fast swipes finish crisply while guaranteeing 0.0 px overshoot past the landing page.
      val movingTowardTarget = (x0 > 0f && rawV0 < 0f) || (x0 < 0f && rawV0 > 0f)
      val effOmega = if (movingTowardTarget) {
        val needed = abs(rawV0) / abs(x0).coerceAtLeast(48f)
        needed.coerceIn(BASE_OMEGA, MAX_OMEGA)
      } else {
        BASE_OMEGA
      }
      val maxNoOvershootVel = effOmega * abs(x0)
      v0 = if (movingTowardTarget) {
        rawV0.coerceIn(-maxNoOvershootVel, maxNoOvershootVel)
      } else {
        rawV0.coerceIn(-3600f, 3600f)
      }
      omega = effOmega
      startTimeMs = nowMs
      position = startPos
      velocity = v0
      isFinished = false
    }

    fun step(nowMs: Long): Boolean {
      if (isFinished) return false
      val dtSec = ((nowMs - startTimeMs).coerceAtLeast(0L) / 1000f).coerceAtMost(1.25f)
      val decay = exp((-omega * dtSec).toDouble()).toFloat()
      val c2 = v0 + omega * x0
      val disp = (x0 + c2 * dtSec) * decay
      val vel = (v0 - omega * c2 * dtSec) * decay

      if (dtSec >= 0.008f && abs(disp) <= SETTLE_POS_PX && abs(vel) <= SETTLE_VEL_PX_PER_SEC) {
        position = target
        velocity = 0f
        isFinished = true
        return false
      }
      if (dtSec >= 0.95f) {
        position = target
        velocity = 0f
        isFinished = true
        return false
      }
      position = target + disp
      velocity = vel
      return true
    }

    fun abort() {
      isFinished = true
      velocity = 0f
    }
  }

  /**
   * Velocity-projected swipe target resolver:
   * - Quick flicks advance cleanly even with small drag distance.
   * - Dragging partway and flicking back cancels cleanly to `0` instead of snapping the wrong way.
   * - Slow drags commit past 30% of page width.
   */
  fun resolveSwipeStep(
    dragX: Float,
    velocityX: Float,
    pageWidth: Float,
    canGoPrev: Boolean,
    canGoNext: Boolean,
    density: Float = 2.5f,
  ): Int {
    val safeW = pageWidth.coerceAtLeast(1f)
    val safeDensity = density.coerceIn(1f, 5f)
    val vx = if (velocityX.isFinite()) velocityX else 0f
    val flickVel = (180f * safeDensity).coerceIn(380f, 760f)
    val cancelFlickVel = flickVel * 0.75f
    val commitDist = safeW * COMMIT_DISTANCE_FRAC
    val projected = dragX + vx * VELOCITY_PROJECTION_SEC

    if (dragX < 0f || (dragX == 0f && vx < -flickVel)) {
      if (!canGoNext) return 0
      if (vx > cancelFlickVel) return 0
      return if (dragX <= -commitDist || projected <= -commitDist || vx <= -flickVel) 1 else 0
    }
    if (dragX > 0f || (dragX == 0f && vx > flickVel)) {
      if (!canGoPrev) return 0
      if (vx < -cancelFlickVel) return 0
      return if (dragX >= commitDist || projected >= commitDist || vx >= flickVel) -1 else 0
    }
    return 0
  }

  /** Smooth hyperbolic asymptotic resistance at first/last slide boundaries (never exceeds 26% of width). */
  fun rubberBand(offset: Float, dimension: Float): Float {
    if (offset == 0f) return 0f
    val limit = dimension.coerceAtLeast(1f) * 0.26f
    val d = abs(offset)
    val damped = (1f - 1f / ((d * 0.55f / limit) + 1f)) * limit
    return if (offset < 0f) -damped else damped
  }

  /** Cohesive gallery-grade depth transform applied identically to outgoing and incoming pages/slides. */
  fun computePageTransform(offsetFromCenter: Float, slideStep: Float): PageTransform {
    val safeStep = slideStep.coerceAtLeast(1f)
    val frac = (abs(offsetFromCenter) / safeStep).coerceIn(0f, 1f)
    val scale = 1f - 0.032f * frac
    val alpha = (1f - 0.14f * frac).coerceIn(0.84f, 1f)
    return PageTransform(scale = scale, alpha = alpha)
  }

  /** Hints Android 15+ Adaptive Refresh Rate (ARR) to stay locked at 120 Hz while swiping/settling. */
  fun reportFrameVelocity(view: View, velocityPxPerSec: Float) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
      val v = abs(velocityPxPerSec)
      if (v.isFinite() && v > 0f) {
        view.setFrameContentVelocity(v)
      }
    }
  }
}
