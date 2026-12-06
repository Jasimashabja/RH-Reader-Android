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
 * Minimal auto-fading reading status pill with zero buttons.
 * Tap on multi-page PDFs to jump straight to any page.
 */
internal class PageHudPillView(context: Context) : LinearLayout(context) {
  private val crimsonAccent = 0xFFDC2626.toInt()
  private val crimsonGlow = 0xFFF87171.toInt()
  private val trackWidthPx = context.dp(104f)
  private val trackHeightPx = context.dp(2.5f).coerceAtLeast(2)

  private val dotView: View
  private val labelText: TextView
  private val trackContainer: FrameLayout
  private val progressFill: View

  private var isShownState = false
  private var isDark = true
  private var progressFraction = 0f

  init {
    orientation = VERTICAL
    gravity = Gravity.CENTER_HORIZONTAL
    val padH = context.dp(14f)
    val padV = context.dp(8f)
    setPadding(padH, padV, padH, padV)

    val row = LinearLayout(context).apply {
      orientation = HORIZONTAL
      gravity = Gravity.CENTER_VERTICAL
    }

    dotView = View(context).apply {
      background = roundRect(crimsonAccent, context.dpF(3f))
    }
    row.addView(dotView, LayoutParams(context.dp(5f), context.dp(5f)).apply {
      marginEnd = context.dp(7f)
    })

    labelText = TextView(context).apply {
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
      typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
      letterSpacing = 0.02f
      fontFeatureSettings = "tnum"
    }
    row.addView(labelText)
    addView(row)

    trackContainer = FrameLayout(context)
    progressFill = View(context).apply {
      background = gradientRect(
        colors = intArrayOf(crimsonAccent, crimsonGlow),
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
    applyTheme(darkMode = true)
  }

  fun applyTheme(darkMode: Boolean) {
    isDark = darkMode
    val surface = if (darkMode) 0xE011131B.toInt() else 0xF0FFFFFF.toInt()
    val topBorder = if (darkMode) 0x38FFFFFF else 0x260F172A
    val bottomBorder = if (darkMode) 0x0DFFFFFF else 0x100F172A
    val primaryText = if (darkMode) 0xFFF3F4F6.toInt() else 0xFF0F172A.toInt()
    val trackBg = if (darkMode) 0x26FFFFFF else 0x1A0F172A

    background = glassPanel(surface, context.dpF(20f), topBorder, bottomBorder, context.dp(1f).coerceAtLeast(1))
    labelText.setTextColor(primaryText)
    trackContainer.background = roundRect(trackBg, trackHeightPx.toFloat())
  }

  fun updatePaginated(
    currentPageOneBased: Int,
    totalPages: Int,
    zoom: Float = 1f,
    singlePageMode: Boolean = false,
    onClickJump: (() -> Unit)?,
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
    if (onClickJump != null && safeTotal > 1) {
      isClickable = true
      setOnClickListener { onClickJump() }
    } else {
      isClickable = false
      setOnClickListener(null)
    }
  }

  fun updateProgress(fraction: Float, singlePageMode: Boolean = false) {
    val clamped = fraction.coerceIn(0f, 1f)
    val modeLabel = if (singlePageMode) "  ·  Single" else ""
    labelText.text = "${(clamped * 100f).roundToInt()}%$modeLabel"
    setProgress(clamped)
    isClickable = false
    setOnClickListener(null)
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
