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
import android.view.HapticFeedbackConstants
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
  private val maxSavedFiles: Int,
  private val database: ReaderDatabase,
  private val onThemeChanged: (Boolean) -> Unit,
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
  private val themeTogglePill: LinearLayout
  private val themeToggleLabel: TextView

  private var lastPersistedKey: PersistedReadingKey? = null
  private var lastHudPulseMs = 0L
  private var hudShown = false
  private var themeToggleShown = false
  private var lastJumpOriginPage: Int? = null

  private val hideHudRunnable = Runnable {
    if (jumpOverlay.visibility != VISIBLE) {
      hudShown = false
      hudPill.setPillVisible(false)
    }
  }

  private val hideThemeToggleRunnable = Runnable {
    if (jumpOverlay.visibility != VISIBLE) {
      setThemeToggleVisible(false)
    }
  }

  private val saveStateRunnable = Runnable {
    buildCurrentSnapshot()?.let { snap ->
      database.enqueueUpsert(snap, maxSavedFiles)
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
      onDismiss = {
        setThemeToggleVisible(false)
        scheduleHudFade()
      },
      onJumpToPage = { pageOneBased ->
        setThemeToggleVisible(false)
        val targetIdx = (pageOneBased - 1).coerceIn(0, (totalPages - 1).coerceAtLeast(0))
        if (targetIdx != currentPage) {
          lastJumpOriginPage = currentPage + 1
        }
        pdfCanvasView?.jumpToPage(targetIdx)
        pulseHud(force = true)
      },
      onToggleSinglePageMode = {
        pdfCanvasView?.toggleSinglePageMode(focusPage = currentPage)
      },
    )
    addView(jumpOverlay, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

    // Top-right Liquid Glass Light/Dark toggle (floats cleanly above Jump overlay too).
    themeToggleLabel = TextView(context).apply {
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
      typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
      letterSpacing = 0.02f
    }
    themeTogglePill = LinearLayout(context).apply {
      orientation = LinearLayout.HORIZONTAL
      gravity = Gravity.CENTER_VERTICAL
      setPadding(context.dp(13f), context.dp(8f), context.dp(14f), context.dp(8f))
      elevation = context.dpF(8f)
      isClickable = true
      attachPressScale(0.95f)
      addView(
        VectorIconView(context, if (darkMode) IconKind.MOON else IconKind.SUN, 0xFFFFF5EB.toInt()),
        LinearLayout.LayoutParams(context.dp(16f), context.dp(16f)),
      )
      addView(
        themeToggleLabel,
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
          marginStart = context.dp(6f)
        },
      )
      setOnClickListener {
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        val nextDark = !darkMode
        applyTheme(nextDark)
        onThemeChanged(nextDark)
        schedulePersistIfChanged()
        if (jumpOverlay.visibility != VISIBLE) {
          showThemeToggle(autoHideMs = 5000L)
        }
      }
      alpha = 0f
      visibility = GONE
    }
    addView(
      themeTogglePill,
      LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END).apply {
        topMargin = context.dp(14f)
        marginEnd = context.dp(16f)
      },
    )
    applyThemeToggleAppearance(darkMode)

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
    val toggleLp = themeTogglePill.layoutParams as? LayoutParams
    val targetToggleTop = topPx + context.dp(14f)
    if (toggleLp != null && toggleLp.topMargin != targetToggleTop) {
      toggleLp.topMargin = targetToggleTop
      themeTogglePill.layoutParams = toggleLp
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
    applyThemeToggleAppearance(dark)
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
            activeWeb.loadDocumentHtml(nextHtml, dark, initialScrollY = 0, horizontalMode = singlePageMode && compiled.isSlideDeck)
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
      database.enqueueUpsert(snap, maxSavedFiles)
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
    mainHandler.removeCallbacks(hideThemeToggleRunnable)
    mainHandler.removeCallbacks(saveStateRunnable)
    buildCurrentSnapshot()?.let { snap ->
      database.enqueueUpsert(snap, maxSavedFiles)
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
          val restoredSingle = (saved?.singlePageMode == true) && compiled.isSlideDeck
          mainHandler.post {
            if (cancelled.get()) return@post
            mountHtmlViewer(compiled, firstHtml, initialDark, restoredScrollY, restoredSingle)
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
        updatePdfHud()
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
    showThemeToggle(autoHideMs = 5000L)
    schedulePersistIfChanged()
  }

  private fun mountHtmlViewer(
    compiled: CompiledHtml,
    firstHtml: String,
    initialDark: Boolean,
    restoredScrollY: Int,
    restoredSingle: Boolean,
  ) {
    activeFutures.clear()
    removeLoadingOverlay()
    keepScreenOn = true
    compiledHtml = compiled
    zoom = 1f
    currentPage = 0
    totalPages = 0
    scrollY = restoredScrollY
    singlePageMode = restoredSingle
    stateLoaded = true

    val wv = ReaderWebView(
      context = context,
      onScrollChangedCallback = { nextY, progress ->
        val moved = nextY != scrollY
        scrollY = nextY
        htmlProgress = progress
        hudPill.updateProgress(progress, singlePageMode = singlePageMode && compiled.isSlideDeck, onClickPill = { onHudPillClicked() })
        if (moved) {
          pulseHud(force = false)
          schedulePersistIfChanged()
        }
      },
      onSingleTapCallback = { toggleHudOnTap() },
      onDoubleTapCallback = if (compiled.isSlideDeck) {
        {
          performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
          val nextSingle = !singlePageMode
          singlePageMode = nextSingle
          val targetDark = darkMode
          hudPill.updateProgress(htmlProgress, singlePageMode = nextSingle, onClickPill = { onHudPillClicked() })
          pulseHud(force = true)
          schedulePersistIfChanged()
          val gen = htmlRenderGen.incrementAndGet()
          ioExecutor.execute {
            if (cancelled.get() || htmlRenderGen.get() != gen) return@execute
            val nextHtml = compiled.render(targetDark, nextSingle)
            mainHandler.post {
              if (!cancelled.get() && htmlRenderGen.get() == gen && darkMode == targetDark && singlePageMode == nextSingle) {
                webView?.loadDocumentHtml(nextHtml, targetDark, initialScrollY = 0, horizontalMode = nextSingle)
              }
            }
          }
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
    wv.loadDocumentHtml(htmlToLoad, darkMode, restoredScrollY, horizontalMode = singlePageMode && compiled.isSlideDeck)
    hudPill.updateProgress(htmlProgress, singlePageMode = singlePageMode && (compiledHtml?.isSlideDeck == true), onClickPill = { onHudPillClicked() })
    pulseHud(force = true)
    showThemeToggle(autoHideMs = 5000L)
    schedulePersistIfChanged()
  }

  private fun onHudPillClicked() {
    if (isPdf && totalPages > 1) {
      mainHandler.removeCallbacks(hideHudRunnable)
      hudShown = false
      hudPill.setPillVisible(false)
      jumpOverlay.show(currentPage + 1, totalPages, darkMode, singlePageMode = singlePageMode, previousPageOneBased = lastJumpOriginPage)
      showThemeToggle(autoHideMs = 0L)
    } else {
      if (themeToggleShown) {
        setThemeToggleVisible(false)
      } else {
        showThemeToggle(autoHideMs = 5000L)
      }
    }
  }

  private fun applyThemeToggleAppearance(dark: Boolean) {
    val surface = if (dark) 0xE61C0A12.toInt() else 0xEB6B0A28.toInt()
    val topBorder = if (dark) 0x48FFF0E0 else 0x56FFF0E0
    val bottomBorder = if (dark) 0x14FFF0E0 else 0x1CFFF0E0
    val creamText = 0xFFFFF5EB.toInt()
    themeTogglePill.background = glassPanel(surface, context.dpF(20f), topBorder, bottomBorder, context.dp(1f).coerceAtLeast(1))
    themeToggleLabel.setTextColor(creamText)
    themeToggleLabel.text = if (dark) "Dark" else "Light"
    if (themeTogglePill.childCount > 0) {
      val nextIcon = VectorIconView(context, if (dark) IconKind.MOON else IconKind.SUN, creamText)
      themeTogglePill.removeViewAt(0)
      themeTogglePill.addView(nextIcon, 0, LinearLayout.LayoutParams(context.dp(16f), context.dp(16f)))
    }
  }

  private fun showThemeToggle(autoHideMs: Long) {
    if (hasError) return
    mainHandler.removeCallbacks(hideThemeToggleRunnable)
    setThemeToggleVisible(true)
    if (autoHideMs > 0L) {
      mainHandler.postDelayed(hideThemeToggleRunnable, autoHideMs)
    }
  }

  private fun setThemeToggleVisible(show: Boolean) {
    if (themeToggleShown == show) return
    themeToggleShown = show
    themeTogglePill.animate().cancel()
    val slideY = -context.dpF(10f)
    if (show) {
      if (themeTogglePill.visibility != VISIBLE) {
        themeTogglePill.alpha = 0f
        themeTogglePill.translationY = slideY
        themeTogglePill.visibility = VISIBLE
      }
      themeTogglePill.animate()
        .alpha(1f)
        .translationY(0f)
        .setDuration(160L)
        .withEndAction(null)
        .start()
    } else {
      mainHandler.removeCallbacks(hideThemeToggleRunnable)
      themeTogglePill.animate()
        .alpha(0f)
        .translationY(slideY)
        .setDuration(160L)
        .withEndAction {
          if (!themeToggleShown) themeTogglePill.visibility = GONE
        }
        .start()
    }
  }

  private fun updatePdfHud() {
    val count = totalPages.coerceAtLeast(1)
    hudPill.updatePaginated(
      currentPageOneBased = (currentPage + 1).coerceIn(1, count),
      totalPages = count,
      zoom = zoom,
      singlePageMode = singlePageMode,
      onClickPill = { onHudPillClicked() },
    )
  }

  private fun toggleHudOnTap() {
    if (hudShown) {
      mainHandler.removeCallbacks(hideHudRunnable)
      hudShown = false
      hudPill.setPillVisible(false)
      if (jumpOverlay.visibility != VISIBLE) {
        setThemeToggleVisible(false)
      }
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
    mainHandler.removeCallbacks(hideHudRunnable)
    mainHandler.removeCallbacks(hideThemeToggleRunnable)
    hudShown = false
    hudPill.setPillVisible(false)
    setThemeToggleVisible(false)
    jumpOverlay.visibility = GONE
    errorView?.let { removeView(it) }

    val primaryText = if (darkMode) 0xFFF3F4F6.toInt() else 0xFF111827.toInt()
    val secondaryText = if (darkMode) 0xFF9CA3AF.toInt() else 0xFF4B5563.toInt()
    val removeBg = if (darkMode) 0x18FFFFFF else 0x120F172A
    val removeBorder = if (darkMode) 0x28FFFFFF else 0x220F172A
    val removeText = if (darkMode) 0xFFF3DEC8.toInt() else 0xFF8F0B2F.toInt()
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
        setTextColor(0xFFFFF5EB.toInt())
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        setPadding(context.dp(20f), context.dp(10f), context.dp(20f), context.dp(10f))
        background = withRipple(roundRect(0xFF8F0B2F.toInt(), context.dpF(12f)), 0x33FFF0E0)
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
              if (read < 0) break
              if (read == 0) continue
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
