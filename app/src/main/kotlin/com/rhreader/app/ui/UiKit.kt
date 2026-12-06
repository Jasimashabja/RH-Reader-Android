package com.rhreader.app.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.animation.Interpolator
import android.view.animation.PathInterpolator
import kotlin.math.roundToInt

internal val SnappyOutInterpolator: Interpolator = PathInterpolator(0.2f, 0f, 0f, 1f)

internal fun Context.dp(value: Float): Int =
  (value * resources.displayMetrics.density).roundToInt()

internal fun Context.dpF(value: Float): Float =
  value * resources.displayMetrics.density

internal fun View.setTintedElevation(elevationDp: Float, shadowColor: Int) {
  elevation = context.dpF(elevationDp)
  if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
    outlineAmbientShadowColor = shadowColor
    outlineSpotShadowColor = shadowColor
  }
}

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

internal fun withRipple(content: Drawable, rippleColor: Int): Drawable =
  RippleDrawable(ColorStateList.valueOf(rippleColor), content, null)

/**
 * Handcrafted multi-layer Liquid Glass drawable rendered directly on GPU Canvas:
 * - Translucent vertical glass body gradient (subtle top warmth into deep smoked surface)
 * - Soft upper specular refraction sheen clipped cleanly inside the pill/card curvature
 * - Anti-aliased sub-pixel hairline rim (bright catchlight on top fading to subtle bottom edge)
 */
internal class LiquidGlassDrawable(
  private val topFill: Int,
  private val bottomFill: Int,
  private val topRim: Int,
  private val bottomRim: Int,
  private val sheenTop: Int,
  private val radiusPx: Float,
  private val strokePx: Float = 1.5f,
) : Drawable() {

  private val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG)
  private val sheenPaint = Paint(Paint.ANTI_ALIAS_FLAG)
  private val bouncePaint = Paint(Paint.ANTI_ALIAS_FLAG)
  private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.STROKE
    strokeWidth = strokePx
  }
  private val bodyRect = RectF()
  private val rimRect = RectF()
  private val clipPath = Path()
  private val sheenRect = RectF()
  private val bounceRect = RectF()

  override fun onBoundsChange(bounds: Rect) {
    super.onBoundsChange(bounds)
    val w = bounds.width().toFloat()
    val h = bounds.height().toFloat()
    if (w <= 0f || h <= 0f) return

    bodyRect.set(bounds.left.toFloat(), bounds.top.toFloat(), bounds.right.toFloat(), bounds.bottom.toFloat())
    val halfStroke = strokePx * 0.5f
    rimRect.set(
      bodyRect.left + halfStroke,
      bodyRect.top + halfStroke,
      bodyRect.right - halfStroke,
      bodyRect.bottom - halfStroke,
    )
    val effRadius = minOf(radiusPx, minOf(w, h) * 0.5f)
    clipPath.reset()
    clipPath.addRoundRect(bodyRect, effRadius, effRadius, Path.Direction.CW)

    bodyPaint.shader = LinearGradient(
      0f, bodyRect.top, 0f, bodyRect.bottom,
      topFill, bottomFill,
      Shader.TileMode.CLAMP,
    )
    sheenRect.set(bodyRect.left, bodyRect.top, bodyRect.right, bodyRect.top + h * 0.48f)
    sheenPaint.shader = LinearGradient(
      0f, sheenRect.top, 0f, sheenRect.bottom,
      sheenTop, Color.TRANSPARENT,
      Shader.TileMode.CLAMP,
    )
    val bounceAlpha = ((sheenTop ushr 24) * 0.42f).roundToInt().coerceIn(0, 255)
    val bounceCol = (sheenTop and 0x00FFFFFF) or (bounceAlpha shl 24)
    bounceRect.set(bodyRect.left, bodyRect.bottom - h * 0.24f, bodyRect.right, bodyRect.bottom)
    bouncePaint.shader = LinearGradient(
      0f, bounceRect.top, 0f, bounceRect.bottom,
      Color.TRANSPARENT, bounceCol,
      Shader.TileMode.CLAMP,
    )
    rimPaint.shader = LinearGradient(
      0f, rimRect.top, 0f, rimRect.bottom,
      intArrayOf(topRim, (topRim and 0x00FFFFFF) or (((topRim ushr 24) / 3) shl 24), bottomRim),
      floatArrayOf(0f, 0.45f, 1f),
      Shader.TileMode.CLAMP,
    )
  }

  override fun draw(canvas: Canvas) {
    if (bodyRect.width() <= 0f || bodyRect.height() <= 0f) return
    val r = minOf(radiusPx, minOf(bodyRect.width(), bodyRect.height()) * 0.5f)
    canvas.drawRoundRect(bodyRect, r, r, bodyPaint)

    canvas.save()
    canvas.clipPath(clipPath)
    canvas.drawRect(sheenRect, sheenPaint)
    canvas.drawRect(bounceRect, bouncePaint)
    canvas.restore()

    val rimR = (r - strokePx * 0.5f).coerceAtLeast(0f)
    canvas.drawRoundRect(rimRect, rimR, rimR, rimPaint)
  }

  override fun setAlpha(alpha: Int) {
    bodyPaint.alpha = alpha
    sheenPaint.alpha = alpha
    bouncePaint.alpha = alpha
    rimPaint.alpha = alpha
    invalidateSelf()
  }

  override fun setColorFilter(colorFilter: ColorFilter?) {
    bodyPaint.colorFilter = colorFilter
    sheenPaint.colorFilter = colorFilter
    bouncePaint.colorFilter = colorFilter
    rimPaint.colorFilter = colorFilter
    invalidateSelf()
  }

  @Deprecated("Deprecated in Java")
  override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

