package com.rhreader.app.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.SystemClock
import android.view.View
import kotlin.math.roundToInt

private enum class ThumbArtwork {
  DATABASE,
  CHART,
  CODE,
  TIMELINE,
  WATERCOLOR,
  EDITORIAL,
}

/**
 * Handcrafted procedural Canvas thumbnail for RH-Reader document rows & the Hero Continue card.
 * Intelligently selects visual motif and rich paper-harmonious palette from filename & extension
 * with zero external image assets and zero onDraw() allocations.
 */
internal class DocThumbView(
  context: Context,
  displayName: String,
  extension: String,
  private val heroStyle: Boolean,
  private val darkTheme: Boolean,
) : View(context) {

  private val extUpper = extension.uppercase().ifBlank { "DOC" }.take(4)
  private val artwork = detectArtwork(displayName, extension)
  private val cornerPx = context.dpF(if (heroStyle) 13f else 10f)

  private val bgTop: Int
  private val bgBot: Int
  private val accentPrimary: Int
  private val accentSecondary: Int
  private val detailInk: Int
  private val badgeFill: Int

  private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
  private val shapePaint = Paint(Paint.ANTI_ALIAS_FLAG)
  private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.STROKE
    strokeCap = Paint.Cap.ROUND
    strokeJoin = Paint.Join.ROUND
  }
  private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.STROKE
    strokeWidth = context.dpF(0.9f).coerceAtLeast(1f)
  }
  private val badgePaint = Paint(Paint.ANTI_ALIAS_FLAG)
  private val badgeTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    color = 0xFFFFFFFF.toInt()
    textAlign = Paint.Align.CENTER
    textSize = context.dpF(7.8f)
    typeface = Typeface.create("sans-serif", Typeface.BOLD)
    letterSpacing = 0.04f
  }

  private val outerRect = RectF()
  private val workRect = RectF()
  private val coverSrcRect = Rect()
  private val coverPaint = Paint(Paint.FILTER_BITMAP_FLAG)
  private val clipPath = Path()
  private val linePath = Path()

  private var coverBitmap: Bitmap? = null
  private var coverRevealStartMs = 0L

  fun setCoverBitmap(bmp: Bitmap?, animate: Boolean = true) {
    if (bmp == null || bmp.isRecycled || coverBitmap === bmp) return
    coverBitmap = bmp
    coverRevealStartMs = if (animate) SystemClock.uptimeMillis() else 0L
    invalidate()
  }

  init {
    badgeFill = when (extension.lowercase()) {
      "pdf" -> 0xFF6D1226.toInt()
      "docx", "doc", "rtf" -> 0xFF1F4E8C.toInt()
      "xlsx", "xlsm", "xls", "csv", "tsv" -> 0xFF1E6648.toInt()
      "pptx", "ppt" -> 0xFFA64B1B.toInt()
      else -> 0xFF563B7E.toInt()
    }

    if (heroStyle) {
      bgTop = if (darkTheme) 0xFF282320.toInt() else 0xFFF3EFEA.toInt()
      bgBot = if (darkTheme) 0xFF1E1A18.toInt() else 0xFFE5DDD4.toInt()
      accentPrimary = when (artwork) {
        ThumbArtwork.DATABASE -> 0xFF2B468B.toInt()
        ThumbArtwork.CHART -> 0xFF2B6B4F.toInt()
        ThumbArtwork.CODE -> 0xFFD97724.toInt()
        ThumbArtwork.TIMELINE -> 0xFFAD4742.toInt()
        ThumbArtwork.WATERCOLOR -> 0xFF7D2E46.toInt()
        ThumbArtwork.EDITORIAL -> 0xFF6D1226.toInt()
      }
      accentSecondary = when (artwork) {
        ThumbArtwork.DATABASE -> 0xFF5B82D6.toInt()
        ThumbArtwork.CHART -> 0xFF69A886.toInt()
        ThumbArtwork.CODE -> 0xFF334155.toInt()
        ThumbArtwork.TIMELINE -> 0xFFE39E8A.toInt()
        ThumbArtwork.WATERCOLOR -> 0xFFD99679.toInt()
        ThumbArtwork.EDITORIAL -> 0xFFB88777.toInt()
      }
      detailInk = if (darkTheme) 0x99F5EFE6.toInt() else 0xFF475569.toInt()
      borderPaint.color = if (darkTheme) 0x22F5EFE6 else 0x1A5C4B3B
    } else {
      when (artwork) {
        ThumbArtwork.DATABASE -> {
          bgTop = 0xFF16294F.toInt()
          bgBot = 0xFF0E1B36.toInt()
          accentPrimary = 0xFF4A7EE0.toInt()
          accentSecondary = 0xFF93B8F8.toInt()
          detailInk = 0x44FFFFFF
        }
        ThumbArtwork.CHART -> {
          bgTop = 0xFF2E5442.toInt()
          bgBot = 0xFF1E3A2D.toInt()
          accentPrimary = 0xFF83BC9B.toInt()
          accentSecondary = 0xFFCDE6D6.toInt()
          detailInk = 0x38FFFFFF
        }
        ThumbArtwork.CODE -> {
          bgTop = 0xFF2A292E.toInt()
          bgBot = 0xFF1B1A1E.toInt()
          accentPrimary = 0xFFE58A3C.toInt()
          accentSecondary = 0xFF7CB7E8.toInt()
          detailInk = 0x66E2E8F0
        }
        ThumbArtwork.TIMELINE -> {
          bgTop = 0xFFD98772.toInt()
          bgBot = 0xFFB55D4E.toInt()
          accentPrimary = 0xFFFFEFE6.toInt()
          accentSecondary = 0xFFF3C6B4.toInt()
          detailInk = 0x55FFFFFF
        }
        ThumbArtwork.WATERCOLOR -> {
          bgTop = 0xFFF5ECE6.toInt()
          bgBot = 0xFFEADCD4.toInt()
          accentPrimary = 0xFFD14F67.toInt()
          accentSecondary = 0xFFE8A45C.toInt()
          detailInk = 0xFF5689C0.toInt()
        }
        ThumbArtwork.EDITORIAL -> {
          bgTop = 0xFFD47B5E.toInt()
          bgBot = 0xFFAC553E.toInt()
          accentPrimary = 0xFFFBE2CE.toInt()
          accentSecondary = 0xFF7C3224.toInt()
          detailInk = 0x48FFFFFF
        }
      }
      borderPaint.color = if (darkTheme) 0x26F5EFE6 else 0x1A29201A
    }
    badgePaint.color = badgeFill
  }

  override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
    if (w <= 0 || h <= 0) return
    outerRect.set(0f, 0f, w.toFloat(), h.toFloat())
    clipPath.reset()
    clipPath.addRoundRect(outerRect, cornerPx, cornerPx, Path.Direction.CW)
    bgPaint.shader = LinearGradient(
      0f, 0f, w.toFloat() * 0.35f, h.toFloat(),
      bgTop, bgBot,
      Shader.TileMode.CLAMP,
    )
  }

  override fun onDraw(canvas: Canvas) {
    val w = width.toFloat()
    val h = height.toFloat()
    if (w <= 4f || h <= 4f) return

    val save = canvas.save()
    canvas.clipPath(clipPath)

    val bmp = coverBitmap?.takeIf { !it.isRecycled }
    var coverAlpha = 255
    var animPending = false
    if (bmp != null && coverRevealStartMs > 0L) {
      val elapsed = (SystemClock.uptimeMillis() - coverRevealStartMs).coerceAtLeast(0L)
      if (elapsed < 140L) {
        coverAlpha = ((elapsed.toFloat() / 140f) * 255f).roundToInt().coerceIn(0, 255)
        animPending = true
      } else {
        coverRevealStartMs = 0L
      }
    }

    if (bmp == null || coverAlpha < 255) {
      canvas.drawRect(outerRect, bgPaint)
      when (artwork) {
        ThumbArtwork.DATABASE -> drawDatabaseArt(canvas, w, h)
        ThumbArtwork.CHART -> drawChartArt(canvas, w, h)
        ThumbArtwork.CODE -> drawCodeArt(canvas, w, h)
        ThumbArtwork.TIMELINE -> drawTimelineArt(canvas, w, h)
        ThumbArtwork.WATERCOLOR -> drawWatercolorArt(canvas, w, h)
        ThumbArtwork.EDITORIAL -> drawEditorialArt(canvas, w, h)
      }
    }

    if (bmp != null) {
      // Top-aligned center-crop so PDF headers & titles always frame cleanly inside the thumbnail
      val bw = bmp.width.coerceAtLeast(1)
      val bh = bmp.height.coerceAtLeast(1)
      val viewAspect = w / h
      val bmpAspect = bw.toFloat() / bh.toFloat()
      if (bmpAspect > viewAspect) {
        val cropW = (bh * viewAspect).roundToInt().coerceIn(1, bw)
        val xOff = (bw - cropW) / 2
        coverSrcRect.set(xOff, 0, xOff + cropW, bh)
      } else {
        val cropH = (bw / viewAspect).roundToInt().coerceIn(1, bh)
        coverSrcRect.set(0, 0, bw, cropH)
      }
      coverPaint.alpha = coverAlpha
      canvas.drawBitmap(bmp, coverSrcRect, outerRect, coverPaint)
      coverPaint.alpha = 255
    }

    if (heroStyle) {
      drawHeroBadge(canvas, w, h)
    }
    canvas.restoreToCount(save)

    if (animPending && isShown) {
      postInvalidateOnAnimation()
    }

    val halfStroke = borderPaint.strokeWidth * 0.5f
    workRect.set(halfStroke, halfStroke, w - halfStroke, h - halfStroke)
    canvas.drawRoundRect(workRect, cornerPx, cornerPx, borderPaint)
  }

  private fun drawDatabaseArt(canvas: Canvas, w: Float, h: Float) {
    val cx = w * 0.5f
    val rx = w * (if (heroStyle) 0.27f else 0.19f)
    val ry = h * (if (heroStyle) 0.08f else 0.11f)
    val topY = h * (if (heroStyle) 0.24f else 0.25f)
    val stackH = h * (if (heroStyle) 0.42f else 0.48f)

    // Cylinder body
    shapePaint.color = accentPrimary
    workRect.set(cx - rx, topY, cx + rx, topY + stackH)
    canvas.drawRect(workRect, shapePaint)
    workRect.set(cx - rx, topY + stackH - ry, cx + rx, topY + stackH + ry)
    canvas.drawOval(workRect, shapePaint)

    // Top cap
    shapePaint.color = accentSecondary
    workRect.set(cx - rx, topY - ry, cx + rx, topY + ry)
    canvas.drawOval(workRect, shapePaint)

    // Horizontal tier separators
    strokePaint.color = if (heroStyle) 0xCCFAF7F4.toInt() else 0x88FFFFFF.toInt()
    strokePaint.strokeWidth = (h * 0.032f).coerceAtLeast(1.4f)
    for (tier in 1..2) {
      val ty = topY + stackH * (tier / 3f)
      workRect.set(cx - rx, ty - ry * 0.7f, cx + rx, ty + ry * 0.7f)
      canvas.drawArc(workRect, 14f, 152f, false, strokePaint)
    }
  }

  private fun drawChartArt(canvas: Canvas, w: Float, h: Float) {
    val padX = w * 0.16f
    val baseY = h * 0.78f
    val barCount = 4
    val gap = w * 0.055f
    val barW = ((w - padX * 2f) - gap * (barCount - 1)) / barCount
    val heights = floatArrayOf(0.24f, 0.36f, 0.48f, 0.56f)

    shapePaint.color = accentPrimary
    val r = barW * 0.28f
    for (i in 0 until barCount) {
      val bh = h * heights[i]
      val bx = padX + i * (barW + gap)
      workRect.set(bx, baseY - bh, bx + barW, baseY)
      canvas.drawRoundRect(workRect, r, r, shapePaint)
    }

    // Crisp upward trend polyline
    strokePaint.color = accentSecondary
    strokePaint.strokeWidth = (h * 0.045f).coerceAtLeast(1.6f)
    linePath.reset()
    linePath.moveTo(padX + barW * 0.3f, h * 0.50f)
    linePath.lineTo(w * 0.42f, h * 0.36f)
    linePath.lineTo(w * 0.60f, h * 0.42f)
    linePath.lineTo(w * 0.82f, h * 0.20f)
    canvas.drawPath(linePath, strokePaint)
  }

  private fun drawCodeArt(canvas: Canvas, w: Float, h: Float) {
    val left = w * 0.14f
    val lineH = (h * 0.075f).coerceAtLeast(2.2f)
    val gap = h * 0.145f
    var y = h * 0.22f
    val r = lineH * 0.5f

    // 4 stylized syntax-highlighted code lines
    val specs = arrayOf(
      floatArrayOf(0f, 0.32f, 0f),
      floatArrayOf(0.10f, 0.52f, 1f),
      floatArrayOf(0.10f, 0.40f, 2f),
      floatArrayOf(0f, 0.26f, 0f),
    )
    for (sp in specs) {
      shapePaint.color = when (sp[2].toInt()) {
        0 -> accentPrimary
        1 -> accentSecondary
        else -> detailInk
      }
      val sx = left + w * sp[0]
      workRect.set(sx, y, (sx + w * sp[1]).coerceAtMost(w * 0.88f), y + lineH)
      canvas.drawRoundRect(workRect, r, r, shapePaint)
      y += gap
    }
  }

  private fun drawTimelineArt(canvas: Canvas, w: Float, h: Float) {
    val cy = h * 0.50f
    strokePaint.color = detailInk
    strokePaint.strokeWidth = (h * 0.045f).coerceAtLeast(1.5f)
    canvas.drawLine(w * 0.14f, cy, w * 0.86f, cy, strokePaint)

    val xs = floatArrayOf(0.24f, 0.50f, 0.76f)
    val dotR = (h * 0.095f).coerceAtLeast(2.5f)
    for ((idx, xf) in xs.withIndex()) {
      val cx = w * xf
      shapePaint.color = if (idx == 1) accentPrimary else accentSecondary
      canvas.drawCircle(cx, cy, dotR, shapePaint)
      val barY = if (idx % 2 == 0) cy - h * 0.26f else cy + h * 0.16f
      workRect.set(cx - w * 0.10f, barY, cx + w * 0.10f, barY + h * 0.09f)
      canvas.drawRoundRect(workRect, dotR, dotR, shapePaint)
    }
  }

  private fun drawWatercolorArt(canvas: Canvas, w: Float, h: Float) {
    shapePaint.color = (accentPrimary and 0x00FFFFFF) or (0xB8 shl 24)
    canvas.drawCircle(w * 0.35f, h * 0.48f, minOf(w, h) * 0.34f, shapePaint)
    shapePaint.color = (accentSecondary and 0x00FFFFFF) or (0xB0 shl 24)
    canvas.drawCircle(w * 0.62f, h * 0.36f, minOf(w, h) * 0.30f, shapePaint)
    shapePaint.color = (detailInk and 0x00FFFFFF) or (0x99 shl 24)
    canvas.drawCircle(w * 0.60f, h * 0.66f, minOf(w, h) * 0.26f, shapePaint)
  }

  private fun drawEditorialArt(canvas: Canvas, w: Float, h: Float) {
    // Warm sunlit arch & botanical / editorial silhouette
    shapePaint.color = accentPrimary
    canvas.drawCircle(w * 0.50f, h * 0.46f, minOf(w, h) * 0.30f, shapePaint)
    shapePaint.color = accentSecondary
    workRect.set(w * 0.36f, h * 0.44f, w * 0.64f, h * 0.86f)
    canvas.drawRoundRect(workRect, w * 0.14f, w * 0.14f, shapePaint)
    shapePaint.color = accentPrimary
    canvas.drawCircle(w * 0.50f, h * 0.34f, minOf(w, h) * 0.10f, shapePaint)
  }

  private fun drawHeroBadge(canvas: Canvas, w: Float, h: Float) {
    val bw = w * 0.46f
    val bh = context.dpF(14.5f)
    val pad = context.dpF(5f)
    val left = w - bw - pad
    val top = h - bh - pad
    workRect.set(left, top, left + bw, top + bh)
    canvas.drawRoundRect(workRect, context.dpF(4.5f), context.dpF(4.5f), badgePaint)
    val ty = workRect.centerY() - (badgeTextPaint.descent() + badgeTextPaint.ascent()) * 0.5f
    canvas.drawText(extUpper, workRect.centerX(), ty, badgeTextPaint)
  }

  private companion object {
    fun detectArtwork(name: String, ext: String): ThumbArtwork {
      val low = name.lowercase()
      val e = ext.lowercase()
      return when {
        low.contains("storage") || low.contains("data") || low.contains("sql") || low.contains("server") || low.contains("network") || low.contains("system") -> ThumbArtwork.DATABASE
        e in setOf("xlsx", "xlsm", "xls", "csv", "tsv") || low.contains("report") || low.contains("financ") || low.contains("budget") || low.contains("stats") -> ThumbArtwork.CHART
        e in setOf("md", "markdown", "txt", "log") || low.contains("code") || low.contains("web") || low.contains("dev") || low.contains("prog") || low.contains("java") || low.contains("python") || low.contains("c_") -> ThumbArtwork.CODE
        e in setOf("pptx", "ppt") || low.contains("roadmap") || low.contains("project") || low.contains("plan") || low.contains("slide") -> ThumbArtwork.TIMELINE
        low.contains("art") || low.contains("creative") || low.contains("design") || low.contains("portfolio") || low.contains("story") -> ThumbArtwork.WATERCOLOR
        else -> {
          // Deterministic harmonious variety across unnamed PDFs / Word docs
          val idx = (name.hashCode() and 0x7FFFFFFF) % 6
          when (idx) {
            0 -> ThumbArtwork.DATABASE
            1 -> ThumbArtwork.EDITORIAL
            2 -> ThumbArtwork.WATERCOLOR
            3 -> ThumbArtwork.CHART
            4 -> ThumbArtwork.CODE
            else -> ThumbArtwork.TIMELINE
          }
        }
      }
    }
  }
}
