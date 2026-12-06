package com.rhreader.app.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.annotation.SuppressLint
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.view.MotionEvent
import android.os.SystemClock
import android.view.View
import kotlin.math.roundToInt

internal fun Context.dp(value: Float): Int =
  (value * resources.displayMetrics.density).roundToInt()

internal fun Context.dpF(value: Float): Float =
  value * resources.displayMetrics.density

internal fun roundRect(
  fillColor: Int,
  radiusPx: Float,
  strokeColor: Int = 0,
  strokeWidthPx: Int = 0,
): GradientDrawable =
  GradientDrawable().apply {
    shape = GradientDrawable.RECTANGLE
    cornerRadius = radiusPx
    setColor(fillColor)
    if (strokeWidthPx > 0 && strokeColor != 0) {
      setStroke(strokeWidthPx, strokeColor)
    }
  }

internal fun gradientRect(
  colors: IntArray,
  radiusPx: Float = 0f,
  orientation: GradientDrawable.Orientation = GradientDrawable.Orientation.TOP_BOTTOM,
  strokeColor: Int = 0,
  strokeWidthPx: Int = 0,
): GradientDrawable =
  GradientDrawable(orientation, colors).apply {
    shape = GradientDrawable.RECTANGLE
    cornerRadius = radiusPx
    if (strokeWidthPx > 0 && strokeColor != 0) {
      setStroke(strokeWidthPx, strokeColor)
    }
  }

internal fun radialGlow(centerColor: Int, radiusPx: Float): GradientDrawable =
  GradientDrawable(
    GradientDrawable.Orientation.TOP_BOTTOM,
    intArrayOf(centerColor, Color.TRANSPARENT),
  ).apply {
    gradientType = GradientDrawable.RADIAL_GRADIENT
    gradientRadius = radiusPx
  }

internal fun withRipple(content: Drawable, rippleColor: Int): Drawable =
  RippleDrawable(ColorStateList.valueOf(rippleColor), content, null)

/** Ultra-lightweight 120Hz Choreographer-synced crimson loading ring. */
internal class SpinnerView(
  context: Context,
  strokeDp: Float = 2.5f,
  color: Int = 0xFF8F0B2F.toInt(),
) : View(context) {
  private val strokePx = context.dpF(strokeDp)
  private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.STROKE
    strokeWidth = strokePx
    this.color = (color and 0x00FFFFFF) or (0x2E shl 24)
  }
  private val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.STROKE
    strokeWidth = strokePx
    strokeCap = Paint.Cap.ROUND
    this.color = color
  }
  private val bounds = RectF()

  override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
    val half = strokePx * 0.5f + 1f
    bounds.set(half, half, (w - half).coerceAtLeast(half + 1f), (h - half).coerceAtLeast(half + 1f))
  }

  override fun onDraw(canvas: Canvas) {
    val angle = ((SystemClock.uptimeMillis() % 800L) / 800f) * 360f
    canvas.drawArc(bounds, 0f, 360f, false, trackPaint)
    canvas.drawArc(bounds, angle, 100f, false, arcPaint)
    if (isShown) {
      postInvalidateOnAnimation()
    }
  }

  override fun onVisibilityChanged(changedView: View, visibility: Int) {
    super.onVisibilityChanged(changedView, visibility)
    if (isShown) postInvalidateOnAnimation()
  }

  override fun onAttachedToWindow() {
    super.onAttachedToWindow()
    if (isShown) postInvalidateOnAnimation()
  }
}

internal enum class IconKind { FOLDER_OPEN, TRASH, SEARCH, CLOSE, SUN, MOON }

