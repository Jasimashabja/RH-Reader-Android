package com.rhreader.app.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Typeface
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.roundToInt

/**
 * Lightweight on-demand liquid-glass Jump-to-Page overlay:
 * numeric input, touch-scrubbable bar, quick Single/Scroll toggle, and 1-tap Return-to-Previous-Page.
 */
@SuppressLint("ClickableViewAccessibility")
internal class JumpToPageOverlayView(
  context: Context,
  private val onDismiss: () -> Unit,
  private val onJumpToPage: (Int) -> Unit,
  private val onToggleSinglePageMode: () -> Unit,
) : FrameLayout(context) {

  private val accentBurgundy = 0xFF8F0B2F.toInt()
  private val accentCream = 0xFFF3DEC8.toInt()
  private val card: LinearLayout
  private val titleView: TextView
  private val modeChip: TextView
  private val inputField: EditText
  private val goButton: TextView
  private val scrubContainer: FrameLayout
  private val scrubTrack: FrameLayout
  private val scrubFill: View
  private val scrubThumb: View
  private val thumbSizePx = context.dp(16f)
  private val footerRow: LinearLayout
  private val hintView: TextView
  private val returnChip: TextView

  private var totalPages = 1
  private var selectedPage = 1
  private var returnTargetPage: Int? = null
  private var singlePageActive = false
  private var updatingTextInternally = false
  private var bottomImeInsetPx = 0
  private var isDismissing = false

  init {
    setBackgroundColor(0x70000000)
    isClickable = true
    setOnClickListener { dismissOverlay() }

    card = LinearLayout(context).apply {
      orientation = LinearLayout.VERTICAL
      val p = context.dp(20f)
      setPadding(p, p, p, p)
      isClickable = true
    }

    // Header row: Page progress title + subtle Single/Scroll view chip
    val headerRow = LinearLayout(context).apply {
      orientation = LinearLayout.HORIZONTAL
      gravity = Gravity.CENTER_VERTICAL
    }
    titleView = TextView(context).apply {
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
      typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
      fontFeatureSettings = "tnum"
    }
    headerRow.addView(titleView, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

    modeChip = TextView(context).apply {
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
      typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
      setPadding(context.dp(11f), context.dp(5f), context.dp(11f), context.dp(5f))
      isClickable = true
      attachPressScale(0.95f)
      setOnClickListener {
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        singlePageActive = !singlePageActive
        updateModeChipText()
        onToggleSinglePageMode()
      }
    }
    headerRow.addView(modeChip)
    card.addView(headerRow)

    val row = LinearLayout(context).apply {
      orientation = LinearLayout.HORIZONTAL
      gravity = Gravity.CENTER_VERTICAL
    }

    inputField = EditText(context).apply {
      inputType = InputType.TYPE_CLASS_NUMBER
      imeOptions = EditorInfo.IME_ACTION_GO
      isSingleLine = true
      setSelectAllOnFocus(true)
      filters = arrayOf(InputFilter.LengthFilter(6))
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
      typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
      val ph = context.dp(14f)
      val pv = context.dp(11f)
      setPadding(ph, pv, ph, pv)
      setOnEditorActionListener { _, actionId, _ ->
        if (actionId == EditorInfo.IME_ACTION_GO || actionId == EditorInfo.IME_ACTION_DONE) {
          submit()
          true
        } else {
          false
        }
      }
      addTextChangedListener(object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
        override fun afterTextChanged(s: Editable?) {
          if (updatingTextInternally) return
          s?.toString()?.trim()?.toIntOrNull()?.let { n ->
            selectedPage = n.coerceIn(1, totalPages)
            updateScrubFill()
          }
        }
      })
    }
    row.addView(
      inputField,
      LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
    )

    goButton = TextView(context).apply {
      text = "Go"
      setTextColor(0xFFFFF5EB.toInt())
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
      typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
      gravity = Gravity.CENTER
      val ph = context.dp(18f)
      val pv = context.dp(11f)
      setPadding(ph, pv, ph, pv)
      background = withRipple(roundRect(accentBurgundy, context.dpF(12f)), 0x33FFF0E0)
      attachPressScale(0.96f)
      setOnClickListener { submit() }
    }
    row.addView(
      goButton,
      LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
        marginStart = context.dp(10f)
      },
    )

    card.addView(
      row,
      LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
        topMargin = context.dp(14f)
      },
    )

    scrubContainer = FrameLayout(context)
    scrubTrack = FrameLayout(context)
    scrubFill = View(context).apply {
      background = roundRect(accentCream, context.dpF(6f))
    }
    scrubTrack.addView(
      scrubFill,
      LayoutParams(context.dp(8f), LayoutParams.MATCH_PARENT),
    )
    scrubContainer.addView(
      scrubTrack,
      LayoutParams(LayoutParams.MATCH_PARENT, context.dp(6f), Gravity.CENTER_VERTICAL),
    )
    scrubThumb = View(context).apply {
      background = roundRect(accentCream, thumbSizePx * 0.5f, accentBurgundy, context.dp(2f).coerceAtLeast(2))
      elevation = context.dpF(3f)
    }
    scrubContainer.addView(
      scrubThumb,
      LayoutParams(thumbSizePx, thumbSizePx, Gravity.CENTER_VERTICAL),
    )
    scrubContainer.setOnTouchListener { v, ev ->
      when (ev.actionMasked) {
        MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
          val w = v.width.toFloat().coerceAtLeast(1f)
          val f = (ev.x / w).coerceIn(0f, 1f)
          val page = (1 + (f * (totalPages - 1)).roundToInt()).coerceIn(1, totalPages)
          if (page != selectedPage) {
            selectedPage = page
            v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            setTextQuietly(page.toString())
            updateScrubFill()
          }
          true
        }
        else -> true
      }
    }
    scrubTrack.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updateScrubFill() }

    card.addView(
      scrubContainer,
      LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, context.dp(28f)).apply {
        topMargin = context.dp(16f)
      },
    )

    footerRow = LinearLayout(context).apply {
      orientation = LinearLayout.HORIZONTAL
      gravity = Gravity.CENTER_VERTICAL
    }
    hintView = TextView(context).apply {
      text = "Drag bar or enter page"
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
    }
    footerRow.addView(hintView, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

    returnChip = TextView(context).apply {
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
      typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
      setPadding(context.dp(10f), context.dp(4f), context.dp(10f), context.dp(4f))
      isClickable = true
      attachPressScale(0.95f)
      visibility = GONE
      setOnClickListener {
        val target = returnTargetPage ?: return@setOnClickListener
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        hideKeyboard()
        visibility = GONE
        onJumpToPage(target.coerceIn(1, totalPages))
      }
    }
    footerRow.addView(returnChip)

    card.addView(
      footerRow,
      LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
        topMargin = context.dp(8f)
      },
    )

    addView(
      card,
      LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER),
    )
    updateOuterPadding()
    visibility = GONE
  }

  private fun updateModeChipText() {
    modeChip.text = if (singlePageActive) "Single Page" else "Scroll View"
  }

  fun show(
    currentPageOneBased: Int,
    total: Int,
    darkMode: Boolean,
    singlePageMode: Boolean = false,
    previousPageOneBased: Int? = null,
  ) {
    isDismissing = false
    totalPages = total.coerceAtLeast(1)
    selectedPage = currentPageOneBased.coerceIn(1, totalPages)
    singlePageActive = singlePageMode
    updateModeChipText()

    val validReturn = previousPageOneBased?.takeIf { it in 1..totalPages && it != selectedPage }
    returnTargetPage = validReturn
    if (validReturn != null) {
      returnChip.text = "Back to p. $validReturn"
      returnChip.visibility = VISIBLE
    } else {
      returnChip.visibility = GONE
    }

    val pct = ((selectedPage.toFloat() / totalPages.toFloat()) * 100f).roundToInt().coerceIn(0, 100)
    titleView.text = "Page $selectedPage of $totalPages  ·  $pct%"
    setTextQuietly(selectedPage.toString())
    applyTheme(darkMode)
    animate().cancel()
    card.animate().cancel()
    alpha = 0f
    card.scaleX = 0.94f
    card.scaleY = 0.94f
    visibility = VISIBLE
    animate().alpha(1f).setDuration(140L).start()
    card.animate().scaleX(1f).scaleY(1f).setDuration(160L).start()
    post { updateScrubFill() }
  }

  fun applyTheme(darkMode: Boolean) {
    val cardBg = if (darkMode) 0xF51A0B12.toInt() else 0xFAFFFBF8.toInt()
    val topBorder = if (darkMode) 0x38FFF0E0 else 0x266E0826
    val bottomBorder = if (darkMode) 0x10FFF0E0 else 0x126E0826
    val cardBorder = if (darkMode) 0x28FFF0E0 else 0x1E6E0826
    val fieldBg = if (darkMode) 0xFF26111B.toInt() else 0xFFF7EFEA.toInt()
    val primaryText = if (darkMode) 0xFFFFF5EB.toInt() else 0xFF2B0A16.toInt()
    val secondaryText = if (darkMode) 0xFFCDB8C0.toInt() else 0xFF7A5662.toInt()
    val trackBg = if (darkMode) 0x26FFF0E0 else 0x1C6E0826
    val chipBg = if (darkMode) 0x24FFF0E0 else 0x148F0B2F
    val chipBorder = if (darkMode) 0x3AFFF0E0 else 0x2C8F0B2F
    val chipText = if (darkMode) 0xFFFFF0E0.toInt() else 0xFF7D0A29.toInt()
    val chipRipple = if (darkMode) 0x24FFF0E0 else 0x1A8F0B2F
    val stroke1 = context.dp(1f).coerceAtLeast(1)

    card.background = glassPanel(cardBg, context.dpF(20f), topBorder, bottomBorder, stroke1)
    titleView.setTextColor(primaryText)
    modeChip.setTextColor(chipText)
    modeChip.background = withRipple(roundRect(chipBg, context.dpF(12f), chipBorder, stroke1), chipRipple)
    returnChip.setTextColor(chipText)
    returnChip.background = withRipple(roundRect(chipBg, context.dpF(12f), chipBorder, stroke1), chipRipple)
    inputField.background = roundRect(fieldBg, context.dpF(12f), cardBorder, stroke1)
    inputField.setTextColor(primaryText)
    scrubTrack.background = roundRect(trackBg, context.dpF(6f))
    hintView.setTextColor(secondaryText)
  }

  fun setImeBottomInset(px: Int) {
    if (bottomImeInsetPx != px) {
      bottomImeInsetPx = px
      updateOuterPadding()
    }
  }

  private fun updateOuterPadding() {
    val padH = context.dp(28f)
    setPadding(padH, 0, padH, bottomImeInsetPx)
  }

  fun dismissOverlay() {
    if (visibility != VISIBLE || isDismissing) return
    isDismissing = true
    hideKeyboard()
    animate().cancel()
    card.animate().cancel()
    animate()
      .alpha(0f)
      .setDuration(120L)
      .withEndAction {
        isDismissing = false
        visibility = GONE
        alpha = 1f
      }
      .start()
    card.animate().scaleX(0.95f).scaleY(0.95f).setDuration(120L).start()
    onDismiss()
  }

  private fun submit() {
    val parsed = inputField.text?.toString()?.trim()?.toIntOrNull() ?: selectedPage
    val target = parsed.coerceIn(1, totalPages)
    hideKeyboard()
    visibility = GONE
    onJumpToPage(target)
  }

  private fun setTextQuietly(text: String) {
    updatingTextInternally = true
    inputField.setText(text)
    inputField.setSelection(text.length)
    updatingTextInternally = false
  }

  private fun updateScrubFill() {
    val trackW = scrubTrack.width
    if (trackW <= 0) return
    val fraction = ((selectedPage - 1).toFloat() / (totalPages - 1).coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)
    val fillW = (trackW * fraction.coerceAtLeast(0.02f)).roundToInt().coerceAtLeast(4)
    val lp = scrubFill.layoutParams
    if (lp.width != fillW) {
      lp.width = fillW
      scrubFill.layoutParams = lp
    }
    val maxThumbX = (trackW - thumbSizePx).coerceAtLeast(0).toFloat()
    scrubThumb.translationX = maxThumbX * fraction
    val pct = ((selectedPage.toFloat() / totalPages.toFloat()) * 100f).roundToInt().coerceIn(0, 100)
    titleView.text = "Page $selectedPage of $totalPages  ·  $pct%"
  }

  private fun hideKeyboard() {
    val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
    imm?.hideSoftInputFromWindow(windowToken, 0)
    inputField.clearFocus()
  }
}