internal fun liquidGlassPanel(
  topFill: Int,
  bottomFill: Int,
  radiusPx: Float,
  topRim: Int,
  bottomRim: Int,
  sheenTop: Int,
  strokePx: Float = 1.5f,
): Drawable = LiquidGlassDrawable(topFill, bottomFill, topRim, bottomRim, sheenTop, radiusPx, strokePx)

/** Ultra-lightweight 120Hz Choreographer-synced burgundy loading ring. */
internal class SpinnerView(
  context: Context,
  strokeDp: Float = 2.2f,
  color: Int = 0xFF8F0B2F.toInt(),
) : View(context) {
  private val strokePx = context.dpF(strokeDp)
  private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.STROKE
    strokeWidth = strokePx
    this.color = (color and 0x00FFFFFF) or (0x26 shl 24)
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
    val angle = ((SystemClock.uptimeMillis() % 780L) / 780f) * 360f
    canvas.drawArc(bounds, 0f, 360f, false, trackPaint)
    canvas.drawArc(bounds, angle, 96f, false, arcPaint)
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

internal enum class IconKind { FOLDER_OPEN, TRASH, SEARCH, CLOSE, SUN, PAPER, MOON, PLUS, ARROW_RIGHT, BOOKMARK, BOOKMARK_FILLED, ROTATE, SHARE, CHEVRON_UP, CHEVRON_DOWN }

/** Crisp Canvas-drawn geometric vector icons (1.8px architectural stroke, zero XML bloat). */
internal class VectorIconView(
  context: Context,
  initialKind: IconKind,
  tintColor: Int = Color.WHITE,
) : View(context) {
  private var kind: IconKind = initialKind
  private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.STROKE
    strokeCap = Paint.Cap.ROUND
    strokeJoin = Paint.Join.ROUND
    color = tintColor
  }
  private val path = Path()
  private val rotateArcRect = RectF(5.2f, 5.2f, 18.8f, 18.8f)

  fun setKind(nextKind: IconKind) {
    if (kind != nextKind) {
      kind = nextKind
      invalidate()
    }
  }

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
        paint.strokeWidth = 1.85f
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
        paint.strokeWidth = 1.75f
        canvas.drawLine(5f, 7f, 19f, 7f, paint)
        canvas.drawLine(9.5f, 4.4f, 14.5f, 4.4f, paint)
        path.moveTo(6.8f, 7f)
        path.lineTo(7.6f, 19.2f)
        path.lineTo(16.4f, 19.2f)
        path.lineTo(17.2f, 7f)
        canvas.drawPath(path, paint)
        canvas.drawLine(10.2f, 10.6f, 10.2f, 15.8f, paint)
        canvas.drawLine(13.8f, 10.6f, 13.8f, 15.8f, paint)
      }
      IconKind.SEARCH -> {
        paint.strokeWidth = 1.85f
        canvas.drawCircle(10.5f, 10.5f, 5.8f, paint)
        canvas.drawLine(15.0f, 15.0f, 19.8f, 19.8f, paint)
      }
      IconKind.CLOSE -> {
        paint.strokeWidth = 1.9f
        canvas.drawLine(6.5f, 6.5f, 17.5f, 17.5f, paint)
        canvas.drawLine(17.5f, 6.5f, 6.5f, 17.5f, paint)
      }
      IconKind.SUN -> {
        paint.strokeWidth = 1.8f
        canvas.drawCircle(12f, 12f, 3.9f, paint)
        canvas.drawLine(12f, 3.4f, 12f, 5.5f, paint)
        canvas.drawLine(12f, 18.5f, 12f, 20.6f, paint)
        canvas.drawLine(3.4f, 12f, 5.5f, 12f, paint)
        canvas.drawLine(18.5f, 12f, 20.6f, 12f, paint)
        canvas.drawLine(6.0f, 6.0f, 7.4f, 7.4f, paint)
        canvas.drawLine(16.6f, 16.6f, 18.0f, 18.0f, paint)
        canvas.drawLine(18.0f, 6.0f, 16.6f, 7.4f, paint)
        canvas.drawLine(7.4f, 16.6f, 6.0f, 18.0f, paint)
      }
      IconKind.PAPER -> {
        paint.strokeWidth = 1.75f
        // Refined open-book glyph representing warm physical book paper
        path.moveTo(12f, 6.6f)
        path.cubicTo(10.0f, 5.2f, 6.6f, 5.0f, 4.0f, 6.0f)
        path.lineTo(4.0f, 17.6f)
        path.cubicTo(6.6f, 16.6f, 10.0f, 16.9f, 12f, 18.4f)
        path.cubicTo(14.0f, 16.9f, 17.4f, 16.6f, 20.0f, 17.6f)
        path.lineTo(20.0f, 6.0f)
        path.cubicTo(17.4f, 5.0f, 14.0f, 5.2f, 12f, 6.6f)
        canvas.drawPath(path, paint)
        canvas.drawLine(12f, 6.6f, 12f, 18.2f, paint)
      }
      IconKind.MOON -> {
        paint.strokeWidth = 1.8f
        path.moveTo(19.0f, 14.3f)
        path.cubicTo(17.6f, 17.5f, 14.2f, 19.4f, 10.6f, 18.6f)
        path.cubicTo(6.6f, 17.7f, 4.2f, 13.7f, 5.3f, 9.7f)
        path.cubicTo(6.1f, 6.5f, 9.0f, 4.5f, 12.2f, 4.5f)
        path.cubicTo(10.5f, 6.8f, 10.5f, 10.2f, 12.6f, 12.4f)
        path.cubicTo(14.4f, 14.4f, 16.9f, 15.0f, 19.0f, 14.3f)
        path.close()
        canvas.drawPath(path, paint)
      }
      IconKind.PLUS -> {
        paint.strokeWidth = 2.05f
        canvas.drawLine(12f, 5.5f, 12f, 18.5f, paint)
        canvas.drawLine(5.5f, 12f, 18.5f, 12f, paint)
      }
      IconKind.ARROW_RIGHT -> {
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 2.0f
        canvas.drawLine(5.5f, 12f, 18.2f, 12f, paint)
        path.moveTo(13.2f, 7.0f)
        path.lineTo(18.5f, 12f)
        path.lineTo(13.2f, 17.0f)
        canvas.drawPath(path, paint)
      }
      IconKind.BOOKMARK -> {
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1.85f
        path.moveTo(6.8f, 4.5f)
        path.lineTo(17.2f, 4.5f)
        path.lineTo(17.2f, 19.6f)
        path.lineTo(12f, 15.6f)
        path.lineTo(6.8f, 19.6f)
        path.close()
        canvas.drawPath(path, paint)
      }
      IconKind.BOOKMARK_FILLED -> {
        paint.style = Paint.Style.FILL_AND_STROKE
        paint.strokeWidth = 1.4f
        path.moveTo(6.8f, 4.5f)
        path.lineTo(17.2f, 4.5f)
        path.lineTo(17.2f, 19.6f)
        path.lineTo(12f, 15.6f)
        path.lineTo(6.8f, 19.6f)
        path.close()
        canvas.drawPath(path, paint)
        paint.style = Paint.Style.STROKE
      }
      IconKind.ROTATE -> {
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1.85f
        canvas.drawArc(rotateArcRect, -40f, 285f, false, paint)
        path.moveTo(16.6f, 4.4f)
        path.lineTo(19.2f, 8.2f)
        path.lineTo(14.8f, 8.8f)
        canvas.drawPath(path, paint)
      }
      IconKind.SHARE -> {
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1.85f
        canvas.drawLine(12f, 14.5f, 12f, 4.8f, paint)
        path.moveTo(8.2f, 8.4f)
        path.lineTo(12f, 4.6f)
        path.lineTo(15.8f, 8.4f)
        canvas.drawPath(path, paint)
        path.reset()
        path.moveTo(5.8f, 12.8f)
        path.lineTo(5.8f, 18.4f)
        path.lineTo(18.2f, 18.4f)
        path.lineTo(18.2f, 12.8f)
        canvas.drawPath(path, paint)
      }
      IconKind.CHEVRON_UP -> {
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1.95f
        path.moveTo(6.5f, 14.8f)
        path.lineTo(12f, 9.2f)
        path.lineTo(17.5f, 14.8f)
        canvas.drawPath(path, paint)
      }
      IconKind.CHEVRON_DOWN -> {
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1.95f
        path.moveTo(6.5f, 9.2f)
        path.lineTo(12f, 14.8f)
        path.lineTo(17.5f, 9.2f)
        canvas.drawPath(path, paint)
      }
    }
    canvas.restore()
  }
}

