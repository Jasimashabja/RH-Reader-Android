package com.rhreader.app.ui

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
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
import android.view.ViewOutlineProvider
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
import com.rhreader.app.data.SavedDocumentState
import com.rhreader.app.pdf.PdfThumbnailCache
import java.util.Calendar
import kotlin.math.roundToInt

private enum class HomeTab { RECENTS, STARRED, FOLDERS, SETTINGS }

private enum class StatusFilter { ALL, READING, UNREAD, STARRED, RECENT }

private enum class SortOrder(val label: String) {
  RECENT("Recent"),
  TITLE("Title"),
  PROGRESS("Progress"),
}

private data class PaperHomePalette(
  val bgTop: Int,
  val bgBot: Int,
  val cardSurface: Int,
  val cardBorder: Int,
  val cardShadow: Int,
  val divider: Int,
  val chipInactiveBg: Int,
  val chipInactiveBorder: Int,
  val chipInactiveText: Int,
  val garnetAccent: Int,
  val garnetDark: Int,
  val garnetLight: Int,
  val textPrimary: Int,
  val textSecondary: Int,
  val textMuted: Int,
  val iconTint: Int,
  val ripple: Int,
  val progressTrack: Int,
  val dockTop: Int,
  val dockBot: Int,
  val dockRimTop: Int,
  val dockRimBot: Int,
  val dockSheen: Int,
  val dockShadow: Int,
  val dockInactive: Int,
  val dockActiveBg: Int,
)

private val LightPaperPalette = PaperHomePalette(
  bgTop = 0xFFFAF7F4.toInt(),
  bgBot = 0xFFECE6DE.toInt(),
  cardSurface = 0xFFFFFDF9.toInt(),
  cardBorder = 0x165C4B3B,
  cardShadow = 0x2638291E,
  divider = 0x145C4B3B,
  chipInactiveBg = 0xFFFCF9F4.toInt(),
  chipInactiveBorder = 0x22685646,
  chipInactiveText = 0xFF4A423C.toInt(),
  garnetAccent = 0xFF6D1226.toInt(),
  garnetDark = 0xFF560D1D.toInt(),
  garnetLight = 0xFF881932.toInt(),
  textPrimary = 0xFF1C1917.toInt(),
  textSecondary = 0xFF57534E.toInt(),
  textMuted = 0xFF78716C.toInt(),
  iconTint = 0xFF292524.toInt(),
  ripple = 0x166D1226,
  progressTrack = 0x1E6D1226,
  dockTop = 0xEBFAF6F1.toInt(),
  dockBot = 0xF2EFE8DE.toInt(),
  dockRimTop = 0xE8FFFFFF.toInt(),
  dockRimBot = 0x285C4B3B,
  dockSheen = 0x42FFFFFF,
  dockShadow = 0x3438291E,
  dockInactive = 0xFF635B54.toInt(),
  dockActiveBg = 0x166D1226,
)

private val DarkPaperPalette = PaperHomePalette(
  bgTop = 0xFF151311.toInt(),
  bgBot = 0xFF0C0B0A.toInt(),
  cardSurface = 0xFF1D1A18.toInt(),
  cardBorder = 0x1CF2E7D8,
  cardShadow = 0xB8000000.toInt(),
  divider = 0x14F2E7D8,
  chipInactiveBg = 0xFF221E1C.toInt(),
  chipInactiveBorder = 0x24F2E7D8,
  chipInactiveText = 0xFFD6CBC0.toInt(),
  garnetAccent = 0xFF9C203B.toInt(),
  garnetDark = 0xFF75152A.toInt(),
  garnetLight = 0xFFB82B49.toInt(),
  textPrimary = 0xFFF5EFE6.toInt(),
  textSecondary = 0xFFB8AEA2.toInt(),
  textMuted = 0xFF8A8076.toInt(),
  iconTint = 0xFFE8DFD3.toInt(),
  ripple = 0x24F2E7D8,
  progressTrack = 0x28F2E7D8,
  dockTop = 0xE6231F1C.toInt(),
  dockBot = 0xF2171412.toInt(),
  dockRimTop = 0x48F2E7D8,
  dockRimBot = 0x16F2E7D8,
  dockSheen = 0x18F2E7D8,
  dockShadow = 0xCC000000.toInt(),
  dockInactive = 0xFFA69B90.toInt(),
  dockActiveBg = 0x309C203B,
)

