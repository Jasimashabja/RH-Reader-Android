package com.rhreader.app.ui

import android.content.Context
import android.graphics.Color
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.util.TypedValue
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ScrollView
import android.widget.TextView
import com.rhreader.app.R
import com.rhreader.app.ReadingMode
import com.rhreader.app.data.AppBuildInfo
import com.rhreader.app.data.CacheStorageHelper
import com.rhreader.app.data.DocumentAccessHelper
import com.rhreader.app.data.DeviceDocument
import com.rhreader.app.data.DeviceDocumentScanner
import com.rhreader.app.data.DeviceSortOrder
import com.rhreader.app.data.LibraryDbStats
import com.rhreader.app.data.LibraryTheme
import com.rhreader.app.data.PdfLayoutDefault
import com.rhreader.app.data.ReaderPrefs
import com.rhreader.app.data.SavedDocumentState
import com.rhreader.app.pdf.NativeDarkMode
import java.util.Calendar
import kotlin.math.roundToInt
import java.util.Locale

private enum class HomeTab { RECENTS, STARRED, FOLDERS, SETTINGS }

private enum class StatusFilter { ALL, READING, UNREAD }

private enum class SortOrder(val label: String) {
  RECENT("Recent"),
  TITLE("Title"),
  PROGRESS("Progress"),
}

private data class PaperHomePalette(
  val bgCanvas: Int,
  val cardSurface: Int,
  val cardBorder: Int,
  val divider: Int,
  val chipInactiveBg: Int,
  val chipInactiveBorder: Int,
  val chipInactiveText: Int,
  val garnetAccent: Int,
  val textPrimary: Int,
  val textSecondary: Int,
  val textMuted: Int,
  val iconTint: Int,
  val ripple: Int,
  val progressTrack: Int,
  val dockSurface: Int,
  val dockTopBorder: Int,
  val dockInactive: Int,
  val dockActiveBg: Int,
)

private val LightPaperPalette = PaperHomePalette(
  bgCanvas = 0xFFF5F2ED.toInt(),
  cardSurface = 0xFFFFFFFF.toInt(),
  cardBorder = 0xFFE6E1D9.toInt(),
  divider = 0xFFEDE9E2.toInt(),
  chipInactiveBg = 0xFFFFFFFF.toInt(),
  chipInactiveBorder = 0xFFE2DCD3.toInt(),
  chipInactiveText = 0xFF4A433D.toInt(),
  garnetAccent = 0xFF6D1226.toInt(),
  textPrimary = 0xFF1A1816.toInt(),
  textSecondary = 0xFF5C5650.toInt(),
  textMuted = 0xFF837C75.toInt(),
  iconTint = 0xFF2B2724.toInt(),
  ripple = 0x146D1226,
  progressTrack = 0xFFEBE6DF.toInt(),
  dockSurface = 0xFFFAF8F5.toInt(),
  dockTopBorder = 0xFFE5E0D8.toInt(),
  dockInactive = 0xFF6E6760.toInt(),
  dockActiveBg = 0x146D1226,
)

private val DarkPaperPalette = PaperHomePalette(
  bgCanvas = 0xFF121110.toInt(),
  cardSurface = 0xFF1B1917.toInt(),
  cardBorder = 0xFF2B2825.toInt(),
  divider = 0xFF262320.toInt(),
  chipInactiveBg = 0xFF1E1C1A.toInt(),
  chipInactiveBorder = 0xFF2F2C28.toInt(),
  chipInactiveText = 0xFFD4CBC1.toInt(),
  garnetAccent = 0xFF9C203B.toInt(),
  textPrimary = 0xFFF4EFE8.toInt(),
  textSecondary = 0xFFB0A79D.toInt(),
  textMuted = 0xFF81786F.toInt(),
  iconTint = 0xFFE5DDD3.toInt(),
  ripple = 0x22F2E7D8,
  progressTrack = 0xFF2C2926.toInt(),
  dockSurface = 0xFF171513.toInt(),
  dockTopBorder = 0xFF292623.toInt(),
  dockInactive = 0xFF9C9389.toInt(),
  dockActiveBg = 0x299C203B,
)

