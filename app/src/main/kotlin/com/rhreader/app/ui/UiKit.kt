package com.rhreader.app.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapShader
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
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.os.SystemClock
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import com.rhreader.app.ReadingMode
import android.view.animation.Interpolator
import android.view.animation.PathInterpolator
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

internal val SnappyOutInterpolator: Interpolator = PathInterpolator(0.2f, 0f, 0f, 1f)

internal val TypefaceSansBold: Typeface by lazy { Typeface.create("sans-serif", Typeface.BOLD) }
internal val TypefaceMedium: Typeface by lazy { Typeface.create("sans-serif-medium", Typeface.NORMAL) }
internal val TypefaceMediumBold: Typeface by lazy { Typeface.create("sans-serif-medium", Typeface.BOLD) }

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
 * Velvety warm natural-paper canvas background (#FAF7F4 -> #ECE6DE in Light,
 * warm obsidian #141210 -> #0A0908 in Dark) layered with a subtle process-shared procedural fiber grain.
 */
internal class NaturalPaperBackgroundDrawable(
  private val topColor: Int,
  private val bottomColor: Int,
  private val darkMode: Boolean,
) : Drawable() {
  private val gradPaint = Paint(Paint.ANTI_ALIAS_FLAG)
  private val boundsRect = RectF()

  override fun onBoundsChange(bounds: Rect) {
    super.onBoundsChange(bounds)
    val w = bounds.width().toFloat()
    val h = bounds.height().toFloat()
    if (w <= 0f || h <= 0f) return
    boundsRect.set(bounds.left.toFloat(), bounds.top.toFloat(), bounds.right.toFloat(), bounds.bottom.toFloat())
    gradPaint.shader = LinearGradient(
      0f, boundsRect.top, 0f, boundsRect.bottom,
      topColor, bottomColor,
      Shader.TileMode.CLAMP,
    )
  }

  override fun draw(canvas: Canvas) {
    if (boundsRect.width() <= 0f || boundsRect.height() <= 0f) return
    canvas.drawRect(boundsRect, gradPaint)
    canvas.drawRect(boundsRect, if (darkMode) darkGrainPaint else lightGrainPaint)
  }

  override fun setAlpha(alpha: Int) {
    gradPaint.alpha = alpha
    invalidateSelf()
  }

  override fun setColorFilter(colorFilter: ColorFilter?) {
    gradPaint.colorFilter = colorFilter
    invalidateSelf()
  }

  @Deprecated("Deprecated in Java")
  override fun getOpacity(): Int = PixelFormat.OPAQUE

  private companion object {
    val lightGrainPaint: Paint by lazy { buildGrainPaint(dark = false) }
    val darkGrainPaint: Paint by lazy { buildGrainPaint(dark = true) }

    fun buildGrainPaint(dark: Boolean): Paint {
      val sz = 128
      val bmp = Bitmap.createBitmap(sz, sz, Bitmap.Config.ARGB_8888)
      val raw = IntArray(sz * sz)
      var s = if (dark) 0x3B91C421 else 0x6F2A9153
      for (i in raw.indices) {
        s = s * 1664525 + 1013904223
        raw[i] = (s ushr 24) and 0xFF
      }
      val px = IntArray(sz * sz)
      for (y in 0 until sz) {
        val yPrev = ((y - 1) and 127) * sz
        val yCur = y * sz
        val yNext = ((y + 1) and 127) * sz
        for (x in 0 until sz) {
          val xPrev = (x - 1) and 127
          val xNext = (x + 1) and 127
          val fine = raw[yCur + x]
          val hAvg = (raw[yCur + xPrev] + fine * 2 + raw[yCur + xNext]) ushr 2
          val vAvg = (raw[yPrev + x] + fine * 2 + raw[yNext + x]) ushr 2
          val blend = (hAvg * 5 + vAvg * 3 + fine * 2) / 10
          px[yCur + x] = when {
            blend >= 136 -> {
              val a = ((blend - 136) / 18).coerceIn(1, if (dark) 6 else 8)
              (a shl 24) or (if (dark) 0x00F5EFE6 else 0x00FFFDF9)
            }
            blend <= 118 -> {
              val a = ((118 - blend) / 16).coerceIn(1, if (dark) 7 else 9)
              (a shl 24) or (if (dark) 0x00000000 else 0x005C4F43)
            }
            else -> 0
          }
        }
      }
      bmp.setPixels(px, 0, sz, 0, 0, sz, sz)
      return Paint(Paint.FILTER_BITMAP_FLAG).apply {
        shader = BitmapShader(bmp, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
      }
    }
  }
}

/**
 * Handcrafted multi-layer Liquid Glass drawable rendered directly on GPU Canvas:
 * - Translucent vertical glass body gradient
 * - Soft upper specular refraction sheen + subtle lower inner bounce-light
 * - Anti-aliased sub-pixel hairline rim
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

/** Ultra-lightweight 120Hz Choreographer-synced loading ring. */
internal class SpinnerView(
  context: Context,
  strokeDp: Float = 2.2f,
  color: Int = 0xFF6D1226.toInt(),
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

internal enum class IconKind {
  FOLDER_OPEN,
  TRASH,
  SEARCH,
  CLOSE,
  SUN,
  PAPER,
  MOON,
  PLUS,
  ARROW_RIGHT,
  BOOKMARK,
  BOOKMARK_FILLED,
  SHARE,
  CHEVRON_UP,
  CHEVRON_DOWN,
  SETTINGS,
  CLOCK,
  CLOCK_FILLED,
  STAR,
  STAR_FILLED,
  MORE_VERT,
  CHECK,
  INFO,
}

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
  private val cutPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.STROKE
    strokeCap = Paint.Cap.ROUND
    strokeJoin = Paint.Join.ROUND
    color = 0xFFFFFDF9.toInt()
  }
  private val path = Path()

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

  private fun buildStarPath() {
    val cx = 12f
    val cy = 12.2f
    val outerR = 8.2f
    val innerR = 3.65f
    for (i in 0 until 10) {
      val angle = Math.toRadians((-90.0 + i * 36.0))
      val r = if (i % 2 == 0) outerR else innerR
      val x = cx + (r * cos(angle)).toFloat()
      val y = cy + (r * sin(angle)).toFloat()
      if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
    }
    path.close()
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
    paint.style = Paint.Style.STROKE

    when (kind) {
      IconKind.FOLDER_OPEN -> {
        paint.strokeWidth = 1.8f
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
        paint.strokeWidth = 2.15f
        canvas.drawLine(12f, 5.5f, 12f, 18.5f, paint)
        canvas.drawLine(5.5f, 12f, 18.5f, 12f, paint)
      }
      IconKind.ARROW_RIGHT -> {
        paint.strokeWidth = 2.0f
        canvas.drawLine(5.5f, 12f, 18.2f, 12f, paint)
        path.moveTo(13.2f, 7.0f)
        path.lineTo(18.5f, 12f)
        path.lineTo(13.2f, 17.0f)
        canvas.drawPath(path, paint)
      }
      IconKind.BOOKMARK -> {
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
      }
      IconKind.SHARE -> {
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
        paint.strokeWidth = 1.95f
        path.moveTo(6.5f, 14.8f)
        path.lineTo(12f, 9.2f)
        path.lineTo(17.5f, 14.8f)
        canvas.drawPath(path, paint)
      }
      IconKind.CHEVRON_DOWN -> {
        paint.strokeWidth = 1.95f
        path.moveTo(6.5f, 9.2f)
        path.lineTo(12f, 14.8f)
        path.lineTo(17.5f, 9.2f)
        canvas.drawPath(path, paint)
      }
      IconKind.SETTINGS -> {
        paint.strokeWidth = 1.75f
        canvas.drawCircle(12f, 12f, 3.0f, paint)
        canvas.drawCircle(12f, 12f, 6.2f, paint)
        for (i in 0 until 8) {
          val rad = Math.toRadians(i * 45.0)
          val x1 = 12f + (6.6f * cos(rad)).toFloat()
          val y1 = 12f + (6.6f * sin(rad)).toFloat()
          val x2 = 12f + (8.9f * cos(rad)).toFloat()
          val y2 = 12f + (8.9f * sin(rad)).toFloat()
          canvas.drawLine(x1, y1, x2, y2, paint)
        }
      }
      IconKind.CLOCK -> {
        paint.strokeWidth = 1.8f
        canvas.drawCircle(12f, 12f, 8.0f, paint)
        path.moveTo(12f, 7.6f)
        path.lineTo(12f, 12.2f)
        path.lineTo(15.4f, 14.0f)
        canvas.drawPath(path, paint)
      }
      IconKind.CLOCK_FILLED -> {
        paint.style = Paint.Style.FILL
        canvas.drawCircle(12f, 12f, 8.4f, paint)
        cutPaint.strokeWidth = 1.85f
        path.moveTo(12f, 7.5f)
        path.lineTo(12f, 12.2f)
        path.lineTo(15.5f, 14.2f)
        canvas.drawPath(path, cutPaint)
      }
      IconKind.STAR -> {
        paint.strokeWidth = 1.75f
        buildStarPath()
        canvas.drawPath(path, paint)
      }
      IconKind.STAR_FILLED -> {
        paint.style = Paint.Style.FILL_AND_STROKE
        paint.strokeWidth = 1.0f
        buildStarPath()
        canvas.drawPath(path, paint)
      }
      IconKind.MORE_VERT -> {
        paint.style = Paint.Style.FILL
        canvas.drawCircle(12f, 6.5f, 1.45f, paint)
        canvas.drawCircle(12f, 12.0f, 1.45f, paint)
        canvas.drawCircle(12f, 17.5f, 1.45f, paint)
      }
      IconKind.CHECK -> {
        paint.strokeWidth = 2.1f
        path.moveTo(5.5f, 12.5f)
        path.lineTo(10.0f, 17.0f)
        path.lineTo(18.5f, 7.5f)
        canvas.drawPath(path, paint)
      }
      IconKind.INFO -> {
        paint.strokeWidth = 1.8f
        canvas.drawCircle(12f, 12f, 8.2f, paint)
        canvas.drawLine(12f, 11.2f, 12f, 16.0f, paint)
        paint.style = Paint.Style.FILL
        canvas.drawCircle(12f, 8.0f, 1.1f, paint)
      }
    }
    paint.style = Paint.Style.STROKE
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
    cardPaint.color = if (dark) 0xFF171513.toInt() else 0xFFFFFFFF.toInt()
    rimPaint.color = if (dark) 0x1EE8DAC6 else 0x185C4D3C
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
      linePaint.color = (baseAlpha shl 24) or (if (isDark) 0x00E8DAC6 else 0x005C4D3C)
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

/**
 * Minimal pure-Kotlin 120 Hz tactile toggle switch (42dp x 24dp) matching RH-Reader's design tokens.
 */
internal class PaperSwitchView(
  context: Context,
  initialChecked: Boolean,
  private val activeTrackColor: Int,
  private val inactiveTrackColor: Int,
  private val thumbColor: Int,
  private val borderColor: Int,
) : View(context) {
  private var checked = initialChecked
  private var progress = if (initialChecked) 1f else 0f
  private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG)
  private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.STROKE
    strokeWidth = context.dpF(1f).coerceAtLeast(1f)
    color = borderColor
  }
  private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    color = thumbColor
  }
  private val trackRect = RectF()

  fun toggleAnimated(): Boolean {
    checked = !checked
    postInvalidateOnAnimation()
    return checked
  }

  private fun blendColor(c0: Int, c1: Int, t: Float): Int {
    val a0 = (c0 ushr 24) and 0xFF; val r0 = (c0 ushr 16) and 0xFF; val g0 = (c0 ushr 8) and 0xFF; val b0 = c0 and 0xFF
    val a1 = (c1 ushr 24) and 0xFF; val r1 = (c1 ushr 16) and 0xFF; val g1 = (c1 ushr 8) and 0xFF; val b1 = c1 and 0xFF
    val a = (a0 + (a1 - a0) * t).roundToInt().coerceIn(0, 255)
    val r = (r0 + (r1 - r0) * t).roundToInt().coerceIn(0, 255)
    val g = (g0 + (g1 - g0) * t).roundToInt().coerceIn(0, 255)
    val b = (b0 + (b1 - b0) * t).roundToInt().coerceIn(0, 255)
    return (a shl 24) or (r shl 16) or (g shl 8) or b
  }

  override fun onDraw(canvas: Canvas) {
    val w = width.toFloat()
    val h = height.toFloat()
    if (w <= 0f || h <= 0f) return

    val target = if (checked) 1f else 0f
    val diff = target - progress
    if (kotlin.math.abs(diff) > 0.01f) {
      progress += diff * 0.34f
      if (kotlin.math.abs(target - progress) <= 0.01f) progress = target
      else if (isShown) postInvalidateOnAnimation()
    }

    val r = h * 0.5f
    trackRect.set(0.5f, 0.5f, w - 0.5f, h - 0.5f)
    trackPaint.color = blendColor(inactiveTrackColor, activeTrackColor, progress)
    canvas.drawRoundRect(trackRect, r, r, trackPaint)
    if (progress < 0.85f) {
      borderPaint.alpha = (((borderColor ushr 24) and 0xFF) * (1f - progress)).roundToInt()
      canvas.drawRoundRect(trackRect, r, r, borderPaint)
    }

    val inset = context.dpF(3f)
    val thumbR = (h * 0.5f - inset).coerceAtLeast(3f)
    val minCx = inset + thumbR
    val maxCx = w - inset - thumbR
    val cx = minCx + (maxCx - minCx) * progress
    canvas.drawCircle(cx, h * 0.5f, thumbR, thumbPaint)
  }
}

