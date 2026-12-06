package com.rhreader.app.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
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

/** Lightweight pure-Android Jump-to-Page overlay with numeric input + touch-scrubbable bar. */
@SuppressLint("ClickableViewAccessibility")
internal class JumpToPageOverlayView(
  context: Context,
  private val onDismiss: () -> Unit,
  private val onJumpToPage: (Int) -> Unit,
) : FrameLayout(context) {

  private val crimson = 0xFFDC2626.toInt()
  private val card: LinearLayout
  private val titleView: TextView
  private val inputField: EditText
  private val goButton: TextView
  private val scrubContainer: FrameLayout
  private val scrubTrack: FrameLayout
  private val scrubFill: View
  private val scrubThumb: View
  private val thumbSizePx = context.dp(16f)
  private val hintView: TextView

  private var totalPages = 1
  private var selectedPage = 1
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

    titleView = TextView(context).apply {
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
      typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
      fontFeatureSettings = "tnum"
    }
    card.addView(titleView)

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
      setTextColor(Color.WHITE)
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
      typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
      gravity = Gravity.CENTER
      val ph = context.dp(18f)
      val pv = context.dp(11f)
      setPadding(ph, pv, ph, pv)
      background = withRipple(roundRect(crimson, context.dpF(12f)), 0x33FFFFFF)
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
      background = roundRect(crimson, context.dpF(6f))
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
      background = roundRect(crimson, thumbSizePx * 0.5f, Color.WHITE, context.dp(2f).coerceAtLeast(2))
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

    hintView = TextView(context).apply {
      text = "Drag bar or enter page · Tap outside to close"
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
    }
    card.addView(
      hintView,
      LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
        topMargin = context.dp(4f)
      },
    )

    addView(
      card,
      LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER),
    )
    updateOuterPadding()
    visibility = GONE
  }

  fun show(currentPageOneBased: Int, total: Int, darkMode: Boolean) {
    isDismissing = false
    totalPages = total.coerceAtLeast(1)
    selectedPage = currentPageOneBased.coerceIn(1, totalPages)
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
    val cardBg = if (darkMode) 0xF512151F.toInt() else 0xFAFFFFFF.toInt()
    val topBorder = if (darkMode) 0x38FFFFFF else 0x240F172A
    val bottomBorder = if (darkMode) 0x0EFFFFFF else 0x120F172A
    val cardBorder = if (darkMode) 0x24FFFFFF else 0x1A0F172A
    val fieldBg = if (darkMode) 0xFF1A1E29.toInt() else 0xFFF1F5F9.toInt()
    val primaryText = if (darkMode) 0xFFF3F4F6.toInt() else 0xFF0F172A.toInt()
    val secondaryText = if (darkMode) 0xFF9CA3AF.toInt() else 0xFF4B5563.toInt()
    val trackBg = if (darkMode) 0x26FFFFFF else 0x1C0F172A

    card.background = glassPanel(cardBg, context.dpF(20f), topBorder, bottomBorder, context.dp(1f).coerceAtLeast(1))
    titleView.setTextColor(primaryText)
    inputField.background = roundRect(fieldBg, context.dpF(12f), cardBorder, context.dp(1f).coerceAtLeast(1))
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
