package com.rhreader.app

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.FrameLayout
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import com.rhreader.app.converter.OoxmlHelper
import com.rhreader.app.data.CacheStorageHelper
import com.rhreader.app.data.DeviceDocument
import com.rhreader.app.data.DeviceDocumentScanner
import com.rhreader.app.data.DocumentAccessHelper
import com.rhreader.app.data.LocalDocumentProvider
import com.rhreader.app.data.SavedDocumentState
import com.rhreader.app.data.LibraryTheme
import com.rhreader.app.data.ReaderDatabase
import com.rhreader.app.data.SettingsRepository
import com.rhreader.app.pdf.PdfThumbnailCache
import com.rhreader.app.ui.AppHaptics
import com.rhreader.app.ui.QuickOpenView
import com.rhreader.app.ui.ReaderView
import com.rhreader.app.ui.SpinnerView
import com.rhreader.app.ui.dp
import java.io.BufferedInputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipInputStream
import java.util.Locale

private data class ActiveDocument(
  val uri: Uri,
  val uriKey: String,
  val displayName: String,
  val extension: String,
  val persistInHistory: Boolean = true,
)

private sealed class IncomingResolveResult {
  data class Supported(val doc: ActiveDocument) : IncomingResolveResult()
  data class Unsupported(
    val uri: Uri,
    val displayName: String,
    val extension: String,
    val mimeType: String?,
    val sizeBytes: Long,
  ) : IncomingResolveResult()
}

class MainActivity : Activity() {
  private val database by lazy { ReaderDatabase.getInstance(applicationContext) }
  private val settingsRepo by lazy { SettingsRepository(applicationContext) }
  private val mainHandler = Handler(Looper.getMainLooper())
  private val resolveGen = AtomicInteger(0)
  private val recentsRefreshGen = AtomicInteger(0)
  private val deviceScanGen = AtomicInteger(0)
  private var activeScanCancel: AtomicBoolean? = null
  private var lastKnownFullStorageAccess = false
  private var cachedDeviceDocs: List<DeviceDocument> = emptyList()
  private var lastHomeRefreshMs = 0L

  private lateinit var rootContainer: FrameLayout
  private var quickOpenView: QuickOpenView? = null
  private var readerView: ReaderView? = null
  private var closingReaderView: ReaderView? = null
  private var resolvingOverlay: FrameLayout? = null

  private var readerSystemBarsDark = false
  private var isActivityResumed = false
  private var activeDoc: ActiveDocument? = null
  private var resolvingIncoming = false
  private var intentConsumed = false
  private var launchedFromExternalApp = false

  private fun isSystemNightMode(config: Configuration = resources.configuration): Boolean =
    (config.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

  private fun effectiveLibraryDark(config: Configuration = resources.configuration): Boolean =
    settingsRepo.current.resolveLibraryDark(isSystemNightMode(config))

  private fun syncKeepScreenAwake() {
    val activeReader = readerView
    val shouldStayAwake = isActivityResumed &&
      activeReader != null &&
      activeReader.hasActiveDocument() &&
      settingsRepo.current.keepScreenAwake
    if (shouldStayAwake) {
      window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    } else {
      window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }
  }

  private var leftInsetPx = 0
  private var topInsetPx = 0
  private var rightInsetPx = 0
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
    ReaderView.ioExecutor.execute { runCatching { cleanupStaleCacheFiles() } }
  }
  private val deferredPreScanRunnable = Runnable {
    if (!isDestroyed && !isFinishing && readerView == null && cachedDeviceDocs.isEmpty()) {
      val fullNow = DeviceDocumentScanner.hasFullStoragePermission(this)
      if (fullNow || settingsRepo.current.linkedFolderUris.isNotEmpty()) {
        scanDeviceDocumentsAsync(userInitiated = false)
      }
    }
  }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    // Load ReaderPrefs once at cold start (zero SharedPreferences reads in rendering hot paths).
    AppHaptics.enabled = settingsRepo.current.hapticFeedback
    val initialLibraryDark = effectiveLibraryDark()

    if (savedInstanceState != null) {
      intentConsumed = savedInstanceState.getBoolean(STATE_INTENT_CONSUMED, false)
      launchedFromExternalApp = savedInstanceState.getBoolean(STATE_EXTERNAL_LAUNCH, false)
      val savedUri = savedInstanceState.getString(STATE_ACTIVE_URI)
      val savedName = savedInstanceState.getString(STATE_ACTIVE_NAME)
      val savedExt = savedInstanceState.getString(STATE_ACTIVE_EXT)
      if (!savedUri.isNullOrEmpty() && !savedName.isNullOrEmpty() && !savedExt.isNullOrEmpty()) {
        val savedPersist = savedInstanceState.getBoolean(STATE_ACTIVE_PERSIST, true)
        runCatching { Uri.parse(savedUri) }.getOrNull()?.let { parsed ->
          activeDoc = ActiveDocument(parsed, savedUri, savedName, savedExt, persistInHistory = savedPersist)
        }
      }
    }