internal class QuickOpenView(
  context: Context,
  initialDarkMode: Boolean,
  initialHistoryLimit: Int,
  initialVolumeKeysEnabled: Boolean = true,
  private val onPickDocument: () -> Unit,
  private val onOpenRecent: (SavedDocumentState) -> Unit,
  private val onTogglePinBatch: (uriKeys: List<String>, nextPinned: Boolean) -> Unit,
  private val onShareRecent: (SavedDocumentState) -> Unit,
  private val onDeleteBatch: (uriKeys: List<String>) -> Unit,
  private val onRestoreBatch: (items: List<SavedDocumentState>) -> Unit,
  private val onClearAllRecent: () -> Unit,
  private val onChangeHistoryLimit: (Int) -> Unit,
  private val onToggleTheme: () -> Unit,
  private val onToggleVolumeKeys: (Boolean) -> Unit = {},
  private val onNavStateChanged: () -> Unit = {},
) : FrameLayout(context) {

  private val limitPresets = intArrayOf(5, 10, 20, 50, 0)
  private val mainHandler = Handler(Looper.getMainLooper())

  private var darkTheme = initialDarkMode
  private var historyLimit = initialHistoryLimit
  private var volumeKeysEnabled = initialVolumeKeysEnabled
  private var recents: List<SavedDocumentState> = emptyList()
  private var duplicateGroups: Map<String, List<SavedDocumentState>> = emptyMap()
  private var activeTab = HomeTab.RECENTS
  private var statusFilter = StatusFilter.ALL
  private var formatFilter = "All"
  private var sortOrder = SortOrder.RECENT
  private var searchExpanded = false
  private var searchQuery = ""
  private var topInsetPx = 0
  private var bottomInsetPx = 0
  private var imeBottomPx = 0
  private var updatingSearchInternally = false
  private var lastListBuildMs = 0L
  private var hasAnimatedInitialList = false
  private var pendingUndoItems: List<SavedDocumentState> = emptyList()
  private var toastShown = false

  private val hideToastRunnable = Runnable { setToastVisible(false) }

  private val scrollView: ScrollView
  private val contentCol: LinearLayout
  private val brandTitle: TextView
  private val searchToggleBtn: FrameLayout
  private val searchToggleIcon: VectorIconView
  private val settingsTopBtn: FrameLayout
  private val settingsTopIcon: VectorIconView
  private val searchBar: LinearLayout
  private val searchIcon: VectorIconView
  private val searchInput: EditText
  private val searchClearBtn: VectorIconView
  private val tagScroll: HorizontalScrollView
  private val tagRow: LinearLayout
  private val metaBar: LinearLayout
  private val docCountLabel: TextView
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
    val icon: VectorIconView,
    val dot: View,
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

    val logoImg = ImageView(context).apply {
      setImageResource(R.drawable.rh_logo)
      scaleType = ImageView.ScaleType.CENTER_CROP
      contentDescription = "RH-Reader"
      outlineProvider = object : ViewOutlineProvider() {
        override fun getOutline(view: View, outline: android.graphics.Outline) {
          outline.setRoundRect(0, 0, view.width, view.height, context.dpF(10f))
        }
      }
      clipToOutline = true
    }
    topBar.addView(logoImg, LinearLayout.LayoutParams(context.dp(34f), context.dp(34f)))

    brandTitle = TextView(context).apply {
      text = "RH-Reader"
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 21f)
      typeface = Typeface.create("sans-serif", Typeface.BOLD)
      letterSpacing = -0.025f
    }
    topBar.addView(
      brandTitle,
      LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
        marginStart = context.dp(11f)
      },
    )

    searchToggleIcon = VectorIconView(context, IconKind.SEARCH)
    searchToggleBtn = FrameLayout(context).apply {
      isClickable = true
      contentDescription = "Search documents"
      attachPressScale(0.92f)
      addView(searchToggleIcon, LayoutParams(context.dp(19.5f), context.dp(19.5f), Gravity.CENTER))
      setOnClickListener {
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        if (activeTab == HomeTab.SETTINGS || activeTab == HomeTab.FOLDERS) {
          selectTab(HomeTab.RECENTS)
        }
        if (searchExpanded) collapseSearch() else expandSearch()
      }
    }
    topBar.addView(
      searchToggleBtn,
      LinearLayout.LayoutParams(context.dp(38f), context.dp(38f)).apply {
        marginEnd = context.dp(4f)
      },
    )

    settingsTopIcon = VectorIconView(context, IconKind.SETTINGS)
    settingsTopBtn = FrameLayout(context).apply {
      isClickable = true
      contentDescription = "Settings"
      attachPressScale(0.92f)
      addView(settingsTopIcon, LayoutParams(context.dp(19.5f), context.dp(19.5f), Gravity.CENTER))
      setOnClickListener {
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        selectTab(if (activeTab == HomeTab.SETTINGS) HomeTab.RECENTS else HomeTab.SETTINGS)
      }
    }
    topBar.addView(settingsTopBtn, LinearLayout.LayoutParams(context.dp(38f), context.dp(38f)))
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
          true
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
          rebuildView()
        }
      })
    }
    searchBar.addView(searchInput, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

    searchClearBtn = VectorIconView(context, IconKind.CLOSE).apply {
      setOnClickListener {
        if (searchQuery.isNotEmpty()) {
          clearSearchQuietly()
          rebuildView()
        } else {
          collapseSearch()
        }
      }
    }
    searchBar.addView(searchClearBtn, LinearLayout.LayoutParams(context.dp(17f), context.dp(17f)))
    contentCol.addView(
      searchBar,
      LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
        bottomMargin = context.dp(12f)
      },
    )

    // ==================== FILTER TAG CAROUSEL ====================
    tagRow = LinearLayout(context).apply {
      orientation = LinearLayout.HORIZONTAL
      gravity = Gravity.CENTER_VERTICAL
    }
    tagScroll = HorizontalScrollView(context).apply {
      isHorizontalScrollBarEnabled = false
      clipToPadding = false
      addView(tagRow, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
    }
    contentCol.addView(
      tagScroll,
      LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
        bottomMargin = context.dp(12f)
      },
    )

    // ==================== COUNT + FILTER DROPDOWN ROW ====================
    metaBar = LinearLayout(context).apply {
      orientation = LinearLayout.HORIZONTAL
      gravity = Gravity.CENTER_VERTICAL
    }
    docCountLabel = TextView(context).apply {
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.2f)
      typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
      fontFeatureSettings = "tnum"
    }
    metaBar.addView(docCountLabel, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

    filterDropdownText = TextView(context).apply {
      text = "Filter"
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
      typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
    filterDropdownChevron = VectorIconView(context, IconKind.CHEVRON_DOWN)
    filterDropdownBtn = LinearLayout(context).apply {
      orientation = LinearLayout.HORIZONTAL
      gravity = Gravity.CENTER_VERTICAL
      setPadding(context.dp(12f), context.dp(5.5f), context.dp(10f), context.dp(5.5f))
      isClickable = true
      attachPressScale(0.95f)
      addView(filterDropdownText)
      addView(
        filterDropdownChevron,
        LinearLayout.LayoutParams(context.dp(13f), context.dp(13f)).apply {
          marginStart = context.dp(4f)
        },
      )
      setOnClickListener { anchor ->
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        showFilterMenu(anchor)
      }
    }
    metaBar.addView(filterDropdownBtn)
    contentCol.addView(
      metaBar,
      LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
        bottomMargin = context.dp(14f)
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

    // ==================== FLOATING "+ Open" BUTTON (VELVET-GARNET) ====================
    openFabIcon = VectorIconView(context, IconKind.PLUS, Color.WHITE)
    openFabLabel = TextView(context).apply {
      text = "Open"
      setTextColor(Color.WHITE)
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.2f)
      typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
      letterSpacing = 0.01f
    }
    openFab = LinearLayout(context).apply {
      orientation = LinearLayout.HORIZONTAL
      gravity = Gravity.CENTER_VERTICAL
      setPadding(context.dp(18f), context.dp(13f), context.dp(22f), context.dp(13f))
      isClickable = true
      attachPressScale(0.95f)
      addView(openFabIcon, LinearLayout.LayoutParams(context.dp(18f), context.dp(18f)))
      addView(
        openFabLabel,
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
          marginStart = context.dp(7f)
        },
      )
      setOnClickListener {
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        hideKeyboard()
        onPickDocument()
      }
    }
    addView(
      openFab,
      LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.END).apply {
        marginEnd = context.dp(18f)
        bottomMargin = context.dp(88f)
      },
    )

    // ==================== FLOATING FROSTED-GLASS BOTTOM NAVIGATION DOCK ====================
    bottomDock = LinearLayout(context).apply {
      orientation = LinearLayout.HORIZONTAL
      gravity = Gravity.CENTER_VERTICAL
      setPadding(context.dp(8f), context.dp(6f), context.dp(8f), context.dp(6f))
      isClickable = true
    }
    val dockSpecs = listOf(
      Triple(HomeTab.RECENTS, IconKind.CLOCK_FILLED, "Recents"),
      Triple(HomeTab.STARRED, IconKind.STAR, "Starred"),
      Triple(HomeTab.FOLDERS, IconKind.FOLDER_OPEN, "Folders"),
      Triple(HomeTab.SETTINGS, IconKind.SETTINGS, "Settings"),
    )
    for ((tab, iconKind, title) in dockSpecs) {
      val holder = createDockTab(tab, iconKind, title)
      dockTabViews[tab] = holder
      bottomDock.addView(holder.root, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))
    }
    addView(
      bottomDock,
      LayoutParams(LayoutParams.MATCH_PARENT, context.dp(62f), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
        marginStart = context.dp(16f)
        marginEnd = context.dp(16f)
        bottomMargin = context.dp(12f)
      },
    )

    // ==================== NON-BLOCKING GLASS UNDO / FEEDBACK TOAST ====================
    toastMessage = TextView(context).apply {
      setTextColor(0xFFFFFDF9.toInt())
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
      typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
    toastActionBtn = TextView(context).apply {
      text = "Undo"
      setTextColor(0xFFF6DEC8.toInt())
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
      typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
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
        bottomMargin = context.dp(88f)
      },
    )

    updateChromeSpacing()
    applyTheme(initialDarkMode)
    rebuildView()
  }

  private fun createDockTab(tab: HomeTab, initialIcon: IconKind, title: String): DockTabHolder {
    val iconWrap = FrameLayout(context)
    val iconView = VectorIconView(context, initialIcon)
    iconWrap.addView(iconView, LayoutParams(context.dp(21f), context.dp(21f), Gravity.CENTER))

    val dot = View(context).apply {
      visibility = GONE
    }
    iconWrap.addView(
      dot,
      LayoutParams(context.dp(4.5f).coerceAtLeast(4), context.dp(4.5f).coerceAtLeast(4), Gravity.TOP or Gravity.END).apply {
        topMargin = context.dp(1f)
        marginEnd = context.dp(2f)
      },
    )

    val lbl = TextView(context).apply {
      text = title
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.6f)
      typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
      letterSpacing = 0.01f
    }

    val col = LinearLayout(context).apply {
      orientation = LinearLayout.VERTICAL
      gravity = Gravity.CENTER
      isClickable = true
      setPadding(context.dp(4f), context.dp(4f), context.dp(4f), context.dp(4f))
      attachPressScale(0.93f)
      addView(iconWrap, LinearLayout.LayoutParams(context.dp(34f), context.dp(24f)))
      addView(
        lbl,
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
          topMargin = context.dp(2f)
        },
      )
      setOnClickListener {
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        selectTab(tab)
      }
    }
    return DockTabHolder(col, iconView, dot, lbl)
  }

  private fun selectTab(tab: HomeTab) {
    if (activeTab == tab) return
    activeTab = tab
    if (tab == HomeTab.SETTINGS || tab == HomeTab.FOLDERS) {
      hideKeyboard()
      if (searchExpanded) collapseSearchQuietly()
    }
    onNavStateChanged()
    updateDockAppearance()
    updateFloatingChromeVisibility()
    rebuildView()
    scrollView.scrollTo(0, 0)
  }

  fun hasBackStackState(): Boolean =
    searchExpanded || searchQuery.isNotEmpty() || activeTab != HomeTab.RECENTS

  fun handleBackIfActive(): Boolean {
    if (searchExpanded || searchQuery.isNotEmpty()) {
      collapseSearch()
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
    val menu = PopupMenu(themedMenuContext(), anchor)
    menu.menu.add(0, 1, 0, if (formatFilter == "All") "✓ All Formats" else "All Formats")
    menu.menu.add(0, 2, 1, if (formatFilter == "PDF") "✓ PDF" else "PDF")
    menu.menu.add(0, 3, 2, if (formatFilter == "Docs") "✓ Word & RTF" else "Word & RTF")
    menu.menu.add(0, 4, 3, if (formatFilter == "Slides") "✓ Slides (PPTX/PPT)" else "Slides (PPTX/PPT)")
    menu.menu.add(0, 5, 4, if (formatFilter == "Sheets") "✓ Sheets (XLSX/CSV)" else "Sheets (XLSX/CSV)")
    menu.menu.add(0, 6, 5, if (formatFilter == "Text") "✓ Markdown & Text" else "Markdown & Text")
    menu.menu.add(1, 10, 6, if (sortOrder == SortOrder.RECENT) "✓ Sort: Recent" else "Sort: Recent")
    menu.menu.add(1, 11, 7, if (sortOrder == SortOrder.TITLE) "✓ Sort: Title A–Z" else "Sort: Title A–Z")
    menu.menu.add(1, 12, 8, if (sortOrder == SortOrder.PROGRESS) "✓ Sort: Progress" else "Sort: Progress")
    menu.setOnMenuItemClickListener { item ->
      when (item.itemId) {
        1 -> formatFilter = "All"
        2 -> formatFilter = "PDF"
        3 -> formatFilter = "Docs"
        4 -> formatFilter = "Slides"
        5 -> formatFilter = "Sheets"
        6 -> formatFilter = "Text"
        10 -> sortOrder = SortOrder.RECENT
        11 -> sortOrder = SortOrder.TITLE
        12 -> sortOrder = SortOrder.PROGRESS
      }
      rebuildView()
      true
    }
    menu.show()
  }

  private fun showDocumentOptionsMenu(anchor: View, item: SavedDocumentState) {
    val menu = PopupMenu(themedMenuContext(), anchor)
    menu.menu.add(0, 1, 0, if (item.pageIndex > 0 || item.scrollY > 0) "Resume" else "Open")
    menu.menu.add(0, 2, 1, if (item.pinned) "Remove Star" else "Star Document")
    if (!item.uriKey.startsWith("file://")) {
      menu.menu.add(0, 3, 2, "Share")
    }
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
    menu.show()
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
  }

  fun setHistoryLimit(limit: Int) {
    if (historyLimit != limit) {
      historyLimit = limit
      if (activeTab == HomeTab.SETTINGS) rebuildView()
    }
  }

  fun setSystemInsets(topPx: Int, bottomPx: Int, imePx: Int) {
    if (topInsetPx == topPx && bottomInsetPx == bottomPx && imeBottomPx == imePx) return
    topInsetPx = topPx
    bottomInsetPx = bottomPx
    imeBottomPx = imePx
    updateChromeSpacing()
    updateFloatingChromeVisibility()
  }

  private fun updateChromeSpacing() {
    val hPad = context.dp(18f)
    val topPad = topInsetPx + context.dp(10f)
    val bottomSafe = maxOf(bottomInsetPx, imeBottomPx)
    val dockClearance = if (imeBottomPx > context.dp(60f)) context.dp(24f) else context.dp(146f)
    scrollView.setPadding(hPad, topPad, hPad, bottomSafe + dockClearance)

    val dockBottom = bottomInsetPx + context.dp(12f)
    (bottomDock.layoutParams as? LayoutParams)?.let { lp ->
      lp.bottomMargin = dockBottom
      bottomDock.layoutParams = lp
    }
    val fabBottom = bottomSafe + context.dp(86f)
    (openFab.layoutParams as? LayoutParams)?.let { lp ->
      lp.bottomMargin = fabBottom
      openFab.layoutParams = lp
    }
    (toastPill.layoutParams as? LayoutParams)?.let { lp ->
      lp.bottomMargin = if (imeBottomPx > context.dp(60f)) bottomSafe + context.dp(14f) else fabBottom
      toastPill.layoutParams = lp
    }
  }

  fun applyTheme(dark: Boolean) {
    darkTheme = dark
    val p = if (dark) DarkPaperPalette else LightPaperPalette
    val stroke1 = context.dp(1f).coerceAtLeast(1)

    background = NaturalPaperBackgroundDrawable(p.bgTop, p.bgBot, dark)
    brandTitle.setTextColor(p.textPrimary)

    searchToggleBtn.background = withRipple(roundRect(Color.TRANSPARENT, context.dpF(19f)), p.ripple)
    searchToggleIcon.setTint(p.iconTint)
    settingsTopBtn.background = withRipple(roundRect(Color.TRANSPARENT, context.dpF(19f)), p.ripple)
    settingsTopIcon.setTint(p.iconTint)

    searchBar.background = roundRect(p.cardSurface, context.dpF(15f), p.cardBorder, stroke1)
    searchBar.setTintedElevation(2f, p.cardShadow)
    searchIcon.setTint(p.textMuted)
    searchInput.setTextColor(p.textPrimary)
    searchInput.setHintTextColor(p.textMuted)
    searchClearBtn.setTint(p.textMuted)

    docCountLabel.setTextColor(p.textMuted)
    filterDropdownText.setTextColor(p.textSecondary)
    filterDropdownChevron.setTint(p.textSecondary)
    filterDropdownBtn.background = withRipple(roundRect(p.chipInactiveBg, context.dpF(14f), p.chipInactiveBorder, stroke1), p.ripple)

    // Floating velvet-garnet "+ Open" pill button
    val fabBg = GradientDrawable(
      GradientDrawable.Orientation.TL_BR,
      intArrayOf(p.garnetLight, p.garnetDark),
    ).apply {
      shape = GradientDrawable.RECTANGLE
      cornerRadius = context.dpF(26f)
    }
    openFab.background = withRipple(fabBg, 0x38FFFFFF)
    openFab.setTintedElevation(10f, if (dark) 0xCC000000.toInt() else 0x5E6D1226)

    // Translucent frosted-glass bottom navigation dock
    bottomDock.background = liquidGlassPanel(
      topFill = p.dockTop,
      bottomFill = p.dockBot,
      radiusPx = context.dpF(26f),
      topRim = p.dockRimTop,
      bottomRim = p.dockRimBot,
      sheenTop = p.dockSheen,
      strokePx = context.dpF(0.95f).coerceAtLeast(1f),
    )
    bottomDock.setTintedElevation(11f, p.dockShadow)

    val toastTop = if (dark) 0xEA2B2420.toInt() else 0xEB2A141A.toInt()
    val toastBot = if (dark) 0xF41C1714.toInt() else 0xF41B0B10.toInt()
    toastPill.background = liquidGlassPanel(toastTop, toastBot, context.dpF(20f), 0x4CFFF5EB, 0x16FFF5EB, 0x1AFFF5EB, context.dpF(0.85f))
    toastPill.setTintedElevation(8f, p.dockShadow)

    updateDockAppearance()
    rebuildView()
  }

  private fun updateDockAppearance() {
    val p = if (darkTheme) DarkPaperPalette else LightPaperPalette
    val dotBg = roundRect(p.garnetAccent, context.dpF(3f))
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
      holder.root.background = if (active) roundRect(p.dockActiveBg, context.dpF(18f)) else null
      holder.dot.background = dotBg
      holder.dot.visibility = if (active && tab == HomeTab.RECENTS) VISIBLE else GONE
      holder.label.setTextColor(tint)
      holder.label.typeface = Typeface.create("sans-serif-medium", if (active) Typeface.BOLD else Typeface.NORMAL)
    }
    settingsTopIcon.setTint(if (activeTab == HomeTab.SETTINGS) p.garnetAccent else p.iconTint)
  }

  fun setRecentDocuments(list: List<SavedDocumentState>) {
    val (deduped, groups) = deduplicateWithGroups(list)
    recents = deduped
    duplicateGroups = groups
    if (list.isEmpty()) {
      statusFilter = StatusFilter.ALL
      formatFilter = "All"
      if (searchExpanded || searchQuery.isNotEmpty()) collapseSearchQuietly()
    }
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
    if (recents.isNotEmpty() && System.currentTimeMillis() - lastListBuildMs >= 30_000L) {
      rebuildView()
    }
  }

  override fun onDetachedFromWindow() {
    super.onDetachedFromWindow()
    mainHandler.removeCallbacks(hideToastRunnable)
  }

  private fun clearSearchQuietly() {
    searchQuery = ""
    updatingSearchInternally = true
    searchInput.setText("")
    updatingSearchInternally = false
  }

  private fun isDocumentReading(item: SavedDocumentState): Boolean {
    val isPdf = item.extension.equals("pdf", ignoreCase = true)
    return if (isPdf) {
      item.pageIndex > 0 && (item.totalPages <= 0 || item.pageIndex + 1 < item.totalPages)
    } else {
      item.scrollY > 0
    }
  }

  private fun isDocumentUnread(item: SavedDocumentState): Boolean =
    item.pageIndex == 0 && item.scrollY == 0

  private fun categoryFor(ext: String): String =
    when (ext.lowercase()) {
      "pdf" -> "PDF"
      "docx", "doc", "rtf" -> "Docs"
      "pptx", "ppt" -> "Slides"
      "xlsx", "xlsm", "xls", "csv", "tsv" -> "Sheets"
      else -> "Text"
    }

  private fun progressFor(item: SavedDocumentState): Float {
    val isPdf = item.extension.equals("pdf", ignoreCase = true)
    return if (isPdf && item.totalPages > 0) {
      ((item.pageIndex + 1).toFloat() / item.totalPages.toFloat()).coerceIn(0f, 1f)
    } else if (!isPdf && item.scrollY > 0) {
      0.35f
    } else {
      0f
    }
  }

  private fun rebuildView() {
    val p = if (darkTheme) DarkPaperPalette else LightPaperPalette
    val stroke1 = context.dp(1f).coerceAtLeast(1)
    updateFloatingChromeVisibility()

    when (activeTab) {
      HomeTab.RECENTS -> {
        val showTools = recents.isNotEmpty()
        tagScroll.visibility = if (showTools) VISIBLE else GONE
        metaBar.visibility = if (showTools) VISIBLE else GONE
        if (showTools) rebuildStatusTags(p, stroke1)
        rebuildRecentsBody(p, stroke1, starredOnly = false)
      }
      HomeTab.STARRED -> {
        tagScroll.visibility = GONE
        metaBar.visibility = GONE
        rebuildRecentsBody(p, stroke1, starredOnly = true)
      }
      HomeTab.FOLDERS -> {
        tagScroll.visibility = GONE
        metaBar.visibility = GONE
        rebuildFoldersBody(p, stroke1)
      }
      HomeTab.SETTINGS -> {
        tagScroll.visibility = GONE
        metaBar.visibility = GONE
        rebuildSettingsBody(p, stroke1)
      }
    }
  }

  private fun rebuildStatusTags(p: PaperHomePalette, stroke1: Int) {
    val allCount = recents.size
    val readingCount = recents.count { isDocumentReading(it) }
    val starredCount = recents.count { it.pinned }

    val tags = listOf(
      StatusFilter.ALL to "All ($allCount)",
      StatusFilter.READING to if (readingCount > 0) "Reading ($readingCount)" else "Reading",
      StatusFilter.UNREAD to "Unread",
      StatusFilter.STARRED to if (starredCount > 0) "★ Starred ($starredCount)" else "★ Starred",
      StatusFilter.RECENT to "Recent",
    )

    tagRow.removeAllViews()
    val gap = context.dp(8f)
    for ((idx, pair) in tags.withIndex()) {
      val (filter, label) = pair
      val selected = filter == statusFilter
      val chip = TextView(context).apply {
        text = label
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.2f)
        typeface = Typeface.create("sans-serif-medium", if (selected) Typeface.BOLD else Typeface.NORMAL)
        setTextColor(if (selected) Color.WHITE else p.chipInactiveText)
        setPadding(context.dp(14f), context.dp(7f), context.dp(14f), context.dp(7f))
        background = withRipple(
          roundRect(
            if (selected) p.garnetAccent else p.chipInactiveBg,
            context.dpF(18f),
            if (selected) Color.TRANSPARENT else p.chipInactiveBorder,
            stroke1,
          ),
          if (selected) 0x33FFFFFF else p.ripple,
        )
        if (selected) setTintedElevation(3f, if (darkTheme) 0x80000000.toInt() else 0x386D1226)
        isClickable = true
        attachPressScale(0.95f)
        setOnClickListener {
          if (statusFilter != filter) {
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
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

    filterDropdownText.text = when {
      formatFilter != "All" -> formatFilter
      sortOrder != SortOrder.RECENT -> sortOrder.label
      else -> "Filter"
    }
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
    val sevenDaysMs = 7L * 86_400_000L

    var filtered = recents.filter { item ->
      val matchTab = !starredOnly || item.pinned
      val matchStatus = if (starredOnly) {
        true
      } else {
        when (statusFilter) {
          StatusFilter.ALL -> true
          StatusFilter.READING -> isDocumentReading(item)
          StatusFilter.UNREAD -> isDocumentUnread(item)
          StatusFilter.STARRED -> item.pinned
          StatusFilter.RECENT -> (nowMs - item.lastOpenedMs) <= sevenDaysMs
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
      SortOrder.TITLE -> filtered.sortedBy { it.displayName.lowercase() }
      SortOrder.PROGRESS -> filtered.sortedByDescending { progressFor(it) }
    }

    if (!starredOnly) {
      docCountLabel.text = if (filtered.size == 1) "1 document" else "${filtered.size} documents"
    }

    if (filtered.isEmpty()) {
      if (starredOnly && q.isEmpty()) {
        bodyContainer.addView(buildEmptyState(p, starredEmpty = true))
      } else {
        val msg = when {
          q.isNotEmpty() -> "No documents match \"$searchQuery\""
          statusFilter == StatusFilter.STARRED -> "No starred documents yet"
          statusFilter == StatusFilter.READING -> "No documents currently in progress"
          statusFilter == StatusFilter.UNREAD -> "All documents have been opened"
          statusFilter == StatusFilter.RECENT -> "No documents opened in the last 7 days"
          formatFilter != "All" -> "No $formatFilter documents found"
          else -> "No documents found"
        }
        bodyContainer.addView(buildQuietPaperNotice(msg, p, stroke1))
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
      typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
      letterSpacing = 0.085f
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
   * - Procedural DocThumbView with deep velvet-garnet format badge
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
    val progressFrac = if (isPdf && item.totalPages > 0) {
      ((item.pageIndex + 1).toFloat() / item.totalPages.toFloat()).coerceIn(0.04f, 1f)
    } else {
      0.28f
    }

    val meta = buildString {
      if (isPdf && item.totalPages > 0) {
        val pct = (progressFrac * 100f).roundToInt().coerceIn(0, 100)
        val remainingPages = (item.totalPages - (item.pageIndex + 1)).coerceAtLeast(0)
        append("Page ${item.pageIndex + 1} of ${item.totalPages} ($pct%)")
        if (remainingPages > 0) {
          val estMins = remainingPages.coerceAtLeast(1)
          append("  ·  ${estMins}m left")
        }
      } else {
        append("Saved position")
      }
      val rel = formatRelativeTime(item.lastOpenedMs, nowMs)
      if (rel.isNotEmpty()) append("  ·  ").append(rel)
    }

    val cardRadius = context.dpF(20f)
    return LinearLayout(context).apply {
      orientation = LinearLayout.VERTICAL
      background = withRipple(roundRect(p.cardSurface, cardRadius, p.cardBorder, stroke1), p.ripple)
      setTintedElevation(6f, p.cardShadow)
      outlineProvider = object : ViewOutlineProvider() {
        override fun getOutline(view: View, outline: android.graphics.Outline) {
          outline.setRoundRect(0, 0, view.width, view.height, cardRadius)
        }
      }
      clipToOutline = true
      isClickable = true
      isLongClickable = true
      attachPressScale(0.985f)
      setOnClickListener { hideKeyboard(); onOpenRecent(item) }
      setOnLongClickListener {
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        toggleStarFor(item)
        true
      }

      val inner = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(context.dp(14f), context.dp(14f), context.dp(14f), context.dp(13f))

        val thumb = DocThumbView(context, item.displayName, item.extension, heroStyle = true, darkTheme = darkTheme)
        bindPdfCoverThumbnail(thumb, item)
        addView(thumb, LinearLayout.LayoutParams(context.dp(62f), context.dp(74f)))

        val rightCol = LinearLayout(context).apply {
          orientation = LinearLayout.VERTICAL
        }

        val titleTv = TextView(context).apply {
          text = item.displayName
          setTextColor(p.textPrimary)
          setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.2f)
          typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
          letterSpacing = -0.01f
          maxLines = 2
          ellipsize = TextUtils.TruncateAt.END
          setLineSpacing(context.dpF(1.5f), 1f)
        }
        rightCol.addView(titleTv)

        val metaTv = TextView(context).apply {
          text = meta
          setTextColor(p.textSecondary)
          setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.8f)
          fontFeatureSettings = "tnum"
          maxLines = 1
          ellipsize = TextUtils.TruncateAt.END
        }
        rightCol.addView(
          metaTv,
          LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = context.dp(3.5f)
          },
        )

        val ctaRow = LinearLayout(context).apply {
          orientation = LinearLayout.HORIZONTAL
          gravity = Gravity.END or Gravity.CENTER_VERTICAL
        }

        val resumeBtn = LinearLayout(context).apply {
          orientation = LinearLayout.HORIZONTAL
          gravity = Gravity.CENTER
          setPadding(context.dp(14f), context.dp(7f), context.dp(12f), context.dp(7f))
          val pillBg = GradientDrawable(
            GradientDrawable.Orientation.LEFT_RIGHT,
            intArrayOf(p.garnetLight, p.garnetAccent),
          ).apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = context.dpF(18f)
          }
          background = withRipple(pillBg, 0x33FFFFFF)
          setTintedElevation(3f, if (darkTheme) 0x80000000.toInt() else 0x406D1226)
          isClickable = true
          attachPressScale(0.94f)
          setOnClickListener {
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            hideKeyboard()
            onOpenRecent(item)
          }

          val lbl = TextView(context).apply {
            text = "Resume"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.2f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
          }
          val arrow = VectorIconView(context, IconKind.ARROW_RIGHT, Color.WHITE)
          addView(lbl)
          addView(
            arrow,
            LinearLayout.LayoutParams(context.dp(13.5f), context.dp(13.5f)).apply {
              marginStart = context.dp(5f)
            },
          )
        }
        ctaRow.addView(resumeBtn)
        rightCol.addView(
          ctaRow,
          LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = context.dp(10f)
          },
        )

        addView(
          rightCol,
          LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = context.dp(14f)
          },
        )
      }
      addView(inner, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

      // Fine glowing velvet-garnet progress track flush along the bottom edge
      val barH = context.dp(3.5f).coerceAtLeast(3)
      val track = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        setBackgroundColor(p.progressTrack)
      }
      val fill = View(context).apply {
        background = GradientDrawable(
          GradientDrawable.Orientation.LEFT_RIGHT,
          intArrayOf(p.garnetAccent, p.garnetLight),
        ).apply {
          cornerRadius = barH.toFloat()
        }
      }
      val rem = View(context)
      track.addView(fill, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, progressFrac))
      track.addView(rem, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, (1f - progressFrac).coerceAtLeast(0.001f)))
      addView(track, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, barH))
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
    val cardRadius = context.dpF(20f)
    val card = LinearLayout(context).apply {
      orientation = LinearLayout.VERTICAL
      background = roundRect(p.cardSurface, cardRadius, p.cardBorder, stroke1)
      setTintedElevation(4f, p.cardShadow)
      outlineProvider = object : ViewOutlineProvider() {
        override fun getOutline(view: View, outline: android.graphics.Outline) {
          outline.setRoundRect(0, 0, view.width, view.height, cardRadius)
        }
      }
      clipToOutline = true
    }

    val dividerH = context.dp(0.8f).coerceAtLeast(1)
    for ((idx, item) in items.withIndex()) {
      if (idx > 0) {
        val divider = View(context).apply { setBackgroundColor(p.divider) }
        card.addView(
          divider,
          LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dividerH).apply {
            marginStart = context.dp(80f)
            marginEnd = context.dp(14f)
          },
        )
      }
      card.addView(buildDocumentStackRow(item, nowMs, p))
    }
    return card
  }

  private fun buildDocumentStackRow(
    item: SavedDocumentState,
    nowMs: Long,
    p: PaperHomePalette,
  ): LinearLayout {
    val isPdf = item.extension.equals("pdf", ignoreCase = true)
    val subStr = buildString {
      if (isPdf && item.totalPages > 0) {
        append("Page ${item.pageIndex + 1} of ${item.totalPages}")
      } else {
        append(item.extension.uppercase().ifBlank { "DOC" })
      }
      val rel = formatRelativeTime(item.lastOpenedMs, nowMs)
      if (rel.isNotEmpty()) append("  ·  ").append(rel)
      if (item.pinned) append("  ·  ★")
    }

    return LinearLayout(context).apply {
      orientation = LinearLayout.HORIZONTAL
      gravity = Gravity.CENTER_VERTICAL
      background = withRipple(roundRect(Color.TRANSPARENT, 0f), p.ripple)
      setPadding(context.dp(13f), context.dp(11.5f), context.dp(6f), context.dp(11.5f))
      isClickable = true
      isLongClickable = true
      setOnClickListener { hideKeyboard(); onOpenRecent(item) }
      setOnLongClickListener {
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        toggleStarFor(item)
        true
      }

      val thumb = DocThumbView(context, item.displayName, item.extension, heroStyle = false, darkTheme = darkTheme)
      bindPdfCoverThumbnail(thumb, item)
      addView(thumb, LinearLayout.LayoutParams(context.dp(54f), context.dp(40f)))

      val textCol = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
      }
      val titleTv = TextView(context).apply {
        text = item.displayName.substringBeforeLast('.').ifBlank { item.displayName }
        setTextColor(p.textPrimary)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.2f)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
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
      textCol.addView(titleTv)
      textCol.addView(
        subTv,
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
          topMargin = context.dp(2.5f)
        },
      )
      if (isPdf && item.totalPages > 1 && item.pageIndex > 0) {
        val frac = ((item.pageIndex + 1).toFloat() / item.totalPages.toFloat()).coerceIn(0.04f, 1f)
        val barH = context.dp(2f).coerceAtLeast(2)
        val miniTrack = LinearLayout(context).apply {
          orientation = LinearLayout.HORIZONTAL
          background = roundRect(p.progressTrack, barH.toFloat())
        }
        val miniFill = View(context).apply {
          background = roundRect(p.garnetAccent, barH.toFloat())
        }
        val miniRem = View(context)
        miniTrack.addView(miniFill, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, frac))
        miniTrack.addView(miniRem, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, (1f - frac).coerceAtLeast(0.001f)))
        textCol.addView(
          miniTrack,
          LinearLayout.LayoutParams(context.dp(86f), barH).apply {
            topMargin = context.dp(5f)
          },
        )
      }
      addView(
        textCol,
        LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
          marginStart = context.dp(13f)
        },
      )

      val moreBtn = FrameLayout(context).apply {
        background = withRipple(roundRect(Color.TRANSPARENT, context.dpF(18f)), p.ripple)
        isClickable = true
        contentDescription = "Document options"
        setOnClickListener { anchor ->
          performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
          showDocumentOptionsMenu(anchor, item)
        }
        val icon = VectorIconView(context, IconKind.MORE_VERT, p.textMuted)
        addView(icon, LayoutParams(context.dp(17f), context.dp(17f), Gravity.CENTER))
      }
      addView(moreBtn, LinearLayout.LayoutParams(context.dp(36f), context.dp(36f)))
    }
  }

  /**
   * "Folders" Tab — Clean virtual format shelves grouped by document type with instant tap-to-filter.
   */
  private fun rebuildFoldersBody(p: PaperHomePalette, stroke1: Int) {
    bodyContainer.removeAllViews()
    addSectionLabel("LIBRARY FOLDERS", p, topMarginDp = 2f)

    val specs = listOf(
      Triple("PDF", "PDF Documents", "pdf"),
      Triple("Docs", "Word & Rich Text", "docx"),
      Triple("Slides", "Presentations", "pptx"),
      Triple("Sheets", "Spreadsheets", "xlsx"),
      Triple("Text", "Notes & Markdown", "md"),
    )

    val cardRadius = context.dpF(20f)
    val card = LinearLayout(context).apply {
      orientation = LinearLayout.VERTICAL
      background = roundRect(p.cardSurface, cardRadius, p.cardBorder, stroke1)
      setTintedElevation(4f, p.cardShadow)
      outlineProvider = object : ViewOutlineProvider() {
        override fun getOutline(view: View, outline: android.graphics.Outline) {
          outline.setRoundRect(0, 0, view.width, view.height, cardRadius)
        }
      }
      clipToOutline = true
    }

    val dividerH = context.dp(0.8f).coerceAtLeast(1)
    for ((idx, spec) in specs.withIndex()) {
      val (catKey, label, sampleExt) = spec
      val count = recents.count { categoryFor(it.extension) == catKey }
      if (idx > 0) {
        val div = View(context).apply { setBackgroundColor(p.divider) }
        card.addView(
          div,
          LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dividerH).apply {
            marginStart = context.dp(66f)
            marginEnd = context.dp(14f)
          },
        )
      }
      val row = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = withRipple(roundRect(Color.TRANSPARENT, 0f), p.ripple)
        setPadding(context.dp(14f), context.dp(13f), context.dp(16f), context.dp(13f))
        isClickable = true
        setOnClickListener {
          performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
          formatFilter = catKey
          statusFilter = StatusFilter.ALL
          selectTab(HomeTab.RECENTS)
        }

        val thumb = DocThumbView(context, label, sampleExt, heroStyle = false, darkTheme = darkTheme)
        addView(thumb, LinearLayout.LayoutParams(context.dp(42f), context.dp(32f)))

        val titleTv = TextView(context).apply {
          text = label
          setTextColor(p.textPrimary)
          setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
          typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        addView(
          titleTv,
          LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = context.dp(13f)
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

  /**
   * "Settings" Tab — Calm natural-paper Settings panel (Theme, History Limit, Clear History, About).
   */
  private fun rebuildSettingsBody(p: PaperHomePalette, stroke1: Int) {
    bodyContainer.removeAllViews()
    val cardRadius = context.dpF(20f)
    val dividerH = context.dp(0.8f).coerceAtLeast(1)

    addSectionLabel("APPEARANCE", p, topMarginDp = 2f)
    val appearCard = LinearLayout(context).apply {
      orientation = LinearLayout.HORIZONTAL
      gravity = Gravity.CENTER_VERTICAL
      background = withRipple(roundRect(p.cardSurface, cardRadius, p.cardBorder, stroke1), p.ripple)
      setTintedElevation(4f, p.cardShadow)
      setPadding(context.dp(16f), context.dp(14f), context.dp(16f), context.dp(14f))
      isClickable = true
      setOnClickListener {
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        onToggleTheme()
      }

      val icon = VectorIconView(context, if (darkTheme) IconKind.MOON else IconKind.SUN, p.garnetAccent)
      addView(icon, LinearLayout.LayoutParams(context.dp(20f), context.dp(20f)))

      val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
      val t = TextView(context).apply {
        text = "Library Theme"
        setTextColor(p.textPrimary)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
      }
      val s = TextView(context).apply {
        text = if (darkTheme) "Dark Espresso  ·  Tap to switch to Natural Paper" else "Natural Paper  ·  Tap to switch to Dark"
        setTextColor(p.textSecondary)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.8f)
      }
      col.addView(t)
      col.addView(s, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = context.dp(2f) })
      addView(col, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = context.dp(14f) })
    }
    bodyContainer.addView(appearCard)

    addSectionLabel("READING CONTROLS", p, topMarginDp = 18f)
    val volCard = LinearLayout(context).apply {
      orientation = LinearLayout.HORIZONTAL
      gravity = Gravity.CENTER_VERTICAL
      background = withRipple(roundRect(p.cardSurface, cardRadius, p.cardBorder, stroke1), p.ripple)
      setTintedElevation(4f, p.cardShadow)
      setPadding(context.dp(16f), context.dp(14f), context.dp(16f), context.dp(14f))
      isClickable = true
      setOnClickListener {
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        volumeKeysEnabled = !volumeKeysEnabled
        onToggleVolumeKeys(volumeKeysEnabled)
        showGlassToast(
          if (volumeKeysEnabled) "Volume keys turn pages" else "Volume keys set to system volume",
          durationMs = 1600L,
        )
        rebuildView()
      }

      val icon = VectorIconView(context, IconKind.BOOKMARK, p.garnetAccent)
      addView(icon, LinearLayout.LayoutParams(context.dp(19f), context.dp(19f)))

      val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
      val t = TextView(context).apply {
        text = "Volume-Key Page Turn"
        setTextColor(p.textPrimary)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
      }
      val s = TextView(context).apply {
        text = if (volumeKeysEnabled) "Enabled  ·  Press Volume Up/Down to flip PDF pages" else "Off  ·  Use Volume keys for device audio"
        setTextColor(p.textSecondary)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.8f)
      }
      col.addView(t)
      col.addView(s, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = context.dp(2f) })
      addView(col, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = context.dp(14f) })

      val badge = TextView(context).apply {
        text = if (volumeKeysEnabled) "ON" else "OFF"
        setTextColor(if (volumeKeysEnabled) Color.WHITE else p.chipInactiveText)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        setPadding(context.dp(10f), context.dp(4.5f), context.dp(10f), context.dp(4.5f))
        background = roundRect(
          if (volumeKeysEnabled) p.garnetAccent else p.chipInactiveBg,
          context.dpF(12f),
          if (volumeKeysEnabled) Color.TRANSPARENT else p.chipInactiveBorder,
          stroke1,
        )
      }
      addView(badge, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginStart = context.dp(10f) })
    }
    bodyContainer.addView(volCard)

    addSectionLabel("HISTORY RETENTION", p, topMarginDp = 18f)
    val histCard = LinearLayout(context).apply {
      orientation = LinearLayout.VERTICAL
      background = roundRect(p.cardSurface, cardRadius, p.cardBorder, stroke1)
      setTintedElevation(4f, p.cardShadow)
      setPadding(context.dp(16f), context.dp(14f), context.dp(16f), context.dp(14f))

      val label = TextView(context).apply {
        text = "Keep recent documents"
        setTextColor(p.textPrimary)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
      }
      addView(label)

      val chipRow = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
      }
      val gap = context.dp(7f)
      for ((idx, preset) in limitPresets.withIndex()) {
        val selected = preset == historyLimit
        val pill = TextView(context).apply {
          text = if (preset <= 0) "All" else preset.toString()
          setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.2f)
          typeface = Typeface.create("sans-serif-medium", if (selected) Typeface.BOLD else Typeface.NORMAL)
          setTextColor(if (selected) Color.WHITE else p.chipInactiveText)
          gravity = Gravity.CENTER
          setPadding(context.dp(12f), context.dp(6.5f), context.dp(12f), context.dp(6.5f))
          background = withRipple(
            roundRect(
              if (selected) p.garnetAccent else p.chipInactiveBg,
              context.dpF(14f),
              if (selected) Color.TRANSPARENT else p.chipInactiveBorder,
              stroke1,
            ),
            if (selected) 0x33FFFFFF else p.ripple,
          )
          isClickable = true
          attachPressScale(0.94f)
          setOnClickListener {
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            historyLimit = preset
            showGlassToast(if (preset <= 0) "Keeping all files" else "Keeping last $preset files", durationMs = 1500L)
            onChangeHistoryLimit(preset)
            rebuildView()
          }
        }
        chipRow.addView(
          pill,
          LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            if (idx > 0) marginStart = gap
          },
        )
      }
      addView(
        chipRow,
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
          topMargin = context.dp(11f)
        },
      )

      if (recents.isNotEmpty()) {
        val div = View(context).apply { setBackgroundColor(p.divider) }
        addView(
          div,
          LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dividerH).apply {
            topMargin = context.dp(14f)
            bottomMargin = context.dp(10f)
          },
        )
        val clearRow = LinearLayout(context).apply {
          orientation = LinearLayout.HORIZONTAL
          gravity = Gravity.CENTER_VERTICAL
          background = withRipple(roundRect(Color.TRANSPARENT, context.dpF(10f)), p.ripple)
          setPadding(context.dp(4f), context.dp(6f), context.dp(4f), context.dp(4f))
          isClickable = true
          setOnClickListener {
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            setToastVisible(false)
            onClearAllRecent()
            showGlassToast("History cleared", durationMs = 1600L)
          }
          val tIcon = VectorIconView(context, IconKind.TRASH, p.garnetAccent)
          addView(tIcon, LinearLayout.LayoutParams(context.dp(17f), context.dp(17f)))
          val tLbl = TextView(context).apply {
            text = "Clear Reading History"
            setTextColor(p.garnetAccent)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.8f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
          }
          addView(tLbl, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginStart = context.dp(10f) })
        }
        addView(clearRow)
      }
    }
    bodyContainer.addView(histCard)

    addSectionLabel("ABOUT", p, topMarginDp = 18f)
    val aboutCard = LinearLayout(context).apply {
      orientation = LinearLayout.VERTICAL
      background = roundRect(p.cardSurface, cardRadius, p.cardBorder, stroke1)
      setTintedElevation(3f, p.cardShadow)
      setPadding(context.dp(16f), context.dp(14f), context.dp(16f), context.dp(14f))

      val vTitle = TextView(context).apply {
        text = "RH-Reader  v8.2"
        setTextColor(p.textPrimary)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.2f)
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
      }
      val vSub = TextView(context).apply {
        text = "Offline PDF, Word, PowerPoint, Excel, Markdown & Text reader with C11 NEON Smart Dark Mode and Matte Cotton Paper Mode."
        setTextColor(p.textSecondary)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.2f)
        setLineSpacing(context.dpF(3.5f), 1f)
      }
      addView(vTitle)
      addView(vSub, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = context.dp(4f) })
    }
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
          outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: android.graphics.Outline) {
              outline.setRoundRect(0, 0, view.width, view.height, context.dpF(16f))
            }
          }
          clipToOutline = true
        }
        addView(mark, LinearLayout.LayoutParams(context.dp(60f), context.dp(60f)))
      }

      val heading = TextView(context).apply {
        text = if (starredEmpty) "No starred documents" else "Your library is ready"
        setTextColor(p.textPrimary)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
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
          "Long-press any document or tap ⋮ to star it for instant access here."
        } else {
          "Open PDF, Word, PowerPoint, Excel, Markdown, or text files offline. Your page and progress save automatically."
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
          val btnBg = GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(p.garnetLight, p.garnetDark),
          ).apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = context.dpF(24f)
          }
          background = withRipple(btnBg, 0x38FFFFFF)
          setTintedElevation(8f, if (darkTheme) 0xCC000000.toInt() else 0x556D1226)
          isClickable = true
          attachPressScale(0.96f)
          setOnClickListener {
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            hideKeyboard()
            onPickDocument()
          }

          val icon = VectorIconView(context, IconKind.PLUS, Color.WHITE)
          addView(icon, LinearLayout.LayoutParams(context.dp(18f), context.dp(18f)))

          val lbl = TextView(context).apply {
            text = "Open Document"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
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

  private fun buildQuietPaperNotice(text: String, p: PaperHomePalette, stroke1: Int): TextView =
    TextView(context).apply {
      this.text = text
      setTextColor(p.textSecondary)
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
      gravity = Gravity.CENTER
      setPadding(context.dp(18f), context.dp(28f), context.dp(18f), context.dp(28f))
      background = roundRect(p.cardSurface, context.dpF(18f), p.cardBorder, stroke1)
      setTintedElevation(3f, p.cardShadow)
    }

  fun hideKeyboard() {
    val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
    imm?.hideSoftInputFromWindow(windowToken, 0)
    searchInput.clearFocus()
  }

  private fun bindPdfCoverThumbnail(thumb: DocThumbView, item: SavedDocumentState) {
    if (!item.extension.equals("pdf", ignoreCase = true)) return
    val key = item.uriKey
    thumb.tag = key
    val cached = PdfThumbnailCache.getCachedSync(key)
    if (cached != null && !cached.isRecycled) {
      thumb.setCoverBitmap(cached, animate = false)
      return
    }
    PdfThumbnailCache.loadAsync(context, key) { bmp ->
      if (bmp != null && !bmp.isRecycled && thumb.tag == key) {
        thumb.setCoverBitmap(bmp, animate = true)
      }
    }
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
        val sig = "${item.displayName.trim().lowercase()}|${item.extension.trim().lowercase()}|${item.totalPages}"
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
