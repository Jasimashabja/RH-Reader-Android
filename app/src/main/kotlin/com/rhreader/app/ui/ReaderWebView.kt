package com.rhreader.app.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.view.GestureDetector
import android.view.MotionEvent
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import com.rhreader.app.ReadingMode
import kotlin.math.roundToInt

/**
 * Offline hardened WebView for DOCX, PPTX, DOC, PPT, Markdown, CSV, RTF, and TXT documents.
 * External links open in the system browser; OEM algorithmic darkening is disabled so images
 * are never double-darkened or inverted; monotonic generation guards rapid Dark/Light switches;
 * axis-aware scroll restore preserves exact slide position across Single-Page and theme toggles.
 */
@SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
internal class ReaderWebView(
  context: Context,
  private val onScrollChangedCallback: (scrollY: Int, progressFraction: Float) -> Unit,
  private val onSingleTapCallback: () -> Unit,
  private val onDoubleTapCallback: (() -> Unit)? = null,
) : WebView(context) {

  private var pendingScrollY: Int? = null
  private var pendingScrollFraction: Float? = null
  private var lastKnownScrollFraction: Float? = null
  private var isHorizontalDeck = false
  private var isRestoringScroll = false
  private var hasLoadedOnce = false
  private var suppressNextUpAfterDoubleTap = false
  private var loadGeneration = 0
  private var destroyed = false
  private var currentTextZoomPct = 100
  private var activeFindQuery: String? = null
  private var activeFindCallback: ((Int, Int) -> Unit)? = null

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
          suppressNextUpAfterDoubleTap = true
          cb()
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
      cacheMode = WebSettings.LOAD_NO_CACHE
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
        private fun computeProgress(): Float {
          val maxH = maxHorizontalScroll
          return if (isHorizontalDeck && maxH > 1) {
            (scrollX.toFloat() / maxH.toFloat()).coerceIn(0f, 1f)
          } else {
            (scrollY.toFloat() / maxVerticalScroll.toFloat()).coerceIn(0f, 1f)
          }
        }

        private fun notifyRestoredPosition() {
          if (destroyed) return
          val progress = computeProgress()
          lastKnownScrollFraction = progress
          onScrollChangedCallback(if (isHorizontalDeck) scrollX else scrollY, progress)
        }

        private fun applyTargetScroll(fraction: Float?, rawPos: Int?): Pair<Int, Int> {
          return if (isHorizontalDeck) {
            val targetX = if (fraction != null) {
              (fraction * maxHorizontalScroll).roundToInt().coerceAtLeast(0)
            } else {
              rawPos ?: 0
            }
            scrollTo(targetX, 0)
            targetX to scrollX
          } else {
            val targetY = if (fraction != null) {
              (fraction * maxVerticalScroll).roundToInt().coerceAtLeast(0)
            } else {
              rawPos ?: 0
            }
            scrollTo(0, targetY)
            targetY to scrollY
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
          val scheme = targetUri.scheme?.lowercase()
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
          val restoreFraction = pendingScrollFraction
          val restorePos = pendingScrollY
          if (restoreFraction != null || (restorePos != null && restorePos > 0)) {
            pendingScrollFraction = null
            pendingScrollY = null
            postDelayed({
              if (destroyed || !isAttachedToWindow || loadGeneration != finishedGen) {
                if (loadGeneration == finishedGen) isRestoringScroll = false
                return@postDelayed
              }
              val (target, actual) = applyTargetScroll(restoreFraction, restorePos)
              if (target > 0 && actual < target - 24) {
                postDelayed({
                  if (!destroyed && isAttachedToWindow && loadGeneration == finishedGen) {
                    applyTargetScroll(restoreFraction, target)
                    isRestoringScroll = false
                    notifyRestoredPosition()
                  } else if (loadGeneration == finishedGen) {
                    isRestoringScroll = false
                  }
                }, 90L)
              } else {
                isRestoringScroll = false
                notifyRestoredPosition()
              }
            }, 28L)
          } else {
            isRestoringScroll = false
            if (isAttachedToWindow) notifyRestoredPosition()
          }
          val pendingFind = activeFindQuery
          val pendingCb = activeFindCallback
          if (!pendingFind.isNullOrEmpty() && pendingCb != null && loadGeneration == finishedGen) {
            postDelayed({
              if (!destroyed && loadGeneration == finishedGen && activeFindQuery == pendingFind) {
                findText(pendingFind, pendingCb)
              }
            }, 60L)
          }
        }
      }

    setOnScrollChangeListener { _, nextX, nextY, _, _ ->
      if (isRestoringScroll || destroyed) return@setOnScrollChangeListener
      val maxH = (computeHorizontalScrollRange() - computeHorizontalScrollExtent())
      val progress = if (isHorizontalDeck && maxH > 16) {
        (nextX.toFloat() / maxH.toFloat()).coerceIn(0f, 1f)
      } else {
        (nextY.toFloat() / maxVerticalScroll.toFloat()).coerceIn(0f, 1f)
      }
      lastKnownScrollFraction = progress
      onScrollChangedCallback(if (isHorizontalDeck) nextX else nextY, progress)
    }
  }

  val maxVerticalScroll: Int
    get() = (computeVerticalScrollRange() - computeVerticalScrollExtent()).coerceAtLeast(1)

  val maxHorizontalScroll: Int
    get() = (computeHorizontalScrollRange() - computeHorizontalScrollExtent()).coerceAtLeast(1)

  fun loadDocumentHtml(
    html: String,
    readingMode: ReadingMode,
    initialScrollY: Int,
    horizontalMode: Boolean = false,
  ) {
    if (destroyed) return
    val prevHorizontal = isHorizontalDeck
    loadGeneration++
    val bgHex = when (readingMode) {
      ReadingMode.WHITE -> "#FFFFFF"
      ReadingMode.PAPER -> "#F4EDE0"
      ReadingMode.DARK -> "#101218"
    }
    setBackgroundColor(Color.parseColor(bgHex))
    if (hasLoadedOnce) {
      val fraction = if (!isRestoringScroll) {
        val currentPos = if (prevHorizontal) scrollX else scrollY
        val currentMax = if (prevHorizontal) maxHorizontalScroll else maxVerticalScroll
        if (currentPos > 0) {
          (currentPos.toFloat() / currentMax.toFloat()).coerceIn(0f, 1f)
        } else {
          lastKnownScrollFraction
        }
      } else {
        pendingScrollFraction ?: lastKnownScrollFraction
      }
      if (fraction != null && fraction > 0f) {
        pendingScrollFraction = fraction
        pendingScrollY = null
        isRestoringScroll = true
      }
    } else if (initialScrollY > 0) {
      pendingScrollY = initialScrollY
      pendingScrollFraction = null
      isRestoringScroll = true
    }
    isHorizontalDeck = horizontalMode
    hasLoadedOnce = true
    loadDataWithBaseURL("https://rh.local/", html, "text/html", "utf-8", null)
  }

  override fun onTouchEvent(event: MotionEvent): Boolean {
    tapDetector.onTouchEvent(event)
    if (suppressNextUpAfterDoubleTap) {
      if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
        suppressNextUpAfterDoubleTap = false
      }
      // Send a synthetic cancel so WebView does not trigger native double-tap zoom on slide decks.
      val cancel = MotionEvent.obtain(event)
      cancel.action = MotionEvent.ACTION_CANCEL
      super.onTouchEvent(cancel)
      cancel.recycle()
      return true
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
    activeFindQuery = null
    activeFindCallback = null
    removeCallbacks(null)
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
