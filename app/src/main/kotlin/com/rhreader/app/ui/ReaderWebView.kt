package com.rhreader.app.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.ViewConfiguration
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import com.rhreader.app.ReadingMode
import com.rhreader.app.converter.MediaAsset
import java.io.ByteArrayInputStream
import kotlin.math.abs
import kotlin.math.roundToInt
import java.util.Locale

/**
 * Offline hardened WebView for DOCX, PPTX, DOC, PPT, XLSX, Markdown, CSV, RTF, and TXT documents:
 * - Serves embedded OOXML binary images offline from memory via `https://rh.local/m/<id>`
 *   (strict numeric ID check, zero Base64 duplication, zero external network requests).
 * - Tracks pinch-zoom scale via `onScaleChanged()` so double-tapping while zoomed resets cleanly to 1.0x
 *   and double-tapping at 1.0x toggles Single-Slide Focus mode on the exact tapped slide.
 * - Provides native 120 Hz horizontal finger-swipe navigation in Single-Slide Focus mode when at 1.0x zoom.
 */
@SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
internal class ReaderWebView(
  context: Context,
  private val onScrollChangedCallback: (scrollY: Int, progressFraction: Float) -> Unit,
  private val onSingleTapCallback: () -> Unit,
  private val onDoubleTapCallback: ((tapDocFraction: Float) -> Unit)? = null,
  private val onSlideSwipeCallback: ((delta: Int) -> Boolean)? = null,
) : WebView(context) {

  @Volatile
  private var mediaAssets: Map<String, MediaAsset> = emptyMap()

  private var pendingScrollY: Int? = null
  private var pendingScrollFraction: Float? = null
  private var lastKnownScrollFraction: Float? = null
  private var isSingleSlideMode = false
  private var isRestoringScroll = false
  private var hasLoadedOnce = false
  private var blockDoubleTapStream = false
  private var loadGeneration = 0
  private var destroyed = false
  private var currentTextZoomPct = 100
  private var activeFindQuery: String? = null
  private var activeFindCallback: ((Int, Int) -> Unit)? = null
  private var pendingScrollRunnable: Runnable? = null
  private var pendingScrollRetryRunnable: Runnable? = null
  private var pendingFindRunnable: Runnable? = null

  // Scale tracking for zoom-aware double-tap & single-slide swipe gating
  private var baseScale = 0f
  private var currentScale = 0f

  // Native horizontal slide-swipe gesture state (active only in Single-Slide mode at 1.0x zoom)
  private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
  private val maxFlingVel = ViewConfiguration.get(context).scaledMaximumFlingVelocity.toFloat()
  private var swipeDownX = 0f
  private var swipeDownY = 0f
  private var isSwipingSlide = false
  private var swipeMultiTouch = false
  private var swipeVelocityTracker: VelocityTracker? = null

  private val tapDetector =
    GestureDetector(
      context,
      object : GestureDetector.SimpleOnGestureListener() {
        override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
          onSingleTapCallback()
          return false
        }

        override fun onDoubleTap(e: MotionEvent): Boolean {
          val cb = onDoubleTapCallback ?: return false
          blockDoubleTapStream = true
          if (isZoomedIn()) {
            resetZoomToFit()
          } else {
            val totalRange = computeVerticalScrollRange().coerceAtLeast(height.coerceAtLeast(1))
            val docFrac = ((scrollY + e.y) / totalRange.toFloat()).coerceIn(0f, 1f)
            cb(docFrac)
          }
          return true
        }
      },
    )

  init {
    settings.apply {
      javaScriptEnabled = false
      allowFileAccess = false
      allowContentAccess = false
      domStorageEnabled = false
      @Suppress("DEPRECATION")
      databaseEnabled = false
      loadsImagesAutomatically = true
      mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
      builtInZoomControls = true
      displayZoomControls = false
      setSupportZoom(true)
      useWideViewPort = true
      loadWithOverviewMode = true
      cacheMode = WebSettings.LOAD_DEFAULT
      defaultTextEncodingName = "utf-8"
      // Disable Android's hidden 8px font floor & accessibility textZoom inflation so proportional
      // PPTX/PPT slide text scales accurately on phones without overflowing shape boxes.
      minimumFontSize = 1
      minimumLogicalFontSize = 1
      textZoom = 100
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        isAlgorithmicDarkeningAllowed = false
      } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        @Suppress("DEPRECATION")
        forceDark = WebSettings.FORCE_DARK_OFF
      }
    }
    isVerticalScrollBarEnabled = true
    isHorizontalScrollBarEnabled = false
    overScrollMode = OVER_SCROLL_IF_CONTENT_SCROLLS

    webViewClient =
      object : WebViewClient() {
        private fun computeProgress(): Float =
          (scrollY.toFloat() / maxVerticalScroll.toFloat()).coerceIn(0f, 1f)

        private fun notifyRestoredPosition() {
          if (destroyed || isSingleSlideMode) return
          val progress = computeProgress()
          lastKnownScrollFraction = progress
          onScrollChangedCallback(scrollY, progress)
        }

        private fun applyTargetScroll(fraction: Float?, rawPos: Int?): Pair<Int, Int> {
          if (isSingleSlideMode) {
            scrollTo(0, 0)
            return 0 to 0
          }
          val targetY = if (fraction != null) {
            (fraction * maxVerticalScroll).roundToInt().coerceAtLeast(0)
          } else {
            rawPos ?: 0
          }
          scrollTo(0, targetY)
          return targetY to scrollY
        }

        override fun shouldInterceptRequest(
          view: WebView?,
          request: WebResourceRequest?,
        ): WebResourceResponse? {
          val uri = request?.url ?: return null
          if (uri.scheme == "https" && uri.host == "rh.local") {
            val path = uri.path ?: return null
            if (path.startsWith("/m/")) {
              val id = path.substring(3)
              if (id.isNotEmpty() && id.all { it in '0'..'9' }) {
                val asset = mediaAssets[id]
                if (asset != null) {
                  return WebResourceResponse(
                    asset.mimeType,
                    null,
                    200,
                    "OK",
                    mapOf("Cache-Control" to "public, max-age=3600"),
                    ByteArrayInputStream(asset.bytes),
                  )
                }
              }
              return WebResourceResponse("text/plain", "utf-8", 404, "Not Found", emptyMap(), ByteArrayInputStream(ByteArray(0)))
            }
            if (path == "/" || path.isEmpty()) return null
            if (path == "/favicon.ico") {
              return WebResourceResponse("image/x-icon", null, 204, "No Content", emptyMap(), ByteArrayInputStream(ByteArray(0)))
            }
            return WebResourceResponse("text/plain", "utf-8", 404, "Not Found", emptyMap(), ByteArrayInputStream(ByteArray(0)))
          }
          // Enforce strict 100% offline subresource isolation (allow only inline data: URIs outside rh.local).
          val scheme = uri.scheme?.lowercase(Locale.ROOT)
          if (scheme != "data") {
            return WebResourceResponse("text/plain", "utf-8", 403, "Offline", emptyMap(), ByteArrayInputStream(ByteArray(0)))
          }
          return null
        }

        override fun onScaleChanged(view: WebView?, oldScale: Float, newScale: Float) {
          super.onScaleChanged(view, oldScale, newScale)
          if (newScale.isFinite() && newScale > 0f) {
            if (baseScale <= 0f) {
              baseScale = if (oldScale.isFinite() && oldScale > 0f) minOf(oldScale, newScale) else newScale
            } else if (newScale < baseScale) {
              baseScale = newScale
            }
            currentScale = newScale
          }
        }

        override fun shouldOverrideUrlLoading(
          view: WebView?,
          request: WebResourceRequest?,
        ): Boolean {
          val targetUri = request?.url ?: return true
          // Allow in-document anchor jumps (e.g. XLSX multi-sheet #s0, #s1 tabs) strictly offline.
          if (targetUri.host == "rh.local" && !targetUri.fragment.isNullOrEmpty()) {
            return false
          }
          val scheme = targetUri.scheme?.lowercase(Locale.ROOT)
          if ((scheme == "http" || scheme == "https" || scheme == "mailto") && targetUri.host != "rh.local") {
            runCatching {
              context.startActivity(
                Intent(Intent.ACTION_VIEW, targetUri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
              )
            }
          }
          return true
        }

        override fun onPageFinished(view: WebView?, url: String?) {
          if (destroyed) return
          val finishedGen = loadGeneration
          baseScale = 0f
          currentScale = 0f
          val restoreFraction = pendingScrollFraction
          val restorePos = pendingScrollY
          if (!isSingleSlideMode && (restoreFraction != null || (restorePos != null && restorePos > 0))) {
            pendingScrollFraction = null
            pendingScrollY = null
            val firstStep = Runnable {
              pendingScrollRunnable = null
              if (destroyed || !isAttachedToWindow || loadGeneration != finishedGen) {
                if (loadGeneration == finishedGen) isRestoringScroll = false
                return@Runnable
              }
              val (target, actual) = applyTargetScroll(restoreFraction, restorePos)
              if (target > 0 && actual < target - 24) {
                val retryStep = Runnable {
                  pendingScrollRetryRunnable = null
                  if (!destroyed && isAttachedToWindow && loadGeneration == finishedGen) {
                    applyTargetScroll(restoreFraction, target)
                    isRestoringScroll = false
                    notifyRestoredPosition()
                  } else if (loadGeneration == finishedGen) {
                    isRestoringScroll = false
                  }
                }
                pendingScrollRetryRunnable = retryStep
                postDelayed(retryStep, 80L)
              } else {
                isRestoringScroll = false
                notifyRestoredPosition()
              }
            }
            pendingScrollRunnable = firstStep
            postDelayed(firstStep, 24L)
          } else {
            isRestoringScroll = false
            if (isSingleSlideMode) {
              scrollTo(0, 0)
            } else if (isAttachedToWindow) {
              notifyRestoredPosition()
            }
          }
          val pendingFind = activeFindQuery
          val pendingCb = activeFindCallback
          if (!pendingFind.isNullOrEmpty() && pendingCb != null && loadGeneration == finishedGen) {
            val findStep = Runnable {
              pendingFindRunnable = null
              if (!destroyed && loadGeneration == finishedGen && activeFindQuery == pendingFind) {
                findText(pendingFind, pendingCb)
              }
            }
            pendingFindRunnable = findStep
            postDelayed(findStep, 60L)
          }
        }
      }

    setOnScrollChangeListener { _, _, nextY, _, _ ->
      if (isRestoringScroll || destroyed || isSingleSlideMode) return@setOnScrollChangeListener
      val progress = (nextY.toFloat() / maxVerticalScroll.toFloat()).coerceIn(0f, 1f)
      lastKnownScrollFraction = progress
      onScrollChangedCallback(nextY, progress)
    }
  }

  private fun cancelPendingCallbacks() {
    pendingScrollRunnable?.let { removeCallbacks(it) }
    pendingScrollRunnable = null
    pendingScrollRetryRunnable?.let { removeCallbacks(it) }
    pendingScrollRetryRunnable = null
    pendingFindRunnable?.let { removeCallbacks(it) }
    pendingFindRunnable = null
  }

  val maxVerticalScroll: Int
    get() = (computeVerticalScrollRange() - computeVerticalScrollExtent()).coerceAtLeast(1)

  fun setMediaAssets(assets: Map<String, MediaAsset>) {
    mediaAssets = assets
  }

  fun isZoomedIn(): Boolean =
    baseScale > 0f && currentScale > baseScale * 1.06f

  private fun resetZoomToFit() {
    if (!isZoomedIn()) return
    val ratio = (baseScale / currentScale).coerceIn(0.01f, 0.99f)
    runCatching { zoomBy(ratio) }
  }

  fun resetZoomIfNeeded() {
    if (destroyed) return
    if (isZoomedIn()) {
      resetZoomToFit()
      currentScale = baseScale
    }
    scrollTo(0, 0)
  }

  /** Lightweight single-slide loader used by [SlideDeckPagerView] pre-warmed GPU slots. */
  fun loadSingleSlideHtml(html: String, readingMode: ReadingMode) {
    if (destroyed) return
    cancelPendingCallbacks()
    animate().cancel()
    loadGeneration++
    baseScale = 0f
    currentScale = 0f
    isRestoringScroll = false
    pendingScrollY = null
    pendingScrollFraction = null
    isSingleSlideMode = true
    isVerticalScrollBarEnabled = false
    val bgHex = when (readingMode) {
      ReadingMode.WHITE -> "#ECEDF0"
      ReadingMode.PAPER -> "#EBE2D4"
      ReadingMode.DARK -> "#0C0E14"
    }
    setBackgroundColor(Color.parseColor(bgHex))
    hasLoadedOnce = true
    scrollTo(0, 0)
    loadDataWithBaseURL("https://rh.local/", html, "text/html", "utf-8", null)
  }

  fun loadDocumentHtml(
    html: String,
    readingMode: ReadingMode,
    initialScrollY: Int,
    singleSlideMode: Boolean = false,
    targetFraction: Float? = null,
    slideEnterDirection: Int = 0,
  ) {
    if (destroyed) return
    // Capture prior scroll position BEFORE clearing pending runnables/state!
    val prevFraction = when {
      targetFraction != null -> targetFraction.coerceIn(0f, 1f)
      hasLoadedOnce && !isSingleSlideMode -> {
        if (!isRestoringScroll) {
          if (scrollY > 0) (scrollY.toFloat() / maxVerticalScroll.toFloat()).coerceIn(0f, 1f)
          else lastKnownScrollFraction
        } else {
          pendingScrollFraction ?: lastKnownScrollFraction
        }
      }
      else -> null
    }

    cancelPendingCallbacks()
    animate().cancel()
    loadGeneration++
    baseScale = 0f
    currentScale = 0f
    isRestoringScroll = false
    pendingScrollY = null
    pendingScrollFraction = null
    isSingleSlideMode = singleSlideMode
    isVerticalScrollBarEnabled = !singleSlideMode

    val bgHex = when (readingMode) {
      ReadingMode.WHITE -> if (singleSlideMode) "#ECEDF0" else "#FFFFFF"
      ReadingMode.PAPER -> if (singleSlideMode) "#EBE2D4" else "#F4EDE0"
      ReadingMode.DARK -> if (singleSlideMode) "#0C0E14" else "#101218"
    }
    setBackgroundColor(Color.parseColor(bgHex))

    if (!singleSlideMode) {
      if (prevFraction != null && prevFraction > 0f) {
        pendingScrollFraction = prevFraction
        pendingScrollY = null
        isRestoringScroll = true
      } else if (!hasLoadedOnce && initialScrollY > 0) {
        pendingScrollY = initialScrollY
        pendingScrollFraction = null
        isRestoringScroll = true
      }
    }

    hasLoadedOnce = true
    loadDataWithBaseURL("https://rh.local/", html, "text/html", "utf-8", null)

    if (slideEnterDirection != 0 && width > 0) {
      val shift = (width * 0.14f) * if (slideEnterDirection > 0) 1f else -1f
      translationX = shift
      alpha = 0.84f
      animate()
        .translationX(0f)
        .alpha(1f)
        .setDuration(130L)
        .setInterpolator(SnappyOutInterpolator)
        .start()
    } else {
      translationX = 0f
      alpha = 1f
    }
  }

  override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
    super.onSizeChanged(w, h, ow, oh)
    if (ow > 0 && w != ow) {
      // Orientation/viewport width change recalibrates WebView baseline zoom scale.
      baseScale = 0f
      currentScale = 0f
    }
  }

  private fun recycleSwipeVelocityTracker() {
    swipeVelocityTracker?.recycle()
    swipeVelocityTracker = null
  }

  private fun trackRawMovement(event: MotionEvent) {
    val vt = swipeVelocityTracker ?: return
    val rawCopy = MotionEvent.obtain(event)
    rawCopy.setLocation(event.rawX, event.rawY)
    vt.addMovement(rawCopy)
    rawCopy.recycle()
  }

  override fun onTouchEvent(event: MotionEvent): Boolean {
    val action = event.actionMasked
    if (action == MotionEvent.ACTION_DOWN) {
      blockDoubleTapStream = false
      isSwipingSlide = false
      swipeMultiTouch = false
      swipeDownX = event.rawX
      swipeDownY = event.rawY
      if (isSingleSlideMode && onSlideSwipeCallback != null) {
        if (swipeVelocityTracker == null) swipeVelocityTracker = VelocityTracker.obtain()
        swipeVelocityTracker?.clear()
        trackRawMovement(event)
      }
    } else if (action == MotionEvent.ACTION_POINTER_DOWN) {
      swipeMultiTouch = true
      if (isSwipingSlide) {
        isSwipingSlide = false
        animate().translationX(0f).setDuration(120L).setInterpolator(SnappyOutInterpolator).start()
      }
    }

    tapDetector.onTouchEvent(event)

    if (blockDoubleTapStream && onDoubleTapCallback != null) {
      if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
        blockDoubleTapStream = false
        recycleSwipeVelocityTracker()
      }
      return true
    }

    // Native horizontal swipe-to-change-slide when in Single-Slide Focus mode at 1.0x zoom!
    val swipeCb = onSlideSwipeCallback
    if (isSingleSlideMode && swipeCb != null && !isZoomedIn() && !swipeMultiTouch && width > 0) {
      if (action != MotionEvent.ACTION_DOWN) trackRawMovement(event)
      when (action) {
        MotionEvent.ACTION_MOVE -> {
          val dx = event.rawX - swipeDownX
          val dy = event.rawY - swipeDownY
          if (!isSwipingSlide && abs(dx) > touchSlop && abs(dx) > abs(dy) * 1.35f) {
            isSwipingSlide = true
            animate().cancel()
            // Release Blink's pending press/long-press timer cleanly once before dragging the slide.
            val cancel = MotionEvent.obtain(event)
            cancel.action = MotionEvent.ACTION_CANCEL
            super.onTouchEvent(cancel)
            cancel.recycle()
          }
          if (isSwipingSlide) {
            translationX = dx * 0.42f
            return true
          }
        }
        MotionEvent.ACTION_UP -> {
          if (isSwipingSlide) {
            isSwipingSlide = false
            val dx = event.rawX - swipeDownX
            var vx = 0f
            swipeVelocityTracker?.let { vt ->
              vt.computeCurrentVelocity(1000, maxFlingVel)
              vx = vt.xVelocity.takeIf { it.isFinite() } ?: 0f
            }
            recycleSwipeVelocityTracker()
            val threshold = width * 0.18f
            val step = when {
              dx < -threshold || vx < -520f -> 1
              dx > threshold || vx > 520f -> -1
              else -> 0
            }
            val changed = if (step != 0) swipeCb(step) else false
            if (!changed) {
              animate().translationX(0f).setDuration(140L).setInterpolator(SnappyOutInterpolator).start()
            }
            return true
          }
          recycleSwipeVelocityTracker()
        }
        MotionEvent.ACTION_CANCEL -> {
          if (isSwipingSlide) {
            isSwipingSlide = false
            animate().translationX(0f).setDuration(140L).setInterpolator(SnappyOutInterpolator).start()
          }
          recycleSwipeVelocityTracker()
        }
      }
    } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
      recycleSwipeVelocityTracker()
    }

    return super.onTouchEvent(event)
  }

  fun findText(query: String, onMatches: (activeOneBased: Int, totalMatches: Int) -> Unit) {
    if (destroyed) return
    val trimmed = query.trim()
    if (trimmed.isEmpty()) {
      clearFindMatches()
      onMatches(0, 0)
      return
    }
    activeFindQuery = trimmed
    activeFindCallback = onMatches
    setFindListener { activeMatchOrdinal, numberOfMatches, isDoneCounting ->
      if (destroyed) return@setFindListener
      if (isDoneCounting || numberOfMatches > 0) {
        val active = if (numberOfMatches > 0) (activeMatchOrdinal + 1).coerceIn(1, numberOfMatches) else 0
        onMatches(active, numberOfMatches)
      }
    }
    runCatching { findAllAsync(trimmed) }
  }

  fun findNextMatch(forward: Boolean) {
    if (!destroyed) runCatching { findNext(forward) }
  }

  fun clearFindMatches() {
    activeFindQuery = null
    activeFindCallback = null
    if (destroyed) return
    setFindListener(null)
    runCatching { clearMatches() }
  }

  fun setDocumentTextZoom(percent: Int) {
    if (destroyed) return
    val clamped = percent.coerceIn(80, 150)
    if (currentTextZoomPct == clamped) return
    currentTextZoomPct = clamped
    settings.textZoom = clamped
  }

  fun getDocumentTextZoom(): Int = currentTextZoomPct

  fun destroySafely() {
    if (destroyed) return
    destroyed = true
    loadGeneration++
    mediaAssets = emptyMap()
    activeFindQuery = null
    activeFindCallback = null
    recycleSwipeVelocityTracker()
    cancelPendingCallbacks()
    setFindListener(null)
    runCatching { clearMatches() }
    setOnScrollChangeListener(null)
    webViewClient = WebViewClient()
    stopLoading()
    loadUrl("about:blank")
    removeAllViews()
    destroy()
  }
}
