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
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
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
  val clearAction: Int,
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
  bgGradient = intArrayOf(0xFF0C0E14.toInt(), 0xFF06070A.toInt(), 0xFF050608.toInt()),
  topSpotlight = 0x26EF4444,
  heroGradient = intArrayOf(0xFF151924.toInt(), 0xFF0E1017.toInt()),
  cardBg = 0xFF10131A.toInt(),
  cardBorder = 0x1EFFFFFF,
  textPrimary = 0xFFF3F4F6.toInt(),
  textSecondary = 0xFF9CA3AF.toInt(),
  monoFormats = 0xFF7B8494.toInt(),
  clearAction = 0xFFF87171.toInt(),
  trashTint = 0xFF6B7280.toInt(),
  logoGlow = 0x45DC2626,
  ripple = 0x22FFFFFF,
  progressTrack = 0x14FFFFFF,
)

private val LightHomeColors = HomeColors(
  bgGradient = intArrayOf(0xFFF8F9FC.toInt(), 0xFFF1F4F9.toInt(), 0xFFEAEFF6.toInt()),
  topSpotlight = 0x14DC2626,
  heroGradient = intArrayOf(0xFFFFFFFF.toInt(), 0xFFF8FAFD.toInt()),
  cardBg = 0xFFFFFFFF.toInt(),
  cardBorder = 0x140F172A,
  textPrimary = 0xFF0F172A.toInt(),
  textSecondary = 0xFF4B5563.toInt(),
  monoFormats = 0xFF64748B.toInt(),
  clearAction = 0xFFDC2626.toInt(),
  trashTint = 0xFF94A3B8.toInt(),
  logoGlow = 0x28DC2626,
  ripple = 0x160F172A,
  progressTrack = 0x120F172A,
)

