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
          val snapshot = SavedDocumentState(
            uriKey = doc.uriKey,
            displayName = doc.displayName,
            extension = doc.extension,
            pageIndex = 0,
            totalPages = 0,
            scrollY = 0,
            zoom = 1f,
            darkMode = false,
            singlePageMode = false,
            lastOpenedMs = System.currentTimeMillis(),
            pinned = nextPinned,
          )
          database.enqueueUpsertBatch(listOf(snapshot), settingsRepo.current.maxSavedFilesForDb) {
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
        v.setSystemInsets(topInsetPx, bottomInsetPx, imeBottomPx)
        quickOpenView = v
        rootContainer.addView(v, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
      }
    }
    home.setSystemInsets(topInsetPx, bottomInsetPx, imeBottomPx)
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
    viewer.setSystemInsets(topInsetPx, bottomInsetPx, imeBottomPx)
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
      }
      @Suppress("DEPRECATION")
      startActivityForResult(picker, REQ_PICK_DOCUMENT)
    }
  }

  private fun launchResolveIncoming(uri: Uri, fromExternal: Boolean = false) {
    val myGen = resolveGen.incrementAndGet()
    resolvingIncoming = true
    syncPredictiveBackRegistration()
    showResolvingSpinner()

    ReaderView.ioExecutor.execute {
      val canPersist = DocumentAccessHelper.tryPersistReadAccess(applicationContext, uri)
      val resolved = runCatching { resolveDocument(uri, persistInHistory = canPersist) }.getOrNull()

      mainHandler.post {
        if (isDestroyed || isFinishing || resolveGen.get() != myGen) return@post
        resolvingIncoming = false
        removeResolvingSpinner()
        if (resolved != null) {
          launchedFromExternalApp = fromExternal
          openDocumentView(resolved)
        } else if (activeDoc == null) {
          showHomeScreen()
        } else {
          syncPredictiveBackRegistration()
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

  private fun resolveDocument(uri: Uri, persistInHistory: Boolean): ActiveDocument {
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

    val rawExt = rawName.substringAfterLast('.', "").lowercase(Locale.ROOT)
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
        sniffed == "ole2" && (rawExt == "ppt" || rawExt == "pps" || mimeExt == "ppt") -> "ppt"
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
      persistInHistory = persistInHistory,
    )
  }

  /** Detects PDF, DOCX, PPTX, XLSX, RTF, or legacy OLE2 Office when URIs lack MIME/extension or are misnamed. */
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
          val ooxmlExt = ZipInputStream(stream).use { zis ->
            var inspected = 0
            var found: String? = null
            var hasOdfContent = false
            var hasOdfStyles = false
            var sawNonPresentationOdfMime = false
            while (inspected < 128 && found == null) {
              val name = zis.nextEntry?.name ?: break
              inspected++
              when {
                name.equals("mimetype", ignoreCase = true) -> {
                  val mimeBytes = ByteArray(128)
                  val n = zis.read(mimeBytes)
                  if (n > 0) {
                    val mt = String(mimeBytes, 0, n, Charsets.US_ASCII).trim().lowercase(Locale.ROOT)
                    if (mt.contains("opendocument.presentation")) {
                      found = "odp"
                    } else if (mt.contains("opendocument.")) {
                      sawNonPresentationOdfMime = true
                    }
                  }
                }
                name.startsWith("word/", ignoreCase = true) -> found = "docx"
                name.startsWith("ppt/", ignoreCase = true) -> found = "pptx"
                name.startsWith("xl/", ignoreCase = true) -> found = "xlsx"
                name.equals("content.xml", ignoreCase = true) -> hasOdfContent = true
                name.equals("styles.xml", ignoreCase = true) -> hasOdfStyles = true
              }
            }
            found ?: if (hasOdfContent && hasOdfStyles && !sawNonPresentationOdfMime) "odp" else null
          }
          if (ooxmlExt != null) return@use ooxmlExt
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
    if (uri.scheme.equals("file", ignoreCase = true)) return uri.path?.substringAfterLast('/')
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
    const val REQ_PICK_FOLDER_TREE = 1002
    const val REQ_STORAGE_PERMISSION = 1003
    const val STATE_ACTIVE_URI = "rh_active_uri"
    const val STATE_ACTIVE_NAME = "rh_active_name"
    const val STATE_ACTIVE_EXT = "rh_active_ext"
    const val STATE_ACTIVE_PERSIST = "rh_active_persist"
    const val STATE_INTENT_CONSUMED = "rh_intent_consumed"
    const val STATE_EXTERNAL_LAUNCH = "rh_external_launch"

    val KNOWN_EXTENSIONS =
      setOf("pdf", "docx", "pptx", "ppsx", "potx", "pptm", "odp", "otp", "xlsx", "xlsm", "xls", "doc", "ppt", "pps", "md", "markdown", "txt", "log", "csv", "tsv", "rtf")
    val AMBIGUOUS_EXTENSIONS = setOf("doc", "ppt", "pps", "xls", "txt")

    fun mimeTypeToExtension(mime: String?): String? =
      when (mime?.lowercase(Locale.ROOT)) {
        "application/pdf" -> "pdf"
        "application/vnd.openxmlformats-officedocument.wordprocessingml.document" -> "docx"
        "application/vnd.openxmlformats-officedocument.presentationml.presentation" -> "pptx"
        "application/vnd.openxmlformats-officedocument.presentationml.slideshow" -> "ppsx"
        "application/vnd.openxmlformats-officedocument.presentationml.template" -> "potx"
        "application/vnd.ms-powerpoint.presentation.macroenabled.12",
        "application/vnd.ms-powerpoint.slideshow.macroenabled.12" -> "pptm"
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