internal class QuickOpenView(
  context: Context,
  initialDarkMode: Boolean,
  initialPrefs: ReaderPrefs,
  private val onPickDocument: () -> Unit,
  private val onOpenRecent: (SavedDocumentState) -> Unit,
  private val onTogglePinBatch: (uriKeys: List<String>, nextPinned: Boolean) -> Unit,
  private val onShareRecent: (SavedDocumentState) -> Unit,
  private val onDeleteBatch: (uriKeys: List<String>) -> Unit,
  private val onRestoreBatch: (items: List<SavedDocumentState>) -> Unit,
  private val onUpdatePrefs: (rebuildSettings: Boolean, (ReaderPrefs) -> ReaderPrefs) -> Unit,
  private val onTrimRecentLimit: (limit: Int, onDone: (Int) -> Unit) -> Unit,
  private val onQueryCacheBytes: (onResult: (Long) -> Unit) -> Unit,
  private val onClearCoverAndTempCache: (onDone: (Long) -> Unit) -> Unit,
  private val onQueryDbStats: (onResult: (LibraryDbStats) -> Unit) -> Unit,
  private val onClearHistory: (includeStarred: Boolean, onDone: (Int) -> Unit) -> Unit,
  private val onGetActivePdfCacheBytes: () -> Int,
  private val onOpenDeviceDocument: (DeviceDocument) -> Unit,
  private val onToggleStarDeviceDocument: (DeviceDocument, nextPinned: Boolean) -> Unit,
  private val onShareDeviceDocument: (DeviceDocument) -> Unit,
  private val onRequestStorageAccess: () -> Unit,
  private val onAddLinkedFolder: () -> Unit,
  private val onRemoveLinkedFolder: (String) -> Unit,
  private val onRefreshDeviceDocuments: (userInitiated: Boolean) -> Unit,
  private val onNavStateChanged: () -> Unit = {},
) : FrameLayout(context) {

  private val mainHandler = Handler(Looper.getMainLooper())

  private var darkTheme = initialDarkMode
  private var themeApplied = false
  private var prefs = initialPrefs
  private var cachedFootprintBytes: Long? = null
  private var cacheSizeGen = 0
  private var cacheSizeLabelView: TextView? = null
  private var settingsSheetOverlay: SettingsSheetOverlay? = null
  private var recents: List<SavedDocumentState> = emptyList()
  private var recentsByUriKey: Map<String, SavedDocumentState> = emptyMap()
  private var recentsByNameExt: Map<String, SavedDocumentState> = emptyMap()
  private var duplicateGroups: Map<String, List<SavedDocumentState>> = emptyMap()
  private var deviceDocs: List<DeviceDocument> = emptyList()
  private var hasFullStorageAccess = false
  private var isScanningDevice = false
  private var hasScannedDeviceOnce = false
  private var deviceCategoryFilter: FolderCategory? = null
  private var deviceFolderFilter: String? = null
  private var deviceSortOrder = DeviceSortOrder.NEWEST
  private var visibleDeviceLimit = 80
  private var activeTab = HomeTab.RECENTS
  private var statusFilter = StatusFilter.ALL
  private var formatFilter = "All"
  private var sortOrder = SortOrder.RECENT
  private var searchExpanded = false
  private var searchQuery = ""
  private var leftInsetPx = 0
  private var topInsetPx = 0
  private var rightInsetPx = 0
  private var bottomInsetPx = 0
  private var imeBottomPx = 0
  private var updatingSearchInternally = false
  private var lastListBuildMs = 0L
  private var hasAnimatedInitialList = false
  private var hasBuiltRecentsOnce = false
  private var pendingUndoItems: List<SavedDocumentState> = emptyList()
  private var toastShown = false

  private val hideToastRunnable = Runnable { setToastVisible(false) }
  private val searchRebuildRunnable = Runnable { if (isAttachedToWindow) rebuildView() }

  private val scrollView: ScrollView
  private val contentCol: LinearLayout
  private val logoImg: ImageView
  private val brandTitle: TextView
  private val refreshFilesBtn: FrameLayout
  private val refreshFilesIcon: VectorIconView
  private val searchToggleBtn: FrameLayout
  private val searchToggleIcon: VectorIconView
  private val searchBar: LinearLayout
  private val searchIcon: VectorIconView
  private val searchInput: EditText
  private val searchClearBtn: VectorIconView
  private val filterBar: LinearLayout
  private val tagRow: LinearLayout
  private val filterDropdownBtn: LinearLayout
  private val filterDropdownText: TextView
  private val filterDropdownChevron: VectorIconView
  private val bodyContainer: LinearLayout

  // Floating frosted-glass bottom dock + "+ Open" FAB + non-blocking toast
  private val bottomDock: LinearLayout
  private val dockTabViews = HashMap<HomeTab, DockTabHolder>(4)
  private val openFab: LinearLayout
  private val openFabIcon: VectorIconView
  private val openFabLabel: TextView
  private val toastPill: LinearLayout
  private val toastMessage: TextView
  private val toastActionBtn: TextView

  private data class DockTabHolder(
    val root: LinearLayout,
    val iconPill: FrameLayout,
    val icon: VectorIconView,
    val label: TextView,
  )

  init {
    scrollView = ScrollView(context).apply {
      isVerticalScrollBarEnabled = false
      clipToPadding = false
    }

    contentCol = LinearLayout(context).apply {
      orientation = LinearLayout.VERTICAL
      isFocusableInTouchMode = true
      descendantFocusability = ViewGroup.FOCUS_BEFORE_DESCENDANTS
    }

    // ==================== TOP BAR ====================
    val topBar = LinearLayout(context).apply {
      orientation = LinearLayout.HORIZONTAL
      gravity = Gravity.CENTER_VERTICAL
      setPadding(0, context.dp(4f), 0, context.dp(14f))
    }

    logoImg = ImageView(context).apply {
      setImageResource(R.drawable.rh_logo)
      scaleType = ImageView.ScaleType.CENTER_CROP
      contentDescription = "RH-Reader"
      clipRoundRect(context.dpF(10f))
    }
    topBar.addView(logoImg, LinearLayout.LayoutParams(context.dp(34f), context.dp(34f)))

    brandTitle = TextView(context).apply {
      text = "RH-Reader"
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 21f)
      typeface = TypefaceSansBold
      letterSpacing = -0.025f
    }
    topBar.addView(
      brandTitle,
      LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
        marginStart = context.dp(11f)
      },
    )

    refreshFilesIcon = VectorIconView(context, IconKind.REFRESH)
    refreshFilesBtn = FrameLayout(context).apply {
      isClickable = true
      contentDescription = "Rescan device files"
      visibility = GONE
      attachPressScale(0.92f)
      addView(refreshFilesIcon, LayoutParams(context.dp(19f), context.dp(19f), Gravity.CENTER))
      setOnClickListener {
        triggerHaptic(HapticFeedbackConstants.CLOCK_TICK)
        refreshFilesIcon.animate().cancel()
        refreshFilesIcon.rotation = 0f
        refreshFilesIcon.animate().rotation(360f).setDuration(420L).setInterpolator(SnappyOutInterpolator).start()
        onRefreshDeviceDocuments(true)
      }
    }
    topBar.addView(
      refreshFilesBtn,
      LinearLayout.LayoutParams(context.dp(40f), context.dp(40f)).apply {
        marginEnd = context.dp(2f)
      },
    )

    searchToggleIcon = VectorIconView(context, IconKind.SEARCH)
    searchToggleBtn = FrameLayout(context).apply {
      isClickable = true
      contentDescription = "Search documents"
      attachPressScale(0.92f)
      addView(searchToggleIcon, LayoutParams(context.dp(19.5f), context.dp(19.5f), Gravity.CENTER))
      setOnClickListener {
        triggerHaptic(HapticFeedbackConstants.CLOCK_TICK)
        if (activeTab == HomeTab.SETTINGS) {
          selectTab(HomeTab.RECENTS)
        }
        if (searchExpanded) collapseSearch() else expandSearch()
      }
    }
    topBar.addView(
      searchToggleBtn,
      LinearLayout.LayoutParams(context.dp(40f), context.dp(40f)),
    )
    contentCol.addView(topBar, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

    // ==================== COLLAPSIBLE SEARCH BAR ====================
    searchBar = LinearLayout(context).apply {
      orientation = LinearLayout.HORIZONTAL
      gravity = Gravity.CENTER_VERTICAL
      setPadding(context.dp(14f), context.dp(10f), context.dp(12f), context.dp(10f))
      visibility = GONE
    }
    searchIcon = VectorIconView(context, IconKind.SEARCH)
    searchBar.addView(searchIcon, LinearLayout.LayoutParams(context.dp(16f), context.dp(16f)))

    searchInput = EditText(context).apply {
      hint = "Search documents"
      background = null
      isSingleLine = true
      imeOptions = EditorInfo.IME_ACTION_SEARCH
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.8f)
      setOnEditorActionListener { _, actionId, _ ->
        if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE) {
          hideKeyboard()
          false
        } else {
          false
        }
      }
      setPadding(context.dp(10f), 0, context.dp(6f), 0)
      addTextChangedListener(object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
        override fun afterTextChanged(s: Editable?) {
          if (updatingSearchInternally) return
          searchQuery = s?.toString() ?: ""
          visibleDeviceLimit = 80
          mainHandler.removeCallbacks(searchRebuildRunnable)
          if (searchQuery.isEmpty()) {
            rebuildView()
          } else {
            mainHandler.postDelayed(searchRebuildRunnable, 120L)
          }
        }
      })
    }
    searchBar.addView(searchInput, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

    searchClearBtn = VectorIconView(context, IconKind.CLOSE)
    val searchClearWrap = FrameLayout(context).apply {
      isClickable = true
      contentDescription = "Clear search"
      addView(searchClearBtn, LayoutParams(context.dp(16f), context.dp(16f), Gravity.CENTER))
      setOnClickListener {
        triggerHaptic(HapticFeedbackConstants.CLOCK_TICK)
        if (searchQuery.isNotEmpty()) {
          clearSearchQuietly()
          rebuildView()
        } else {
          collapseSearch()
        }
      }
    }
    searchBar.addView(searchClearWrap, LinearLayout.LayoutParams(context.dp(32f), context.dp(32f)))
    contentCol.addView(
      searchBar,
      LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
        bottomMargin = context.dp(12f)
      },
    )

    // ==================== SINGLE-ROW FILTER & SORT BAR ====================
    filterBar = LinearLayout(context).apply {
      orientation = LinearLayout.HORIZONTAL
      gravity = Gravity.CENTER_VERTICAL
    }
    tagRow = LinearLayout(context).apply {
      orientation = LinearLayout.HORIZONTAL
      gravity = Gravity.CENTER_VERTICAL
    }
    val tagScroll = HorizontalScrollView(context).apply {
      isHorizontalScrollBarEnabled = false
      clipToPadding = false
      addView(tagRow, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
    }
    filterBar.addView(
      tagScroll,
      LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
        marginEnd = context.dp(8f)
      },
    )

    filterDropdownText = TextView(context).apply {
      text = "Sort"
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.2f)
      typeface = TypefaceMedium
    }
    filterDropdownChevron = VectorIconView(context, IconKind.CHEVRON_DOWN)
    filterDropdownBtn = LinearLayout(context).apply {
      orientation = LinearLayout.HORIZONTAL
      gravity = Gravity.CENTER_VERTICAL
      setPadding(context.dp(10f), context.dp(6.5f), context.dp(9f), context.dp(6.5f))
      isClickable = true
      attachPressScale(0.96f)
      addView(filterDropdownText)
      addView(
        filterDropdownChevron,
        LinearLayout.LayoutParams(context.dp(13f), context.dp(13f)).apply {
          marginStart = context.dp(4f)
        },
      )
      setOnClickListener { anchor ->
        triggerHaptic(HapticFeedbackConstants.CLOCK_TICK)
        showFilterMenu(anchor)
      }
    }
    filterBar.addView(filterDropdownBtn)
    contentCol.addView(
      filterBar,
      LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
        bottomMargin = context.dp(16f)
      },
    )

    // ==================== DYNAMIC BODY CONTAINER ====================
    bodyContainer = LinearLayout(context).apply {
      orientation = LinearLayout.VERTICAL
    }
    contentCol.addView(
      bodyContainer,
      LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT),
    )

    scrollView.addView(contentCol, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    addView(scrollView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

    // ==================== COMPACT SOLID "+ Open" ACTION BUTTON ====================
    openFabIcon = VectorIconView(context, IconKind.PLUS, Color.WHITE)
    openFabLabel = TextView(context).apply {
      text = "Open"
      setTextColor(Color.WHITE)
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.8f)
      typeface = TypefaceMediumBold
    }
    openFab = LinearLayout(context).apply {
      orientation = LinearLayout.HORIZONTAL
      gravity = Gravity.CENTER_VERTICAL
      setPadding(context.dp(16f), context.dp(12f), context.dp(19f), context.dp(12f))
      isClickable = true
      attachPressScale(0.96f)
      addView(openFabIcon, LinearLayout.LayoutParams(context.dp(17f), context.dp(17f)))
      addView(
        openFabLabel,
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
          marginStart = context.dp(7f)
        },
      )
      setOnClickListener {
        triggerHaptic(HapticFeedbackConstants.CLOCK_TICK)
        hideKeyboard()
        onPickDocument()
      }
    }
    addView(
      openFab,
      LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.END).apply {
        marginEnd = context.dp(18f)
        bottomMargin = context.dp(78f)
      },
    )

    // ==================== FLUSH NATIVE BOTTOM NAVIGATION BAR ====================
    bottomDock = LinearLayout(context).apply {
      orientation = LinearLayout.HORIZONTAL
      gravity = Gravity.CENTER_VERTICAL
      setPadding(context.dp(8f), context.dp(6f), context.dp(8f), context.dp(8f))
      isClickable = true
    }
    val dockSpecs = listOf(
      Triple(HomeTab.RECENTS, IconKind.CLOCK_FILLED, "Recents"),
      Triple(HomeTab.STARRED, IconKind.STAR, "Starred"),
      Triple(HomeTab.FOLDERS, IconKind.FOLDER_OPEN, "Files"),
      Triple(HomeTab.SETTINGS, IconKind.SETTINGS, "Settings"),
    )
    for ((tab, iconKind, title) in dockSpecs) {
      val holder = createDockTab(tab, iconKind, title)
      dockTabViews[tab] = holder
      bottomDock.addView(holder.root, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
    }
    addView(
      bottomDock,
      LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL),
    )

    // ==================== NON-BLOCKING GLASS UNDO / FEEDBACK TOAST ====================
    toastMessage = TextView(context).apply {
      setTextColor(0xFFFFFDF9.toInt())
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
      typeface = TypefaceMedium
      maxLines = 2
      ellipsize = TextUtils.TruncateAt.END
    }
    toastActionBtn = TextView(context).apply {
      text = "Undo"
      setTextColor(0xFFF6DEC8.toInt())
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
      typeface = TypefaceMediumBold
      setPadding(context.dp(12f), context.dp(2f), context.dp(2f), context.dp(2f))
      isClickable = true
      visibility = GONE
      setOnClickListener {
        val items = pendingUndoItems
        if (items.isEmpty()) return@setOnClickListener
        pendingUndoItems = emptyList()
        setToastVisible(false)
        onRestoreBatch(items)
      }
    }
    toastPill = LinearLayout(context).apply {
      orientation = LinearLayout.HORIZONTAL
      gravity = Gravity.CENTER_VERTICAL
      setPadding(context.dp(16f), context.dp(10f), context.dp(16f), context.dp(10f))
      addView(toastMessage)
      addView(toastActionBtn)
      alpha = 0f
      visibility = GONE
    }
    addView(
      toastPill,
      LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.START).apply {
        marginStart = context.dp(18f)
        marginEnd = context.dp(116f)
        bottomMargin = context.dp(88f)
      },
    )

    updateChromeSpacing()
    updateTopHeaderForTab()
    applyTheme(initialDarkMode)
  }

  private fun createDockTab(tab: HomeTab, initialIcon: IconKind, title: String): DockTabHolder {
    val iconPill = FrameLayout(context)
    val iconView = VectorIconView(context, initialIcon)
    iconPill.addView(iconView, LayoutParams(context.dp(20f), context.dp(20f), Gravity.CENTER))

    val lbl = TextView(context).apply {
      text = title
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
      typeface = TypefaceMedium
    }

    val col = LinearLayout(context).apply {
      orientation = LinearLayout.VERTICAL
      gravity = Gravity.CENTER
      isClickable = true
      setPadding(context.dp(4f), context.dp(4f), context.dp(4f), context.dp(4f))
      addView(iconPill, LinearLayout.LayoutParams(context.dp(48f), context.dp(28f)))
      addView(
        lbl,
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
          topMargin = context.dp(2f)
        },
      )
      setOnClickListener {
        triggerHaptic(HapticFeedbackConstants.CLOCK_TICK)
        selectTab(tab)
      }
    }
    return DockTabHolder(col, iconPill, iconView, lbl)
  }

  private fun ensureSettingsSheet(): SettingsSheetOverlay {
    settingsSheetOverlay?.let { return it }
    val overlay = SettingsSheetOverlay(context) {
      onNavStateChanged()
    }
    overlay.setInsets(maxOf(bottomInsetPx, imeBottomPx), leftInsetPx, rightInsetPx, topInsetPx)
    addView(overlay, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    settingsSheetOverlay = overlay
    return overlay
  }

  private fun updateTopHeaderForTab() {
    val isSettings = activeTab == HomeTab.SETTINGS
    val isFiles = activeTab == HomeTab.FOLDERS
    logoImg.visibility = if (isSettings || isFiles) GONE else VISIBLE
    val canSearch = when (activeTab) {
      HomeTab.SETTINGS -> false
      HomeTab.FOLDERS -> deviceDocs.isNotEmpty()
      else -> recents.isNotEmpty()
    }
    searchToggleBtn.visibility = if (canSearch) VISIBLE else GONE
    refreshFilesBtn.visibility = if (isFiles && (hasFullStorageAccess || prefs.linkedFolderUris.isNotEmpty())) VISIBLE else GONE
    brandTitle.text = when (activeTab) {
      HomeTab.SETTINGS -> "Settings"
      HomeTab.FOLDERS -> "Files"
      else -> "RH-Reader"
    }
    searchInput.hint = if (isFiles) "Search all device files" else "Search documents"
    (brandTitle.layoutParams as? LinearLayout.LayoutParams)?.let { lp ->
      val targetStart = if (isSettings || isFiles) 0 else context.dp(11f)
      if (lp.marginStart != targetStart) {
        lp.marginStart = targetStart
        brandTitle.layoutParams = lp
      }
    }
  }

  fun refreshSettingsCacheIfVisible() {
    if (activeTab == HomeTab.SETTINGS && isAttachedToWindow) {
      refreshCacheFootprintAsync()
    }
  }

  private fun refreshCacheFootprintAsync() {
    val myGen = ++cacheSizeGen
    onQueryCacheBytes { bytes ->
      if (cacheSizeGen != myGen || !isAttachedToWindow) return@onQueryCacheBytes
      cachedFootprintBytes = bytes
      cacheSizeLabelView?.text = CacheStorageHelper.formatByteSize(bytes)
    }
  }

  fun setDeviceDocumentsState(
    docs: List<DeviceDocument>,
    fullAccess: Boolean,
    scanning: Boolean,
    markScanned: Boolean = !scanning,
  ) {
    val accessChanged = hasFullStorageAccess != fullAccess
    val scanningChanged = isScanningDevice != scanning
    val docsChanged = deviceDocs != docs
    if (markScanned) hasScannedDeviceOnce = true
    if (!accessChanged && !scanningChanged && !docsChanged) return
    deviceDocs = docs
    hasFullStorageAccess = fullAccess
    isScanningDevice = scanning
    val activeFolder = deviceFolderFilter
    if (activeFolder != null && docs.none { it.folderName.equals(activeFolder, ignoreCase = true) }) {
      deviceFolderFilter = null
    }
    updateTopHeaderForTab()
    if (activeTab == HomeTab.FOLDERS || (activeTab == HomeTab.SETTINGS && accessChanged)) {
      rebuildView()
    }
  }

  private fun selectTab(tab: HomeTab) {
    if (activeTab == tab) return
    activeTab = tab
    if (tab == HomeTab.SETTINGS || searchExpanded) {
      hideKeyboard()
      if (searchExpanded) collapseSearchQuietly()
    }
    visibleDeviceLimit = 80
    updateTopHeaderForTab()
    onNavStateChanged()
    updateDockAppearance()
    updateFloatingChromeVisibility()
    rebuildView()
    if (tab == HomeTab.SETTINGS) {
      refreshCacheFootprintAsync()
    } else if (tab == HomeTab.FOLDERS && !hasScannedDeviceOnce && !isScanningDevice) {
      onRefreshDeviceDocuments(false)
    }
    scrollView.scrollTo(0, 0)
  }

  fun dismissTransientUi() {
    hideKeyboard()
    settingsSheetOverlay?.let { sheet ->
      if (sheet.isShowing()) sheet.dismissOverlay()
    }
  }

  fun hasBackStackState(): Boolean =
    (settingsSheetOverlay?.isShowing() == true) ||
      searchExpanded ||
      searchQuery.isNotEmpty() ||
      (activeTab == HomeTab.FOLDERS && (deviceCategoryFilter != null || deviceFolderFilter != null)) ||
      activeTab != HomeTab.RECENTS

  fun handleBackIfActive(): Boolean {
    val sheet = settingsSheetOverlay
    if (sheet != null && sheet.isShowing()) {
      sheet.dismissOverlay()
      return true
    }
    if (searchExpanded || searchQuery.isNotEmpty()) {
      collapseSearch()
      return true
    }
    if (activeTab == HomeTab.FOLDERS && (deviceCategoryFilter != null || deviceFolderFilter != null)) {
      deviceCategoryFilter = null
      deviceFolderFilter = null
      visibleDeviceLimit = 80
      onNavStateChanged()
      rebuildView()
      scrollView.scrollTo(0, 0)
      return true
    }
    if (activeTab != HomeTab.RECENTS) {
      selectTab(HomeTab.RECENTS)
      return true
    }
    return false
  }

  private fun expandSearch() {
    searchExpanded = true
    onNavStateChanged()
    searchBar.animate().cancel()
    searchBar.visibility = VISIBLE
    searchBar.alpha = 0f
    searchBar.translationY = -context.dpF(6f)
    searchBar.animate().alpha(1f).translationY(0f).setDuration(170L).setInterpolator(SnappyOutInterpolator).start()
    updateFloatingChromeVisibility()
    searchInput.requestFocus()
    val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
    imm?.showSoftInput(searchInput, InputMethodManager.SHOW_IMPLICIT)
  }

  private fun collapseSearchQuietly() {
    mainHandler.removeCallbacks(searchRebuildRunnable)
    searchExpanded = false
    clearSearchQuietly()
    searchBar.animate().cancel()
    searchBar.visibility = GONE
  }

  private fun collapseSearch() {
    if (!searchExpanded && searchQuery.isEmpty()) return
    hideKeyboard()
    collapseSearchQuietly()
    onNavStateChanged()
    updateFloatingChromeVisibility()
    rebuildView()
  }

  private fun themedMenuContext(): Context =
    ContextThemeWrapper(context, if (darkTheme) android.R.style.Theme_Material else android.R.style.Theme_Material_Light)

  private fun showFilterMenu(anchor: View) {
    if (!isAttachedToWindow) return
    val menu = PopupMenu(themedMenuContext(), anchor)
    menu.menu.add(0, 1, 0, if (formatFilter == "All") "✓ All Formats" else "All Formats")
    menu.menu.add(0, 2, 1, if (formatFilter == "PDF") "✓ PDF" else "PDF")
    menu.menu.add(0, 3, 2, if (formatFilter == "Docs") "✓ Word & RTF" else "Word & RTF")
    menu.menu.add(0, 4, 3, if (formatFilter == "Slides") "✓ Slides (PPTX/PPSX/ODP)" else "Slides (PPTX/PPSX/ODP)")
    menu.menu.add(0, 5, 4, if (formatFilter == "Sheets") "✓ Sheets (XLSX/CSV)" else "Sheets (XLSX/CSV)")
    menu.menu.add(0, 6, 5, if (formatFilter == "Text") "✓ Markdown & Text" else "Markdown & Text")
    if (recents.any { FolderCategory.fromExtension(it.extension) == FolderCategory.OTHER }) {
      menu.menu.add(0, 7, 6, if (formatFilter == "Other") "✓ Other Files" else "Other Files")
    }
    menu.menu.add(1, 10, 7, if (sortOrder == SortOrder.RECENT) "✓ Sort: Recent" else "Sort: Recent")
    menu.menu.add(1, 11, 8, if (sortOrder == SortOrder.TITLE) "✓ Sort: Title A–Z" else "Sort: Title A–Z")
    menu.menu.add(1, 12, 9, if (sortOrder == SortOrder.PROGRESS) "✓ Sort: Progress" else "Sort: Progress")
    menu.setOnMenuItemClickListener { item ->
      when (item.itemId) {
        1 -> formatFilter = "All"
        2 -> formatFilter = "PDF"
        3 -> formatFilter = "Docs"
        4 -> formatFilter = "Slides"
        5 -> formatFilter = "Sheets"
        6 -> formatFilter = "Text"
        7 -> formatFilter = "Other"
        10 -> sortOrder = SortOrder.RECENT
        11 -> sortOrder = SortOrder.TITLE
        12 -> sortOrder = SortOrder.PROGRESS
      }
      rebuildView()
      true
    }
    runCatching { menu.show() }
  }

  private fun showDeviceSortMenu(anchor: View) {
    if (!isAttachedToWindow) return
    val menu = PopupMenu(themedMenuContext(), anchor)
    menu.menu.add(0, 1, 0, if (deviceSortOrder == DeviceSortOrder.NEWEST) "✓ Newest first" else "Newest first")
    menu.menu.add(0, 2, 1, if (deviceSortOrder == DeviceSortOrder.NAME) "✓ Name A–Z" else "Name A–Z")
    menu.menu.add(0, 3, 2, if (deviceSortOrder == DeviceSortOrder.SIZE) "✓ Largest first" else "Largest first")
    menu.setOnMenuItemClickListener { mi ->
      val next = when (mi.itemId) {
        1 -> DeviceSortOrder.NEWEST
        2 -> DeviceSortOrder.NAME
        else -> DeviceSortOrder.SIZE
      }
      if (deviceSortOrder != next) {
        deviceSortOrder = next
        visibleDeviceLimit = 80
        rebuildView()
      }
      true
    }
    runCatching { menu.show() }
  }

  private fun showDocumentOptionsMenu(anchor: View, item: SavedDocumentState) {
    if (!isAttachedToWindow) return
    val menu = PopupMenu(themedMenuContext(), anchor)
    menu.menu.add(0, 1, 0, if (item.pageIndex > 0 || item.scrollY > 0) "Resume" else "Open")
    menu.menu.add(0, 2, 1, if (item.pinned) "Remove Star" else "Star Document")
    menu.menu.add(0, 3, 2, "Share")
    menu.menu.add(0, 4, 3, "Remove from History")
    menu.setOnMenuItemClickListener { mi ->
      when (mi.itemId) {
        1 -> {
          hideKeyboard()
          onOpenRecent(item)
        }
        2 -> toggleStarFor(item)
        3 -> onShareRecent(item)
        4 -> removeDocumentFor(item)
      }
      true
    }
    runCatching { menu.show() }
  }

  private fun findMatchingRecent(doc: DeviceDocument): SavedDocumentState? =
    recentsByUriKey[doc.uriKey] ?: recentsByNameExt[nameExtKey(doc.displayName, doc.extension)]

  private fun openDeviceOrMatchingRecent(doc: DeviceDocument) {
    hideKeyboard()
    val matched = findMatchingRecent(doc)
    if (matched != null) {
      onOpenRecent(matched)
    } else {
      onOpenDeviceDocument(doc)
    }
  }

  private fun toggleStarForDeviceDoc(doc: DeviceDocument) {
    val matched = findMatchingRecent(doc)
    if (matched != null) {
      toggleStarFor(matched)
    } else {
      showGlassToast("Starred", durationMs = 1500L)
      onToggleStarDeviceDocument(doc, true)
    }
  }

  private fun showDeviceDocumentOptionsMenu(anchor: View, doc: DeviceDocument) {
    if (!isAttachedToWindow) return
    val matched = findMatchingRecent(doc)
    val isPinned = matched?.pinned == true
    val hasProgress = matched != null && (matched.pageIndex > 0 || matched.scrollY > 0)
    val menu = PopupMenu(themedMenuContext(), anchor)
    menu.menu.add(0, 1, 0, if (hasProgress) "Resume" else "Open")
    menu.menu.add(0, 2, 1, if (isPinned) "Remove Star" else "Star Document")
    menu.menu.add(0, 3, 2, "Share")
    menu.menu.add(0, 4, 3, "File Details")
    menu.setOnMenuItemClickListener { mi ->
      when (mi.itemId) {
        1 -> openDeviceOrMatchingRecent(doc)
        2 -> toggleStarForDeviceDoc(doc)
        3 -> onShareDeviceDocument(doc)
        4 -> {
          val sheet = ensureSettingsSheet()
          sheet.showFileDetailsSheet(
            dark = darkTheme,
            doc = doc,
            onCopied = { showGlassToast("Path copied", durationMs = 1500L) },
          )
          onNavStateChanged()
        }
      }
      true
    }
    runCatching { menu.show() }
  }

  private fun groupFor(item: SavedDocumentState): List<SavedDocumentState> =
    duplicateGroups[item.uriKey] ?: listOf(item)

  private fun toggleStarFor(item: SavedDocumentState) {
    val nextPinned = !item.pinned
    val keys = groupFor(item).map { it.uriKey }
    showGlassToast(if (nextPinned) "Starred" else "Removed star", durationMs = 1500L)
    onTogglePinBatch(keys, nextPinned)
  }

  private fun removeDocumentFor(item: SavedDocumentState) {
    val group = groupFor(item)
    showGlassToast("Removed", undoItems = group, durationMs = 3600L)
    onDeleteBatch(group.map { it.uriKey })
  }

  fun showNotice(message: String) {
    showGlassToast(message, durationMs = 2200L)
  }

  fun showUnsupportedFileSheet(
    displayName: String,
    extension: String,
    mimeType: String? = null,
    sizeBytes: Long = -1L,
    onOpenWithOtherApp: (() -> Unit)? = null,
  ) {
    hideKeyboard()
    val sheet = ensureSettingsSheet()
    sheet.showUnsupportedFileSheet(
      dark = darkTheme,
      displayName = displayName,
      extension = extension,
      mimeType = mimeType,
      sizeBytes = sizeBytes,
      onOpenWithOtherApp = onOpenWithOtherApp,
      onChooseAnother = {
        hideKeyboard()
        onPickDocument()
      },
    )
    onNavStateChanged()
  }

  private fun showGlassToast(message: String, undoItems: List<SavedDocumentState> = emptyList(), durationMs: Long = 1800L) {
    pendingUndoItems = undoItems
    toastMessage.text = message
    val hasUndo = undoItems.isNotEmpty()
    toastActionBtn.isEnabled = hasUndo
    toastActionBtn.visibility = if (hasUndo) VISIBLE else GONE
    mainHandler.removeCallbacks(hideToastRunnable)
    setToastVisible(true)
    mainHandler.postDelayed(hideToastRunnable, durationMs)
  }

  private fun setToastVisible(show: Boolean) {
    if (toastShown == show) return
    toastShown = show
    toastPill.animate().cancel()
    val offset = context.dpF(12f)
    if (show) {
      if (toastPill.visibility != VISIBLE) {
        toastPill.alpha = 0f
        toastPill.translationY = offset
        toastPill.visibility = VISIBLE
      }
      toastPill.animate()
        .alpha(1f)
        .translationY(0f)
        .setDuration(180L)
        .setInterpolator(SnappyOutInterpolator)
        .withEndAction(null)
        .start()
    } else {
      mainHandler.removeCallbacks(hideToastRunnable)
      pendingUndoItems = emptyList()
      toastActionBtn.isEnabled = false
      toastPill.animate()
        .alpha(0f)
        .translationY(offset)
        .setDuration(190L)
        .setInterpolator(SnappyOutInterpolator)
        .withEndAction {
          if (!toastShown) toastPill.visibility = GONE
        }
        .start()
    }
  }

  private fun updateFloatingChromeVisibility() {
    val keyboardOpen = imeBottomPx > context.dp(60f)
    bottomDock.visibility = if (keyboardOpen) GONE else VISIBLE
    val showFab = !keyboardOpen && !searchExpanded && activeTab != HomeTab.SETTINGS && (recents.isNotEmpty() || activeTab != HomeTab.RECENTS)
    openFab.visibility = if (showFab) VISIBLE else GONE
    (toastPill.layoutParams as? LayoutParams)?.let { lp ->
      val targetEnd = rightInsetPx + if (showFab) context.dp(116f) else context.dp(18f)
      if (lp.marginEnd != targetEnd) {
        lp.marginEnd = targetEnd
        toastPill.layoutParams = lp
      }
    }
  }

  fun applyPrefsAndTheme(nextPrefs: ReaderPrefs, dark: Boolean, rebuildIfSettings: Boolean = true) {
    val prefsChanged = prefs != nextPrefs
    prefs = nextPrefs
    val themeChanged = !themeApplied || darkTheme != dark
    if (themeChanged) {
      applyTheme(dark)
    } else if (prefsChanged && rebuildIfSettings && activeTab == HomeTab.SETTINGS) {
      rebuildView()
    }
  }

  fun setSystemInsets(topPx: Int, bottomPx: Int, imePx: Int, leftPx: Int = 0, rightPx: Int = 0) {
    if (topInsetPx == topPx && bottomInsetPx == bottomPx && imeBottomPx == imePx &&
      leftInsetPx == leftPx && rightInsetPx == rightPx
    ) return
    leftInsetPx = leftPx
    topInsetPx = topPx
    rightInsetPx = rightPx
    bottomInsetPx = bottomPx
    imeBottomPx = imePx
    updateChromeSpacing()
    updateFloatingChromeVisibility()
  }

  private fun updateChromeSpacing() {
    val hPad = context.dp(18f)
    val topPad = topInsetPx + context.dp(10f)
    val bottomSafe = maxOf(bottomInsetPx, imeBottomPx)
    val dockBarHeight = context.dp(60f)
    val dockClearance = if (imeBottomPx > context.dp(60f)) context.dp(24f) else dockBarHeight + context.dp(74f)
    scrollView.setPadding(leftInsetPx + hPad, topPad, rightInsetPx + hPad, bottomSafe + dockClearance)

    bottomDock.setPadding(
      leftInsetPx + context.dp(8f),
      context.dp(6f),
      rightInsetPx + context.dp(8f),
      bottomInsetPx + context.dp(8f),
    )

    val fabBottom = bottomInsetPx + dockBarHeight + context.dp(16f)
    (openFab.layoutParams as? LayoutParams)?.let { lp ->
      lp.bottomMargin = fabBottom
      lp.marginEnd = rightInsetPx + context.dp(18f)
      openFab.layoutParams = lp
    }
    (toastPill.layoutParams as? LayoutParams)?.let { lp ->
      val kbOpen = imeBottomPx > context.dp(60f)
      lp.bottomMargin = if (kbOpen) bottomSafe + context.dp(14f) else fabBottom
      lp.marginStart = leftInsetPx + context.dp(18f)
      lp.marginEnd = rightInsetPx + if (openFab.visibility == VISIBLE && !kbOpen) context.dp(116f) else context.dp(18f)
      toastPill.layoutParams = lp
    }
    settingsSheetOverlay?.setInsets(bottomSafe, leftInsetPx, rightInsetPx, topInsetPx)
  }

  fun applyTheme(dark: Boolean) {
    if (themeApplied && darkTheme == dark) return
    themeApplied = true
    darkTheme = dark
    val p = if (dark) DarkPaperPalette else LightPaperPalette
    val stroke1 = context.dp(1f).coerceAtLeast(1)

    setBackgroundColor(p.bgCanvas)
    brandTitle.setTextColor(p.textPrimary)

    refreshFilesBtn.background = withRipple(roundRect(Color.TRANSPARENT, context.dpF(20f)), p.ripple)
    refreshFilesIcon.setTint(p.iconTint)
    searchToggleBtn.background = withRipple(roundRect(Color.TRANSPARENT, context.dpF(20f)), p.ripple)
    searchToggleIcon.setTint(p.iconTint)

    searchBar.background = roundRect(p.cardSurface, context.dpF(12f), p.cardBorder, stroke1)
    searchBar.elevation = 0f
    searchIcon.setTint(p.textMuted)
    searchInput.setTextColor(p.textPrimary)
    searchInput.setHintTextColor(p.textMuted)
    searchClearBtn.setTint(p.textMuted)

    filterDropdownText.setTextColor(p.textSecondary)
    filterDropdownChevron.setTint(p.textSecondary)
    filterDropdownBtn.background = withRipple(roundRect(p.chipInactiveBg, context.dpF(10f), p.chipInactiveBorder, stroke1), p.ripple)

    // Flat solid velvet-garnet "+ Open" button (zero gradients, zero colored glow)
    openFab.background = withRipple(roundRect(p.garnetAccent, context.dpF(14f)), 0x2CFFFFFF)
    openFab.setTintedElevation(4f, if (dark) 0x80000000.toInt() else 0x26000000)

    // Flush edge-to-edge native bottom navigation bar with crisp 1px top hairline
    bottomDock.background = topHairlineSurface(p.dockSurface, p.dockTopBorder, stroke1)
    bottomDock.elevation = 0f

    // Clean matte feedback toast (zero glossy glass sheen)
    val toastBg = if (dark) 0xFF2B2724.toInt() else 0xFF211E1C.toInt()
    val toastBorder = if (dark) 0x26F2E7D8 else 0x1AFFFFFF
    toastPill.background = roundRect(toastBg, context.dpF(10f), toastBorder, stroke1)
    toastPill.setTintedElevation(4f, if (dark) 0x80000000.toInt() else 0x28000000)

    updateDockAppearance()
    rebuildView()
  }

  private fun updateDockAppearance() {
    val p = if (darkTheme) DarkPaperPalette else LightPaperPalette
    for ((tab, holder) in dockTabViews) {
      val active = tab == activeTab
      val tint = if (active) p.garnetAccent else p.dockInactive
      val iconKind = when (tab) {
        HomeTab.RECENTS -> if (active) IconKind.CLOCK_FILLED else IconKind.CLOCK
        HomeTab.STARRED -> if (active) IconKind.STAR_FILLED else IconKind.STAR
        HomeTab.FOLDERS -> IconKind.FOLDER_OPEN
        HomeTab.SETTINGS -> IconKind.SETTINGS
      }
      holder.icon.setKind(iconKind)
      holder.icon.setTint(tint)
      holder.iconPill.background = if (active) roundRect(p.dockActiveBg, context.dpF(14f)) else null
      holder.label.setTextColor(tint)
      holder.label.typeface = if (active) TypefaceMediumBold else TypefaceMedium
    }
  }

  fun setRecentDocuments(list: List<SavedDocumentState>) {
    val (deduped, groups) = deduplicateWithGroups(list)
    if (hasBuiltRecentsOnce && deduped == recents && groups == duplicateGroups) {
      return
    }
    hasBuiltRecentsOnce = true
    recents = deduped
    recentsByUriKey = deduped.associateBy { it.uriKey }
    recentsByNameExt = buildNameExtIndex(deduped)
    duplicateGroups = groups
    if (list.isEmpty()) {
      statusFilter = StatusFilter.ALL
      formatFilter = "All"
      if (searchExpanded || searchQuery.isNotEmpty()) collapseSearchQuietly()
    }
    updateTopHeaderForTab()
    updateFloatingChromeVisibility()
    rebuildView()
    if (!hasAnimatedInitialList && list.isNotEmpty()) {
      hasAnimatedInitialList = true
      bodyContainer.alpha = 0f
      bodyContainer.translationY = context.dpF(8f)
      bodyContainer.animate()
        .alpha(1f)
        .translationY(0f)
        .setDuration(200L)
        .setInterpolator(SnappyOutInterpolator)
        .start()
    }
  }

  fun refreshRelativeTimes() {
    if (activeTab == HomeTab.SETTINGS) return
    val hasItems = if (activeTab == HomeTab.FOLDERS) deviceDocs.isNotEmpty() else recents.isNotEmpty()
    if (hasItems && System.currentTimeMillis() - lastListBuildMs >= 30_000L) {
      rebuildView()
    }
  }

  override fun onDetachedFromWindow() {
    super.onDetachedFromWindow()
    cacheSizeGen++
    mainHandler.removeCallbacks(hideToastRunnable)
    mainHandler.removeCallbacks(searchRebuildRunnable)
    refreshFilesIcon.animate().cancel()
    bodyContainer.animate().cancel()
    searchBar.animate().cancel()
    toastPill.animate().cancel()
  }

  private fun clearSearchQuietly() {
    searchQuery = ""
    updatingSearchInternally = true
    searchInput.setText("")
    updatingSearchInternally = false
  }

  private fun isDocumentReading(item: SavedDocumentState): Boolean {
    val isPaginated = isPaginatedExtension(item.extension)
    return if (isPaginated) {
      item.pageIndex > 0 && (item.totalPages <= 0 || item.pageIndex + 1 < item.totalPages)
    } else {
      item.scrollY > 0
    }
  }

  private fun isDocumentUnread(item: SavedDocumentState): Boolean =
    item.pageIndex == 0 && item.scrollY == 0

  private fun categoryFor(ext: String): String =
    FolderCategory.fromExtension(ext).key

  private fun progressFor(item: SavedDocumentState): Float =
    computeProgressFraction(item)

  private fun rebuildView() {
    val p = if (darkTheme) DarkPaperPalette else LightPaperPalette
    val stroke1 = context.dp(1f).coerceAtLeast(1)
    updateFloatingChromeVisibility()

    when (activeTab) {
      HomeTab.RECENTS -> {
        val showTools = recents.isNotEmpty()
        filterBar.visibility = if (showTools) VISIBLE else GONE
        if (showTools) rebuildStatusTags(p, stroke1)
        rebuildRecentsBody(p, stroke1, starredOnly = false)
      }
      HomeTab.STARRED -> {
        filterBar.visibility = GONE
        rebuildRecentsBody(p, stroke1, starredOnly = true)
      }
      HomeTab.FOLDERS -> {
        filterBar.visibility = GONE
        rebuildFoldersBody(p, stroke1)
      }
      HomeTab.SETTINGS -> {
        filterBar.visibility = GONE
        rebuildSettingsBody(p, stroke1)
      }
    }
  }

  private fun rebuildStatusTags(p: PaperHomePalette, stroke1: Int) {
    val allCount = recents.size
    val readingCount = recents.count { isDocumentReading(it) }

    val tags = listOf(
      StatusFilter.ALL to "All ($allCount)",
      StatusFilter.READING to if (readingCount > 0) "Reading ($readingCount)" else "Reading",
      StatusFilter.UNREAD to "Unread",
    )

    tagRow.removeAllViews()
    val gap = context.dp(7f)
    for ((idx, pair) in tags.withIndex()) {
      val (filter, label) = pair
      val selected = filter == statusFilter
      val chip = TextView(context).apply {
        text = label
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.2f)
        typeface = if (selected) TypefaceMediumBold else TypefaceMedium
        setTextColor(if (selected) Color.WHITE else p.chipInactiveText)
        setPadding(context.dp(12f), context.dp(6.5f), context.dp(12f), context.dp(6.5f))
        background = withRipple(
          roundRect(
            if (selected) p.garnetAccent else p.chipInactiveBg,
            context.dpF(10f),
            if (selected) Color.TRANSPARENT else p.chipInactiveBorder,
            stroke1,
          ),
          if (selected) 0x2CFFFFFF else p.ripple,
        )
        isClickable = true
        attachPressScale(0.96f)
        setOnClickListener {
          if (statusFilter != filter) {
            triggerHaptic(HapticFeedbackConstants.CLOCK_TICK)
            statusFilter = filter
            rebuildView()
          }
        }
      }
      tagRow.addView(
        chip,
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
          if (idx > 0) marginStart = gap
        },
      )
    }

    val filterActive = formatFilter != "All" || sortOrder != SortOrder.RECENT
    filterDropdownText.text = when {
      formatFilter != "All" -> formatFilter
      sortOrder != SortOrder.RECENT -> sortOrder.label
      else -> "Filter"
    }
    filterDropdownText.setTextColor(if (filterActive) p.garnetAccent else p.textSecondary)
    filterDropdownChevron.setTint(if (filterActive) p.garnetAccent else p.textSecondary)
    filterDropdownBtn.background = withRipple(
      roundRect(
        if (filterActive) p.dockActiveBg else p.chipInactiveBg,
        context.dpF(10f),
        if (filterActive) p.garnetAccent else p.chipInactiveBorder,
        stroke1,
      ),
      p.ripple,
    )
  }

  private fun rebuildRecentsBody(p: PaperHomePalette, stroke1: Int, starredOnly: Boolean) {
    bodyContainer.removeAllViews()

    if (recents.isEmpty()) {
      bodyContainer.addView(buildEmptyState(p, starredEmpty = false))
      return
    }

    val nowMs = System.currentTimeMillis()
    lastListBuildMs = nowMs
    val q = searchQuery.trim()

    var filtered = recents.filter { item ->
      val matchTab = !starredOnly || item.pinned
      val matchStatus = if (starredOnly) {
        true
      } else {
        when (statusFilter) {
          StatusFilter.ALL -> true
          StatusFilter.READING -> isDocumentReading(item)
          StatusFilter.UNREAD -> isDocumentUnread(item)
        }
      }
      val matchFmt = starredOnly || formatFilter == "All" || categoryFor(item.extension) == formatFilter
      val matchQuery = q.isEmpty() ||
        item.displayName.contains(q, ignoreCase = true) ||
        item.extension.contains(q, ignoreCase = true)
      matchTab && matchStatus && matchFmt && matchQuery
    }

    filtered = when (sortOrder) {
      SortOrder.RECENT -> filtered.sortedByDescending { it.lastOpenedMs }
      SortOrder.TITLE -> filtered.sortedBy { it.displayName.lowercase(Locale.ROOT) }
      SortOrder.PROGRESS -> filtered.sortedByDescending { progressFor(it) }
    }

    if (filtered.isEmpty()) {
      if (starredOnly && q.isEmpty()) {
        bodyContainer.addView(buildEmptyState(p, starredEmpty = true))
      } else {
        val msg = when {
          q.isNotEmpty() -> "No documents match \"$searchQuery\""
          statusFilter == StatusFilter.READING -> "No documents in progress"
          statusFilter == StatusFilter.UNREAD -> "All documents have been opened"
          formatFilter != "All" -> "No $formatFilter documents found"
          else -> "No documents found"
        }
        val canReset = !starredOnly && (q.isNotEmpty() || statusFilter != StatusFilter.ALL || formatFilter != "All")
        bodyContainer.addView(buildQuietPaperNotice(msg, p, stroke1, showReset = canReset))
      }
      return
    }

    val showHeroContinue = !starredOnly &&
      q.isEmpty() &&
      statusFilter == StatusFilter.ALL &&
      formatFilter == "All" &&
      sortOrder == SortOrder.RECENT

    var remaining = filtered
    if (showHeroContinue && filtered.isNotEmpty()) {
      // Hero Continue always features the single most recently opened document
      val heroDoc = filtered.first()
      addSectionLabel("CONTINUE", p, topMarginDp = 0f)
      bodyContainer.addView(buildHeroContinueCard(heroDoc, nowMs, p, stroke1))
      remaining = filtered.drop(1)
    }

    if (remaining.isEmpty()) return

    if (starredOnly) {
      addSectionLabel("STARRED  ·  ${remaining.size}", p, topMarginDp = 2f)
      bodyContainer.addView(buildDocumentStackCard(remaining, nowMs, p, stroke1))
      return
    }

    val startOfTodayMs = Calendar.getInstance().apply {
      set(Calendar.HOUR_OF_DAY, 0)
      set(Calendar.MINUTE, 0)
      set(Calendar.SECOND, 0)
      set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    if (sortOrder != SortOrder.RECENT || q.isNotEmpty()) {
      val hdr = if (q.isNotEmpty()) "SEARCH RESULTS" else "DOCUMENTS"
      addSectionLabel(hdr, p, topMarginDp = 2f)
      bodyContainer.addView(buildDocumentStackCard(remaining, nowMs, p, stroke1))
      return
    }

    val todayDocs = remaining.filter { it.lastOpenedMs >= startOfTodayMs }
    val earlierDocs = remaining.filter { it.lastOpenedMs < startOfTodayMs }

    if (todayDocs.isNotEmpty()) {
      addSectionLabel("TODAY", p, topMarginDp = if (showHeroContinue) 20f else 2f)
      bodyContainer.addView(buildDocumentStackCard(todayDocs, nowMs, p, stroke1))
    }
    if (earlierDocs.isNotEmpty()) {
      addSectionLabel("EARLIER", p, topMarginDp = if (todayDocs.isNotEmpty() || showHeroContinue) 20f else 2f)
      bodyContainer.addView(buildDocumentStackCard(earlierDocs, nowMs, p, stroke1))
    }
  }

  private fun addSectionLabel(text: String, p: PaperHomePalette, topMarginDp: Float) {
    val tv = TextView(context).apply {
      this.text = text
      setTextColor(p.textMuted)
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
      typeface = TypefaceMediumBold
      letterSpacing = 0.06f
    }
    bodyContainer.addView(
      tv,
      LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
        marginStart = context.dp(3f)
        topMargin = context.dp(topMarginDp)
        bottomMargin = context.dp(9f)
      },
    )
  }

  /**
   * Flagship "CONTINUE" Hero Card:
   * - Soft tactile paper surface with smooth ambient occlusion shadow & 20dp squircle corners
   * - Unified Library Folder tonal squircle icon with subtle hairline rim
   * - Bold title, rich page/progress/estimated time remaining metadata, and velvet-garnet "Resume ->" pill
   * - Glowing fine velvet-garnet progress track flush along the bottom edge
   */
  private fun buildHeroContinueCard(
    item: SavedDocumentState,
    nowMs: Long,
    p: PaperHomePalette,
    stroke1: Int,
  ): LinearLayout {
    val isPdf = item.extension.equals("pdf", ignoreCase = true)
    val isSlides = isSlideDeckExtension(item.extension)
    val hasPaginatedTotal = (isPdf || isSlides) && item.totalPages > 0
    val progressFrac = if (hasPaginatedTotal) {
      ((item.pageIndex + 1).toFloat() / item.totalPages.toFloat()).coerceIn(0.04f, 1f)
    } else if (item.scrollY > 0) {
      0.35f
    } else {
      0.08f
    }

    val meta = buildString {
      if (hasPaginatedTotal) {
        val pct = (progressFrac * 100f).roundToInt().coerceIn(0, 100)
        val unit = if (isSlides) "Slide" else "Page"
        append("$unit ${item.pageIndex + 1} of ${item.totalPages} · $pct%")
      } else {
        append(if (item.scrollY > 0) "Saved position" else item.extension.uppercase(Locale.ROOT).ifBlank { "DOC" })
      }
      val rel = formatRelativeTime(item.lastOpenedMs, nowMs)
      if (rel.isNotEmpty()) append(" · ").append(rel)
    }

    val cardRadius = context.dpF(14f)
    return LinearLayout(context).apply {
      orientation = LinearLayout.VERTICAL
      background = withRipple(roundRect(p.cardSurface, cardRadius, p.cardBorder, stroke1), p.ripple)
      clipRoundRect(cardRadius)
      isClickable = true
      isLongClickable = true
      isHapticFeedbackEnabled = AppHaptics.enabled
      setOnClickListener { hideKeyboard(); onOpenRecent(item) }
      setOnLongClickListener {
        triggerHaptic(HapticFeedbackConstants.LONG_PRESS)
        toggleStarFor(item)
        true
      }

      val inner = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(context.dp(14f), context.dp(14f), context.dp(12f), context.dp(12f))

        val category = FolderCategory.fromExtension(item.extension)
        val iconTheme = if (darkTheme) FolderSurfaceTheme.DARK else FolderSurfaceTheme.PAPER
        val iconBadge = FolderCategoryIconView(context, category, iconTheme, heroStyle = true)
        addView(iconBadge, LinearLayout.LayoutParams(context.dp(48f), context.dp(48f)))

        val rightCol = LinearLayout(context).apply {
          orientation = LinearLayout.VERTICAL
        }

        val heroTitleRow = LinearLayout(context).apply {
          orientation = LinearLayout.HORIZONTAL
          gravity = Gravity.CENTER_VERTICAL
        }
        val titleTv = TextView(context).apply {
          text = stripKnownExtension(item.displayName, item.extension)
          setTextColor(p.textPrimary)
          setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
          typeface = TypefaceMediumBold
          letterSpacing = -0.01f
          maxLines = 1
          ellipsize = TextUtils.TruncateAt.END
        }
        heroTitleRow.addView(titleTv, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        val heroMoreBtn = FrameLayout(context).apply {
          background = withRipple(roundRect(Color.TRANSPARENT, context.dpF(14f)), p.ripple)
          isClickable = true
          contentDescription = "Document options"
          setOnClickListener { anchor ->
            triggerHaptic(HapticFeedbackConstants.CLOCK_TICK)
            showDocumentOptionsMenu(anchor, item)
          }
          val mIcon = VectorIconView(context, IconKind.MORE_VERT, p.textMuted)
          addView(mIcon, LayoutParams(context.dp(16f), context.dp(16f), Gravity.CENTER))
        }
        heroTitleRow.addView(
          heroMoreBtn,
          LinearLayout.LayoutParams(context.dp(28f), context.dp(28f)).apply {
            marginStart = context.dp(4f)
          },
        )
        rightCol.addView(heroTitleRow, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        val metaTv = TextView(context).apply {
          text = meta
          setTextColor(p.textSecondary)
          setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
          fontFeatureSettings = "tnum"
          maxLines = 1
          ellipsize = TextUtils.TruncateAt.END
        }
        rightCol.addView(
          metaTv,
          LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = context.dp(2f)
          },
        )

        addView(
          rightCol,
          LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = context.dp(13f)
          },
        )
      }
      addView(inner, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

      // Clean internal footer strip: thin flat progress bar + quiet Resume action (zero gradients/glow)
      val footerRow = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(context.dp(14f), 0, context.dp(14f), context.dp(13f))

        val barH = context.dp(3f).coerceAtLeast(3)
        val track = LinearLayout(context).apply {
          orientation = LinearLayout.HORIZONTAL
          background = roundRect(p.progressTrack, barH.toFloat())
        }
        val fill = View(context).apply {
          background = roundRect(p.garnetAccent, barH.toFloat())
        }
        val rem = View(context)
        track.addView(fill, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, progressFrac))
        track.addView(rem, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, (1f - progressFrac).coerceAtLeast(0.001f)))
        addView(
          track,
          LinearLayout.LayoutParams(0, barH, 1f).apply {
            marginEnd = context.dp(14f)
          },
        )

        val resumeLabel = TextView(context).apply {
          text = "Resume"
          setTextColor(p.garnetAccent)
          setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.4f)
          typeface = TypefaceMediumBold
        }
        val arrow = VectorIconView(context, IconKind.ARROW_RIGHT, p.garnetAccent)
        addView(resumeLabel)
        addView(
          arrow,
          LinearLayout.LayoutParams(context.dp(13f), context.dp(13f)).apply {
            marginStart = context.dp(4f)
          },
        )
      }
      addView(footerRow, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
    }
  }

  /**
   * Seamless stacked paper card container with faint 1px warm dividers and ambient shadow.
   */
  private fun buildDocumentStackCard(
    items: List<SavedDocumentState>,
    nowMs: Long,
    p: PaperHomePalette,
    stroke1: Int,
  ): LinearLayout {
    val cardRadius = context.dpF(14f)
    val card = LinearLayout(context).apply {
      orientation = LinearLayout.VERTICAL
      background = roundRect(p.cardSurface, cardRadius, p.cardBorder, stroke1)
      clipRoundRect(cardRadius)
    }

    val dividerH = context.dp(0.8f).coerceAtLeast(1)
    for ((idx, item) in items.withIndex()) {
      if (idx > 0) {
        val divider = View(context).apply { setBackgroundColor(p.divider) }
        card.addView(
          divider,
          LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dividerH).apply {
            marginStart = context.dp(70f)
            marginEnd = context.dp(16f)
          },
        )
      }
      card.addView(buildDocumentStackRow(item, nowMs, p))
    }
    return card
  }

  private fun buildMiniProgressBar(p: PaperHomePalette, fraction: Float): LinearLayout {
    val barH = context.dp(2f).coerceAtLeast(2)
    return LinearLayout(context).apply {
      orientation = LinearLayout.HORIZONTAL
      background = roundRect(p.progressTrack, barH.toFloat())
      val fill = View(context).apply { background = roundRect(p.garnetAccent, barH.toFloat()) }
      addView(fill, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, fraction))
      addView(View(context), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, (1f - fraction).coerceAtLeast(0.001f)))
    }
  }

  private fun buildDocumentStackRow(
    item: SavedDocumentState,
    nowMs: Long,
    p: PaperHomePalette,
  ): LinearLayout {
    val isPdf = item.extension.equals("pdf", ignoreCase = true)
    val isSlides = isSlideDeckExtension(item.extension)
    val hasPaginatedTotal = (isPdf || isSlides) && item.totalPages > 0
    val subStr = buildString {
      if (hasPaginatedTotal) {
        val unit = if (isSlides) "Slide" else "Page"
        append("$unit ${item.pageIndex + 1} of ${item.totalPages}")
      } else {
        append(item.extension.uppercase(Locale.ROOT).ifBlank { "DOC" })
      }
      val rel = formatRelativeTime(item.lastOpenedMs, nowMs)
      if (rel.isNotEmpty()) append("  ·  ").append(rel)
    }

    return LinearLayout(context).apply {
      orientation = LinearLayout.HORIZONTAL
      gravity = Gravity.CENTER_VERTICAL
      background = withRipple(roundRect(Color.TRANSPARENT, 0f), p.ripple)
      setPadding(context.dp(14f), context.dp(12f), context.dp(8f), context.dp(12f))
      isClickable = true
      isLongClickable = true
      isHapticFeedbackEnabled = AppHaptics.enabled
      setOnClickListener { hideKeyboard(); onOpenRecent(item) }
      setOnLongClickListener {
        triggerHaptic(HapticFeedbackConstants.LONG_PRESS)
        toggleStarFor(item)
        true
      }

      val category = FolderCategory.fromExtension(item.extension)
      val iconTheme = if (darkTheme) FolderSurfaceTheme.DARK else FolderSurfaceTheme.PAPER
      val iconBadge = FolderCategoryIconView(context, category, iconTheme)
      addView(iconBadge, LinearLayout.LayoutParams(context.dp(42f), context.dp(42f)))

      val textCol = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
      }
      val titleTv = TextView(context).apply {
        text = stripKnownExtension(item.displayName, item.extension)
        setTextColor(p.textPrimary)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.2f)
        typeface = TypefaceMedium
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
      }
      val subTv = TextView(context).apply {
        text = subStr
        setTextColor(p.textSecondary)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.6f)
        fontFeatureSettings = "tnum"
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
      }
      if (item.pinned) {
        val titleRow = LinearLayout(context).apply {
          orientation = LinearLayout.HORIZONTAL
          gravity = Gravity.CENTER_VERTICAL
          addView(titleTv, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
          val starIcon = VectorIconView(context, IconKind.STAR_FILLED, p.garnetAccent)
          addView(
            starIcon,
            LinearLayout.LayoutParams(context.dp(12.5f), context.dp(12.5f)).apply {
              marginStart = context.dp(6f)
            },
          )
        }
        textCol.addView(titleRow, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
      } else {
        textCol.addView(titleTv)
      }
      textCol.addView(
        subTv,
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
          topMargin = context.dp(2.5f)
        },
      )
      if (hasPaginatedTotal && item.totalPages > 1 && item.pageIndex > 0) {
        val frac = ((item.pageIndex + 1).toFloat() / item.totalPages.toFloat()).coerceIn(0.04f, 1f)
        textCol.addView(
          buildMiniProgressBar(p, frac),
          LinearLayout.LayoutParams(context.dp(86f), context.dp(2f).coerceAtLeast(2)).apply {
            topMargin = context.dp(5f)
          },
        )
      }
      addView(
        textCol,
        LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
          marginStart = context.dp(14f)
        },
      )

      val moreBtn = FrameLayout(context).apply {
        background = withRipple(roundRect(Color.TRANSPARENT, context.dpF(18f)), p.ripple)
        isClickable = true
        contentDescription = "Document options"
        setOnClickListener { anchor ->
          triggerHaptic(HapticFeedbackConstants.CLOCK_TICK)
          showDocumentOptionsMenu(anchor, item)
        }
        val icon = VectorIconView(context, IconKind.MORE_VERT, p.textMuted)
        addView(icon, LayoutParams(context.dp(17f), context.dp(17f), Gravity.CENTER))
      }
      addView(moreBtn, LinearLayout.LayoutParams(context.dp(36f), context.dp(36f)))
    }
  }

  /**
   * "Files" Tab — Access ALL documents across mobile storage (Downloads, Documents, WhatsApp,
   * Telegram, SD cards, and linked SAF folders) with live search, format shelves, folder chips,
   * sorting, and smooth pagination.
   */
  private fun rebuildFoldersBody(p: PaperHomePalette, stroke1: Int) {
    bodyContainer.removeAllViews()
    val nowMs = System.currentTimeMillis()
    lastListBuildMs = nowMs
    val iconTheme = if (darkTheme) FolderSurfaceTheme.DARK else FolderSurfaceTheme.PAPER
    val cardRadius = context.dpF(14f)
    val dividerH = context.dp(0.8f).coerceAtLeast(1)
    val q = searchQuery.trim()
    val hasAnyFilter = deviceCategoryFilter != null || deviceFolderFilter != null || q.isNotEmpty()

    // 1. Storage Permission Banner (shown calmly when full storage access is not yet granted)
    if (!hasFullStorageAccess) {
      val permCard = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        background = roundRect(p.cardSurface, cardRadius, p.cardBorder, stroke1)
        setPadding(context.dp(16f), context.dp(15f), context.dp(16f), context.dp(15f))

        val title = TextView(context).apply {
          text = "Access all documents"
          setTextColor(p.textPrimary)
          setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
          typeface = TypefaceMediumBold
        }
        addView(title)

        val sub = TextView(context).apply {
          text = "Scan Downloads, Documents, WhatsApp, and folders on this device."
          setTextColor(p.textSecondary)
          setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.6f)
          setLineSpacing(context.dpF(2.5f), 1f)
        }
        addView(
          sub,
          LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = context.dp(4f)
          },
        )

        val btnRow = LinearLayout(context).apply {
          orientation = LinearLayout.HORIZONTAL
          gravity = Gravity.CENTER_VERTICAL
        }
        val allowBtn = TextView(context).apply {
          text = "Allow All Files"
          setTextColor(Color.WHITE)
          setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.8f)
          typeface = TypefaceMediumBold
          gravity = Gravity.CENTER
          setPadding(context.dp(15f), context.dp(9f), context.dp(15f), context.dp(9f))
          background = withRipple(roundRect(p.garnetAccent, context.dpF(10f)), 0x2CFFFFFF)
          isClickable = true
          attachPressScale(0.96f)
          setOnClickListener {
            triggerHaptic(HapticFeedbackConstants.CLOCK_TICK)
            onRequestStorageAccess()
          }
        }
        val folderBtn = TextView(context).apply {
          text = "Choose Folder"
          setTextColor(p.textPrimary)
          setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.8f)
          typeface = TypefaceMedium
          gravity = Gravity.CENTER
          setPadding(context.dp(14f), context.dp(9f), context.dp(14f), context.dp(9f))
          background = withRipple(roundRect(p.chipInactiveBg, context.dpF(10f), p.chipInactiveBorder, stroke1), p.ripple)
          isClickable = true
          attachPressScale(0.96f)
          setOnClickListener {
            triggerHaptic(HapticFeedbackConstants.CLOCK_TICK)
            onAddLinkedFolder()
          }
        }
        btnRow.addView(allowBtn)
        btnRow.addView(
          folderBtn,
          LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            marginStart = context.dp(8f)
          },
        )
        addView(
          btnRow,
          LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = context.dp(13f)
          },
        )
      }
      bodyContainer.addView(
        permCard,
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
          bottomMargin = context.dp(16f)
        },
      )
    }

    // 2. Active Category Breadcrumb (when user drilled into a format shelf like PDF Documents)
    val activeCat = deviceCategoryFilter
    if (activeCat != null) {
      val backRow = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(context.dp(10f), context.dp(7f), context.dp(12f), context.dp(7f))
        background = withRipple(roundRect(p.cardSurface, context.dpF(10f), p.cardBorder, stroke1), p.ripple)
        isClickable = true
        attachPressScale(0.97f)
        setOnClickListener {
          triggerHaptic(HapticFeedbackConstants.CLOCK_TICK)
          deviceCategoryFilter = null
          visibleDeviceLimit = 80
          onNavStateChanged()
          rebuildView()
        }
        val backIcon = VectorIconView(context, IconKind.ARROW_LEFT, p.textSecondary)
        addView(backIcon, LinearLayout.LayoutParams(context.dp(15f), context.dp(15f)))
        val lbl = TextView(context).apply {
          text = "All Files  ·  ${activeCat.displayName}"
          setTextColor(p.textPrimary)
          setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.6f)
          typeface = TypefaceMediumBold
        }
        addView(
          lbl,
          LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            marginStart = context.dp(7f)
          },
        )
      }
      bodyContainer.addView(
        backRow,
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
          bottomMargin = context.dp(14f)
        },
      )
    }

    // 3. Scanning Progress Indicator
    if (isScanningDevice && deviceDocs.isEmpty()) {
      val scanRow = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = roundRect(p.cardSurface, cardRadius, p.cardBorder, stroke1)
        setPadding(context.dp(16f), context.dp(16f), context.dp(16f), context.dp(16f))
        addView(SpinnerView(context, strokeDp = 2.2f), LinearLayout.LayoutParams(context.dp(20f), context.dp(20f)))
        val lbl = TextView(context).apply {
          text = "Scanning device documents…"
          setTextColor(p.textSecondary)
          setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
          typeface = TypefaceMedium
        }
        addView(
          lbl,
          LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            marginStart = context.dp(12f)
          },
        )
      }
      bodyContainer.addView(scanRow)
      return
    }

    // 4. BY FORMAT Shelf (single-pass O(N) counting instead of 6x linear scans)
    val useDeviceCounts = deviceDocs.isNotEmpty() || hasFullStorageAccess
    if (!hasAnyFilter) {
      addSectionLabel("BY FORMAT", p, topMarginDp = 2f)
      val catCounts = IntArray(FolderCategory.entries.size)
      if (useDeviceCounts) {
        for (doc in deviceDocs) {
          catCounts[FolderCategory.fromExtension(doc.extension).ordinal]++
        }
      } else {
        for (item in recents) {
          catCounts[FolderCategory.fromExtension(item.extension).ordinal]++
        }
      }
      val otherCount = catCounts[FolderCategory.OTHER.ordinal]
      val categories = if (otherCount > 0) FolderCategory.primaryFolders + FolderCategory.OTHER else FolderCategory.primaryFolders
      val iconSizePx = context.dp(40f)
      val card = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        background = roundRect(p.cardSurface, cardRadius, p.cardBorder, stroke1)
        clipRoundRect(cardRadius)
      }

      for ((idx, category) in categories.withIndex()) {
        val count = catCounts[category.ordinal]
        if (idx > 0) {
          val div = View(context).apply { setBackgroundColor(p.divider) }
          card.addView(
            div,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dividerH).apply {
              marginStart = context.dp(68f)
              marginEnd = context.dp(16f)
            },
          )
        }
        val row = LinearLayout(context).apply {
          orientation = LinearLayout.HORIZONTAL
          gravity = Gravity.CENTER_VERTICAL
          background = withRipple(roundRect(Color.TRANSPARENT, 0f), p.ripple)
          setPadding(context.dp(14f), context.dp(11.5f), context.dp(16f), context.dp(11.5f))
          isClickable = true
          setOnClickListener {
            triggerHaptic(HapticFeedbackConstants.CLOCK_TICK)
            if (deviceDocs.isNotEmpty()) {
              deviceCategoryFilter = category
              deviceFolderFilter = null
              visibleDeviceLimit = 80
              onNavStateChanged()
              rebuildView()
              scrollView.scrollTo(0, 0)
            } else {
              formatFilter = category.key
              statusFilter = StatusFilter.ALL
              selectTab(HomeTab.RECENTS)
            }
          }

          val iconBadge = FolderCategoryIconView(context, category, iconTheme)
          addView(iconBadge, LinearLayout.LayoutParams(iconSizePx, iconSizePx))

          val titleTv = TextView(context).apply {
            text = category.displayName
            setTextColor(p.textPrimary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.4f)
            typeface = TypefaceMedium
          }
          addView(
            titleTv,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
              marginStart = context.dp(14f)
            },
          )

          val countTv = TextView(context).apply {
            text = if (count == 1) "1 file" else "$count files"
            setTextColor(p.textMuted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.2f)
            fontFeatureSettings = "tnum"
          }
          addView(countTv)
        }
        card.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
      }
      bodyContainer.addView(card)
    }

    if (deviceDocs.isEmpty()) {
      if (hasFullStorageAccess || prefs.linkedFolderUris.isNotEmpty()) {
        val emptyWrap = LinearLayout(context).apply {
          orientation = LinearLayout.VERTICAL
          setPadding(0, context.dp(18f), 0, 0)
          addView(buildQuietPaperNotice("No supported documents found on device storage.", p, stroke1))
        }
        bodyContainer.addView(emptyWrap)
      }
      return
    }

    // 5. Horizontal Storage Folder Chips (skipped while typing search to keep keystrokes instant)
    val folderCounts = if (q.isEmpty()) {
      DeviceDocumentScanner.extractFolderCounts(
        if (activeCat != null) deviceDocs.filter { FolderCategory.fromExtension(it.extension) == activeCat } else deviceDocs,
      )
    } else {
      emptyList()
    }
    if (folderCounts.isNotEmpty()) {
      addSectionLabel("FOLDERS", p, topMarginDp = if (hasAnyFilter) 2f else 18f)
      val chipRow = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
      }
      val chipGap = context.dp(7f)

      fun addFolderChip(label: String, selected: Boolean, isAction: Boolean = false, onTap: () -> Unit) {
        val tv = TextView(context).apply {
          text = label
          setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.2f)
          typeface = if (selected || isAction) TypefaceMediumBold else TypefaceMedium
          setTextColor(
            when {
              selected -> Color.WHITE
              isAction -> p.garnetAccent
              else -> p.chipInactiveText
            },
          )
          setPadding(context.dp(12f), context.dp(6.5f), context.dp(12f), context.dp(6.5f))
          background = withRipple(
            roundRect(
              when {
                selected -> p.garnetAccent
                isAction -> p.dockActiveBg
                else -> p.chipInactiveBg
              },
              context.dpF(10f),
              if (selected || isAction) Color.TRANSPARENT else p.chipInactiveBorder,
              stroke1,
            ),
            if (selected) 0x2CFFFFFF else p.ripple,
          )
          isClickable = true
          attachPressScale(0.96f)
          setOnClickListener {
            triggerHaptic(HapticFeedbackConstants.CLOCK_TICK)
            onTap()
          }
        }
        chipRow.addView(
          tv,
          LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            if (chipRow.childCount > 0) marginStart = chipGap
          },
        )
      }

      val totalInScope = folderCounts.sumOf { it.second }
      addFolderChip("All ($totalInScope)", selected = deviceFolderFilter == null) {
        if (deviceFolderFilter != null) {
          deviceFolderFilter = null
          visibleDeviceLimit = 80
          onNavStateChanged()
          rebuildView()
        }
      }
      for ((fname, fcount) in folderCounts.take(12)) {
        addFolderChip("$fname ($fcount)", selected = deviceFolderFilter.equals(fname, ignoreCase = true)) {
          deviceFolderFilter = if (deviceFolderFilter.equals(fname, ignoreCase = true)) null else fname
          visibleDeviceLimit = 80
          onNavStateChanged()
          rebuildView()
        }
      }
      addFolderChip("+ Folder", selected = false, isAction = true) {
        onAddLinkedFolder()
      }

      val folderScroll = HorizontalScrollView(context).apply {
        isHorizontalScrollBarEnabled = false
        clipToPadding = false
        addView(chipRow, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
      }
      bodyContainer.addView(
        folderScroll,
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
          bottomMargin = context.dp(16f)
        },
      )
    }

    // 6. Filtered & Sorted Device Documents List
    val filtered = DeviceDocumentScanner.filterAndSort(
      docs = deviceDocs,
      categoryFilter = deviceCategoryFilter,
      folderFilter = deviceFolderFilter,
      query = q,
      sort = deviceSortOrder,
    )

    val listHeaderRow = LinearLayout(context).apply {
      orientation = LinearLayout.HORIZONTAL
      gravity = Gravity.CENTER_VERTICAL
    }
    val listHdrLabel = TextView(context).apply {
      val prefix = when {
        q.isNotEmpty() -> "RESULTS"
        deviceFolderFilter != null -> deviceFolderFilter?.uppercase(Locale.ROOT) ?: "FOLDER"
        activeCat != null -> activeCat.displayName.uppercase(Locale.ROOT)
        else -> "ALL DOCUMENTS"
      }
      text = if (isScanningDevice) "$prefix  ·  ${filtered.size}  ·  Scanning…" else "$prefix  ·  ${filtered.size}"
      setTextColor(p.textMuted)
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
      typeface = TypefaceMediumBold
      letterSpacing = 0.06f
      fontFeatureSettings = "tnum"
    }
    listHeaderRow.addView(
      listHdrLabel,
      LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
        marginStart = context.dp(3f)
      },
    )

    val sortBtn = LinearLayout(context).apply {
      orientation = LinearLayout.HORIZONTAL
      gravity = Gravity.CENTER_VERTICAL
      setPadding(context.dp(10f), context.dp(5f), context.dp(8f), context.dp(5f))
      background = withRipple(roundRect(p.chipInactiveBg, context.dpF(10f), p.chipInactiveBorder, stroke1), p.ripple)
      isClickable = true
      attachPressScale(0.96f)
      addView(
        TextView(context).apply {
          text = deviceSortOrder.label
          setTextColor(p.textSecondary)
          setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.8f)
          typeface = TypefaceMedium
        },
      )
      addView(
        VectorIconView(context, IconKind.CHEVRON_DOWN, p.textSecondary),
        LinearLayout.LayoutParams(context.dp(12.5f), context.dp(12.5f)).apply {
          marginStart = context.dp(3f)
        },
      )
      setOnClickListener { anchor ->
        triggerHaptic(HapticFeedbackConstants.CLOCK_TICK)
        showDeviceSortMenu(anchor)
      }
    }
    listHeaderRow.addView(sortBtn)
    bodyContainer.addView(
      listHeaderRow,
      LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
        topMargin = context.dp(2f)
        bottomMargin = context.dp(9f)
      },
    )

    if (filtered.isEmpty()) {
      val msg = if (q.isNotEmpty()) "No files match \"$searchQuery\"" else "No files in this folder"
      bodyContainer.addView(
        buildQuietPaperNotice(msg, p, stroke1, showReset = hasAnyFilter),
      )
      return
    }

    val shown = filtered.take(visibleDeviceLimit)
    val filesCard = LinearLayout(context).apply {
      orientation = LinearLayout.VERTICAL
      background = roundRect(p.cardSurface, cardRadius, p.cardBorder, stroke1)
      clipRoundRect(cardRadius)
    }

    for ((idx, doc) in shown.withIndex()) {
      if (idx > 0) {
        val div = View(context).apply { setBackgroundColor(p.divider) }
        filesCard.addView(
          div,
          LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dividerH).apply {
            marginStart = context.dp(70f)
            marginEnd = context.dp(16f)
          },
        )
      }
      filesCard.addView(buildDeviceDocumentRow(doc, nowMs, p, iconTheme))
    }
    bodyContainer.addView(filesCard)

    val remaining = filtered.size - shown.size
    if (remaining > 0) {
      val moreBtn = TextView(context).apply {
        text = "Show more ($remaining remaining)"
        setTextColor(p.garnetAccent)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.8f)
        typeface = TypefaceMediumBold
        gravity = Gravity.CENTER
        setPadding(context.dp(16f), context.dp(11f), context.dp(16f), context.dp(11f))
        background = withRipple(roundRect(p.cardSurface, context.dpF(12f), p.cardBorder, stroke1), p.ripple)
        isClickable = true
        attachPressScale(0.97f)
        setOnClickListener {
          triggerHaptic(HapticFeedbackConstants.CLOCK_TICK)
          visibleDeviceLimit += 80
          rebuildView()
        }
      }
      bodyContainer.addView(
        moreBtn,
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
          topMargin = context.dp(12f)
        },
      )
    }
  }

  private fun buildDeviceDocumentRow(
    doc: DeviceDocument,
    nowMs: Long,
    p: PaperHomePalette,
    iconTheme: FolderSurfaceTheme,
  ): LinearLayout {
    val saved = findMatchingRecent(doc)
    val isSlides = isSlideDeckExtension(doc.extension)
    val subText = buildString {
      if (saved != null && isPaginatedExtension(saved.extension) && saved.totalPages > 0 && saved.pageIndex > 0) {
        val unit = if (isSlides) "Slide" else "Page"
        append("$unit ${saved.pageIndex + 1} of ${saved.totalPages}")
        append("  ·  ").append(doc.folderName)
      } else {
        append(doc.folderName)
        if (doc.sizeBytes > 0L) {
          append("  ·  ").append(CacheStorageHelper.formatByteSize(doc.sizeBytes))
        }
      }
      val rel = formatRelativeTime(doc.lastModifiedMs, nowMs)
      if (rel.isNotEmpty()) append("  ·  ").append(rel)
    }
    val category = FolderCategory.fromExtension(doc.extension)

    return LinearLayout(context).apply {
      orientation = LinearLayout.HORIZONTAL
      gravity = Gravity.CENTER_VERTICAL
      background = withRipple(roundRect(Color.TRANSPARENT, 0f), p.ripple)
      setPadding(context.dp(14f), context.dp(12f), context.dp(8f), context.dp(12f))
      isClickable = true
      isLongClickable = true
      isHapticFeedbackEnabled = AppHaptics.enabled
      setOnClickListener {
        openDeviceOrMatchingRecent(doc)
      }
      setOnLongClickListener {
        triggerHaptic(HapticFeedbackConstants.LONG_PRESS)
        toggleStarForDeviceDoc(doc)
        true
      }

      val iconBadge = FolderCategoryIconView(context, category, iconTheme)
      addView(iconBadge, LinearLayout.LayoutParams(context.dp(42f), context.dp(42f)))

      val textCol = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
      val titleTv = TextView(context).apply {
        text = stripKnownExtension(doc.displayName, doc.extension)
        setTextColor(p.textPrimary)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.2f)
        typeface = TypefaceMedium
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
      }
      if (saved?.pinned == true) {
        val titleRow = LinearLayout(context).apply {
          orientation = LinearLayout.HORIZONTAL
          gravity = Gravity.CENTER_VERTICAL
          addView(titleTv, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
          addView(
            VectorIconView(context, IconKind.STAR_FILLED, p.garnetAccent),
            LinearLayout.LayoutParams(context.dp(12.5f), context.dp(12.5f)).apply {
              marginStart = context.dp(6f)
            },
          )
        }
        textCol.addView(titleRow, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
      } else {
        textCol.addView(titleTv)
      }

      val subTv = TextView(context).apply {
        text = subText
        setTextColor(p.textSecondary)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.6f)
        fontFeatureSettings = "tnum"
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
      }
      textCol.addView(
        subTv,
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
          topMargin = context.dp(2.5f)
        },
      )

      if (saved != null && isPaginatedExtension(saved.extension) && saved.totalPages > 1 && saved.pageIndex > 0) {
        val frac = ((saved.pageIndex + 1).toFloat() / saved.totalPages.toFloat()).coerceIn(0.04f, 1f)
        textCol.addView(
          buildMiniProgressBar(p, frac),
          LinearLayout.LayoutParams(context.dp(86f), context.dp(2f).coerceAtLeast(2)).apply {
            topMargin = context.dp(5f)
          },
        )
      }

      addView(
        textCol,
        LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
          marginStart = context.dp(14f)
        },
      )

      val moreBtn = FrameLayout(context).apply {
        background = withRipple(roundRect(Color.TRANSPARENT, context.dpF(18f)), p.ripple)
        isClickable = true
        contentDescription = "File options"
        setOnClickListener { anchor ->
          triggerHaptic(HapticFeedbackConstants.CLOCK_TICK)
          showDeviceDocumentOptionsMenu(anchor, doc)
        }
        val icon = VectorIconView(context, IconKind.MORE_VERT, p.textMuted)
        addView(icon, LayoutParams(context.dp(17f), context.dp(17f), Gravity.CENTER))
      }
      addView(moreBtn, LinearLayout.LayoutParams(context.dp(36f), context.dp(36f)))
    }
  }

  /**
   * "Settings" Tab — High-end 4-card Control Deck backed by immutable [ReaderPrefs]:
   * 1. APPEARANCE (Library Theme, tactile Default Reading Mode swatches, Auto-Dark at Night)
   * 2. READING (Default PDF Layout, Paper Auto-Trim, Keep Screen Awake, Office & Text Size)
   * 3. STORAGE & HISTORY (Keep Recent Documents, live Cover & Temp Cache, Clear History sheet)
   * 4. ABOUT (RH-Reader v8.8 + C11 NEON status badge + Jasim Ashabja credit + Engine Info sheet)
   */
  private fun rebuildSettingsBody(p: PaperHomePalette, stroke1: Int) {
    bodyContainer.removeAllViews()
    cacheSizeLabelView = null
    val cardRadius = context.dpF(14f)
    val dividerH = context.dp(1f).coerceAtLeast(1)

    fun newSectionCard(): LinearLayout =
      LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        background = roundRect(p.cardSurface, cardRadius, p.cardBorder, stroke1)
        clipRoundRect(cardRadius)
      }

    fun addCardDivider(card: LinearLayout) {
      val div = View(context).apply { setBackgroundColor(p.divider) }
      card.addView(
        div,
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dividerH).apply {
          marginStart = context.dp(16f)
          marginEnd = context.dp(16f)
        },
      )
    }

    fun <T> buildSegmentedPillRow(
      options: List<Pair<T, String>>,
      selectedValue: T,
      onSelect: (T) -> Unit,
    ): LinearLayout {
      val row = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
      }
      val gap = context.dp(7f)
      for ((idx, pair) in options.withIndex()) {
        val (value, label) = pair
        val selected = value == selectedValue
        val pill = TextView(context).apply {
          text = label
          setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.2f)
          typeface = if (selected) TypefaceMediumBold else TypefaceMedium
          setTextColor(if (selected) Color.WHITE else p.chipInactiveText)
          gravity = Gravity.CENTER
          setPadding(context.dp(10f), context.dp(7f), context.dp(10f), context.dp(7f))
          background = withRipple(
            roundRect(
              if (selected) p.garnetAccent else p.chipInactiveBg,
              context.dpF(10f),
              if (selected) Color.TRANSPARENT else p.chipInactiveBorder,
              stroke1,
            ),
            if (selected) 0x33FFFFFF else p.ripple,
          )
          isClickable = true
          attachPressScale(0.95f)
          setOnClickListener {
            if (value != selectedValue) {
              triggerHaptic(HapticFeedbackConstants.CLOCK_TICK)
              onSelect(value)
            }
          }
        }
        row.addView(
          pill,
          LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            if (idx > 0) marginStart = gap
          },
        )
      }
      return row
    }

    fun buildSwitchRow(
      title: String,
      subtitle: String,
      checked: Boolean,
      enabled: Boolean = true,
      onChanged: (Boolean) -> Unit,
    ): LinearLayout {
      val sw = PaperSwitchView(
        context = context,
        initialChecked = checked,
        activeTrackColor = p.garnetAccent,
        inactiveTrackColor = if (darkTheme) 0xFF2B2622.toInt() else 0xFFE6DED3.toInt(),
        thumbColor = 0xFFFFFDF9.toInt(),
        borderColor = p.chipInactiveBorder,
      )
      val row = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(context.dp(16f), context.dp(13f), context.dp(16f), context.dp(13f))
        alpha = if (enabled) 1f else 0.45f
        background = if (enabled) withRipple(roundRect(Color.TRANSPARENT, 0f), p.ripple) else null
        isClickable = enabled

        val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val t = TextView(context).apply {
          text = title
          setTextColor(p.textPrimary)
          setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.2f)
          typeface = TypefaceMedium
        }
        val s = TextView(context).apply {
          text = subtitle
          setTextColor(p.textSecondary)
          setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.8f)
        }
        col.addView(t)
        col.addView(
          s,
          LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = context.dp(2f)
          },
        )
        addView(
          col,
          LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = context.dp(12f)
          },
        )
        addView(sw, LinearLayout.LayoutParams(context.dp(42f), context.dp(24f)))
      }
      if (enabled) {
        row.setOnClickListener {
          val next = sw.toggleAnimated()
          onChanged(next)
          row.triggerHaptic(HapticFeedbackConstants.CLOCK_TICK)
        }
      }
      return row
    }

    // ==================== CARD 1: APPEARANCE ====================
    addSectionLabel("APPEARANCE", p, topMarginDp = 2f)
    val appearanceCard = newSectionCard()

    // 1.1 Library Theme (System · Paper · Espresso)
    val libThemeRow = LinearLayout(context).apply {
      orientation = LinearLayout.VERTICAL
      setPadding(context.dp(16f), context.dp(14f), context.dp(16f), context.dp(14f))
      addView(
        TextView(context).apply {
          text = "Library Theme"
          setTextColor(p.textPrimary)
          setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.2f)
          typeface = TypefaceMedium
        },
      )
      addView(
        buildSegmentedPillRow(
          options = listOf(
            LibraryTheme.SYSTEM to "System",
            LibraryTheme.PAPER to "Paper",
            LibraryTheme.ESPRESSO to "Espresso",
          ),
          selectedValue = prefs.libraryTheme,
          onSelect = { nextTheme ->
            onUpdatePrefs(true) { it.copy(libraryTheme = nextTheme) }
          },
        ),
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
          topMargin = context.dp(10f)
        },
      )
    }
    appearanceCard.addView(libThemeRow)
    addCardDivider(appearanceCard)

    // 1.2 Default Reading Mode (3 tactile Canvas page swatches)
    val defaultModeRow = LinearLayout(context).apply {
      orientation = LinearLayout.VERTICAL
      setPadding(context.dp(16f), context.dp(14f), context.dp(16f), context.dp(14f))
      addView(
        TextView(context).apply {
          text = "Default Reading Mode"
          setTextColor(p.textPrimary)
          setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.2f)
          typeface = TypefaceMedium
        },
      )
      val swatchRow = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
      }
      val swatches = listOf(
        ReadingMode.WHITE to "White",
        ReadingMode.PAPER to "Paper",
        ReadingMode.DARK to "Dark",
      )
      val swatchGap = context.dp(10f)
      for ((idx, pair) in swatches.withIndex()) {
        val (mode, lbl) = pair
        val swView = ReadingModeSwatchView(
          context = context,
          mode = mode,
          label = lbl,
          active = prefs.defaultReadingMode == mode,
          accentColor = p.garnetAccent,
          inactiveBorderColor = p.chipInactiveBorder,
          activeLabelColor = p.textPrimary,
          inactiveLabelColor = p.textSecondary,
          onSelected = {
            if (prefs.defaultReadingMode != mode) {
              onUpdatePrefs(true) { it.copy(defaultReadingMode = mode) }
            }
          },
        )
        swatchRow.addView(
          swView,
          LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            if (idx > 0) marginStart = swatchGap
          },
        )
      }
      addView(
        swatchRow,
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
          topMargin = context.dp(11f)
        },
      )
    }
    appearanceCard.addView(defaultModeRow)
    addCardDivider(appearanceCard)

    // 1.3 Auto-Dark at Night (disabled & dimmed at 0.45f when Default Reading Mode is Dark)
    val autoDarkEnabled = prefs.defaultReadingMode != ReadingMode.DARK
    appearanceCard.addView(
      buildSwitchRow(
        title = "Auto-Dark at Night",
        subtitle = "Use Smart Dark when system dark theme is active",
        checked = prefs.autoDarkAtNight,
        enabled = autoDarkEnabled,
        onChanged = { next ->
          onUpdatePrefs(false) { it.copy(autoDarkAtNight = next) }
        },
      ),
    )
    bodyContainer.addView(appearanceCard)

    // ==================== CARD 2: READING ====================
    addSectionLabel("READING", p, topMarginDp = 18f)
    val readingCard = newSectionCard()

    // 2.1 Default PDF Layout (Continuous · Single Page)
    val pdfLayoutRow = LinearLayout(context).apply {
      orientation = LinearLayout.VERTICAL
      setPadding(context.dp(16f), context.dp(14f), context.dp(16f), context.dp(14f))
      addView(
        TextView(context).apply {
          text = "Default PDF Layout"
          setTextColor(p.textPrimary)
          setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.2f)
          typeface = TypefaceMedium
        },
      )
      addView(
        buildSegmentedPillRow(
          options = listOf(
            PdfLayoutDefault.CONTINUOUS to "Continuous",
            PdfLayoutDefault.SINGLE_PAGE to "Single Page",
          ),
          selectedValue = prefs.defaultPdfLayout,
          onSelect = { nextLayout ->
            onUpdatePrefs(true) { it.copy(defaultPdfLayout = nextLayout) }
          },
        ),
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
          topMargin = context.dp(10f)
        },
      )
    }
    readingCard.addView(pdfLayoutRow)
    addCardDivider(readingCard)

    // 2.2 Paper Mode Auto-Trim
    readingCard.addView(
      buildSwitchRow(
        title = "Paper Mode Auto-Trim",
        subtitle = "Crop outer margins in Paper Mode",
        checked = prefs.paperAutoTrim,
        onChanged = { next ->
          onUpdatePrefs(false) { it.copy(paperAutoTrim = next) }
        },
      ),
    )
    addCardDivider(readingCard)

    // 2.3 Keep Screen Awake
    readingCard.addView(
      buildSwitchRow(
        title = "Keep Screen Awake",
        subtitle = "Prevent screen sleep while reading",
        checked = prefs.keepScreenAwake,
        onChanged = { next ->
          onUpdatePrefs(false) { it.copy(keepScreenAwake = next) }
        },
      ),
    )
    addCardDivider(readingCard)

    // 2.4 Haptic Feedback
    readingCard.addView(
      buildSwitchRow(
        title = "Haptic Feedback",
        subtitle = "Subtle vibration on taps, swipes, and controls",
        checked = prefs.hapticFeedback,
        onChanged = { next ->
          onUpdatePrefs(false) { it.copy(hapticFeedback = next) }
        },
      ),
    )
    addCardDivider(readingCard)

    // 2.4 Office & Text Size (90% · 100% · 115% · 130%)
    val officeSizeRow = LinearLayout(context).apply {
      orientation = LinearLayout.VERTICAL
      setPadding(context.dp(16f), context.dp(14f), context.dp(16f), context.dp(14f))
      addView(
        TextView(context).apply {
          text = "Office & Text Size"
          setTextColor(p.textPrimary)
          setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.2f)
          typeface = TypefaceMedium
        },
      )
      addView(
        buildSegmentedPillRow(
          options = listOf(90 to "90%", 100 to "100%", 115 to "115%", 130 to "130%"),
          selectedValue = prefs.officeTextScale,
          onSelect = { nextScale ->
            onUpdatePrefs(true) { it.copy(officeTextScale = nextScale) }
          },
        ),
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
          topMargin = context.dp(10f)
        },
      )
    }
    readingCard.addView(officeSizeRow)
    bodyContainer.addView(readingCard)

    // ==================== CARD 3: STORAGE & HISTORY ====================
    addSectionLabel("STORAGE & HISTORY", p, topMarginDp = 18f)
    val storageCard = newSectionCard()

    // 3.1 Keep Recent Documents (5 · 10 · 20 · 50 · All)
    val keepRecentsRow = LinearLayout(context).apply {
      orientation = LinearLayout.VERTICAL
      setPadding(context.dp(16f), context.dp(14f), context.dp(16f), context.dp(14f))
      addView(
        TextView(context).apply {
          text = "Keep Recent Documents"
          setTextColor(p.textPrimary)
          setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.2f)
          typeface = TypefaceMedium
        },
      )
      addView(
        buildSegmentedPillRow(
          options = listOf(
            5 to "5",
            10 to "10",
            20 to "20",
            50 to "50",
            ReaderPrefs.ALL_RECENT_LIMIT to "All",
          ),
          selectedValue = prefs.recentLimit,
          onSelect = { nextLimit ->
            onUpdatePrefs(true) { it.copy(recentLimit = nextLimit) }
            if (nextLimit > 0) {
              onTrimRecentLimit(nextLimit) { removed ->
                val msg = if (removed > 0) {
                  "Keeping last $nextLimit · Removed $removed older"
                } else {
                  "Keeping last $nextLimit files"
                }
                showGlassToast(msg, durationMs = 1700L)
              }
            } else {
              showGlassToast("Keeping all files", durationMs = 1500L)
            }
          },
        ),
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
          topMargin = context.dp(10f)
        },
      )
    }
    storageCard.addView(keepRecentsRow)
    addCardDivider(storageCard)

    // 3.1b Linked Folders (manage SAF folders added to Files tab)
    val linkedList = prefs.linkedFolderUris.toList().sorted()
    val linkedRow = LinearLayout(context).apply {
      orientation = LinearLayout.HORIZONTAL
      gravity = Gravity.CENTER_VERTICAL
      setPadding(context.dp(16f), context.dp(13f), context.dp(16f), context.dp(13f))

      val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
      col.addView(
        TextView(context).apply {
          text = "Linked Folders"
          setTextColor(p.textPrimary)
          setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.2f)
          typeface = TypefaceMedium
        },
      )
      col.addView(
        TextView(context).apply {
          text = when {
            linkedList.isEmpty() -> if (hasFullStorageAccess) "All device storage active" else "None linked"
            linkedList.size == 1 -> "1 extra folder linked"
            else -> "${linkedList.size} extra folders linked"
          }
          setTextColor(p.textSecondary)
          setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.8f)
          fontFeatureSettings = "tnum"
        },
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
          topMargin = context.dp(2f)
        },
      )
      addView(
        col,
        LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
          marginEnd = context.dp(12f)
        },
      )

      val manageBtn = TextView(context).apply {
        text = if (linkedList.isEmpty()) "Add" else "Manage"
        setTextColor(p.chipInactiveText)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.2f)
        typeface = TypefaceMediumBold
        setPadding(context.dp(14f), context.dp(6.5f), context.dp(14f), context.dp(6.5f))
        background = withRipple(roundRect(p.chipInactiveBg, context.dpF(10f), p.chipInactiveBorder, stroke1), p.ripple)
        isClickable = true
        attachPressScale(0.94f)
        setOnClickListener {
          triggerHaptic(HapticFeedbackConstants.CLOCK_TICK)
          if (linkedList.isEmpty()) {
            onAddLinkedFolder()
          } else {
            val sheet = ensureSettingsSheet()
            sheet.showLinkedFoldersSheet(
              dark = darkTheme,
              linkedUris = linkedList,
              onAddFolder = { onAddLinkedFolder() },
              onUnlinkFolder = { uriToRemove ->
                onRemoveLinkedFolder(uriToRemove)
                showGlassToast("Folder removed", durationMs = 1600L)
              },
            )
            onNavStateChanged()
          }
        }
      }
      addView(manageBtn)
    }
    storageCard.addView(linkedRow)
    addCardDivider(storageCard)

    // 3.2 Cover & Temp Cache (live async byte footprint + compact Clear pill)
    val cacheSizeTv = TextView(context).apply {
      text = cachedFootprintBytes?.let { CacheStorageHelper.formatByteSize(it) } ?: "Calculating…"
      setTextColor(p.textSecondary)
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.8f)
      fontFeatureSettings = "tnum"
    }
    cacheSizeLabelView = cacheSizeTv
    val cacheRow = LinearLayout(context).apply {
      orientation = LinearLayout.HORIZONTAL
      gravity = Gravity.CENTER_VERTICAL
      setPadding(context.dp(16f), context.dp(13f), context.dp(16f), context.dp(13f))

      val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
      col.addView(
        TextView(context).apply {
          text = "Cover & Temp Cache"
          setTextColor(p.textPrimary)
          setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.2f)
          typeface = TypefaceMedium
        },
      )
      col.addView(
        cacheSizeTv,
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
          topMargin = context.dp(2f)
        },
      )
      addView(
        col,
        LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
          marginEnd = context.dp(12f)
        },
      )

      val clearCacheBtn = TextView(context).apply {
        text = "Clear"
        setTextColor(p.chipInactiveText)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.2f)
        typeface = TypefaceMediumBold
        setPadding(context.dp(14f), context.dp(6.5f), context.dp(14f), context.dp(6.5f))
        background = withRipple(roundRect(p.chipInactiveBg, context.dpF(10f), p.chipInactiveBorder, stroke1), p.ripple)
        isClickable = true
        attachPressScale(0.94f)
        setOnClickListener {
          triggerHaptic(HapticFeedbackConstants.CLOCK_TICK)
          onClearCoverAndTempCache { freed ->
            cachedFootprintBytes = 0L
            cacheSizeLabelView?.text = CacheStorageHelper.formatByteSize(0L)
            val msg = if (freed > 0L) "Cleared ${CacheStorageHelper.formatByteSize(freed)} cache" else "Cache is already clean"
            showGlassToast(msg, durationMs = 1600L)
          }
        }
      }
      addView(clearCacheBtn)
    }
    storageCard.addView(cacheRow)
    addCardDivider(storageCard)

    // 3.3 Clear Reading History (destructive #6D1226 action row with leading trash icon -> Confirmation Bottom Sheet)
    val hasHistory = recents.isNotEmpty()
    val clearHistRow = LinearLayout(context).apply {
      orientation = LinearLayout.HORIZONTAL
      gravity = Gravity.CENTER_VERTICAL
      alpha = if (hasHistory) 1f else 0.45f
      background = if (hasHistory) withRipple(roundRect(Color.TRANSPARENT, 0f), p.ripple) else null
      setPadding(context.dp(16f), context.dp(13f), context.dp(16f), context.dp(13f))
      isClickable = hasHistory
      if (hasHistory) {
        setOnClickListener {
          triggerHaptic(HapticFeedbackConstants.CLOCK_TICK)
          onQueryDbStats { stats ->
            if (!isAttachedToWindow || activeTab != HomeTab.SETTINGS) return@onQueryDbStats
            if (stats.recentCount == 0) {
              showGlassToast("Reading history is already empty", durationMs = 1500L)
              return@onQueryDbStats
            }
            val sheet = ensureSettingsSheet()
            sheet.showClearHistoryDialog(dark = darkTheme, stats = stats) { includeStarred ->
              setToastVisible(false)
              onClearHistory(includeStarred) { removed ->
                val msg = when {
                  removed <= 0 -> "Nothing to clear"
                  includeStarred -> "Cleared all reading history"
                  else -> "Cleared $removed recent items (starred kept)"
                }
                showGlassToast(msg, durationMs = 1800L)
              }
            }
            onNavStateChanged()
          }
        }
      }

      val tIcon = VectorIconView(context, IconKind.TRASH, p.garnetAccent)
      addView(tIcon, LinearLayout.LayoutParams(context.dp(18f), context.dp(18f)))

      val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
      col.addView(
        TextView(context).apply {
          text = "Clear Reading History"
          setTextColor(p.garnetAccent)
          setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.2f)
          typeface = TypefaceMediumBold
        },
      )
      col.addView(
        TextView(context).apply {
          text = "Keeps starred files and bookmarks"
          setTextColor(p.textSecondary)
          setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.8f)
        },
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
          topMargin = context.dp(2f)
        },
      )
      addView(
        col,
        LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
          marginStart = context.dp(12f)
        },
      )
    }
    storageCard.addView(clearHistRow)
    bodyContainer.addView(storageCard)

    // ==================== CARD 4: ABOUT ====================
    addSectionLabel("ABOUT", p, topMarginDp = 18f)
    val aboutCard = newSectionCard()

    val nativeReady = NativeDarkMode.isAvailable
    val primaryAbi = Build.SUPPORTED_ABIS.firstOrNull() ?: "arm64-v8a"

    // 4.1 Identity Header (app mark + title + version + kernel badge; long-press copies build version)
    val identityRow = LinearLayout(context).apply {
      orientation = LinearLayout.HORIZONTAL
      gravity = Gravity.CENTER_VERTICAL
      background = withRipple(roundRect(Color.TRANSPARENT, 0f), p.ripple)
      setPadding(context.dp(16f), context.dp(15f), context.dp(16f), context.dp(15f))
      isClickable = true
      isLongClickable = true
      isHapticFeedbackEnabled = AppHaptics.enabled
      setOnClickListener {
        triggerHaptic(HapticFeedbackConstants.CLOCK_TICK)
        context.copyToClipboard("RH-Reader Version", "${AppBuildInfo.APP_NAME} ${AppBuildInfo.versionBuildDisplay}")
        showGlassToast("Copied ${AppBuildInfo.versionBuildDisplay}", durationMs = 1500L)
      }
      setOnLongClickListener {
        triggerHaptic(HapticFeedbackConstants.LONG_PRESS)
        context.copyToClipboard("RH-Reader Version", "${AppBuildInfo.APP_NAME} ${AppBuildInfo.versionBuildDisplay}")
        showGlassToast("Copied ${AppBuildInfo.versionBuildDisplay}", durationMs = 1500L)
        true
      }

      val logoMark = ImageView(context).apply {
        setImageResource(R.drawable.rh_logo)
        scaleType = ImageView.ScaleType.CENTER_CROP
        contentDescription = AppBuildInfo.APP_NAME
        clipRoundRect(context.dpF(11f))
      }
      addView(logoMark, LinearLayout.LayoutParams(context.dp(44f), context.dp(44f)))

      val infoCol = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
      val topLine = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
      }
      topLine.addView(
        TextView(context).apply {
          text = AppBuildInfo.APP_NAME
          setTextColor(p.textPrimary)
          setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.2f)
          typeface = TypefaceMediumBold
          letterSpacing = -0.015f
        },
      )
      topLine.addView(
        TextView(context).apply {
          text = AppBuildInfo.versionDisplay
          setTextColor(p.textMuted)
          setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.2f)
          typeface = TypefaceMedium
          fontFeatureSettings = "tnum"
        },
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
          marginStart = context.dp(7f)
        },
      )
      topLine.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))

      val badgeBg = if (darkTheme) 0x24E8DAC6 else 0x146D1226
      val badgeBorder = if (darkTheme) 0x2EE8DAC6 else 0x226D1226
      val badgeFg = if (darkTheme) 0xFFE8DAC6.toInt() else p.garnetAccent
      topLine.addView(
        TextView(context).apply {
          text = if (nativeReady) "C11 NEON" else "Kotlin"
          setTextColor(badgeFg)
          setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.2f)
          typeface = TypefaceMediumBold
          letterSpacing = 0.03f
          setPadding(context.dp(7.5f), context.dp(3f), context.dp(7.5f), context.dp(3f))
          background = roundRect(badgeBg, context.dpF(7f), badgeBorder, stroke1)
        },
      )
      infoCol.addView(topLine, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

      infoCol.addView(
        TextView(context).apply {
          text = "Offline document reader · ${AppBuildInfo.CREATOR}"
          setTextColor(p.textSecondary)
          setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.2f)
          maxLines = 1
          ellipsize = TextUtils.TruncateAt.END
        },
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
          topMargin = context.dp(2.5f)
        },
      )

      addView(
        infoCol,
        LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
          marginStart = context.dp(13f)
        },
      )
    }
    aboutCard.addView(identityRow)
    addCardDivider(aboutCard)

    fun buildAboutActionRow(title: String, subtitle: String, onClick: () -> Unit): LinearLayout =
      LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = withRipple(roundRect(Color.TRANSPARENT, 0f), p.ripple)
        setPadding(context.dp(16f), context.dp(12.5f), context.dp(14f), context.dp(12.5f))
        isClickable = true
        setOnClickListener {
          triggerHaptic(HapticFeedbackConstants.CLOCK_TICK)
          onClick()
        }

        val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        col.addView(
          TextView(context).apply {
            text = title
            setTextColor(p.textPrimary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = TypefaceMedium
          },
        )
        col.addView(
          TextView(context).apply {
            text = subtitle
            setTextColor(p.textSecondary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.8f)
            fontFeatureSettings = "tnum"
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
          },
          LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = context.dp(2f)
          },
        )
        addView(
          col,
          LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = context.dp(8f)
          },
        )
        addView(
          VectorIconView(context, IconKind.CHEVRON_RIGHT, p.textMuted),
          LinearLayout.LayoutParams(context.dp(16f), context.dp(16f)),
        )
      }

    // 4.2 Engine & Diagnostics row
    aboutCard.addView(
      buildAboutActionRow(
        title = "Engine & Diagnostics",
        subtitle = AppBuildInfo.formatEngineSummary(primaryAbi, nativeReady),
      ) {
        onQueryDbStats { stats ->
          if (!isAttachedToWindow || activeTab != HomeTab.SETTINGS) return@onQueryDbStats
          val sheet = ensureSettingsSheet()
          sheet.showEngineInfoSheet(
            dark = darkTheme,
            stats = stats,
            activePdfCacheBytes = onGetActivePdfCacheBytes(),
            coverAndTempBytes = cachedFootprintBytes ?: 0L,
            onCopied = { showGlassToast("Diagnostics copied", durationMs = 1500L) },
          )
          onNavStateChanged()
        }
      },
    )
    addCardDivider(aboutCard)

    // 4.3 Supported Formats row
    aboutCard.addView(
      buildAboutActionRow(
        title = "Supported Formats",
        subtitle = "${DocumentAccessHelper.SUPPORTED_EXTENSIONS.size} offline formats · PDF, Office, Slides & Notes",
      ) {
        val sheet = ensureSettingsSheet()
        sheet.showSupportedFormatsSheet(dark = darkTheme)
        onNavStateChanged()
      },
    )
    addCardDivider(aboutCard)

    // 4.4 Privacy & License row
    aboutCard.addView(
      buildAboutActionRow(
        title = "Privacy & License",
        subtitle = "100% offline · Zero trackers · ${AppBuildInfo.LICENSE_NAME}",
      ) {
        val sheet = ensureSettingsSheet()
        sheet.showPrivacyAndLicenseSheet(dark = darkTheme)
        onNavStateChanged()
      },
    )

    bodyContainer.addView(aboutCard)
  }

  private fun buildEmptyState(p: PaperHomePalette, starredEmpty: Boolean): LinearLayout =
    LinearLayout(context).apply {
      orientation = LinearLayout.VERTICAL
      gravity = Gravity.CENTER_HORIZONTAL
      setPadding(context.dp(20f), context.dp(72f), context.dp(20f), context.dp(28f))

      if (starredEmpty) {
        val star = VectorIconView(context, IconKind.STAR, p.garnetAccent)
        addView(star, LinearLayout.LayoutParams(context.dp(46f), context.dp(46f)))
      } else {
        val mark = ImageView(context).apply {
          setImageResource(R.drawable.rh_logo)
          scaleType = ImageView.ScaleType.CENTER_CROP
          contentDescription = "RH-Reader"
          clipRoundRect(context.dpF(16f))
        }
        addView(mark, LinearLayout.LayoutParams(context.dp(60f), context.dp(60f)))
      }

      val heading = TextView(context).apply {
        text = if (starredEmpty) "No starred files" else "No documents yet"
        setTextColor(p.textPrimary)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
        typeface = TypefaceMediumBold
        letterSpacing = -0.015f
      }
      addView(
        heading,
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
          topMargin = context.dp(18f)
        },
      )

      val caption = TextView(context).apply {
        text = if (starredEmpty) {
          "Star a file from its menu to keep it pinned here."
        } else {
          "Open PDF, Office, Slides, Markdown, or text files offline."
        }
        setTextColor(p.textSecondary)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
        gravity = Gravity.CENTER
        setLineSpacing(context.dpF(4f), 1f)
      }
      addView(
        caption,
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
          topMargin = context.dp(8f)
          marginStart = context.dp(12f)
          marginEnd = context.dp(12f)
        },
      )

      if (!starredEmpty) {
        val openBtn = LinearLayout(context).apply {
          orientation = LinearLayout.HORIZONTAL
          gravity = Gravity.CENTER
          setPadding(context.dp(22f), context.dp(13f), context.dp(24f), context.dp(13f))
          background = withRipple(roundRect(p.garnetAccent, context.dpF(12f)), 0x2CFFFFFF)
          isClickable = true
          attachPressScale(0.96f)
          setOnClickListener {
            triggerHaptic(HapticFeedbackConstants.CLOCK_TICK)
            hideKeyboard()
            onPickDocument()
          }

          val icon = VectorIconView(context, IconKind.PLUS, Color.WHITE)
          addView(icon, LinearLayout.LayoutParams(context.dp(18f), context.dp(18f)))

          val lbl = TextView(context).apply {
            text = "Open Document"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
            typeface = TypefaceMediumBold
          }
          addView(
            lbl,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
              marginStart = context.dp(8f)
            },
          )
        }
        addView(
          openBtn,
          LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = context.dp(24f)
          },
        )
      }
    }

  private fun buildQuietPaperNotice(
    text: String,
    p: PaperHomePalette,
    stroke1: Int,
    showReset: Boolean = false,
  ): LinearLayout =
    LinearLayout(context).apply {
      orientation = LinearLayout.VERTICAL
      gravity = Gravity.CENTER_HORIZONTAL
      setPadding(context.dp(18f), context.dp(26f), context.dp(18f), context.dp(24f))
      background = roundRect(p.cardSurface, context.dpF(14f), p.cardBorder, stroke1)

      val msgTv = TextView(context).apply {
        this.text = text
        setTextColor(p.textSecondary)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
        gravity = Gravity.CENTER
      }
      addView(msgTv)

      if (showReset) {
        val resetBtn = TextView(context).apply {
          this.text = "Show all"
          setTextColor(p.garnetAccent)
          setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.4f)
          typeface = TypefaceMediumBold
          setPadding(context.dp(16f), context.dp(7f), context.dp(16f), context.dp(7f))
          background = withRipple(roundRect(p.dockActiveBg, context.dpF(10f)), p.ripple)
          isClickable = true
          attachPressScale(0.95f)
          setOnClickListener {
            triggerHaptic(HapticFeedbackConstants.CLOCK_TICK)
            if (activeTab == HomeTab.FOLDERS) {
              deviceCategoryFilter = null
              deviceFolderFilter = null
              visibleDeviceLimit = 80
              onNavStateChanged()
            } else {
              statusFilter = StatusFilter.ALL
              formatFilter = "All"
            }
            if (searchExpanded || searchQuery.isNotEmpty()) {
              collapseSearch()
            } else {
              rebuildView()
            }
          }
        }
        addView(
          resetBtn,
          LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = context.dp(14f)
          },
        )
      }
    }

  fun hideKeyboard() {
    val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
    imm?.hideSoftInputFromWindow(windowToken, 0)
    searchInput.clearFocus()
  }

  private fun formatRelativeTime(timestampMs: Long, nowMs: Long): String {
    if (timestampMs <= 0L) return ""
    val diffSec = ((nowMs - timestampMs) / 1000L).coerceAtLeast(0L)
    return when {
      diffSec < 60L -> "Just now"
      diffSec < 3600L -> "${diffSec / 60L}m ago"
      diffSec < 86_400L -> "${diffSec / 3600L}h ago"
      diffSec < 172_800L -> "Yesterday"
      diffSec < 2_592_000L -> "${diffSec / 86_400L}d ago"
      else -> "${diffSec / 2_592_000L}mo ago"
    }
  }

  internal companion object {
    internal fun nameExtKey(displayName: String, extension: String): String =
      "${displayName.trim().lowercase(Locale.ROOT)}|${extension.trim().removePrefix(".").lowercase(Locale.ROOT)}"

    internal fun buildNameExtIndex(items: List<SavedDocumentState>): Map<String, SavedDocumentState> {
      if (items.isEmpty()) return emptyMap()
      val map = HashMap<String, SavedDocumentState>(items.size)
      for (item in items) {
        map.putIfAbsent(nameExtKey(item.displayName, item.extension), item)
      }
      return map
    }

    /** Strips trailing `.<extension>` only when it matches [extension], keeping dots in versioned titles intact. */
    internal fun stripKnownExtension(displayName: String, extension: String): String {
      val trimmed = displayName.trim()
      val ext = extension.trim().removePrefix(".")
      if (ext.isNotEmpty() && trimmed.length > ext.length + 1) {
        val suffix = ".$ext"
        if (trimmed.endsWith(suffix, ignoreCase = true)) {
          val stem = trimmed.substring(0, trimmed.length - suffix.length).trim()
          if (stem.isNotEmpty()) return stem
        }
      }
      return trimmed
    }

    internal fun isSlideDeckExtension(extension: String): Boolean {
      val norm = extension.trim().removePrefix(".").lowercase(Locale.ROOT)
      return norm == "pptx" || norm == "ppt" || norm == "odp" || norm == "otp" || norm == "ppsx" || norm == "ppsm" || norm == "potx" || norm == "pptm" || norm == "pps"
    }

    internal fun isPaginatedExtension(extension: String): Boolean {
      val norm = extension.trim().removePrefix(".").lowercase(Locale.ROOT)
      return norm == "pdf" || isSlideDeckExtension(norm)
    }

    internal fun computeProgressFraction(item: SavedDocumentState): Float {
      val isPaginated = isPaginatedExtension(item.extension)
      return if (isPaginated && item.totalPages > 0) {
        ((item.pageIndex + 1).toFloat() / item.totalPages.toFloat()).coerceIn(0f, 1f)
      } else if (!isPaginated && item.scrollY > 0) {
        0.35f
      } else {
        0f
      }
    }

    /**
     * Deduplicates identical files opened from multiple Android providers (e.g., WhatsApp + Downloads)
     * by grouping on (displayName, extension, totalPages), preserving the latest reading position
     * and merging any Starred (pinned) flag.
     */
    fun deduplicateWithGroups(
      raw: List<SavedDocumentState>,
    ): Pair<List<SavedDocumentState>, Map<String, List<SavedDocumentState>>> {
      if (raw.size <= 1) {
        val map = if (raw.size == 1) mapOf(raw[0].uriKey to raw) else emptyMap()
        return raw to map
      }
      val ordered = raw.sortedByDescending { it.lastOpenedMs }
      val merged = LinkedHashMap<String, SavedDocumentState>(ordered.size)
      val groupedBySig = LinkedHashMap<String, MutableList<SavedDocumentState>>(ordered.size)
      for (item in ordered) {
        val sig = "${item.displayName.trim().lowercase(Locale.ROOT)}|${item.extension.trim().lowercase(Locale.ROOT)}|${item.totalPages}"
        groupedBySig.getOrPut(sig) { ArrayList(2) }.add(item)
        val existing = merged[sig]
        if (existing == null) {
          merged[sig] = item
        } else if (item.pinned && !existing.pinned) {
          merged[sig] = existing.copy(pinned = true)
        }
      }
      val groupsByWinnerKey = HashMap<String, List<SavedDocumentState>>(merged.size)
      for ((sig, winner) in merged) {
        groupsByWinnerKey[winner.uriKey] = groupedBySig[sig] ?: listOf(winner)
      }
      return ArrayList(merged.values) to groupsByWinnerKey
    }

    fun deduplicateRecents(raw: List<SavedDocumentState>): List<SavedDocumentState> =
      deduplicateWithGroups(raw).first
  }
}