/**
 * Pure-Kotlin tactile miniature page swatch for Default Reading Mode (White | Paper | Dark).
 * Drawn directly on Canvas with zero external images, zero bitmap tiling, and crisp 2dp active outline.
 */
internal class ReadingModeSwatchView(
  context: Context,
  mode: ReadingMode,
  label: String,
  active: Boolean,
  accentColor: Int,
  inactiveBorderColor: Int,
  activeLabelColor: Int,
  inactiveLabelColor: Int,
  private val onSelected: () -> Unit,
) : LinearLayout(context) {

  private class SwatchCanvas(
    context: Context,
    private val mode: ReadingMode,
    isActive: Boolean,
    accentColor: Int,
    inactiveBorderColor: Int,
  ) : View(context) {
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val accentBlockPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
      style = Paint.Style.STROKE
      strokeWidth = context.dpF(if (isActive) 2f else 1f)
      color = if (isActive) accentColor else inactiveBorderColor
    }
    private val rect = RectF()
    private val barRect = RectF()
    private val cornerPx = context.dpF(12f)
    private val barRadiusPx = context.dpF(2f)

    override fun onDraw(canvas: Canvas) {
      val w = width.toFloat()
      val h = height.toFloat()
      if (w <= 4f || h <= 4f) return

      val inset = borderPaint.strokeWidth * 0.5f + 0.5f
      rect.set(inset, inset, w - inset, h - inset)

      bgPaint.color = when (mode) {
        ReadingMode.WHITE -> 0xFFFFFFFF.toInt()
        ReadingMode.PAPER -> 0xFFF4EDE0.toInt()
        ReadingMode.DARK -> 0xFF151311.toInt()
      }
      canvas.drawRoundRect(rect, cornerPx, cornerPx, bgPaint)

      val primaryBar = when (mode) {
        ReadingMode.WHITE -> 0xFF27272A.toInt()
        ReadingMode.PAPER -> 0xFF26211D.toInt()
        ReadingMode.DARK -> 0xFFD8D0C5.toInt()
      }
      val secondaryBar = when (mode) {
        ReadingMode.WHITE -> 0xFF9CA3AF.toInt()
        ReadingMode.PAPER -> 0xFF8C7E70.toInt()
        ReadingMode.DARK -> 0xFF7A7268.toInt()
      }

      val padX = w * 0.16f
      val usableW = (w - padX * 2f).coerceAtLeast(8f)
      val barH = context.dpF(2.8f).coerceAtLeast(2f)
      val gap = barH * 2.5f
      var y = h * 0.24f

      // Title bar
      barPaint.color = primaryBar
      barRect.set(padX, y, padX + usableW * 0.62f, y + barH * 1.25f)
      canvas.drawRoundRect(barRect, barRadiusPx, barRadiusPx, barPaint)
      y += gap * 1.35f

      if (mode == ReadingMode.DARK) {
        // Two text bars + tiny muted color accent block symbolizing image-preserving Smart Dark
        val imgW = usableW * 0.30f
        val imgH = barH * 3.4f
        accentBlockPaint.color = 0xFF6B8F78.toInt()
        barRect.set(padX, y, padX + imgW, y + imgH)
        canvas.drawRoundRect(barRect, context.dpF(3f), context.dpF(3f), accentBlockPaint)

        val textX = padX + imgW + context.dpF(5f)
        val textW = (padX + usableW - textX).coerceAtLeast(4f)
        barPaint.color = secondaryBar
        barRect.set(textX, y + barH * 0.3f, textX + textW, y + barH * 1.3f)
        canvas.drawRoundRect(barRect, barRadiusPx, barRadiusPx, barPaint)
        barRect.set(textX, y + barH * 2.0f, textX + textW * 0.78f, y + barH * 3.0f)
        canvas.drawRoundRect(barRect, barRadiusPx, barRadiusPx, barPaint)

        y += imgH + gap * 0.85f
        barRect.set(padX, y, padX + usableW * 0.86f, y + barH)
        canvas.drawRoundRect(barRect, barRadiusPx, barRadiusPx, barPaint)
      } else {
        barPaint.color = secondaryBar
        val widths = floatArrayOf(1.0f, 0.90f, 0.68f)
        for (wf in widths) {
          barRect.set(padX, y, padX + usableW * wf, y + barH)
          canvas.drawRoundRect(barRect, barRadiusPx, barRadiusPx, barPaint)
          y += gap
        }
      }

      canvas.drawRoundRect(rect, cornerPx, cornerPx, borderPaint)
    }
  }

  init {
    orientation = VERTICAL
    gravity = Gravity.CENTER_HORIZONTAL
    isClickable = true
    attachPressScale(0.95f)
    setOnClickListener {
      performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
      onSelected()
    }

    val preview = SwatchCanvas(context, mode, active, accentColor, inactiveBorderColor)
    addView(preview, LayoutParams(LayoutParams.MATCH_PARENT, context.dp(56f)))

    val lbl = TextView(context).apply {
      text = label
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
      typeface = if (active) TypefaceMediumBold else TypefaceMedium
      setTextColor(if (active) activeLabelColor else inactiveLabelColor)
      gravity = Gravity.CENTER
    }
    addView(
      lbl,
      LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
        topMargin = context.dp(6f)
      },
    )
  }
}
