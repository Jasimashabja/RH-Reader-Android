package com.rhreader.app.pdf

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.rhreader.app.data.CacheStorageHelper
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * Lightweight off-thread helper for clearing RH-Reader's temp stream & legacy cover cache directories.
 */
internal object PdfThumbnailCache {
  private val mainHandler = Handler(Looper.getMainLooper())
  private val cleanupExecutor = ThreadPoolExecutor(
    1,
    1,
    15L,
    TimeUnit.SECONDS,
    LinkedBlockingQueue(),
  ) { r ->
    Thread(r, "rh-cache-clean").apply {
      isDaemon = true
      priority = Thread.MIN_PRIORITY + 1
    }
  }.apply { allowCoreThreadTimeOut(true) }

  fun trimMemory() {
    // Home uses crisp native VectorDrawable category icons with zero thumbnail bitmap RAM.
  }

  fun clearAllAsync(context: Context, onDone: ((Long) -> Unit)? = null) {
    val appCtx = context.applicationContext
    cleanupExecutor.execute {
      val freed = runCatching { CacheStorageHelper.clearCoverAndTempCache(appCtx.cacheDir) }.getOrDefault(0L)
      if (onDone != null) {
        mainHandler.post { onDone(freed) }
      }
    }
  }
}
