package com.rhreader.app.pdf

import android.graphics.Bitmap
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Pure-Kotlin, low-memory Smart Dark Mode processor for rasterized PDF pages:
 * 1. Leaves already-dark PDFs (dark slides/notes) 100% untouched.
 * 2. Leaves full-bleed color photos/covers/comics un-inverted (gentle 96% dim).
 * 3. Detects embedded photos & raster figures via single-pass adaptive paper-color block analysis + BFS,
 *    preserving true colors with pixel-exact halo-free boundaries and caption protection.
 * 4. Applies exact HSL hue-preserving lightness reflection to text, paper, and vector graphics
 *    so white paper becomes obsidian (#0E1016), black ink becomes soft off-white, and colored
 *    headings/diagrams retain their true hue.
 *
 * Uses horizontal strip buffers (~250-500 KB) so max-zoom pages never cause GC spikes or OOM.
 */
internal object PdfDarkModeProcessor {
  private const val STRIP_ROWS = 64
  private const val CELL_TEXT: Byte = 0
  private const val CELL_RIM: Byte = 1
  private const val CELL_CORE: Byte = 2
  private const val CELL_EXT_RING: Byte = 3

  fun applyInPlace(bitmap: Bitmap) {
    val width = bitmap.width
    val height = bitmap.height
    if (width < 8 || height < 8 || !bitmap.isMutable) return

    // Fast path: zero-copy C11 + ARM64/ARMv7 NEON JNI kernel (~2-4 ms at max zoom).
    if (NativeDarkMode.isAvailable) {
      val handled =
        try {
          NativeDarkMode.applySmartDarkMode(bitmap)
        } catch (_: Throwable) {
          false
        }
      if (handled) return
    }

    val rowBuf = IntArray(width)

    // Pass 1: Single buffered coarse sample (~2,000-3,500 px) — zero repeat JNI getPixels calls.
    val sampleStep = maxOf(1, minOf(width, height) / 32)
    val estSamples = ((width + sampleStep - 1) / sampleStep) * ((height + sampleStep - 1) / sampleStep)
    val samples = IntArray(estSamples.coerceAtLeast(1))
    val lumaHist = IntArray(256)
    var sampleCount = 0
    var satCount = 0
    var midCount = 0

    var sy = 0
    while (sy < height) {
      bitmap.getPixels(rowBuf, 0, width, 0, sy, width, 1)
      var sx = 0
      while (sx < width) {
        val px = rowBuf[sx]
        if (sampleCount < samples.size) samples[sampleCount] = px
        val r = (px ushr 16) and 0xFF
        val g = (px ushr 8) and 0xFF
        val b = px and 0xFF
        val luma = (r * 77 + g * 150 + b * 29) ushr 8
        val mx = maxOf(r, maxOf(g, b))
        val mn = minOf(r, minOf(g, b))
        lumaHist[luma]++
        if (mx - mn >= 28) satCount++
        if (luma in 32..220) midCount++
        sampleCount++
        sx += sampleStep
      }
      sy += sampleStep
    }
    if (sampleCount == 0) return

    val p75Luma = histogramPercentile(lumaHist, sampleCount, 75)
    // Already-dark page (e.g. dark presentation slide) -> do NOT invert!
    if (p75Luma < 95) return

    val usableSamples = minOf(sampleCount, samples.size)
    var brightR = 0L
    var brightG = 0L
    var brightB = 0L
    var brightCnt = 0
    for (i in 0 until usableSamples) {
      val px = samples[i]
      val r = (px ushr 16) and 0xFF
      val g = (px ushr 8) and 0xFF
      val b = px and 0xFF
      val luma = (r * 77 + g * 150 + b * 29) ushr 8
      if (luma >= p75Luma) {
        brightR += r
        brightG += g
        brightB += b
        brightCnt++
      }
    }
    val bgR = if (brightCnt > 0) (brightR / brightCnt).toInt() else 255
    val bgG = if (brightCnt > 0) (brightG / brightCnt).toInt() else 255
    val bgB = if (brightCnt > 0) (brightB / brightCnt).toInt() else 255
    val bgSat = maxOf(bgR, maxOf(bgG, bgB)) - minOf(bgR, minOf(bgG, bgB))

    var paperCount = 0
    for (i in 0 until usableSamples) {
      val px = samples[i]
      val r = (px ushr 16) and 0xFF
      val g = (px ushr 8) and 0xFF
      val b = px and 0xFF
      if (abs(r - bgR) <= 22 && abs(g - bgG) <= 22 && abs(b - bgB) <= 22) {
        paperCount++
      }
    }

    val paperFrac = paperCount.toFloat() / usableSamples.toFloat()
    val colorFrac = satCount.toFloat() / sampleCount.toFloat()
    val midFrac = midCount.toFloat() / sampleCount.toFloat()

    // Check outer 6% margins for decorative colored frames (certificates, posters, covers).
    var edgeTotal = 0
    var edgeColored = 0
    val mxLim = width / 16
    val myLim = height / 16
    var ey = 0
    while (ey < height) {
      val yEdge = ey <= myLim || ey + myLim >= height
      bitmap.getPixels(rowBuf, 0, width, 0, ey, width, 1)
      var ex = 0
      while (ex < width) {
        if (yEdge || ex <= mxLim || ex + mxLim >= width) {
          val px = rowBuf[ex]
          val r = (px ushr 16) and 0xFF
          val g = (px ushr 8) and 0xFF
          val b = px and 0xFF
          edgeTotal++
          if (maxOf(r, maxOf(g, b)) - minOf(r, minOf(g, b)) >= 18) edgeColored++
        }
        ex += sampleStep
      }
      ey += sampleStep
    }
    val edgeColorFrac = if (edgeTotal > 0) edgeColored.toFloat() / edgeTotal.toFloat() else 0f

    // Full-bleed photo, colored certificate, poster, or cover -> preserve true colors (gentle 96% dim).
    if ((bgSat > 16 && colorFrac > 0.12f) ||
      (edgeColorFrac > 0.28f && colorFrac > 0.12f) ||
      ((paperFrac < 0.35f || bgSat > 36) && (colorFrac > 0.18f || midFrac > 0.68f))
    ) {
      dimFullPageInPlace(bitmap, width, height)
      return
    }

    // Pass 2: Coarse block-grid embedded image/photo detector.
    val block = maxOf(12, width / 64)
    val gw = (width + block - 1) / block
    val gh = (height + block - 1) / block
    val totalCells = gw * gh
    val grid = BooleanArray(totalCells)
    val blockSat = IntArray(totalCells)
    val blockLumaMask = IntArray(totalCells)
    val blockAvgLuma = IntArray(totalCells)
    val blockTrueMid = IntArray(totalCells)

    val subRows = IntArray(4)
    val patchBuf = IntArray(width * 4)

    for (gy in 0 until gh) {
      val y0 = gy * block
      val y1 = minOf(height - 1, y0 + block - 1)
      val ySpan = (y1 - y0).coerceAtLeast(0)
      subRows[0] = y0
      subRows[1] = y0 + (ySpan / 3)
      subRows[2] = y0 + ((ySpan * 2) / 3)
      subRows[3] = y1

      for (sr in 0 until 4) {
        bitmap.getPixels(patchBuf, sr * width, width, 0, subRows[sr], width, 1)
      }

      for (gx in 0 until gw) {
        val x0 = gx * block
        val x1 = minOf(width - 1, x0 + block - 1)
        val xSpan = (x1 - x0).coerceAtLeast(0)
        val xs0 = x0
        val xs1 = x0 + (xSpan / 3)
        val xs2 = x0 + ((xSpan * 2) / 3)
        val xs3 = x1

        var nonPaper = 0
        var colorful = 0
        var trueMid = 0
        var midTone = 0
        var veryDark = 0
        var brightPastel = 0
        var lumaSum = 0
        var lumaMask = 0

        for (sr in 0 until 4) {
          val base = sr * width
          for (sc in 0 until 4) {
            val sx = when (sc) {
              0 -> xs0
              1 -> xs1
              2 -> xs2
              else -> xs3
            }
            val px = patchBuf[base + sx]
            val r = (px ushr 16) and 0xFF
            val g = (px ushr 8) and 0xFF
            val b = px and 0xFF
            val mx = maxOf(r, maxOf(g, b))
            val mn = minOf(r, minOf(g, b))
            val luma = (r * 77 + g * 150 + b * 29) ushr 8

            if (abs(r - bgR) > 22 || abs(g - bgG) > 22 || abs(b - bgB) > 22) {
              nonPaper++
            }
            if (mx - mn >= 22) colorful++
            if (luma in 50..226) trueMid++
            if (luma in 20..236) midTone++
            if (luma < 56) veryDark++
            if (luma > 226) brightPastel++
            lumaSum += luma
            lumaMask = lumaMask or (1 shl (luma ushr 5))
          }
        }

        if (nonPaper < 11) continue
        val avgL = lumaSum ushr 4

        // Bimodal text-on-pastel guard: bright uniform pastel (>226) + dark ink with near-zero midtones.
        if (brightPastel >= 9 && trueMid <= 1) continue

        val idx = gy * gw + gx
        blockSat[idx] = colorful
        blockLumaMask[idx] = lumaMask
        blockAvgLuma[idx] = avgL
        blockTrueMid[idx] = trueMid

        if ((colorful >= 5 && midTone >= 6) ||
          (midTone >= 11 && avgL <= 205) ||
          (veryDark >= 12 && nonPaper >= 14)
        ) {
          grid[idx] = true
        }
      }
    }

    // Pass 3: Connected components (BFS) to keep real embedded photos & discard tiny text/icon noise.
    val visited = BooleanArray(totalCells)
    val keepMask = BooleanArray(totalCells)
    val queue = IntArray(totalCells)
    var hasKeptRegions = false

    for (start in 0 until totalCells) {
      if (!grid[start] || visited[start]) continue
      var qHead = 0
      var qTail = 0
      queue[qTail++] = start
      visited[start] = true

      var minX = start % gw
      var maxX = minX
      var minY = start / gw
      var maxY = minY
      var satSum = 0
      var lumaSum = 0
      var lumaMask = 0
      var midSum = 0

      while (qHead < qTail) {
        val cur = queue[qHead++]
        val cy = cur / gw
        val cx = cur % gw
        satSum += blockSat[cur]
        lumaSum += blockAvgLuma[cur]
        lumaMask = lumaMask or blockLumaMask[cur]
        midSum += blockTrueMid[cur]

        if (cx < minX) minX = cx
        if (cx > maxX) maxX = cx
        if (cy < minY) minY = cy
        if (cy > maxY) maxY = cy

        if (cx > 0) {
          val n = cur - 1
          if (grid[n] && !visited[n]) { visited[n] = true; queue[qTail++] = n }
        }
        if (cx + 1 < gw) {
          val n = cur + 1
          if (grid[n] && !visited[n]) { visited[n] = true; queue[qTail++] = n }
        }
        if (cy > 0) {
          val n = cur - gw
          if (grid[n] && !visited[n]) { visited[n] = true; queue[qTail++] = n }
        }
        if (cy + 1 < gh) {
          val n = cur + gw
          if (grid[n] && !visited[n]) { visited[n] = true; queue[qTail++] = n }
        }
      }

      val cnt = qTail
      val bw = maxX - minX + 1
      val bh = maxY - minY + 1
      if (cnt < 10 || bw < 3 || bh < 3) continue
      if (cnt > (totalCells * 88) / 100 && colorFrac < 0.12f) continue

      val distinctBuckets = Integer.bitCount(lumaMask)
      val avgCompLuma = lumaSum / cnt
      val avgCompSat = satSum.toFloat() / cnt.toFloat()
      val avgTrueMid = midSum.toFloat() / cnt.toFloat()

      // Reject flat bright pastel boxes & flat monochrome gray text boxes; keep all real photos & portraits.
      if (avgCompLuma > 220 && avgTrueMid < 2.0f) continue
      if (avgCompSat < 3.0f && distinctBuckets < 3 && avgCompLuma > 85) continue

      hasKeptRegions = true
      if (cnt * 100 >= bw * bh * 55) {
        for (ry in minY..maxY) {
          val rowBase = ry * gw
          for (rx in minX..maxX) keepMask[rowBase + rx] = true
        }
      } else {
        for (k in 0 until cnt) keepMask[queue[k]] = true
      }
    }

    // Build halo-free boundary map: CORE (100% preserved), RIM (paper margin cleaned), EXT_RING (photo straddle preserved, black captions inverted).
    val cellType = if (hasKeptRegions) ByteArray(totalCells) else null
    if (cellType != null) {
      for (gy in 0 until gh) {
        val rowBase = gy * gw
        for (gx in 0 until gw) {
          val idx = rowBase + gx
          if (keepMask[idx]) {
            val isEdge =
              gy == 0 || !keepMask[idx - gw] ||
                gy == gh - 1 || !keepMask[idx + gw] ||
                gx == 0 || !keepMask[idx - 1] ||
                gx == gw - 1 || !keepMask[idx + 1]
            cellType[idx] = if (isEdge) CELL_RIM else CELL_CORE
          } else {
            var touchesKeep = false
            val yStart = maxOf(0, gy - 1)
            val yEnd = minOf(gh - 1, gy + 1)
            val xStart = maxOf(0, gx - 1)
            val xEnd = minOf(gw - 1, gx + 1)
            outer@ for (ny in yStart..yEnd) {
              val nBase = ny * gw
              for (nx in xStart..xEnd) {
                if (keepMask[nBase + nx]) {
                  touchesKeep = true
                  break@outer
                }
              }
            }
            if (touchesKeep) cellType[idx] = CELL_EXT_RING
          }
        }
      }
    }

    // Pass 4: Strip-based pixel transform (~500 KB buffer, zero per-pixel allocations).
    val stripBuf = IntArray(width * minOf(STRIP_ROWS, height))
    var y = 0
    while (y < height) {
      val rows = minOf(STRIP_ROWS, height - y)
      bitmap.getPixels(stripBuf, 0, width, 0, y, width, rows)

      for (row in 0 until rows) {
        val py = y + row
        val gyBase = (py / block) * gw
        val off = row * width

        if (cellType == null) {
          for (x in 0 until width) {
            stripBuf[off + x] = invertLightnessPreserveHue(stripBuf[off + x])
          }
        } else {
          var gx = 0
          var x = 0
          while (x < width) {
            val endX = minOf(width, x + block)
            when (cellType[gyBase + gx]) {
              CELL_CORE -> {
                for (pxIdx in (off + x) until (off + endX)) {
                  stripBuf[pxIdx] = dimTrueColor(stripBuf[pxIdx])
                }
              }
              CELL_RIM -> {
                for (pxIdx in (off + x) until (off + endX)) {
                  val px = stripBuf[pxIdx]
                  val r = (px ushr 16) and 0xFF
                  val g = (px ushr 8) and 0xFF
                  val b = px and 0xFF
                  val isPaper = abs(r - bgR) <= 14 && abs(g - bgG) <= 14 && abs(b - bgB) <= 14
                  stripBuf[pxIdx] = if (isPaper) invertLightnessPreserveHue(px) else dimTrueColor(px)
                }
              }
              CELL_EXT_RING -> {
                for (pxIdx in (off + x) until (off + endX)) {
                  val px = stripBuf[pxIdx]
                  val r = (px ushr 16) and 0xFF
                  val g = (px ushr 8) and 0xFF
                  val b = px and 0xFF
                  val isPaper = abs(r - bgR) <= 14 && abs(g - bgG) <= 14 && abs(b - bgB) <= 14
                  val mx = maxOf(r, maxOf(g, b))
                  val mn = minOf(r, minOf(g, b))
                  val luma = (r * 77 + g * 150 + b * 29) ushr 8
                  val isNeutralBlackInk = luma < 52 && (mx - mn) < 18
                  stripBuf[pxIdx] =
                    if (isPaper || isNeutralBlackInk) invertLightnessPreserveHue(px) else dimTrueColor(px)
                }
              }
              else -> {
                for (pxIdx in (off + x) until (off + endX)) {
                  stripBuf[pxIdx] = invertLightnessPreserveHue(stripBuf[pxIdx])
                }
              }
            }
            x = endX
            gx++
          }
        }
      }

      bitmap.setPixels(stripBuf, 0, width, 0, y, width, rows)
      y += rows
    }
  }

  private fun dimFullPageInPlace(bitmap: Bitmap, width: Int, height: Int) {
    val stripBuf = IntArray(width * minOf(STRIP_ROWS, height))
    var y = 0
    while (y < height) {
      val rows = minOf(STRIP_ROWS, height - y)
      bitmap.getPixels(stripBuf, 0, width, 0, y, width, rows)
      val count = width * rows
      for (i in 0 until count) {
        stripBuf[i] = dimTrueColor(stripBuf[i])
      }
      bitmap.setPixels(stripBuf, 0, width, 0, y, width, rows)
      y += rows
    }
  }

  private fun histogramPercentile(hist: IntArray, total: Int, pct: Int): Int {
    val target = (total * pct) / 100
    var acc = 0
    for (i in 0..255) {
      acc += hist[i]
      if (acc >= target) return i
    }
    return 255
  }

  /**
   * Exact HSL lightness reflection (`L' = 1 - L`) preserving 100% of Hue and Chroma,
   * mapped into a sleek obsidian dark surface (#0E1016 .. #EEF0F8).
   */
  internal fun invertLightnessPreserveHue(argb: Int): Int {
    val r = (argb ushr 16) and 0xFF
    val g = (argb ushr 8) and 0xFF
    val b = argb and 0xFF
    val mx = maxOf(r, maxOf(g, b))
    val mn = minOf(r, minOf(g, b))
    val delta = 255 - (mx + mn)
    val nr = 14 + (((r + delta) * 224) ushr 8)
    val ng = 16 + (((g + delta) * 224) ushr 8)
    val nb = 22 + (((b + delta) * 226) ushr 8)
    return (0xFF shl 24) or (nr shl 16) or (ng shl 8) or nb
  }

  /** Gentle 96% brightness attenuation for preserved photos with zero color inversion. */
  internal fun dimTrueColor(argb: Int): Int {
    val r = (((argb ushr 16) and 0xFF) * 246) ushr 8
    val g = (((argb ushr 8) and 0xFF) * 246) ushr 8
    val b = ((argb and 0xFF) * 246) ushr 8
    return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
  }

  // Exact gamma 1.18 visual-comfort Paper Mode LUTs (#FFFFFF -> #F4EDE0, #000000 -> #26211D).
  private val paperLutR = IntArray(256) { c ->
    (38.0 + 206.0 * (c / 255.0).pow(1.18)).roundToInt().coerceIn(0, 255)
  }
  private val paperLutG = IntArray(256) { c ->
    (33.0 + 204.0 * (c / 255.0).pow(1.18)).roundToInt().coerceIn(0, 255)
  }
  private val paperLutB = IntArray(256) { c ->
    (29.0 + 195.0 * (c / 255.0).pow(1.18)).roundToInt().coerceIn(0, 255)
  }

  internal fun mapPaperPixel(argb: Int): Int {
    val r = paperLutR[(argb ushr 16) and 0xFF]
    val g = paperLutG[(argb ushr 8) and 0xFF]
    val b = paperLutB[argb and 0xFF]
    return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
  }

  /**
   * Applies gamma-1.18 visual-comfort Paper Mode in-place (C11 JNI fast path + pure-Kotlin fallback).
   * Leaves dark-background pages untouched; remaps light pages to warm #F4EDE0 paper & #26211D ink.
   */
  fun applyPaperModeInPlace(bitmap: Bitmap) {
    val width = bitmap.width
    val height = bitmap.height
    if (width < 8 || height < 8 || !bitmap.isMutable) return

    if (NativeDarkMode.isAvailable) {
      val handled =
        try {
          NativeDarkMode.applyPaperMode(bitmap)
        } catch (_: Throwable) {
          false
        }
      if (handled) return
    }

    val sampleStep = maxOf(1, minOf(width, height) / 24)
    val rowBuf = IntArray(width)
    val lumaHist = IntArray(256)
    var samples = 0
    var sy = 0
    while (sy < height) {
      bitmap.getPixels(rowBuf, 0, width, 0, sy, width, 1)
      var sx = 0
      while (sx < width) {
        val px = rowBuf[sx]
        val r = (px ushr 16) and 0xFF
        val g = (px ushr 8) and 0xFF
        val b = px and 0xFF
        lumaHist[(r * 77 + g * 150 + b * 29) ushr 8]++
        samples++
        sx += sampleStep
      }
      sy += sampleStep
    }
    if (samples == 0 || histogramPercentile(lumaHist, samples, 75) < 110) return

    val stripBuf = IntArray(width * minOf(STRIP_ROWS, height))
    var y = 0
    while (y < height) {
      val rows = minOf(STRIP_ROWS, height - y)
      bitmap.getPixels(stripBuf, 0, width, 0, y, width, rows)
      val count = width * rows
      for (i in 0 until count) {
        stripBuf[i] = mapPaperPixel(stripBuf[i])
      }
      bitmap.setPixels(stripBuf, 0, width, 0, y, width, rows)
      y += rows
    }
  }

  /**
   * Ultra-fast (< 0.35 ms) 4-sided empty-margin detector for seamless Paper Mode auto-crop.
   * Returns [leftFrac, topFrac, rightFrac, bottomFrac] in 0f..1f when safe uniform light margins
   * are found, or null on dark/colored/full-bleed slides or sparse title pages.
   */
  fun detectContentCrop(bitmap: Bitmap): FloatArray? {
    val w = bitmap.width
    val h = bitmap.height
    if (w < 64 || h < 64 || bitmap.isRecycled) return null

    // Probe 4 corner pixels to confirm light uniform outer margins (never crop dark/colored slides).
    val corners = intArrayOf(
      bitmap.getPixel(2, 2),
      bitmap.getPixel(w - 3, 2),
      bitmap.getPixel(2, h - 3),
      bitmap.getPixel(w - 3, h - 3),
    )
    var bgLumaSum = 0
    for (c in corners) {
      val r = (c ushr 16) and 0xFF
      val g = (c ushr 8) and 0xFF
      val b = c and 0xFF
      val mx = maxOf(r, maxOf(g, b))
      val mn = minOf(r, minOf(g, b))
      val luma = (r * 77 + g * 150 + b * 29) ushr 8
      if (luma < 228 || (mx - mn) > 20) return null
      bgLumaSum += luma
    }
    val bgLuma = bgLumaSum ushr 2
    val inkThreshold = bgLuma - 18

    val rowBuf = IntArray(w)
    val yStart = (h * 0.02f).roundToInt().coerceAtLeast(1)
    val yEnd = (h * 0.98f).roundToInt().coerceAtMost(h - 1)
    val stepY = maxOf(6, (yEnd - yStart) / 56)
    var minX = w
    var maxX = -1
    var minY = h
    var maxY = -1

    var y = yStart
    while (y < yEnd) {
      bitmap.getPixels(rowBuf, 0, w, 0, y, w, 1)
      var rowHasInk = false
      var x = 0
      while (x < w) {
        val px = rowBuf[x]
        val r = (px ushr 16) and 0xFF
        val g = (px ushr 8) and 0xFF
        val b = px and 0xFF
        val luma = (r * 77 + g * 150 + b * 29) ushr 8
        val sat = maxOf(r, maxOf(g, b)) - minOf(r, minOf(g, b))
        if (luma < inkThreshold || sat > 22) {
          rowHasInk = true
          if (x < minX) minX = x
          break
        }
        x += 2
      }
      if (rowHasInk) {
        if (y < minY) minY = y
        if (y > maxY) maxY = y
        var rx = w - 1
        while (rx > maxX) {
          val px = rowBuf[rx]
          val r = (px ushr 16) and 0xFF
          val g = (px ushr 8) and 0xFF
          val b = px and 0xFF
          val luma = (r * 77 + g * 150 + b * 29) ushr 8
          val sat = maxOf(r, maxOf(g, b)) - minOf(r, minOf(g, b))
          if (luma < inkThreshold || sat > 22) {
            maxX = rx
            break
          }
          rx -= 2
        }
      }
      y += stepY
    }

    if (maxX <= minX || maxY <= minY) return null
    val rawLeft = minX.toFloat() / w.toFloat()
    val rawRight = (maxX + 1).toFloat() / w.toFloat()
    val rawTop = (minY - stepY).coerceAtLeast(0).toFloat() / h.toFloat()
    val rawBottom = (maxY + stepY).coerceAtMost(h).toFloat() / h.toFloat()

    // Keep clean 2% horizontal & 2.5% vertical cushion; cap trim conservatively so titles/headers stay intact.
    val safeLeft = (rawLeft - 0.02f).coerceIn(0f, 0.20f)
    val safeRight = (rawRight + 0.02f).coerceIn(0.80f, 1f)
    val safeTop = (rawTop - 0.025f).coerceIn(0f, 0.14f)
    val safeBottom = (rawBottom + 0.025f).coerceIn(0.86f, 1f)

    val hSpan = safeRight - safeLeft
    val vSpan = safeBottom - safeTop
    // Skip sparse cover/title pages (content occupying <55% width or <40% height)
    if (hSpan < 0.58f || vSpan < 0.45f) return null
    if ((1f - hSpan) < 0.04f && (1f - vSpan) < 0.04f) return null
    return floatArrayOf(safeLeft, safeTop, safeRight, safeBottom)
  }
}