/**
 * Tactile micro-scale feedback without consuming click or long-click events.
 */
@SuppressLint("ClickableViewAccessibility")
internal fun View.attachPressScale(scaleDown: Float = 0.985f) {
  setOnTouchListener { v, ev ->
    when (ev.actionMasked) {
      MotionEvent.ACTION_DOWN -> {
        v.animate().cancel()
        v.animate().scaleX(scaleDown).scaleY(scaleDown).setDuration(80L)
          .setInterpolator(SnappyOutInterpolator).start()
      }
      MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
        v.animate().cancel()
        v.animate().scaleX(1f).scaleY(1f).setDuration(140L)
          .setInterpolator(SnappyOutInterpolator).start()
      }
    }
    false
  }
}

/**
 * Subtle warm-toned document-page skeleton with a gentle shimmer sweep during file opening.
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
  private val lineWidths = floatArrayOf(0.54f, 0.94f, 0.88f, 0.92f, 0.78f, 0.62f)
  private var isDark = darkMode

  init {
    applyTheme(darkMode)
  }

  fun applyTheme(dark: Boolean) {
    isDark = dark
    cardPaint.color = if (dark) 0xFF151013.toInt() else 0xFFFFFFFF.toInt()
    rimPaint.color = if (dark) 0x1EFFF0E0 else 0x166E0826
    invalidate()
  }

  override fun onDraw(canvas: Canvas) {
    val w = width.toFloat()
    val h = height.toFloat()
    if (w <= 0f || h <= 0f) return

    val phase = ((SystemClock.uptimeMillis() % 1350L) / 1350f)
    rect.set(1f, 1f, w - 1f, h - 1f)
    canvas.drawRoundRect(rect, cornerPx, cornerPx, cardPaint)
    canvas.drawRoundRect(rect, cornerPx, cornerPx, rimPaint)

    val padX = w * 0.13f
    val usableW = (w - padX * 2f).coerceAtLeast(10f)
    val lineH = (h * 0.033f).coerceIn(context.dpF(4.5f), context.dpF(8f))
    val gap = lineH * 2.25f
    var y = h * 0.17f
    for ((idx, wf) in lineWidths.withIndex()) {
      if (y + lineH > h * 0.86f) break
      val wave = 0.5f + 0.5f * kotlin.math.sin((phase - idx * 0.09f) * 6.2831853f)
      val baseAlpha = if (isDark) (18 + (wave * 18).toInt()) else (14 + (wave * 16).toInt())
      linePaint.color = (baseAlpha shl 24) or (if (isDark) 0x00FFF0E0 else 0x00521224)
      val curH = if (idx == 0) lineH * 1.35f else lineH
      lineRect.set(padX, y, padX + usableW * wf, y + curH)
      canvas.drawRoundRect(lineRect, lineCornerPx, lineCornerPx, linePaint)
      y += if (idx == 0) gap * 1.25f else gap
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
