package com.rhreader.app.ui

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.util.TypedValue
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
import android.widget.ScrollView
import android.widget.TextView
import com.rhreader.app.R
import com.rhreader.app.data.SavedDocumentState

private data class HomeColors(
  val bgGradient: IntArray,
  val topSpotlight: Int,
  val heroGradient: IntArray,
  val cardBg: Int,
  val cardBorder: Int,
  val textPrimary: Int,
  val textSecondary: Int,
  val monoFormats: Int,
  val accentAction: Int,
  val chipBg: Int,
  val chipBorder: Int,
  val chipText: Int,
  val activeChipBg: Int,
  val activeChipText: Int,
  val trashTint: Int,
  val logoGlow: Int,
  val ripple: Int,
  val progressTrack: Int,
)

private data class FormatAccent(
  val bg: Int,
  val border: Int,
  val text: Int,
  val bar: Int,
)

private val DarkHomeColors = HomeColors(
  bgGradient = intArrayOf(0xFF14080E.toInt(), 0xFF0A0508.toInt(), 0xFF060305.toInt()),
  topSpotlight = 0x33A8143D,
  heroGradient = intArrayOf(0xFF1D0D15.toInt(), 0xFF12080D.toInt()),
  cardBg = 0xFF160B10.toInt(),
  cardBorder = 0x24FFF0E0,
  textPrimary = 0xFFFFF5EB.toInt(),
  textSecondary = 0xFFCDB4BE.toInt(),
  monoFormats = 0xFFA58692.toInt(),
  accentAction = 0xFFF3DEC8.toInt(),
  chipBg = 0x22FFF0E0,
  chipBorder = 0x34FFF0E0,
  chipText = 0xFFFFF0E0.toInt(),
  activeChipBg = 0xFF8F0B2F.toInt(),
  activeChipText = 0xFFFFF5EB.toInt(),
  trashTint = 0xFF9C7E8A.toInt(),
  logoGlow = 0x529F1239,
  ripple = 0x22FFF0E0,
  progressTrack = 0x1EFFF0E0,
)

private val LightHomeColors = HomeColors(
  bgGradient = intArrayOf(0xFFFFFCFA.toInt(), 0xFFFAF4F0.toInt(), 0xFFF3EAE4.toInt()),
  topSpotlight = 0x1A9F1239,
  heroGradient = intArrayOf(0xFFFFFFFF.toInt(), 0xFFFFF9F5.toInt()),
  cardBg = 0xFFFFFFFF.toInt(),
  cardBorder = 0x186E0826,
  textPrimary = 0xFF2A0A16.toInt(),
  textSecondary = 0xFF73535F.toInt(),
  monoFormats = 0xFF8C6B77.toInt(),
  accentAction = 0xFF8F0B2F.toInt(),
  chipBg = 0x128F0B2F,
  chipBorder = 0x268F0B2F,
  chipText = 0xFF7D0A29.toInt(),
  activeChipBg = 0xFF8F0B2F.toInt(),
  activeChipText = 0xFFFFF5EB.toInt(),
  trashTint = 0xFF9D7E8A.toInt(),
  logoGlow = 0x309F1239,
  ripple = 0x186E0826,
  progressTrack = 0x186E0826,
)

