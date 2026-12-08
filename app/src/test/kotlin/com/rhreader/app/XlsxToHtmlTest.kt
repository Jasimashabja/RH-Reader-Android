package com.rhreader.app

import com.rhreader.app.converter.XlsxToHtml
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class XlsxToHtmlTest {
  @get:Rule
  val tempFolder = TemporaryFolder()

  private fun writeZip(file: File, entries: Map<String, String>) {
    ZipOutputStream(file.outputStream()).use { zos ->
      for ((path, content) in entries) {
        zos.putNextEntry(ZipEntry(path))
        zos.write(content.toByteArray(Charsets.UTF_8))
        zos.closeEntry()
      }
    }
  }

  @Test
  fun columnRefAndExcelDateFormattingAreAccurate() {
    assertEquals(0, XlsxToHtml.parseColFromRef("A1"))
    assertEquals(25, XlsxToHtml.parseColFromRef("Z10"))
    assertEquals(26, XlsxToHtml.parseColFromRef("AA5"))
    assertEquals(701, XlsxToHtml.parseColFromRef("ZZ99"))
    // 45658 in Excel 1900 epoch = 2025-01-01
    assertEquals("2025-01-01", XlsxToHtml.formatExcelDate(45658.0, use1904 = false, includeTime = false))
    assertEquals("2025-01-01 12:00", XlsxToHtml.formatExcelDate(45658.5, use1904 = false, includeTime = true))
    assertEquals("2025-01-02 00:00", XlsxToHtml.formatExcelDate(45658.99999, use1904 = false, includeTime = true))
    assertEquals("", XlsxToHtml.formatExcelTime(Double.NaN))
    assertEquals("", XlsxToHtml.formatExcelTime(Double.POSITIVE_INFINITY))
    assertEquals("12:00", XlsxToHtml.formatExcelTime(0.5))
  }

  @Test
  fun multiSheetXlsxRendersTabsSharedStringsDatesPercentsMergesAndDarkMode() {
    val xlsx = tempFolder.newFile("budget.xlsx")
    writeZip(
      xlsx,
      mapOf(
        "xl/workbook.xml" to """
          <?xml version="1.0" encoding="UTF-8"?>
          <workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"
                    xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
            <sheets>
              <sheet name="Summary" sheetId="1" r:id="rId1"/>
              <sheet name="Details" sheetId="2" r:id="rId2"/>
            </sheets>
          </workbook>
        """.trimIndent(),
        "xl/_rels/workbook.xml.rels" to """
          <?xml version="1.0" encoding="UTF-8"?>
          <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
            <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/>
            <Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet2.xml"/>
            <Relationship Id="rId3" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/sharedStrings" Target="sharedStrings.xml"/>
            <Relationship Id="rId4" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/>
          </Relationships>
        """.trimIndent(),
        "xl/sharedStrings.xml" to """
          <?xml version="1.0" encoding="UTF-8"?>
          <sst xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
            <si><t>Q1 Report</t><rPh sb="0" eb="1"><t>IGNORED</t></rPh></si>
            <si><t>Item</t></si>
            <si><t>Growth</t></si>
            <si><t>Date</t></si>
          </sst>
        """.trimIndent(),
        "xl/styles.xml" to """
          <?xml version="1.0" encoding="UTF-8"?>
          <styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
            <fonts count="2">
              <font/>
              <font><b/><color rgb="FF1D4ED8"/></font>
            </fonts>
            <fills count="1"><fill><patternFill patternType="none"/></fill></fills>
            <cellXfs count="3">
              <xf numFmtId="0" fontId="0" fillId="0"/>
              <xf numFmtId="10" fontId="1" fillId="0"/>
              <xf numFmtId="14" fontId="0" fillId="0"/>
            </cellXfs>
          </styleSheet>
        """.trimIndent(),
        "xl/worksheets/sheet1.xml" to """
          <?xml version="1.0" encoding="UTF-8"?>
          <worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
            <sheetData>
              <row r="1"><c r="A1" t="s"><v>0</v></c></row>
              <row r="2">
                <c r="A2" t="s"><v>1</v></c>
                <c r="B2" t="s"><v>2</v></c>
                <c r="C2" t="s"><v>3</v></c>
              </row>
              <row r="3">
                <c r="A3" t="inlineStr"><is><t>Sales &amp; Ops</t></is></c>
                <c r="B3" s="1"><v>0.425</v></c>
                <c r="C3" s="2"><v>45658</v></c>
              </row>
            </sheetData>
            <mergeCells count="1"><mergeCell ref="A1:C1"/></mergeCells>
          </worksheet>
        """.trimIndent(),
        "xl/worksheets/sheet2.xml" to """
          <?xml version="1.0" encoding="UTF-8"?>
          <worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
            <sheetData>
              <row r="1">
                <c r="A1" t="b"><v>1</v></c>
                <c r="B1"><v>42.0</v></c>
              </row>
            </sheetData>
          </worksheet>
        """.trimIndent(),
      ),
    )

    val darkHtml = XlsxToHtml.convertToHtml(xlsx, darkMode = true)
    assertTrue(darkHtml.contains("href=\"#s0\""))
    assertTrue(darkHtml.contains("href=\"#s1\""))
    assertTrue(darkHtml.contains("Q1 Report"))
    assertFalse(darkHtml.contains("IGNORED"))
    assertTrue(darkHtml.contains("colspan=\"3\""))
    assertTrue(darkHtml.contains("Sales &amp; Ops"))
    assertTrue(darkHtml.contains("42.5%"))
    assertTrue(darkHtml.contains("2025-01-01"))
    assertTrue(darkHtml.contains("TRUE"))
    assertTrue(darkHtml.contains(">42<"))
    assertTrue(darkHtml.contains("--dc:#"))
    assertTrue(darkHtml.contains(".sheet-tab"))
  }

  @Test
  fun darkFilledCellGetsLightTextAndMergeStartingAboveFirstDataRowClipsCleanly() {
    val xlsx = tempFolder.newFile("edge.xlsx")
    writeZip(
      xlsx,
      mapOf(
        "xl/workbook.xml" to """
          <?xml version="1.0" encoding="UTF-8"?>
          <workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"
                    xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
            <sheets><sheet name="S1" sheetId="1" r:id="rId1"/></sheets>
          </workbook>
        """.trimIndent(),
        "xl/_rels/workbook.xml.rels" to """
          <?xml version="1.0" encoding="UTF-8"?>
          <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
            <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/>
            <Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/>
          </Relationships>
        """.trimIndent(),
        "xl/styles.xml" to """
          <?xml version="1.0" encoding="UTF-8"?>
          <styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
            <fonts count="1"><font/></fonts>
            <fills count="2">
              <fill><patternFill patternType="none"/></fill>
              <fill><patternFill patternType="solid"><fgColor rgb="FF1E3A8A"/></patternFill></fill>
            </fills>
            <cellXfs count="2">
              <xf numFmtId="0" fontId="0" fillId="0"/>
              <xf numFmtId="0" fontId="0" fillId="1"/>
            </cellXfs>
          </styleSheet>
        """.trimIndent(),
        "xl/worksheets/sheet1.xml" to """
          <?xml version="1.0" encoding="UTF-8"?>
          <worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
            <sheetData>
              <row r="4"><c r="A4" s="1" t="inlineStr"><is><t>DarkHeader</t></is></c></row>
              <row r="5"><c r="B5" t="inlineStr"><is><t>Val</t></is></c></row>
            </sheetData>
            <mergeCells count="1"><mergeCell ref="A1:A5"/></mergeCells>
          </worksheet>
        """.trimIndent(),
      ),
    )

    val html = XlsxToHtml.convertToHtml(xlsx, darkMode = false)
    assertTrue(html.contains("DarkHeader"))
    assertTrue(html.contains("background:#1E3A8A;color:#f8fafc;"))
    assertTrue(html.contains("rowspan=\"2\""))
  }

  @Test
  fun implicitRowIndicesDoNotOverwriteAfterEmptyRowsAndDarkFillGetsTcDarkClass() {
    val xlsx = tempFolder.newFile("implicit_rows.xlsx")
    writeZip(
      xlsx,
      mapOf(
        "xl/workbook.xml" to """
          <?xml version="1.0" encoding="UTF-8"?>
          <workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"
                    xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
            <sheets><sheet name="Implicit" sheetId="1" r:id="rId1"/></sheets>
          </workbook>
        """.trimIndent(),
        "xl/_rels/workbook.xml.rels" to """
          <?xml version="1.0" encoding="UTF-8"?>
          <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
            <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/>
            <Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/>
          </Relationships>
        """.trimIndent(),
        "xl/styles.xml" to """
          <?xml version="1.0" encoding="UTF-8"?>
          <styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
            <fonts count="1"><font/></fonts>
            <fills count="2">
              <fill><patternFill patternType="none"/></fill>
              <fill><patternFill patternType="solid"><fgColor rgb="FF1E293B"/></patternFill></fill>
            </fills>
            <cellXfs count="2">
              <xf numFmtId="0" fontId="0" fillId="0"/>
              <xf numFmtId="0" fontId="0" fillId="1"/>
            </cellXfs>
          </styleSheet>
        """.trimIndent(),
        "xl/worksheets/sheet1.xml" to """
          <?xml version="1.0" encoding="UTF-8"?>
          <worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
            <sheetData>
              <row><c s="1" t="inlineStr"><is><t>RowOne</t></is></c></row>
              <row/>
              <row><c t="inlineStr"><is><t>RowThree</t></is></c></row>
            </sheetData>
          </worksheet>
        """.trimIndent(),
      ),
    )

    val html = XlsxToHtml.convertToHtml(xlsx, darkMode = false)
    assertTrue(html.contains("RowOne"))
    assertTrue(html.contains("RowThree"))
    assertTrue(html.contains("class=\"tc-dark\""))
  }

  @Test
  fun allHiddenWorkbookFallsBackGracefullyWhileHidingHelperSheetsNormally() {
    val file = tempFolder.newFile("all_hidden.xlsx")
    ZipOutputStream(file.outputStream()).use { zos ->
      fun put(name: String, body: String) {
        zos.putNextEntry(ZipEntry(name))
        zos.write(body.toByteArray(Charsets.UTF_8))
        zos.closeEntry()
      }
      put(
        "xl/workbook.xml",
        """<?xml version="1.0" encoding="UTF-8"?>
        <workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"
                  xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
          <sheets><sheet name="OnlyHidden" sheetId="1" state="hidden" r:id="rId1"/></sheets>
        </workbook>""".trimIndent(),
      )
      put(
        "xl/_rels/workbook.xml.rels",
        """<?xml version="1.0" encoding="UTF-8"?>
        <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
          <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/>
        </Relationships>""".trimIndent(),
      )
      put(
        "xl/worksheets/sheet1.xml",
        """<?xml version="1.0" encoding="UTF-8"?>
        <worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
          <sheetData><row r="1"><c r="A1" t="inlineStr"><is><t>RecoveredCell</t></is></c></row></sheetData>
        </worksheet>""".trimIndent(),
      )
    }
    val html = XlsxToHtml.convertToHtml(file, darkMode = false)
    assertTrue(html.contains("RecoveredCell"))
  }
}
