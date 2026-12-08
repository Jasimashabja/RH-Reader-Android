package com.rhreader.app

import com.rhreader.app.converter.OdpToHtml
import com.rhreader.app.converter.OoxmlHelper
import com.rhreader.app.ui.FolderCategory
import com.rhreader.app.ui.QuickOpenView
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class OdpToHtmlTest {
  @get:Rule
  val tempFolder = TemporaryFolder()

  @Test
  fun googleSlidesOdpExportRendersSlidesImagesTablesConnectorsListsAndSkipsNotes() {
    val odpFile = tempFolder.newFile("google_slides_export.odp")
    val tinyPng = byteArrayOf(
      0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
      0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52,
      0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x01,
      0x08, 0x02, 0x00, 0x00, 0x00, 0x90.toByte(), 0x77, 0x53, 0xDE.toByte(),
    )

    ZipOutputStream(odpFile.outputStream()).use { zos ->
      fun put(name: String, body: String) {
        zos.putNextEntry(ZipEntry(name))
        zos.write(body.toByteArray(Charsets.UTF_8))
        zos.closeEntry()
      }

      put("mimetype", "application/vnd.oasis.opendocument.presentation")
      put(
        "styles.xml",
        """<?xml version="1.0" encoding="UTF-8"?>
        <office:document-styles
            xmlns:office="urn:oasis:names:tc:opendocument:xmlns:office:1.0"
            xmlns:style="urn:oasis:names:tc:opendocument:xmlns:style:1.0"
            xmlns:fo="urn:oasis:names:tc:opendocument:xmlns:xsl-fo-compatible:1.0"
            xmlns:draw="urn:oasis:names:tc:opendocument:xmlns:drawing:1.0"
            xmlns:svg="urn:oasis:names:tc:opendocument:xmlns:svg-compatible:1.0"
            xmlns:presentation="urn:oasis:names:tc:opendocument:xmlns:presentation:1.0">
          <office:styles>
            <draw:gradient draw:name="WarmGrad" draw:angle="90deg" draw:start-color="#1E293B" draw:end-color="#0F172A"/>
            <style:style style:name="MasterAccent" style:family="graphic">
              <style:graphic-properties draw:fill="solid" draw:fill-color="#6D1226" draw:stroke="none"/>
            </style:style>
          </office:styles>
          <office:automatic-styles>
            <style:page-layout style:name="PM1">
              <style:page-layout-properties fo:page-width="25.4cm" fo:page-height="14.2875cm"/>
            </style:page-layout>
            <style:style style:name="MPBg" style:family="drawing-page">
              <style:drawing-page-properties draw:fill="solid" draw:fill-color="#FFFFFF"/>
            </style:style>
          </office:automatic-styles>
          <office:master-styles>
            <style:master-page style:name="Default" style:page-layout-name="PM1" draw:style-name="MPBg">
              <draw:rect draw:style-name="MasterAccent" svg:x="0cm" svg:y="0cm" svg:width="25.4cm" svg:height="0.5cm"/>
              <draw:frame presentation:class="title" svg:x="1cm" svg:y="1cm" svg:width="20cm" svg:height="2cm">
                <draw:text-box><text:p xmlns:text="urn:oasis:names:tc:opendocument:xmlns:text:1.0">Master Prompt Should Skip</text:p></draw:text-box>
              </draw:frame>
            </style:master-page>
          </office:master-styles>
        </office:document-styles>""".trimIndent(),
      )
      put(
        "content.xml",
        """<?xml version="1.0" encoding="UTF-8"?>
        <office:document-content
            xmlns:office="urn:oasis:names:tc:opendocument:xmlns:office:1.0"
            xmlns:style="urn:oasis:names:tc:opendocument:xmlns:style:1.0"
            xmlns:fo="urn:oasis:names:tc:opendocument:xmlns:xsl-fo-compatible:1.0"
            xmlns:draw="urn:oasis:names:tc:opendocument:xmlns:drawing:1.0"
            xmlns:svg="urn:oasis:names:tc:opendocument:xmlns:svg-compatible:1.0"
            xmlns:text="urn:oasis:names:tc:opendocument:xmlns:text:1.0"
            xmlns:table="urn:oasis:names:tc:opendocument:xmlns:table:1.0"
            xmlns:xlink="http://www.w3.org/1999/xlink"
            xmlns:presentation="urn:oasis:names:tc:opendocument:xmlns:presentation:1.0">
          <office:automatic-styles>
            <style:style style:name="dpDark" style:family="drawing-page">
              <style:drawing-page-properties draw:fill="gradient" draw:fill-gradient-name="WarmGrad"/>
            </style:style>
            <style:style style:name="TitleP" style:family="paragraph">
              <style:paragraph-properties fo:text-align="center"/>
              <style:text-properties fo:font-size="28pt" fo:font-weight="bold" fo:color="#1E3A5F"/>
            </style:style>
            <style:style style:name="AccentSpan" style:family="text">
              <style:text-properties fo:color="#DC2626" fo:font-style="italic"/>
            </style:style>
            <style:style style:name="LineSt" style:family="graphic">
              <style:graphic-properties draw:stroke="solid" svg:stroke-color="#334155" svg:stroke-width="0.05cm"/>
            </style:style>
            <style:style style:name="ColNarrow" style:family="table-column">
              <style:table-column-properties style:column-width="2in"/>
            </style:style>
            <style:style style:name="ColWide" style:family="table-column">
              <style:table-column-properties style:column-width="6in"/>
            </style:style>
            <style:style style:name="DarkCell" style:family="table-cell">
              <style:table-cell-properties fo:background-color="#1E293B" style:vertical-align="middle"/>
            </style:style>
            <text:list-style style:name="L1">
              <text:list-level-style-bullet text:level="1" text:bullet-char="•"/>
            </text:list-style>
          </office:automatic-styles>
          <office:body>
            <office:presentation>
              <draw:page draw:name="page1" draw:master-page-name="Default">
                <draw:frame presentation:class="title" svg:x="1.27cm" svg:y="1.27cm" svg:width="22.86cm" svg:height="2.54cm">
                  <draw:text-box>
                    <text:p text:style-name="TitleP">Google Slides <text:span text:style-name="AccentSpan">ODP</text:span> Deck</text:p>
                  </draw:text-box>
                </draw:frame>
                <draw:frame presentation:class="outline" svg:x="1.27cm" svg:y="4.5cm" svg:width="11cm" svg:height="6cm">
                  <draw:text-box>
                    <text:list text:style-name="L1">
                      <text:list-item><text:p>Fast<text:s text:c="2"/>Offline Rendering</text:p></text:list-item>
                    </text:list>
                  </draw:text-box>
                </draw:frame>
                <draw:frame svg:x="13.5cm" svg:y="4.5cm" svg:width="10cm" svg:height="5.5cm">
                  <draw:image xlink:href="Pictures/hero.png"/>
                </draw:frame>
                <draw:line draw:style-name="LineSt" svg:x1="1.27cm" svg:y1="4.0cm" svg:x2="24.13cm" svg:y2="4.0cm"/>
                <presentation:notes>
                  <draw:frame svg:x="0cm" svg:y="0cm" svg:width="10cm" svg:height="5cm">
                    <draw:text-box><text:p>HIDDEN_SPEAKER_NOTE</text:p></draw:text-box>
                  </draw:frame>
                </presentation:notes>
              </draw:page>
              <draw:page draw:name="page2" draw:master-page-name="Default" draw:style-name="dpDark">
                <draw:frame svg:x="1in" svg:y="1in" svg:width="8in" svg:height="2in">
                  <table:table>
                    <table:table-column table:style-name="ColNarrow"/>
                    <table:table-column table:style-name="ColWide"/>
                    <table:table-row>
                      <table:table-cell table:style-name="DarkCell"><text:p>Key</text:p></table:table-cell>
                      <table:table-cell><text:p>Value</text:p></table:table-cell>
                    </table:table-row>
                  </table:table>
                </draw:frame>
              </draw:page>
            </office:presentation>
          </office:body>
        </office:document-content>""".trimIndent(),
      )
      zos.putNextEntry(ZipEntry("Pictures/hero.png"))
      zos.write(tinyPng)
      zos.closeEntry()
    }

    val compiled = OdpToHtml.compile(odpFile)
    assertTrue(compiled.isSlideDeck)
    assertEquals(2, compiled.slides.size)
    assertEquals(1, compiled.mediaAssets.size)

    val webHtml = compiled.renderForWebView(ReadingMode.WHITE)
    assertTrue(webHtml.contains("Slide 1 / 2"))
    assertTrue(webHtml.contains("Slide 2 / 2"))
    assertTrue(webHtml.contains("Google Slides "))
    assertTrue(webHtml.contains("ODP"))
    assertTrue(webHtml.contains("Fast  Offline Rendering"))
    assertTrue(webHtml.contains("#6D1226"))
    assertTrue(webHtml.contains("https://rh.local/m/0"))
    assertTrue(webHtml.contains("class=\"cxn-svg\""))
    assertTrue(webHtml.contains("linear-gradient("))
    assertTrue(webHtml.contains("<col style=\"width:25%\"/>"))
    assertTrue(webHtml.contains("<col style=\"width:75%\"/>"))
    assertTrue(webHtml.contains("class=\"tc-dark\""))
    assertFalse(webHtml.contains("HIDDEN_SPEAKER_NOTE"))
    assertFalse(webHtml.contains("Master Prompt Should Skip"))

    val singleSlide2 = compiled.renderSingleSlideForWebView(1, ReadingMode.DARK)
    assertTrue(singleSlide2.contains("Slide 2 / 2"))
    assertFalse(singleSlide2.contains("Slide 1 / 2"))
    assertTrue(singleSlide2.contains("touch-action: manipulation"))

    val inlinedHtml = compiled.render(ReadingMode.WHITE, inlineMedia = true)
    assertTrue(inlinedHtml.contains("data:image/png;base64,"))
  }

  @Test
  fun odpAndSlideShowVariantsIntegrateWithFoldersMimeAndPagination() {
    assertEquals(FolderCategory.PRESENTATIONS, FolderCategory.fromExtension("odp"))
    assertEquals(FolderCategory.PRESENTATIONS, FolderCategory.fromExtension(".ODP"))
    assertEquals(FolderCategory.PRESENTATIONS, FolderCategory.fromExtension("ppsx"))
    assertEquals(FolderCategory.PRESENTATIONS, FolderCategory.fromExtension("potx"))
    assertEquals(FolderCategory.PRESENTATIONS, FolderCategory.fromExtension("pptm"))
    assertEquals(FolderCategory.PRESENTATIONS, FolderCategory.fromExtension("pps"))

    assertTrue(QuickOpenView.isSlideDeckExtension("odp"))
    assertTrue(QuickOpenView.isSlideDeckExtension("ppsx"))
    assertTrue(QuickOpenView.isPaginatedExtension("odp"))

    assertEquals(
      "application/vnd.oasis.opendocument.presentation",
      OoxmlHelper.mimeTypeForExtension("odp"),
    )
    assertEquals(1.0, OdpToHtml.parseLengthIn("2.54cm") ?: 0.0, 0.001)
    assertEquals(1.0, OdpToHtml.parseLengthIn("72pt") ?: 0.0, 0.001)
  }

  @Test
  fun odpIsolatesMasterVsContentAutoStyleCollisionsAndSupportsExtensionlessImagesGroupsAndPaths() {
    val odpFile = tempFolder.newFile("google_slides_quirks.odp")
    val tinyPng = byteArrayOf(
      0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
      0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52,
      0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x01,
      0x08, 0x02, 0x00, 0x00, 0x00, 0x90.toByte(), 0x77, 0x53, 0xDE.toByte(),
    )
    val base64Png = java.util.Base64.getEncoder().encodeToString(tinyPng)

    ZipOutputStream(odpFile.outputStream()).use { zos ->
      fun put(name: String, body: String) {
        zos.putNextEntry(ZipEntry(name))
        zos.write(body.toByteArray(Charsets.UTF_8))
        zos.closeEntry()
      }

      put("mimetype", "application/vnd.oasis.opendocument.presentation")
      put(
        "styles.xml",
        """<?xml version="1.0" encoding="UTF-8"?>
        <office:document-styles
            xmlns:office="urn:oasis:names:tc:opendocument:xmlns:office:1.0"
            xmlns:style="urn:oasis:names:tc:opendocument:xmlns:style:1.0"
            xmlns:fo="urn:oasis:names:tc:opendocument:xmlns:xsl-fo-compatible:1.0"
            xmlns:draw="urn:oasis:names:tc:opendocument:xmlns:drawing:1.0">
          <office:automatic-styles>
            <style:page-layout style:name="PM1">
              <style:page-layout-properties fo:page-width="10in" fo:page-height="5.625in"/>
            </style:page-layout>
            <!-- Same automatic style name "dp1" as content.xml! Master is light #FFFFFF -->
            <style:style style:name="dp1" style:family="drawing-page">
              <style:drawing-page-properties draw:fill="solid" draw:fill-color="#FFFFFF"/>
            </style:style>
          </office:automatic-styles>
          <office:master-styles>
            <style:master-page style:name="Default" style:page-layout-name="PM1" draw:style-name="dp1"/>
          </office:master-styles>
        </office:document-styles>""".trimIndent(),
      )
      put(
        "content.xml",
        """<?xml version="1.0" encoding="UTF-8"?>
        <office:document-content
            xmlns:office="urn:oasis:names:tc:opendocument:xmlns:office:1.0"
            xmlns:style="urn:oasis:names:tc:opendocument:xmlns:style:1.0"
            xmlns:fo="urn:oasis:names:tc:opendocument:xmlns:xsl-fo-compatible:1.0"
            xmlns:draw="urn:oasis:names:tc:opendocument:xmlns:drawing:1.0"
            xmlns:svg="urn:oasis:names:tc:opendocument:xmlns:svg-compatible:1.0"
            xmlns:text="urn:oasis:names:tc:opendocument:xmlns:text:1.0"
            xmlns:xlink="http://www.w3.org/1999/xlink"
            xmlns:presentation="urn:oasis:names:tc:opendocument:xmlns:presentation:1.0">
          <office:automatic-styles>
            <!-- Content slide "dp1" overrides to navy #0F172A — must NOT hit stale master cache! -->
            <style:style style:name="dp1" style:family="drawing-page">
              <style:drawing-page-properties draw:fill="solid" draw:fill-color="#0F172A"/>
            </style:style>
            <style:style style:name="dpHidden" style:family="drawing-page">
              <style:drawing-page-properties presentation:visibility="hidden"/>
            </style:style>
            <style:style style:name="ArrowSt" style:family="graphic">
              <style:graphic-properties draw:fill="solid" draw:fill-color="#EA580C" draw:stroke="none"/>
            </style:style>
          </office:automatic-styles>
          <office:body>
            <office:presentation>
              <draw:page draw:name="slide1" draw:master-page-name="Default" draw:style-name="dp1">
                <draw:g draw:transform="translate(2in, 1in)">
                  <draw:frame svg:x="1in" svg:y="0.5in" svg:width="3in" svg:height="2in">
                    <!-- Extensionless image inside Pictures/ (common in Google Slides / LibreOffice ODP!) -->
                    <draw:image xlink:href="Pictures/1000000000000100ABCD"/>
                  </draw:frame>
                </draw:g>
                <draw:frame svg:x="6in" svg:y="1in" svg:width="2in" svg:height="2in">
                  <draw:image><office:binary-data>$base64Png</office:binary-data></draw:image>
                </draw:frame>
                <draw:path draw:style-name="ArrowSt" svg:x="1in" svg:y="4in" svg:width="4in" svg:height="0.5in" svg:viewBox="0 0 100 10" svg:d="M0 5 L100 5"/>
              </draw:page>
              <draw:page draw:name="hiddenSlide" draw:master-page-name="Default" draw:style-name="dpHidden">
                <draw:frame svg:x="1in" svg:y="1in" svg:width="8in" svg:height="2in">
                  <draw:text-box><text:p>HIDDEN_SLIDE_SHOULD_SKIP</text:p></draw:text-box>
                </draw:frame>
              </draw:page>
            </office:presentation>
          </office:body>
        </office:document-content>""".trimIndent(),
      )
      zos.putNextEntry(ZipEntry("Pictures/1000000000000100ABCD"))
      zos.write(tinyPng)
      zos.closeEntry()
    }

    val compiled = OdpToHtml.compile(odpFile)
    // Hidden slide skipped when visible slides exist
    assertEquals(1, compiled.slides.size)
    // Both extensionless PNG AND inline <office:binary-data> PNG registered!
    assertEquals(2, compiled.mediaAssets.size)

    val html = compiled.renderForWebView(ReadingMode.WHITE)
    // Slide 1 got content.xml's #0F172A, NOT master's #FFFFFF!
    assertTrue(html.contains("background:#0F172A;"))
    assertTrue(html.contains("slide-dark"))
    // Grouped frame landed at x = (2in + 1in) / 10in = 30%!
    assertTrue(html.contains("left:30%;"))
    // Vector <draw:path> rendered as SVG!
    assertTrue(html.contains("<path d=\"M0 5 L100 5\""))
    assertFalse(html.contains("HIDDEN_SLIDE_SHOULD_SKIP"))
    // OTP template format mapped to Presentations
    assertEquals(FolderCategory.PRESENTATIONS, FolderCategory.fromExtension("otp"))
    assertTrue(QuickOpenView.isSlideDeckExtension("otp"))
  }

  @Test
  fun odpSkipsAnnotationsExpandsRepeatedTableCellsAndPreservesFlips() {
    val odpFile = tempFolder.newFile("annotations_and_repeat_cells.odp")
    ZipOutputStream(odpFile.outputStream()).use { zos ->
      fun put(name: String, body: String) {
        zos.putNextEntry(ZipEntry(name))
        zos.write(body.toByteArray(Charsets.UTF_8))
        zos.closeEntry()
      }
      put("mimetype", "application/vnd.oasis.opendocument.presentation")
      put(
        "content.xml",
        """<?xml version="1.0" encoding="UTF-8"?>
        <office:document-content
            xmlns:office="urn:oasis:names:tc:opendocument:xmlns:office:1.0"
            xmlns:style="urn:oasis:names:tc:opendocument:xmlns:style:1.0"
            xmlns:draw="urn:oasis:names:tc:opendocument:xmlns:drawing:1.0"
            xmlns:svg="urn:oasis:names:tc:opendocument:xmlns:svg-compatible:1.0"
            xmlns:text="urn:oasis:names:tc:opendocument:xmlns:text:1.0"
            xmlns:table="urn:oasis:names:tc:opendocument:xmlns:table:1.0"
            xmlns:dc="http://purl.org/dc/elements/1.1/">
          <office:automatic-styles>
            <style:style style:name="BoxSt" style:family="graphic">
              <style:graphic-properties draw:fill="solid" draw:fill-color="#2563EB" draw:stroke="none"/>
            </style:style>
          </office:automatic-styles>
          <office:body>
            <office:presentation>
              <draw:page draw:name="p1">
                <office:annotation><dc:creator>Reviewer</dc:creator><text:p>PAGE_COMMENT_LEAK</text:p></office:annotation>
                <draw:frame svg:x="1in" svg:y="0.5in" svg:width="8in" svg:height="1in">
                  <draw:text-box>
                    <text:p>Visible Text<office:annotation><text:p>INLINE_COMMENT_LEAK</text:p></office:annotation></text:p>
                  </draw:text-box>
                </draw:frame>
                <draw:rect draw:style-name="BoxSt" svg:x="1in" svg:y="2in" svg:width="2in" svg:height="1in" draw:transform="scale(-1, 1)"/>
                <draw:frame svg:x="1in" svg:y="3.5in" svg:width="8in" svg:height="1.5in">
                  <table:table>
                    <table:table-column table:number-columns-repeated="3"/>
                    <table:table-row>
                      <table:table-cell table:number-columns-repeated="2"/>
                      <table:table-cell><text:p>Col3Val</text:p></table:table-cell>
                    </table:table-row>
                  </table:table>
                </draw:frame>
              </draw:page>
            </office:presentation>
          </office:body>
        </office:document-content>""".trimIndent(),
      )
    }

    val html = OdpToHtml.compile(odpFile).renderForWebView(ReadingMode.WHITE)
    assertTrue(html.contains("Visible Text"))
    assertFalse(html.contains("PAGE_COMMENT_LEAK"))
    assertFalse(html.contains("INLINE_COMMENT_LEAK"))
    assertTrue(html.contains("scaleX(-1)"))
    // 2 repeated empty cells + 1 populated cell = 3 <td> elements in row!
    val tdCount = Regex("<td[ >]").findAll(html).count()
    assertEquals(3, tdCount)
    assertTrue(html.contains("Col3Val"))
  }

  @Test
  fun deeplyNestedOdpListsAndSpansDoNotStackOverflow() {
    val odpFile = tempFolder.newFile("deeply_nested.odp")
    val nestedListsOpen = "<text:list><text:list-item>".repeat(60)
    val nestedListsClose = "</text:list-item></text:list>".repeat(60)
    val nestedSpansOpen = "<text:span>".repeat(60)
    val nestedSpansClose = "</text:span>".repeat(60)

    ZipOutputStream(odpFile.outputStream()).use { zos ->
      fun put(name: String, body: String) {
        zos.putNextEntry(ZipEntry(name))
        zos.write(body.toByteArray(Charsets.UTF_8))
        zos.closeEntry()
      }
      put("mimetype", "application/vnd.oasis.opendocument.presentation")
      put(
        "content.xml",
        """<?xml version="1.0" encoding="UTF-8"?>
        <office:document-content
            xmlns:office="urn:oasis:names:tc:opendocument:xmlns:office:1.0"
            xmlns:draw="urn:oasis:names:tc:opendocument:xmlns:drawing:1.0"
            xmlns:svg="urn:oasis:names:tc:opendocument:xmlns:svg-compatible:1.0"
            xmlns:text="urn:oasis:names:tc:opendocument:xmlns:text:1.0">
          <office:body>
            <office:presentation>
              <draw:page draw:name="p1">
                <draw:frame svg:x="1in" svg:y="1in" svg:width="8in" svg:height="3in">
                  <draw:text-box>
                    <text:p>TopSafe${nestedSpansOpen}DeepSpan${nestedSpansClose}</text:p>
                    ${nestedListsOpen}<text:p>DeepList</text:p>${nestedListsClose}
                  </draw:text-box>
                </draw:frame>
              </draw:page>
            </office:presentation>
          </office:body>
        </office:document-content>""".trimIndent(),
      )
    }

    val compiled = OdpToHtml.compile(odpFile)
    assertEquals(1, compiled.slides.size)
    assertTrue(compiled.bodyHtml.contains("TopSafe"))
  }
}
