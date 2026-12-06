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
  private val startColor: Int,
  private val endColor: Int,
) : View(context) {
  private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG)
  private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
  private val trackRect = RectF()
  private val fillRect = RectF()

  private var targetFraction = 0f
  private var drawnFraction = 0f
  private var initialized = false

  fun setTrackColor(color: Int) {
    if (trackPaint.color != color) {
      trackPaint.color = color
      invalidate()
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
    if (w > 0 && h > 0) {
      fillPaint.shader = LinearGradient(
        0f, 0f, w.toFloat(), 0f,
        startColor, endColor,
        Shader.TileMode.CLAMP,
      )
    }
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
 * Minimal auto-fading Liquid Glass reading status capsule (zero dot, warm light-cream accent).
 * Uses clear typographic hierarchy (bright current page, soft secondary total/mode) and an
 * animated 1.75dp GPU progress thread with zero layout passes per scroll tick.
 */
internal class PageHudPillView(context: Context) : LinearLayout(context) {
  private val creamPrimary = 0xFFFFF6EC.toInt()
  private val creamMuted = 0xB3FFF2E2.toInt()
  private val creamAccentStart = 0xFFEED2B5.toInt()
  private val creamAccentEnd = 0xFFFFF5EA.toInt()

  private val trackWidthPx = context.dp(92f)
  private val trackHeightPx = context.dp(1.85f).coerceAtLeast(2)

  private val labelText: TextView
  private val progressThread: ProgressThreadView

  private var isShownState = false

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
      setTextColor(creamPrimary)
    }
    addView(labelText)

    progressThread = ProgressThreadView(context, creamAccentStart, creamAccentEnd)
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
    val topFill = when (mode) {
      ReadingMode.DARK -> 0xDB240C15.toInt()
      ReadingMode.PAPER -> 0xDC3D1E1A.toInt()
      ReadingMode.WHITE -> 0xD64A0D23.toInt()
    }
    val botFill = when (mode) {
      ReadingMode.DARK -> 0xE813070C.toInt()
      ReadingMode.PAPER -> 0xEA261210.toInt()
      ReadingMode.WHITE -> 0xE62E0715.toInt()
    }
    val topRim = when (mode) {
      ReadingMode.DARK -> 0x56FFF2E2
      ReadingMode.PAPER -> 0x62FFF2DF
      ReadingMode.WHITE -> 0x6AFFF2E2
    }
    val botRim = when (mode) {
      ReadingMode.DARK -> 0x18FFF2E2
      ReadingMode.PAPER -> 0x1EFFF2DF
      ReadingMode.WHITE -> 0x20FFF2E2
    }
    val sheen = if (mode == ReadingMode.DARK) 0x18FFF2E2 else 0x20FFF2E2
    val shadow = when (mode) {
      ReadingMode.DARK -> 0xCC000000.toInt()
      ReadingMode.PAPER -> 0x5A2E170F
      ReadingMode.WHITE -> 0x663A0718
    }
    val trackBg = if (mode == ReadingMode.DARK) 0x26FFF2E2 else 0x2EFFF2E2

    background = liquidGlassPanel(
      topFill = topFill,
      bottomFill = botFill,
      radiusPx = context.dpF(22f),
      topRim = topRim,
      bottomRim = botRim,
      sheenTop = sheen,
      strokePx = context.dpF(0.85f).coerceAtLeast(1f),
    )
    setTintedElevation(8f, shadow)
    progressThread.setTrackColor(trackBg)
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

    val ssb = SpannableStringBuilder()
    val curStr = safeCur.toString()
    ssb.append(curStr)
    ssb.setSpan(StyleSpan(Typeface.BOLD), 0, curStr.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    ssb.setSpan(ForegroundColorSpan(creamPrimary), 0, curStr.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)

    val tailStart = ssb.length
    ssb.append(" / ").append(safeTotal.toString())
    if (zoom > 1.05f) {
      val tenths = (zoom * 10f).roundToInt()
      ssb.append("  ·  ").append("${tenths / 10}.${tenths % 10}x")
    }
    if (singlePageMode) {
      ssb.append("  ·  Single")
    }
    ssb.setSpan(ForegroundColorSpan(creamMuted), tailStart, ssb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    labelText.text = ssb

    progressThread.setTargetFraction(if (safeTotal <= 1) 1f else safeCur.toFloat() / safeTotal.toFloat())
    bindClick(onClickPill)
  }

  fun updateProgress(
    fraction: Float,
    singlePageMode: Boolean = false,
    onClickPill: (() -> Unit)? = null,
  ) {
    val clamped = fraction.coerceIn(0f, 1f)
    val pctStr = "${(clamped * 100f).roundToInt()}%"
    val ssb = SpannableStringBuilder()
    ssb.append(pctStr)
    ssb.setSpan(StyleSpan(Typeface.BOLD), 0, pctStr.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    ssb.setSpan(ForegroundColorSpan(creamPrimary), 0, pctStr.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    if (singlePageMode) {
      val tailStart = ssb.length
      ssb.append("  ·  Single")
      ssb.setSpan(ForegroundColorSpan(creamMuted), tailStart, ssb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }
    labelText.text = ssb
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
