package com.rhreader.app

import android.app.Activity
import android.content.ClipData
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.FrameLayout
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import com.rhreader.app.data.ReaderDatabase
import com.rhreader.app.pdf.PdfThumbnailCache
import com.rhreader.app.ui.QuickOpenView
import com.rhreader.app.ui.ReaderView
import com.rhreader.app.ui.SpinnerView
import com.rhreader.app.ui.dp
import java.io.BufferedInputStream
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipInputStream

private data class ActiveDocument(
  val uri: Uri,
  val uriKey: String,
  val displayName: String,
  val extension: String,
)

class MainActivity : Activity() {
  private val database by lazy { ReaderDatabase.getInstance(applicationContext) }
  private val mainHandler = Handler(Looper.getMainLooper())
  private val resolveGen = AtomicInteger(0)

  private lateinit var rootContainer: FrameLayout
  private var quickOpenView: QuickOpenView? = null
  private var readerView: ReaderView? = null
  private var closingReaderView: ReaderView? = null
  private var resolvingOverlay: FrameLayout? = null

  private var appDarkMode = false
  private var readerSystemBarsDark = false
  private var maxSavedFiles = 0
  private var volumeKeysEnabled = true
  private var activeDoc: ActiveDocument? = null
  private var resolvingIncoming = false
  private var intentConsumed = false
  private var launchedFromExternalApp = false

  private var topInsetPx = 0
  private var bottomInsetPx = 0
  private var imeBottomPx = 0

