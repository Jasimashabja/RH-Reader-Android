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
import android.annotation.SuppressLint
import android.view.MotionEvent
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

    val fillW = (w * drawnFraction.coerceAtLeast(0.02f)).coerceIn(h, w)
    fillRect.set(0f, 0f, fillW, h)
    canvas.drawRoundRect(fillRect, r, r, fillPaint)
  }
}

/**
 * Adaptive reading footer:
 * - Paper Mode: Flat, unshaded edge-to-edge ultra-thin progress line (#E5DCD0) anchored by tiny
 *   faded sepia text ("Page 11 of 240 (5%)") directly on the matte #F4EDE0 paper surface.
 * - White & Dark Modes: Minimal Warm Beige / Smoked Umber Liquid Glass status capsule.
 */
@SuppressLint("ClickableViewAccessibility")
internal class PageHudPillView(context: Context) : LinearLayout(context) {
  private val capsuleTrackWidthPx = context.dp(92f)
  private val capsuleTrackHeightPx = context.dp(2.0f).coerceAtLeast(2)
  private val paperLineHeightPx = context.dp(1.5f).coerceAtLeast(2)

  private val progressThread: ProgressThreadView
  private val labelText: TextView

  private var isShownState = false
  private var currentMode = ReadingMode.WHITE
  private var primaryInk = 0xFF241E19.toInt()
  private var mutedInk = 0xFF6B5F53.toInt()

  private var isPaginated = false
  private var lastPageOneBased = 1
  private var lastTotalPages = 1
  private var lastZoom = 1f
  private var lastSinglePage = false
  private var lastFraction = 0f

  init {
    orientation = VERTICAL
    gravity = Gravity.CENTER_HORIZONTAL
    setOnTouchListener { v, ev ->
      if (!isShownState) return@setOnTouchListener false
      when (ev.actionMasked) {
        MotionEvent.ACTION_DOWN -> {
          v.animate().cancel()
          if (currentMode == ReadingMode.PAPER) {
            v.animate().alpha(0.76f).setDuration(80L).setInterpolator(SnappyOutInterpolator).withEndAction(null).start()
          } else {
            v.animate().scaleX(0.96f).scaleY(0.96f).setDuration(80L).setInterpolator(SnappyOutInterpolator).withEndAction(null).start()
          }
        }
        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
          v.animate().cancel()
          if (currentMode == ReadingMode.PAPER) {
            v.animate().alpha(1f).setDuration(140L).setInterpolator(SnappyOutInterpolator).withEndAction(null).start()
          } else {
            v.animate().scaleX(1f).scaleY(1f).setDuration(140L).setInterpolator(SnappyOutInterpolator).withEndAction(null).start()
          }
        }
      }
      false
    }

