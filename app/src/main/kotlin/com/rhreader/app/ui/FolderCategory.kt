package com.rhreader.app.ui

import android.content.Context
import android.content.res.ColorStateList
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.ImageView
import com.rhreader.app.R
import java.util.Locale

internal enum class FolderSurfaceTheme {
  WHITE,
  PAPER,
  DARK,
}

internal data class FolderIconTokens(
  val containerColor: Int,
  val foregroundColor: Int,
  val borderColor: Int,
)

/**
 * Single centralized registry for all RH-Reader library folder & document row icons.
 * Maps file extensions to native 24x24 Android VectorDrawable resources and
 * WCAG AA-verified tonal container/foreground/rim tokens across White, Warm Paper, and Dark themes.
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
    whiteTokens = FolderIconTokens(containerColor = 0x1F7A162E, foregroundColor = 0xFF6D1226.toInt(), borderColor = 0x1A6D1226),
    paperTokens = FolderIconTokens(containerColor = 0x1F7A162E, foregroundColor = 0xFF6D1226.toInt(), borderColor = 0x1A6D1226),
    darkTokens = FolderIconTokens(containerColor = 0x36A8445A, foregroundColor = 0xFFF09EB0.toInt(), borderColor = 0x2EF09EB0),
  ),
  WORD(
    key = "Docs",
    displayName = "Word & Rich Text",
    extensions = setOf("docx", "doc", "rtf"),
    iconRes = R.drawable.ic_folder_word,
    whiteTokens = FolderIconTokens(containerColor = 0x1F25539E, foregroundColor = 0xFF1F4B8F.toInt(), borderColor = 0x1A1F4B8F),
    paperTokens = FolderIconTokens(containerColor = 0x1F25539E, foregroundColor = 0xFF1E488A.toInt(), borderColor = 0x1A1E488A),
    darkTokens = FolderIconTokens(containerColor = 0x344B7EC2, foregroundColor = 0xFF9AC0F5.toInt(), borderColor = 0x2E9AC0F5),
  ),
  PRESENTATIONS(
    key = "Slides",
    displayName = "Presentations",
    extensions = setOf("pptx", "ppt", "odp", "otp", "ppsx", "ppsm", "potx", "pptm", "pps"),
    iconRes = R.drawable.ic_folder_slides,
    whiteTokens = FolderIconTokens(containerColor = 0x1FA84D24, foregroundColor = 0xFF8F3E19.toInt(), borderColor = 0x1A8F3E19),
    paperTokens = FolderIconTokens(containerColor = 0x1FA84D24, foregroundColor = 0xFF873916.toInt(), borderColor = 0x1A873916),
    darkTokens = FolderIconTokens(containerColor = 0x34C47047, foregroundColor = 0xFFF2B28F.toInt(), borderColor = 0x2EF2B28F),
  ),
  SPREADSHEETS(
    key = "Sheets",
    displayName = "Spreadsheets",
    extensions = setOf("xlsx", "xlsm", "xls", "csv", "tsv"),
    iconRes = R.drawable.ic_folder_sheets,
    whiteTokens = FolderIconTokens(containerColor = 0x1F1F6B4B, foregroundColor = 0xFF1B5E42.toInt(), borderColor = 0x1A1B5E42),
    paperTokens = FolderIconTokens(containerColor = 0x1F1F6B4B, foregroundColor = 0xFF19593E.toInt(), borderColor = 0x1A19593E),
    darkTokens = FolderIconTokens(containerColor = 0x34469672, foregroundColor = 0xFF8FD9B6.toInt(), borderColor = 0x2E8FD9B6),
  ),
  NOTES(
    key = "Text",
    displayName = "Notes & Markdown",
    extensions = setOf("md", "markdown", "txt", "log"),
    iconRes = R.drawable.ic_folder_notes,
    whiteTokens = FolderIconTokens(containerColor = 0x1F434A63, foregroundColor = 0xFF363C52.toInt(), borderColor = 0x1A363C52),
    paperTokens = FolderIconTokens(containerColor = 0x1F434A63, foregroundColor = 0xFF343A4F.toInt(), borderColor = 0x1A343A4F),
    darkTokens = FolderIconTokens(containerColor = 0x346E7696, foregroundColor = 0xFFC0C7E0.toInt(), borderColor = 0x2EC0C7E0),
  ),
  OTHER(
    key = "Other",
    displayName = "Other Files",
    extensions = emptySet(),
    iconRes = R.drawable.ic_folder_other,
    whiteTokens = FolderIconTokens(containerColor = 0x1F635B52, foregroundColor = 0xFF544D45.toInt(), borderColor = 0x1A544D45),
    paperTokens = FolderIconTokens(containerColor = 0x1F635B52, foregroundColor = 0xFF4F4840.toInt(), borderColor = 0x1A4F4840),
    darkTokens = FolderIconTokens(containerColor = 0x338C8277, foregroundColor = 0xFFCFC6BC.toInt(), borderColor = 0x2ECFC6BC),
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
    private val extensionLookup: Map<String, FolderCategory> = buildMap {
      for (cat in primaryFolders) {
        for (ext in cat.extensions) put(ext, cat)
      }
    }

    fun fromExtension(extension: String): FolderCategory {
      val norm = extension.trim().removePrefix(".").lowercase(Locale.ROOT)
      if (norm.isEmpty()) return OTHER
      return extensionLookup[norm] ?: OTHER
    }
  }
}

/**
 * Clean 1:1 tonal squircle icon displaying a crisp native Android VectorDrawable with
 * a subtle hairline tonal border — shared uniformly across Library Folders, File Rows, and Hero Continue.
 */
internal class FolderCategoryIconView(
  context: Context,
  category: FolderCategory,
  theme: FolderSurfaceTheme,
  heroStyle: Boolean = false,
  compact: Boolean = false,
) : FrameLayout(context) {
  init {
    val tokens = category.tokensFor(theme)
    val padPx = context.dp(when {
      heroStyle -> 12f
      compact -> 7f
      else -> 9.5f
    })
    val radiusPx = context.dpF(when {
      heroStyle -> 12f
      compact -> 8.5f
      else -> 10f
    })
    val strokePx = context.dp(0.8f).coerceAtLeast(1)
    setPadding(padPx, padPx, padPx, padPx)
    background = roundRect(tokens.containerColor, radiusPx, tokens.borderColor, strokePx)

    val glyph = ImageView(context).apply {
      setImageResource(category.iconRes)
      imageTintList = ColorStateList.valueOf(tokens.foregroundColor)
      scaleType = ImageView.ScaleType.FIT_CENTER
      contentDescription = null
    }
    addView(glyph, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT, Gravity.CENTER))
  }
}
