package com.rhreader.app

import com.rhreader.app.converter.CompiledHtml
import com.rhreader.app.ui.SwipeSpringPhysics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class SwipeSpringPhysicsTest {

  @Test
  fun criticallyDampedSpringPreservesReleaseVelocityAndConvergesWithZeroOvershoot() {
    val spring = SwipeSpringPhysics.Spring1D()
    val target = -1120f
    spring.start(startPos = -320f, targetPos = target, initialVelocity = -3400f, nowMs = 1000L)
    assertFalse(spring.isFinished)
    assertEquals(-320f, spring.position, 0.01f)
    assertEquals(-3400f, spring.velocity, 1f)

    var prev = spring.position
    var t = 1000L
    var steps = 0
    while (!spring.isFinished && steps < 180) {
      t += 8L // 125 Hz frames
      spring.step(t)
      // Must progress monotonically toward target (-1120f) with 0.0 px overshoot!
      assertTrue("Expected monotonic descent: prev=$prev curr=${spring.position}", spring.position <= prev + 0.05f)
      assertTrue("Overshot target: ${spring.position} < $target", spring.position >= target - 0.01f)
      prev = spring.position
      steps++
    }
    assertTrue("Spring should settle well within 500ms", spring.isFinished)
    assertEquals(target, spring.position, 0.01f)
    assertEquals(0f, spring.velocity, 0.01f)
  }

  @Test
  fun extremePowerFlickSnapsCrisplyWithoutOvershootingTarget() {
    val spring = SwipeSpringPhysics.Spring1D()
    val target = -1080f
    spring.start(startPos = -780f, targetPos = target, initialVelocity = -12000f, nowMs = 500L)

    var t = 500L
    var settledAtMs = -1L
    for (i in 1..120) {
      t += 8L
      val running = spring.step(t)
      assertTrue("Power flick overshot target: ${spring.position}", spring.position >= target - 0.01f)
      if (!running) {
        settledAtMs = t - 500L
        break
      }
    }
    assertTrue("Power flick should finish cleanly", spring.isFinished)
    assertTrue("Power flick should settle swiftly (<260ms), was ${settledAtMs}ms", settledAtMs in 16L..260L)
  }

  @Test
  fun springIsRefreshRateIndependentBetween60HzAnd120Hz() {
    val s60 = SwipeSpringPhysics.Spring1D()
    val s120 = SwipeSpringPhysics.Spring1D()
    s60.start(startPos = -180f, targetPos = -1080f, initialVelocity = -2200f, nowMs = 0L)
    s120.start(startPos = -180f, targetPos = -1080f, initialVelocity = -2200f, nowMs = 0L)

    s60.step(96L)
    for (ms in 8L..96L step 8L) {
      s120.step(ms)
    }
    assertEquals(s60.position, s120.position, 0.001f)
    assertEquals(s60.velocity, s120.velocity, 0.001f)
  }

  @Test
  fun resolveSwipeStepHonorsQuickFlicksSlowDragsCancelFlicksAndBoundaries() {
    val w = 1080f
    // Quick short flick left -> advances to next slide (+1)
    assertEquals(1, SwipeSpringPhysics.resolveSwipeStep(-60f, -950f, w, canGoPrev = true, canGoNext = true, density = 3f))
    // Quick short flick right -> moves to previous slide (-1)
    assertEquals(-1, SwipeSpringPhysics.resolveSwipeStep(55f, 920f, w, canGoPrev = true, canGoNext = true, density = 3f))
    // Slow release past 30% -> commits
    assertEquals(1, SwipeSpringPhysics.resolveSwipeStep(-360f, 0f, w, canGoPrev = true, canGoNext = true, density = 3f))
    // Slow release under 30% -> stays
    assertEquals(0, SwipeSpringPhysics.resolveSwipeStep(-220f, 0f, w, canGoPrev = true, canGoNext = true, density = 3f))
    // Dragged left 40% then flicked right to cancel -> stays (0), never jumps to prev (-1)
    assertEquals(0, SwipeSpringPhysics.resolveSwipeStep(-430f, 800f, w, canGoPrev = true, canGoNext = true, density = 3f))
    // Respects first/last slide boundaries
    assertEquals(0, SwipeSpringPhysics.resolveSwipeStep(400f, 1500f, w, canGoPrev = false, canGoNext = true, density = 3f))
    assertEquals(0, SwipeSpringPhysics.resolveSwipeStep(-400f, -1500f, w, canGoPrev = true, canGoNext = false, density = 3f))
  }

  @Test
  fun rubberBandIsMonotonicAndAsymptoticallyBounded() {
    val w = 1080f
    val small = SwipeSpringPhysics.rubberBand(100f, w)
    val med = SwipeSpringPhysics.rubberBand(500f, w)
    val huge = SwipeSpringPhysics.rubberBand(5000f, w)
    assertTrue(small > 0f && small < 100f)
    assertTrue(med > small)
    assertTrue(huge > med)
    assertTrue("Must stay strictly under 26% of width", huge < w * 0.26f)
    assertEquals(-small, SwipeSpringPhysics.rubberBand(-100f, w), 0.001f)
  }

  @Test
  fun pageTransformIsSymmetricForOutgoingAndIncomingPages() {
    val center = SwipeSpringPhysics.computePageTransform(0f, 1100f)
    assertEquals(1f, center.scale, 0.0001f)
    assertEquals(1f, center.alpha, 0.0001f)

    val leftHalf = SwipeSpringPhysics.computePageTransform(-550f, 1100f)
    val rightHalf = SwipeSpringPhysics.computePageTransform(550f, 1100f)
    assertEquals(leftHalf.scale, rightHalf.scale, 0.0001f)
    assertEquals(leftHalf.alpha, rightHalf.alpha, 0.0001f)
    assertTrue(leftHalf.scale in 0.96f..0.995f)
    assertTrue(abs(leftHalf.alpha - 0.93f) < 0.01f)
  }

  @Test
  fun singleSlideRenderUsesEagerImageDecodeWhileContinuousKeepsLazyLoading() {
    val compiled = CompiledHtml(
      title = "Deck",
      css = "",
      bodyHtml = "<div class=\"slide\"><img loading=\"lazy\" src=\"https://rh.local/m/0\"/></div>",
      isSlideDeck = true,
      slides = listOf("<div class=\"slide\"><img loading=\"lazy\" src=\"https://rh.local/m/0\"/></div>"),
    )
    val singleHtml = compiled.renderSingleSlideForWebView(0, ReadingMode.WHITE)
    val contHtml = compiled.renderForWebView(ReadingMode.WHITE, singlePageMode = false)
    assertTrue(singleHtml.contains("loading=\"eager\" decoding=\"sync\""))
    assertFalse(singleHtml.contains("loading=\"lazy\""))
    assertTrue(contHtml.contains("loading=\"lazy\""))
  }
}
