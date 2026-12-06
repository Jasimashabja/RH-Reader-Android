package com.rhreader.app.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.rhreader.app.converter.CompiledHtml
import com.rhreader.app.converter.DocxToHtml
import com.rhreader.app.converter.LegacyOfficeToHtml
import com.rhreader.app.converter.PptxToHtml
import com.rhreader.app.converter.XlsxToHtml
import com.rhreader.app.data.ReaderDatabase
import com.rhreader.app.data.SavedDocumentState
import com.rhreader.app.pdf.OpenedPdfHandle
import com.rhreader.app.pdf.PdfDocumentController
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/** Pure timestamp-free key so HUD fades/taps never trigger spurious SQLite writes. */
private data class PersistedReadingKey(
  val pageIndex: Int,
  val totalPages: Int,
  val scrollY: Int,
  val zoom: Float,
  val darkMode: Boolean,
  val singlePageMode: Boolean,
)

/**
 * Pure, button-free document viewer container built on native Android Views.
 * - Parallel SQLite restore + PDF open/pre-render or zero-temp-file HTML compilation.
 * - Leak-proof AtomicBoolean + AtomicReference cancellation on Back press.
 * - Live system Dark/Light mode switching with zero reading-position loss.
 */
@SuppressLint("ViewConstructor")
internal class ReaderView(
  context: Context,
  private val uri: Uri,
  private val uriKey: String,
  private val displayName: String,
  private val extension: String,
  initialDarkMode: Boolean,
  private val database: ReaderDatabase,
  private val onRemoveFromRecents: () -> Unit,
  private val onBack: () -> Unit,
) : FrameLayout(context) {

  private val mainHandler = Handler(Looper.getMainLooper())
  private val isPdf = extension.equals("pdf", ignoreCase = true)
  private val cancelled = AtomicBoolean(false)
  private val released = AtomicBoolean(false)
  private val htmlRenderGen = AtomicInteger(0)
  private val activeFutures = CopyOnWriteArrayList<Future<*>>()

  private var darkMode = initialDarkMode
  private var stateLoaded = false
  private var hasError = false

  private var currentPage = 0
  private var totalPages = 0
  private var scrollY = 0
  private var htmlProgress = 0f
  private var zoom = 1f
  private var singlePageMode = false

  private var topInsetPx = 0
  private var bottomInsetPx = 0
  private var imeBottomPx = 0

  private var pdfController: PdfDocumentController? = null
  private var pdfCanvasView: PdfCanvasView? = null
  private var compiledHtml: CompiledHtml? = null
  private var webView: ReaderWebView? = null
  private var loadingOverlay: LinearLayout? = null
  private var loadingLabel: TextView? = null
  private var loadingSkeleton: PageSkeletonView? = null
  private var errorView: LinearLayout? = null

  private val hudPill: PageHudPillView
  private val jumpOverlay: JumpToPageOverlayView

  private var lastPersistedKey: PersistedReadingKey? = null
  private var lastHudPulseMs = 0L
  private var hudShown = false

  private val hideHudRunnable = Runnable {
    if (jumpOverlay.visibility != VISIBLE) {
      hudShown = false
      hudPill.setPillVisible(false)
    }
  }

  private val saveStateRunnable = Runnable {
    buildCurrentSnapshot()?.let { snap ->
      database.enqueueUpsert(snap)
    }
  }

  init {
    setBackgroundColor(if (darkMode) 0xFF06070A.toInt() else 0xFFE6E9EF.toInt())

    // Loading state view
    val loading = LinearLayout(context).apply {
      orientation = LinearLayout.VERTICAL
      gravity = Gravity.CENTER
      val skeleton = PageSkeletonView(context, darkMode)
      loadingSkeleton = skeleton
      addView(skeleton, LinearLayout.LayoutParams(context.dp(156f), context.dp(208f)))
      val label = TextView(context).apply {
        text = displayName
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        setTextColor(if (darkMode) 0xFFD1D5DB.toInt() else 0xFF374151.toInt())
        maxLines = 2
        gravity = Gravity.CENTER
      }
      loadingLabel = label
      addView(
        label,
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
          topMargin = context.dp(12f)
          marginStart = context.dp(24f)
          marginEnd = context.dp(24f)
        },
      )
    }
    loadingOverlay = loading
    addView(loading, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

    // Minimal auto-fading HUD pill (ZERO buttons)
    hudPill = PageHudPillView(context).apply {
      applyTheme(darkMode)
    }
    addView(
      hudPill,
      LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
        bottomMargin = context.dp(16f)
      },
    )

    // On-demand Jump-to-Page overlay (only shown when user taps page pill on multi-page PDFs)
    jumpOverlay = JumpToPageOverlayView(
      context = context,
      onDismiss = { scheduleHudFade() },
      onJumpToPage = { pageOneBased ->
        val targetIdx = (pageOneBased - 1).coerceIn(0, (totalPages - 1).coerceAtLeast(0))
        pdfCanvasView?.jumpToPage(targetIdx)
        pulseHud(force = true)
      },
    )
    addView(jumpOverlay, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

    startParallelOpen()
  }

  fun isJumpOverlayVisible(): Boolean = jumpOverlay.visibility == VISIBLE

  fun dismissJumpOverlay(): Boolean {
    if (jumpOverlay.visibility == VISIBLE) {
      jumpOverlay.dismissOverlay()
      return true
    }
    return false
  }

  fun setSystemInsets(topPx: Int, bottomPx: Int, imePx: Int) {
    topInsetPx = topPx
    bottomInsetPx = bottomPx
    imeBottomPx = imePx

    pdfCanvasView?.setSystemInsets(topPx, bottomPx)
    webView?.let { wv ->
      val lp = wv.layoutParams as? MarginLayoutParams
      if (lp != null && (lp.topMargin != topPx || lp.bottomMargin != bottomPx)) {
        lp.topMargin = topPx
        lp.bottomMargin = bottomPx
        wv.layoutParams = lp
      }
    }
    val pillLp = hudPill.layoutParams as? LayoutParams
    val targetPillBottom = bottomPx + context.dp(16f)
    if (pillLp != null && pillLp.bottomMargin != targetPillBottom) {
      pillLp.bottomMargin = targetPillBottom
      hudPill.layoutParams = pillLp
    }
    jumpOverlay.setImeBottomInset(maxOf(bottomPx, imePx))
  }

  fun applyTheme(dark: Boolean) {
    if (darkMode == dark) return
    darkMode = dark
    setBackgroundColor(if (dark) 0xFF06070A.toInt() else 0xFFE6E9EF.toInt())
    loadingLabel?.setTextColor(if (dark) 0xFFD1D5DB.toInt() else 0xFF374151.toInt())
    loadingSkeleton?.applyTheme(dark)
    hudPill.applyTheme(dark)
    if (jumpOverlay.visibility == VISIBLE) {
      jumpOverlay.applyTheme(dark)
    }
    pdfCanvasView?.setDarkMode(dark)

    // Re-wrap HTML in <1ms on a background thread without re-parsing XML/ZIP!
    val compiled = compiledHtml
    val activeWeb = webView
    if (compiled != null && activeWeb != null) {
      val gen = htmlRenderGen.incrementAndGet()
      ioExecutor.execute {
        if (cancelled.get() || htmlRenderGen.get() != gen) return@execute
        val nextHtml = compiled.render(dark, singlePageMode)
        mainHandler.post {
          if (!cancelled.get() && htmlRenderGen.get() == gen && darkMode == dark) {
            activeWeb.loadDocumentHtml(nextHtml, dark, initialScrollY = 0)
          }
        }
      }
    }

    if (errorView != null) {
      val msg = (errorView?.tag as? String) ?: "Unable to open this file."
      showError(msg)
    }
    schedulePersistIfChanged()
  }

  fun onHostStop() {
    mainHandler.removeCallbacks(saveStateRunnable)
    buildCurrentSnapshot()?.let { snap ->
      database.enqueueUpsert(snap)
    }
    pdfController?.trimMemory()
  }

  fun release() {
    if (!released.compareAndSet(false, true)) return
    keepScreenOn = false
    cancelled.set(true)
    for (f in activeFutures) f.cancel(true)
    activeFutures.clear()
    mainHandler.removeCallbacks(hideHudRunnable)
    mainHandler.removeCallbacks(saveStateRunnable)
    buildCurrentSnapshot()?.let { snap ->
      database.enqueueUpsert(snap)
    }
    pdfController?.closeAsync()
    pdfController = null
    webView?.destroySafely()
    webView = null
  }

  private fun startParallelOpen() {
    val initialDark = darkMode
    val appCtx = context.applicationContext
    val dm = resources.displayMetrics
    val vpW = dm.widthPixels.coerceAtLeast(240)
    val vpH = dm.heightPixels.coerceAtLeast(240)
    val hInsetPx = context.dp(16f)

    // Kick off FIFO SQLite state read in parallel with native file opening.
    val savedFuture = database.submitGetState(uriKey)

    if (isPdf) {
      val handleRef = AtomicReference<OpenedPdfHandle?>(null)
      val handleFuture = ioExecutor.submit<OpenedPdfHandle> {
        val opened = PdfDocumentController.openHandle(appCtx, uri, cancelled)
        handleRef.set(opened)
        if (cancelled.get()) {
          handleRef.getAndSet(null)?.close()
          throw InterruptedException("Cancelled")
        }
        opened
      }

      activeFutures.add(handleFuture)
      val coordFuture = ioExecutor.submit(Runnable {
        try {
          val saved = runCatching { savedFuture.get() }.getOrNull()
          val restoredZoom = (saved?.zoom ?: 1f).coerceIn(1f, 4.5f)
          val restoredSingle = saved?.singlePageMode ?: false
          val restoredPage = saved?.pageIndex ?: 0

          handleFuture.get()
          val handle = handleRef.getAndSet(null) ?: throw InterruptedException("Cancelled")
          val controller = PdfDocumentController.finalizeWithPreRender(
            handle = handle,
            initialPageHint = restoredPage,
            viewportWidthPx = vpW,
            viewportHeightPx = vpH,
            horizontalInsetPx = hInsetPx,
            singlePageMode = restoredSingle,
            zoom = restoredZoom,
            darkMode = initialDark,
            cancelled = cancelled,
          )
          if (cancelled.get()) {
            controller.closeAsync()
            return@Runnable
          }
          val finalPage = if (controller.pageCount > 0) restoredPage.coerceIn(0, controller.pageCount - 1) else 0
          mainHandler.post {
            if (cancelled.get()) {
              controller.closeAsync()
              return@post
            }
            mountPdfViewer(controller, finalPage, restoredZoom, restoredSingle)
          }
        } catch (_: InterruptedException) {
          handleFuture.cancel(true)
          handleRef.getAndSet(null)?.close()
        } catch (t: Throwable) {
          handleFuture.cancel(true)
          handleRef.getAndSet(null)?.close()
          val msg = (t.cause ?: t).message ?: "Unable to open this file."
          if (!cancelled.get()) {
            mainHandler.post {
              if (!cancelled.get()) showError(msg)
            }
          }
        }
      })
      activeFutures.add(coordFuture)
    } else {
      val compileFuture = ioExecutor.submit<Pair<CompiledHtml, String>> {
        val compiled = compileUriToHtml(appCtx, uri, displayName, extension, cancelled)
        compiled to compiled.render(initialDark)
      }

      activeFutures.add(compileFuture)
      val coordFuture = ioExecutor.submit(Runnable {
        try {
          val saved = runCatching { savedFuture.get() }.getOrNull()
          val (compiled, firstHtml) = compileFuture.get()
          if (cancelled.get()) return@Runnable
          val restoredScrollY = saved?.scrollY ?: 0
          mainHandler.post {
            if (cancelled.get()) return@post
            mountHtmlViewer(compiled, firstHtml, initialDark, restoredScrollY)
          }
        } catch (_: InterruptedException) {
          compileFuture.cancel(true)
        } catch (t: Throwable) {
          compileFuture.cancel(true)
          val msg = (t.cause ?: t).message ?: "Unable to open this file."
          if (!cancelled.get()) {
            mainHandler.post {
              if (!cancelled.get()) showError(msg)
            }
          }
        }
      })
      activeFutures.add(coordFuture)
    }
  }

  private fun mountPdfViewer(
    controller: PdfDocumentController,
    startPage: Int,
    restoredZoom: Float,
    restoredSingle: Boolean,
  ) {
    activeFutures.clear()
    removeLoadingOverlay()
    keepScreenOn = true
    pdfController = controller
    totalPages = controller.pageCount
    currentPage = startPage
    zoom = restoredZoom
    singlePageMode = restoredSingle
    stateLoaded = true

    val canvasView = PdfCanvasView(
      context = context,
      controller = controller,
      initialDarkMode = darkMode,
      initialSinglePageMode = restoredSingle,
      initialPage = startPage,
      initialZoom = restoredZoom,
      onPageChanged = { page ->
        if (currentPage != page) {
          currentPage = page
          updatePdfHud()
          pulseHud(force = true)
          schedulePersistIfChanged()
        }
      },
      onZoomChanged = { z ->
        zoom = z
        updatePdfHud()
        if (z > 1.05f) pulseHud(force = false)
        schedulePersistIfChanged()
      },
      onSinglePageModeChanged = { single ->
        singlePageMode = single
        pulseHud(force = true)
        schedulePersistIfChanged()
      },
      onSingleTap = { toggleHudOnTap() },
    )
    canvasView.setSystemInsets(topInsetPx, bottomInsetPx)
    pdfCanvasView = canvasView
    addView(canvasView, 0, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

    updatePdfHud()
    pulseHud(force = true)
    schedulePersistIfChanged()
  }

  private fun mountHtmlViewer(
    compiled: CompiledHtml,
    firstHtml: String,
    initialDark: Boolean,
    restoredScrollY: Int,
  ) {
    activeFutures.clear()
    removeLoadingOverlay()
    keepScreenOn = true
    compiledHtml = compiled
    singlePageMode = false
    zoom = 1f
    currentPage = 0
    totalPages = 0
    scrollY = restoredScrollY
    stateLoaded = true

    val wv = ReaderWebView(
      context = context,
      onScrollChangedCallback = { nextY, progress ->
        val moved = nextY != scrollY
        scrollY = nextY
        htmlProgress = progress
        hudPill.updateProgress(progress, singlePageMode = singlePageMode && compiled.isSlideDeck)
        if (moved) {
          pulseHud(force = false)
          schedulePersistIfChanged()
        }
      },
      onSingleTapCallback = { toggleHudOnTap() },
      onDoubleTapCallback = if (compiled.isSlideDeck) {
        {
          singlePageMode = !singlePageMode
          val nextHtml = compiled.render(darkMode, singlePageMode)
          webView?.loadDocumentHtml(nextHtml, darkMode, initialScrollY = 0)
          pulseHud(force = true)
          schedulePersistIfChanged()
        }
      } else {
        null
      },
    )
    webView = wv
    val lp = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT).apply {
      topMargin = topInsetPx
      bottomMargin = bottomInsetPx
    }
    addView(wv, 0, lp)

    val htmlToLoad = if (darkMode == initialDark && !singlePageMode) firstHtml else compiled.render(darkMode, singlePageMode)
    wv.loadDocumentHtml(htmlToLoad, darkMode, restoredScrollY)
    hudPill.updateProgress(htmlProgress, singlePageMode = singlePageMode && (compiledHtml?.isSlideDeck == true))
    pulseHud(force = true)
    schedulePersistIfChanged()
  }

  private fun updatePdfHud() {
    val count = totalPages.coerceAtLeast(1)
    hudPill.updatePaginated(
      currentPageOneBased = (currentPage + 1).coerceIn(1, count),
      totalPages = count,
      zoom = zoom,
      singlePageMode = singlePageMode,
      onClickJump = if (count > 1) {
        {
          hudPill.setPillVisible(false)
          hudShown = false
          jumpOverlay.show(currentPage + 1, count, darkMode)
        }
      } else {
        null
      },
    )
  }

  private fun toggleHudOnTap() {
    if (hudShown) {
      mainHandler.removeCallbacks(hideHudRunnable)
      hudShown = false
      hudPill.setPillVisible(false)
    } else {
      pulseHud(force = true)
    }
  }

  private fun pulseHud(force: Boolean) {
    if (hasError || jumpOverlay.visibility == VISIBLE) return
    val now = System.currentTimeMillis()
    if (!hudShown || force || now - lastHudPulseMs >= 300L) {
      lastHudPulseMs = now
      hudShown = true
      hudPill.setPillVisible(true)
      scheduleHudFade()
    }
  }

  private fun scheduleHudFade() {
    mainHandler.removeCallbacks(hideHudRunnable)
    mainHandler.postDelayed(hideHudRunnable, 1400L)
  }

  private fun buildCurrentSnapshot(): SavedDocumentState? {
    if (!stateLoaded || hasError) return null
    return SavedDocumentState(
      uriKey = uriKey,
      displayName = displayName,
      extension = extension.lowercase(),
      pageIndex = currentPage,
      totalPages = totalPages,
      scrollY = scrollY,
      zoom = zoom,
      darkMode = darkMode,
      singlePageMode = singlePageMode,
      lastOpenedMs = System.currentTimeMillis(),
      themeOverride = null,
    )
  }

  private fun schedulePersistIfChanged() {
    if (!stateLoaded || hasError) return
    val key = PersistedReadingKey(
      pageIndex = currentPage,
      totalPages = totalPages,
      scrollY = scrollY,
      zoom = zoom,
      darkMode = darkMode,
      singlePageMode = singlePageMode,
    )
    if (key == lastPersistedKey) return
    lastPersistedKey = key
    mainHandler.removeCallbacks(saveStateRunnable)
    mainHandler.postDelayed(saveStateRunnable, 500L)
  }

  private fun removeLoadingOverlay() {
    loadingOverlay?.let { removeView(it) }
    loadingOverlay = null
    loadingLabel = null
    loadingSkeleton = null
  }

  private fun showError(message: String) {
    hasError = true
    keepScreenOn = false
    activeFutures.clear()
    removeLoadingOverlay()
    hudPill.setPillVisible(false)
    errorView?.let { removeView(it) }

    val primaryText = if (darkMode) 0xFFF3F4F6.toInt() else 0xFF111827.toInt()
    val secondaryText = if (darkMode) 0xFF9CA3AF.toInt() else 0xFF4B5563.toInt()
    val removeBg = if (darkMode) 0x18FFFFFF else 0x120F172A
    val removeBorder = if (darkMode) 0x28FFFFFF else 0x220F172A
    val removeText = if (darkMode) 0xFFFCA5A5.toInt() else 0xFFB91C1C.toInt()
    val stroke1 = context.dp(1f).coerceAtLeast(1)

    val container = LinearLayout(context).apply {
      tag = message
      orientation = LinearLayout.VERTICAL
      gravity = Gravity.CENTER
      val p = context.dp(32f)
      setPadding(p, p, p, p)

      val title = TextView(context).apply {
        text = "Cannot Open File"
        setTextColor(primaryText)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
      }
      addView(title)

      val body = TextView(context).apply {
        text = message
        setTextColor(secondaryText)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        gravity = Gravity.CENTER
      }
      addView(
        body,
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
          topMargin = context.dp(8f)
        },
      )

      val btnRow = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
      }

      val backBtn = TextView(context).apply {
        text = "Back"
        setTextColor(Color.WHITE)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setPadding(context.dp(20f), context.dp(10f), context.dp(20f), context.dp(10f))
        background = withRipple(roundRect(0xFFDC2626.toInt(), context.dpF(12f)), 0x33FFFFFF)
        setOnClickListener { onBack() }
      }
      btnRow.addView(backBtn)

      val removeBtn = TextView(context).apply {
        text = "Remove"
        setTextColor(removeText)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setPadding(context.dp(16f), context.dp(10f), context.dp(16f), context.dp(10f))
        background = withRipple(roundRect(removeBg, context.dpF(12f), removeBorder, stroke1), 0x22FFFFFF)
        setOnClickListener { onRemoveFromRecents() }
      }
      btnRow.addView(
        removeBtn,
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
          marginStart = context.dp(10f)
        },
      )

      addView(
        btnRow,
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
          topMargin = context.dp(20f)
        },
      )
    }

    errorView = container
    addView(container, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
  }

  private companion object {
    val ioExecutor: ExecutorService = Executors.newCachedThreadPool { r ->
      Thread(r, "rh-reader-io").apply { isDaemon = true }
    }

    fun compileUriToHtml(
      context: Context,
      uri: Uri,
      displayName: String,
      extension: String,
      cancelled: AtomicBoolean,
    ): CompiledHtml {
      val safeExt = extension.lowercase().replace(Regex("[^a-z0-9]"), "").ifEmpty { "txt" }
      val title = displayName.substringBeforeLast('.')

      val isOoxmlZip = safeExt == "docx" || safeExt == "pptx" || safeExt == "xlsx" || safeExt == "xlsm"
      // Zero-temp-file fast path for all streamable formats (MD, TXT, LOG, CSV, TSV, RTF, DOC, PPT).
      if (!isOoxmlZip) {
        val localPath = if (uri.scheme == "file") uri.path else null
        val stream = if (localPath != null) {
          val src = File(localPath)
          if (src.exists() && src.canRead()) src.inputStream() else error("File is unavailable.")
        } else {
          context.contentResolver.openInputStream(uri)
            ?: error("Permission expired or file is unavailable.")
        }
        return stream.use { input ->
          if (cancelled.get()) throw InterruptedException("Cancelled")
          LegacyOfficeToHtml.compileStream(title, safeExt, input)
        }
      }

      fun compileOoxml(file: File): CompiledHtml =
        when (safeExt) {
          "docx" -> DocxToHtml.compile(file)
          "pptx" -> PptxToHtml.compile(file)
          else -> XlsxToHtml.compile(file)
        }

      // Direct zero-copy path for local file:// DOCX/PPTX/XLSX.
      val localZipPath = if (uri.scheme == "file") uri.path else null
      if (localZipPath != null) {
        val src = File(localZipPath)
        if (src.exists() && src.canRead()) {
          return compileOoxml(src).copy(title = title)
        }
      }

      // Seekable temp file for content:// DOCX/PPTX/XLSX, deleted immediately after compile.
      val tempFile = File.createTempFile("rh_doc_", ".$safeExt", context.cacheDir)
      try {
        context.contentResolver.openInputStream(uri)?.use { input ->
          tempFile.outputStream().use { output ->
            val buf = ByteArray(64 * 1024)
            while (true) {
              if (cancelled.get()) throw InterruptedException("Cancelled")
              val read = input.read(buf)
              if (read <= 0) break
              output.write(buf, 0, read)
            }
          }
        } ?: error("Permission expired or file is unavailable.")

        if (cancelled.get()) throw InterruptedException("Cancelled")
        return compileOoxml(tempFile).copy(title = title)
      } finally {
        runCatching { tempFile.delete() }
      }
    }
  }
}
