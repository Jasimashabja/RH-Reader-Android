package com.rhreader.app

import com.rhreader.app.converter.LegacyOfficeToHtml
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LegacyConverterTest {
  @get:Rule
  val tempFolder = TemporaryFolder()

  @Test
  fun markdownRendersHeadingsTablesTasksHashtagsProtectsCodeAndEscapesScript() {
    val mdFile = tempFolder.newFile("sample.md")
    mdFile.writeText(
      """
      # Title
      Normal text with #hashtag stays paragraph
      Hello **world** and ~~old~~ with `a * b * c` and `<script>alert(1)</script>`
      Check [Safe](https://example.com) and [Bad](javascript:alert(1))
      ---
      | Language | Speed |
      | --- | --- |
      | Kotlin | Fast |
      - [x] Done task
      - [ ] Open task
      1. First item
      2. Second item
      """.trimIndent(),
    )

    val html = LegacyOfficeToHtml.convertToHtml(mdFile, "md", darkMode = false)
    assertTrue(html.contains("<h1>Title</h1>"))
    assertTrue(html.contains("<p>Normal text with #hashtag stays paragraph</p>"))
    assertTrue(html.contains("<strong>world</strong>"))
    assertTrue(html.contains("<del>old</del>"))
    assertTrue(html.contains("<code>a * b * c</code>"))
    assertFalse(html.contains("<em>"))
    assertFalse(html.contains("<script>alert(1)</script>"))
    assertTrue(html.contains("&lt;script&gt;"))
    assertTrue(html.contains("<a href=\"https://example.com\">Safe</a>"))
    assertFalse(html.contains("javascript:"))
    assertTrue(html.contains("<hr/>"))
    assertTrue(html.contains("<th>Language</th><th>Speed</th>"))
    assertTrue(html.contains("<td>Kotlin</td><td>Fast</td>"))
    assertTrue(html.contains("&#9745; Done task"))
    assertTrue(html.contains("&#9744; Open task"))
    assertTrue(html.contains("<ol><li>First item</li><li>Second item</li></ol>"))
  }

  @Test
  fun csvHandlesBomMultilineQuotesSemicolonsAndDarkModeStyles() {
    val bomCsv = "\uFEFFName,Location,Score\n\"Alice\",\"Kottayam,\nKerala\",98\n".toByteArray(Charsets.UTF_8)
    val compiled = LegacyOfficeToHtml.compileStream("data", "csv", ByteArrayInputStream(bomCsv))
    val darkHtml = compiled.render(darkMode = true)
    val lightHtml = compiled.render(darkMode = false)

    assertTrue(darkHtml.contains("<th>Name</th>"))
    assertFalse(darkHtml.contains("\uFEFF"))
    assertTrue(darkHtml.contains("<td>Kottayam,<br/>Kerala</td>"))
    assertTrue(darkHtml.contains("#101218"))
    assertTrue(darkHtml.contains("#e2e8f0"))
    assertTrue(darkHtml.contains("color-scheme: dark"))
    assertTrue(lightHtml.contains("color-scheme: light"))

    val semiFile = tempFolder.newFile("semi.csv")
    semiFile.writeText("ColA;ColB\n1;2\n")
    val semiHtml = LegacyOfficeToHtml.convertToHtml(semiFile, "csv", darkMode = false)
    assertTrue(semiHtml.contains("<th>ColA</th><th>ColB</th>"))
  }

  @Test
  fun utf16BomAndRtfCp1252AndPlainTextDecodeCleanly() {
    val utf16Text = "Hello UTF-16"
    val utf16Bytes = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + utf16Text.toByteArray(Charsets.UTF_16LE)
    val utf16Html = LegacyOfficeToHtml.compileStream("note", "txt", ByteArrayInputStream(utf16Bytes)).render(false)
    assertTrue(utf16Html.contains("Hello UTF-16"))

    val rtfFile = tempFolder.newFile("note.rtf")
    rtfFile.writeText("{\\rtf1\\ansi It\\'92s \\b RH-Reader\\b0 \\\nSecond line \\rquote end}")

    val rtfHtml = LegacyOfficeToHtml.convertToHtml(rtfFile, "rtf", darkMode = false)
    assertTrue(rtfHtml.contains("It\u2019s"))
    assertTrue(rtfHtml.contains("RH-Reader"))
    assertTrue(rtfHtml.contains("<p>Second line \u2019end</p>"))

    val txtFile = tempFolder.newFile("plain.txt")
    txtFile.writeText("Line 1 & <Line 2>")
    val txtHtml = LegacyOfficeToHtml.convertToHtml(txtFile, "txt", darkMode = false)
    assertTrue(txtHtml.contains("Line 1 &amp; &lt;Line 2&gt;"))
  }

  @Test
  fun htmlDisguisedAsDocRendersSanitizedContent() {
    val fakeDoc = tempFolder.newFile("portal_export.doc")
    fakeDoc.writeText("<html><head><script>alert(1)</script><style>body{}</style></head><body><p>Syllabus &amp; Notes</p></body></html>")
    val html = LegacyOfficeToHtml.convertToHtml(fakeDoc, "doc", darkMode = false)
    assertTrue(html.contains("Syllabus &amp; Notes"))
    assertFalse(html.contains("alert(1)"))
  }

  @Test
  fun legacyWordFieldCodesAreStrippedAndSnakeCaseMarkdownPreserved() {
    val rawDocText = "Visit \u0013 HYPERLINK \"https://example.com\" \u0014Example Site\u0015 today\rLine 2"
    val cleaned = LegacyOfficeToHtml.cleanWordBinaryText(rawDocText)
    assertTrue(cleaned.size == 2)
    assertTrue(cleaned[0] == "Visit Example Site today")
    assertFalse(cleaned[0].contains("HYPERLINK"))

    val mdFile = tempFolder.newFile("snake.md")
    mdFile.writeText("Use my_var_name with _emphasis_ and __strong__ and ![Diagram](pic.png)")
    val html = LegacyOfficeToHtml.convertToHtml(mdFile, "md", darkMode = false)
    assertTrue(html.contains("my_var_name"))
    assertTrue(html.contains("<em>emphasis</em>"))
    assertTrue(html.contains("<strong>strong</strong>"))
    assertTrue(html.contains("[Image: Diagram]"))
  }

  @Test
  fun biff8XlsHandlesEmptySharedStringWithoutTruncatingSubsequentCells() {
    fun rec(type: Int, payload: ByteArray): ByteArray {
      val bb = ByteBuffer.allocate(4 + payload.size).order(ByteOrder.LITTLE_ENDIAN)
      bb.putShort(type.toShort())
      bb.putShort(payload.size.toShort())
      bb.put(payload)
      return bb.array()
    }
    // SST with 2 strings: [0] = "" (empty, cch=0), [1] = "AfterEmpty"
    val sstPayload = ByteArrayOutputStream().apply {
      val hdr = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
      hdr.putInt(2); hdr.putInt(2)
      write(hdr.array())
      // String 0: empty (cch=0, flags=0)
      write(byteArrayOf(0, 0, 0))
      // String 1: "AfterEmpty" (cch=10, flags=0)
      write(byteArrayOf(10, 0, 0))
      write("AfterEmpty".toByteArray(Charsets.ISO_8859_1))
    }.toByteArray()
    val bofSheet = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putShort(0x0600).putShort(0x0010).array()
    val labelSst = ByteBuffer.allocate(10).order(ByteOrder.LITTLE_ENDIAN)
      .putShort(0).putShort(0).putShort(0).putInt(1).array()

    val wb = ByteArrayOutputStream().apply {
      write(rec(0x00FC, sstPayload))
      write(rec(0x0809, bofSheet))
      write(rec(0x00FD, labelSst))
    }.toByteArray()

    val html = LegacyOfficeToHtml.extractXlsHtml(wb)
    assertTrue(html.contains("AfterEmpty"))
  }

  @Test
  fun markdownCodeInsideLinkLabelExpandsCleanlyWithoutRawPlaceholder() {
    val mdFile = tempFolder.newFile("code_link.md")
    mdFile.writeText("Open [`RH-Reader`](https://example.com/rh) now")
    val html = LegacyOfficeToHtml.convertToHtml(mdFile, "md", darkMode = false)
    assertTrue(html.contains("<a href=\"https://example.com/rh\"><code>RH-Reader</code></a>"))
    assertFalse(html.contains("\u0000"))
  }

  @Test
  fun biff8XlsExtractsFormulaNumericAndStringCachedResults() {
    fun rec(type: Int, payload: ByteArray): ByteArray {
      val bb = ByteBuffer.allocate(4 + payload.size).order(ByteOrder.LITTLE_ENDIAN)
      bb.putShort(type.toShort())
      bb.putShort(payload.size.toShort())
      bb.put(payload)
      return bb.array()
    }
    val bofSheet = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putShort(0x0600).putShort(0x0010).array()
    // Numeric FORMULA at (0,0) = 42.5
    val numFormula = ByteBuffer.allocate(20).order(ByteOrder.LITTLE_ENDIAN)
      .putShort(0).putShort(0).putShort(0).putDouble(42.5).array()
    // String FORMULA at (0,1) -> bytes 12..13 = 0xFF 0xFF, byte 6 = 0
    val strFormula = ByteBuffer.allocate(20).order(ByteOrder.LITTLE_ENDIAN).apply {
      putShort(0); putShort(1); putShort(0)
      put(6, 0.toByte())
      put(12, 0xFF.toByte()); put(13, 0xFF.toByte())
    }.array()
    val strResult = ByteArrayOutputStream().apply {
      val hdr = ByteBuffer.allocate(3).order(ByteOrder.LITTLE_ENDIAN).putShort(5).put(0.toByte()).array()
      write(hdr); write("Total".toByteArray(Charsets.ISO_8859_1))
    }.toByteArray()

    val wb = ByteArrayOutputStream().apply {
      write(rec(0x0809, bofSheet))
      write(rec(0x0006, numFormula))
      write(rec(0x0006, strFormula))
      write(rec(0x0207, strResult))
    }.toByteArray()

    val html = LegacyOfficeToHtml.extractXlsHtml(wb)
    assertTrue(html.contains("42.5"))
    assertTrue(html.contains("Total"))
  }

  @Test
  fun markdownFencedCodeAppliesSafeNaturalSyntaxHighlighting() {
    val mdFile = tempFolder.newFile("c_notes.md")
    mdFile.writeText(
      """
      ```c
      // retain value
      static int count = 0;
      printf("%d\n", count);
      ```
      """.trimIndent(),
    )
    val html = LegacyOfficeToHtml.convertToHtml(mdFile, "md", darkMode = false)
    assertTrue(html.contains("<span class=\"cc\">// retain value</span>"))
    assertTrue(html.contains("<span class=\"ck\">static</span>"))
    assertTrue(html.contains("<span class=\"ck\">int</span>"))
    assertTrue(html.contains("<span class=\"cn\">0</span>"))
    assertTrue(html.contains("<span class=\"cs\">&quot;%d\\n&quot;</span>"))
  }

  @Test
  fun markdownCodeHighlighterHandlesIndentedHashCommentsMultiLineBlockCommentsAndUnclosedApostrophes() {
    val mdFile = tempFolder.newFile("advanced_code.md")
    mdFile.writeText(
      """
      ```c
      #include <stdio.h>
      /* multi-line
         block comment */
          # indented python comment with don't
      fn life<'a>(x: &'a int)
      ```
      """.trimIndent(),
    )
    val html = LegacyOfficeToHtml.convertToHtml(mdFile, "md", darkMode = false)
    assertTrue(html.contains("<span class=\"ck\">#include &lt;stdio.h&gt;</span>"))
    assertTrue(html.contains("<span class=\"cc\">/* multi-line</span>"))
    assertTrue(html.contains("<span class=\"cc\">   block comment */</span>"))
    assertTrue(html.contains("<span class=\"cc\"># indented python comment with don&#39;t</span>"))
    assertTrue(html.contains("<span class=\"ck\">int</span>"))
  }

  @Test
  fun csvConverterCapsHugeFilesAndEmitsTruncationNote() {
    val csvFile = tempFolder.newFile("huge.csv")
    val sb = StringBuilder(64_000)
    sb.append("ColA,ColB\n")
    for (r in 1..3025) {
      sb.append("row").append(r).append(',').append(r).append('\n')
    }
    csvFile.writeText(sb.toString())
    val html = LegacyOfficeToHtml.convertToHtml(csvFile, "csv", darkMode = false)
    assertTrue(html.contains("row1"))
    assertTrue(html.contains("Showing up to 3000 rows"))
    assertFalse(html.contains("row3020"))
  }

  @Test
  fun malformedOle2WithDuplicateFatSectorsAndShortBuffersDoesNotOomOrCrash() {
    assertTrue(LegacyOfficeToHtml.readOleStreams(ByteArray(12)).isEmpty())

    // Craft a 1024-byte OLE2 buffer whose 109 DIFAT entries all point to sector 0 (duplicate FAT loop).
    val buf = ByteArray(1024)
    val bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN)
    bb.putShort(30, 9) // 512-byte sectors
    bb.putShort(32, 6) // 64-byte mini sectors
    bb.putInt(48, 0)   // firstDir = sector 0
    bb.putInt(60, -2)  // no miniFAT
    bb.putInt(68, -2)  // no DIFAT chain
    bb.putInt(72, 0)
    for (i in 0 until 109) {
      bb.putInt(76 + i * 4, 0) // duplicate sector 0 repeated 109 times
    }
    val streams = LegacyOfficeToHtml.readOleStreams(buf)
    assertTrue(streams.isEmpty())
  }

  @Test
  fun pptFallbackSkipsEmptyZeroLengthMasterContainerAndExtractsFollowingSlideText() {
    val textBytes = "AfterEmptyMaster".toByteArray(Charsets.ISO_8859_1)
    val atomSize = 8 + textBytes.size
    val slideRecSize = 8 + atomSize
    val totalSize = 8 + slideRecSize // 8-byte empty MainMaster (0x03F8, len=0) + Slide (0x03EE)
    val buf = ByteBuffer.allocate(totalSize).order(ByteOrder.LITTLE_ENDIAN)
    // Empty MainMaster container (ver=0x0F, type=0x03F8, len=0)
    buf.putShort(0x000F)
    buf.putShort(0x03F8)
    buf.putInt(0)
    // Slide container (ver=0x0F, type=0x03EE, len=atomSize)
    buf.putShort(0x000F)
    buf.putShort(0x03EE)
    buf.putInt(atomSize)
    // TextBytesAtom (ver=0x00, type=0x0FA8, len=textBytes.size)
    buf.putShort(0x0000)
    buf.putShort(0x0FA8)
    buf.putInt(textBytes.size)
    buf.put(textBytes)

    val slides = LegacyOfficeToHtml.extractPptSlides(buf.array(), currentUser = null)
    assertEquals(1, slides.size)
    assertEquals(listOf("AfterEmptyMaster"), slides[0])
  }
}