/** Crisp Canvas-drawn vector icons with zero XML drawables or external icon libraries. */
internal class VectorIconView(
  context: Context,
  private val kind: IconKind,
  tintColor: Int = Color.WHITE,
) : View(context) {
  private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.STROKE
    strokeCap = Paint.Cap.ROUND
    strokeJoin = Paint.Join.ROUND
    color = tintColor
  }
  private val path = Path()

  fun setTint(color: Int) {
    if (paint.color != color) {
      paint.color = color
      invalidate()
    }
  }

  override fun onDraw(canvas: Canvas) {
    val s = minOf(width, height).toFloat() / 24f
    if (s <= 0f) return
    val ox = (width - 24f * s) * 0.5f
    val oy = (height - 24f * s) * 0.5f

    canvas.save()
    canvas.translate(ox, oy)
    canvas.scale(s, s)
    path.reset()

    when (kind) {
      IconKind.FOLDER_OPEN -> {
        paint.strokeWidth = 1.9f
        path.moveTo(3.5f, 6.5f)
        path.lineTo(9.5f, 6.5f)
        path.lineTo(11.5f, 8.8f)
        path.lineTo(20.5f, 8.8f)
        path.lineTo(20.5f, 18.5f)
        path.lineTo(3.5f, 18.5f)
        path.close()
        canvas.drawPath(path, paint)
      }
      IconKind.TRASH -> {
        paint.strokeWidth = 1.85f
        canvas.drawLine(4.5f, 7f, 19.5f, 7f, paint)
        canvas.drawLine(9.5f, 4.2f, 14.5f, 4.2f, paint)
        path.moveTo(6.5f, 7f)
        path.lineTo(7.4f, 19.5f)
        path.lineTo(16.6f, 19.5f)
        path.lineTo(17.5f, 7f)
        canvas.drawPath(path, paint)
        canvas.drawLine(10f, 10.5f, 10f, 16f, paint)
        canvas.drawLine(14f, 10.5f, 14f, 16f, paint)
      }
      IconKind.SEARCH -> {
        paint.strokeWidth = 1.9f
        canvas.drawCircle(10.5f, 10.5f, 6f, paint)
        canvas.drawLine(15.2f, 15.2f, 20f, 20f, paint)
      }
      IconKind.CLOSE -> {
        paint.strokeWidth = 2f
        canvas.drawLine(6f, 6f, 18f, 18f, paint)
        canvas.drawLine(18f, 6f, 6f, 18f, paint)
      }
      IconKind.SUN -> {
        paint.strokeWidth = 1.85f
        canvas.drawCircle(12f, 12f, 4.1f, paint)
        canvas.drawLine(12f, 3.2f, 12f, 5.4f, paint)
        canvas.drawLine(12f, 18.6f, 12f, 20.8f, paint)
        canvas.drawLine(3.2f, 12f, 5.4f, 12f, paint)
        canvas.drawLine(18.6f, 12f, 20.8f, 12f, paint)
        canvas.drawLine(5.8f, 5.8f, 7.3f, 7.3f, paint)
        canvas.drawLine(16.7f, 16.7f, 18.2f, 18.2f, paint)
        canvas.drawLine(18.2f, 5.8f, 16.7f, 7.3f, paint)
        canvas.drawLine(7.3f, 16.7f, 5.8f, 18.2f, paint)
      }
      IconKind.MOON -> {
        paint.strokeWidth = 1.85f
        path.moveTo(19.2f, 14.4f)
        path.cubicTo(17.8f, 17.6f, 14.3f, 19.6f, 10.6f, 18.8f)
        path.cubicTo(6.5f, 17.9f, 4.0f, 13.8f, 5.1f, 9.7f)
        path.cubicTo(6.0f, 6.4f, 8.9f, 4.3f, 12.2f, 4.3f)
        path.cubicTo(10.4f, 6.7f, 10.4f, 10.2f, 12.6f, 12.5f)
        path.cubicTo(14.5f, 14.5f, 17.0f, 15.1f, 19.2f, 14.4f)
        path.close()
        canvas.drawPath(path, paint)
      }
    }
    canvas.restore()
  }
}

/**
 * 2-layer frosted-glass panel with a top-lit specular gradient rim (zero external deps).
 */
