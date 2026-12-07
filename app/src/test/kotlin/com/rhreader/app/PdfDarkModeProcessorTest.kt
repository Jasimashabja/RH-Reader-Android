package com.rhreader.app

import com.rhreader.app.ReadingMode
import com.rhreader.app.converter.OoxmlHelper
import com.rhreader.app.pdf.NativeDarkMode
import com.rhreader.app.pdf.PdfContentCrop
import com.rhreader.app.pdf.PdfDarkModeProcessor
import com.rhreader.app.pdf.PdfDocumentController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PdfDarkModeProcessorTest {
  private fun rgb(r: Int, g: Int, b: Int): Int =
    (0xFF shl 24) or ((r and 0xFF) shl 16) or ((g and 0xFF) shl 8) or (b and 0xFF)

  private fun red(c: Int) = (c ushr 16) and 0xFF
  private fun green(c: Int) = (c ushr 8) and 0xFF
  private fun blue(c: Int) = c and 0xFF

  @Test
  fun huePreservingInversionTurnsWhiteDarkAndBlackLightWhileKeepingTrueHues() {
    val whiteInv = PdfDarkModeProcessor.invertLightnessPreserveHue(rgb(255, 255, 255))
    assertEquals(14, red(whiteInv))
    assertEquals(16, green(whiteInv))
    assertEquals(22, blue(whiteInv))

    val blackInv = PdfDarkModeProcessor.invertLightnessPreserveHue(rgb(0, 0, 0))
    assertTrue(red(blackInv) >= 235 && green(blackInv) >= 235 && blue(blackInv) >= 240)

    // Pure red stays strongly red (never turns cyan!)
    val redInv = PdfDarkModeProcessor.invertLightnessPreserveHue(rgb(230, 30, 30))
    assertTrue(red(redInv) > green(redInv) + 120)
    assertTrue(red(redInv) > blue(redInv) + 120)

    // Dark navy heading becomes light sky blue (never turns orange!)
    val navyInv = PdfDarkModeProcessor.invertLightnessPreserveHue(rgb(20, 60, 160))
    assertTrue(blue(navyInv) > red(navyInv) + 80)
    assertTrue(blue(navyInv) > 190)
  }

  @Test
  fun dimTrueColorPreservesOriginalPhotoColorsWithoutInversion() {
    val photoRed = rgb(200, 55, 45)
    val dimmed = PdfDarkModeProcessor.dimTrueColor(photoRed)
    assertTrue(red(dimmed) in 185..200)
    assertTrue(green(dimmed) in 48..56)
    assertTrue(blue(dimmed) in 40..46)
  }

  @Test
  fun slideDarkCssNeverInvertsImagesAndPreservesAccents() {
    val slideHtml = OoxmlHelper.wrapHtmlDocument(
      title = "Deck",
      css = "",
      bodyHtml = "<section class=\"slide slide-light\"><img src=\"data:image/png;base64,AA==\"/></section>",
      darkMode = true,
      isSlideDeck = true,
    )
    assertFalse(slideHtml.contains("filter: invert("))
    assertTrue(slideHtml.contains("filter: none !important"))

    assertTrue(OoxmlHelper.isSaturatedAccentHex("DC2626"))
    assertTrue(OoxmlHelper.isSaturatedAccentHex("2563EB"))
    assertFalse(OoxmlHelper.isSaturatedAccentHex("111827"))
    assertFalse(OoxmlHelper.isSaturatedAccentHex("000000"))
  }

  @Test
  fun fittedWidthPxPreventsLandscapeSinglePageOverRendering() {
    // Portrait A4 (0.707) on a 2400x1080 landscape phone at 1x should fit ~763px, not 2400px.
    val landscapeW = PdfDocumentController.fittedWidthPx(
      viewportWidthPx = 2400,
      viewportHeightPx = 1080,
      aspectRatio = 0.707f,
      singlePageMode = true,
      horizontalInsetPx = 48,
      scale = 1.0f,
    )
    assertTrue(landscapeW in 750..780)

    // Portrait phone: Continuous and Single-Page modes MUST return the EXACT same width (zero resize!).
    val continuousPortraitW = PdfDocumentController.fittedWidthPx(
      viewportWidthPx = 1080,
      viewportHeightPx = 2400,
      aspectRatio = 0.707f,
      singlePageMode = false,
      horizontalInsetPx = 48,
      scale = 1.0f,
    )
    val singlePortraitW = PdfDocumentController.fittedWidthPx(
      viewportWidthPx = 1080,
      viewportHeightPx = 2400,
      aspectRatio = 0.707f,
      singlePageMode = true,
      horizontalInsetPx = 48,
      scale = 1.0f,
    )
    assertEquals(1032, continuousPortraitW)
    assertEquals(continuousPortraitW, singlePortraitW)
  }

  @Test
  fun brightenAccentForDarkLiftsLuminanceWhilePreservingHue() {
    val liftedBlue = OoxmlHelper.brightenAccentForDark("1D4ED8")
    val br = liftedBlue.substring(0, 2).toInt(16)
    val bg = liftedBlue.substring(2, 4).toInt(16)
    val bb = liftedBlue.substring(4, 6).toInt(16)
    val blueLuma = 0.299 * br + 0.587 * bg + 0.114 * bb
    assertTrue(blueLuma >= 150.0)
    assertTrue(bb > br + 60)

    val liftedRed = OoxmlHelper.brightenAccentForDark("B91C1C")
    val rr = liftedRed.substring(0, 2).toInt(16)
    val rg = liftedRed.substring(2, 4).toInt(16)
    val rb = liftedRed.substring(4, 6).toInt(16)
    val redLuma = 0.299 * rr + 0.587 * rg + 0.114 * rb
    assertTrue(redLuma >= 150.0)
    assertTrue(rr > rg + 60 && rr > rb + 60)

    val liftedGreen = OoxmlHelper.brightenAccentForDark("15803D")
    val gr = liftedGreen.substring(0, 2).toInt(16)
    val gg = liftedGreen.substring(2, 4).toInt(16)
    val gb = liftedGreen.substring(4, 6).toInt(16)
    val greenLuma = 0.299 * gr + 0.587 * gg + 0.114 * gb
    assertTrue(greenLuma >= 150.0)
    assertTrue(gg > gr + 60)
  }

  @Test
  fun nativeDarkModeDegradesSafelyOnJvmWithoutUnsatisfiedLinkError() {
    assertFalse(NativeDarkMode.isAvailable)
  }

  @Test
  fun paperModeCssGeneratesArchivalIvoryPaperForDocsAndSlidesWithoutInversion() {
    val docHtml = OoxmlHelper.wrapHtmlDocument(
      title = "Notes",
      css = "",
      bodyHtml = "<p>Physics notes</p><img src=\"data:image/png;base64,AA==\"/>",
      readingMode = ReadingMode.PAPER,
      isSlideDeck = false,
    )
    assertTrue(docHtml.contains("#f4ede0"))
    assertTrue(docHtml.contains("#26211d"))
    assertTrue(docHtml.contains("#efe5d9"))
    assertTrue(docHtml.contains("Georgia"))
    assertTrue(docHtml.contains("td.tc-dark"))
    assertFalse(docHtml.contains("filter: invert("))
    assertFalse(docHtml.contains("sepia("))
    assertTrue(docHtml.contains("feTurbulence"))

    val slideHtml = OoxmlHelper.wrapHtmlDocument(
      title = "Slides",
      css = "",
      bodyHtml = "<section class=\"slide slide-light\"><p>Slide 1</p></section>",
      readingMode = ReadingMode.PAPER,
      isSlideDeck = true,
    )
    assertTrue(slideHtml.contains("#ebe2d4"))
    assertTrue(slideHtml.contains(".slide.slide-light { background: #f4ede0"))
    assertFalse(slideHtml.contains("filter: invert("))
  }

  @Test
  fun paperModeLutMapsWhiteToF4EDE0BlackTo26211DAndDeepensMidtonesWithGamma118() {
    val mappedWhite = PdfDarkModeProcessor.mapPaperPixel(0xFFFFFFFF.toInt())
    assertEquals(0xFFF4EDE0.toInt(), mappedWhite)

    val mappedBlack = PdfDarkModeProcessor.mapPaperPixel(0xFF000000.toInt())
    assertEquals(0xFF26211D.toInt(), mappedBlack)

    // Mid-gray 128 deepens below linear (141,135,127) due to gamma 1.18 ink boost
    val mappedMid = PdfDarkModeProcessor.mapPaperPixel(0xFF808080.toInt())
    val mr = (mappedMid ushr 16) and 0xFF
    val mg = (mappedMid ushr 8) and 0xFF
    val mb = mappedMid and 0xFF
    assertTrue("Gamma 1.18 should deepen anti-aliased stroke R=$mr", mr in 126..132)
    assertTrue("Gamma 1.18 should deepen anti-aliased stroke G=$mg", mg in 120..126)
    assertTrue("Gamma 1.18 should deepen anti-aliased stroke B=$mb", mb in 112..118)
  }

  @Test
  fun pdfContentCropComputesSafeFractionsAndCroppedFlag() {
    val uncropped = PdfContentCrop()
    assertFalse(uncropped.isCropped)
    assertEquals(1f, uncropped.widthFrac, 0.001f)
    assertEquals(1f, uncropped.heightFrac, 0.001f)

    val trimmed = PdfContentCrop(leftFrac = 0.10f, topFrac = 0.08f, rightFrac = 0.90f, bottomFrac = 0.92f)
    assertTrue(trimmed.isCropped)
    assertEquals(0.80f, trimmed.widthFrac, 0.001f)
    assertEquals(0.84f, trimmed.heightFrac, 0.001f)
  }

  @Test
  fun twoTierZoomWidthStaysConstantAcrossNormalAndZoomedRanges() {
    val basePaper100 = PdfDocumentController.bucketWidth(
      PdfDocumentController.tierWidthPx(1080, 2200, 0.707f, false, 64, 1.0f, isPaperMode = true),
    )
    val basePaper140 = PdfDocumentController.bucketWidth(
      PdfDocumentController.tierWidthPx(1080, 2200, 0.707f, false, 64, 1.4f, isPaperMode = true),
    )
    assertEquals(basePaper100, basePaper140)

    val zoomPaper160 = PdfDocumentController.bucketWidth(
      PdfDocumentController.tierWidthPx(1080, 2200, 0.707f, false, 64, 1.6f, isPaperMode = true),
    )
    val zoomPaper450 = PdfDocumentController.bucketWidth(
      PdfDocumentController.tierWidthPx(1080, 2200, 0.707f, false, 64, 4.5f, isPaperMode = true),
    )
    assertEquals(zoomPaper160, zoomPaper450)
    assertTrue(zoomPaper160 > basePaper100)
    assertEquals(PdfDocumentController.MAX_RENDER_WIDTH_PX, zoomPaper160)
  }
}
