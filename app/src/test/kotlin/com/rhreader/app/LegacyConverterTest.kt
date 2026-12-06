package com.rhreader.app

import com.rhreader.app.converter.LegacyOfficeToHtml
import java.io.ByteArrayInputStream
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
}