    rootContainer = FrameLayout(this)
    setContentView(rootContainer)
    configureEdgeToEdge(initialLibraryDark)
    setupWindowInsets()

    val launchUri = if (!intentConsumed) extractUriFromIntent(intent) else null
    val restoredDoc = activeDoc
    when {
      launchUri != null -> {
        intentConsumed = true
        launchResolveIncoming(launchUri, fromExternal = true)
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
      applySystemBarContrast(if (readerView != null) readerSystemBarsDark else effectiveLibraryDark())
    }
  }

  override fun onResume() {
    super.onResume()
    isActivityResumed = true
    syncKeepScreenAwake()
    applySystemBarContrast(if (readerView != null) readerSystemBarsDark else effectiveLibraryDark())
    quickOpenView?.refreshRelativeTimes()
    quickOpenView?.refreshSettingsCacheIfVisible()
    val currentFullAccess = DeviceDocumentScanner.hasFullStoragePermission(this)
    if (currentFullAccess != lastKnownFullStorageAccess) {
      lastKnownFullStorageAccess = currentFullAccess
      scanDeviceDocumentsAsync(userInitiated = false)
    }
    if (readerView == null && quickOpenView?.visibility == View.VISIBLE) {
      val now = android.os.SystemClock.uptimeMillis()
      if (now - lastHomeRefreshMs >= 1500L) {
        refreshHomeRecents()
      }
    }
  }

  override fun onPause() {
    isActivityResumed = false
    syncKeepScreenAwake()
    super.onPause()
  }

  override fun onStop() {
    isActivityResumed = false
    syncKeepScreenAwake()
    super.onStop()
    flushClosingReader()
    readerView?.onHostStop()
  }

  override fun onTrimMemory(level: Int) {
    super.onTrimMemory(level)
    @Suppress("DEPRECATION")
    if (level >= TRIM_MEMORY_UI_HIDDEN) {
      PdfThumbnailCache.trimMemory()
      readerView?.onMemoryTrim()
    }
  }

  override fun onDestroy() {
    flushClosingReader()
    super.onDestroy()
    mainHandler.removeCallbacks(cacheCleanupRunnable)
    mainHandler.removeCallbacks(deferredPreScanRunnable)
    resolveGen.incrementAndGet()
    deviceScanGen.incrementAndGet()
    activeScanCancel?.set(true)
    unregisterPredictiveBackIfNeeded()
    readerView?.release()
    readerView = null
    syncKeepScreenAwake()
  }

  override fun onSaveInstanceState(outState: Bundle) {
    super.onSaveInstanceState(outState)
    outState.putBoolean(STATE_INTENT_CONSUMED, intentConsumed)
    outState.putBoolean(STATE_EXTERNAL_LAUNCH, launchedFromExternalApp)
    activeDoc?.let { doc ->
      outState.putString(STATE_ACTIVE_URI, doc.uriKey)
      outState.putString(STATE_ACTIVE_NAME, doc.displayName)
      outState.putString(STATE_ACTIVE_EXT, doc.extension)
      outState.putBoolean(STATE_ACTIVE_PERSIST, doc.persistInHistory)
    }
  }

