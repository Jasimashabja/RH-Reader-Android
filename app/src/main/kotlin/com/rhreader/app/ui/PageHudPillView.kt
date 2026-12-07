package com.rhreader.app.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import com.rhreader.app.ReadingMode
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Zero-layout-pass 120Hz GPU progress thread rendered directly on Canvas with smooth easing.
 */
private class ProgressThreadView(
  context: Context,
  initialStartColor: Int,
  initialEndColor: Int,
) : View(context) {
  private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG)
  private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
  private val trackRect = RectF()
  private val fillRect = RectF()

  private var startColor = initialStartColor
  private var endColor = initialEndColor
  private var targetFraction = 0f
  private var drawnFraction = 0f
  private var initialized = false

  fun setColors(trackColor: Int, fillStart: Int, fillEnd: Int) {
    var changed = false
    if (trackPaint.color != trackColor) {
      trackPaint.color = trackColor
      changed = true
    }
    if (startColor != fillStart || endColor != fillEnd) {
      startColor = fillStart
      endColor = fillEnd
      rebuildShader()
      changed = true
    }
    if (changed) invalidate()
  }

  private fun rebuildShader() {
    if (width > 0 && height > 0) {
      fillPaint.shader = LinearGradient(
        0f, 0f, width.toFloat(), 0f,
        startColor, endColor,
        Shader.TileMode.CLAMP,
      )
    }
  }

  fun setTargetFraction(fraction: Float) {
    val clamped = fraction.coerceIn(0f, 1f)
    targetFraction = clamped
    if (!initialized) {
      initialized = true
      drawnFraction = clamped
      invalidate()
      return
    }
    if (abs(targetFraction - drawnFraction) > 0.002f) {
      postInvalidateOnAnimation()
    }
  }

  override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
    rebuildShader()
  }

  override fun onDraw(canvas: Canvas) {
    val w = width.toFloat()
    val h = height.toFloat()
    if (w <= 0f || h <= 0f) return

    val diff = targetFraction - drawnFraction
    if (abs(diff) > 0.002f) {
      drawnFraction += diff * 0.28f
      if (abs(targetFraction - drawnFraction) <= 0.002f) {
        drawnFraction = targetFraction
      } else {
        postInvalidateOnAnimation()
      }
    }

    val r = h * 0.5f
    trackRect.set(0f, 0f, w, h)
    canvas.drawRoundRect(trackRect, r, r, trackPaint)

    val fillW = (w * drawnFraction.coerceAtLeast(0.045f)).coerceIn(h, w)
    fillRect.set(0f, 0f, fillW, h)
    canvas.drawRoundRect(fillRect, r, r, fillPaint)
  }
}

/**
 * Minimal auto-fading Warm Beige Liquid Glass page-number capsule:
 * - White & Paper modes: Frosted champagne beige glass with crisp espresso numerals & toasted-sand thread.
 * - Dark mode: Smoked umber-obsidian glass with warm beige numerals & champagne-sand progress thread.
 */
internal class PageHudPillView(context: Context) : LinearLayout(context) {
  private val trackWidthPx = context.dp(92f)
  private val trackHeightPx = context.dp(2.0f).coerceAtLeast(2)

  private val labelText: TextView
  private val progressThread: ProgressThreadView

  private var isShownState = false
  private var primaryInk = 0xFF241E19.toInt()
  private var mutedInk = 0xFF6B5F53.toInt()
  private var lastCurText = ""
  private var lastTailText = ""

  init {
    orientation = VERTICAL
    gravity = Gravity.CENTER_HORIZONTAL
    val padH = context.dp(17f)
    val padTop = context.dp(7.5f)
    val padBot = context.dp(7f)
    setPadding(padH, padTop, padH, padBot)
    attachPressScale(0.96f)

    labelText = TextView(context).apply {
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.2f)
      typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
      letterSpacing = 0.015f
      fontFeatureSettings = "tnum"
      setTextColor(primaryInk)
    }
    addView(labelText)

    progressThread = ProgressThreadView(context, 0xFFB09677.toInt(), 0xFF8B7154.toInt())
    addView(
      progressThread,
      LayoutParams(trackWidthPx, trackHeightPx).apply {
        topMargin = context.dp(4.5f)
      },
    )

