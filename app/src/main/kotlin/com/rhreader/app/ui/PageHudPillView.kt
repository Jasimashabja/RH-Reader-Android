package com.rhreader.app.ui

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.roundToInt

/**
 * Minimal auto-fading liquid-glass reading status pill (no dot, warm cream accent).
 * Tap to open Jump-to-Page (multi-page PDF) and reveal the top-right Light/Dark toggle.
 */
internal class PageHudPillView(context: Context) : LinearLayout(context) {
  private val creamAccent = 0xFFF2DBC4.toInt()
  private val creamGlow = 0xFFFFF5EA.toInt()
  private val trackWidthPx = context.dp(104f)
  private val trackHeightPx = context.dp(2.5f).coerceAtLeast(2)

  private val labelText: TextView
  private val trackContainer: FrameLayout
  private val progressFill: View

  private var isShownState = false
  private var isDark = false
  private var progressFraction = 0f

  init {
    orientation = VERTICAL
    gravity = Gravity.CENTER_HORIZONTAL
    val padH = context.dp(16f)
    val padV = context.dp(8f)
    setPadding(padH, padV, padH, padV)

    labelText = TextView(context).apply {
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
      typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
      letterSpacing = 0.02f
      fontFeatureSettings = "tnum"
    }
    addView(labelText)

    trackContainer = FrameLayout(context)
    progressFill = View(context).apply {
      background = gradientRect(
        colors = intArrayOf(creamAccent, creamGlow),
        radiusPx = trackHeightPx.toFloat(),
        orientation = GradientDrawable.Orientation.LEFT_RIGHT,
      )
    }
    trackContainer.addView(
      progressFill,
      FrameLayout.LayoutParams(context.dp(4f), FrameLayout.LayoutParams.MATCH_PARENT),
    )

    addView(trackContainer, LayoutParams(trackWidthPx, trackHeightPx).apply {
      topMargin = context.dp(5f)
    })

    elevation = context.dpF(6f)
    alpha = 0f
    visibility = GONE
    applyTheme(darkMode = false)
  }

  fun applyTheme(darkMode: Boolean) {
    isDark = darkMode
    val surface = if (darkMode) 0xE61C0A12.toInt() else 0xEB6B0A28.toInt()
    val topBorder = if (darkMode) 0x42FFF0E0 else 0x52FFF0E0
    val bottomBorder = if (darkMode) 0x12FFF0E0 else 0x1AFFF0E0
    val primaryText = 0xFFFFF5EB.toInt()
    val trackBg = if (darkMode) 0x2EFFF0E0 else 0x36FFF0E0

    background = glassPanel(surface, context.dpF(20f), topBorder, bottomBorder, context.dp(1f).coerceAtLeast(1))
    labelText.setTextColor(primaryText)
    trackContainer.background = roundRect(trackBg, trackHeightPx.toFloat())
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
    val zoomLabel = if (zoom > 1.05f) {
      val tenths = (zoom * 10f).roundToInt()
      "  ·  ${tenths / 10}.${tenths % 10}x"
    } else {
      ""
    }
    val modeLabel = if (singlePageMode) "  ·  Single" else ""
    labelText.text = "$safeCur / $safeTotal$zoomLabel$modeLabel"
    setProgress(if (safeTotal <= 1) 1f else safeCur.toFloat() / safeTotal.toFloat())
    if (onClickPill != null) {
      isClickable = true
      setOnClickListener { onClickPill() }
    } else {
      isClickable = false
      setOnClickListener(null)
    }
  }

  fun updateProgress(
    fraction: Float,
    singlePageMode: Boolean = false,
    onClickPill: (() -> Unit)? = null,
  ) {
    val clamped = fraction.coerceIn(0f, 1f)
    val modeLabel = if (singlePageMode) "  ·  Single" else ""
    labelText.text = "${(clamped * 100f).roundToInt()}%$modeLabel"
    setProgress(clamped)
    if (onClickPill != null) {
      isClickable = true
      setOnClickListener { onClickPill() }
    } else {
      isClickable = false
      setOnClickListener(null)
    }
  }

  private fun setProgress(fraction: Float) {
    progressFraction = fraction.coerceIn(0f, 1f)
    val fillW = (trackWidthPx * progressFraction.coerceAtLeast(0.03f)).roundToInt().coerceAtLeast(3)
    val lp = progressFill.layoutParams
    if (lp.width != fillW) {
      lp.width = fillW
      progressFill.layoutParams = lp
    }
  }

  fun setPillVisible(show: Boolean) {
    if (isShownState == show) return
    isShownState = show
    animate().cancel()
    val slideOffset = context.dpF(12f)
    if (show) {
      if (visibility != VISIBLE) {
        alpha = 0f
        translationY = slideOffset
        visibility = VISIBLE
      }
      animate()
        .alpha(1f)
        .translationY(0f)
        .setDuration(150L)
        .withEndAction(null)
        .start()
    } else {
      animate()
        .alpha(0f)
        .translationY(slideOffset)
        .setDuration(220L)
        .withEndAction {
          if (!isShownState) visibility = GONE
        }
        .start()
    }
  }
}
