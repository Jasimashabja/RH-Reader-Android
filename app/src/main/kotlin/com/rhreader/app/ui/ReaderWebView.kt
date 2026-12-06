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
import kotlin.math.roundToInt

/**
 * Offline hardened WebView for DOCX, PPTX, DOC, PPT, Markdown, CSV, RTF, and TXT documents.
 * External links open in the system browser; OEM algorithmic darkening is disabled so images
 * are never double-darkened or inverted; monotonic generation guards rapid Dark/Light switches.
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
  private var isRestoringScroll = false
  private var hasLoadedOnce = false
  private var loadGeneration = 0
  private var destroyed = false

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
        private fun notifyRestoredPosition() {
          if (destroyed) return
          val progress = (scrollY.toFloat() / maxVerticalScroll.toFloat()).coerceIn(0f, 1f)
          lastKnownScrollFraction = progress
          onScrollChangedCallback(scrollY, progress)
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
          val restoreY = pendingScrollY
          if (restoreFraction != null || (restoreY != null && restoreY > 0)) {
            pendingScrollFraction = null
            pendingScrollY = null
            postDelayed({
              if (destroyed || !isAttachedToWindow || loadGeneration != finishedGen) {
                if (loadGeneration == finishedGen) isRestoringScroll = false
                return@postDelayed
              }
              val targetY =
                if (restoreFraction != null) {
                  (restoreFraction * maxVerticalScroll).roundToInt().coerceAtLeast(0)
                } else {
                  restoreY ?: 0
                }
              scrollTo(0, targetY)
              if (targetY > 0 && scrollY < targetY - 24) {
                postDelayed({
                  if (!destroyed && isAttachedToWindow && loadGeneration == finishedGen) {
                    val refinedY =
                      if (restoreFraction != null) {
                        (restoreFraction * maxVerticalScroll).roundToInt().coerceAtLeast(0)
                      } else {
                        targetY
                      }
                    scrollTo(0, refinedY)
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
        }
      }

    setOnScrollChangeListener { _, nextX, nextY, _, _ ->
      if (isRestoringScroll || destroyed) return@setOnScrollChangeListener
      val maxH = (computeHorizontalScrollRange() - computeHorizontalScrollExtent())
      val progress = if (maxH > 16 && maxVerticalScroll <= 16) {
        (nextX.toFloat() / maxH.toFloat()).coerceIn(0f, 1f)
      } else {
        (nextY.toFloat() / maxVerticalScroll.toFloat()).coerceIn(0f, 1f)
      }
      lastKnownScrollFraction = progress
      onScrollChangedCallback(nextY, progress)
    }
  }

  val maxVerticalScroll: Int
    get() = (computeVerticalScrollRange() - computeVerticalScrollExtent()).coerceAtLeast(1)

  fun loadDocumentHtml(html: String, darkMode: Boolean, initialScrollY: Int) {
    if (destroyed) return
    loadGeneration++
    setBackgroundColor(if (darkMode) Color.parseColor("#101218") else Color.parseColor("#FFFFFF"))
    if (hasLoadedOnce) {
      val fraction = if (!isRestoringScroll && scrollY > 0) {
        (scrollY.toFloat() / maxVerticalScroll.toFloat()).coerceIn(0f, 1f)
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
    hasLoadedOnce = true
    loadDataWithBaseURL("https://rh.local/", html, "text/html", "utf-8", null)
  }

  override fun onTouchEvent(event: MotionEvent): Boolean {
    tapDetector.onTouchEvent(event)
    return super.onTouchEvent(event)
  }

  fun destroySafely() {
    if (destroyed) return
    destroyed = true
    loadGeneration++
    removeCallbacks(null)
    setOnScrollChangeListener(null)
    stopLoading()
    loadUrl("about:blank")
    removeAllViews()
    destroy()
  }
}