internal class QuickOpenView(
  context: Context,
  initialDarkMode: Boolean,
  initialHistoryLimit: Int,
  private val onPickDocument: () -> Unit,
  private val onOpenRecent: (SavedDocumentState) -> Unit,
  private val onTogglePin: (SavedDocumentState) -> Unit,
  private val onDeleteRecent: (SavedDocumentState) -> Unit,
  private val onClearAllRecent: () -> Unit,
  private val onChangeHistoryLimit: (Int) -> Unit,
  private val onToggleTheme: () -> Unit,
) : FrameLayout(context) {

  private val burgundyStart = 0xFF9F1239.toInt()
  private val burgundyEnd = 0xFF6B0825.toInt()
  private val creamOnBurgundy = 0xFFFFF5EB.toInt()
  private val limitPresets = intArrayOf(5, 10, 20, 50, 0)

  private var darkTheme = initialDarkMode
  private var historyLimit = initialHistoryLimit
  private var recents: List<SavedDocumentState> = emptyList()
  private var searchQuery = ""
  private var activeFilter = "All"
  private var topInsetPx = 0
  private var bottomInsetPx = 0
  private var imeBottomPx = 0
  private var updatingSearchInternally = false
  private var lastListBuildMs = 0L
  private var hasAnimatedInitialList = false

  private val topSpotlightView: View
  private val scrollView: ScrollView
  private val contentCol: LinearLayout
  private val heroFrame: FrameLayout
  private val heroThemeBtn: FrameLayout
  private val logoGlowBox: FrameLayout
  private val titleText: TextView
  private val subtitleText: TextView
  private val formatsLine: TextView
  private val recentHeaderTitle: TextView
  private val limitChipBtn: TextView
  private val clearAllBtn: TextView
  private val searchBar: LinearLayout
  private val searchIcon: VectorIconView
  private val searchInput: EditText
  private val searchClearBtn: VectorIconView
  private val filterScroll: HorizontalScrollView
  private val filterRow: LinearLayout
  private val recentsContainer: LinearLayout

  init {
    topSpotlightView = View(context)
    addView(
      topSpotlightView,
      LayoutParams(LayoutParams.MATCH_PARENT, context.dp(260f), Gravity.TOP),
    )

    scrollView = ScrollView(context).apply {
      isVerticalScrollBarEnabled = false
      clipToPadding = false
    }

    contentCol = LinearLayout(context).apply {
      orientation = LinearLayout.VERTICAL
      isFocusableInTouchMode = true
      descendantFocusability = ViewGroup.FOCUS_BEFORE_DESCENDANTS
    }

    heroFrame = FrameLayout(context).apply {
      elevation = context.dpF(4f)
    }

    val heroCard = LinearLayout(context).apply {
      orientation = LinearLayout.VERTICAL
      gravity = Gravity.CENTER_HORIZONTAL
      setPadding(context.dp(22f), context.dp(28f), context.dp(22f), context.dp(24f))
    }

    logoGlowBox = FrameLayout(context)
    val logoImg = ImageView(context).apply {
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
    logoGlowBox.addView(
      logoImg,
      LayoutParams(context.dp(72f), context.dp(72f), Gravity.CENTER),
    )
    heroCard.addView(logoGlowBox, LinearLayout.LayoutParams(context.dp(98f), context.dp(98f)))

    titleText = TextView(context).apply {
      text = "RH-Reader"
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
      typeface = Typeface.create("sans-serif", Typeface.BOLD)
      letterSpacing = -0.02f
    }
    heroCard.addView(
      titleText,
      LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
        topMargin = context.dp(12f)
      },
    )

    subtitleText = TextView(context).apply {
      text = "Pure distraction-free reading"
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
    }
    heroCard.addView(
      subtitleText,
      LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
        topMargin = context.dp(4f)
      },
    )

    formatsLine = TextView(context).apply {
      text = "PDF · DOCX · PPTX · XLSX · XLS · DOC · MD · TXT"
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
      typeface = Typeface.MONOSPACE
      letterSpacing = 0.04f
      gravity = Gravity.CENTER
    }
    heroCard.addView(
      formatsLine,
      LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
        topMargin = context.dp(14f)
      },
    )

    val openBtn = LinearLayout(context).apply {
      orientation = LinearLayout.HORIZONTAL
      gravity = Gravity.CENTER
      setPadding(0, context.dp(14f), 0, context.dp(14f))
      background = withRipple(
        gradientRect(
          colors = intArrayOf(burgundyStart, burgundyEnd),
          radiusPx = context.dpF(14f),
          orientation = GradientDrawable.Orientation.LEFT_RIGHT,
        ),
        0x33FFF0E0,
      )
      elevation = context.dpF(3f)
      isClickable = true
      attachPressScale(0.985f)
      setOnClickListener { hideKeyboard(); onPickDocument() }

      val folderIcon = VectorIconView(context, IconKind.FOLDER_OPEN, creamOnBurgundy)
      addView(folderIcon, LinearLayout.LayoutParams(context.dp(20f), context.dp(20f)))

      val openLabel = TextView(context).apply {
        text = "Open Document"
        setTextColor(creamOnBurgundy)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
      }
      addView(
        openLabel,
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
          marginStart = context.dp(10f)
        },
      )
    }
    heroCard.addView(
      openBtn,
      LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
        topMargin = context.dp(20f)
      },
    )

    heroFrame.addView(heroCard, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

    // Whisper-quiet Light/Dark icon tucked cleanly in top-right of hero card
    heroThemeBtn = FrameLayout(context).apply {
      isClickable = true
      contentDescription = "Toggle Light or Dark mode"
      attachPressScale(0.92f)
      setOnClickListener {
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        onToggleTheme()
      }
    }
    heroFrame.addView(
      heroThemeBtn,
      LayoutParams(context.dp(34f), context.dp(34f), Gravity.TOP or Gravity.END).apply {
        topMargin = context.dp(14f)
        marginEnd = context.dp(14f)
      },
    )

    contentCol.addView(
      heroFrame,
      LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT),
    )

    val headerRow = LinearLayout(context).apply {
      orientation = LinearLayout.HORIZONTAL
      gravity = Gravity.CENTER_VERTICAL
      setPadding(context.dp(4f), context.dp(20f), context.dp(4f), context.dp(10f))
    }
    recentHeaderTitle = TextView(context).apply {
      text = "Continue Reading"
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
      typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
    }
    headerRow.addView(
      recentHeaderTitle,
      LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
    )

    limitChipBtn = TextView(context).apply {
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
      typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
      setPadding(context.dp(10f), context.dp(4f), context.dp(10f), context.dp(4f))
      isClickable = true
      attachPressScale(0.96f)
      setOnClickListener {
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        val curIdx = limitPresets.indexOf(historyLimit)
        val next = limitPresets[(curIdx + 1) % limitPresets.size]
        historyLimit = next
        updateLimitChipText()
        onChangeHistoryLimit(next)
      }
    }
    updateLimitChipText()
    headerRow.addView(
      limitChipBtn,
      LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
        marginEnd = context.dp(6f)
      },
    )

    clearAllBtn = TextView(context).apply {
      text = "Clear all"
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
      typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
      setPadding(context.dp(8f), context.dp(4f), context.dp(8f), context.dp(4f))
      visibility = GONE
      setOnClickListener {
        clearSearchQuietly()
        onClearAllRecent()
      }
    }
    headerRow.addView(clearAllBtn)
    contentCol.addView(headerRow)

    searchBar = LinearLayout(context).apply {
      orientation = LinearLayout.HORIZONTAL
      gravity = Gravity.CENTER_VERTICAL
      setPadding(context.dp(12f), context.dp(9f), context.dp(12f), context.dp(9f))
      visibility = GONE
    }
    searchIcon = VectorIconView(context, IconKind.SEARCH)
    searchBar.addView(searchIcon, LinearLayout.LayoutParams(context.dp(17f), context.dp(17f)))

    searchInput = EditText(context).apply {
      hint = "Filter recent documents..."
      background = null
      isSingleLine = true
      imeOptions = EditorInfo.IME_ACTION_SEARCH
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
      setOnEditorActionListener { _, actionId, _ ->
        if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE) {
          hideKeyboard()
          true
        } else {
          false
        }
      }
      setPadding(context.dp(9f), 0, context.dp(6f), 0)
      addTextChangedListener(object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
        override fun afterTextChanged(s: Editable?) {
          if (updatingSearchInternally) return
          searchQuery = s?.toString() ?: ""
          searchClearBtn.visibility = if (searchQuery.isNotEmpty()) VISIBLE else GONE
          rebuildRecentsList()
        }
      })
    }
    searchBar.addView(
      searchInput,
      LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
    )

    searchClearBtn = VectorIconView(context, IconKind.CLOSE).apply {
      visibility = GONE
      setOnClickListener {
        clearSearchQuietly()
        rebuildRecentsList()
      }
    }
    searchBar.addView(searchClearBtn, LinearLayout.LayoutParams(context.dp(18f), context.dp(18f)))
    contentCol.addView(
      searchBar,
      LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
        bottomMargin = context.dp(10f)
      },
    )

    filterRow = LinearLayout(context).apply {
      orientation = LinearLayout.HORIZONTAL
      gravity = Gravity.CENTER_VERTICAL
    }
    filterScroll = HorizontalScrollView(context).apply {
      isHorizontalScrollBarEnabled = false
      visibility = GONE
      addView(filterRow, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
    }
    contentCol.addView(
      filterScroll,
      LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
        bottomMargin = context.dp(12f)
      },
    )

    recentsContainer = LinearLayout(context).apply {
      orientation = LinearLayout.VERTICAL
    }
    contentCol.addView(
      recentsContainer,
      LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT),
    )

    scrollView.addView(
      contentCol,
      LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT),
    )
    addView(scrollView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

    updateScrollPadding()
    applyTheme(initialDarkMode)
    rebuildRecentsList()
  }

  private fun updateLimitChipText() {
    limitChipBtn.text = if (historyLimit <= 0) "Save: All" else "Save: $historyLimit"
  }

  fun setHistoryLimit(limit: Int) {
    if (historyLimit != limit) {
      historyLimit = limit
      updateLimitChipText()
    }
  }

  fun setSystemInsets(topPx: Int, bottomPx: Int, imePx: Int) {
    if (topInsetPx == topPx && bottomInsetPx == bottomPx && imeBottomPx == imePx) return
    topInsetPx = topPx
    bottomInsetPx = bottomPx
    imeBottomPx = imePx
    updateScrollPadding()
  }

  private fun updateScrollPadding() {
    val hPad = context.dp(20f)
    val vPad = context.dp(20f)
    scrollView.setPadding(
      hPad,
      topInsetPx + vPad,
      hPad,
      maxOf(bottomInsetPx, imeBottomPx) + vPad,
    )
  }

  fun applyTheme(dark: Boolean) {
    darkTheme = dark
    val p = if (dark) DarkHomeColors else LightHomeColors
    val stroke1 = context.dp(1f).coerceAtLeast(1)

    background = gradientRect(p.bgGradient)
    topSpotlightView.background = radialGlow(p.topSpotlight, context.dpF(220f))
    heroFrame.background = gradientRect(p.heroGradient, context.dpF(24f), GradientDrawable.Orientation.TOP_BOTTOM, p.cardBorder, stroke1)
    logoGlowBox.background = radialGlow(p.logoGlow, context.dpF(48f))
    titleText.setTextColor(p.textPrimary)
    subtitleText.setTextColor(p.textSecondary)
    formatsLine.setTextColor(p.monoFormats)

    heroThemeBtn.background = withRipple(
      roundRect(p.chipBg, context.dpF(17f), p.chipBorder, stroke1),
      p.ripple,
    )
    heroThemeBtn.removeAllViews()
    heroThemeBtn.addView(
      VectorIconView(context, if (dark) IconKind.MOON else IconKind.SUN, p.chipText),
      LayoutParams(context.dp(17f), context.dp(17f), Gravity.CENTER),
    )

    recentHeaderTitle.setTextColor(p.textPrimary)
    limitChipBtn.setTextColor(p.chipText)
    limitChipBtn.background = withRipple(
      roundRect(p.chipBg, context.dpF(12f), p.chipBorder, stroke1),
      p.ripple,
    )
    clearAllBtn.setTextColor(p.accentAction)
    clearAllBtn.background = withRipple(roundRect(Color.TRANSPARENT, context.dpF(6f)), p.ripple)

    searchBar.background = roundRect(p.cardBg, context.dpF(14f), p.cardBorder, stroke1)
    searchIcon.setTint(p.textSecondary)
    searchInput.setTextColor(p.textPrimary)
    searchInput.setHintTextColor(p.textSecondary)
    searchClearBtn.setTint(p.textSecondary)

    rebuildRecentsList()
  }

  fun setRecentDocuments(list: List<SavedDocumentState>) {
    recents = list
    if (list.isEmpty()) {
      activeFilter = "All"
      if (searchQuery.isNotEmpty()) clearSearchQuietly()
    }
    rebuildRecentsList()
    if (!hasAnimatedInitialList && list.isNotEmpty()) {
      hasAnimatedInitialList = true
      recentsContainer.alpha = 0f
      recentsContainer.animate().alpha(1f).setDuration(160L).start()
    }
  }

  fun refreshRelativeTimes() {
    if (recents.isNotEmpty() && System.currentTimeMillis() - lastListBuildMs >= 30_000L) {
      rebuildRecentsList()
    }
  }

  private fun clearSearchQuietly() {
    searchQuery = ""
    updatingSearchInternally = true
    searchInput.setText("")
    updatingSearchInternally = false
    searchClearBtn.visibility = GONE
  }

  private fun categoryFor(ext: String): String =
    when (ext.lowercase()) {
      "pdf" -> "PDF"
      "docx", "doc", "rtf" -> "Docs"
      "pptx", "ppt" -> "Slides"
      "xlsx", "xlsm", "xls", "csv", "tsv" -> "Sheets"
      else -> "Text"
    }

  private fun formatAccentFor(ext: String, dark: Boolean): FormatAccent =
    when (ext.lowercase()) {
      "pdf" -> if (dark) {
        FormatAccent(0x2E9F1239, 0x52F3DEC8, 0xFFFFF0E0.toInt(), 0xFFF3DEC8.toInt())
      } else {
        FormatAccent(0x168F0B2F, 0x338F0B2F, 0xFF7D0A29.toInt(), 0xFF8F0B2F.toInt())
      }
      "docx", "doc" -> if (dark) {
        FormatAccent(0x263B82F6, 0x443B82F6, 0xFF93C5FD.toInt(), 0xFF60A5FA.toInt())
      } else {
        FormatAccent(0x142563EB, 0x2E2563EB, 0xFF1D4ED8.toInt(), 0xFF2563EB.toInt())
      }
      "xlsx", "xlsm", "xls", "csv", "tsv" -> if (dark) {
        FormatAccent(0x2610B981, 0x4410B981, 0xFF6EE7B7.toInt(), 0xFF34D399.toInt())
      } else {
        FormatAccent(0x14059669, 0x2E059669, 0xFF047857.toInt(), 0xFF059669.toInt())
      }
      "pptx", "ppt" -> if (dark) {
        FormatAccent(0x26D97706, 0x44F59E0B, 0xFFFDE68A.toInt(), 0xFFF59E0B.toInt())
      } else {
        FormatAccent(0x14D97706, 0x2ED97706, 0xFFB45309.toInt(), 0xFFD97706.toInt())
      }
      else -> if (dark) {
        FormatAccent(0x268B5CF6, 0x448B5CF6, 0xFFC4B5FD.toInt(), 0xFFA78BFA.toInt())
      } else {
        FormatAccent(0x147C3AED, 0x2E7C3AED, 0xFF6D28D9.toInt(), 0xFF7C3AED.toInt())
      }
    }

  private fun rebuildFilterChips(p: HomeColors, stroke1: Int) {
    val presentCategories = LinkedHashSet<String>()
    for (item in recents) presentCategories.add(categoryFor(item.extension))

    if (recents.size < 4 || presentCategories.size < 2) {
      activeFilter = "All"
      filterScroll.visibility = GONE
      return
    }
    if (activeFilter != "All" && activeFilter !in presentCategories) {
      activeFilter = "All"
    }

    filterRow.removeAllViews()
    val ordered = ArrayList<String>(presentCategories.size + 1)
    ordered.add("All")
    for (cat in listOf("PDF", "Docs", "Slides", "Sheets", "Text")) {
      if (cat in presentCategories) ordered.add(cat)
    }

    val chipGap = context.dp(8f)
    for ((idx, label) in ordered.withIndex()) {
      val selected = label == activeFilter
      val chip = TextView(context).apply {
        text = label
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        typeface = Typeface.create("sans-serif-medium", if (selected) Typeface.BOLD else Typeface.NORMAL)
        setTextColor(if (selected) p.activeChipText else p.chipText)
        setPadding(context.dp(12f), context.dp(6f), context.dp(12f), context.dp(6f))
        background = withRipple(
          roundRect(
            if (selected) p.activeChipBg else p.chipBg,
            context.dpF(14f),
            if (selected) Color.TRANSPARENT else p.chipBorder,
            stroke1,
          ),
          p.ripple,
        )
        isClickable = true
        attachPressScale(0.95f)
        setOnClickListener {
          if (activeFilter != label) {
            activeFilter = label
            rebuildRecentsList()
          }
        }
      }
      filterRow.addView(
        chip,
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
          if (idx > 0) marginStart = chipGap
        },
      )
    }
    filterScroll.visibility = VISIBLE
  }

  private fun rebuildRecentsList() {
    val p = if (darkTheme) DarkHomeColors else LightHomeColors
    val stroke1 = context.dp(1f).coerceAtLeast(1)

    clearAllBtn.visibility = if (recents.isNotEmpty()) VISIBLE else GONE
    val showSearch = recents.size >= 4 || searchQuery.isNotEmpty()
    searchBar.visibility = if (showSearch) VISIBLE else GONE
    rebuildFilterChips(p, stroke1)

    recentsContainer.removeAllViews()

    val q = searchQuery.trim()
    val filtered = recents.filter { item ->
      val matchCat = activeFilter == "All" || categoryFor(item.extension) == activeFilter
      val matchQuery = q.isEmpty() ||
        item.displayName.contains(q, ignoreCase = true) ||
        item.extension.contains(q, ignoreCase = true)
      matchCat && matchQuery
    }

    if (recents.isEmpty()) {
      val limitHint = if (historyLimit <= 0) "unlimited saved history" else "up to $historyLimit saved files"
      recentsContainer.addView(
        buildMessageCard(
          "Open any PDF, Office, Markdown, or text file. Reading positions save automatically ($limitHint). Long-press any saved file to pin it.",
          p,
          stroke1,
        ),
      )
      return
    }

    if (filtered.isEmpty()) {
      val emptyMsg = if (q.isNotEmpty()) {
        "No recent files match \"$searchQuery\"."
      } else {
        "No $activeFilter files in recent history."
      }
      recentsContainer.addView(buildMessageCard(emptyMsg, p, stroke1))
      return
    }

    val nowMs = System.currentTimeMillis()
    lastListBuildMs = nowMs
    val cardGap = context.dp(10f)
    for ((idx, item) in filtered.withIndex()) {
      val card = buildRecentCard(item, nowMs, p, stroke1)
      recentsContainer.addView(
        card,
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
          if (idx > 0) topMargin = cardGap
        },
      )
    }
  }

  private fun buildMessageCard(text: String, p: HomeColors, stroke1: Int): TextView =
    TextView(context).apply {
      this.text = text
      setTextColor(p.textSecondary)
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
      setLineSpacing(context.dpF(4f), 1f)
      setPadding(context.dp(18f), context.dp(20f), context.dp(18f), context.dp(20f))
      background = roundRect(p.cardBg, context.dpF(16f), p.cardBorder, stroke1)
    }

  private fun buildRecentCard(
    item: SavedDocumentState,
    nowMs: Long,
    p: HomeColors,
    stroke1: Int,
  ): LinearLayout {
    val extUpper = item.extension.uppercase().ifBlank { "DOC" }.take(4)
    val accent = formatAccentFor(item.extension, darkTheme)
    val isPdf = item.extension.equals("pdf", ignoreCase = true)
    val progressFrac = if (isPdf && item.totalPages > 0) {
      ((item.pageIndex + 1).toFloat() / item.totalPages.toFloat()).coerceIn(0.03f, 1f)
    } else {
      0f
    }

    val subtitle = buildString {
      if (isPdf && item.totalPages > 0) {
        append("Page ${item.pageIndex + 1} of ${item.totalPages}")
      } else {
        append("Saved position")
      }
      val rel = formatRelativeTime(item.lastOpenedMs, nowMs)
      if (rel.isNotEmpty()) append("  ·  ").append(rel)
      if (item.singlePageMode && isPdf) {
        append("  ·  Single")
      }
    }

    val borderCol = if (item.pinned) p.chipBorder else p.cardBorder
    return LinearLayout(context).apply {
      orientation = LinearLayout.VERTICAL
      background = withRipple(roundRect(p.cardBg, context.dpF(16f), borderCol, stroke1), p.ripple)
      isClickable = true
      isLongClickable = true
      attachPressScale(0.985f)
      setOnClickListener { hideKeyboard(); onOpenRecent(item) }
      setOnLongClickListener {
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        onTogglePin(item)
        true
      }

      val row = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(context.dp(14f), context.dp(12f), context.dp(6f), context.dp(10f))

        val extBadge = TextView(context).apply {
          text = extUpper
          gravity = Gravity.CENTER
          setTextColor(accent.text)
          setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
          typeface = Typeface.create("sans-serif", Typeface.BOLD)
          background = roundRect(accent.bg, context.dpF(10f), accent.border, stroke1)
        }
        addView(extBadge, LinearLayout.LayoutParams(context.dp(42f), context.dp(42f)))

        val textCol = LinearLayout(context).apply {
          orientation = LinearLayout.VERTICAL
        }

        val nameRow = LinearLayout(context).apply {
          orientation = LinearLayout.HORIZONTAL
          gravity = Gravity.CENTER_VERTICAL
        }
        val nameTv = TextView(context).apply {
          text = item.displayName
          setTextColor(p.textPrimary)
          setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
          typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
          maxLines = 1
          ellipsize = TextUtils.TruncateAt.END
        }
        nameRow.addView(nameTv, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        if (item.pinned) {
          val pinTag = TextView(context).apply {
            text = "PIN"
            setTextColor(p.chipText)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setPadding(context.dp(6f), context.dp(2f), context.dp(6f), context.dp(2f))
            background = roundRect(p.chipBg, context.dpF(6f), p.chipBorder, stroke1)
          }
          nameRow.addView(
            pinTag,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
              marginStart = context.dp(6f)
            },
          )
        }

        val subTv = TextView(context).apply {
          text = subtitle
          setTextColor(p.textSecondary)
          setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
          maxLines = 1
          ellipsize = TextUtils.TruncateAt.END
        }
        textCol.addView(nameRow, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        textCol.addView(
          subTv,
          LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = context.dp(2f)
          },
        )
        addView(
          textCol,
          LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = context.dp(12f)
          },
        )

        val trashBtn = FrameLayout(context).apply {
          background = withRipple(roundRect(Color.TRANSPARENT, context.dpF(20f)), p.ripple)
          isClickable = true
          contentDescription = "Remove from history"
          setOnClickListener { onDeleteRecent(item) }
          val icon = VectorIconView(context, IconKind.TRASH, p.trashTint)
          addView(icon, LayoutParams(context.dp(18f), context.dp(18f), Gravity.CENTER))
        }
        addView(trashBtn, LinearLayout.LayoutParams(context.dp(40f), context.dp(40f)))
      }
      addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

      if (progressFrac > 0f) {
        val barH = context.dp(2f).coerceAtLeast(2)
        val track = LinearLayout(context).apply {
          orientation = LinearLayout.HORIZONTAL
          background = roundRect(p.progressTrack, barH.toFloat())
        }
        val fill = View(context).apply {
          background = roundRect(accent.bar, barH.toFloat())
        }
        val rem = View(context)
        track.addView(fill, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, progressFrac))
        track.addView(rem, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, (1f - progressFrac).coerceAtLeast(0.001f)))
        addView(
          track,
          LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, barH).apply {
            marginStart = context.dp(14f)
            marginEnd = context.dp(14f)
            bottomMargin = context.dp(8f)
          },
        )
      }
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
}
