package com.rhreader.app.ui

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.RenderEffect
import android.graphics.Shader
import android.os.Build
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.text.InputType
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.rhreader.app.ReadingMode
import com.rhreader.app.converter.CompiledHtml
import com.rhreader.app.converter.OdpToHtml
import com.rhreader.app.converter.OfficeDecryptor
import com.rhreader.app.converter.OfficePasswordRequiredException
import com.rhreader.app.converter.OoxmlHelper
import com.rhreader.app.converter.DocxToHtml
import com.rhreader.app.converter.LegacyOfficeToHtml
import com.rhreader.app.converter.PptxToHtml
import com.rhreader.app.converter.XlsxToHtml
import com.rhreader.app.data.DocumentAccessHelper
import com.rhreader.app.data.DocumentUnavailableException
import com.rhreader.app.data.UnsupportedFormatException
import com.rhreader.app.data.LocalDocumentProvider
import com.rhreader.app.data.PdfLayoutDefault
import com.rhreader.app.data.ReaderDatabase
import com.rhreader.app.data.ReaderPrefs
import com.rhreader.app.data.SavedDocumentState
import com.rhreader.app.pdf.OpenedPdfHandle
import com.rhreader.app.pdf.PdfDocumentController
import java.io.File
import java.io.FileNotFoundException
import java.util.concurrent.ExecutorService
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.roundToInt
import java.util.Locale

