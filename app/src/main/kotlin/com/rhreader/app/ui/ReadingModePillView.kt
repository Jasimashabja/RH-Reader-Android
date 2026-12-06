package com.rhreader.app.ui

import android.content.Context
import android.graphics.Typeface
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.rhreader.app.ReadingMode

/**
 * Flagship top-right Liquid Glass 3-mode reading switcher (White | Paper | Dark).
 * Features a smooth sliding frosted-cream active capsule behind the row (zero Z-occlusion),
 * Canvas vector icons, tactile haptics, and layout-safe slide physics.
 */
internal class ReadingModePillView(
  context: Context,
  initialMode: ReadingMode,
  private val onModeSelected: (ReadingMode) -> Unit,
) : FrameLayout(context) {

  private data class Segment(
    val mode: ReadingMode,
    val container: LinearLayout,
    val icon: VectorIconView,
    val label: TextView,
  )

  private val outerPadPx = context.dp(3.5f).coerceAtLeast(3)
  private val activeThumb: View
  private val row: LinearLayout
  private val segments: List<Segment>

  private var currentMode: ReadingMode = initialMode
  private var thumbInitialized = false
  private var isSlidingThumb = false

  init {
    setPadding(outerPadPx, outerPadPx, outerPadPx, outerPadPx)
    clipChildren = false
    clipToPadding = false

    // Keep elevation = 0f so activeThumb ALWAYS draws strictly behind `row` on API 21+.
    activeThumb = View(context)
    addView(activeThumb, LayoutParams(context.dp(56f), LayoutParams.MATCH_PARENT, Gravity.START or Gravity.CENTER_VERTICAL))

    row = LinearLayout(context).apply {
      orientation = LinearLayout.HORIZONTAL
      gravity = Gravity.CENTER_VERTICAL
    }

    segments = listOf(
      createSegment(ReadingMode.WHITE, IconKind.SUN, "White"),
      createSegment(ReadingMode.PAPER, IconKind.PAPER, "Paper"),
      createSegment(ReadingMode.DARK, IconKind.MOON, "Dark"),
    )
    for (seg in segments) {
      row.addView(seg.container)
    }
    addView(row, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))

    row.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
      if (!isSlidingThumb) {
        positionThumb(animate = false)
      }
    }

    applyModeAppearance(initialMode, animateThumb = false)
  }

  private fun createSegment(mode: ReadingMode, iconKind: IconKind, title: String): Segment {
    val icon = VectorIconView(context, iconKind, 0xFFFFF6EC.toInt())
    val label = TextView(context).apply {
      text = title
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.4f)
      typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
      letterSpacing = 0.01f
    }
    val box = LinearLayout(context).apply {
      orientation = LinearLayout.HORIZONTAL
      gravity = Gravity.CENTER
      setPadding(context.dp(9.5f), context.dp(6.5f), context.dp(10.5f), context.dp(6.5f))
      isClickable = true
      addView(icon, LinearLayout.LayoutParams(context.dp(14f), context.dp(14f)))
      addView(
        label,
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
          marginStart = context.dp(4.5f)
        },
      )
      setOnClickListener {
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        icon.animate().cancel()
        icon.scaleX = 0.84f
        icon.scaleY = 0.84f
        icon.animate()
          .scaleX(1f)
          .scaleY(1f)
          .setDuration(190L)
          .setInterpolator(SnappyOutInterpolator)
          .start()
        if (currentMode != mode) {
          applyModeAppearance(mode, animateThumb = true)
          onModeSelected(mode)
        } else {
          onModeSelected(mode)
        }
      }
    }
    return Segment(mode, box, icon, label)
  }

  fun setMode(mode: ReadingMode, animateThumb: Boolean = true) {
    if (currentMode == mode && thumbInitialized) return
    applyModeAppearance(mode, animateThumb)
  }

  private fun applyModeAppearance(mode: ReadingMode, animateThumb: Boolean) {
    currentMode = mode
    val (topFill, botFill, topRim, botRim, sheen, shadow) = when (mode) {
      ReadingMode.WHITE -> GlassSpec(
        topFill = 0xD94A0D23.toInt(),
        botFill = 0xE82D0715.toInt(),
        topRim = 0x6AFFF2E2,
        botRim = 0x20FFF2E2,
        sheen = 0x20FFF2E2,
        shadow = 0x5E3A0718,
      )
      ReadingMode.PAPER -> GlassSpec(
        topFill = 0xDC3D1E1A.toInt(),
        botFill = 0xEA261210.toInt(),
        topRim = 0x62FFF2DF,
        botRim = 0x1EFFF2DF,
        sheen = 0x1EFFF2DF,
        shadow = 0x5A2E170F,
      )
      ReadingMode.DARK -> GlassSpec(
        topFill = 0xDE240C15.toInt(),
        botFill = 0xEC13070C.toInt(),
        topRim = 0x58FFF2E2,
        botRim = 0x18FFF2E2,
        sheen = 0x18FFF2E2,
        shadow = 0xCC000000.toInt(),
      )
    }

    background = liquidGlassPanel(
      topFill = topFill,
      bottomFill = botFill,
      radiusPx = context.dpF(20f),
      topRim = topRim,
      bottomRim = botRim,
      sheenTop = sheen,
      strokePx = context.dpF(0.85f).coerceAtLeast(1f),
    )
    setTintedElevation(8f, shadow)

    val thumbTop = when (mode) {
      ReadingMode.WHITE -> 0xFAFFFDFB.toInt()
      ReadingMode.PAPER -> 0xFAF8EFE0.toInt()
      ReadingMode.DARK -> 0xF5FFF4E8.toInt()
    }
    val thumbBot = when (mode) {
      ReadingMode.WHITE -> 0xF2F7EDE4.toInt()
      ReadingMode.PAPER -> 0xF2EFE2CC.toInt()
      ReadingMode.DARK -> 0xEEF0DFCE.toInt()
    }
    activeThumb.background = liquidGlassPanel(
      topFill = thumbTop,
      bottomFill = thumbBot,
      radiusPx = context.dpF(16.5f),
      topRim = 0xFFFFFFFF.toInt(),
      bottomRim = 0x24521224,
      sheenTop = 0x33FFFFFF,
      strokePx = context.dpF(0.7f).coerceAtLeast(1f),
    )

    val activeInk = when (mode) {
      ReadingMode.PAPER -> 0xFF331812.toInt()
      else -> 0xFF3A0819.toInt()
    }
    val inactiveInk = 0xCCFFF2E2.toInt()

    for (seg in segments) {
      val active = seg.mode == mode
      val ink = if (active) activeInk else inactiveInk
      seg.icon.setTint(ink)
      seg.label.setTextColor(ink)
      seg.label.typeface = Typeface.create("sans-serif-medium", if (active) Typeface.BOLD else Typeface.NORMAL)
    }

    val shouldAnimate = animateThumb && thumbInitialized
    if (shouldAnimate) {
      isSlidingThumb = true
      post { positionThumb(animate = true) }
    } else {
      positionThumb(animate = false)
    }
  }

  private fun positionThumb(animate: Boolean) {
    val activeSeg = segments.firstOrNull { it.mode == currentMode } ?: return
    val targetW = activeSeg.container.width
    val targetH = activeSeg.container.height
    if (targetW <= 0 || targetH <= 0) return

    val targetX = activeSeg.container.left.toFloat()
    val lp = activeThumb.layoutParams
    if (lp.width != targetW || lp.height != targetH) {
      lp.width = targetW
      lp.height = targetH
      activeThumb.layoutParams = lp
    }

    activeThumb.animate().cancel()
    if (animate) {
      isSlidingThumb = true
      activeThumb.animate()
        .translationX(targetX)
        .setDuration(200L)
        .setInterpolator(SnappyOutInterpolator)
        .withEndAction { isSlidingThumb = false }
        .start()
    } else {
      isSlidingThumb = false
      activeThumb.translationX = targetX
    }
    thumbInitialized = true
  }

  private data class GlassSpec(
    val topFill: Int,
    val botFill: Int,
    val topRim: Int,
    val botRim: Int,
    val sheen: Int,
    val shadow: Int,
  )
}
