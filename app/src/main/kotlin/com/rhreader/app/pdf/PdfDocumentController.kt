package com.rhreader.app.pdf

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.util.LruCache
import com.rhreader.app.ReadingMode
import com.rhreader.app.data.DocumentUnavailableException
import java.io.FileNotFoundException
import java.io.Closeable
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.PriorityBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

data class PdfPageSize(
  val widthPt: Int,
  val heightPt: Int,
) {
  val aspectRatio: Float
    get() = if (heightPt > 0) (widthPt.toFloat() / heightPt.toFloat()).coerceIn(0.25f, 4f) else 0.707f
}

data class PdfContentCrop(
  val leftFrac: Float = 0f,
  val topFrac: Float = 0f,
  val rightFrac: Float = 1f,
  val bottomFrac: Float = 1f,
) {
  val widthFrac: Float
    get() = (rightFrac - leftFrac).coerceIn(0.55f, 1f)
  val heightFrac: Float
    get() = (bottomFrac - topFrac).coerceIn(0.65f, 1f)
  val isCropped: Boolean
    get() = leftFrac > 0.01f || rightFrac < 0.99f || topFrac > 0.01f || bottomFrac < 0.99f
}

/** Open native PDF handle allowing parallel SQLite state fetch before pre-rendering the start page. */
class OpenedPdfHandle internal constructor(
  internal val pfd: ParcelFileDescriptor,
  internal val renderer: PdfRenderer,
  internal val tempFile: File?,
) : Closeable {
  val pageCount: Int
    get() = renderer.pageCount

  override fun close() {
    runCatching { renderer.close() }
    runCatching { pfd.close() }
    runCatching { tempFile?.delete() }
  }
}

private data class PageCacheKey(
  val pageIndex: Int,
  val widthPx: Int,
  val mode: ReadingMode,
)

private data class PageIndexMode(
  val pageIndex: Int,
  val mode: ReadingMode,
)

/**
 * Zero-dependency, thread-safe, O(1)-open wrapper around Android's native [PdfRenderer].
 * - Single-thread rasterizer owns native PdfRenderer calls (zero lock contention).
 * - Dedicated 2-thread pool pipelines Smart Image-Preserving Dark Mode off the rasterizer thread.
 * - Stale-while-revalidate LRU cache + OOM recovery + debounced neighbor prefetch.
 */
