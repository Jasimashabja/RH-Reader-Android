package com.rhreader.app.pdf

import android.graphics.Bitmap
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Pure-Kotlin, low-memory Smart Dark Mode & Visual-Comfort Paper Mode processor for rasterized PDF pages:
 * 1. Leaves already-dark PDFs (dark slides/notes) 100% untouched.
 * 2. Leaves full-bleed color photos/covers/comics un-inverted (gentle 96% dim).
 * 3. Detects embedded photos & figures via dual-tier block analysis:
 *      - High-precision photo seed BFS (rejects flat pastel/gray code & callout boxes).
 *      - Contiguous off-paper backdrop growth (preserves studio walls & overlaid photo text cleanly).
 *      - Solid rectangle reconstruction + enclosed hole fill + pixel-exact straight edge snapping.
 * 4. Applies exact HSL hue-preserving lightness reflection to text, paper, and vector graphics
 *    so white paper becomes obsidian (#0E1016) and colored headings/diagrams retain their true hue.
 */
internal object PdfDarkModeProcessor {
  private const val STRIP_ROWS = 64
  private const val CELL_TEXT: Byte = 0
  private const val CELL_RIM: Byte = 1
  private const val CELL_CORE: Byte = 2
  private const val CELL_EXT_RING: Byte = 3
  private const val MAX_PHOTO_RECTS = 32

  private data class PhotoRect(
    var x0: Int,
    var y0: Int,
    var x1: Int,
    var y1: Int,
  )

  fun applyInPlace(bitmap: Bitmap) {
    val width = bitmap.width
    val height = bitmap.height
    if (bitmap.isRecycled || width < 8 || height < 8 || !bitmap.isMutable) return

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

    // Pass 1 (Fused): Independent X/Y sampling (~1,024 samples on ANY aspect ratio, zero repeat getPixels).
    val stepX = maxOf(1, width / 32)
    val stepY = maxOf(1, height / 32)
    val mxLim = width / 16
    val myLim = height / 16
    val estSamples = ((width + stepX - 1) / stepX) * ((height + stepY - 1) / stepY)
    val samples = IntArray(estSamples.coerceIn(1, 4096))
    val lumaHist = IntArray(256)
    var sampleCount = 0
    var satCount = 0
    var midCount = 0
    var edgeTotal = 0
    var edgeColored = 0

    var sy = 0
    while (sy < height) {
      val yEdge = sy <= myLim || sy + myLim >= height
      bitmap.getPixels(rowBuf, 0, width, 0, sy, width, 1)
      var sx = 0
      while (sx < width) {
        val px = rowBuf[sx]
        if (sampleCount < samples.size) samples[sampleCount] = px
        val r = (px ushr 16) and 0xFF
        val g = (px ushr 8) and 0xFF
        val b = px and 0xFF
        val luma = (r * 77 + g * 150 + b * 29) ushr 8
        val sat = maxOf(r, maxOf(g, b)) - minOf(r, minOf(g, b))
        lumaHist[luma]++
        if (sat >= 28) satCount++
        if (luma in 32..220) midCount++
        if (yEdge || sx <= mxLim || sx + mxLim >= width) {
          edgeTotal++
          if (sat >= 18) edgeColored++
        }
        sampleCount++
        sx += stepX
      }
      sy += stepY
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
    val edgeColorFrac = if (edgeTotal > 0) edgeColored.toFloat() / edgeTotal.toFloat() else 0f

    // Full-bleed photo, colored certificate, poster, or cover -> preserve true colors (gentle 96% dim).
    if ((bgSat > 16 && colorFrac > 0.12f) ||
      (edgeColorFrac > 0.28f && colorFrac > 0.12f) ||
      ((paperFrac < 0.35f || bgSat > 36) && (colorFrac > 0.18f || midFrac > 0.68f))
    ) {
      dimFullPageInPlace(bitmap, width, height)
      return
    }

    // Pass 2: Coarse block-grid embedded image/photo + subtle off-paper backdrop detector.
    val block = maxOf(12, width / 64)
    val gw = (width + block - 1) / block
    val gh = (height + block - 1) / block
    val totalCells = gw * gh
    val grid = BooleanArray(totalCells)
    val offPaperBg = BooleanArray(totalCells)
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
        var offPaperPx = 0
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
            val dr = abs(r - bgR)
            val dg = abs(g - bgG)
            val db = abs(b - bgB)

            if (dr >= 7 || dg >= 7 || db >= 7) offPaperPx++
            if (dr > 22 || dg > 22 || db > 22) nonPaper++
            if (mx - mn >= 22) colorful++
            if (luma in 50..226) trueMid++
            if (luma in 20..236) midTone++
            if (luma < 56) veryDark++
            if (luma > 226) brightPastel++
            lumaSum += luma
            lumaMask = lumaMask or (1 shl (luma ushr 5))
          }
        }

        val idx = gy * gw + gx
        val paperPx = 16 - offPaperPx
        if (offPaperPx >= 12 && !(paperPx >= 5 && veryDark >= 2 && colorful == 0)) {
          offPaperBg[idx] = true
        }

        if (nonPaper < 11) continue
        if (brightPastel >= 9 && trueMid <= 1) continue

        val avgL = lumaSum ushr 4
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

    // Pass 3a: Connected components (BFS) on photo seeds (rejects flat pastel/gray text boxes).
    val visited = BooleanArray(totalCells)
    val seedMask = BooleanArray(totalCells)
    val queue = IntArray(totalCells)
    var hasSeeds = false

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

      if (avgCompLuma > 220 && avgTrueMid < 2.0f) continue
      if (avgCompSat < 3.0f && distinctBuckets < 3 && avgCompLuma > 85) continue

      hasSeeds = true
      for (k in 0 until cnt) seedMask[queue[k]] = true
    }

    // Fast path: pure text/vector page
    if (!hasSeeds) {
      val stripBuf = IntArray(width * minOf(STRIP_ROWS, height))
      var y = 0
      while (y < height) {
        val rows = minOf(STRIP_ROWS, height - y)
        bitmap.getPixels(stripBuf, 0, width, 0, y, width, rows)
        val count = width * rows
        for (i in 0 until count) stripBuf[i] = invertLightnessPreserveHue(stripBuf[i])
        bitmap.setPixels(stripBuf, 0, width, 0, y, width, rows)
        y += rows
      }
      return
    }

    // Pass 3b: Grow confirmed seeds across contiguous off-paper photo backdrops + reconstruct solid rects.
    val growVisited = BooleanArray(totalCells)
    val keepMask = BooleanArray(totalCells)
    val gridRects = ArrayList<PhotoRect>(8)
    var hasIrregular = false

    for (start in 0 until totalCells) {
      if (!seedMask[start] || growVisited[start]) continue
      var qHead = 0
      var qTail = 0
      queue[qTail++] = start
      growVisited[start] = true

      var minX = start % gw
      var maxX = minX
      var minY = start / gw
      var maxY = minY
      var sMinX = minX; var sMaxX = minX; var sMinY = minY; var sMaxY = minY
      var seedCnt = 0

      while (qHead < qTail) {
        val cur = queue[qHead++]
        val cy = cur / gw
        val cx = cur % gw
        if (cx < minX) minX = cx
        if (cx > maxX) maxX = cx
        if (cy < minY) minY = cy
        if (cy > maxY) maxY = cy
        if (seedMask[cur]) {
          seedCnt++
          if (cx < sMinX) sMinX = cx
          if (cx > sMaxX) sMaxX = cx
          if (cy < sMinY) sMinY = cy
          if (cy > sMaxY) sMaxY = cy
        }

        if (cx > 0) {
          val n = cur - 1
          if ((seedMask[n] || grid[n] || offPaperBg[n]) && !growVisited[n]) {
            growVisited[n] = true; queue[qTail++] = n
          }
        }
        if (cx + 1 < gw) {
          val n = cur + 1
          if ((seedMask[n] || grid[n] || offPaperBg[n]) && !growVisited[n]) {
            growVisited[n] = true; queue[qTail++] = n
          }
        }
        if (cy > 0) {
          val n = cur - gw
          if ((seedMask[n] || grid[n] || offPaperBg[n]) && !growVisited[n]) {
            growVisited[n] = true; queue[qTail++] = n
          }
        }
        if (cy + 1 < gh) {
          val n = cur + gw
          if ((seedMask[n] || grid[n] || offPaperBg[n]) && !growVisited[n]) {
            growVisited[n] = true; queue[qTail++] = n
          }
        }
      }

      val grownCnt = qTail
      val runaway = (grownCnt > (totalCells * 85) / 100 && colorFrac < 0.12f)
      if (runaway) {
        val sbw = sMaxX - sMinX + 1
        val sbh = sMaxY - sMinY + 1
        if (seedCnt * 100 >= sbw * sbh * 45 && gridRects.size < MAX_PHOTO_RECTS) {
          gridRects.add(PhotoRect(sMinX, sMinY, sMaxX, sMaxY))
        } else {
          hasIrregular = true
          for (k in 0 until grownCnt) {
            if (seedMask[queue[k]]) keepMask[queue[k]] = true
          }
        }
        continue
      }

      val bw = maxX - minX + 1
      val bh = maxY - minY + 1
      if (grownCnt * 100 >= bw * bh * 40 && gridRects.size < MAX_PHOTO_RECTS) {
        gridRects.add(PhotoRect(minX, minY, maxX, maxY))
      } else {
        hasIrregular = true
        for (k in 0 until grownCnt) keepMask[queue[k]] = true
        for (ry in (minY + 1) until maxY) {
          val rb = ry * gw
          var firstX = maxX + 1
          var lastX = minX
          for (rx in minX..maxX) {
            if (keepMask[rb + rx]) {
              if (firstX > maxX) firstX = rx
              lastX = rx
            }
          }
          if (firstX < lastX) {
            for (rx in (firstX + 1) until lastX) {
              if (!keepMask[rb + rx]) {
                var hasAbove = false
                var hasBelow = false
                for (ay in minY until ry) {
                  if (keepMask[ay * gw + rx]) { hasAbove = true; break }
                }
                if (hasAbove) {
                  for (by in (ry + 1)..maxY) {
                    if (keepMask[by * gw + rx]) { hasBelow = true; break }
                  }
                }
                if (hasAbove && hasBelow) keepMask[rb + rx] = true
              }
            }
          }
        }
      }
    }

    // Merge strictly overlapping grid rectangles before pixel snapping.
    var mergedAny = true
    while (mergedAny && gridRects.size > 1) {
      mergedAny = false
      outerMerge@ for (i in gridRects.indices) {
        for (j in (i + 1) until gridRects.size) {
          val a = gridRects[i]
          val b = gridRects[j]
          if (a.x0 <= b.x1 && b.x0 <= a.x1 && a.y0 <= b.y1 && b.y0 <= a.y1) {
            a.x0 = minOf(a.x0, b.x0)
            a.y0 = minOf(a.y0, b.y0)
            a.x1 = maxOf(a.x1, b.x1)
            a.y1 = maxOf(a.y1, b.y1)
            gridRects.removeAt(j)
            mergedAny = true
            break@outerMerge
          }
        }
      }
    }

    // Snap each solid photo rectangle to exact 1-pixel straight boundaries + compute adaptive night dim.
    val pxRects = ArrayList<PhotoRect>(gridRects.size)
    val pxDimMul = IntArray(gridRects.size)
    for ((ri, gr) in gridRects.withIndex()) {
      val snapped = snapPhotoRect(bitmap, rowBuf, width, height, block, bgR, bgG, bgB, gr)
      pxRects.add(snapped)
      pxDimMul[ri] = computeRectDimFactor(bitmap, rowBuf, snapped)
    }

    // Build halo-free cell map only when irregular non-rectangular shapes also exist.
    val cellType = if (hasIrregular) ByteArray(totalCells) else null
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
    val segX0 = IntArray(MAX_PHOTO_RECTS)
    val segX1 = IntArray(MAX_PHOTO_RECTS)
    val segMul = IntArray(MAX_PHOTO_RECTS)
    var y = 0
    while (y < height) {
      val rows = minOf(STRIP_ROWS, height - y)
      bitmap.getPixels(stripBuf, 0, width, 0, y, width, rows)

      for (row in 0 until rows) {
        val py = y + row
        val off = row * width

        var segN = 0
        for ((ri, r) in pxRects.withIndex()) {
          if (py in r.y0..r.y1 && segN < MAX_PHOTO_RECTS) {
            segX0[segN] = r.x0
            segX1[segN] = r.x1
            segMul[segN] = pxDimMul[ri]
            segN++
          }
        }

        if (cellType == null) {
          if (segN == 0) {
            for (x in 0 until width) stripBuf[off + x] = invertLightnessPreserveHue(stripBuf[off + x])
          } else {
            for (a in 1 until segN) {
              val kx0 = segX0[a]; val kx1 = segX1[a]; val km = segMul[a]
              var b = a
              while (b > 0 && segX0[b - 1] > kx0) {
                segX0[b] = segX0[b - 1]; segX1[b] = segX1[b - 1]; segMul[b] = segMul[b - 1]; b--
              }
              segX0[b] = kx0; segX1[b] = kx1; segMul[b] = km
            }
            var curX = 0
            for (s in 0 until segN) {
              val rx0 = maxOf(curX, segX0[s])
              val rx1 = segX1[s]
              val mul = segMul[s]
              for (x in curX until rx0) stripBuf[off + x] = invertLightnessPreserveHue(stripBuf[off + x])
              if (rx1 >= rx0) {
                for (x in rx0..rx1) stripBuf[off + x] = dimTrueColorMul(stripBuf[off + x], mul)
                curX = rx1 + 1
              }
            }
            for (x in curX until width) stripBuf[off + x] = invertLightnessPreserveHue(stripBuf[off + x])
          }
        } else {
          val gyBase = (py / block) * gw
          for (x in 0 until width) {
            var matchedMul = 0
            for (s in 0 until segN) {
              if (x in segX0[s]..segX1[s]) { matchedMul = segMul[s]; break }
            }
            val pxIdx = off + x
            if (matchedMul > 0) {
              stripBuf[pxIdx] = dimTrueColorMul(stripBuf[pxIdx], matchedMul)
              continue
            }
            when (cellType[gyBase + (x / block)]) {
              CELL_CORE -> stripBuf[pxIdx] = dimTrueColor(stripBuf[pxIdx])
              CELL_RIM -> {
                val px = stripBuf[pxIdx]
                val r = (px ushr 16) and 0xFF
                val g = (px ushr 8) and 0xFF
                val b = px and 0xFF
                val isPaper = abs(r - bgR) <= 14 && abs(g - bgG) <= 14 && abs(b - bgB) <= 14
                stripBuf[pxIdx] = if (isPaper) invertLightnessPreserveHue(px) else dimTrueColor(px)
              }
              CELL_EXT_RING -> {
                val px = stripBuf[pxIdx]
                val r = (px ushr 16) and 0xFF
                val g = (px ushr 8) and 0xFF
                val b = px and 0xFF
                val isPaper = abs(r - bgR) <= 14 && abs(g - bgG) <= 14 && abs(b - bgB) <= 14
                val mx = maxOf(r, maxOf(g, b))
                val mn = minOf(r, minOf(g, b))
                val luma = (r * 77 + g * 150 + b * 29) ushr 8
                val isNeutralBlackInk = luma < 52 && (mx - mn) < 18
                stripBuf[pxIdx] = if (isPaper || isNeutralBlackInk) invertLightnessPreserveHue(px) else dimTrueColor(px)
              }
              else -> stripBuf[pxIdx] = invertLightnessPreserveHue(stripBuf[pxIdx])
            }
          }
        }
      }

      bitmap.setPixels(stripBuf, 0, width, 0, y, width, rows)
      y += rows
    }
    for ((ri, r) in pxRects.withIndex()) {
      cleanRectCorners(bitmap, r, bgR, bgG, bgB, pxDimMul[ri])
    }
  }

  private fun countRowNonPaper(
    bitmap: Bitmap,
    rowBuf: IntArray,
    y: Int,
    x0: Int,
    x1: Int,
    bgR: Int,
    bgG: Int,
    bgB: Int,
    samples: Int,
  ): Int {
    val span = (x1 - x0).coerceAtLeast(0)
    val len = span + 1
    bitmap.getPixels(rowBuf, 0, len, x0, y, len, 1)
    var hits = 0
    for (i in 0 until samples) {
      val off = if (samples > 1) (span * i) / (samples - 1) else 0
      val px = rowBuf[off]
      val r = (px ushr 16) and 0xFF
      val g = (px ushr 8) and 0xFF
      val b = px and 0xFF
      if (abs(r - bgR) >= 7 || abs(g - bgG) >= 7 || abs(b - bgB) >= 7) hits++
    }
    return hits
  }

  private fun countColNonPaper(
    bitmap: Bitmap,
    colBuf: IntArray,
    x: Int,
    y0: Int,
    y1: Int,
    bgR: Int,
    bgG: Int,
    bgB: Int,
    samples: Int,
  ): Int {
    val span = (y1 - y0).coerceAtLeast(0)
    val len = span + 1
    bitmap.getPixels(colBuf, 0, 1, x, y0, 1, len)
    var hits = 0
    for (i in 0 until samples) {
      val off = if (samples > 1) (span * i) / (samples - 1) else 0
      val px = colBuf[off]
      val r = (px ushr 16) and 0xFF
      val g = (px ushr 8) and 0xFF
      val b = px and 0xFF
      if (abs(r - bgR) >= 7 || abs(g - bgG) >= 7 || abs(b - bgB) >= 7) hits++
    }
    return hits
  }

  private fun snapPhotoRect(
    bitmap: Bitmap,
    rowBuf: IntArray,
    width: Int,
    height: Int,
    block: Int,
    bgR: Int,
    bgG: Int,
    bgB: Int,
    gr: PhotoRect,
  ): PhotoRect {
    val colBuf = IntArray(height)
    var px0 = gr.x0 * block
    var py0 = gr.y0 * block
    var px1 = minOf(width - 1, (gr.x1 + 1) * block - 1)
    var py1 = minOf(height - 1, (gr.y1 + 1) * block - 1)

    if (countRowNonPaper(bitmap, rowBuf, py0, px0, px1, bgR, bgG, bgB, 32) >= 4) {
      var steps = 0
      while (py0 > 0 && steps < block && countRowNonPaper(bitmap, rowBuf, py0 - 1, px0, px1, bgR, bgG, bgB, 32) >= 4) {
        py0--; steps++
      }
    } else {
      var steps = 0
      while (py0 < py1 && steps < block && countRowNonPaper(bitmap, rowBuf, py0, px0, px1, bgR, bgG, bgB, 48) < 2) {
        py0++; steps++
      }
    }

    if (countRowNonPaper(bitmap, rowBuf, py1, px0, px1, bgR, bgG, bgB, 32) >= 4) {
      var steps = 0
      while (py1 + 1 < height && steps < block && countRowNonPaper(bitmap, rowBuf, py1 + 1, px0, px1, bgR, bgG, bgB, 32) >= 4) {
        py1++; steps++
      }
    } else {
      var steps = 0
      while (py1 > py0 && steps < block && countRowNonPaper(bitmap, rowBuf, py1, px0, px1, bgR, bgG, bgB, 48) < 2) {
        py1--; steps++
      }
    }

    if (countColNonPaper(bitmap, colBuf, px0, py0, py1, bgR, bgG, bgB, 32) >= 4) {
      var steps = 0
      while (px0 > 0 && steps < block && countColNonPaper(bitmap, colBuf, px0 - 1, py0, py1, bgR, bgG, bgB, 32) >= 4) {
        px0--; steps++
      }
    } else {
      var steps = 0
      while (px0 < px1 && steps < block && countColNonPaper(bitmap, colBuf, px0, py0, py1, bgR, bgG, bgB, 48) < 2) {
        px0++; steps++
      }
    }

    if (countColNonPaper(bitmap, colBuf, px1, py0, py1, bgR, bgG, bgB, 32) >= 4) {
      var steps = 0
      while (px1 + 1 < width && steps < block && countColNonPaper(bitmap, colBuf, px1 + 1, py0, py1, bgR, bgG, bgB, 32) >= 4) {
        px1++; steps++
      }
    } else {
      var steps = 0
      while (px1 > px0 && steps < block && countColNonPaper(bitmap, colBuf, px1, py0, py1, bgR, bgG, bgB, 48) < 2) {
        px1--; steps++
      }
    }

    return PhotoRect(px0, py0, px1, py1)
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
    val target = ((total.toLong() * pct.toLong()) / 100L).toInt()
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

  private fun computeRectDimFactor(bitmap: Bitmap, rowBuf: IntArray, r: PhotoRect): Int {
    val w = (r.x1 - r.x0 + 1).coerceAtLeast(1)
    val h = (r.y1 - r.y0 + 1).coerceAtLeast(1)
    var lumaSum = 0
    var count = 0
    for (sy in 0 until 8) {
      val py = r.y0 + if (h > 1) ((h - 1) * sy) / 7 else 0
      bitmap.getPixels(rowBuf, 0, w, r.x0, py, w, 1)
      for (sx in 0 until 8) {
        val off = if (w > 1) ((w - 1) * sx) / 7 else 0
        val argb = rowBuf[off]
        val rr = (argb ushr 16) and 0xFF
        val gg = (argb ushr 8) and 0xFF
        val bb = argb and 0xFF
        lumaSum += (rr * 77 + gg * 150 + bb * 29) ushr 8
        count++
      }
    }
    val avg = if (count > 0) lumaSum / count else 128
    return if (avg > 165) 232 else 246
  }

  private fun cleanRectCorners(bitmap: Bitmap, r: PhotoRect, bgR: Int, bgG: Int, bgB: Int, dimMul: Int) {
    val w = r.x1 - r.x0 + 1
    val h = r.y1 - r.y0 + 1
    if (w < 24 || h < 24) return
    val maxR = minOf(10, minOf(w, h) / 8)
    val expR = (bgR * dimMul) ushr 8
    val expG = (bgG * dimMul) ushr 8
    val expB = (bgB * dimMul) ushr 8
    val obsidian = (0xFF shl 24) or (14 shl 16) or (16 shl 8) or 22
    val patch = IntArray(maxR * maxR)

    for (corner in 0 until 4) {
      val rightSide = (corner and 1) != 0
      val bottomSide = (corner and 2) != 0
      val patchX = if (rightSide) r.x1 - maxR + 1 else r.x0
      val patchY = if (bottomSide) r.y1 - maxR + 1 else r.y0
      bitmap.getPixels(patch, 0, maxR, patchX, patchY, maxR, maxR)

      val cornerIdx = (if (bottomSide) maxR - 1 else 0) * maxR + (if (rightSide) maxR - 1 else 0)
      val cp = patch[cornerIdx]
      if (abs(((cp ushr 16) and 0xFF) - expR) > 10 ||
        abs(((cp ushr 8) and 0xFF) - expG) > 10 ||
        abs((cp and 0xFF) - expB) > 10
      ) {
        continue
      }
      var modified = false
      for (dy in 0 until maxR) {
        val ly = if (bottomSide) maxR - 1 - dy else dy
        val rowOff = ly * maxR
        for (dx in 0 until (maxR - dy)) {
          val lx = if (rightSide) maxR - 1 - dx else dx
          val p = patch[rowOff + lx]
          if (abs(((p ushr 16) and 0xFF) - expR) <= 10 &&
            abs(((p ushr 8) and 0xFF) - expG) <= 10 &&
            abs((p and 0xFF) - expB) <= 10
          ) {
            patch[rowOff + lx] = obsidian
            modified = true
          } else {
            break
          }
        }
      }
      if (modified) {
        bitmap.setPixels(patch, 0, maxR, patchX, patchY, maxR, maxR)
      }
    }
  }

  private fun dimTrueColorMul(argb: Int, mul: Int): Int {
    val r = (((argb ushr 16) and 0xFF) * mul) ushr 8
    val g = (((argb ushr 8) and 0xFF) * mul) ushr 8
    val b = ((argb and 0xFF) * mul) ushr 8
    return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
  }

  /** Gentle 96% brightness attenuation for preserved photos with zero color inversion. */
  internal fun dimTrueColor(argb: Int): Int = dimTrueColorMul(argb, 246)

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
    if (bitmap.isRecycled || width < 8 || height < 8 || !bitmap.isMutable) return

    if (NativeDarkMode.isAvailable) {
      val handled =
        try {
          NativeDarkMode.applyPaperMode(bitmap)
        } catch (_: Throwable) {
          false
        }
      if (handled) return
    }

    val stepX = maxOf(1, width / 24)
    val stepY = maxOf(1, height / 24)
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
        sx += stepX
      }
      sy += stepY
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
    if (hSpan < 0.58f || vSpan < 0.45f) return null
    if ((1f - hSpan) < 0.04f && (1f - vSpan) < 0.04f) return null
    return floatArrayOf(safeLeft, safeTop, safeRight, safeBottom)
  }
}
