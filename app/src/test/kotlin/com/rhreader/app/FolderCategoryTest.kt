package com.rhreader.app

import com.rhreader.app.ui.FolderCategory
import com.rhreader.app.ui.FolderSurfaceTheme
import kotlin.math.pow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FolderCategoryTest {
  private fun srgbChannel(c: Double): Double {
    val s = (c / 255.0).coerceIn(0.0, 1.0)
    return if (s <= 0.03928) s / 12.92 else ((s + 0.055) / 1.055).pow(2.4)
  }

  private fun contrastRatio(fgArgb: Int, containerArgb: Int, surfaceRgb: Int): Double {
    val a = ((containerArgb ushr 24) and 0xFF) / 255.0
    val cr = ((containerArgb ushr 16) and 0xFF) * a + ((surfaceRgb ushr 16) and 0xFF) * (1.0 - a)
    val cg = ((containerArgb ushr 8) and 0xFF) * a + ((surfaceRgb ushr 8) and 0xFF) * (1.0 - a)
    val cb = (containerArgb and 0xFF) * a + (surfaceRgb and 0xFF) * (1.0 - a)

    val fr = ((fgArgb ushr 16) and 0xFF).toDouble()
    val fg = ((fgArgb ushr 8) and 0xFF).toDouble()
    val fb = (fgArgb and 0xFF).toDouble()

    val l1 = 0.2126 * srgbChannel(fr) + 0.7152 * srgbChannel(fg) + 0.0722 * srgbChannel(fb)
    val l2 = 0.2126 * srgbChannel(cr) + 0.7152 * srgbChannel(cg) + 0.0722 * srgbChannel(cb)
    val hi = maxOf(l1, l2)
    val lo = minOf(l1, l2)
    return (hi + 0.05) / (lo + 0.05)
  }

  @Test
  fun extensionsResolveToExpectedCategoriesAndFallbackCleanly() {
    assertEquals(FolderCategory.PDF, FolderCategory.fromExtension("pdf"))
    assertEquals(FolderCategory.PDF, FolderCategory.fromExtension("PDF"))
    assertEquals(FolderCategory.WORD, FolderCategory.fromExtension("docx"))
    assertEquals(FolderCategory.WORD, FolderCategory.fromExtension("doc"))
    assertEquals(FolderCategory.WORD, FolderCategory.fromExtension("rtf"))
    assertEquals(FolderCategory.PRESENTATIONS, FolderCategory.fromExtension("pptx"))
    assertEquals(FolderCategory.PRESENTATIONS, FolderCategory.fromExtension("ppt"))
    assertEquals(FolderCategory.SPREADSHEETS, FolderCategory.fromExtension("xlsx"))
    assertEquals(FolderCategory.SPREADSHEETS, FolderCategory.fromExtension("csv"))
    assertEquals(FolderCategory.SPREADSHEETS, FolderCategory.fromExtension("tsv"))
    assertEquals(FolderCategory.NOTES, FolderCategory.fromExtension("md"))
    assertEquals(FolderCategory.NOTES, FolderCategory.fromExtension("txt"))
    assertEquals(FolderCategory.OTHER, FolderCategory.fromExtension("epub"))
    assertEquals(FolderCategory.OTHER, FolderCategory.fromExtension("odt"))
    assertEquals(FolderCategory.OTHER, FolderCategory.fromExtension("zip"))
    assertEquals(FolderCategory.OTHER, FolderCategory.fromExtension(""))
  }

  @Test
  fun allCategoriesHaveDistinctColorsAndMeetWcagAaAcrossAllThreeThemes() {
    val surfaces = mapOf(
      FolderSurfaceTheme.WHITE to 0xFFFFFF,
      FolderSurfaceTheme.PAPER to 0xF5F2EE,
      FolderSurfaceTheme.DARK to 0x1D1A18,
    )
    for ((theme, surfaceRgb) in surfaces) {
      val fgColors = HashSet<Int>()
      for (cat in FolderCategory.entries) {
        val tokens = cat.tokensFor(theme)
        assertTrue("Duplicate foreground color in $theme for $cat", fgColors.add(tokens.foregroundColor))
        val ratio = contrastRatio(tokens.foregroundColor, tokens.containerColor, surfaceRgb)
        assertTrue(
          "Contrast for $cat on $theme was $ratio (< 4.5 WCAG AA)",
          ratio >= 4.5,
        )
      }
    }
  }

  @Test
  fun fromExtensionStripsLeadingDotAndIncludesOtherInAllCategories() {
    assertEquals(FolderCategory.PDF, FolderCategory.fromExtension(".pdf"))
    assertEquals(FolderCategory.WORD, FolderCategory.fromExtension(".DOCX"))
    assertEquals(FolderCategory.OTHER, FolderCategory.fromExtension(".epub"))
    assertEquals(6, FolderCategory.allCategories.size)
    assertEquals(FolderCategory.OTHER, FolderCategory.allCategories.last())
  }

  @Test
  fun everyCategoryProvidesNonZeroTonalBorderTokensAcrossAllThemes() {
    for (cat in FolderCategory.allCategories) {
      for (theme in FolderSurfaceTheme.entries) {
        val tokens = cat.tokensFor(theme)
        assertTrue(tokens.borderColor != 0)
        assertTrue((tokens.borderColor ushr 24) in 0x10..0x40)
      }
    }
  }
}
