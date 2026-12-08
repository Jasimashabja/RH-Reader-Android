package com.rhreader.app

import com.rhreader.app.converter.OoxmlHelper
import com.rhreader.app.data.ReaderDatabase
import com.rhreader.app.data.SavedDocumentState
import com.rhreader.app.ui.QuickOpenView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OoxmlHelperTest {
  @Test
  fun fmtHandlesDecimalsNegativesAndNonFiniteValues() {
    assertEquals("0", OoxmlHelper.fmt(0.0))
    assertEquals("0", OoxmlHelper.fmt(Double.NaN))
    assertEquals("0", OoxmlHelper.fmt(Double.POSITIVE_INFINITY))
    assertEquals("12.5", OoxmlHelper.fmt(12.5))
    assertEquals("-3.142", OoxmlHelper.fmt(-3.1416))
    assertEquals("100", OoxmlHelper.fmt(100.0001))
    assertEquals("-1000000", OoxmlHelper.fmt(-1e18))
    assertEquals("1000000", OoxmlHelper.fmt(1e18))
  }

  @Test
  fun resolveZipPathNormalizesRelativeTargets() {
    assertEquals("ppt/media/image1.png", OoxmlHelper.resolveZipPath("ppt/slides/slide1.xml", "../media/image1.png"))
    assertEquals("word/media/pic.jpg", OoxmlHelper.resolveZipPath("word/document.xml", "media/pic.jpg"))
    assertEquals("ppt/slides/slide2.xml", OoxmlHelper.resolveZipPath("ppt/presentation.xml", "/ppt/slides/slide2.xml"))
    assertEquals("ppt/media/image2.png", OoxmlHelper.resolveZipPath("ppt/slides/slide1.xml", "/ppt/slides/../media/image2.png"))
    assertEquals("word/media/pic2.jpg", OoxmlHelper.resolveZipPath("word/document.xml", "\\word\\media\\pic2.jpg"))
  }

  @Test
  fun sanitizeHrefAllowsSafeSchemesOnly() {
    assertEquals("https://example.com/a?b=1", OoxmlHelper.sanitizeHref(" https://example.com/a?b=1 "))
    assertEquals("mailto:test@example.com", OoxmlHelper.sanitizeHref("mailto:test@example.com"))
    assertNull(OoxmlHelper.sanitizeHref("javascript:alert(1)"))
    assertNull(OoxmlHelper.sanitizeHref("file:///etc/passwd"))
  }

  @Test
  fun isDarkHexColorClassifiesLuminanceAccurately() {
    assertTrue(OoxmlHelper.isDarkHexColor("000000"))
    assertTrue(OoxmlHelper.isDarkHexColor("1E293B"))
    assertFalse(OoxmlHelper.isDarkHexColor("FFFFFF"))
    assertFalse(OoxmlHelper.isDarkHexColor("F1F5F9"))
    assertEquals("1D4ED8", OoxmlHelper.normalizeHex("#1D4ED8"))
    assertNull(OoxmlHelper.normalizeHex("theme1"))
    assertNull(OoxmlHelper.normalizeHex("auto"))
  }

  @Test
  fun bookmarkCsvSerializationDeduplicatesSortsAndIgnoresInvalidValues() {
    val csv = ReaderDatabase.serializeBookmarks(listOf(42, 5, -1, 5, 18, 0))
    assertEquals("0,5,18,42", csv)
    assertEquals(listOf(0, 5, 18, 42), ReaderDatabase.parseBookmarks("42, 5, bad, -3, 0, 18, 5"))
    assertEquals(emptyList<Int>(), ReaderDatabase.parseBookmarks(""))
    assertEquals(emptyList<Int>(), ReaderDatabase.parseBookmarks(null))
  }

  @Test
  fun deduplicateRecentsMergesDuplicateContentUrisAndPreservesStarredState() {
    val olderStarred = SavedDocumentState(
      uriKey = "content://whatsapp/doc1",
      displayName = "5_4_storage_classes.pdf",
      extension = "pdf",
      pageIndex = 1,
      totalPages = 12,
      scrollY = 0,
      zoom = 1f,
      darkMode = false,
      singlePageMode = false,
      lastOpenedMs = 1000L,
      pinned = true,
    )
    val newerDuplicate = olderStarred.copy(
      uriKey = "content://downloads/doc1",
      pageIndex = 4,
      lastOpenedMs = 5000L,
      pinned = false,
    )
    val distinctDoc = olderStarred.copy(
      uriKey = "content://downloads/doc2",
      displayName = "Syllabus.pdf",
      totalPages = 8,
      lastOpenedMs = 3000L,
      pinned = false,
    )

    val (result, groups) = QuickOpenView.deduplicateWithGroups(listOf(olderStarred, newerDuplicate, distinctDoc))
    assertEquals(2, groups["content://downloads/doc1"]?.size)
    assertEquals(2, result.size)
    assertEquals("content://downloads/doc1", result[0].uriKey)
    assertEquals(4, result[0].pageIndex)
    assertEquals(true, result[0].pinned)
    assertEquals("Syllabus.pdf", result[1].displayName)
  }

  @Test
  fun slideDeckProgressAndPaginatedClassificationAreAccurate() {
    assertTrue(QuickOpenView.isSlideDeckExtension("pptx"))
    assertTrue(QuickOpenView.isSlideDeckExtension(".PPT"))
    assertFalse(QuickOpenView.isSlideDeckExtension("pdf"))
    assertTrue(QuickOpenView.isPaginatedExtension("pdf"))
    assertTrue(QuickOpenView.isPaginatedExtension("pptx"))
    assertFalse(QuickOpenView.isPaginatedExtension("docx"))

    val deck = SavedDocumentState(
      uriKey = "content://slides/1",
      displayName = "Lecture.pptx",
      extension = "pptx",
      pageIndex = 3,
      totalPages = 10,
      scrollY = 0,
      zoom = 1f,
      darkMode = false,
      singlePageMode = true,
      lastOpenedMs = 5000L,
    )
    assertEquals(0.4f, QuickOpenView.computeProgressFraction(deck), 0.001f)
  }

  @Test
  fun stripKnownExtensionPreservesDotsInVersionedFilenamesWithoutExtension() {
    assertEquals("5_4_storage_classes", QuickOpenView.stripKnownExtension("5_4_storage_classes.pdf", "pdf"))
    assertEquals("Lecture.v2.1", QuickOpenView.stripKnownExtension("Lecture.v2.1.ODP", "odp"))
    assertEquals("Ch 1.2 Notes", QuickOpenView.stripKnownExtension("Ch 1.2 Notes", "pdf"))
    assertEquals("v2.1 Spec", QuickOpenView.stripKnownExtension("v2.1 Spec", "docx"))
  }

  @Test
  fun htmlEscapeFastPathReturnsSameInstanceWhenPlainAndEscapesSpecialChars() {
    val plain = "Optical Fibre Attenuation 10 dB/km"
    assertTrue(OoxmlHelper.htmlEscape(plain) === plain)
    assertEquals("A &amp; B &lt;C&gt; &quot;D&quot; &#39;E&#39;", OoxmlHelper.htmlEscape("A & B <C> \"D\" 'E'"))
    assertEquals("0.05", OoxmlHelper.fmt(0.05))
    assertEquals("0.005", OoxmlHelper.fmt(0.005))
    assertEquals("-0.5", OoxmlHelper.fmt(-0.5))
  }
}
