package com.rhreader.app.ui

import android.content.Context
import android.content.res.ColorStateList
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.ImageView
import com.rhreader.app.R

internal enum class FolderSurfaceTheme {
  WHITE,
  PAPER,
  DARK,
}

internal data class FolderIconTokens(
  val containerColor: Int,
  val foregroundColor: Int,
)

/**
 * Single centralized registry for all RH-Reader library folder categories.
 * Maps file extensions to native 24x24 Android VectorDrawable resources and
 * WCAG AA-verified tonal container/foreground tokens across White, Warm Paper, and Dark themes.
 */
internal enum class FolderCategory(
  val key: String,
  val displayName: String,
  val extensions: Set<String>,
  val iconRes: Int,
  val whiteTokens: FolderIconTokens,
  val paperTokens: FolderIconTokens,
  val darkTokens: FolderIconTokens,
) {
  PDF(
    key = "PDF",
    displayName = "PDF Documents",
    extensions = setOf("pdf"),
    iconRes = R.drawable.ic_folder_pdf,
    whiteTokens = FolderIconTokens(containerColor = 0x1F7A162E, foregroundColor = 0xFF6D1226.toInt()),
    paperTokens = FolderIconTokens(containerColor = 0x1F7A162E, foregroundColor = 0xFF6D1226.toInt()),
    darkTokens = FolderIconTokens(containerColor = 0x36A8445A, foregroundColor = 0xFFF09EB0.toInt()),
  ),
  WORD(
    key = "Docs",
    displayName = "Word & Rich Text",
    extensions = setOf("docx", "doc", "rtf"),
    iconRes = R.drawable.ic_folder_word,
    whiteTokens = FolderIconTokens(containerColor = 0x1F25539E, foregroundColor = 0xFF1F4B8F.toInt()),
    paperTokens = FolderIconTokens(containerColor = 0x1F25539E, foregroundColor = 0xFF1E488A.toInt()),
    darkTokens = FolderIconTokens(containerColor = 0x344B7EC2, foregroundColor = 0xFF9AC0F5.toInt()),
  ),
  PRESENTATIONS(
    key = "Slides",
    displayName = "Presentations",
    extensions = setOf("pptx", "ppt"),
    iconRes = R.drawable.ic_folder_slides,
    whiteTokens = FolderIconTokens(containerColor = 0x1FA84D24, foregroundColor = 0xFF8F3E19.toInt()),
    paperTokens = FolderIconTokens(containerColor = 0x1FA84D24, foregroundColor = 0xFF873916.toInt()),
    darkTokens = FolderIconTokens(containerColor = 0x34C47047, foregroundColor = 0xFFF2B28F.toInt()),
  ),
  SPREADSHEETS(
    key = "Sheets",
    displayName = "Spreadsheets",
    extensions = setOf("xlsx", "xlsm", "xls", "csv", "tsv"),
    iconRes = R.drawable.ic_folder_sheets,
    whiteTokens = FolderIconTokens(containerColor = 0x1F1F6B4B, foregroundColor = 0xFF1B5E42.toInt()),
    paperTokens = FolderIconTokens(containerColor = 0x1F1F6B4B, foregroundColor = 0xFF19593E.toInt()),
    darkTokens = FolderIconTokens(containerColor = 0x34469672, foregroundColor = 0xFF8FD9B6.toInt()),
  ),
  NOTES(
    key = "Text",
    displayName = "Notes & Markdown",
    extensions = setOf("md", "markdown", "txt", "log"),
    iconRes = R.drawable.ic_folder_notes,
    whiteTokens = FolderIconTokens(containerColor = 0x1F434A63, foregroundColor = 0xFF363C52.toInt()),
    paperTokens = FolderIconTokens(containerColor = 0x1F434A63, foregroundColor = 0xFF343A4F.toInt()),
    darkTokens = FolderIconTokens(containerColor = 0x346E7696, foregroundColor = 0xFFC0C7E0.toInt()),
  ),
  OTHER(
    key = "Other",
    displayName = "Other Files",
    extensions = emptySet(),
    iconRes = R.drawable.ic_folder_other,
    whiteTokens = FolderIconTokens(containerColor = 0x1F635B52, foregroundColor = 0xFF544D45.toInt()),
    paperTokens = FolderIconTokens(containerColor = 0x1F635B52, foregroundColor = 0xFF4F4840.toInt()),
    darkTokens = FolderIconTokens(containerColor = 0x338C8277, foregroundColor = 0xFFCFC6BC.toInt()),
  ),
  ;

  fun tokensFor(theme: FolderSurfaceTheme): FolderIconTokens =
    when (theme) {
      FolderSurfaceTheme.WHITE -> whiteTokens
      FolderSurfaceTheme.PAPER -> paperTokens
      FolderSurfaceTheme.DARK -> darkTokens
    }

  companion object {
    val primaryFolders: List<FolderCategory> = listOf(PDF, WORD, PRESENTATIONS, SPREADSHEETS, NOTES)
    val allCategories: List<FolderCategory> = primaryFolders + OTHER

    fun fromExtension(extension: String): FolderCategory {
      val norm = extension.trim().removePrefix(".").lowercase()
      if (norm.isEmpty()) return OTHER
      for (cat in primaryFolders) {
        if (norm in cat.extensions) return cat
      }
      return OTHER
    }
  }
}

/**
 * Strict 1:1 squircle (40dp x 40dp, 11.5dp corner radius, 9.5dp internal padding) tonal folder icon
 * displaying a crisp native Android VectorDrawable with zero gradients, shadows, or bevels.
 */
internal class FolderCategoryIconView(
  context: Context,
  category: FolderCategory,
  theme: FolderSurfaceTheme,
) : FrameLayout(context) {
  init {
    val tokens = category.tokensFor(theme)
    val padPx = context.dp(9.5f)
    setPadding(padPx, padPx, padPx, padPx)
    background = roundRect(tokens.containerColor, context.dpF(11.5f))

    val glyph = ImageView(context).apply {
      setImageResource(category.iconRes)
      imageTintList = ColorStateList.valueOf(tokens.foregroundColor)
      scaleType = ImageView.ScaleType.FIT_CENTER
      contentDescription = null
    }
    addView(glyph, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT, Gravity.CENTER))
  }
}