    alpha = 0f
    visibility = GONE
    applyReadingMode(ReadingMode.WHITE)
  }

  fun applyReadingMode(mode: ReadingMode) {
    val isDark = mode == ReadingMode.DARK
    val topFill = when (mode) {
      ReadingMode.DARK -> 0xE2221E1A.toInt()
      ReadingMode.PAPER -> 0xEDE7DCCB.toInt()
      ReadingMode.WHITE -> 0xEDEEE5D8.toInt()
    }
    val botFill = when (mode) {
      ReadingMode.DARK -> 0xEE161310.toInt()
      ReadingMode.PAPER -> 0xF2DBCEBA.toInt()
      ReadingMode.WHITE -> 0xF2E2D6C5.toInt()
    }
    val topRim = when (mode) {
      ReadingMode.DARK -> 0x54E8DAC6
      ReadingMode.PAPER -> 0xB8FFFDF8.toInt()
      ReadingMode.WHITE -> 0xCCFFFFFF.toInt()
    }
    val botRim = when (mode) {
      ReadingMode.DARK -> 0x1AE8DAC6
      ReadingMode.PAPER -> 0x3C6E5E4B
      ReadingMode.WHITE -> 0x366E5E4B
    }
    val sheen = when (mode) {
      ReadingMode.DARK -> 0x16E8DAC6
      ReadingMode.PAPER -> 0x34FFFFFF
      ReadingMode.WHITE -> 0x3EFFFFFF
    }
    val shadow = when (mode) {
      ReadingMode.DARK -> 0xCC000000.toInt()
      ReadingMode.PAPER -> 0x343A2F22
      ReadingMode.WHITE -> 0x303A2F22
    }

    primaryInk = if (isDark) 0xFFF0E6D8.toInt() else 0xFF241E19.toInt()
    mutedInk = if (isDark) 0xB3E5D7C3.toInt() else 0xFF6B5F53.toInt()

    val trackBg = if (isDark) 0x26E8DAC6 else 0x245C4D3C
    val fillStart = if (isDark) 0xFFD4C0A4.toInt() else 0xFFB09677.toInt()
    val fillEnd = if (isDark) 0xFFEFE3D0.toInt() else 0xFF8B7154.toInt()

    background = liquidGlassPanel(
      topFill = topFill,
      bottomFill = botFill,
      radiusPx = context.dpF(22f),
      topRim = topRim,
      bottomRim = botRim,
      sheenTop = sheen,
      strokePx = context.dpF(0.9f).coerceAtLeast(1f),
    )
    setTintedElevation(8f, shadow)
    progressThread.setColors(trackBg, fillStart, fillEnd)
    renderStyledLabel()
  }

  private fun renderStyledLabel() {
    if (lastCurText.isEmpty() && lastTailText.isEmpty()) return
    val ssb = SpannableStringBuilder()
    ssb.append(lastCurText)
    ssb.setSpan(StyleSpan(Typeface.BOLD), 0, lastCurText.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    ssb.setSpan(ForegroundColorSpan(primaryInk), 0, lastCurText.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    if (lastTailText.isNotEmpty()) {
      val tailStart = ssb.length
      ssb.append(lastTailText)
      ssb.setSpan(ForegroundColorSpan(mutedInk), tailStart, ssb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }
    labelText.text = ssb
  }

  fun updatePaginated(
    currentPageOneBased: Int,
    totalPages: Int,
    zoom: Float = 1f,
    singlePageMode: Boolean = false,
    onClickPill: (() -> Unit)?,
  ) {
    val safeTotal = totalPages.coerceAtLeast(1)
    val safeCur = currentPageOneBased.coerceIn(1, safeTotal)

    lastCurText = safeCur.toString()
    lastTailText = buildString {
      append(" / ").append(safeTotal)
      if (zoom > 1.05f) {
        val tenths = (zoom * 10f).roundToInt()
        append("  ·  ").append("${tenths / 10}.${tenths % 10}x")
      }
      if (singlePageMode) {
        append("  ·  Single")
      }
    }
    renderStyledLabel()

    progressThread.setTargetFraction(if (safeTotal <= 1) 1f else safeCur.toFloat() / safeTotal.toFloat())
    bindClick(onClickPill)
  }

  fun updateProgress(
    fraction: Float,
    singlePageMode: Boolean = false,
    onClickPill: (() -> Unit)? = null,
  ) {
    val clamped = fraction.coerceIn(0f, 1f)
    lastCurText = "${(clamped * 100f).roundToInt()}%"
    lastTailText = if (singlePageMode) "  ·  Single" else ""
    renderStyledLabel()
    progressThread.setTargetFraction(clamped)
    bindClick(onClickPill)
  }

  private fun bindClick(onClickPill: (() -> Unit)?) {
    if (onClickPill != null) {
      isClickable = true
      setOnClickListener { onClickPill() }
    } else {
      isClickable = false
      setOnClickListener(null)
    }
  }

  fun setPillVisible(show: Boolean) {
    if (isShownState == show) return
    isShownState = show
    animate().cancel()
    val slideOffset = context.dpF(10f)
    if (show) {
      if (visibility != VISIBLE) {
        alpha = 0f
        translationY = slideOffset
        scaleX = 0.96f
        scaleY = 0.96f
        visibility = VISIBLE
      }
      animate()
        .alpha(1f)
        .translationY(0f)
        .scaleX(1f)
        .scaleY(1f)
        .setDuration(180L)
        .setInterpolator(SnappyOutInterpolator)
        .withEndAction(null)
        .start()
    } else {
      animate()
        .alpha(0f)
        .translationY(slideOffset)
        .scaleX(0.97f)
        .scaleY(0.97f)
        .setDuration(200L)
        .setInterpolator(SnappyOutInterpolator)
        .withEndAction {
          if (!isShownState) visibility = GONE
        }
        .start()
    }
  }
}