internal fun glassPanel(
  fillColor: Int,
  radiusPx: Float,
  topBorderColor: Int,
  bottomBorderColor: Int,
  borderPx: Int = 1,
): Drawable {
  val rim = GradientDrawable(
    GradientDrawable.Orientation.TOP_BOTTOM,
    intArrayOf(topBorderColor, bottomBorderColor),
  ).apply {
    shape = GradientDrawable.RECTANGLE
    cornerRadius = radiusPx
  }
  val inner = GradientDrawable().apply {
    shape = GradientDrawable.RECTANGLE
    cornerRadius = (radiusPx - borderPx).coerceAtLeast(0f)
    setColor(fillColor)
  }
  return LayerDrawable(arrayOf(rim, inner)).apply {
    setLayerInset(1, borderPx, borderPx, borderPx, borderPx)
  }
}

/**
 * Tactile 0.985x press-scale micro-interaction without consuming click events.
 */
@SuppressLint("ClickableViewAccessibility")
internal fun View.attachPressScale(scaleDown: Float = 0.985f) {
  setOnTouchListener { v, ev ->
    when (ev.actionMasked) {
      MotionEvent.ACTION_DOWN -> {
        v.animate().cancel()
        v.animate().scaleX(scaleDown).scaleY(scaleDown).setDuration(85L).start()
      }
      MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
        v.animate().cancel()
        v.animate().scaleX(1f).scaleY(1f).setDuration(130L).start()
      }
    }
    false
  }
}

/**
 * Minimalist pulsing page-silhouette skeleton shown during the brief document open window.
 */
internal class PageSkeletonView(
  context: Context,
  darkMode: Boolean,
) : View(context) {
  private val cardPaint = Paint(Paint.ANTI_ALIAS_FLAG)
  private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG)
  private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.STROKE
    strokeWidth = context.dpF(1f).coerceAtLeast(1f)
  }
  private val rect = RectF()
  private val lineRect = RectF()
  private val cornerPx = context.dpF(10f)
  private val lineCornerPx = context.dpF(3f)
  private val lineWidths = floatArrayOf(0.58f, 0.96f, 0.92f, 0.84f, 0.95f, 0.72f)
  private var isDark = darkMode

  init {
    applyTheme(darkMode)
  }

  fun applyTheme(dark: Boolean) {
    isDark = dark
    cardPaint.color = if (dark) 0xFF10131B.toInt() else 0xFFFFFFFF.toInt()
    rimPaint.color = if (dark) 0x1AFFFFFF else 0x140F172A
    invalidate()
  }

  override fun onDraw(canvas: Canvas) {
    val w = width.toFloat()
    val h = height.toFloat()
    if (w <= 0f || h <= 0f) return

    val phase = ((SystemClock.uptimeMillis() % 1200L) / 1200f)
    val pulse = 0.5f + 0.5f * kotlin.math.sin(phase * 6.2831853f)
    val baseAlpha = if (isDark) (26 + (pulse * 24).toInt()) else (20 + (pulse * 20).toInt())
    linePaint.color = (baseAlpha shl 24) or (if (isDark) 0x00FFFFFF else 0x000F172A)

    rect.set(1f, 1f, w - 1f, h - 1f)
    canvas.drawRoundRect(rect, cornerPx, cornerPx, cardPaint)
    canvas.drawRoundRect(rect, cornerPx, cornerPx, rimPaint)

    val padX = w * 0.12f
    val usableW = (w - padX * 2f).coerceAtLeast(10f)
    val lineH = (h * 0.036f).coerceIn(context.dpF(5f), context.dpF(9f))
    val gap = lineH * 2.1f
    var y = h * 0.16f
    for (wf in lineWidths) {
      if (y + lineH > h * 0.88f) break
      lineRect.set(padX, y, padX + usableW * wf, y + lineH)
      canvas.drawRoundRect(lineRect, lineCornerPx, lineCornerPx, linePaint)
      y += gap
    }

    if (isShown) {
      postInvalidateOnAnimation()
    }
  }

  override fun onVisibilityChanged(changedView: View, visibility: Int) {
    super.onVisibilityChanged(changedView, visibility)
    if (isShown) postInvalidateOnAnimation()
  }

  override fun onAttachedToWindow() {
    super.onAttachedToWindow()
    if (isShown) postInvalidateOnAnimation()
  }
}