  override fun onConfigurationChanged(newConfig: Configuration) {
    super.onConfigurationChanged(newConfig)
    val libDark = effectiveLibraryDark(newConfig)
    if (settingsRepo.current.libraryTheme == LibraryTheme.SYSTEM) {
      quickOpenView?.applyTheme(libDark)
    }
    applySystemBarContrast(if (readerView != null) readerSystemBarsDark else libDark)
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    setIntent(intent)
    val uri = extractUriFromIntent(intent)
    if (uri != null) {
      intentConsumed = true
      launchResolveIncoming(uri, fromExternal = true)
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
      launchResolveIncoming(pickedUri, fromExternal = false)
    } else if (requestCode == REQ_PICK_FOLDER_TREE && resultCode == RESULT_OK) {
      val treeUri = data?.data ?: return
      runCatching {
        contentResolver.takePersistableUriPermission(treeUri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
      }
      val key = treeUri.toString()
      val updated = settingsRepo.update { prefs ->
        prefs.copy(linkedFolderUris = (prefs.linkedFolderUris + key).take(16).toSet())
      }
      quickOpenView?.applyPrefsAndTheme(updated, effectiveLibraryDark(), rebuildIfSettings = true)
      quickOpenView?.showNotice("Folder linked")
      scanDeviceDocumentsAsync(userInitiated = false)
    }
  }

  override fun onRequestPermissionsResult(
    requestCode: Int,
    permissions: Array<out String>,
    grantResults: IntArray,
  ) {
    super.onRequestPermissionsResult(requestCode, permissions, grantResults)
    if (requestCode == REQ_STORAGE_PERMISSION) {
      val granted = grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED
      lastKnownFullStorageAccess = granted || DeviceDocumentScanner.hasFullStoragePermission(this)
      if (lastKnownFullStorageAccess) {
        scanDeviceDocumentsAsync(userInitiated = false)
      } else {
        quickOpenView?.showNotice("Storage permission denied — you can still use Choose Folder")
      }
    }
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
    if (Build.VERSION.SDK_INT in Build.VERSION_CODES.R until Build.VERSION_CODES.VANILLA_ICE_CREAM) {
      @Suppress("DEPRECATION")
      window.setDecorFitsSystemWindows(false)
    }
    applySystemBarContrast(dark)
  }

  private fun applySystemBarContrast(dark: Boolean) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
      if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) {
        @Suppress("DEPRECATION")
        window.statusBarColor = Color.TRANSPARENT
        @Suppress("DEPRECATION")
        window.navigationBarColor = Color.TRANSPARENT
      }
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
        leftInsetPx = maxOf(bars.left, nav.left)
        topInsetPx = bars.top
        rightInsetPx = maxOf(bars.right, nav.right)
        bottomInsetPx = maxOf(bars.bottom, nav.bottom)
        imeBottomPx = ime.bottom
      } else {
        @Suppress("DEPRECATION")
        leftInsetPx = insets.systemWindowInsetLeft
        @Suppress("DEPRECATION")
        topInsetPx = insets.systemWindowInsetTop
        @Suppress("DEPRECATION")
        rightInsetPx = insets.systemWindowInsetRight
        @Suppress("DEPRECATION")
        bottomInsetPx = insets.systemWindowInsetBottom
        imeBottomPx = 0
      }
      quickOpenView?.setSystemInsets(topInsetPx, bottomInsetPx, imeBottomPx, leftInsetPx, rightInsetPx)
      readerView?.setSystemInsets(topInsetPx, bottomInsetPx, imeBottomPx, leftInsetPx, rightInsetPx)
      insets
    }
  }

  private fun showResolvingSpinner() {
    if (resolvingOverlay != null) return
    val overlay = FrameLayout(this).apply {
      isClickable = true
      isFocusable = true
      setBackgroundColor(if (effectiveLibraryDark()) 0xFF121110.toInt() else 0xFFF5F2ED.toInt())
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
    val libDark = effectiveLibraryDark()
    applySystemBarContrast(libDark)
    removeResolvingSpinner()
    readerView?.let {
      it.release()
      rootContainer.removeView(it)
      readerView = null
    }
    activeDoc = null
    syncKeepScreenAwake()
    syncPredictiveBackRegistration()

    val currentPrefs = settingsRepo.current
    val existing = quickOpenView
    val home = if (existing != null) {
      existing.visibility = View.VISIBLE
      existing.applyPrefsAndTheme(currentPrefs, libDark, rebuildIfSettings = true)
      existing
    } else {
      QuickOpenView(
        context = this,
        initialDarkMode = libDark,
        initialPrefs = currentPrefs,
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
          database.enqueueUpsertBatch(items, settingsRepo.current.maxSavedFilesForDb) { refreshHomeRecents() }
        },
        onUpdatePrefs = { rebuildSettings, transform ->
          val updated = settingsRepo.update(transform)
          AppHaptics.enabled = updated.hapticFeedback
          val nextDark = effectiveLibraryDark()
          applySystemBarContrast(if (readerView != null) readerSystemBarsDark else nextDark)
          quickOpenView?.applyPrefsAndTheme(updated, nextDark, rebuildIfSettings = rebuildSettings)
          syncKeepScreenAwake()
        },
        onTrimRecentLimit = { limit, onDone ->
          database.enqueueTrimToLimit(limit) { removed ->
            if (!isDestroyed && !isFinishing) {
              refreshHomeRecents()
              onDone(removed)
            }
          }
        },
        onQueryCacheBytes = { onResult ->
          val dir = cacheDir
          ReaderView.ioExecutor.execute {
            val bytes = runCatching { CacheStorageHelper.computeCoverAndTempBytes(dir) }.getOrDefault(0L)
            mainHandler.post {
              if (!isDestroyed && !isFinishing) onResult(bytes)
            }
          }
        },
        onClearCoverAndTempCache = { onDone ->
          PdfThumbnailCache.clearAllAsync(this) { freed ->
            if (!isDestroyed && !isFinishing) onDone(freed)
          }
        },
        onQueryDbStats = { onResult ->
          database.getLibraryStatsAsync { stats ->
            if (!isDestroyed && !isFinishing) onResult(stats)
          }
        },
        onClearHistory = { includeStarred, onDone ->
          database.clearHistoryAsync(includeStarred) { removed ->
            if (!isDestroyed && !isFinishing) {
              refreshHomeRecents()
              onDone(removed)
            }
          }
        },
        onGetActivePdfCacheBytes = {
          readerView?.activePdfCacheBytes() ?: 0
        },
        onOpenDeviceDocument = { doc ->
          launchedFromExternalApp = false
          val parsed = runCatching { Uri.parse(doc.uriKey) }.getOrNull()
          if (parsed != null) {
            openDocumentView(
              ActiveDocument(
                uri = parsed,
                uriKey = doc.uriKey,
                displayName = doc.displayName,
                extension = doc.extension,
                persistInHistory = true,
              ),
            )
          }
        },
        onToggleStarDeviceDocument = { doc, nextPinned ->
          database.setOrInsertPinnedAsync(
            uriKey = doc.uriKey,
            displayName = doc.displayName,
            extension = doc.extension,
            pinned = nextPinned,
            maxSavedFiles = settingsRepo.current.maxSavedFilesForDb,
          ) {
            refreshHomeRecents()
          }
        },
        onShareDeviceDocument = { doc ->
          shareUriDocument(doc.uriKey, doc.displayName, doc.extension)
        },
        onRequestStorageAccess = { requestFullStorageAccess() },
        onAddLinkedFolder = { launchFolderTreePicker() },
        onRemoveLinkedFolder = { uriStr -> removeLinkedFolder(uriStr) },
        onRefreshDeviceDocuments = { userInitiated -> scanDeviceDocumentsAsync(userInitiated) },
        onNavStateChanged = { syncPredictiveBackRegistration() },
      ).also { v ->
        v.setSystemInsets(topInsetPx, bottomInsetPx, imeBottomPx, leftInsetPx, rightInsetPx)
        quickOpenView = v
        rootContainer.addView(v, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
      }
    }
    home.setSystemInsets(topInsetPx, bottomInsetPx, imeBottomPx, leftInsetPx, rightInsetPx)
    val fullNow = DeviceDocumentScanner.hasFullStoragePermission(this)
    lastKnownFullStorageAccess = fullNow
    home.setDeviceDocumentsState(cachedDeviceDocs, fullNow, scanning = false, markScanned = cachedDeviceDocs.isNotEmpty())
    refreshHomeRecents()
    // Defer background Files pre-scan 450ms past first paint so Home cold-start stays instant.
    mainHandler.removeCallbacks(deferredPreScanRunnable)
    if (cachedDeviceDocs.isEmpty() && (fullNow || settingsRepo.current.linkedFolderUris.isNotEmpty())) {
      mainHandler.postDelayed(deferredPreScanRunnable, 450L)
    }
  }

  private fun removeLinkedFolder(uriStr: String) {
    runCatching {
      contentResolver.releasePersistableUriPermission(Uri.parse(uriStr), Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    val updated = settingsRepo.update { prefs ->
      prefs.copy(linkedFolderUris = prefs.linkedFolderUris - uriStr)
    }
    quickOpenView?.applyPrefsAndTheme(updated, effectiveLibraryDark(), rebuildIfSettings = true)
    scanDeviceDocumentsAsync(userInitiated = false)
  }

  private fun requestFullStorageAccess() {
    if (DeviceDocumentScanner.hasFullStoragePermission(this)) {
      lastKnownFullStorageAccess = true
      scanDeviceDocumentsAsync(userInitiated = true)
      return
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
      val opened = runCatching {
        startActivity(
          Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
            data = Uri.parse("package:$packageName")
          },
        )
        true
      }.getOrDefault(false)
      if (!opened) {
        runCatching { startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) }
      }
    } else {
      requestPermissions(arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE), REQ_STORAGE_PERMISSION)
    }
  }

  private fun launchFolderTreePicker() {
    runCatching {
      val picker = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
        addFlags(
          Intent.FLAG_GRANT_READ_URI_PERMISSION or
            Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or
            Intent.FLAG_GRANT_PREFIX_URI_PERMISSION,
        )
      }
      @Suppress("DEPRECATION")
      startActivityForResult(picker, REQ_PICK_FOLDER_TREE)
    }
  }

  private fun scanDeviceDocumentsAsync(userInitiated: Boolean) {
    mainHandler.removeCallbacks(deferredPreScanRunnable)
    val fullNow = DeviceDocumentScanner.hasFullStoragePermission(this)
    lastKnownFullStorageAccess = fullNow
    val linked = settingsRepo.current.linkedFolderUris
    activeScanCancel?.set(true)
    val cancelToken = AtomicBoolean(false)
    activeScanCancel = cancelToken
    val myGen = deviceScanGen.incrementAndGet()
    quickOpenView?.setDeviceDocumentsState(cachedDeviceDocs, fullNow, scanning = true, markScanned = false)

    val appCtx = applicationContext
    ReaderView.ioExecutor.execute {
      val scanned = runCatching {
        DeviceDocumentScanner.scanAllDocuments(appCtx, linked, cancelToken)
      }.getOrDefault(emptyList())
      mainHandler.post {
        if (isDestroyed || isFinishing || deviceScanGen.get() != myGen) return@post
        cachedDeviceDocs = scanned
        quickOpenView?.setDeviceDocumentsState(scanned, fullNow, scanning = false, markScanned = true)
        if (userInitiated) {
          val msg = if (scanned.size == 1) "Found 1 document" else "Found ${scanned.size} documents"
          quickOpenView?.showNotice(msg)
        }
      }
    }
  }

  private fun refreshHomeRecents() {
    lastHomeRefreshMs = android.os.SystemClock.uptimeMillis()
    val myGen = recentsRefreshGen.incrementAndGet()
    val limit = settingsRepo.current.maxSavedFilesForDb
    val queryLimit = if (limit > 0) (limit + 50) else 200
    val appCtx = applicationContext
    database.listRecentDocumentsAsync(queryLimit) { list ->
      if (isDestroyed || isFinishing || recentsRefreshGen.get() != myGen) return@listRecentDocumentsAsync
      if (list.isEmpty()) {
        quickOpenView?.setRecentDocuments(emptyList())
        return@listRecentDocumentsAsync
      }
      ReaderView.ioExecutor.execute {
        val persistedReadUris = DocumentAccessHelper.getPersistedReadUris(appCtx)
        val (accessible, staleKeys) = DocumentAccessHelper.partitionAccessible(list, persistedReadUris) { uriKey ->
          DocumentAccessHelper.probeUriReadable(appCtx, uriKey)
        }
        if (staleKeys.isNotEmpty()) {
          database.deleteStatesBatchAsync(staleKeys)
        }
        mainHandler.post {
          if (!isDestroyed && !isFinishing && recentsRefreshGen.get() == myGen) {
            quickOpenView?.setRecentDocuments(accessible)
          }
        }
      }
    }
  }

  private fun openDocumentView(doc: ActiveDocument) {
    mainHandler.removeCallbacks(deferredPreScanRunnable)
    if (activeDoc?.uriKey == doc.uriKey && readerView?.hasActiveDocument() == true) return
    flushClosingReader()
    removeResolvingSpinner()
    readerView?.let {
      it.release()
      rootContainer.removeView(it)
      readerView = null
    }
    quickOpenView?.dismissTransientUi()
    quickOpenView?.visibility = View.GONE
    activeDoc = doc
    syncPredictiveBackRegistration()

    val currentPrefs = settingsRepo.current
    val nightNow = isSystemNightMode()
    val initialDefaultMode = currentPrefs.resolveInitialReadingMode(nightNow)
    readerSystemBarsDark = initialDefaultMode == ReadingMode.DARK
    applySystemBarContrast(readerSystemBarsDark)

    val viewer = ReaderView(
      context = this,
      uri = doc.uri,
      uriKey = doc.uriKey,
      displayName = doc.displayName,
      extension = doc.extension,
      prefs = currentPrefs,
      isSystemNight = nightNow,
      database = database,
      persistInHistory = doc.persistInHistory,
      onSystemBarDarkChanged = { barsDark ->
        readerSystemBarsDark = barsDark
        applySystemBarContrast(barsDark)
      },
      onRemoveFromRecents = {
        val keyToRemove = doc.uriKey
        closeReaderAndShowHome()
        database.deleteStateAsync(keyToRemove) { refreshHomeRecents() }
      },
      onFileUnavailable = if (!launchedFromExternalApp && doc.persistInHistory) {
        {
          val keyToRemove = doc.uriKey
          if (cachedDeviceDocs.any { it.uriKey == keyToRemove }) {
            cachedDeviceDocs = cachedDeviceDocs.filterNot { it.uriKey == keyToRemove }
            quickOpenView?.setDeviceDocumentsState(
              cachedDeviceDocs,
              DeviceDocumentScanner.hasFullStoragePermission(this),
              scanning = false,
              markScanned = false,
            )
          }
          closeReaderAndShowHome()
          database.deleteStateAsync(keyToRemove) {
            if (!isDestroyed && !isFinishing) {
              refreshHomeRecents()
              quickOpenView?.showNotice("File is no longer available")
            }
          }
        }
      } else {
        null
      },
      onErrorShown = { syncKeepScreenAwake() },
      onBack = { closeReaderAndShowHome() },
    )
    viewer.setSystemInsets(topInsetPx, bottomInsetPx, imeBottomPx, leftInsetPx, rightInsetPx)
    viewer.alpha = 0f
    readerView = viewer
    syncKeepScreenAwake()
    rootContainer.addView(viewer, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
    viewer.animate().alpha(1f).setDuration(65L).start()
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
      syncKeepScreenAwake()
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

  private fun shareSavedDocument(item: SavedDocumentState) {
    shareUriDocument(item.uriKey, item.displayName, item.extension)
  }

  private fun shareUriDocument(uriKey: String, displayName: String, extension: String) {
    runCatching {
      val parsed = Uri.parse(uriKey)
      val shareUri = LocalDocumentProvider.resolveShareableUri(this, parsed) ?: return
      val mime = OoxmlHelper.mimeTypeForExtension(extension)
      val sendIntent = Intent(Intent.ACTION_SEND).apply {
        type = mime
        putExtra(Intent.EXTRA_STREAM, shareUri)
        putExtra(Intent.EXTRA_SUBJECT, displayName)
        clipData = ClipData.newUri(contentResolver, displayName, shareUri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
      }
      val chooser = Intent.createChooser(sendIntent, "Share $displayName").apply {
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
        // Filter out photos, videos, and audio in Android's system picker while keeping all documents selectable.
        putExtra(Intent.EXTRA_MIME_TYPES, PICKER_MIME_TYPES)
      }
      @Suppress("DEPRECATION")
      startActivityForResult(picker, REQ_PICK_DOCUMENT)
    }
  }

  private fun openExternallyWithChooser(uri: Uri, displayName: String, extension: String, mimeType: String?) {
    runCatching {
      val targetUri = if (uri.scheme.equals("content", ignoreCase = true)) {
        uri
      } else {
        LocalDocumentProvider.resolveShareableUri(this, uri) ?: return
      }
      val resolvedMime = DocumentAccessHelper.guessExternalMimeType(extension, mimeType)
      val viewIntent = Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(targetUri, resolvedMime)
        clipData = ClipData.newUri(contentResolver, displayName, targetUri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
      }
      val chooser = Intent.createChooser(viewIntent, "Open $displayName with").apply {
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
      }
      startActivity(chooser)
    }
  }

  private fun launchResolveIncoming(uri: Uri, fromExternal: Boolean = false) {
    val myGen = resolveGen.incrementAndGet()
    resolvingIncoming = true
    syncPredictiveBackRegistration()
    showResolvingSpinner()

    ReaderView.ioExecutor.execute {
      val result = runCatching { resolveIncomingDocument(uri) }.getOrNull()

      mainHandler.post {
        if (isDestroyed || isFinishing || resolveGen.get() != myGen) return@post
        resolvingIncoming = false
        removeResolvingSpinner()
        when (result) {
          is IncomingResolveResult.Supported -> {
            launchedFromExternalApp = fromExternal
            openDocumentView(result.doc)
          }
          is IncomingResolveResult.Unsupported -> {
            // Ensure Home is visible before presenting the sheet (never call finish() on external unsupported files).
            if (activeDoc != null || quickOpenView == null || quickOpenView?.visibility != View.VISIBLE) {
              launchedFromExternalApp = false
              showHomeScreen()
            }
            val canOpenOut = result.uri.scheme.equals("content", ignoreCase = true)
            quickOpenView?.showUnsupportedFileSheet(
              displayName = result.displayName,
              extension = result.extension,
              mimeType = result.mimeType,
              sizeBytes = result.sizeBytes,
              onOpenWithOtherApp = if (canOpenOut) {
                { openExternallyWithChooser(result.uri, result.displayName, result.extension, result.mimeType) }
              } else {
                null
              },
            )
          }
          null -> {
            if (activeDoc == null) {
              showHomeScreen()
            } else {
              syncPredictiveBackRegistration()
            }
          }
        }
      }
    }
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

  private fun resolveIncomingDocument(uri: Uri): IncomingResolveResult {
    val (queriedName, queriedSize) = queryDisplayNameAndSize(uri)
    val fallbackSegment =
      uri.lastPathSegment
        ?.let { runCatching { Uri.decode(it) }.getOrDefault(it) }
        ?.substringAfterLast('/')
        ?.substringAfterLast(':')
    val rawName =
      queriedName?.takeIf { it.isNotBlank() }
        ?: fallbackSegment?.takeIf { it.isNotBlank() }
        ?: "Document"

    val rawExt = DocumentAccessHelper.extractFileExtension(rawName)
    val rawMime = runCatching { contentResolver.getType(uri) }.getOrNull()?.lowercase(Locale.ROOT)
    val mimeExt = mimeTypeToExtension(rawMime)
    val isExplicitMediaMime = rawMime != null && (
      rawMime.startsWith("image/") ||
        rawMime.startsWith("video/") ||
        rawMime.startsWith("audio/") ||
        rawMime == "application/vnd.android.package-archive"
      )

    val sniffed =
      if (rawExt !in KNOWN_EXTENSIONS || rawExt in AMBIGUOUS_EXTENSIONS) {
        sniffExtensionFromHeader(uri)
      } else {
        null
      }

    // Prefer magic-byte detection when a file is misnamed (e.g., OOXML .docx or PDF saved as .doc/.txt),
    // while strictly rejecting unsupported media/binary files (MP4, PNG, JPEG, ZIP, APK, etc.).
    val resolvedExt: String? =
      when {
        sniffed == "ole2" && mimeExt in setOf("ppsx", "ppsm", "pptx", "potx", "pptm", "docx", "xlsx", "xlsm") -> mimeExt
        sniffed == "ole2" && rawExt == "pps" -> "pps"
        sniffed == "ole2" && (rawExt == "ppt" || mimeExt == "ppt") -> "ppt"
        sniffed == "ole2" && (rawExt == "xls" || mimeExt == "xls") -> "xls"
        sniffed == "ole2" -> "doc"
        sniffed != null && sniffed in KNOWN_EXTENSIONS -> sniffed
        sniffed == SNIFF_BINARY_UNSUPPORTED && (rawExt !in KNOWN_EXTENSIONS || rawExt == "txt") -> null
        rawExt in KNOWN_EXTENSIONS -> rawExt
        mimeExt != null && sniffed != SNIFF_BINARY_UNSUPPORTED -> mimeExt
        rawExt.isEmpty() && !isExplicitMediaMime && sniffed == SNIFF_PLAIN_TEXT -> "txt"
        else -> null
      }

    if (resolvedExt == null || !DocumentAccessHelper.isSupportedExtension(resolvedExt)) {
      val shownExt = rawExt.ifEmpty { DocumentAccessHelper.friendlyExtensionFromMime(rawMime) }
      return IncomingResolveResult.Unsupported(
        uri = uri,
        displayName = rawName,
        extension = shownExt,
        mimeType = rawMime,
        sizeBytes = queriedSize,
      )
    }

    val canPersist = DocumentAccessHelper.tryPersistReadAccess(applicationContext, uri)
    val displayName =
      if (rawExt.isNotEmpty()) rawName else "${rawName.trimEnd('.')}.$resolvedExt"

    return IncomingResolveResult.Supported(
      ActiveDocument(
        uri = uri,
        uriKey = uri.toString(),
        displayName = displayName,
        extension = resolvedExt,
        persistInHistory = canPersist,
      ),
    )
  }

  /** Detects PDF, DOCX, PPTX, ODP, XLSX, RTF, legacy OLE2 Office, or plain text vs unsupported binary. */
  private fun sniffExtensionFromHeader(uri: Uri): String? =
    runCatching {
      val input = if (uri.scheme.equals("file", ignoreCase = true)) {
        val p = uri.path ?: return@runCatching null
        val f = java.io.File(p)
        if (f.exists() && f.canRead()) f.inputStream() else null
      } else {
        contentResolver.openInputStream(uri)
      }
      input?.use { raw ->
        val stream = BufferedInputStream(raw, 8192)
        stream.mark(528)
        val sample = ByteArray(512)
        var read = 0
        while (read < sample.size) {
          val n = stream.read(sample, read, sample.size - read)
          if (n < 0) break
          if (n == 0) continue
          read += n
        }
        if (read == 0) return@use SNIFF_PLAIN_TEXT
        if (read >= 4 && sample[0] == '%'.code.toByte() && sample[1] == 'P'.code.toByte() &&
          sample[2] == 'D'.code.toByte() && sample[3] == 'F'.code.toByte()
        ) {
          return@use "pdf"
        }
        if (read >= 5 && String(sample, 0, 5, Charsets.US_ASCII).equals("{\\rtf", ignoreCase = true)) {
          return@use "rtf"
        }
        if (read >= 4 && sample[0] == 0x50.toByte() && sample[1] == 0x4B.toByte() &&
          sample[2] == 0x03.toByte() && sample[3] == 0x04.toByte()
        ) {
          stream.reset()
          val ooxmlExt = ZipInputStream(stream).use { zis ->
            var inspected = 0
            var found: String? = null
            var sawPptPart = false
            var hasOdfContent = false
            var hasOdfStyles = false
            var sawNonPresentationOdfMime = false
            while (inspected < 512 && found == null) {
              val name = zis.nextEntry?.name ?: break
              inspected++
              when {
                name.equals("mimetype", ignoreCase = true) -> {
                  val mt = readZipEntryPrefix(zis, 256, Charsets.US_ASCII).trim().lowercase(Locale.ROOT)
                  if (mt.contains("opendocument.presentation")) {
                    found = "odp"
                  } else if (mt.contains("opendocument.")) {
                    sawNonPresentationOdfMime = true
                  }
                }
                name.equals("[Content_Types].xml", ignoreCase = true) -> {
                  val ct = readZipEntryPrefix(zis, 32 * 1024, Charsets.UTF_8).lowercase(Locale.ROOT)
                  when {
                    ct.contains("presentationml.slideshow.macroenabled.main") -> found = "ppsm"
                    ct.contains("presentationml.slideshow.main") -> found = "ppsx"
                    ct.contains("presentationml.presentation.main") -> found = "pptx"
                    ct.contains("wordprocessingml.document.main") -> found = "docx"
                    ct.contains("spreadsheetml.sheet.main") -> found = "xlsx"
                  }
                }
                name.startsWith("word/", ignoreCase = true) -> found = "docx"
                name.startsWith("ppt/", ignoreCase = true) -> sawPptPart = true
                name.startsWith("xl/", ignoreCase = true) -> found = "xlsx"
                name.equals("content.xml", ignoreCase = true) -> hasOdfContent = true
                name.equals("styles.xml", ignoreCase = true) -> hasOdfStyles = true
              }
            }
            found ?: when {
              sawPptPart -> "pptx"
              hasOdfContent && hasOdfStyles && !sawNonPresentationOdfMime -> "odp"
              else -> null
            }
          }
          return@use ooxmlExt ?: SNIFF_BINARY_UNSUPPORTED
        }
        if (read >= 8 &&
          sample[0] == 0xD0.toByte() && sample[1] == 0xCF.toByte() &&
          sample[2] == 0x11.toByte() && sample[3] == 0xE0.toByte()
        ) {
          return@use "ole2"
        }
        if (DocumentAccessHelper.isLikelyPlainTextBytes(sample, read)) {
          SNIFF_PLAIN_TEXT
        } else {
          SNIFF_BINARY_UNSUPPORTED
        }
      }
    }.getOrNull()

  private fun readZipEntryPrefix(zis: ZipInputStream, maxBytes: Int, charset: java.nio.charset.Charset): String {
    val buf = ByteArray(maxBytes)
    var total = 0
    while (total < buf.size) {
      val n = zis.read(buf, total, buf.size - total)
      if (n < 0) break
      if (n == 0) continue
      total += n
    }
    return if (total > 0) String(buf, 0, total, charset) else ""
  }

  private fun queryDisplayNameAndSize(uri: Uri): Pair<String?, Long> {
    if (uri.scheme.equals("file", ignoreCase = true)) {
      val p = uri.path ?: return null to -1L
      val f = java.io.File(p)
      val sz = if (f.isFile) f.length() else -1L
      return p.substringAfterLast('/') to sz
    }
    return runCatching {
      contentResolver.query(
        uri,
        arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
        null,
        null,
        null,
      )?.use { c ->
        if (!c.moveToFirst()) return@use null to -1L
        val nameCol = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
        val sizeCol = c.getColumnIndex(OpenableColumns.SIZE)
        val name = if (nameCol >= 0 && !c.isNull(nameCol)) c.getString(nameCol) else null
        val size = if (sizeCol >= 0 && !c.isNull(sizeCol)) c.getLong(sizeCol) else -1L
        name to size
      } ?: (null to -1L)
    }.getOrDefault(null to -1L)
  }

  private fun cleanupStaleCacheFiles() {
    val cutoff = System.currentTimeMillis() - 12L * 60L * 60L * 1000L
    cacheDir.listFiles()?.forEach { file ->
      if ((file.name.startsWith("rh_pdf_") || file.name.startsWith("rh_doc_") || file.name.startsWith("rh_dec_")) && file.lastModified() < cutoff) {
        runCatching { file.delete() }
      }
    }
  }

  private companion object {
    const val REQ_PICK_DOCUMENT = 1001
    const val REQ_PICK_FOLDER_TREE = 1002
    const val REQ_STORAGE_PERMISSION = 1003
    const val STATE_ACTIVE_URI = "rh_active_uri"
    const val STATE_ACTIVE_NAME = "rh_active_name"
    const val STATE_ACTIVE_EXT = "rh_active_ext"
    const val STATE_ACTIVE_PERSIST = "rh_active_persist"
    const val STATE_INTENT_CONSUMED = "rh_intent_consumed"
    const val STATE_EXTERNAL_LAUNCH = "rh_external_launch"

    const val SNIFF_PLAIN_TEXT = "__plain_text__"
    const val SNIFF_BINARY_UNSUPPORTED = "__binary_unsupported__"
    val KNOWN_EXTENSIONS = DocumentAccessHelper.SUPPORTED_EXTENSIONS
    val PICKER_MIME_TYPES = arrayOf(
      "application/pdf",
      "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
      "application/msword",
      "application/rtf",
      "text/rtf",
      "application/vnd.openxmlformats-officedocument.presentationml.presentation",
      "application/vnd.openxmlformats-officedocument.presentationml.slideshow",
      "application/vnd.openxmlformats-officedocument.presentationml.template",
      "application/vnd.ms-powerpoint.presentation.macroenabled.12",
      "application/vnd.ms-powerpoint.slideshow.macroenabled.12",
      "application/vnd.ms-powerpoint.slideshow",
      "application/mspowerpoint",
      "application/vnd.ms-powerpoint",
      "application/vnd.oasis.opendocument.presentation",
      "application/x-vnd.oasis.opendocument.presentation",
      "application/vnd.oasis.opendocument.presentation-template",
      "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
      "application/vnd.ms-excel.sheet.macroenabled.12",
      "application/vnd.ms-excel",
      "text/plain",
      "text/markdown",
      "text/csv",
      "text/tab-separated-values",
      "text/*",
      "application/octet-stream",
    )
    val AMBIGUOUS_EXTENSIONS = setOf("doc", "ppt", "pps", "xls", "txt")

    fun mimeTypeToExtension(mime: String?): String? =
      when (mime?.lowercase(Locale.ROOT)) {
        "application/pdf" -> "pdf"
        "application/vnd.openxmlformats-officedocument.wordprocessingml.document" -> "docx"
        "application/vnd.openxmlformats-officedocument.presentationml.presentation" -> "pptx"
        "application/vnd.openxmlformats-officedocument.presentationml.slideshow",
        "application/vnd.ms-powerpoint.slideshow" -> "ppsx"
        "application/vnd.openxmlformats-officedocument.presentationml.template" -> "potx"
        "application/vnd.ms-powerpoint.presentation.macroenabled.12" -> "pptm"
        "application/vnd.ms-powerpoint.slideshow.macroenabled.12" -> "ppsm"
        "application/mspowerpoint" -> "ppt"
        "application/vnd.oasis.opendocument.presentation",
        "application/x-vnd.oasis.opendocument.presentation" -> "odp"
        "application/vnd.oasis.opendocument.presentation-template" -> "otp"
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
