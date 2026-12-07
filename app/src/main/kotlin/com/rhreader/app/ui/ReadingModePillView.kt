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
 * Styled in refined Warm Beige / Champagne Sand liquid glass (Light & Paper) and
 * Smoked Umber glass with a Warm Beige active capsule (Dark), with zero Z-occlusion.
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
    val icon = VectorIconView(context, iconKind, 0xFF251F1A.toInt())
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
    if (mode == ReadingMode.PAPER) {
      // Flat, borderless, unshaded Paper Mode switcher: subtle warm earthen highlight, zero drop-shadow distraction.
      background = roundRect(0xE8F4EDE0.toInt(), context.dpF(18f))
      elevation = 0f
      activeThumb.background = roundRect(0xFFE6DCCB.toInt(), context.dpF(15f))
    } else {
      val (topFill, botFill, topRim, botRim, sheen, shadow) = when (mode) {
        ReadingMode.WHITE -> GlassSpec(
          topFill = 0xEDEEE5D8.toInt(),
          botFill = 0xF2E2D6C5.toInt(),
          topRim = 0xCCFFFFFF.toInt(),
          botRim = 0x366E5E4B,
          sheen = 0x3EFFFFFF,
          shadow = 0x303A2F22,
        )
        else -> GlassSpec(
          topFill = 0xE2221E1A.toInt(),
          botFill = 0xEE161310.toInt(),
          topRim = 0x54E8DAC6,
          botRim = 0x1AE8DAC6,
          sheen = 0x16E8DAC6,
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
        strokePx = context.dpF(0.9f).coerceAtLeast(1f),
      )
      setTintedElevation(8f, shadow)

      val thumbTop = if (mode == ReadingMode.WHITE) 0xFDFFFDF9.toInt() else 0xF5E9DCC8.toInt()
      val thumbBot = if (mode == ReadingMode.WHITE) 0xF7F6EFE5.toInt() else 0xEEDCCBB3.toInt()
      val thumbBotRim = if (mode == ReadingMode.DARK) 0x30221C16 else 0x246E5E4B
      activeThumb.background = liquidGlassPanel(
        topFill = thumbTop,
        bottomFill = thumbBot,
        radiusPx = context.dpF(16.5f),
        topRim = 0xFFFFFFFF.toInt(),
        bottomRim = thumbBotRim,
        sheenTop = 0x38FFFFFF,
        strokePx = context.dpF(0.75f).coerceAtLeast(1f),
      )
    }

    val activeInk = if (mode == ReadingMode.PAPER) 0xFF26211D.toInt() else 0xFF231D18.toInt()
    val inactiveInk = when (mode) {
      ReadingMode.DARK -> 0xC8E5D7C3.toInt()
      ReadingMode.PAPER -> 0xFF7D7165.toInt()
      ReadingMode.WHITE -> 0xFF685C50.toInt()
    }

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
    if (!isAttachedToWindow || visibility != VISIBLE) {
      isSlidingThumb = false
      return
    }
    val activeSeg = segments.firstOrNull { it.mode == currentMode } ?: return
    val targetW = activeSeg.container.width
    val targetH = activeSeg.container.height
    if (targetW <= 0 || targetH <= 0) {
      isSlidingThumb = false
      return
    }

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

  override fun onVisibilityChanged(changedView: View, visibility: Int) {
    super.onVisibilityChanged(changedView, visibility)
    if (visibility != VISIBLE) {
      activeThumb.animate().cancel()
      isSlidingThumb = false
    }
  }

  override fun onDetachedFromWindow() {
    super.onDetachedFromWindow()
    activeThumb.animate().cancel()
    isSlidingThumb = false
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
