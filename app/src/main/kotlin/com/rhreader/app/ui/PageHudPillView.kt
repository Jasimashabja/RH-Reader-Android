package com.rhreader.app.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import com.rhreader.app.ReadingMode
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Zero-layout-pass 120Hz GPU hairline progress bar rendered directly on Canvas (flat solid ink, zero gradients).
 */
private class ProgressThreadView(
  context: Context,
  initialFillColor: Int,
) : View(context) {
  private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG)
  private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = initialFillColor }
  private val trackRect = RectF()
  private val fillRect = RectF()

  private var targetFraction = 0f
  private var drawnFraction = 0f
  private var initialized = false

  fun setColors(trackColor: Int, fillColor: Int) {
    var changed = false
    if (trackPaint.color != trackColor) {
      trackPaint.color = trackColor
      changed = true
    }
    if (fillPaint.color != fillColor) {
      fillPaint.color = fillColor
      changed = true
    }
    if (changed) invalidate()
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
 * Editorial Matte reading footer HUD:
 * - Paper Mode: Flat, unshaded edge-to-edge hairline progress rule anchored by warm sepia tabular typography.
 * - White & Dark Modes: Crisp, low-profile matte capsule with hairline border, solid progress thread, and zero gloss.
 */
@SuppressLint("ClickableViewAccessibility")
internal class PageHudPillView(context: Context) : LinearLayout(context) {
  private val capsuleTrackWidthPx = context.dp(88f)
  private val capsuleTrackHeightPx = context.dp(2f).coerceAtLeast(2)
  private val paperLineHeightPx = context.dp(1.5f).coerceAtLeast(2)

  private val progressThread: ProgressThreadView
  private val labelText: TextView

  private var isShownState = false
  private var currentMode = ReadingMode.WHITE
  private var primaryInk = 0xFF1A1816.toInt()
  private var mutedInk = 0xFF6E6760.toInt()

  private var isPaginated = false
  private var isSlideDeck = false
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
          v.animate().alpha(0.82f).setDuration(75L).setInterpolator(SnappyOutInterpolator).withEndAction(null).start()
        }
        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
          v.animate().cancel()
          v.animate().alpha(1f).setDuration(135L).setInterpolator(SnappyOutInterpolator).withEndAction(null).start()
        }
      }
      false
    }

    progressThread = ProgressThreadView(context, 0xFF6D1226.toInt())
    labelText = TextView(context).apply {
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.2f)
      typeface = TypefaceMedium
      letterSpacing = 0.01f
      fontFeatureSettings = "tnum"
      setTextColor(primaryInk)
    }

    addView(labelText)
    addView(
      progressThread,
      LayoutParams(capsuleTrackWidthPx, capsuleTrackHeightPx).apply {
        topMargin = context.dp(5f)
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
      background = roundRect(0xF6F4EDE0.toInt(), 0f)
      elevation = 0f
      setPadding(0, 0, 0, context.dp(9f))

      if (getChildAt(0) !== progressThread) {
        removeAllViews()
        addView(progressThread, LayoutParams(LayoutParams.MATCH_PARENT, paperLineHeightPx))
        addView(
          labelText,
          LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = context.dp(6.5f)
          },
        )
      } else {
        progressThread.layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, paperLineHeightPx)
      }
      labelText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.2f)
      primaryInk = 0xFF6E6256.toInt()
      mutedInk = 0xFF8C7E70.toInt()
      progressThread.setColors(0xFFE3D8C8.toInt(), 0xFF8C765C.toInt())
    } else {
      val padH = context.dp(18f)
      val padTop = context.dp(8f)
      val padBot = context.dp(7.5f)
      setPadding(padH, padTop, padH, padBot)

      if (getChildAt(0) !== labelText) {
        removeAllViews()
        addView(labelText, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        addView(
          progressThread,
          LayoutParams(capsuleTrackWidthPx, capsuleTrackHeightPx).apply {
            topMargin = context.dp(5f)
          },
        )
      } else {
        progressThread.layoutParams = LayoutParams(capsuleTrackWidthPx, capsuleTrackHeightPx).apply {
          topMargin = context.dp(5f)
        }
      }
      labelText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.2f)

      val fillBg = if (isDark) 0xFF191715.toInt() else 0xFFFFFFFF.toInt()
      val borderCol = if (isDark) 0xFF2E2A26.toInt() else 0xFFE2DCD3.toInt()
      val shadow = if (isDark) 0x55000000 else 0x16000000
      val stroke1 = context.dp(1f).coerceAtLeast(1)

      primaryInk = if (isDark) 0xFFF4EFE8.toInt() else 0xFF1A1816.toInt()
      mutedInk = if (isDark) 0xFF9A9086.toInt() else 0xFF6E6760.toInt()

      val trackBg = if (isDark) 0xFF2D2926.toInt() else 0xFFEAE4DC.toInt()
      val fillSolid = if (isDark) 0xFFE2D6C8.toInt() else 0xFF6D1226.toInt()

      background = roundRect(fillBg, context.dpF(13f), borderCol, stroke1)
      setTintedElevation(2f, shadow)
      progressThread.setColors(trackBg, fillSolid)
    }

    renderStyledLabel()
  }

  private fun renderStyledLabel() {
    val ssb = SpannableStringBuilder()
    if (isPaginated) {
      val safeTotal = lastTotalPages.coerceAtLeast(1)
      val safeCur = lastPageOneBased.coerceIn(1, safeTotal)
      val pct = ((safeCur.toFloat() / safeTotal.toFloat()) * 100f).roundToInt().coerceIn(0, 100)
      val unit = if (isSlideDeck) "Slide" else "Page"
      if (currentMode == ReadingMode.PAPER) {
        ssb.append(unit).append(' ').append(safeCur.toString()).append(" of ").append(safeTotal.toString())
          .append(" (").append(pct.toString()).append("%)")
        if (lastZoom > 1.05f) {
          val tenths = (lastZoom * 10f).roundToInt()
          ssb.append("  ·  ").append("${tenths / 10}.${tenths % 10}x")
        }
        if (lastSinglePage) ssb.append("  ·  Single")
        ssb.setSpan(ForegroundColorSpan(primaryInk), 0, ssb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
      } else {
        if (isSlideDeck) {
          val prefix = "Slide "
          ssb.append(prefix)
          ssb.setSpan(ForegroundColorSpan(mutedInk), 0, prefix.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        val numStart = ssb.length
        val curStr = safeCur.toString()
        ssb.append(curStr)
        ssb.setSpan(StyleSpan(Typeface.BOLD), numStart, numStart + curStr.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        ssb.setSpan(ForegroundColorSpan(primaryInk), numStart, numStart + curStr.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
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
    isSlideDeck: Boolean = false,
    onClickPill: (() -> Unit)?,
  ) {
    isPaginated = true
    this.isSlideDeck = isSlideDeck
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
    isSlideDeck = false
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
    val slideOffset = context.dpF(6f)
    if (show) {
      if (visibility != VISIBLE) {
        alpha = 0f
        translationY = slideOffset
        visibility = VISIBLE
      }
      animate()
        .alpha(1f)
        .translationY(0f)
        .setDuration(165L)
        .setInterpolator(SnappyOutInterpolator)
        .withEndAction(null)
        .start()
    } else {
      animate()
        .alpha(0f)
        .translationY(slideOffset)
        .setDuration(180L)
        .setInterpolator(SnappyOutInterpolator)
        .withEndAction {
          if (!isShownState) visibility = GONE
        }
        .start()
    }
  }

  override fun onDetachedFromWindow() {
    super.onDetachedFromWindow()
    animate().cancel()
  }
}