/** Pure timestamp-free key so HUD fades/taps never trigger spurious SQLite writes. */
private data class PersistedReadingKey(
  val pageIndex: Int,
  val totalPages: Int,
  val scrollY: Int,
  val zoom: Float,
  val readingMode: ReadingMode,
  val singlePageMode: Boolean,
  val bookmarks: List<Int>,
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
  private val prefs: ReaderPrefs,
  private val isSystemNight: Boolean,
  private val database: ReaderDatabase,
  private val persistInHistory: Boolean = true,
  private val onSystemBarDarkChanged: (Boolean) -> Unit,
  private val onRemoveFromRecents: () -> Unit,
  private val onFileUnavailable: (() -> Unit)? = null,
  private val onErrorShown: (() -> Unit)? = null,
  private val onBack: () -> Unit,
) : FrameLayout(context) {

  private val mainHandler = Handler(Looper.getMainLooper())
  private val isPdf = extension.equals("pdf", ignoreCase = true)
  private val cancelled = AtomicBoolean(false)
  private val released = AtomicBoolean(false)
  private val htmlRenderGen = AtomicInteger(0)
  private val activeFutures = CopyOnWriteArrayList<Future<*>>()

  private val maxSavedFiles: Int = prefs.maxSavedFilesForDb
  private var readingMode = prefs.resolveInitialReadingMode(isSystemNight)
  private val darkMode: Boolean get() = readingMode == ReadingMode.DARK
  private var stateLoaded = false
  private var hasError = false
  private var awaitingPasswordPrompt = false
  private var lastPasswordWrong = false

  private var currentPage = 0
  private var totalPages = 0
  private var scrollY = 0
  private var htmlProgress = 0f
  private var zoom = 1f
  private var singlePageMode = false

  private var leftInsetPx = 0
  private var topInsetPx = 0
  private var rightInsetPx = 0
  private var bottomInsetPx = 0
  private var imeBottomPx = 0

  private var pdfController: PdfDocumentController? = null
  private var pdfCanvasView: PdfCanvasView? = null
  private var compiledHtml: CompiledHtml? = null
  private var webView: ReaderWebView? = null
  private var slideDeckPager: SlideDeckPagerView? = null
  private var loadingOverlay: LinearLayout? = null
  private var loadingLabel: TextView? = null
  private var loadingSkeleton: PageSkeletonView? = null
  private var errorView: LinearLayout? = null

  private val hudPill: PageHudPillView
  private var jumpOverlay: JumpToPageOverlayView? = null
  private val modeSwitcherPill: ReadingModePillView

  private var lastPersistedKey: PersistedReadingKey? = null
  private var lastFlushedKey: PersistedReadingKey? = null
  private var lastHudPulseMs = 0L
  private var hudShown = false
  private var themeToggleShown = false
  private var lastJumpOriginPage: Int? = null
  private var lastSlideToggleMs = 0L
  private var bookmarks: List<Int> = emptyList()

  private val showLoadingRunnable = Runnable {
    if (!stateLoaded && !hasError && !cancelled.get()) {
      ensureLoadingOverlay().visibility = VISIBLE
    }
  }

  private val hideHudRunnable = Runnable {
    if (jumpOverlay?.visibility != VISIBLE) {
      hudShown = false
      hudPill.setPillVisible(false)
    }
  }

  private val hideThemeToggleRunnable = Runnable {
    if (jumpOverlay?.visibility != VISIBLE) {
      setThemeToggleVisible(false)
    }
  }

  private val saveStateRunnable = Runnable {
    val key = currentReadingKey()
    buildCurrentSnapshot()?.let { snap ->
      lastFlushedKey = key
      database.enqueueUpsert(snap, maxSavedFiles)
    }
  }

  init {
    setBackgroundColor(canvasBgFor(readingMode))

    // Minimal auto-fading HUD pill (ZERO buttons)
    hudPill = PageHudPillView(context).apply {
      }
    addView(
      hudPill,
      LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
        bottomMargin = context.dp(16f)
      },
    )

    // Top-right 3-mode switcher (White | Paper | Dark), floating cleanly above lazy Jump sheet.
    modeSwitcherPill = ReadingModePillView(
      context = context,
      initialMode = readingMode,
      onModeSelected = { nextMode ->
        applyReadingMode(nextMode)
        schedulePersistIfChanged()
        if (jumpOverlay?.visibility != VISIBLE) {
          showThemeToggle(autoHideMs = 5000L)
        }
      },
    ).apply {
      alpha = 0f
      visibility = GONE
    }
    addView(
      modeSwitcherPill,
      LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END).apply {
        topMargin = context.dp(14f)
        marginEnd = context.dp(14f)
      },
    )

    // Launch native file open + SQLite state query after all non-null fields are safely initialized.
    // Loading skeleton is 100% lazy: never allocated unless opening takes > 110ms!
    mainHandler.postDelayed(showLoadingRunnable, 110L)
    startParallelOpen()
  }

  private fun ensureLoadingOverlay(): LinearLayout {
    loadingOverlay?.let { return it }
    val loading = LinearLayout(context).apply {
      orientation = LinearLayout.VERTICAL
      gravity = Gravity.CENTER
      val skeleton = PageSkeletonView(context, darkMode)
      loadingSkeleton = skeleton
      addView(skeleton, LinearLayout.LayoutParams(context.dp(156f), context.dp(208f)))
      val label = TextView(context).apply {
        text = displayName
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        setTextColor(
          when (readingMode) {
            ReadingMode.DARK -> 0xFFD8CFC2.toInt()
            ReadingMode.PAPER -> 0xFF5A5248.toInt()
            ReadingMode.WHITE -> 0xFF4B5563.toInt()
          },
        )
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
    addView(loading, 0, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    return loading
  }

  private fun ensureJumpOverlay(): JumpToPageOverlayView {
    jumpOverlay?.let { return it }
    val overlay = JumpToPageOverlayView(
      context = context,
      onDismiss = {
        setContentBlur(false)
        setThemeToggleVisible(false)
        scheduleHudFade()
      },
      onJumpToPage = { pageOneBased ->
        setContentBlur(false)
        setThemeToggleVisible(false)
        val targetIdx = (pageOneBased - 1).coerceIn(0, (totalPages - 1).coerceAtLeast(0))
        if (targetIdx != currentPage) {
          lastJumpOriginPage = currentPage + 1
        }
        if (isPdf) {
          pdfCanvasView?.jumpToPage(targetIdx)
        } else {
          jumpToHtmlSlide(targetIdx)
        }
        pulseHud(force = true)
      },
      onToggleSinglePageMode = {
        if (isPdf) {
          pdfCanvasView?.toggleSinglePageMode(focusPage = currentPage)
        } else {
          toggleHtmlSlideSinglePageMode()
        }
      },
      onToggleBookmark = { pageZeroBased ->
        toggleBookmark(pageZeroBased)
      },
      onShareDocument = {
        shareCurrentDocument()
      },
      onFindQuery = { query, onResult ->
        activeHtmlWebView()?.findText(query, onResult)
      },
      onFindStep = { forward ->
        activeHtmlWebView()?.findNextMatch(forward)
      },
      onClearFind = {
        activeHtmlWebView()?.clearFindMatches()
      },
      onFindActiveChanged = { active ->
        setContentBlur(!active)
      },
      onAdjustTextZoom = { delta ->
        val wv = webView
        if (wv != null) {
          val next = (wv.getDocumentTextZoom() + delta).coerceIn(80, 150)
          wv.setDocumentTextZoom(next)
          next
        } else {
          100
        }
      },
    )
    overlay.setImeBottomInset(maxOf(bottomInsetPx, imeBottomPx), leftInsetPx, rightInsetPx, topInsetPx)
    // Insert directly beneath modeSwitcherPill so the top mode switcher stays interactive above the sheet.
    val switcherIdx = indexOfChild(modeSwitcherPill).coerceAtLeast(0)
    addView(overlay, switcherIdx, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    jumpOverlay = overlay
    return overlay
  }

  fun isJumpOverlayVisible(): Boolean = jumpOverlay?.visibility == VISIBLE

  fun dismissJumpOverlay(): Boolean {
    val overlay = jumpOverlay
    if (overlay != null && overlay.visibility == VISIBLE) {
      overlay.dismissOverlay()
      return true
    }
    return false
  }

  fun setSystemInsets(topPx: Int, bottomPx: Int, imePx: Int, leftPx: Int = 0, rightPx: Int = 0) {
    leftInsetPx = leftPx
    topInsetPx = topPx
    rightInsetPx = rightPx
    bottomInsetPx = bottomPx
    imeBottomPx = imePx

    pdfCanvasView?.setSystemInsets(topPx, bottomPx, leftPx, rightPx)
    for (contentView in listOfNotNull<View>(webView, slideDeckPager)) {
      val lp = contentView.layoutParams as? MarginLayoutParams
      if (lp != null && (lp.leftMargin != leftPx || lp.topMargin != topPx || lp.rightMargin != rightPx || lp.bottomMargin != bottomPx)) {
        lp.leftMargin = leftPx
        lp.topMargin = topPx
        lp.rightMargin = rightPx
        lp.bottomMargin = bottomPx
        contentView.layoutParams = lp
      }
    }
    syncHudPillLayoutParams()
    val toggleLp = modeSwitcherPill.layoutParams as? LayoutParams
    val targetToggleTop = topPx + context.dp(14f)
    val targetToggleEnd = rightPx + context.dp(16f)
    if (toggleLp != null && (toggleLp.topMargin != targetToggleTop || toggleLp.marginEnd != targetToggleEnd)) {
      toggleLp.topMargin = targetToggleTop
      toggleLp.marginEnd = targetToggleEnd
      modeSwitcherPill.layoutParams = toggleLp
    }
    jumpOverlay?.setImeBottomInset(maxOf(bottomPx, imePx), leftPx, rightPx, topPx)
    errorView?.let { ev ->
      val p = context.dp(24f)
      val effBottom = if (awaitingPasswordPrompt) maxOf(bottomPx, imePx) else bottomPx
      ev.setPadding(leftPx + p, topPx + p, rightPx + p, effBottom + p)
    }
  }

  private fun syncHudPillLayoutParams() {
    val pillLp = hudPill.layoutParams as? LayoutParams ?: return
    val targetW = if (readingMode == ReadingMode.PAPER) LayoutParams.MATCH_PARENT else LayoutParams.WRAP_CONTENT
    val targetBottom = if (readingMode == ReadingMode.PAPER) bottomInsetPx else (bottomInsetPx + context.dp(16f))
    if (pillLp.width != targetW || pillLp.bottomMargin != targetBottom) {
      pillLp.width = targetW
      pillLp.bottomMargin = targetBottom
      hudPill.layoutParams = pillLp
    }
  }

  private fun canvasBgFor(mode: ReadingMode): Int =
    when (mode) {
      ReadingMode.WHITE -> 0xFFECEDF0.toInt()
      ReadingMode.PAPER -> 0xFFF4EDE0.toInt()
      ReadingMode.DARK -> 0xFF0D0C0B.toInt()
    }

  fun applyReadingMode(mode: ReadingMode) {
    if (readingMode == mode) return
    readingMode = mode
    val isDark = mode == ReadingMode.DARK
    onSystemBarDarkChanged(isDark)
    setBackgroundColor(canvasBgFor(mode))
    loadingLabel?.setTextColor(
      when (mode) {
        ReadingMode.DARK -> 0xFFD8CFC2.toInt()
        ReadingMode.PAPER -> 0xFF5A5248.toInt()
        ReadingMode.WHITE -> 0xFF4B5563.toInt()
      },
    )
    loadingSkeleton?.applyTheme(isDark)
    hudPill.applyReadingMode(mode)
    syncHudPillLayoutParams()
    modeSwitcherPill.setMode(mode, animateThumb = true)
    jumpOverlay?.let { if (it.visibility == VISIBLE) it.applyReadingMode(mode) }
    pdfCanvasView?.setReadingMode(mode)

    // Re-wrap HTML in <1ms without re-parsing XML/ZIP or re-encoding Base64 images!
    val compiled = compiledHtml
    val activePager = slideDeckPager
    val activeWeb = webView
    if (activePager != null) {
      activePager.setReadingMode(mode)
    } else if (compiled != null && activeWeb != null) {
      val gen = htmlRenderGen.incrementAndGet()
      val isDeckSingle = singlePageMode && compiled.isSlideDeck && compiled.slides.isNotEmpty()
      val slideIdx = currentPage
      ioExecutor.execute {
        runCatching {
          if (cancelled.get() || htmlRenderGen.get() != gen) return@runCatching
          val nextHtml = if (isDeckSingle) {
            compiled.renderSingleSlideForWebView(slideIdx, mode)
          } else {
            compiled.renderForWebView(mode, singlePageMode = false)
          }
          mainHandler.post {
            if (!cancelled.get() && htmlRenderGen.get() == gen && readingMode == mode) {
              activeWeb.loadDocumentHtml(
                html = nextHtml,
                readingMode = mode,
                initialScrollY = 0,
                singleSlideMode = isDeckSingle,
              )
            }
          }
        }
      }
    }

    if (errorView != null) {
      if (awaitingPasswordPrompt) {
        showPasswordPrompt(wrongPassword = lastPasswordWrong)
      } else {
        val msg = (errorView?.tag as? String) ?: "Unable to open this file."
        showError(msg)
      }
    }
    schedulePersistIfChanged()
  }

  /** Commits any pending reading position/bookmarks to FIFO SQLite immediately before Home queries recents. */
  fun flushPendingSave() {
    mainHandler.removeCallbacks(saveStateRunnable)
    val key = currentReadingKey()
    if (key == lastFlushedKey) return
    buildCurrentSnapshot()?.let { snap ->
      lastFlushedKey = key
      lastPersistedKey = key
      database.enqueueUpsert(snap, maxSavedFiles)
    }
  }

  private fun currentReadingKey(): PersistedReadingKey =
    PersistedReadingKey(
      pageIndex = currentPage,
      totalPages = totalPages,
      scrollY = scrollY,
      zoom = zoom,
      readingMode = readingMode,
      singlePageMode = singlePageMode,
      bookmarks = bookmarks,
    )

  fun onHostStop() {
    flushPendingSave()
    pdfController?.trimMemory()
  }

  fun onMemoryTrim() {
    pdfController?.trimMemory()
  }

  fun hasActiveDocument(): Boolean = !hasError && !released.get()

  fun activePdfCacheBytes(): Int = pdfController?.currentCacheBytes() ?: 0

  fun release() {
    if (!released.compareAndSet(false, true)) return
    cancelled.set(true)
    for (f in activeFutures) f.cancel(true)
    activeFutures.clear()
    mainHandler.removeCallbacks(showLoadingRunnable)
    mainHandler.removeCallbacks(hideHudRunnable)
    mainHandler.removeCallbacks(hideThemeToggleRunnable)
    flushPendingSave()
    setContentBlur(false)
    pdfController?.closeAsync()
    pdfController = null
    slideDeckPager?.destroySafely()
    slideDeckPager = null
    webView?.destroySafely()
    webView = null
  }

  private fun startParallelOpen(officePassword: String? = null) {
    val defaultOpenMode = prefs.resolveInitialReadingMode(isSystemNight)
    val defaultSinglePdf = prefs.defaultPdfLayout == PdfLayoutDefault.SINGLE_PAGE
    val autoTrim = prefs.paperAutoTrim
    val appCtx = context.applicationContext
    val dm = resources.displayMetrics
    val vpW = dm.widthPixels.coerceAtLeast(240)
    val vpH = dm.heightPixels.coerceAtLeast(240)
    val hInsetPx = context.dp(16f)

    // Kick off FIFO SQLite state read on independent dbExecutor in parallel with ioExecutor file open.
    val savedFuture = if (persistInHistory) database.submitGetState(uriKey) else null
    if (savedFuture != null) activeFutures.add(savedFuture)

    if (isPdf) {
      val openFuture = ioExecutor.submit(Runnable {
        var openedHandle: OpenedPdfHandle? = null
        try {
          openedHandle = PdfDocumentController.openHandle(appCtx, uri, cancelled)
          if (cancelled.get()) {
            openedHandle.close()
            return@Runnable
          }
          val saved = savedFuture?.let { f -> runCatching { f.get() }.getOrNull() }
          if (cancelled.get()) {
            openedHandle.close()
            return@Runnable
          }
          val restoredZoom = (saved?.zoom ?: 1f).coerceIn(1f, 4.5f)
          val restoredSingle = saved?.singlePageMode ?: defaultSinglePdf
          val restoredPage = saved?.pageIndex ?: 0
          val restoredBookmarks = saved?.bookmarks ?: emptyList()
          val effectiveMode = saved?.savedReadingMode
            ?: if (saved?.darkMode == true) ReadingMode.DARK else defaultOpenMode

          val handleToUse = openedHandle
          openedHandle = null // Ownership transferred to finalizeWithPreRender()
          val controller = PdfDocumentController.finalizeWithPreRender(
            handle = handleToUse,
            initialPageHint = restoredPage,
            viewportWidthPx = vpW,
            viewportHeightPx = vpH,
            horizontalInsetPx = hInsetPx,
            singlePageMode = restoredSingle,
            zoom = restoredZoom,
            readingMode = effectiveMode,
            paperAutoTrim = autoTrim,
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
            syncInitialResolvedMode(effectiveMode)
            mountPdfViewer(controller, finalPage, restoredZoom, restoredSingle, restoredBookmarks)
          }
        } catch (_: InterruptedException) {
          openedHandle?.close()
        } catch (t: Throwable) {
          openedHandle?.close()
          val root = t.cause ?: t
          val unavailable = root is DocumentUnavailableException || t is DocumentUnavailableException
          val msg = root.message ?: "Unable to open this file."
          if (!cancelled.get()) {
            mainHandler.post {
              if (cancelled.get()) return@post
              val unavailableCb = onFileUnavailable
              if (unavailable && unavailableCb != null) {
                unavailableCb()
              } else {
                showError(msg)
              }
            }
          }
        }
      })
      activeFutures.add(openFuture)
    } else {
      val openFuture = ioExecutor.submit(Runnable {
        try {
          val compiled = compileUriToHtml(appCtx, uri, displayName, extension, cancelled, officePassword)
          if (cancelled.get()) return@Runnable
          val saved = savedFuture?.let { f -> runCatching { f.get() }.getOrNull() }
          if (cancelled.get()) return@Runnable
          val restoredScrollY = saved?.scrollY ?: 0
          val defaultSlideShowSingle = DocumentAccessHelper.isSlideShowExtension(extension)
          val restoredSingle = (saved?.singlePageMode ?: defaultSlideShowSingle) && compiled.isSlideDeck && compiled.slides.isNotEmpty()
          val restoredSlide = if (compiled.slides.isNotEmpty()) {
            (saved?.pageIndex ?: 0).coerceIn(0, compiled.slides.lastIndex)
          } else {
            0
          }
          val effectiveMode = saved?.savedReadingMode
            ?: if (saved?.darkMode == true) ReadingMode.DARK else defaultOpenMode
          val firstHtml = if (restoredSingle) {
            compiled.renderSingleSlideForWebView(restoredSlide, effectiveMode)
          } else {
            compiled.renderForWebView(effectiveMode, singlePageMode = false)
          }
          mainHandler.post {
            if (cancelled.get()) return@post
            syncInitialResolvedMode(effectiveMode)
            mountHtmlViewer(compiled, firstHtml, effectiveMode, restoredScrollY, restoredSlide, restoredSingle)
          }
        } catch (_: InterruptedException) {
          Unit
        } catch (pwEx: OfficePasswordRequiredException) {
          if (!cancelled.get()) {
            mainHandler.post {
              if (!cancelled.get()) showPasswordPrompt(wrongPassword = pwEx.wrongPassword)
            }
          }
        } catch (t: Throwable) {
          val root = t.cause ?: t
          if (root is OfficePasswordRequiredException) {
            if (!cancelled.get()) {
              mainHandler.post {
                if (!cancelled.get()) showPasswordPrompt(wrongPassword = root.wrongPassword)
              }
            }
            return@Runnable
          }
          val unavailable = root is DocumentUnavailableException || t is DocumentUnavailableException
          val msg = root.message ?: "Unable to open this file."
          if (!cancelled.get()) {
            mainHandler.post {
              if (cancelled.get()) return@post
              val unavailableCb = onFileUnavailable
              if (unavailable && unavailableCb != null) {
                unavailableCb()
              } else {
                showError(msg)
              }
            }
          }
        }
      })
      activeFutures.add(openFuture)
    }
  }

  private fun syncInitialResolvedMode(resolvedMode: ReadingMode) {
    if (readingMode != resolvedMode) {
      readingMode = resolvedMode
      setBackgroundColor(canvasBgFor(resolvedMode))
      loadingLabel?.setTextColor(
        when (resolvedMode) {
          ReadingMode.DARK -> 0xFFD8CFC2.toInt()
          ReadingMode.PAPER -> 0xFF5A5248.toInt()
          ReadingMode.WHITE -> 0xFF4B5563.toInt()
        },
      )
      loadingSkeleton?.applyTheme(resolvedMode == ReadingMode.DARK)
      hudPill.applyReadingMode(resolvedMode)
      syncHudPillLayoutParams()
      modeSwitcherPill.setMode(resolvedMode, animateThumb = false)
    }
    onSystemBarDarkChanged(resolvedMode == ReadingMode.DARK)
  }

  private fun mountPdfViewer(
    controller: PdfDocumentController,
    startPage: Int,
    restoredZoom: Float,
    restoredSingle: Boolean,
    restoredBookmarks: List<Int>,
  ) {
    activeFutures.clear()
    removeLoadingOverlay()
    pdfController = controller
    totalPages = controller.pageCount
    currentPage = startPage
    zoom = restoredZoom
    singlePageMode = restoredSingle
    bookmarks = restoredBookmarks.filter { it in 0 until controller.pageCount }.distinct().sorted()
    stateLoaded = true

    val canvasView = PdfCanvasView(
      context = context,
      controller = controller,
      initialReadingMode = readingMode,
      initialSinglePageMode = restoredSingle,
      initialPage = startPage,
      initialZoom = restoredZoom,
      paperAutoTrim = prefs.paperAutoTrim,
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
    canvasView.setSystemInsets(topInsetPx, bottomInsetPx, leftInsetPx, rightInsetPx)
    canvasView.setBookmarkedPages(bookmarks.toSet())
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
    initialOpenMode: ReadingMode,
    restoredScrollY: Int,
    restoredSlideIndex: Int,
    restoredSingle: Boolean,
  ) {
    activeFutures.clear()
    removeLoadingOverlay()
    awaitingPasswordPrompt = false
    lastPasswordWrong = false
    hasError = false
    errorView?.let { removeView(it) }
    errorView = null
    compiledHtml = compiled
    zoom = 1f
    val slideCount = if (compiled.isSlideDeck) compiled.slides.size else 0
    totalPages = slideCount
    currentPage = if (slideCount > 0) restoredSlideIndex.coerceIn(0, slideCount - 1) else 0
    scrollY = restoredScrollY
    singlePageMode = restoredSingle && slideCount > 0
    htmlProgress = if (slideCount > 1) {
      currentPage.toFloat() / (slideCount - 1).toFloat()
    } else {
      0f
    }
    stateLoaded = true

    val isDeckSingle = singlePageMode && compiled.isSlideDeck && slideCount > 0
    if (isDeckSingle) {
      if (!mountSlideDeckPager(compiled, currentPage, readingMode, animateFocus = false)) {
        showError("Android System WebView is unavailable or updating. Please retry in a moment.")
        return
      }
    } else {
      val htmlToLoad = if (readingMode == initialOpenMode) {
        firstHtml
      } else {
        compiled.renderForWebView(readingMode, singlePageMode = false)
      }
      val targetFrac = if (slideCount > 1 && restoredScrollY <= 0 && currentPage > 0) {
        currentPage.toFloat() / (slideCount - 1).toFloat()
      } else {
        null
      }
      if (!mountContinuousWebView(compiled, htmlToLoad, restoredScrollY, targetFrac, fadeIn = !compiled.isSlideDeck)) {
        showError("Android System WebView is unavailable or updating. Please retry in a moment.")
        return
      }
    }
    updateHtmlHud()
    pulseHud(force = true)
    showThemeToggle(autoHideMs = 5000L)
    schedulePersistIfChanged()
  }

  private fun activeHtmlWebView(): ReaderWebView? =
    slideDeckPager?.activeWebView() ?: webView

  private fun htmlContentLayoutParams(): LayoutParams =
    LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT).apply {
      leftMargin = leftInsetPx
      topMargin = topInsetPx
      rightMargin = rightInsetPx
      bottomMargin = bottomInsetPx
    }

  private fun destroyContinuousWebView() {
    webView?.let { old ->
      removeView(old)
      old.destroySafely()
    }
    webView = null
  }

  private fun destroySlideDeckPager() {
    slideDeckPager?.let { old ->
      removeView(old)
      old.destroySafely()
    }
    slideDeckPager = null
  }

  private fun mountContinuousWebView(
    compiled: CompiledHtml,
    html: String,
    initialScrollY: Int,
    targetFraction: Float?,
    fadeIn: Boolean,
  ): Boolean {
    val slideCount = if (compiled.isSlideDeck) compiled.slides.size else 0
    val wv = runCatching {
      ReaderWebView(
        context = context,
        onScrollChangedCallback = { nextY, progress ->
          val moved = nextY != scrollY
          scrollY = nextY
          htmlProgress = progress
          if (compiled.isSlideDeck && totalPages > 0 && !singlePageMode) {
            val estSlide = (progress * (totalPages - 1)).roundToInt().coerceIn(0, totalPages - 1)
            currentPage = estSlide
          }
          updateHtmlHud()
          if (moved) {
            pulseHud(force = false)
            schedulePersistIfChanged()
          }
        },
        onSingleTapCallback = { toggleHudOnTap() },
        onDoubleTapCallback = if (compiled.isSlideDeck && slideCount > 0) {
          { tapDocFrac ->
            triggerHaptic(HapticFeedbackConstants.CLOCK_TICK)
            // Defer view swap/destroy to next frame so ReaderWebView.onTouchEvent() unwinds cleanly.
            post {
              if (!released.get() && !cancelled.get()) {
                toggleHtmlSlideSinglePageMode(tappedDocFraction = tapDocFrac)
              }
            }
          }
        } else {
          null
        },
        onSlideSwipeCallback = null,
      )
    }.getOrNull() ?: return false

    destroySlideDeckPager()
    destroyContinuousWebView()
    webView = wv
    wv.setMediaAssets(compiled.mediaAssets)
    if (!compiled.isSlideDeck) {
      wv.setDocumentTextZoom(prefs.officeTextScale)
    }
    if (fadeIn) wv.alpha = 0f
    addView(wv, 0, htmlContentLayoutParams())
    if (fadeIn) {
      wv.animate().alpha(1f).setDuration(85L).setInterpolator(SnappyOutInterpolator).start()
    }
    wv.loadDocumentHtml(
      html = html,
      readingMode = readingMode,
      initialScrollY = initialScrollY,
      singleSlideMode = false,
      targetFraction = targetFraction,
    )
    return true
  }

  private fun mountSlideDeckPager(
    compiled: CompiledHtml,
    slideIndex: Int,
    mode: ReadingMode,
    animateFocus: Boolean,
  ): Boolean {
    val pager = runCatching {
      SlideDeckPagerView(
        context = context,
        compiled = compiled,
        initialSlideIndex = slideIndex,
        initialReadingMode = mode,
        onSingleTap = { toggleHudOnTap() },
        onDoubleTapExit = {
          triggerHaptic(HapticFeedbackConstants.CLOCK_TICK)
          post {
            if (!released.get() && !cancelled.get()) {
              toggleHtmlSlideSinglePageMode(tappedDocFraction = null)
            }
          }
        },
        onSlideChanged = { newIdx ->
          currentPage = newIdx
          scrollY = 0
          htmlProgress = if (compiled.slides.size > 1) {
            newIdx.toFloat() / (compiled.slides.size - 1).toFloat()
          } else {
            0f
          }
          updateHtmlHud()
          pulseHud(force = true)
          schedulePersistIfChanged()
        },
      )
    }.getOrNull() ?: return false

    destroySlideDeckPager()
    destroyContinuousWebView()
    slideDeckPager = pager
    addView(pager, 0, htmlContentLayoutParams())
    if (animateFocus) {
      pager.playFocusEnterAnimation()
    }
    return true
  }

  private fun updateHtmlHud() {
    val isDeck = compiledHtml?.isSlideDeck == true
    if (isDeck && totalPages > 0) {
      hudPill.updatePaginated(
        currentPageOneBased = (currentPage + 1).coerceIn(1, totalPages),
        totalPages = totalPages,
        zoom = 1f,
        singlePageMode = singlePageMode,
        isSlideDeck = true,
        onClickPill = { onHudPillClicked() },
      )
    } else {
      hudPill.updateProgress(
        fraction = htmlProgress,
        singlePageMode = false,
        onClickPill = { onHudPillClicked() },
      )
    }
  }

  private fun setContentBlur(blurred: Boolean) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
    val effect = if (blurred) {
      val radius = context.dpF(7f).coerceIn(8f, 22f)
      RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.CLAMP)
    } else {
      null
    }
    pdfCanvasView?.setRenderEffect(effect)
    webView?.setRenderEffect(effect)
    slideDeckPager?.setRenderEffect(effect)
  }

  private fun toggleHtmlSlideSinglePageMode(tappedDocFraction: Float? = null) {
    val compiled = compiledHtml ?: return
    if (!compiled.isSlideDeck || compiled.slides.isEmpty()) return
    val now = android.os.SystemClock.uptimeMillis()
    if (now - lastSlideToggleMs < 240L) return
    lastSlideToggleMs = now

    val nextSingle = !singlePageMode
    if (nextSingle && tappedDocFraction != null && totalPages > 0) {
      currentPage = (tappedDocFraction * totalPages).toInt().coerceIn(0, totalPages - 1)
    } else if (!nextSingle) {
      slideDeckPager?.let { currentPage = it.currentSlideIndex() }
    }
    singlePageMode = nextSingle
    val targetMode = readingMode
    val targetSlide = currentPage.coerceIn(0, compiled.slides.lastIndex)
    if (totalPages > 1) {
      htmlProgress = targetSlide.toFloat() / (totalPages - 1).toFloat()
    }
    updateHtmlHud()
    pulseHud(force = true)
    schedulePersistIfChanged()

    val gen = htmlRenderGen.incrementAndGet()
    if (nextSingle) {
      scrollY = 0
      if (!mountSlideDeckPager(compiled, targetSlide, targetMode, animateFocus = true)) {
        singlePageMode = false
        updateHtmlHud()
      }
    } else {
      val restoreFrac = if (totalPages > 1) targetSlide.toFloat() / (totalPages - 1).toFloat() else 0f
      ioExecutor.execute {
        runCatching {
          if (cancelled.get() || htmlRenderGen.get() != gen) return@runCatching
          val nextHtml = compiled.renderForWebView(targetMode, singlePageMode = false)
          mainHandler.post {
            if (!cancelled.get() && htmlRenderGen.get() == gen && readingMode == targetMode && !singlePageMode) {
              mountContinuousWebView(
                compiled = compiled,
                html = nextHtml,
                initialScrollY = 0,
                targetFraction = restoreFrac,
                fadeIn = true,
              )
            }
          }
        }
      }
    }
  }

  private fun jumpToHtmlSlide(targetIdx: Int) {
    val compiled = compiledHtml ?: return
    if (!compiled.isSlideDeck || compiled.slides.isEmpty()) return
    htmlRenderGen.incrementAndGet()
    val safeIdx = targetIdx.coerceIn(0, compiled.slides.lastIndex)
    currentPage = safeIdx
    htmlProgress = if (compiled.slides.size > 1) safeIdx.toFloat() / (compiled.slides.size - 1).toFloat() else 0f
    if (singlePageMode) {
      scrollY = 0
      val pager = slideDeckPager
      if (pager != null) {
        pager.jumpToSlide(safeIdx, animate = true)
      } else {
        mountSlideDeckPager(compiled, safeIdx, readingMode, animateFocus = false)
      }
    } else {
      val wv = webView
      if (wv != null && compiled.slides.size > 1) {
        val targetY = (htmlProgress * wv.maxVerticalScroll).roundToInt().coerceAtLeast(0)
        wv.scrollTo(0, targetY)
      }
    }
    updateHtmlHud()
    schedulePersistIfChanged()
  }

  private fun toggleBookmark(pageZeroBased: Int): List<Int> {
    val maxIdx = (totalPages - 1).coerceAtLeast(0)
    val safePage = pageZeroBased.coerceIn(0, maxIdx)
    val next = if (safePage in bookmarks) {
      bookmarks.filter { it != safePage }
    } else {
      (bookmarks + safePage).distinct().sorted()
    }
    bookmarks = next
    pdfCanvasView?.setBookmarkedPages(next.toSet())
    schedulePersistIfChanged()
    return next
  }

  private fun shareCurrentDocument() {
    runCatching {
      val shareUri = LocalDocumentProvider.resolveShareableUri(context, uri) ?: return
      val mime = OoxmlHelper.mimeTypeForExtension(extension)
      val sendIntent = Intent(Intent.ACTION_SEND).apply {
        type = mime
        putExtra(Intent.EXTRA_STREAM, shareUri)
        putExtra(Intent.EXTRA_SUBJECT, displayName)
        clipData = ClipData.newUri(context.contentResolver, displayName, shareUri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
      }
      val chooser = Intent.createChooser(sendIntent, "Share $displayName").apply {
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
      }
      context.startActivity(chooser)
    }
  }

  private fun onHudPillClicked() {
    if (hasError) return
    mainHandler.removeCallbacks(hideHudRunnable)
    hudShown = false
    hudPill.setPillVisible(false)
    setContentBlur(true)
    val overlay = ensureJumpOverlay()
    if (isPdf) {
      overlay.showPdf(
        currentPageOneBased = currentPage + 1,
        total = totalPages.coerceAtLeast(1),
        readingMode = readingMode,
        singlePageMode = singlePageMode,
        previousPageOneBased = lastJumpOriginPage,
        documentTitle = displayName,
        bookmarksZeroBased = bookmarks,
        canShare = true,
      )
    } else {
      val isDeck = compiledHtml?.isSlideDeck == true
      overlay.showDocument(
        progressFraction = htmlProgress,
        readingMode = readingMode,
        isSlideDeck = isDeck,
        singlePageMode = singlePageMode && isDeck,
        textZoomPercent = webView?.getDocumentTextZoom() ?: prefs.officeTextScale,
        documentTitle = displayName,
        canShare = true,
        currentSlideOneBased = if (isDeck && totalPages > 0) currentPage + 1 else 0,
        totalSlides = if (isDeck) totalPages else 0,
      )
    }
    showThemeToggle(autoHideMs = 0L)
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
    modeSwitcherPill.animate().cancel()
    val slideY = -context.dpF(6f)
    if (show) {
      if (modeSwitcherPill.visibility != VISIBLE) {
        modeSwitcherPill.alpha = 0f
        modeSwitcherPill.translationY = slideY
        modeSwitcherPill.visibility = VISIBLE
      }
      modeSwitcherPill.animate()
        .alpha(1f)
        .translationY(0f)
        .setDuration(165L)
        .setInterpolator(SnappyOutInterpolator)
        .withEndAction(null)
        .start()
    } else {
      mainHandler.removeCallbacks(hideThemeToggleRunnable)
      modeSwitcherPill.animate()
        .alpha(0f)
        .translationY(slideY)
        .setDuration(175L)
        .setInterpolator(SnappyOutInterpolator)
        .withEndAction {
          if (!themeToggleShown) modeSwitcherPill.visibility = GONE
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
      if (jumpOverlay?.visibility != VISIBLE) {
        setThemeToggleVisible(false)
      }
    } else {
      pulseHud(force = true)
    }
  }

  private fun pulseHud(force: Boolean) {
    if (hasError || jumpOverlay?.visibility == VISIBLE) return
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
    if (!persistInHistory || !stateLoaded || hasError) return null
    return SavedDocumentState(
      uriKey = uriKey,
      displayName = displayName,
      extension = extension.lowercase(Locale.ROOT),
      pageIndex = currentPage,
      totalPages = totalPages,
      scrollY = scrollY,
      zoom = zoom,
      darkMode = darkMode,
      singlePageMode = singlePageMode,
      lastOpenedMs = System.currentTimeMillis(),
      savedReadingMode = readingMode,
      bookmarks = bookmarks,
    )
  }

  private fun schedulePersistIfChanged() {
    if (!persistInHistory || !stateLoaded || hasError) return
    val key = PersistedReadingKey(
      pageIndex = currentPage,
      totalPages = totalPages,
      scrollY = scrollY,
      zoom = zoom,
      readingMode = readingMode,
      singlePageMode = singlePageMode,
      bookmarks = bookmarks,
    )
    if (key == lastPersistedKey) return
    lastPersistedKey = key
    mainHandler.removeCallbacks(saveStateRunnable)
    mainHandler.postDelayed(saveStateRunnable, 500L)
  }

  private fun removeLoadingOverlay() {
    mainHandler.removeCallbacks(showLoadingRunnable)
    loadingOverlay?.let { removeView(it) }
    loadingOverlay = null
    loadingLabel = null
    loadingSkeleton = null
  }

  private fun showPasswordPrompt(wrongPassword: Boolean) {
    awaitingPasswordPrompt = true
    lastPasswordWrong = wrongPassword
    hasError = true
    activeFutures.clear()
    removeLoadingOverlay()
    mainHandler.removeCallbacks(hideHudRunnable)
    mainHandler.removeCallbacks(hideThemeToggleRunnable)
    hudShown = false
    hudPill.setPillVisible(false)
    setThemeToggleVisible(false)
    setContentBlur(false)
    jumpOverlay?.visibility = GONE
    errorView?.let { removeView(it) }

    val isPaper = readingMode == ReadingMode.PAPER
    val cardBg = when {
      darkMode -> 0xFF1B1917.toInt()
      isPaper -> 0xFFFCF8F0.toInt()
      else -> 0xFFFFFFFF.toInt()
    }
    val cardBorder = if (darkMode) 0xFF2B2825.toInt() else 0xFFE6E1D9.toInt()
    val badgeBg = if (darkMode) 0xFF25221F.toInt() else 0xFFF0ECE5.toInt()
    val fieldBg = if (darkMode) 0xFF141210.toInt() else if (isPaper) 0xFFECE2D4.toInt() else 0xFFF5F2ED.toInt()
    val primaryText = if (darkMode) 0xFFF4EFE8.toInt() else 0xFF1A1816.toInt()
    val secondaryText = if (darkMode) 0xFFB0A79D.toInt() else 0xFF5C5650.toInt()
    val hintText = if (darkMode) 0xFF7D746B.toInt() else 0xFF8A827A.toInt()
    val garnet = if (darkMode) 0xFF9C203B.toInt() else 0xFF6D1226.toInt()
    val secondaryBtnBg = if (darkMode) 0xFF24211E.toInt() else 0xFFF3EFEA.toInt()
    val ripple = if (darkMode) 0x22F2E7D8 else 0x146D1226
    val stroke1 = context.dp(1f).coerceAtLeast(1)
    val extBadgeText = extension.trim().removePrefix(".").uppercase(Locale.ROOT).take(4)

    lateinit var passwordInput: EditText
    fun submitPassword() {
      val entered = passwordInput.text?.toString().orEmpty()
      if (entered.isEmpty()) return
      triggerHaptic(HapticFeedbackConstants.CLOCK_TICK)
      runCatching {
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(passwordInput.windowToken, 0)
      }
      awaitingPasswordPrompt = false
      hasError = false
      errorView?.let { removeView(it) }
      errorView = null
      ensureLoadingOverlay().visibility = VISIBLE
      startParallelOpen(officePassword = entered)
    }

    val container = LinearLayout(context).apply {
      orientation = LinearLayout.VERTICAL
      gravity = Gravity.CENTER
      val p = context.dp(24f)
      setPadding(leftInsetPx + p, topInsetPx + p, rightInsetPx + p, maxOf(bottomInsetPx, imeBottomPx) + p)

      val card = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        background = roundRect(cardBg, context.dpF(16f), cardBorder, stroke1)
        setPadding(context.dp(20f), context.dp(20f), context.dp(20f), context.dp(18f))

        val hdrRow = LinearLayout(context).apply {
          orientation = LinearLayout.HORIZONTAL
          gravity = Gravity.CENTER_VERTICAL
        }
        val badge = FrameLayout(context).apply {
          background = roundRect(badgeBg, context.dpF(10f), cardBorder, stroke1)
          addView(
            TextView(context).apply {
              text = extBadgeText.ifEmpty { "DOC" }
              setTextColor(secondaryText)
              setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.8f)
              typeface = TypefaceMediumBold
              letterSpacing = 0.04f
              maxLines = 1
            },
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER),
          )
        }
        hdrRow.addView(badge, LinearLayout.LayoutParams(context.dp(44f), context.dp(44f)))

        val hdrText = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        hdrText.addView(
          TextView(context).apply {
            text = "Password required"
            setTextColor(primaryText)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16.5f)
            typeface = TypefaceMediumBold
            letterSpacing = -0.015f
          },
        )
        hdrText.addView(
          TextView(context).apply {
            text = displayName
            setTextColor(secondaryText)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.2f)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
          },
          LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = context.dp(2f)
          },
        )
        hdrRow.addView(
          hdrText,
          LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = context.dp(12f)
          },
        )
        addView(hdrRow, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        addView(
          TextView(context).apply {
            text = if (wrongPassword) {
              "Incorrect password. Please check and try again."
            } else {
              "Enter the document password to unlock offline."
            }
            setTextColor(if (wrongPassword) garnet else secondaryText)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.8f)
            setLineSpacing(context.dpF(2.5f), 1f)
          },
          LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = context.dp(12f)
          },
        )

        passwordInput = EditText(context).apply {
          hint = "Document password"
          setHintTextColor(hintText)
          setTextColor(primaryText)
          setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
          typeface = TypefaceSansNormal
          isSingleLine = true
          inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
          imeOptions = EditorInfo.IME_ACTION_DONE
          setPadding(context.dp(14f), context.dp(11f), context.dp(14f), context.dp(11f))
          background = roundRect(fieldBg, context.dpF(11f), if (wrongPassword) garnet else cardBorder, stroke1)
          setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE || actionId == EditorInfo.IME_ACTION_GO) {
              submitPassword()
              true
            } else {
              false
            }
          }
        }
        addView(
          passwordInput,
          LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = context.dp(12f)
          },
        )

        val btnRow = LinearLayout(context).apply {
          orientation = LinearLayout.HORIZONTAL
          gravity = Gravity.CENTER_VERTICAL
        }
        val backBtn = TextView(context).apply {
          text = "Back"
          setTextColor(primaryText)
          setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
          typeface = TypefaceMedium
          gravity = Gravity.CENTER
          setPadding(context.dp(16f), context.dp(10.5f), context.dp(16f), context.dp(10.5f))
          background = withRipple(roundRect(secondaryBtnBg, context.dpF(10f), cardBorder, stroke1), ripple)
          isClickable = true
          attachPressScale(0.96f)
          setOnClickListener {
            triggerHaptic(HapticFeedbackConstants.CLOCK_TICK)
            runCatching {
              val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
              imm?.hideSoftInputFromWindow(passwordInput.windowToken, 0)
            }
            onBack()
          }
        }
        val unlockBtn = TextView(context).apply {
          text = "Unlock"
          setTextColor(Color.WHITE)
          setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
          typeface = TypefaceMediumBold
          gravity = Gravity.CENTER
          setPadding(context.dp(18f), context.dp(10.5f), context.dp(18f), context.dp(10.5f))
          background = withRipple(roundRect(garnet, context.dpF(10f)), 0x2CFFFFFF)
          isClickable = true
          attachPressScale(0.96f)
          setOnClickListener { submitPassword() }
        }
        btnRow.addView(backBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        btnRow.addView(
          unlockBtn,
          LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = context.dp(10f)
          },
        )
        addView(
          btnRow,
          LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = context.dp(14f)
          },
        )
      }
      addView(card, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
    }
    errorView = container
    addView(container, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
  }

  private fun showError(message: String) {
    awaitingPasswordPrompt = false
    hasError = true
    onErrorShown?.invoke()
    activeFutures.clear()
    removeLoadingOverlay()
    mainHandler.removeCallbacks(hideHudRunnable)
    mainHandler.removeCallbacks(hideThemeToggleRunnable)
    hudShown = false
    hudPill.setPillVisible(false)
    setThemeToggleVisible(false)
    setContentBlur(false)
    jumpOverlay?.visibility = GONE
    errorView?.let { removeView(it) }

    val isPaper = readingMode == ReadingMode.PAPER
    val cardBg = when {
      darkMode -> 0xFF1B1917.toInt()
      isPaper -> 0xFFFCF8F0.toInt()
      else -> 0xFFFFFFFF.toInt()
    }
    val cardBorder = if (darkMode) 0xFF2B2825.toInt() else 0xFFE6E1D9.toInt()
    val badgeBg = if (darkMode) 0xFF25221F.toInt() else 0xFFF0ECE5.toInt()
    val primaryText = if (darkMode) 0xFFF4EFE8.toInt() else 0xFF1A1816.toInt()
    val secondaryText = if (darkMode) 0xFFB0A79D.toInt() else 0xFF5C5650.toInt()
    val garnet = if (darkMode) 0xFF9C203B.toInt() else 0xFF6D1226.toInt()
    val secondaryBtnBg = if (darkMode) 0xFF24211E.toInt() else 0xFFF3EFEA.toInt()
    val ripple = if (darkMode) 0x22F2E7D8 else 0x146D1226
    val stroke1 = context.dp(1f).coerceAtLeast(1)
    val extBadgeText = extension.trim().removePrefix(".").uppercase(Locale.ROOT).take(4)

    val container = LinearLayout(context).apply {
      tag = message
      orientation = LinearLayout.VERTICAL
      gravity = Gravity.CENTER
      val p = context.dp(24f)
      setPadding(leftInsetPx + p, topInsetPx + p, rightInsetPx + p, bottomInsetPx + p)

      val card = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        background = roundRect(cardBg, context.dpF(16f), cardBorder, stroke1)
        setPadding(context.dp(20f), context.dp(20f), context.dp(20f), context.dp(18f))

        val hdrRow = LinearLayout(context).apply {
          orientation = LinearLayout.HORIZONTAL
          gravity = Gravity.CENTER_VERTICAL
        }
        val badge = FrameLayout(context).apply {
          background = roundRect(badgeBg, context.dpF(10f), cardBorder, stroke1)
          if (extBadgeText.isNotEmpty()) {
            addView(
              TextView(context).apply {
                text = extBadgeText
                setTextColor(secondaryText)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.8f)
                typeface = TypefaceMediumBold
                letterSpacing = 0.04f
                maxLines = 1
              },
              LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER),
            )
          } else {
            addView(
              VectorIconView(context, IconKind.FILE_OFF, secondaryText),
              LayoutParams(context.dp(20f), context.dp(20f), Gravity.CENTER),
            )
          }
        }
        hdrRow.addView(badge, LinearLayout.LayoutParams(context.dp(44f), context.dp(44f)))

        val hdrText = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        hdrText.addView(
          TextView(context).apply {
            text = when {
              message.contains("password", ignoreCase = true) -> if (isPdf) "Password-protected PDF" else "Password-protected file"
              message.contains("not support", ignoreCase = true) -> "File format not supported"
              else -> "Can’t open file"
            }
            setTextColor(primaryText)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16.5f)
            typeface = TypefaceMediumBold
            letterSpacing = -0.015f
          },
        )
        hdrText.addView(
          TextView(context).apply {
            text = displayName
            setTextColor(secondaryText)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.2f)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
          },
          LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = context.dp(2f)
          },
        )
        hdrRow.addView(
          hdrText,
          LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = context.dp(12f)
          },
        )
        addView(hdrRow, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        val body = TextView(context).apply {
          text = message
          setTextColor(secondaryText)
          setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
          setLineSpacing(context.dpF(3f), 1f)
        }
        addView(
          body,
          LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = context.dp(12f)
          },
        )

        val btnRow = LinearLayout(context).apply {
          orientation = LinearLayout.HORIZONTAL
          gravity = Gravity.CENTER_VERTICAL
        }

        val backBtn = TextView(context).apply {
          text = "Back"
          setTextColor(Color.WHITE)
          setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
          typeface = TypefaceMediumBold
          gravity = Gravity.CENTER
          setPadding(context.dp(18f), context.dp(10.5f), context.dp(18f), context.dp(10.5f))
          background = withRipple(roundRect(garnet, context.dpF(10f)), 0x2CFFFFFF)
          isClickable = true
          attachPressScale(0.96f)
          setOnClickListener {
            triggerHaptic(HapticFeedbackConstants.CLOCK_TICK)
            onBack()
          }
        }
        if (persistInHistory) {
          val removeBtn = TextView(context).apply {
            text = "Remove"
            setTextColor(primaryText)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            typeface = TypefaceMedium
            gravity = Gravity.CENTER
            setPadding(context.dp(16f), context.dp(10.5f), context.dp(16f), context.dp(10.5f))
            background = withRipple(roundRect(secondaryBtnBg, context.dpF(10f), cardBorder, stroke1), ripple)
            isClickable = true
            attachPressScale(0.96f)
            setOnClickListener {
              triggerHaptic(HapticFeedbackConstants.CLOCK_TICK)
              onRemoveFromRecents()
            }
          }
          btnRow.addView(removeBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
          btnRow.addView(
            backBtn,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
              marginStart = context.dp(10f)
            },
          )
        } else {
          btnRow.addView(backBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }

        addView(
          btnRow,
          LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = context.dp(18f)
          },
        )
      }
      addView(card, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
    }

    errorView = container
    addView(container, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
  }

  internal companion object {
    private const val MAX_OOXML_FILE_BYTES = 128L * 1024L * 1024L
    private val SAFE_EXT_REGEX = Regex("[^a-z0-9]")
    val ioExecutor: ExecutorService = ThreadPoolExecutor(
      4,
      6,
      30L,
      TimeUnit.SECONDS,
      LinkedBlockingQueue(),
    ) { r ->
      Thread(r, "rh-reader-io").apply { isDaemon = true }
    }.apply { allowCoreThreadTimeOut(true) }

    fun compileUriToHtml(
      context: Context,
      uri: Uri,
      displayName: String,
      extension: String,
      cancelled: AtomicBoolean,
      officePassword: String? = null,
    ): CompiledHtml {
      val safeExt = extension.lowercase(Locale.ROOT).replace(SAFE_EXT_REGEX, "")
      if (!DocumentAccessHelper.isSupportedExtension(safeExt)) {
        throw UnsupportedFormatException(displayName, safeExt)
      }
      val title = QuickOpenView.stripKnownExtension(displayName, safeExt)

      val isOoxmlOrOle2 = safeExt == "docx" || safeExt == "pptx" || safeExt == "ppsx" || safeExt == "ppsm" || safeExt == "potx" || safeExt == "pptm" || safeExt == "odp" || safeExt == "otp" || safeExt == "xlsx" || safeExt == "xlsm" || safeExt == "doc" || safeExt == "ppt" || safeExt == "pps" || safeExt == "xls"
      // Zero-temp-file fast path for all streamable formats (MD, TXT, LOG, CSV, TSV, RTF, DOC, PPT).
      if (!isOoxmlOrOle2) {
        val localPath = if (uri.scheme.equals("file", ignoreCase = true)) uri.path else null
        val stream = if (localPath != null) {
          val src = File(localPath)
          if (src.exists() && src.canRead()) src.inputStream() else throw DocumentUnavailableException("File is no longer available.")
        } else {
          try {
            context.contentResolver.openInputStream(uri)
              ?: throw DocumentUnavailableException("Permission expired or file is unavailable.")
          } catch (se: SecurityException) {
            throw DocumentUnavailableException("Permission expired. Please re-open this file from Open Document.", se)
          } catch (fnf: FileNotFoundException) {
            throw DocumentUnavailableException("This file is no longer available on the device.", fnf)
          }
        }
        return stream.use { input ->
          if (cancelled.get()) throw InterruptedException("Cancelled")
          LegacyOfficeToHtml.compileStream(title, safeExt, input)
        }
      }

      fun dispatchZipOoxml(zipFile: File, resolvedKind: String = safeExt): CompiledHtml =
        when (resolvedKind) {
          "docx" -> DocxToHtml.compile(zipFile)
          "pptx", "ppsx", "ppsm", "potx", "pptm" -> PptxToHtml.compile(zipFile)
          "odp", "otp" -> OdpToHtml.compile(zipFile)
          else -> XlsxToHtml.compile(zipFile)
        }

      fun compileOoxml(file: File): CompiledHtml {
        // Office modify-protected / encrypted OOXML (.ppsx/.pptx/.docx/.xlsx) and legacy .pps/.ppt/.doc/.xls
        // use an OLE2 Compound File header instead of ZIP. Try MS-OFFCRYPTO decryption first (auto-unlocking
        // PowerPoint/Excel read-only files), then fall back to legacy binary parsing if unencrypted OLE2.
        if (LegacyOfficeToHtml.isOle2ContainerFile(file)) {
          val decryptedTemp = File.createTempFile("rh_dec_", ".$safeExt", context.cacheDir)
          try {
            if (OfficeDecryptor.tryDecryptOle2Package(file, decryptedTemp, officePassword)) {
              if (cancelled.get()) throw InterruptedException("Cancelled")
              val kind = OfficeDecryptor.detectDecryptedOoxmlKind(decryptedTemp) ?: safeExt
              return dispatchZipOoxml(decryptedTemp, kind)
            }
          } finally {
            runCatching { decryptedTemp.delete() }
          }
          val fallbackExt = when (safeExt) {
            "pptx", "ppsx", "ppsm", "potx", "pptm" -> "pps"
            "docx" -> "doc"
            "xlsx", "xlsm" -> "xls"
            else -> safeExt
          }
          return file.inputStream().use { input ->
            LegacyOfficeToHtml.compileStream(title, fallbackExt, input)
          }
        }
        if (safeExt == "doc" || safeExt == "ppt" || safeExt == "pps" || safeExt == "xls") {
          return file.inputStream().use { input ->
            LegacyOfficeToHtml.compileStream(title, safeExt, input)
          }
        }
        return dispatchZipOoxml(file)
      }

      // Direct zero-copy path for local file:// DOCX/PPTX/ODP/XLSX.
      if (uri.scheme.equals("file", ignoreCase = true)) {
        val localZipPath = uri.path
          ?: throw DocumentUnavailableException("File is no longer available.")
        val src = File(localZipPath)
        if (src.isFile && src.canRead()) {
          return compileOoxml(src).copy(title = title)
        }
        throw DocumentUnavailableException("File is no longer available.")
      }

      // Seekable temp file for content:// DOCX/PPTX/XLSX (bounded to 128 MB), deleted immediately after compile.
      val tempFile = File.createTempFile("rh_doc_", ".$safeExt", context.cacheDir)
      try {
        val rawStream = try {
          context.contentResolver.openInputStream(uri)
        } catch (se: SecurityException) {
          throw DocumentUnavailableException("Permission expired. Please re-open this file from Open Document.", se)
        } catch (fnf: FileNotFoundException) {
          throw DocumentUnavailableException("This file is no longer available on the device.", fnf)
        } ?: throw DocumentUnavailableException("Permission expired or file is unavailable.")
        rawStream.use { input ->
          tempFile.outputStream().use { output ->
            val buf = ByteArray(128 * 1024)
            var copiedBytes = 0L
            while (true) {
              if (cancelled.get()) throw InterruptedException("Cancelled")
              val read = input.read(buf)
              if (read < 0) break
              if (read == 0) continue
              copiedBytes += read
              if (copiedBytes > MAX_OOXML_FILE_BYTES) {
                error("This document exceeds the 128 MB mobile viewer limit.")
              }
              output.write(buf, 0, read)
            }
          }
        }

        if (cancelled.get()) throw InterruptedException("Cancelled")
        return compileOoxml(tempFile).copy(title = title)
      } finally {
        runCatching { tempFile.delete() }
      }
    }
  }
}