  private var backCallbackRegistered = false
  private val backInvokedCallback: OnBackInvokedCallback? =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      OnBackInvokedCallback { handleBackAction() }
    } else {
      null
    }

  private val cacheCleanupRunnable = Runnable {
    ioExecutor.execute { runCatching { cleanupStaleCacheFiles() } }
  }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    maxSavedFiles = loadHistoryLimit()
    volumeKeysEnabled = loadVolumeKeysEnabled()
    appDarkMode = false

    if (savedInstanceState != null) {
      intentConsumed = savedInstanceState.getBoolean(STATE_INTENT_CONSUMED, false)
      launchedFromExternalApp = savedInstanceState.getBoolean(STATE_EXTERNAL_LAUNCH, false)
      appDarkMode = savedInstanceState.getBoolean(STATE_DARK_MODE, false)
      val savedUri = savedInstanceState.getString(STATE_ACTIVE_URI)
      val savedName = savedInstanceState.getString(STATE_ACTIVE_NAME)
      val savedExt = savedInstanceState.getString(STATE_ACTIVE_EXT)
      if (!savedUri.isNullOrEmpty() && !savedName.isNullOrEmpty() && !savedExt.isNullOrEmpty()) {
        runCatching { Uri.parse(savedUri) }.getOrNull()?.let { parsed ->
          activeDoc = ActiveDocument(parsed, savedUri, savedName, savedExt)
        }
      }
    }

    rootContainer = FrameLayout(this)
    setContentView(rootContainer)
    configureEdgeToEdge(appDarkMode)
    setupWindowInsets()

    val launchUri = if (!intentConsumed) extractUriFromIntent(intent) else null
    val restoredDoc = activeDoc
    when {
      launchUri != null -> {
        intentConsumed = true
        launchedFromExternalApp = true
        launchResolveIncoming(launchUri)
      }
      restoredDoc != null -> {
        openDocumentView(restoredDoc)
      }
      else -> {
        showHomeScreen()
      }
    }
    rootContainer.requestApplyInsets()

    // Defer stale cache housekeeping well past cold start.
    mainHandler.postDelayed(cacheCleanupRunnable, 2500L)
  }

  override fun onWindowFocusChanged(hasFocus: Boolean) {
    super.onWindowFocusChanged(hasFocus)
    if (hasFocus) {
      applySystemBarContrast(if (readerView != null) readerSystemBarsDark else appDarkMode)
    }
  }

  override fun onResume() {
    super.onResume()
    applySystemBarContrast(if (readerView != null) readerSystemBarsDark else appDarkMode)
    quickOpenView?.refreshRelativeTimes()
  }

  override fun onStop() {
    super.onStop()
    readerView?.onHostStop()
  }

  override fun onDestroy() {
    flushClosingReader()
    super.onDestroy()
    mainHandler.removeCallbacks(cacheCleanupRunnable)
    resolveGen.incrementAndGet()
    unregisterPredictiveBackIfNeeded()
    readerView?.release()
    readerView = null
  }

  override fun onSaveInstanceState(outState: Bundle) {
    super.onSaveInstanceState(outState)
    outState.putBoolean(STATE_INTENT_CONSUMED, intentConsumed)
    outState.putBoolean(STATE_EXTERNAL_LAUNCH, launchedFromExternalApp)
    outState.putBoolean(STATE_DARK_MODE, appDarkMode)
    activeDoc?.let { doc ->
      outState.putString(STATE_ACTIVE_URI, doc.uriKey)
      outState.putString(STATE_ACTIVE_NAME, doc.displayName)
      outState.putString(STATE_ACTIVE_EXT, doc.extension)
    }
  }

  override fun onConfigurationChanged(newConfig: Configuration) {
    super.onConfigurationChanged(newConfig)
    applySystemBarContrast(if (readerView != null) readerSystemBarsDark else appDarkMode)
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    setIntent(intent)
    val uri = extractUriFromIntent(intent)
    if (uri != null) {
      intentConsumed = true
      launchedFromExternalApp = true
      launchResolveIncoming(uri)
    } else if (intent.action == Intent.ACTION_MAIN) {
      launchedFromExternalApp = false
    }
  }

  @Deprecated("Framework callback for zero-dependency Activity without AndroidX")
  override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
    @Suppress("DEPRECATION")
    super.onActivityResult(requestCode, resultCode, data)
    if (requestCode == REQ_PICK_DOCUMENT && resultCode == RESULT_OK) {
      val pickedUri = data?.data ?: return
      launchResolveIncoming(pickedUri)
    }
  }

  override fun dispatchKeyEvent(event: KeyEvent): Boolean {
    if (volumeKeysEnabled &&
      (event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN || event.keyCode == KeyEvent.KEYCODE_VOLUME_UP)
    ) {
      val activeReader = readerView
      if (activeReader != null && activeReader.canHandleVolumeKeys()) {
        if (event.action == KeyEvent.ACTION_DOWN) {
          activeReader.handleVolumeKey(event.keyCode)
          return true
        }
        if (event.action == KeyEvent.ACTION_UP) {
          // Consume ACTION_UP too so Android never triggers a stray volume HUD or beep on release.
          return true
        }
      }
    }
    return super.dispatchKeyEvent(event)
  }

  @Deprecated("Fallback for API 26-32; API 33+ uses OnBackInvokedDispatcher")
  override fun onBackPressed() {
    if (!handleBackAction()) {
      @Suppress("DEPRECATION")
      super.onBackPressed()
    }
  }

  private fun handleBackAction(): Boolean {
    val activeReader = readerView
    if (activeReader != null && activeReader.dismissJumpOverlay()) {
      return true
    }
    if (activeDoc != null || resolvingIncoming) {
      resolveGen.incrementAndGet()
      resolvingIncoming = false
      closeReaderAndShowHome()
      return true
    }
    if (quickOpenView?.handleBackIfActive() == true) {
      return true
    }
    return false
  }

  private fun syncPredictiveBackRegistration() {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
    val cb = backInvokedCallback ?: return
    val shouldIntercept = activeDoc != null || resolvingIncoming || (quickOpenView?.hasBackStackState() == true)
    if (shouldIntercept && !backCallbackRegistered) {
      runCatching {
        onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, cb)
        backCallbackRegistered = true
      }
    } else if (!shouldIntercept && backCallbackRegistered) {
      runCatching { onBackInvokedDispatcher.unregisterOnBackInvokedCallback(cb) }
      backCallbackRegistered = false
    }
  }

  private fun unregisterPredictiveBackIfNeeded() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && backCallbackRegistered) {
      backInvokedCallback?.let { cb -> runCatching { onBackInvokedDispatcher.unregisterOnBackInvokedCallback(cb) } }
      backCallbackRegistered = false
    }
  }

  private fun configureEdgeToEdge(dark: Boolean) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
      window.attributes = window.attributes.apply {
        layoutInDisplayCutoutMode =
          if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
          } else {
            WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
          }
      }
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
      window.isNavigationBarContrastEnforced = false
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
      @Suppress("DEPRECATION")
      window.setDecorFitsSystemWindows(false)
    }
    applySystemBarContrast(dark)
  }

  private fun applySystemBarContrast(dark: Boolean) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
      @Suppress("DEPRECATION")
      window.statusBarColor = Color.TRANSPARENT
      @Suppress("DEPRECATION")
      window.navigationBarColor = Color.TRANSPARENT
      val mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
        WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
      window.insetsController?.setSystemBarsAppearance(if (dark) 0 else mask, mask)
    } else {
      @Suppress("DEPRECATION")
      window.statusBarColor = Color.TRANSPARENT
      @Suppress("DEPRECATION")
      window.navigationBarColor = if (dark) Color.TRANSPARENT else 0x44000000
      @Suppress("DEPRECATION")
      var flags = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
        View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
        View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
      if (!dark) {
        @Suppress("DEPRECATION")
        flags = flags or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
          @Suppress("DEPRECATION")
          flags = flags or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        }
      }
      @Suppress("DEPRECATION")
      window.decorView.systemUiVisibility = flags
    }
  }

  private fun setupWindowInsets() {
    rootContainer.setOnApplyWindowInsetsListener { _, insets ->
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        val bars = insets.getInsets(WindowInsets.Type.statusBars() or WindowInsets.Type.displayCutout())
        val nav = insets.getInsets(WindowInsets.Type.navigationBars())
        val ime = insets.getInsets(WindowInsets.Type.ime())
        topInsetPx = bars.top
        bottomInsetPx = nav.bottom
        imeBottomPx = ime.bottom
      } else {
        @Suppress("DEPRECATION")
        topInsetPx = insets.systemWindowInsetTop
        @Suppress("DEPRECATION")
        bottomInsetPx = insets.systemWindowInsetBottom
        imeBottomPx = 0
      }
      quickOpenView?.setSystemInsets(topInsetPx, bottomInsetPx, imeBottomPx)
      readerView?.setSystemInsets(topInsetPx, bottomInsetPx, imeBottomPx)
      insets
    }
  }

  private fun showResolvingSpinner() {
    if (resolvingOverlay != null) return
    val overlay = FrameLayout(this).apply {
      setBackgroundColor(0xFFECEDF0.toInt())
      val spinner = SpinnerView(this@MainActivity, strokeDp = 2.5f)
      addView(spinner, FrameLayout.LayoutParams(dp(28f), dp(28f), Gravity.CENTER))
    }
    resolvingOverlay = overlay
    rootContainer.addView(overlay, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
  }

  private fun removeResolvingSpinner() {
    resolvingOverlay?.let { rootContainer.removeView(it) }
    resolvingOverlay = null
  }

  private fun showHomeScreen() {
    launchedFromExternalApp = false
    readerSystemBarsDark = false
    applySystemBarContrast(appDarkMode)
    removeResolvingSpinner()
    readerView?.let {
      it.release()
      rootContainer.removeView(it)
      readerView = null
    }
    activeDoc = null
    syncPredictiveBackRegistration()

    val existing = quickOpenView
    val home = if (existing != null) {
      existing.visibility = View.VISIBLE
      existing.setHistoryLimit(maxSavedFiles)
      existing.applyTheme(appDarkMode)
      existing
    } else {
      QuickOpenView(
        context = this,
        initialDarkMode = appDarkMode,
        initialHistoryLimit = maxSavedFiles,
        initialVolumeKeysEnabled = volumeKeysEnabled,
        onPickDocument = {
          launchedFromExternalApp = false
          launchDocumentPicker()
        },
        onOpenRecent = { item ->
          launchedFromExternalApp = false
          val parsed = runCatching { Uri.parse(item.uriKey) }.getOrNull()
          if (parsed != null) {
            openDocumentView(
              ActiveDocument(
                uri = parsed,
                uriKey = item.uriKey,
                displayName = item.displayName,
                extension = item.extension,
              ),
            )
          }
        },
        onTogglePinBatch = { uriKeys, nextPinned ->
          database.setPinnedBatchAsync(uriKeys, nextPinned) { refreshHomeRecents() }
        },
        onShareRecent = { item ->
          shareSavedDocument(item)
        },
        onDeleteBatch = { uriKeys ->
          database.deleteStatesBatchAsync(uriKeys) { refreshHomeRecents() }
        },
        onRestoreBatch = { items ->
          database.enqueueUpsertBatch(items, maxSavedFiles) { refreshHomeRecents() }
        },
        onClearAllRecent = {
          PdfThumbnailCache.clearAllAsync(this)
          database.clearAllAsync { refreshHomeRecents() }
        },
        onChangeHistoryLimit = { nextLimit ->
          maxSavedFiles = nextLimit
          saveHistoryLimit(nextLimit)
          if (nextLimit > 0) {
            database.enqueueTrimToLimit(nextLimit) { refreshHomeRecents() }
          } else {
            refreshHomeRecents()
          }
        },
        onToggleTheme = {
          val nextDark = !appDarkMode
          appDarkMode = nextDark
          applySystemBarContrast(nextDark)
          quickOpenView?.applyTheme(nextDark)
        },
        onToggleVolumeKeys = { enabled ->
          volumeKeysEnabled = enabled
          saveVolumeKeysEnabled(enabled)
        },
        onNavStateChanged = { syncPredictiveBackRegistration() },
      ).also { v ->
        v.setSystemInsets(topInsetPx, bottomInsetPx, imeBottomPx)
        quickOpenView = v
        rootContainer.addView(v, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
      }
    }
    home.setSystemInsets(topInsetPx, bottomInsetPx, imeBottomPx)
    refreshHomeRecents()
  }

  private fun refreshHomeRecents() {
    val queryLimit = if (maxSavedFiles > 0) (maxSavedFiles + 50) else 200
    database.listRecentDocumentsAsync(queryLimit) { list ->
      if (!isDestroyed && !isFinishing) {
        quickOpenView?.setRecentDocuments(list)
      }
    }
  }

  private fun openDocumentView(doc: ActiveDocument) {
    flushClosingReader()
    removeResolvingSpinner()
    readerView?.let {
      it.release()
      rootContainer.removeView(it)
      readerView = null
    }
    quickOpenView?.visibility = View.GONE
    activeDoc = doc
    syncPredictiveBackRegistration()

    // Always open every file in crisp pure White Mode.
    readerSystemBarsDark = false
    applySystemBarContrast(false)

    val viewer = ReaderView(
      context = this,
      uri = doc.uri,
      uriKey = doc.uriKey,
      displayName = doc.displayName,
      extension = doc.extension,
      initialMode = ReadingMode.WHITE,
      maxSavedFiles = maxSavedFiles,
      database = database,
      onSystemBarDarkChanged = { barsDark ->
        readerSystemBarsDark = barsDark
        applySystemBarContrast(barsDark)
      },
      onRemoveFromRecents = {
        val keyToRemove = doc.uriKey
        closeReaderAndShowHome()
        database.deleteStateAsync(keyToRemove) { refreshHomeRecents() }
      },
      onBack = { closeReaderAndShowHome() },
    )
    viewer.setSystemInsets(topInsetPx, bottomInsetPx, imeBottomPx)
    viewer.alpha = 0f
    viewer.scaleX = 0.97f
    viewer.scaleY = 0.97f
    readerView = viewer
    rootContainer.addView(viewer, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
    viewer.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(160L).start()
  }

  private fun flushClosingReader() {
    closingReaderView?.let { old ->
      closingReaderView = null
      old.animate().cancel()
      old.release()
      rootContainer.removeView(old)
    }
  }

  private fun closeReaderAndShowHome() {
    if (launchedFromExternalApp) {
      flushClosingReader()
      readerView?.release()
      readerView = null
      activeDoc = null
      unregisterPredictiveBackIfNeeded()
      finish()
      return
    }
    flushClosingReader()
    val active = readerView
    if (active == null) {
      showHomeScreen()
      return
    }
    active.flushPendingSave()
    readerView = null
    closingReaderView = active
    showHomeScreen()
    active.isEnabled = false
    active.isClickable = false
    active.bringToFront()
    active.animate().cancel()
    active.animate()
      .alpha(0f)
      .scaleX(0.97f)
      .scaleY(0.97f)
      .setDuration(130L)
      .withEndAction {
        if (closingReaderView === active) {
          closingReaderView = null
        }
        active.release()
        rootContainer.removeView(active)
      }
      .start()
  }

  private fun shareSavedDocument(item: com.rhreader.app.data.SavedDocumentState) {
    runCatching {
      val parsed = Uri.parse(item.uriKey)
      if (parsed.scheme == "file") return
      val mime = when (item.extension.lowercase()) {
        "pdf" -> "application/pdf"
        "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        "pptx" -> "application/vnd.openxmlformats-officedocument.presentationml.presentation"
        "xlsx", "xlsm" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
        "doc" -> "application/msword"
        "ppt" -> "application/vnd.ms-powerpoint"
        "xls" -> "application/vnd.ms-excel"
        "md", "markdown" -> "text/markdown"
        "csv" -> "text/csv"
        "rtf" -> "application/rtf"
        else -> "text/plain"
      }
      val sendIntent = Intent(Intent.ACTION_SEND).apply {
        type = mime
        putExtra(Intent.EXTRA_STREAM, parsed)
        putExtra(Intent.EXTRA_SUBJECT, item.displayName)
        clipData = ClipData.newUri(contentResolver, item.displayName, parsed)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
      }
      val chooser = Intent.createChooser(sendIntent, "Share ${item.displayName}").apply {
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
      }
      startActivity(chooser)
    }
  }

  private fun launchDocumentPicker() {
    runCatching {
      val picker = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
        addCategory(Intent.CATEGORY_OPENABLE)
        type = "*/*"
      }
      @Suppress("DEPRECATION")
      startActivityForResult(picker, REQ_PICK_DOCUMENT)
    }
  }

  private fun launchResolveIncoming(uri: Uri) {
    val myGen = resolveGen.incrementAndGet()
    resolvingIncoming = true
    syncPredictiveBackRegistration()
    showResolvingSpinner()

    ioExecutor.execute {
      val resolved = runCatching {
        tryPersistReadPermission(uri)
        resolveDocument(uri)
      }.getOrNull()

      mainHandler.post {
        if (isDestroyed || resolveGen.get() != myGen) return@post
        resolvingIncoming = false
        removeResolvingSpinner()
        if (resolved != null) {
          openDocumentView(resolved)
        } else if (activeDoc == null) {
          showHomeScreen()
        } else {
          syncPredictiveBackRegistration()
        }
      }
    }
  }

  private fun loadHistoryLimit(): Int =
    getSharedPreferences(PREFS_NAME, MODE_PRIVATE).getInt(PREF_MAX_SAVED_FILES, 0).coerceAtLeast(0)

  private fun saveHistoryLimit(limit: Int) {
    getSharedPreferences(PREFS_NAME, MODE_PRIVATE).edit().putInt(PREF_MAX_SAVED_FILES, limit.coerceAtLeast(0)).apply()
  }

  private fun loadVolumeKeysEnabled(): Boolean =
    getSharedPreferences(PREFS_NAME, MODE_PRIVATE).getBoolean(PREF_VOLUME_KEYS, true)

  private fun saveVolumeKeysEnabled(enabled: Boolean) {
    getSharedPreferences(PREFS_NAME, MODE_PRIVATE).edit().putBoolean(PREF_VOLUME_KEYS, enabled).apply()
  }

  private fun extractUriFromIntent(incoming: Intent?): Uri? {
    if (incoming == null) return null
    return when (incoming.action) {
      Intent.ACTION_VIEW -> {
        incoming.data
          ?: incoming.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.uri
          ?: readStreamUriExtra(incoming)
      }
      Intent.ACTION_SEND -> {
        readStreamUriExtra(incoming)
          ?: incoming.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.uri
          ?: incoming.data
      }
      else -> null
    }
  }

  private fun readStreamUriExtra(incoming: Intent): Uri? =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      incoming.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
    } else {
      @Suppress("DEPRECATION")
      incoming.getParcelableExtra(Intent.EXTRA_STREAM)
    }

  private fun tryPersistReadPermission(uri: Uri) {
    runCatching {
      contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
  }

  private fun resolveDocument(uri: Uri): ActiveDocument {
    val queriedName = queryDisplayName(uri)
    val fallbackSegment =
      uri.lastPathSegment
        ?.let { runCatching { Uri.decode(it) }.getOrDefault(it) }
        ?.substringAfterLast('/')
        ?.substringAfterLast(':')
    val rawName =
      queriedName?.takeIf { it.isNotBlank() }
        ?: fallbackSegment?.takeIf { it.isNotBlank() }
        ?: "Document"

    val rawExt = rawName.substringAfterLast('.', "").lowercase()
    val mimeExt = mimeTypeToExtension(runCatching { contentResolver.getType(uri) }.getOrNull())
    val sniffed =
      if (rawExt !in KNOWN_EXTENSIONS || rawExt in AMBIGUOUS_EXTENSIONS) {
        sniffExtensionFromHeader(uri)
      } else {
        null
      }

    // Prefer magic-byte detection when a file is misnamed (e.g., OOXML .docx or PDF saved as .doc/.txt),
    // while preserving .ppt for genuine OLE2 PowerPoint files.
    val resolvedExt =
      when {
        sniffed == "ole2" && (rawExt == "ppt" || mimeExt == "ppt") -> "ppt"
        sniffed == "ole2" && (rawExt == "xls" || mimeExt == "xls") -> "xls"
        sniffed == "ole2" -> "doc"
        sniffed != null && rawExt in AMBIGUOUS_EXTENSIONS -> sniffed
        rawExt in KNOWN_EXTENSIONS -> rawExt
        mimeExt != null -> mimeExt
        sniffed != null -> sniffed
        else -> rawExt.ifEmpty { "txt" }
      }

    val displayName =
      if (rawExt.isNotEmpty()) rawName else "${rawName.trimEnd('.')}.$resolvedExt"

    return ActiveDocument(
      uri = uri,
      uriKey = uri.toString(),
      displayName = displayName,
      extension = resolvedExt,
    )
  }

  /** Detects PDF, DOCX, PPTX, RTF, or legacy OLE2 DOC when URIs lack MIME/extension or are misnamed. */
  private fun sniffExtensionFromHeader(uri: Uri): String? =
    runCatching {
      contentResolver.openInputStream(uri)?.use { raw ->
        val stream = BufferedInputStream(raw, 8192)
        stream.mark(16)
        val header = ByteArray(8)
        var read = 0
        while (read < header.size) {
          val n = stream.read(header, read, header.size - read)
          if (n < 0) break
          if (n == 0) continue
          read += n
        }
        if (read < 4) return@use null
        if (header[0] == '%'.code.toByte() && header[1] == 'P'.code.toByte() &&
          header[2] == 'D'.code.toByte() && header[3] == 'F'.code.toByte()
        ) {
          return@use "pdf"
        }
        if (read >= 5 && String(header, 0, 5, Charsets.US_ASCII).equals("{\\rtf", ignoreCase = true)) {
          return@use "rtf"
        }
        if (header[0] == 0x50.toByte() && header[1] == 0x4B.toByte() &&
          header[2] == 0x03.toByte() && header[3] == 0x04.toByte()
        ) {
          stream.reset()
          ZipInputStream(stream).use { zis ->
            var inspected = 0
            while (inspected < 128) {
              val name = zis.nextEntry?.name ?: break
              inspected++
              if (name.startsWith("word/", ignoreCase = true)) return@use "docx"
              if (name.startsWith("ppt/", ignoreCase = true)) return@use "pptx"
              if (name.startsWith("xl/", ignoreCase = true)) return@use "xlsx"
            }
          }
        }
        if (read >= 8 &&
          header[0] == 0xD0.toByte() && header[1] == 0xCF.toByte() &&
          header[2] == 0x11.toByte() && header[3] == 0xE0.toByte()
        ) {
          return@use "ole2"
        }
        null
      }
    }.getOrNull()

  private fun queryDisplayName(uri: Uri): String? {
    if (uri.scheme == "file") return uri.path?.substringAfterLast('/')
    return runCatching {
      contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
        if (c.moveToFirst()) c.getString(0) else null
      }
    }.getOrNull()
  }

  private fun cleanupStaleCacheFiles() {
    val cutoff = System.currentTimeMillis() - 12L * 60L * 60L * 1000L
    cacheDir.listFiles()?.forEach { file ->
      if ((file.name.startsWith("rh_pdf_") || file.name.startsWith("rh_doc_")) && file.lastModified() < cutoff) {
        runCatching { file.delete() }
      }
    }
  }

  private companion object {
    const val REQ_PICK_DOCUMENT = 1001
    const val STATE_ACTIVE_URI = "rh_active_uri"
    const val STATE_ACTIVE_NAME = "rh_active_name"
    const val PREFS_NAME = "rh_reader_prefs"
    const val PREF_MAX_SAVED_FILES = "max_saved_files"
    const val PREF_VOLUME_KEYS = "volume_keys_turn_pages"
    const val STATE_ACTIVE_EXT = "rh_active_ext"
    const val STATE_INTENT_CONSUMED = "rh_intent_consumed"
    const val STATE_EXTERNAL_LAUNCH = "rh_external_launch"
    const val STATE_DARK_MODE = "rh_dark_mode"

    val ioExecutor = Executors.newCachedThreadPool { r ->
      Thread(r, "rh-main-io").apply { isDaemon = true }
    }

    val KNOWN_EXTENSIONS =
      setOf("pdf", "docx", "pptx", "xlsx", "xlsm", "xls", "doc", "ppt", "md", "markdown", "txt", "log", "csv", "tsv", "rtf")
    val AMBIGUOUS_EXTENSIONS = setOf("doc", "ppt", "xls", "txt")

    fun mimeTypeToExtension(mime: String?): String? =
      when (mime?.lowercase()) {
        "application/pdf" -> "pdf"
        "application/vnd.openxmlformats-officedocument.wordprocessingml.document" -> "docx"
        "application/vnd.openxmlformats-officedocument.presentationml.presentation" -> "pptx"
        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
        "application/vnd.ms-excel.sheet.macroenabled.12" -> "xlsx"
        "application/msword" -> "doc"
        "application/vnd.ms-powerpoint" -> "ppt"
        "application/vnd.ms-excel" -> "xls"
        "text/markdown" -> "md"
        "text/csv", "text/comma-separated-values" -> "csv"
        "text/tab-separated-values" -> "tsv"
        "application/rtf", "text/rtf" -> "rtf"
        "text/plain" -> "txt"
        else -> null
      }
  }
}