class PdfDocumentController private constructor(
  private val pfd: ParcelFileDescriptor,
  private val renderer: PdfRenderer,
  private val tempFile: File?,
  val pageCount: Int,
  initialSize: PdfPageSize,
  preRenderedPageIndex: Int,
  preRenderedWidthPx: Int,
  preRenderedMode: ReadingMode,
  preRenderedBitmap: Bitmap?,
  preRenderedCrop: PdfContentCrop?,
  private val paperAutoTrim: Boolean = true,
) : Closeable {

  private val mainHandler = Handler(Looper.getMainLooper())
  private val knownSizes = Array(pageCount) { initialSize }
  private val knownCrops = Array<PdfContentCrop?>(pageCount) { null }
  private val sizeLock = Any()
  private val closed = AtomicBoolean(false)

  private class PrioritizedRenderTask(
    private val priority: Int,
    private val seq: Long,
    private val block: Runnable,
  ) : Runnable, Comparable<PrioritizedRenderTask> {
    override fun run() = block.run()
    override fun compareTo(other: PrioritizedRenderTask): Int {
      val byPriority = priority.compareTo(other.priority)
      if (byPriority != 0) return byPriority
      // LIFO within same priority so the latest visible/scrolled page renders first!
      return other.seq.compareTo(seq)
    }
  }

  private val taskSeq = AtomicLong(0L)

  /**
   * Exclusively serializes native PdfRenderer calls and final close() with Priority-LIFO scheduling:
   * Close (-1) > Visible Pages (0, newest first) > Prefetch (1, newest first).
   */
  private val renderExecutor = ThreadPoolExecutor(
    1,
    1,
    0L,
    TimeUnit.MILLISECONDS,
    PriorityBlockingQueue(),
  ) { r ->
    Thread(r, "rh-pdf-render").apply {
      isDaemon = true
      priority = Thread.NORM_PRIORITY + 1
    }
  }

  /** Pipelines Smart Dark & Paper Mode pixel processing; threads auto-retire after 15s idle. */
  private val darkModeExecutor = ThreadPoolExecutor(
    2,
    2,
    15L,
    TimeUnit.SECONDS,
    LinkedBlockingQueue(),
  ) { r ->
    Thread(r, "rh-pdf-dark").apply { isDaemon = true }
  }.apply { allowCoreThreadTimeOut(true) }

  private val cachedWidthsByPage = HashMap<PageIndexMode, MutableSet<Int>>()
  private val indexLock = Any()
  private class InFlightRender(
    @Volatile var isStillRelevant: () -> Boolean,
    @Volatile var onReady: (Int) -> Unit,
    val started: AtomicBoolean = AtomicBoolean(false),
    val promoted: AtomicBoolean = AtomicBoolean(false),
  )

  private val inFlight = ConcurrentHashMap<PageCacheKey, InFlightRender>()
  private val failedKeys = ConcurrentHashMap<PageCacheKey, Boolean>()
  private val prefetchGen = AtomicInteger(0)
  private var pendingPrefetchRunnable: Runnable? = null

  @Volatile
  var onPageSizeRefined: ((pageIndex: Int, size: PdfPageSize) -> Unit)? = null

  @Volatile
  var onPageCropRefined: ((pageIndex: Int) -> Unit)? = null

  private val cacheBytes = computeCacheBytes()

  private val bitmapCache =
    object : LruCache<PageCacheKey, Bitmap>(cacheBytes) {
      override fun sizeOf(key: PageCacheKey, value: Bitmap): Int = value.byteCount

      override fun entryRemoved(evicted: Boolean, key: PageCacheKey, oldValue: Bitmap, newValue: Bitmap?) {
        if (newValue != null) return
        synchronized(indexLock) {
          val modeKey = PageIndexMode(key.pageIndex, key.mode)
          val widths = cachedWidthsByPage[modeKey] ?: return
          widths.remove(key.widthPx)
          if (widths.isEmpty()) cachedWidthsByPage.remove(modeKey)
        }
      }
    }

  init {
    if (preRenderedCrop != null && preRenderedPageIndex in 0 until pageCount) {
      knownCrops[preRenderedPageIndex] = preRenderedCrop
    }
    if (preRenderedBitmap != null && preRenderedPageIndex in 0 until pageCount) {
      val bucket = bucketWidth(preRenderedWidthPx)
      val key = PageCacheKey(preRenderedPageIndex, bucket, preRenderedMode)
      bitmapCache.put(key, preRenderedBitmap)
      if (bitmapCache.get(key) === preRenderedBitmap) {
        val modeKey = PageIndexMode(preRenderedPageIndex, preRenderedMode)
        synchronized(indexLock) {
          cachedWidthsByPage.getOrPut(modeKey) { HashSet(2) }.add(bucket)
        }
      }
    }
  }

  fun currentCacheBytes(): Int = bitmapCache.size()

  fun getPageCrop(pageIndex: Int): PdfContentCrop {
    if (pageIndex !in 0 until pageCount) return PdfContentCrop()
    return synchronized(sizeLock) { knownCrops[pageIndex] } ?: PdfContentCrop()
  }

  fun getPageSize(pageIndex: Int): PdfPageSize {
    if (pageIndex !in 0 until pageCount) return PdfPageSize(595, 842)
    return synchronized(sizeLock) { knownSizes[pageIndex] }
  }

  fun isPageFailed(pageIndex: Int, requestedWidthPx: Int, mode: ReadingMode): Boolean =
    failedKeys.containsKey(PageCacheKey(pageIndex, bucketWidth(requestedWidthPx), mode))

  /**
   * Returns a cached bitmap for ([pageIndex], [mode]) whose resolution is >= [minWidthPx].
   * Prevents useless re-renders when zooming out from a already-cached Hi-Res page!
   */
  fun getSufficientCachedPage(pageIndex: Int, minWidthPx: Int, mode: ReadingMode): Bitmap? {
    if (closed.get() || pageIndex !in 0 until pageCount) return null
    val neededWidth = bucketWidth(minWidthPx)
    bitmapCache.get(PageCacheKey(pageIndex, neededWidth, mode))?.let { return it }

    val modeKey = PageIndexMode(pageIndex, mode)
    val candidateWidth = synchronized(indexLock) {
      val widths = cachedWidthsByPage[modeKey] ?: return@synchronized -1
      var best = Int.MAX_VALUE
      for (w in widths) {
        if (w >= neededWidth && w < best) best = w
      }
      if (best != Int.MAX_VALUE) best else -1
    }
    if (candidateWidth <= 0) return null

    return bitmapCache.get(PageCacheKey(pageIndex, candidateWidth, mode))
  }

  fun getBestCachedPage(pageIndex: Int, preferredWidthPx: Int, mode: ReadingMode): Bitmap? {
    if (closed.get() || pageIndex !in 0 until pageCount) return null
    val exactWidth = bucketWidth(preferredWidthPx)
    bitmapCache.get(PageCacheKey(pageIndex, exactWidth, mode))?.let { return it }

    val modeKey = PageIndexMode(pageIndex, mode)
    val candidateWidth = synchronized(indexLock) {
      val widths = cachedWidthsByPage[modeKey] ?: return@synchronized -1
      // Prefer the smallest width >= exactWidth (sharp downscale), else the highest cached width.
      var bestAtLeast = Int.MAX_VALUE
      var maxWidth = -1
      for (w in widths) {
        if (w >= exactWidth && w < bestAtLeast) bestAtLeast = w
        if (w > maxWidth) maxWidth = w
      }
      if (bestAtLeast != Int.MAX_VALUE) bestAtLeast else maxWidth
    }
    if (candidateWidth <= 0) return null

    return bitmapCache.get(PageCacheKey(pageIndex, candidateWidth, mode))
  }

  /**
   * Requests an exact-resolution bitmap for [pageIndex]. Deduplicates concurrent calls,
   * skips pages that scrolled off-screen before rasterization starts, and pipelines Smart Dark Mode.
   */
  fun requestPage(
    pageIndex: Int,
    requestedWidthPx: Int,
    mode: ReadingMode,
    isStillRelevant: () -> Boolean,
    onReady: (Int) -> Unit,
    highPriority: Boolean = true,
  ) {
    if (closed.get() || pageIndex !in 0 until pageCount) return
    val targetWidth = bucketWidth(requestedWidthPx)
    val key = PageCacheKey(pageIndex, targetWidth, mode)
    if (getSufficientCachedPage(pageIndex, targetWidth, mode) != null) return

    val candidate = InFlightRender(
      isStillRelevant = isStillRelevant,
      onReady = onReady,
      promoted = AtomicBoolean(highPriority),
    )
    val existing = inFlight.putIfAbsent(key, candidate)
    val entry: InFlightRender
    if (existing != null) {
      if (!highPriority || existing.started.get()) return
      // Upgrade stale prefetch entry to live visible relevance & promote once to priority 0.
      existing.isStillRelevant = isStillRelevant
      existing.onReady = onReady
      if (!existing.promoted.compareAndSet(false, true)) return
      entry = existing
    } else {
      entry = candidate
    }

    try {
      val taskPriority = if (highPriority) 0 else 1
      renderExecutor.execute(
        PrioritizedRenderTask(taskPriority, taskSeq.incrementAndGet(), Runnable {
          if (!entry.started.compareAndSet(false, true)) {
            return@Runnable
          }
          if (closed.get() || !entry.isStillRelevant()) {
            inFlight.remove(key, entry)
            return@Runnable
          }
          if (getSufficientCachedPage(pageIndex, targetWidth, mode) != null) {
            inFlight.remove(key, entry)
            mainHandler.post { if (!closed.get()) entry.onReady(pageIndex) }
            return@Runnable
          }

          var refinedSize: PdfPageSize? = null
          val rawBitmap = try {
            renderer.openPage(pageIndex).use { page ->
              val realSize = PdfPageSize(page.width.coerceAtLeast(1), page.height.coerceAtLeast(1))
              synchronized(sizeLock) {
                if (knownSizes[pageIndex] != realSize) {
                  knownSizes[pageIndex] = realSize
                  refinedSize = realSize
                }
              }
              rasterizeWithOomFallback(page, realSize.aspectRatio, targetWidth)
            }
          } catch (_: Throwable) {
            null
          }

          refinedSize?.let { real ->
            mainHandler.post {
              if (!closed.get()) onPageSizeRefined?.invoke(pageIndex, real)
            }
          }

          if (rawBitmap == null) {
            failedKeys[key] = true
            inFlight.remove(key, entry)
            mainHandler.post { if (!closed.get()) entry.onReady(pageIndex) }
            return@Runnable
          }

          failedKeys.remove(key)

          // Detect outer paper margins only in Paper Mode (zero wasted CPU during White/Dark opens).
          val needsCropProbe = paperAutoTrim && mode == ReadingMode.PAPER && synchronized(sizeLock) { knownCrops[pageIndex] == null }
          if (needsCropProbe) {
            val detected = runCatching { PdfDarkModeProcessor.detectContentCrop(rawBitmap) }.getOrNull()
            val crop = if (detected != null) PdfContentCrop(detected[0], detected[1], detected[2], detected[3]) else PdfContentCrop()
            val changed = synchronized(sizeLock) {
              if (knownCrops[pageIndex] == null) {
                knownCrops[pageIndex] = crop
                crop.isCropped
              } else {
                false
              }
            }
            if (changed) {
              mainHandler.post {
                if (!closed.get()) onPageCropRefined?.invoke(pageIndex)
              }
            }
          }

          if (mode == ReadingMode.WHITE) {
            finishAndCache(key, entry, rawBitmap)
          } else {
            try {
              darkModeExecutor.execute {
                if (closed.get() || !entry.isStillRelevant()) {
                  rawBitmap.recycle()
                  inFlight.remove(key, entry)
                  return@execute
                }
                try {
                  if (mode == ReadingMode.DARK) {
                    PdfDarkModeProcessor.applyInPlace(rawBitmap)
                  } else {
                    PdfDarkModeProcessor.applyPaperModeInPlace(rawBitmap)
                  }
                } catch (_: Throwable) {
                  // Keep raw bitmap cleanly on unexpected pixel error.
                }
                if (closed.get()) {
                  rawBitmap.recycle()
                  inFlight.remove(key, entry)
                  return@execute
                }
                finishAndCache(key, entry, rawBitmap)
              }
            } catch (_: RejectedExecutionException) {
              rawBitmap.recycle()
              inFlight.remove(key, entry)
            }
          }
        }),
      )
    } catch (_: RejectedExecutionException) {
      inFlight.remove(key, entry)
    }
  }

  private fun finishAndCache(key: PageCacheKey, entry: InFlightRender, bmp: Bitmap) {
    if (closed.get()) {
      bmp.recycle()
      inFlight.remove(key, entry)
      return
    }
    bmp.setHasAlpha(false)
    bitmapCache.put(key, bmp)
    if (closed.get()) {
      // Remove from cache without calling recycle(): UI thread may hold a reference mid-onDraw().
      bitmapCache.remove(key)
      inFlight.remove(key, entry)
      return
    }
    if (bitmapCache.get(key) === bmp) {
      val modeKey = PageIndexMode(key.pageIndex, key.mode)
      val obsoleteSmallerWidths = synchronized(indexLock) {
        val widths = cachedWidthsByPage.getOrPut(modeKey) { HashSet(2) }
        widths.add(key.widthPx)
        widths.filter { it < key.widthPx }
      }
      for (oldW in obsoleteSmallerWidths) {
        bitmapCache.remove(PageCacheKey(key.pageIndex, oldW, key.mode))
      }
    } else {
      // Bitmap exceeded cache budget and was immediately evicted; avoid infinite re-render loop.
      failedKeys[key] = true
    }
    inFlight.remove(key, entry)
    mainHandler.post {
      if (!closed.get()) entry.onReady(key.pageIndex)
    }
  }

  private fun rasterizeWithOomFallback(
    page: PdfRenderer.Page,
    aspect: Float,
    targetWidth: Int,
  ): Bitmap? {
    val maxPixels = (cacheBytes.toLong() / 16L).coerceIn(1_500_000L, 4_800_000L)
    return try {
      rasterizeRawBitmap(page, aspect, targetWidth, maxPixels)
    } catch (_: OutOfMemoryError) {
      bitmapCache.trimToSize(cacheBytes / 3)
      try {
        rasterizeRawBitmap(page, aspect, (targetWidth * 3) / 4, maxPixels / 2L)
      } catch (_: OutOfMemoryError) {
        bitmapCache.evictAll()
        null
      }
    }
  }

  /**
   * Debounces and pre-renders adjacent pages off-thread so scrolling/swiping hits warm cache immediately.
   */
  fun prefetchAround(
    centerPage: Int,
    widthProvider: (Int) -> Int,
    singlePageMode: Boolean,
    mode: ReadingMode,
    onReady: (Int) -> Unit,
  ) {
    if (closed.get() || pageCount <= 1) return
    val gen = prefetchGen.incrementAndGet()
    pendingPrefetchRunnable?.let { mainHandler.removeCallbacks(it) }
    val offsets = if (singlePageMode) intArrayOf(1, -1) else intArrayOf(1, 2, -1)
    val task = Runnable {
      if (closed.get() || prefetchGen.get() != gen) return@Runnable
      for (delta in offsets) {
        val idx = centerPage + delta
        if (idx in 0 until pageCount) {
          val reqW = widthProvider(idx)
          if (getSufficientCachedPage(idx, reqW, mode) == null && !isPageFailed(idx, reqW, mode)) {
            requestPage(
              pageIndex = idx,
              requestedWidthPx = reqW,
              mode = mode,
              isStillRelevant = { !closed.get() && prefetchGen.get() == gen },
              onReady = onReady,
              highPriority = false,
            )
          }
        }
      }
    }
    pendingPrefetchRunnable = task
    mainHandler.postDelayed(task, 75L)
  }

  /** Trims bitmap cache when app is backgrounded so Android keeps the process warm in RAM. */
  fun trimMemory() {
    if (closed.get()) return
    prefetchGen.incrementAndGet()
    pendingPrefetchRunnable?.let { mainHandler.removeCallbacks(it) }
    bitmapCache.trimToSize(cacheBytes / 4)
    failedKeys.clear()
  }

  /** Non-blocking close safe to invoke on the UI thread; runs strictly after any active render. */
  fun closeAsync() {
    if (!closed.compareAndSet(false, true)) return
    onPageSizeRefined = null
    onPageCropRefined = null
    prefetchGen.incrementAndGet()
    pendingPrefetchRunnable?.let { mainHandler.removeCallbacks(it) }
    darkModeExecutor.shutdownNow()
    try {
      renderExecutor.execute(
        PrioritizedRenderTask(-1, taskSeq.incrementAndGet(), Runnable {
          bitmapCache.evictAll()
          synchronized(indexLock) { cachedWidthsByPage.clear() }
          inFlight.clear()
          failedKeys.clear()
          runCatching { renderer.close() }
          runCatching { pfd.close() }
          runCatching { tempFile?.delete() }
          renderExecutor.shutdown()
        }),
      )
    } catch (_: RejectedExecutionException) {
      // Executor was already shut down; cleanup was already queued on renderExecutor.
    }
  }

  override fun close() {
    closeAsync()
  }

  companion object {
    internal const val MAX_RENDER_WIDTH_PX = 2048 // Exact multiple of 128px bucket step
    private const val MAX_RENDER_HEIGHT_PX = 3200
    private const val MAX_TEMP_PDF_BYTES = 256L * 1024L * 1024L

    internal fun computeCacheBytes(): Int =
      minOf(Runtime.getRuntime().maxMemory() / 7L, 48L * 1024L * 1024L)
        .coerceAtLeast(18L * 1024L * 1024L)
        .toInt()

    internal fun bucketWidth(rawWidth: Int): Int {
      val clamped = rawWidth.coerceIn(240, MAX_RENDER_WIDTH_PX)
      return ((clamped + 127) / 128) * 128
    }

    internal const val ZOOM_HI_RES_THRESHOLD = 1.45f

    internal fun fittedWidthPx(
      viewportWidthPx: Int,
      viewportHeightPx: Int,
      aspectRatio: Float,
      singlePageMode: Boolean,
      horizontalInsetPx: Int,
      scale: Float,
    ): Int {
      val contentW = (viewportWidthPx - horizontalInsetPx).coerceAtLeast(240).toFloat()
      val base = if (singlePageMode) {
        minOf(contentW, viewportHeightPx.toFloat() * aspectRatio)
      } else {
        contentW
      }
      return (base * scale).toInt().coerceAtLeast(240)
    }

    /**
     * 2-tier resolution width shared by both Frame-1 pre-render and PdfCanvasView:
     * - Base Tier (scale <= 1.45x): 1.25x in Paper Mode (sharp under auto-crop with zero re-render)
     *   or 1.12x in White/Dark Mode.
     * - Zoom Tier (scale > 1.45x): single Hi-Res 2048px tier covering 1.45x..4.5x.
     */
    internal fun tierWidthPx(
      viewportWidthPx: Int,
      viewportHeightPx: Int,
      aspectRatio: Float,
      singlePageMode: Boolean,
      horizontalInsetPx: Int,
      scale: Float,
      isPaperMode: Boolean,
    ): Int {
      val baseFitted = fittedWidthPx(
        viewportWidthPx = viewportWidthPx,
        viewportHeightPx = viewportHeightPx,
        aspectRatio = aspectRatio,
        singlePageMode = singlePageMode,
        horizontalInsetPx = horizontalInsetPx,
        scale = 1f,
      )
      return if (scale > ZOOM_HI_RES_THRESHOLD) {
        minOf(MAX_RENDER_WIDTH_PX, (baseFitted * 2.05f).toInt()).coerceAtLeast(1536)
      } else {
        val oversample = if (isPaperMode) 1.25f else 1.12f
        minOf(MAX_RENDER_WIDTH_PX, (baseFitted * oversample).toInt()).coerceAtLeast(240)
      }
    }

    private fun rasterizeRawBitmap(
      page: PdfRenderer.Page,
      aspect: Float,
      reqWidth: Int,
      maxPixels: Long = 6_000_000L,
    ): Bitmap {
      val safeAspect = aspect.coerceIn(0.08f, 12.0f)
      var width = reqWidth.coerceIn(64, MAX_RENDER_WIDTH_PX)
      var height = (width / safeAspect).toInt().coerceAtLeast(64)
      if (height > MAX_RENDER_HEIGHT_PX) {
        height = MAX_RENDER_HEIGHT_PX
        width = (height * safeAspect).toInt().coerceIn(64, MAX_RENDER_WIDTH_PX)
      }
      val pixels = width.toLong() * height.toLong()
      if (pixels > maxPixels && pixels > 0L) {
        val scale = kotlin.math.sqrt(maxPixels.toDouble() / pixels.toDouble())
        width = (width * scale).toInt().coerceAtLeast(64)
        height = (height * scale).toInt().coerceAtLeast(64)
      }
      val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
      return try {
        bmp.eraseColor(Color.WHITE)
        page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
        bmp
      } catch (t: Throwable) {
        bmp.recycle()
        throw t
      }
    }

    /** Stage 1: Opens ParcelFileDescriptor + PdfRenderer off-thread with instant cancellation checks. */
    fun openHandle(context: Context, uri: Uri, cancelled: AtomicBoolean): OpenedPdfHandle {
      var tempFile: File? = null
      var pfd: ParcelFileDescriptor? = null
      var renderer: PdfRenderer? = null

      try {
        if (cancelled.get()) throw InterruptedException("Cancelled")

        if (uri.scheme.equals("file", ignoreCase = true)) {
          val filePath = uri.path
          if (filePath != null) {
            val file = File(filePath)
            if (!file.exists() || !file.canRead()) {
              throw DocumentUnavailableException("File not found or permission denied.")
            }
            pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            try {
              renderer = PdfRenderer(pfd)
            } catch (se: SecurityException) {
              throw IllegalStateException("This PDF is password-protected and cannot be opened.", se)
            }
          }
        }

        if (renderer == null) {
          val directPfd = runCatching {
            context.contentResolver.openFileDescriptor(uri, "r")
          }.getOrNull()

          if (directPfd != null) {
            try {
              renderer = PdfRenderer(directPfd)
              pfd = directPfd
            } catch (se: SecurityException) {
              runCatching { directPfd.close() }
              throw IllegalStateException("This PDF is password-protected and cannot be opened.", se)
            } catch (_: Throwable) {
              runCatching { directPfd.close() }
            }
          }
        }

        if (renderer == null) {
          val copied = File.createTempFile("rh_pdf_", ".pdf", context.cacheDir)
          tempFile = copied
          val rawStream = try {
            context.contentResolver.openInputStream(uri)
          } catch (se: SecurityException) {
            throw DocumentUnavailableException("Permission expired. Please re-open this file from Open Document.", se)
          } catch (fnf: FileNotFoundException) {
            throw DocumentUnavailableException("This file is no longer available on the device.", fnf)
          } ?: throw DocumentUnavailableException("Permission expired or file is unavailable.")
          var totalCopied = 0L
          rawStream.use { input ->
            copied.outputStream().use { output ->
              val buf = ByteArray(128 * 1024)
              while (true) {
                if (cancelled.get()) throw InterruptedException("Cancelled")
                val read = input.read(buf)
                if (read < 0) break
                if (read == 0) continue
                totalCopied += read
                if (totalCopied > MAX_TEMP_PDF_BYTES) {
                  error("This PDF exceeds the 256 MB stream cache limit.")
                }
                output.write(buf, 0, read)
              }
            }
          }
          if (totalCopied <= 0L) error("This PDF file is empty or unreadable.")
          if (cancelled.get()) throw InterruptedException("Cancelled")
          pfd = ParcelFileDescriptor.open(copied, ParcelFileDescriptor.MODE_READ_ONLY)
          try {
            renderer = PdfRenderer(pfd)
          } catch (se: SecurityException) {
            throw IllegalStateException("This PDF is password-protected and cannot be opened.", se)
          }
        }

        if (cancelled.get()) throw InterruptedException("Cancelled")
        val finalPfd = pfd ?: error("Cannot open PDF descriptor")
        return OpenedPdfHandle(pfd = finalPfd, renderer = renderer, tempFile = tempFile)
      } catch (t: Throwable) {
        runCatching { renderer?.close() }
        runCatching { pfd?.close() }
        runCatching { tempFile?.delete() }
        throw t
      }
    }

    /**
     * Stage 2: Probes & pre-renders the starting page at its exact aspect-fitted width
     * (including Smart Dark Mode processing when darkMode == true) so Frame 1 is a 100% cache hit.
     */
    fun finalizeWithPreRender(
      handle: OpenedPdfHandle,
      initialPageHint: Int,
      viewportWidthPx: Int,
      viewportHeightPx: Int,
      horizontalInsetPx: Int,
      singlePageMode: Boolean,
      zoom: Float,
      readingMode: ReadingMode,
      paperAutoTrim: Boolean = true,
      cancelled: AtomicBoolean,
    ): PdfDocumentController {
      try {
        if (cancelled.get()) throw InterruptedException("Cancelled")
        val count = handle.pageCount
        var defaultSize = PdfPageSize(595, 842)
        var firstBitmap: Bitmap? = null
        var firstCrop: PdfContentCrop? = null
        val probeIdx = if (count > 0) initialPageHint.coerceIn(0, count - 1) else 0
        var bucketW = bucketWidth(viewportWidthPx)

        if (count > 0) {
          handle.renderer.openPage(probeIdx).use { page ->
            defaultSize = PdfPageSize(page.width.coerceAtLeast(1), page.height.coerceAtLeast(1))
            val targetW = tierWidthPx(
              viewportWidthPx = viewportWidthPx,
              viewportHeightPx = viewportHeightPx,
              aspectRatio = defaultSize.aspectRatio,
              singlePageMode = singlePageMode,
              horizontalInsetPx = horizontalInsetPx,
              scale = zoom,
              isPaperMode = (readingMode == ReadingMode.PAPER),
            )
            bucketW = bucketWidth(targetW)
            firstBitmap = runCatching {
              val preMaxPixels = (computeCacheBytes().toLong() / 16L).coerceIn(1_500_000L, 4_800_000L)
              val bmp = rasterizeRawBitmap(page, defaultSize.aspectRatio, bucketW, preMaxPixels)
              try {
                if (paperAutoTrim && readingMode == ReadingMode.PAPER) {
                  firstCrop = PdfDarkModeProcessor.detectContentCrop(bmp)
                    ?.let { PdfContentCrop(it[0], it[1], it[2], it[3]) }
                    ?: PdfContentCrop()
                }
                when (readingMode) {
                  ReadingMode.DARK -> PdfDarkModeProcessor.applyInPlace(bmp)
                  ReadingMode.PAPER -> PdfDarkModeProcessor.applyPaperModeInPlace(bmp)
                  ReadingMode.WHITE -> Unit
                }
                bmp.setHasAlpha(false)
                bmp
              } catch (t: Throwable) {
                bmp.recycle()
                throw t
              }
            }.getOrNull()
          }
        }

        if (cancelled.get()) {
          firstBitmap?.recycle()
          throw InterruptedException("Cancelled")
        }

        return PdfDocumentController(
          pfd = handle.pfd,
          renderer = handle.renderer,
          tempFile = handle.tempFile,
          pageCount = count,
          initialSize = defaultSize,
          preRenderedPageIndex = probeIdx,
          preRenderedWidthPx = bucketW,
          preRenderedMode = readingMode,
          preRenderedBitmap = firstBitmap,
          preRenderedCrop = firstCrop,
          paperAutoTrim = paperAutoTrim,
        )
      } catch (t: Throwable) {
        handle.close()
        throw t
      }
    }
  }
}