internal class QuickOpenView(
  context: Context,
  initialDarkMode: Boolean,
  private val onPickDocument: () -> Unit,
  private val onOpenRecent: (SavedDocumentState) -> Unit,
  private val onDeleteRecent: (SavedDocumentState) -> Unit,
  private val onClearAllRecent: () -> Unit,
) : FrameLayout(context) {

  private val crimsonPrimary = 0xFFEF4444.toInt()
  private val crimsonDark = 0xFFDC2626.toInt()

  private var darkTheme = initialDarkMode
  private var recents: List<SavedDocumentState> = emptyList()
  private var searchQuery = ""
  private var topInsetPx = 0
  private var bottomInsetPx = 0
  private var imeBottomPx = 0
  private var updatingSearchInternally = false
  private var lastListBuildMs = 0L
  private var hasAnimatedInitialList = false

  private val topSpotlightView: View
  private val scrollView: ScrollView
  private val contentCol: LinearLayout
  private val heroCard: LinearLayout
  private val logoGlowBox: FrameLayout
  private val titleText: TextView
  private val subtitleText: TextView
  private val formatsLine: TextView
  private val recentHeaderTitle: TextView
  private val clearAllBtn: TextView
  private val searchBar: LinearLayout
  private val searchIcon: VectorIconView
  private val searchInput: EditText
  private val searchClearBtn: VectorIconView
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

    // Hero card
    heroCard = LinearLayout(context).apply {
      orientation = LinearLayout.VERTICAL
      gravity = Gravity.CENTER_HORIZONTAL
      setPadding(context.dp(22f), context.dp(28f), context.dp(22f), context.dp(24f))
      elevation = context.dpF(4f)
    }

    logoGlowBox = FrameLayout(context)
    val logoImg = ImageView(context).apply {
      setImageResource(R.drawable.rh_logo)
      scaleType = ImageView.ScaleType.CENTER_CROP
      contentDescription = "RH-Reader"
      outlineProvider = object : ViewOutlineProvider() {
        override fun getOutline(view: View, outline: android.graphics.Outline) {
          outline.setRoundRect(0, 0, view.width, view.height, context.dpF(15f))
        }
      }
      clipToOutline = true
    }
    logoGlowBox.addView(
      logoImg,
      LayoutParams(context.dp(70f), context.dp(70f), Gravity.CENTER),
    )
    heroCard.addView(logoGlowBox, LinearLayout.LayoutParams(context.dp(96f), context.dp(96f)))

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
          colors = intArrayOf(crimsonPrimary, crimsonDark),
          radiusPx = context.dpF(14f),
          orientation = GradientDrawable.Orientation.LEFT_RIGHT,
        ),
        0x33FFFFFF,
      )
      elevation = context.dpF(3f)
      isClickable = true
      attachPressScale(0.985f)
      setOnClickListener { hideKeyboard(); onPickDocument() }

      val folderIcon = VectorIconView(context, IconKind.FOLDER_OPEN, Color.WHITE)
      addView(folderIcon, LinearLayout.LayoutParams(context.dp(20f), context.dp(20f)))

      val openLabel = TextView(context).apply {
        text = "Open Document"
        setTextColor(Color.WHITE)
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

    contentCol.addView(
      heroCard,
      LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT),
    )

    // Continue Reading header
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

    // Search bar (shown when recents >= 4 or searchQuery non-empty)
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
        bottomMargin = context.dp(12f)
      },
    )

    // Recents list container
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
    heroCard.background = gradientRect(p.heroGradient, context.dpF(24f), GradientDrawable.Orientation.TOP_BOTTOM, p.cardBorder, stroke1)
    logoGlowBox.background = radialGlow(p.logoGlow, context.dpF(48f))
    titleText.setTextColor(p.textPrimary)
    subtitleText.setTextColor(p.textSecondary)
    formatsLine.setTextColor(p.monoFormats)

    recentHeaderTitle.setTextColor(p.textPrimary)
    clearAllBtn.setTextColor(p.clearAction)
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
    if (list.isEmpty() && searchQuery.isNotEmpty()) {
      clearSearchQuietly()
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

  private fun formatAccentFor(ext: String, dark: Boolean): FormatAccent =
    when (ext.lowercase()) {
      "pdf" -> if (dark) {
        FormatAccent(0x26EF4444, 0x44EF4444, 0xFFFCA5A5.toInt(), 0xFFEF4444.toInt())
      } else {
        FormatAccent(0x16DC2626, 0x33DC2626, 0xFFB91C1C.toInt(), 0xFFDC2626.toInt())
      }
      "docx", "doc" -> if (dark) {
        FormatAccent(0x263B82F6, 0x443B82F6, 0xFF93C5FD.toInt(), 0xFF3B82F6.toInt())
      } else {
        FormatAccent(0x162563EB, 0x332563EB, 0xFF1D4ED8.toInt(), 0xFF2563EB.toInt())
      }
      "xlsx", "xlsm", "xls", "csv", "tsv" -> if (dark) {
        FormatAccent(0x2610B981, 0x4410B981, 0xFF6EE7B7.toInt(), 0xFF10B981.toInt())
      } else {
        FormatAccent(0x16059669, 0x33059669, 0xFF047857.toInt(), 0xFF059669.toInt())
      }
      "pptx", "ppt" -> if (dark) {
        FormatAccent(0x26F59E0B, 0x44F59E0B, 0xFFFCD34D.toInt(), 0xFFF59E0B.toInt())
      } else {
        FormatAccent(0x16D97706, 0x33D97706, 0xFFB45309.toInt(), 0xFFD97706.toInt())
      }
      else -> if (dark) {
        FormatAccent(0x268B5CF6, 0x448B5CF6, 0xFFC4B5FD.toInt(), 0xFF8B5CF6.toInt())
      } else {
        FormatAccent(0x167C3AED, 0x337C3AED, 0xFF6D28D9.toInt(), 0xFF7C3AED.toInt())
      }
    }

  private fun rebuildRecentsList() {
    val p = if (darkTheme) DarkHomeColors else LightHomeColors
    val stroke1 = context.dp(1f).coerceAtLeast(1)

    clearAllBtn.visibility = if (recents.isNotEmpty()) VISIBLE else GONE
    val showSearch = recents.size >= 4 || searchQuery.isNotEmpty()
    searchBar.visibility = if (showSearch) VISIBLE else GONE

    recentsContainer.removeAllViews()

    val q = searchQuery.trim()
    val filtered = if (q.isEmpty()) {
      recents
    } else {
      recents.filter {
        it.displayName.contains(q, ignoreCase = true) || it.extension.contains(q, ignoreCase = true)
      }
    }

    if (recents.isEmpty()) {
      recentsContainer.addView(
        buildMessageCard(
          "Open any PDF, Office, Markdown, or text file. Your reading positions save automatically with no history limit.",
          p,
          stroke1,
        ),
      )
      return
    }

    if (filtered.isEmpty()) {
      recentsContainer.addView(
        buildMessageCard("No recent files match \"$searchQuery\".", p, stroke1),
      )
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
        append("  ·  Single page")
      }
    }

    return LinearLayout(context).apply {
      orientation = LinearLayout.VERTICAL
      background = withRipple(roundRect(p.cardBg, context.dpF(16f), p.cardBorder, stroke1), p.ripple)
      isClickable = true
      attachPressScale(0.985f)
      setOnClickListener { hideKeyboard(); onOpenRecent(item) }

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
        val nameTv = TextView(context).apply {
          text = item.displayName
          setTextColor(p.textPrimary)
          setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
          typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
          maxLines = 1
          ellipsize = TextUtils.TruncateAt.END
        }
        val subTv = TextView(context).apply {
          text = subtitle
          setTextColor(p.textSecondary)
          setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
          maxLines = 1
          ellipsize = TextUtils.TruncateAt.END
        }
        textCol.addView(nameTv)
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

      // Subtle 2dp hairline reading progress bar along the bottom edge of the card.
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
