package com.rhreader.app.pdf

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.util.LruCache
import com.rhreader.app.data.CacheStorageHelper
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.roundToInt

/**
 * Lightweight 2-tier (4 MB RAM LruCache + bounded atomic disk WebP cache) PDF cover thumbnail loader.
 * - Runs strictly on a single low-priority daemon thread so Home scrolling stays locked at 120 Hz.
 * - Epoch-guarded against Clear History races, with atomic temp-file writes and OOM-safe recycling.
 */
internal object PdfThumbnailCache {
  private const val THUMB_DIR_NAME = "rh_thumbs"
  private const val TARGET_WIDTH_PX = 160
  private const val MAX_HEIGHT_PX = 240
  private const val MAX_DISK_FILES = 64

  private val mainHandler = Handler(Looper.getMainLooper())
  private val loaderExecutor = ThreadPoolExecutor(
    1,
    1,
    15L,
    TimeUnit.SECONDS,
    LinkedBlockingQueue(),
  ) { r ->
    Thread(r, "rh-thumb-loader").apply {
      isDaemon = true
      priority = Thread.MIN_PRIORITY + 1
    }
  }.apply { allowCoreThreadTimeOut(true) }

  private val cacheEpoch = AtomicInteger(0)
  private val memCache = object : LruCache<String, Bitmap>(2560 * 1024) {
    override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
  }
  private val inFlight = ConcurrentHashMap<String, MutableList<(Bitmap?) -> Unit>>()
  private val failedKeys = ConcurrentHashMap<String, Boolean>()

  fun getCachedSync(uriKey: String): Bitmap? = memCache.get(uriKey)

  fun loadAsync(
    context: Context,
    uriKey: String,
    onLoaded: (Bitmap?) -> Unit,
  ) {
    memCache.get(uriKey)?.let { bmp ->
      if (!bmp.isRecycled) {
        onLoaded(bmp)
        return
      }
    }
    if (failedKeys.containsKey(uriKey)) return

    val callbacks = inFlight[uriKey]
    if (callbacks != null) {
      synchronized(callbacks) { callbacks.add(onLoaded) }
      return
    }
    val newList = ArrayList<(Bitmap?) -> Unit>(2).apply { add(onLoaded) }
    val prev = inFlight.putIfAbsent(uriKey, newList)
    if (prev != null) {
      synchronized(prev) { prev.add(onLoaded) }
      return
    }

    val appCtx = context.applicationContext
    val myEpoch = cacheEpoch.get()
    loaderExecutor.execute {
      val result = if (cacheEpoch.get() == myEpoch) {
        runCatching { loadOrRenderThumbnail(appCtx, uriKey, myEpoch) }.getOrNull()
      } else {
        null
      }
      val stillValid = cacheEpoch.get() == myEpoch
      if (result != null) {
        if (stillValid) {
          memCache.put(uriKey, result)
        } else {
          result.recycle()
        }
      } else if (stillValid) {
        failedKeys[uriKey] = true
      }
      val listeners = inFlight.remove(uriKey) ?: return@execute
      val snapshot = synchronized(listeners) { ArrayList(listeners) }
      val delivered = if (stillValid) result else null
      mainHandler.post {
        for (cb in snapshot) {
          cb(delivered)
        }
      }
    }
  }

  fun trimMemory() {
    memCache.evictAll()
  }

  fun clearAllAsync(context: Context, onDone: ((Long) -> Unit)? = null) {
    cacheEpoch.incrementAndGet()
    memCache.evictAll()
    failedKeys.clear()
    val appCtx = context.applicationContext
    loaderExecutor.execute {
      val freed = runCatching { CacheStorageHelper.clearCoverAndTempCache(appCtx.cacheDir) }.getOrDefault(0L)
      if (onDone != null) {
        mainHandler.post { onDone(freed) }
      }
    }
  }

  private fun loadOrRenderThumbnail(context: Context, uriKey: String, myEpoch: Int): Bitmap? {
    val thumbDir = File(context.cacheDir, THUMB_DIR_NAME).apply { if (!exists()) mkdirs() }
    val diskFile = File(thumbDir, "${hashKey(uriKey)}.webp")

    if (diskFile.exists() && diskFile.length() in 128L..512_000L) {
      val opts = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.RGB_565 }
      val decoded = runCatching { BitmapFactory.decodeFile(diskFile.absolutePath, opts) }.getOrNull()
      if (decoded != null) return decoded
      runCatching { diskFile.delete() }
    }

    val uri = runCatching { Uri.parse(uriKey) }.getOrNull() ?: return null
    var pfd: ParcelFileDescriptor? = null
    var renderer: PdfRenderer? = null
    try {
      pfd = if (uri.scheme == "file") {
        val path = uri.path ?: return null
        val f = File(path)
        if (!f.exists() || !f.canRead()) return null
        ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)
      } else {
        context.contentResolver.openFileDescriptor(uri, "r")
      } ?: return null

      renderer = PdfRenderer(pfd)
      if (renderer.pageCount <= 0) return null

      val bmp = renderer.openPage(0).use { page ->
        val pw = page.width.coerceAtLeast(1)
        val ph = page.height.coerceAtLeast(1)
        val aspect = (pw.toFloat() / ph.toFloat()).coerceIn(0.45f, 2.2f)
        val w = TARGET_WIDTH_PX
        val h = (w.toFloat() / aspect).roundToInt().coerceIn(72, MAX_HEIGHT_PX)
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        try {
          out.eraseColor(Color.WHITE)
          page.render(out, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
          out.setHasAlpha(false)
          out
        } catch (t: Throwable) {
          out.recycle()
          throw t
        }
      }

      if (cacheEpoch.get() == myEpoch) {
        saveThumbToDisk(diskFile, thumbDir, bmp)
      }
      return bmp
    } finally {
      runCatching { renderer?.close() }
      runCatching { pfd?.close() }
    }
  }

  private fun saveThumbToDisk(file: File, dir: File, bmp: Bitmap) {
    runCatching {
      val tmp = File(dir, "${file.name}.tmp")
      tmp.outputStream().use { out ->
        val fmt = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
          Bitmap.CompressFormat.WEBP_LOSSY
        } else {
          @Suppress("DEPRECATION")
          Bitmap.CompressFormat.WEBP
        }
        bmp.compress(fmt, 82, out)
      }
      if (!tmp.renameTo(file)) {
        runCatching { tmp.delete() }
      }
      val files = dir.listFiles()
      if (files != null && files.size > MAX_DISK_FILES) {
        files.sortBy { it.lastModified() }
        for (i in 0 until (files.size - MAX_DISK_FILES)) {
          files[i].delete()
        }
      }
    }
  }

  private fun hashKey(raw: String): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
    val sb = StringBuilder(24)
    for (i in 0 until 12) {
      val b = digest[i].toInt() and 0xFF
      sb.append("0123456789abcdef"[b ushr 4])
      sb.append("0123456789abcdef"[b and 0x0F])
    }
    return sb.toString()
  }
}
