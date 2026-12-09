package com.rhreader.app.ui

import android.content.Context
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.rhreader.app.ReadingMode

/**
 * Editorial Matte top-right 3-mode reading switcher (White | Paper | Dark).
 * Solid flat matte surfaces, crisp 1px hairline contrast, and silky sliding active thumb.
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

  private val outerPadPx = context.dp(3f).coerceAtLeast(3)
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
    val icon = VectorIconView(context, iconKind, 0xFF1A1816.toInt())
    val label = TextView(context).apply {
      text = title
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
      typeface = TypefaceMedium
      letterSpacing = 0.005f
    }
    val box = LinearLayout(context).apply {
      orientation = LinearLayout.HORIZONTAL
      gravity = Gravity.CENTER
      setPadding(context.dp(10f), context.dp(6.5f), context.dp(11f), context.dp(6.5f))
      isClickable = true
      addView(icon, LinearLayout.LayoutParams(context.dp(13.5f), context.dp(13.5f)))
      addView(
        label,
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
          marginStart = context.dp(5f)
        },
      )
      setOnClickListener {
        triggerHaptic(HapticFeedbackConstants.CLOCK_TICK)
        if (currentMode != mode) {
          applyModeAppearance(mode, animateThumb = true)
        }
        onModeSelected(mode)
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
    val stroke1 = context.dp(1f).coerceAtLeast(1)
    when (mode) {
      ReadingMode.PAPER -> {
        background = roundRect(0xFFEAE1D3.toInt(), context.dpF(11f), 0xFFD6C9B8.toInt(), stroke1)
        elevation = 0f
        activeThumb.background = roundRect(0xFFFBF7EF.toInt(), context.dpF(8.5f), 0xFFD9CDBD.toInt(), stroke1)
      }
      ReadingMode.WHITE -> {
        background = roundRect(0xFFF2EFEA.toInt(), context.dpF(11f), 0xFFE3DCD3.toInt(), stroke1)
        setTintedElevation(1.5f, 0x16000000)
        activeThumb.background = roundRect(0xFFFFFFFF.toInt(), context.dpF(8.5f), 0xFFDCD5CB.toInt(), stroke1)
      }
      ReadingMode.DARK -> {
        background = roundRect(0xFF181614.toInt(), context.dpF(11f), 0xFF2C2825.toInt(), stroke1)
        setTintedElevation(2f, 0x55000000)
        activeThumb.background = roundRect(0xFF2B2723.toInt(), context.dpF(8.5f), 0xFF3C3631.toInt(), stroke1)
      }
    }

    val activeInk = when (mode) {
      ReadingMode.DARK -> 0xFFF4EFE8.toInt()
      ReadingMode.PAPER -> 0xFF26211D.toInt()
      ReadingMode.WHITE -> 0xFF1A1816.toInt()
    }
    val inactiveInk = when (mode) {
      ReadingMode.DARK -> 0xFF8C837A.toInt()
      ReadingMode.PAPER -> 0xFF7D7165.toInt()
      ReadingMode.WHITE -> 0xFF736B63.toInt()
    }

    for (seg in segments) {
      val active = seg.mode == mode
      val ink = if (active) activeInk else inactiveInk
      seg.icon.setTint(ink)
      seg.label.setTextColor(ink)
      seg.label.typeface = if (active) TypefaceMediumBold else TypefaceMedium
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
        .setDuration(190L)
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
}