    progressThread = ProgressThreadView(context, 0xFFB09677.toInt(), 0xFF8B7154.toInt())
    labelText = TextView(context).apply {
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.2f)
      typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
      letterSpacing = 0.015f
      fontFeatureSettings = "tnum"
      setTextColor(primaryInk)
    }

    addView(labelText)
    addView(
      progressThread,
      LayoutParams(capsuleTrackWidthPx, capsuleTrackHeightPx).apply {
        topMargin = context.dp(4.5f)
      },
    )

    alpha = 0f
    visibility = GONE
    applyReadingMode(ReadingMode.WHITE)
  }

  fun applyReadingMode(mode: ReadingMode) {
    currentMode = mode
    val isPaper = mode == ReadingMode.PAPER
    val isDark = mode == ReadingMode.DARK

    if (isPaper) {
      // Flat, borderless, matte paper footer with edge-to-edge ultra-thin progress indicator line
      background = roundRect(0xF0F4EDE0.toInt(), 0f)
      elevation = 0f
      setPadding(0, 0, 0, context.dp(8f))

      if (getChildAt(0) !== progressThread) {
        removeAllViews()
        addView(progressThread, LayoutParams(LayoutParams.MATCH_PARENT, paperLineHeightPx))
        addView(
          labelText,
          LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = context.dp(6f)
          },
        )
      } else {
        progressThread.layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, paperLineHeightPx)
      }
      labelText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
      primaryInk = 0xFF7D7165.toInt()
      mutedInk = 0xFF8F8275.toInt()
      progressThread.setColors(0xFFE5DCD0.toInt(), 0xFFB5A490.toInt(), 0xFF9E8D79.toInt())
    } else {
      val padH = context.dp(17f)
      val padTop = context.dp(7.5f)
      val padBot = context.dp(7f)
      setPadding(padH, padTop, padH, padBot)

      if (getChildAt(0) !== labelText) {
        removeAllViews()
        addView(labelText, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        addView(
          progressThread,
          LayoutParams(capsuleTrackWidthPx, capsuleTrackHeightPx).apply {
            topMargin = context.dp(4.5f)
          },
        )
      } else {
        progressThread.layoutParams = LayoutParams(capsuleTrackWidthPx, capsuleTrackHeightPx).apply {
          topMargin = context.dp(4.5f)
        }
      }
      labelText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.2f)

      val topFill = if (isDark) 0xE2221E1A.toInt() else 0xEDEEE5D8.toInt()
      val botFill = if (isDark) 0xEE161310.toInt() else 0xF2E2D6C5.toInt()
      val topRim = if (isDark) 0x54E8DAC6 else 0xCCFFFFFF.toInt()
      val botRim = if (isDark) 0x1AE8DAC6 else 0x366E5E4B
      val sheen = if (isDark) 0x16E8DAC6 else 0x3EFFFFFF
      val shadow = if (isDark) 0xCC000000.toInt() else 0x303A2F22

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
    }

    renderStyledLabel()
  }

  private fun renderStyledLabel() {
    val ssb = SpannableStringBuilder()
    if (isPaginated) {
      val safeTotal = lastTotalPages.coerceAtLeast(1)
      val safeCur = lastPageOneBased.coerceIn(1, safeTotal)
      val pct = ((safeCur.toFloat() / safeTotal.toFloat()) * 100f).roundToInt().coerceIn(0, 100)
      if (currentMode == ReadingMode.PAPER) {
        ssb.append("Page ").append(safeCur.toString()).append(" of ").append(safeTotal.toString())
          .append(" (").append(pct.toString()).append("%)")
        if (lastZoom > 1.05f) {
          val tenths = (lastZoom * 10f).roundToInt()
          ssb.append("  ·  ").append("${tenths / 10}.${tenths % 10}x")
        }
        if (lastSinglePage) ssb.append("  ·  Single")
        ssb.setSpan(ForegroundColorSpan(primaryInk), 0, ssb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
      } else {
        val curStr = safeCur.toString()
        ssb.append(curStr)
        ssb.setSpan(StyleSpan(Typeface.BOLD), 0, curStr.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        ssb.setSpan(ForegroundColorSpan(primaryInk), 0, curStr.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        val tailStart = ssb.length
        ssb.append(" / ").append(safeTotal.toString())
        if (lastZoom > 1.05f) {
          val tenths = (lastZoom * 10f).roundToInt()
          ssb.append("  ·  ").append("${tenths / 10}.${tenths % 10}x")
        }
        if (lastSinglePage) ssb.append("  ·  Single")
        ssb.setSpan(ForegroundColorSpan(mutedInk), tailStart, ssb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
      }
    } else {
      val pctInt = (lastFraction.coerceIn(0f, 1f) * 100f).roundToInt()
      if (currentMode == ReadingMode.PAPER) {
        ssb.append("Reading  ·  ").append("$pctInt%")
        if (lastSinglePage) ssb.append("  ·  Single")
        ssb.setSpan(ForegroundColorSpan(primaryInk), 0, ssb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
      } else {
        val pctStr = "$pctInt%"
        ssb.append(pctStr)
        ssb.setSpan(StyleSpan(Typeface.BOLD), 0, pctStr.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        ssb.setSpan(ForegroundColorSpan(primaryInk), 0, pctStr.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        if (lastSinglePage) {
          val tailStart = ssb.length
          ssb.append("  ·  Single")
          ssb.setSpan(ForegroundColorSpan(mutedInk), tailStart, ssb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
      }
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
    isPaginated = true
    lastPageOneBased = currentPageOneBased
    lastTotalPages = totalPages.coerceAtLeast(1)
    lastZoom = zoom
    lastSinglePage = singlePageMode
    val safeCur = lastPageOneBased.coerceIn(1, lastTotalPages)
    renderStyledLabel()
    progressThread.setTargetFraction(if (lastTotalPages <= 1) 1f else safeCur.toFloat() / lastTotalPages.toFloat())
    bindClick(onClickPill)
  }

  fun updateProgress(
    fraction: Float,
    singlePageMode: Boolean = false,
    onClickPill: (() -> Unit)? = null,
  ) {
    isPaginated = false
    lastFraction = fraction.coerceIn(0f, 1f)
    lastSinglePage = singlePageMode
    renderStyledLabel()
    progressThread.setTargetFraction(lastFraction)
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
    val slideOffset = context.dpF(if (currentMode == ReadingMode.PAPER) 6f else 10f)
    if (show) {
      if (visibility != VISIBLE) {
        alpha = 0f
        translationY = slideOffset
        scaleX = if (currentMode == ReadingMode.PAPER) 1f else 0.96f
        scaleY = if (currentMode == ReadingMode.PAPER) 1f else 0.96f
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
        .scaleX(if (currentMode == ReadingMode.PAPER) 1f else 0.97f)
        .scaleY(if (currentMode == ReadingMode.PAPER) 1f else 0.97f)
        .setDuration(200L)
        .setInterpolator(SnappyOutInterpolator)
        .withEndAction {
          if (!isShownState) visibility = GONE
        }
        .start()
    }
  }
}
