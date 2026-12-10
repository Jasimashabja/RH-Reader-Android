package com.rhreader.app

import com.rhreader.app.converter.LegacyOfficeToHtml
import com.rhreader.app.converter.OoxmlHelper
import com.rhreader.app.converter.PptxToHtml
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PptxAndPptTest {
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
  fun pptxHandlesAutofitMasterTxStylesClrMapNestedGroupsMathAndScripts() {
    val pptx = tempFolder.newFile("optics.pptx")
    writeZip(
      pptx,
      mapOf(
        "ppt/presentation.xml" to """
          <?xml version="1.0" encoding="UTF-8"?>
          <p:presentation xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main"
                          xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
            <p:sldMasterIdLst><p:sldMasterId id="2147483648" r:id="rId1"/></p:sldMasterIdLst>
            <p:sldIdLst><p:sldId id="256" r:id="rId2"/></p:sldIdLst>
            <p:sldSz cx="12192000" cy="6858000"/>
          </p:presentation>
        """.trimIndent(),
        "ppt/_rels/presentation.xml.rels" to """
          <?xml version="1.0" encoding="UTF-8"?>
          <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
            <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slideMaster" Target="slideMasters/slideMaster1.xml"/>
            <Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slide" Target="slides/slide1.xml"/>
          </Relationships>
        """.trimIndent(),
        "ppt/slideMasters/slideMaster1.xml" to """
          <?xml version="1.0" encoding="UTF-8"?>
          <p:sldMaster xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main"
                       xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
            <p:cSld>
              <p:spTree>
                <p:sp>
                  <p:nvSpPr><p:cNvPr id="2" name="Title"/><p:cNvSpPr/><p:nvPr><p:ph type="title"/></p:nvPr></p:nvSpPr>
                  <p:spPr><a:xfrm><a:off x="457200" y="274320"/><a:ext cx="11277600" cy="1143000"/></a:xfrm></p:spPr>
                </p:sp>
                <p:sp>
                  <p:nvSpPr><p:cNvPr id="3" name="Body"/><p:cNvSpPr/><p:nvPr><p:ph type="body" idx="1"/></p:nvPr></p:nvSpPr>
                  <p:spPr><a:xfrm><a:off x="457200" y="1600200"/><a:ext cx="11277600" cy="4572000"/></a:xfrm></p:spPr>
                </p:sp>
              </p:spTree>
            </p:cSld>
            <p:clrMap bg1="lt1" tx1="dk1" bg2="lt2" tx2="dk2" accent1="accent1" accent2="accent2"/>
            <p:txStyles>
              <p:titleStyle><a:lvl1pPr><a:defRPr sz="3200" b="1"/></a:lvl1pPr></p:titleStyle>
              <p:bodyStyle><a:lvl1pPr><a:defRPr sz="2000"/></a:lvl1pPr></p:bodyStyle>
            </p:txStyles>
          </p:sldMaster>
        """.trimIndent(),
        "ppt/slideMasters/_rels/slideMaster1.xml.rels" to """
          <?xml version="1.0" encoding="UTF-8"?>
          <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"/>
        """.trimIndent(),
        "ppt/slideLayouts/slideLayout1.xml" to """
          <?xml version="1.0" encoding="UTF-8"?>
          <p:sldLayout xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main"/>
        """.trimIndent(),
        "ppt/slideLayouts/_rels/slideLayout1.xml.rels" to """
          <?xml version="1.0" encoding="UTF-8"?>
          <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
            <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slideMaster" Target="../slideMasters/slideMaster1.xml"/>
          </Relationships>
        """.trimIndent(),
        "ppt/slides/slide1.xml" to """
          <?xml version="1.0" encoding="UTF-8"?>
          <p:sld xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main"
                 xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"
                 xmlns:m="http://schemas.openxmlformats.org/officeDocument/2006/math">
            <p:cSld>
              <p:spTree>
                <p:sp>
                  <p:nvSpPr><p:cNvPr id="2" name="Title"/><p:cNvSpPr/><p:nvPr><p:ph type="title"/></p:nvPr></p:nvSpPr>
                  <p:spPr/>
                  <p:txBody>
                    <a:bodyPr anchor="ctr"><a:normAutofit fontScale="75000"/></a:bodyPr>
                    <a:p><a:r><a:t>Optical Fibre</a:t></a:r></a:p>
                  </p:txBody>
                </p:sp>
                <p:sp>
                  <p:nvSpPr><p:cNvPr id="3" name="Content"/><p:cNvSpPr/><p:nvPr><p:ph idx="1"/></p:nvPr></p:nvSpPr>
                  <p:spPr/>
                  <p:txBody>
                    <a:bodyPr/>
                    <a:p>
                      <a:r><a:t>Frequency 10</a:t></a:r>
                      <a:r><a:rPr baseline="30000"/><a:t>14</a:t></a:r>
                      <a:r><a:t> Hz</a:t></a:r>
                    </a:p>
                    <a:p>
                      <m:oMath><m:r><m:t>NA=sqrt(n1-n2)</m:t></m:r></m:oMath>
                    </a:p>
                  </p:txBody>
                </p:sp>
                <p:grpSp>
                  <p:grpSpPr>
                    <a:xfrm>
                      <a:off x="914400" y="914400"/><a:ext cx="4572000" cy="2286000"/>
                      <a:chOff x="0" y="0"/><a:chExt cx="4572000" cy="2286000"/>
                    </a:xfrm>
                  </p:grpSpPr>
                  <p:grpSp>
                    <p:grpSpPr>
                      <a:xfrm>
                        <a:off x="914400" y="0"/><a:ext cx="1828800" cy="914400"/>
                        <a:chOff x="0" y="0"/><a:chExt cx="1828800" cy="914400"/>
                      </a:xfrm>
                    </p:grpSpPr>
                    <p:sp>
                      <p:nvSpPr><p:cNvPr id="9" name="Nested"/><p:cNvSpPr/><p:nvPr/></p:nvSpPr>
                      <p:spPr><a:xfrm><a:off x="0" y="0"/><a:ext cx="1828800" cy="914400"/></a:xfrm></p:spPr>
                      <p:txBody><a:bodyPr/><a:p><a:r><a:t>GroupedLabel</a:t></a:r></a:p></p:txBody>
                    </p:sp>
                  </p:grpSp>
                </p:grpSp>
              </p:spTree>
            </p:cSld>
          </p:sld>
        """.trimIndent(),
        "ppt/slides/_rels/slide1.xml.rels" to """
          <?xml version="1.0" encoding="UTF-8"?>
          <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
            <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slideLayout" Target="../slideLayouts/slideLayout1.xml"/>
          </Relationships>
        """.trimIndent(),
      ),
    )

    val compiled = PptxToHtml.compile(pptx)
    assertTrue(compiled.isSlideDeck)
    val html = compiled.render(darkMode = false, singlePageMode = true)
    assertTrue(html.contains("Optical Fibre"))
    // 32pt * 0.75 normAutofit = 24pt on 960pt wide slide = 2.5cqw!
    assertTrue(html.contains("2.5cqw"))
    assertTrue(html.contains("class=\"t-dark sp-sup\""))
    assertTrue(html.contains("NA=sqrt(n1-n2)"))
    assertTrue(html.contains("GroupedLabel"))
    // Nested group x = 1in + 1in = 2in out of 13.333in = 15% (NOT 22.5% from double transform!)
    assertTrue(html.contains("left:15%;"))
    assertTrue(html.contains("-webkit-text-size-adjust: none"))
    assertTrue(html.contains("aspect-ratio: var(--ar"))
  }

  private fun pptRecord(verInst: Int, recType: Int, payload: ByteArray): ByteArray {
    val bb = ByteBuffer.allocate(8 + payload.size).order(ByteOrder.LITTLE_ENDIAN)
    bb.putShort(verInst.toShort())
    bb.putShort(recType.toShort())
    bb.putInt(payload.size)
    bb.put(payload)
    return bb.array()
  }

  @Test
  fun legacyPptSkipsMasterBoilerplateDecodesCp1252AndExtractsLiveSlidesOnly() {
    // Build a synthetic PowerPoint Document stream containing:
    // 1. MainMaster (0x03F8) with boilerplate "Click to edit Master title style" -> MUST BE SKIPPED!
    // 2. Notes (0x03F0) with "Speaker secret" -> MUST BE SKIPPED!
    // 3. Slide 1 (0x03EE) with UTF-16LE title + CP1252 bullet & smart quote (0x92 = right single quote)
    val masterAtom = pptRecord(0x0000, 0x0FA8, "Click to edit Master title style".toByteArray(Charsets.ISO_8859_1))
    val masterContainer = pptRecord(0x000F, 0x03F8, masterAtom)

    val notesAtom = pptRecord(0x0000, 0x0FA8, "Speaker secret".toByteArray(Charsets.ISO_8859_1))
    val notesContainer = pptRecord(0x000F, 0x03F0, notesAtom)

    val titleAtom = pptRecord(0x0000, 0x0FA0, "Fibre Optics".toByteArray(Charsets.UTF_16LE))
    // CP1252: 0x95 = bullet, 0x92 = right single quotation mark
    val bodyBytes = byteArrayOf(0x95.toByte(), ' '.code.toByte(), 'I'.code.toByte(), 't'.code.toByte(), 0x92.toByte(), 's'.code.toByte(), ' '.code.toByte(), 'f'.code.toByte(), 'a'.code.toByte(), 's'.code.toByte(), 't'.code.toByte())
    val bodyAtom = pptRecord(0x0000, 0x0FA8, bodyBytes)
    val slidePayload = ByteArrayOutputStream().apply {
      write(titleAtom)
      write(bodyAtom)
    }.toByteArray()
    val slideContainer = pptRecord(0x000F, 0x03EE, slidePayload)

    val pptStream = ByteArrayOutputStream().apply {
      write(masterContainer)
      write(notesContainer)
      write(slideContainer)
    }.toByteArray()

    val slides = LegacyOfficeToHtml.extractPptSlides(pptStream)
    assertEquals(1, slides.size)
    assertEquals("Fibre Optics", slides[0][0])
    assertTrue(slides[0][1].contains("\u2022"))
    assertTrue(slides[0][1].contains("It\u2019s fast"))
    assertFalse(slides.flatten().any { it.contains("Click to edit Master") })
    assertFalse(slides.flatten().any { it.contains("Speaker secret") })
  }

  @Test
  fun pptxHandlesMergedTableCellsAndPictureFilledShapes() {
    val pptx = tempFolder.newFile("table_picfill.pptx")
    val tinyPng = byteArrayOf(
      0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
      0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52,
      0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x01,
      0x08, 0x02, 0x00, 0x00, 0x00, 0x90.toByte(), 0x77, 0x53, 0xDE.toByte(),
    )
    ZipOutputStream(pptx.outputStream()).use { zos ->
      val textEntries = mapOf(
        "ppt/presentation.xml" to """
          <?xml version="1.0" encoding="UTF-8"?>
          <p:presentation xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main"
                          xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
            <p:sldIdLst><p:sldId id="256" r:id="rId1"/></p:sldIdLst>
            <p:sldSz cx="12192000" cy="6858000"/>
          </p:presentation>
        """.trimIndent(),
        "ppt/_rels/presentation.xml.rels" to """
          <?xml version="1.0" encoding="UTF-8"?>
          <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
            <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slide" Target="slides/slide1.xml"/>
          </Relationships>
        """.trimIndent(),
        "ppt/slides/_rels/slide1.xml.rels" to """
          <?xml version="1.0" encoding="UTF-8"?>
          <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
            <Relationship Id="rIdImg" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/image" Target="../media/banner.png"/>
          </Relationships>
        """.trimIndent(),
        "ppt/slides/slide1.xml" to """
          <?xml version="1.0" encoding="UTF-8"?>
          <p:sld xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main"
                 xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"
                 xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
            <p:cSld>
              <p:spTree>
                <p:sp>
                  <p:nvSpPr><p:cNvPr id="2" name="Banner"/><p:cNvSpPr/><p:nvPr/></p:nvSpPr>
                  <p:spPr>
                    <a:xfrm><a:off x="0" y="0"/><a:ext cx="4572000" cy="2286000"/></a:xfrm>
                    <a:blipFill><a:blip r:embed="rIdImg"/></a:blipFill>
                  </p:spPr>
                </p:sp>
                <p:graphicFrame>
                  <p:xfrm><a:off x="457200" y="2743200"/><a:ext cx="9144000" cy="2743200"/></p:xfrm>
                  <a:graphic><a:graphicData><a:tbl>
                    <a:tr h="457200">
                      <a:tc gridSpan="2"><a:txBody><a:bodyPr/><a:p><a:r><a:t>MergedHeader</a:t></a:r></a:p></a:txBody></a:tc>
                      <a:tc hMerge="1"><a:txBody><a:bodyPr/><a:p><a:r><a:t>SKIP_ME</a:t></a:r></a:p></a:txBody></a:tc>
                    </a:tr>
                  </a:tbl></a:graphicData></a:graphic>
                </p:graphicFrame>
              </p:spTree>
            </p:cSld>
          </p:sld>
        """.trimIndent(),
      )
      for ((path, content) in textEntries) {
        zos.putNextEntry(ZipEntry(path))
        zos.write(content.toByteArray(Charsets.UTF_8))
        zos.closeEntry()
      }
      zos.putNextEntry(ZipEntry("ppt/media/banner.png"))
      zos.write(tinyPng)
      zos.closeEntry()
    }

    val compiled = PptxToHtml.compile(pptx)
    assertEquals(1, compiled.mediaAssets.size)
    val webViewHtml = compiled.renderForWebView(ReadingMode.WHITE)
    assertTrue(webViewHtml.contains("https://rh.local/m/0"))
    assertFalse(webViewHtml.contains("data:image/png;base64,"))
    val html = compiled.render(darkMode = false)
    assertTrue(html.contains("data:image/png;base64,"))
    assertTrue(html.contains("colspan=\"2\""))
    assertTrue(html.contains("MergedHeader"))
    assertFalse(html.contains("SKIP_ME"))
  }

  @Test
  fun pptxSinglePageDeckModeOmitsScrollSnapStopAndHeavySvgFilters() {
    val file = tempFolder.newFile("fast_deck.pptx")
    ZipOutputStream(file.outputStream()).use { zos ->
      fun put(name: String, body: String) {
        zos.putNextEntry(ZipEntry(name))
        zos.write(body.toByteArray(Charsets.UTF_8))
        zos.closeEntry()
      }
      put(
        "[Content_Types].xml",
        """<?xml version="1.0" encoding="UTF-8"?><Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/ppt/presentation.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.presentation.main+xml"/><Override PartName="/ppt/slides/slide1.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.slide+xml"/></Types>""",
      )
      put(
        "_rels/.rels",
        """<?xml version="1.0" encoding="UTF-8"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="ppt/presentation.xml"/></Relationships>""",
      )
      put(
        "ppt/presentation.xml",
        """<?xml version="1.0" encoding="UTF-8"?><p:presentation xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main" xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><p:sldSz cx="12192000" cy="6858000"/><p:sldIdLst><p:sldId id="256" r:id="rId1"/></p:sldIdLst></p:presentation>""",
      )
      put(
        "ppt/_rels/presentation.xml.rels",
        """<?xml version="1.0" encoding="UTF-8"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slide" Target="slides/slide1.xml"/></Relationships>""",
      )
      put(
        "ppt/slides/slide1.xml",
        """<?xml version="1.0" encoding="UTF-8"?><p:sld xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main" xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"><p:cSld><p:spTree><p:sp><p:spPr><a:xfrm><a:off x="914400" y="914400"/><a:ext cx="4572000" cy="914400"/></a:xfrm></p:spPr><p:txBody><a:bodyPr/><a:p><a:r><a:t>Hello Slide</a:t></a:r></a:p></p:txBody></p:sp></p:spTree></p:cSld></p:sld>""",
      )
    }

    val compiled = PptxToHtml.compile(file)
    assertTrue(compiled.isSlideDeck)
    assertEquals(1, compiled.slides.size)
    val singleHtml = compiled.renderSingleSlideForWebView(0, ReadingMode.PAPER)
    assertTrue(singleHtml.contains("Hello Slide"))
    assertTrue(singleHtml.contains("touch-action: manipulation"))
    assertFalse(singleHtml.contains("scroll-snap-stop: always"))
    assertFalse(singleHtml.contains("scroll-snap-type"))
    assertFalse(singleHtml.contains("feTurbulence"))
    val contHtml = compiled.renderForWebView(ReadingMode.WHITE, singlePageMode = false)
    assertTrue(contHtml.contains("content-visibility: auto"))
  }

  @Test
  fun pptxPreservesCroppedImagesFlipsMasterDecorConnectorsTableGridHangingIndentsAndAlpha() {
    val file = tempFolder.newFile("precision_deck.pptx")
    val tinyPng = byteArrayOf(
      0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
      0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52,
      0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x01,
      0x08, 0x02, 0x00, 0x00, 0x00, 0x90.toByte(), 0x77, 0x53, 0xDE.toByte(),
    )
    ZipOutputStream(file.outputStream()).use { zos ->
      fun put(name: String, body: String) {
        zos.putNextEntry(ZipEntry(name))
        zos.write(body.toByteArray(Charsets.UTF_8))
        zos.closeEntry()
      }
      put(
        "ppt/presentation.xml",
        """<?xml version="1.0" encoding="UTF-8"?>
          <p:presentation xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main"
                          xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
            <p:sldIdLst><p:sldId id="256" r:id="rId1"/></p:sldIdLst>
            <p:sldSz cx="12192000" cy="6858000"/>
          </p:presentation>""".trimIndent(),
      )
      put(
        "ppt/_rels/presentation.xml.rels",
        """<?xml version="1.0" encoding="UTF-8"?>
          <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
            <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slide" Target="slides/slide1.xml"/>
          </Relationships>""".trimIndent(),
      )
      put(
        "ppt/slideMasters/slideMaster1.xml",
        """<?xml version="1.0" encoding="UTF-8"?>
          <p:sldMaster xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main"
                       xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
            <p:cSld><p:spTree>
              <p:sp>
                <p:nvSpPr><p:cNvPr id="2" name="TopAccentBar"/><p:cNvSpPr/><p:nvPr/></p:nvSpPr>
                <p:spPr>
                  <a:xfrm><a:off x="0" y="0"/><a:ext cx="12192000" cy="182880"/></a:xfrm>
                  <a:solidFill><a:srgbClr val="6D1226"/></a:solidFill>
                </p:spPr>
              </p:sp>
              <p:sp>
                <p:nvSpPr><p:cNvPr id="3" name="MasterBody"/><p:cNvSpPr/><p:nvPr><p:ph type="body"/></p:nvPr></p:nvSpPr>
                <p:spPr><a:xfrm><a:off x="914400" y="1371600"/><a:ext cx="10058400" cy="4572000"/></a:xfrm></p:spPr>
              </p:sp>
            </p:spTree></p:cSld>
          </p:sldMaster>""".trimIndent(),
      )
      put(
        "ppt/slideMasters/_rels/slideMaster1.xml.rels",
        """<?xml version="1.0" encoding="UTF-8"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"/>""",
      )
      put(
        "ppt/slideLayouts/slideLayout1.xml",
        """<?xml version="1.0" encoding="UTF-8"?>
          <p:sldLayout xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main"
                       xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
            <p:cSld><p:spTree>
              <p:sp>
                <p:nvSpPr><p:cNvPr id="4" name="BodyNoXfrm"/><p:cNvSpPr/><p:nvPr><p:ph type="body" idx="1"/></p:nvPr></p:nvSpPr>
                <p:spPr/>
              </p:sp>
            </p:spTree></p:cSld>
          </p:sldLayout>""".trimIndent(),
      )
      put(
        "ppt/slideLayouts/_rels/slideLayout1.xml.rels",
        """<?xml version="1.0" encoding="UTF-8"?>
          <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
            <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slideMaster" Target="../slideMasters/slideMaster1.xml"/>
          </Relationships>""".trimIndent(),
      )
      put(
        "ppt/slides/_rels/slide1.xml.rels",
        """<?xml version="1.0" encoding="UTF-8"?>
          <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
            <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slideLayout" Target="../slideLayouts/slideLayout1.xml"/>
            <Relationship Id="rIdImg" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/image" Target="../media/photo.png"/>
          </Relationships>""".trimIndent(),
      )
      put(
        "ppt/slides/slide1.xml",
        """<?xml version="1.0" encoding="UTF-8"?>
          <p:sld xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main"
                 xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"
                 xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
            <p:cSld><p:spTree>
              <p:sp>
                <p:nvSpPr><p:cNvPr id="5" name="InheritedBody"/><p:cNvSpPr/><p:nvPr><p:ph idx="1"/></p:nvPr></p:nvSpPr>
                <p:spPr/>
                <p:txBody>
                  <a:bodyPr/>
                  <a:p>
                    <a:pPr marL="274320" indent="-274320"><a:buChar char="•"/></a:pPr>
                    <a:r><a:t>Hanging Bullet</a:t></a:r>
                  </a:p>
                </p:txBody>
              </p:sp>
              <p:sp>
                <p:nvSpPr><p:cNvPr id="6" name="Scrim"/><p:cNvSpPr/><p:nvPr/></p:nvSpPr>
                <p:spPr>
                  <a:xfrm><a:off x="0" y="4572000"/><a:ext cx="6096000" cy="914400"/></a:xfrm>
                  <a:solidFill><a:srgbClr val="000000"><a:alpha val="40000"/></a:srgbClr></a:solidFill>
                </p:spPr>
              </p:sp>
              <p:pic>
                <p:nvPicPr><p:cNvPr id="7" name="CroppedAvatar"/><p:cNvPicPr/><p:nvPr/></p:nvPicPr>
                <p:blipFill>
                  <a:blip r:embed="rIdImg"/>
                  <a:srcRect l="25000" t="0" r="25000" b="0"/>
                </p:blipFill>
                <p:spPr>
                  <a:xfrm flipH="1"><a:off x="6096000" y="914400"/><a:ext cx="2743200" cy="2743200"/></a:xfrm>
                  <a:prstGeom prst="ellipse"/>
                </p:spPr>
              </p:pic>
              <p:cxnSp>
                <p:nvCxnSpPr><p:cNvPr id="8" name="Divider"/><p:cNvCxnSpPr/><p:nvPr/></p:nvCxnSpPr>
                <p:spPr>
                  <a:xfrm><a:off x="914400" y="1100000"/><a:ext cx="9144000" cy="0"/></a:xfrm>
                  <a:ln w="19050"><a:solidFill><a:srgbClr val="334155"/></a:solidFill></a:ln>
                </p:spPr>
              </p:cxnSp>
              <p:graphicFrame>
                <p:xfrm><a:off x="914400" y="5486400"/><a:ext cx="9144000" cy="914400"/></p:xfrm>
                <a:graphic><a:graphicData><a:tbl>
                  <a:tblGrid><a:gridCol w="2286000"/><a:gridCol w="6858000"/></a:tblGrid>
                  <a:tr h="457200">
                    <a:tc><a:txBody><a:bodyPr/><a:p><a:r><a:t>ID</a:t></a:r></a:p></a:txBody></a:tc>
                    <a:tc><a:txBody><a:bodyPr/><a:p><a:r><a:t>Details</a:t></a:r></a:p></a:txBody></a:tc>
                  </a:tr>
                </a:tbl></a:graphicData></a:graphic>
              </p:graphicFrame>
            </p:spTree></p:cSld>
          </p:sld>""".trimIndent(),
      )
      zos.putNextEntry(ZipEntry("ppt/media/photo.png"))
      zos.write(tinyPng)
      zos.closeEntry()
    }

    val html = PptxToHtml.compile(file).renderForWebView(ReadingMode.WHITE)
    // Master decorative bar rendered
    assertTrue(html.contains("#6D1226"))
    // Layout idx="1" inherited master type="body" box (left = 1in / 13.333in = 7.5%)
    assertTrue(html.contains("left:7.5%;"))
    // Hanging indent preserved
    assertTrue(html.contains("text-indent:-"))
    // Translucent alpha scrim preserved as rgba(0,0,0,0.4)
    assertTrue(html.contains("rgba(0,0,0,0.4)"))
    // Cropped + flipped + circular avatar image
    assertTrue(html.contains("class=\"pic-wrap\""))
    assertTrue(html.contains("border-radius:50%;"))
    assertTrue(html.contains("scaleX(-1)"))
    assertTrue(html.contains("width:200%;"))
    // Connector SVG line rendered
    assertTrue(html.contains("class=\"cxn-svg\""))
    // Table colgroup widths (25% / 75%)
    assertTrue(html.contains("<col style=\"width:25%\"/>"))
    assertTrue(html.contains("<col style=\"width:75%\"/>"))
  }

  @Test
  fun wingdingsAndSymbolBulletsNormalizeToCrispUnicodeGlyphs() {
    assertEquals("•", PptxToHtml.normalizeBulletGlyph("l", "Wingdings"))
    assertEquals("▪", PptxToHtml.normalizeBulletGlyph("§", "Wingdings"))
    assertEquals("▫", PptxToHtml.normalizeBulletGlyph("q", "Wingdings"))
    assertEquals("❖", PptxToHtml.normalizeBulletGlyph("v", "Wingdings"))
    assertEquals("✓", PptxToHtml.normalizeBulletGlyph("ü", "Wingdings"))
    assertEquals("➔", PptxToHtml.normalizeBulletGlyph("Ø", "Wingdings"))
    assertEquals("•", PptxToHtml.normalizeBulletGlyph("", "Symbol"))
    assertEquals("•", PptxToHtml.normalizeBulletGlyph("•", "Arial"))
    assertEquals("→", PptxToHtml.normalizeBulletGlyph("→", null))
  }

  @Test
  fun literalSlidePlaceholderTokensInsideSlideTextAreNeverMutated() {
    val file = tempFolder.newFile("literal_tokens.pptx")
    ZipOutputStream(file.outputStream()).use { zos ->
      fun put(name: String, body: String) {
        zos.putNextEntry(ZipEntry(name))
        zos.write(body.toByteArray(Charsets.UTF_8))
        zos.closeEntry()
      }
      put(
        "ppt/presentation.xml",
        """<?xml version="1.0" encoding="UTF-8"?>
        <p:presentation xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main"
                        xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
          <p:sldIdLst><p:sldId id="256" r:id="rId1"/></p:sldIdLst>
          <p:sldSz cx="12192000" cy="6858000"/>
        </p:presentation>""".trimIndent(),
      )
      put(
        "ppt/_rels/presentation.xml.rels",
        """<?xml version="1.0" encoding="UTF-8"?>
        <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
          <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slide" Target="slides/slide1.xml"/>
        </Relationships>""".trimIndent(),
      )
      put(
        "ppt/slides/slide1.xml",
        """<?xml version="1.0" encoding="UTF-8"?>
        <p:sld xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main"
               xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
          <p:cSld><p:spTree>
            <p:sp>
              <p:spPr><a:xfrm><a:off x="914400" y="914400"/><a:ext cx="9144000" cy="914400"/></a:xfrm></p:spPr>
              <p:txBody><a:bodyPr/><a:p><a:r><a:t>Macro __SLIDE_IDX__ / __SLIDE_TOTAL__</a:t></a:r></a:p></p:txBody>
            </p:sp>
          </p:spTree></p:cSld>
        </p:sld>""".trimIndent(),
      )
    }
    val html = PptxToHtml.compile(file).renderForWebView(ReadingMode.WHITE)
    assertTrue(html.contains("Slide 1 / 1"))
    assertTrue(html.contains("Macro __SLIDE_IDX__ / __SLIDE_TOTAL__"))
  }

  @Test
  fun ppsxSlideShowCompilesAllSlidesAndSupportsSingleSlideFocusRendering() {
    val ppsxFile = tempFolder.newFile("lecture_show.ppsx")
    ZipOutputStream(ppsxFile.outputStream()).use { zos ->
      fun put(name: String, content: String) {
        zos.putNextEntry(ZipEntry(name))
        zos.write(content.toByteArray(Charsets.UTF_8))
        zos.closeEntry()
      }
      put(
        "[Content_Types].xml",
        """<?xml version="1.0" encoding="UTF-8"?>
          <Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
            <Override PartName="/ppt/presentation.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.slideshow.main+xml"/>
            <Override PartName="/ppt/slides/slide1.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.slide+xml"/>
            <Override PartName="/ppt/slides/slide2.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.slide+xml"/>
          </Types>""",
      )
      put(
        "_rels/.rels",
        """<?xml version="1.0" encoding="UTF-8"?>
          <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
            <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="ppt/presentation.xml"/>
          </Relationships>""",
      )
      put(
        "ppt/presentation.xml",
        """<?xml version="1.0" encoding="UTF-8"?>
          <p:presentation xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
            <p:sldIdLst>
              <p:sldId id="256" r:id="rId1"/>
              <p:sldId id="257" r:id="rId2"/>
            </p:sldIdLst>
            <p:sldSz cx="12192000" cy="6858000"/>
          </p:presentation>""",
      )
      put(
        "ppt/_rels/presentation.xml.rels",
        """<?xml version="1.0" encoding="UTF-8"?>
          <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
            <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slide" Target="slides/slide1.xml"/>
            <Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slide" Target="slides/slide2.xml"/>
          </Relationships>""",
      )
      put(
        "ppt/slides/slide1.xml",
        """<?xml version="1.0" encoding="UTF-8"?>
          <p:sld xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main" xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
            <p:cSld><p:spTree>
              <p:sp>
                <p:spPr><a:xfrm><a:off x="914400" y="914400"/><a:ext cx="9144000" cy="1828800"/></a:xfrm></p:spPr>
                <p:txBody><a:bodyPr/><a:p><a:r><a:t>PPSX Cover Slide</a:t></a:r></a:p></p:txBody>
              </p:sp>
            </p:spTree></p:cSld>
          </p:sld>""",
      )
      put(
        "ppt/slides/slide2.xml",
        """<?xml version="1.0" encoding="UTF-8"?>
          <p:sld xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main" xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
            <p:cSld><p:spTree>
              <p:sp>
                <p:spPr><a:xfrm><a:off x="914400" y="914400"/><a:ext cx="9144000" cy="1828800"/></a:xfrm></p:spPr>
                <p:txBody><a:bodyPr/><a:p><a:r><a:t>PPSX Second Slide</a:t></a:r></a:p></p:txBody>
              </p:sp>
            </p:spTree></p:cSld>
          </p:sld>""",
      )
    }

    val compiled = PptxToHtml.compile(ppsxFile)
    assertTrue(compiled.isSlideDeck)
    assertEquals(2, compiled.slides.size)

    val slide1Html = compiled.renderSingleSlideForWebView(0, ReadingMode.WHITE)
    val slide2Html = compiled.renderSingleSlideForWebView(1, ReadingMode.DARK)
    assertTrue(slide1Html.contains("PPSX Cover Slide"))
    assertFalse(slide1Html.contains("PPSX Second Slide"))
    assertTrue(slide2Html.contains("PPSX Second Slide"))
    assertFalse(slide2Html.contains("PPSX Cover Slide"))
    assertEquals("application/vnd.openxmlformats-officedocument.presentationml.slideshow", OoxmlHelper.mimeTypeForExtension("ppsx"))
    assertEquals("application/vnd.ms-powerpoint.slideshow.macroenabled.12", OoxmlHelper.mimeTypeForExtension("ppsm"))
  }

  @Test
  fun slideDeckCssAvoidsUnfallbackInsetAndGuardsAspectRatioForOlderWebViews() {
    assertFalse(OoxmlHelper.SLIDE_DECK_CSS.contains("inset:"))
    assertTrue(OoxmlHelper.SLIDE_DECK_CSS.contains("top: 0; right: 0; bottom: 0; left: 0;"))
    val singleHtml = OoxmlHelper.wrapHtmlDocument(
      title = "Show",
      css = OoxmlHelper.SLIDE_DECK_CSS,
      bodyHtml = "<div class=\"slide-wrap\"><div class=\"slide\"></div></div>",
      readingMode = ReadingMode.WHITE,
      isSlideDeck = true,
      singlePageMode = true,
    )
    assertTrue(singleHtml.contains("@supports (aspect-ratio: 1 / 1)"))
    assertTrue(singleHtml.contains("aspect-ratio: var(--ar"))
  }

  @Test
  fun ppsxWithWindowsBackslashZipEntriesAndAlternateContentFallbackRendersCleanly() {
    val ppsxFile = tempFolder.newFile("win_compat.ppsx")
    ZipOutputStream(ppsxFile.outputStream()).use { zos ->
      fun put(name: String, content: String) {
        zos.putNextEntry(ZipEntry(name))
        zos.write(content.toByteArray(Charsets.UTF_8))
        zos.closeEntry()
      }
      put(
        "ppt\\presentation.xml",
        """<?xml version="1.0" encoding="UTF-8"?>
          <p:presentation xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
            <p:sldIdLst><p:sldId id="256" r:id="rId1"/></p:sldIdLst>
            <p:sldSz cx="12192000" cy="6858000"/>
          </p:presentation>""",
      )
      put(
        "ppt\\_rels\\presentation.xml.rels",
        """<?xml version="1.0" encoding="UTF-8"?>
          <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
            <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slide" Target="slides\\slide1.xml"/>
          </Relationships>""",
      )
      put(
        "ppt\\slides\\slide1.xml",
        """<?xml version="1.0" encoding="UTF-8"?>
          <p:sld xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main"
                 xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"
                 xmlns:mc="http://schemas.openxmlformats.org/markup-compatibility/2006">
            <p:cSld><p:spTree>
              <mc:AlternateContent>
                <mc:Choice Requires="p14"><p:oleObj name="UnsupportedVideo"/></mc:Choice>
                <mc:Fallback>
                  <p:sp>
                    <p:spPr><a:xfrm><a:off x="914400" y="914400"/><a:ext cx="9144000" cy="1828800"/></a:xfrm></p:spPr>
                    <p:txBody><a:bodyPr/><a:p><a:r><a:t>Fallback Shape Recovered</a:t></a:r></a:p></p:txBody>
                  </p:sp>
                </mc:Fallback>
              </mc:AlternateContent>
              <mc:AlternateContent>
                <mc:Choice Requires="p14">
                  <p:sp>
                    <p:spPr><a:xfrm><a:off x="914400" y="3000000"/><a:ext cx="9144000" cy="1828800"/></a:xfrm></p:spPr>
                    <p:txBody><a:bodyPr/><a:p><a:r><a:t>Primary Choice Rendered</a:t></a:r></a:p></p:txBody>
                  </p:sp>
                </mc:Choice>
                <mc:Fallback>
                  <p:sp>
                    <p:spPr><a:xfrm><a:off x="914400" y="3000000"/><a:ext cx="9144000" cy="1828800"/></a:xfrm></p:spPr>
                    <p:txBody><a:bodyPr/><a:p><a:r><a:t>Duplicate Fallback Must Not Render</a:t></a:r></a:p></p:txBody>
                  </p:sp>
                </mc:Fallback>
              </mc:AlternateContent>
            </p:spTree></p:cSld>
          </p:sld>""",
      )
    }

    val compiled = PptxToHtml.compile(ppsxFile)
    assertTrue(compiled.isSlideDeck)
    assertEquals(1, compiled.slides.size)
    val html = compiled.renderSingleSlideForWebView(0, ReadingMode.WHITE)
    assertTrue(html.contains("Fallback Shape Recovered"))
    assertTrue(html.contains("Primary Choice Rendered"))
    assertFalse(html.contains("Duplicate Fallback Must Not Render"))
  }

  @Test
  fun ole2HeaderProbeDetectsLegacyOrEncryptedPpsxContainers() {
    val oleFile = tempFolder.newFile("encrypted_or_legacy.ppsx")
    oleFile.writeBytes(byteArrayOf(0xD0.toByte(), 0xCF.toByte(), 0x11, 0xE0.toByte(), 0xA1.toByte(), 0xB1.toByte(), 0x1A, 0xE1.toByte(), 0, 0))
    assertTrue(LegacyOfficeToHtml.isOle2ContainerFile(oleFile))

    val zipFile = tempFolder.newFile("normal.ppsx")
    zipFile.writeBytes(byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0x14, 0x00, 0x00, 0x00))
    assertFalse(LegacyOfficeToHtml.isOle2ContainerFile(zipFile))
  }

  @Test
  fun pptxEliminatesGhostStrutInflationAndResolvesSchemaOrderSpacing() {
    val file = tempFolder.newFile("strut_and_spacing.pptx")
    ZipOutputStream(file.outputStream()).use { zos ->
      fun put(name: String, content: String) {
        zos.putNextEntry(ZipEntry(name))
        zos.write(content.toByteArray(Charsets.UTF_8))
        zos.closeEntry()
      }
      put(
        "ppt/presentation.xml",
        """<?xml version="1.0" encoding="UTF-8"?>
          <p:presentation xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
            <p:sldIdLst><p:sldId id="256" r:id="rId1"/></p:sldIdLst>
            <p:sldSz cx="9144000" cy="6858000"/>
          </p:presentation>""",
      )
      put(
        "ppt/_rels/presentation.xml.rels",
        """<?xml version="1.0" encoding="UTF-8"?>
          <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
            <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slide" Target="slides/slide1.xml"/>
          </Relationships>""",
      )
      put(
        "ppt/slides/_rels/slide1.xml.rels",
        """<?xml version="1.0" encoding="UTF-8"?>
          <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
            <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slideLayout" Target="../slideLayouts/slideLayout1.xml"/>
          </Relationships>""",
      )
      put(
        "ppt/slideLayouts/_rels/slideLayout1.xml.rels",
        """<?xml version="1.0" encoding="UTF-8"?>
          <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
            <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slideMaster" Target="../slideMasters/slideMaster1.xml"/>
          </Relationships>""",
      )
      put(
        "ppt/slideMasters/slideMaster1.xml",
        """<?xml version="1.0" encoding="UTF-8"?>
          <p:sldMaster xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main" xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
            <p:cSld><p:spTree/></p:cSld>
            <p:txStyles>
              <p:bodyStyle>
                <a:lvl1pPr marL="457200" indent="-228600">
                  <a:buChar char="•"/>
                  <a:defRPr sz="2800"/>
                </a:lvl1pPr>
              </p:bodyStyle>
            </p:txStyles>
          </p:sldMaster>""",
      )
      put(
        "ppt/slideLayouts/slideLayout1.xml",
        """<?xml version="1.0" encoding="UTF-8"?>
          <p:sldLayout xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main" xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
            <p:cSld><p:spTree>
              <p:sp>
                <p:nvSpPr><p:cNvPr id="2" name="Body"/><p:cNvSpPr/><p:nvPr><p:ph type="body"/></p:nvPr></p:nvSpPr>
                <p:spPr><a:xfrm><a:off x="914400" y="914400"/><a:ext cx="7315200" cy="4572000"/></a:xfrm></p:spPr>
              </p:sp>
            </p:spTree></p:cSld>
          </p:sldLayout>""",
      )
      put(
        "ppt/slides/slide1.xml",
        """<?xml version="1.0" encoding="UTF-8"?>
          <p:sld xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main" xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
            <p:cSld><p:spTree>
              <p:sp>
                <p:nvSpPr><p:cNvPr id="3" name="Content"/><p:cNvSpPr/><p:nvPr><p:ph type="body" idx="4294967295"/></p:nvPr></p:nvSpPr>
                <p:txBody>
                  <a:bodyPr/>
                  <a:p>
                    <a:pPr><a:lnSpc><a:spcPts val="3600"/></a:lnSpc><a:buNone/><a:defRPr sz="3600"/></a:pPr>
                    <a:r><a:rPr sz="3600"/><a:t>ExactLineHeading</a:t></a:r>
                  </a:p>
                  <a:p>
                    <a:pPr><a:buNone/></a:pPr>
                    <a:r><a:rPr sz="1080"/><a:t>CompactFootnoteRun</a:t></a:r>
                  </a:p>
                </p:txBody>
              </p:sp>
            </p:spTree></p:cSld>
          </p:sld>""",
      )
    }

    val html = PptxToHtml.compile(file).render(ReadingMode.WHITE)
    assertTrue(html.contains("left:10%;"))
    assertTrue(html.contains("line-height:1;"))
    assertTrue(html.contains("font-size:1.5cqw;line-height:1.15;\"><span"))
    assertFalse(html.contains("text-indent:-"))
  }

  @Test
  fun pptxAlignsBulletsWithTabStopBoxAndFormatsMultiLevelAutoNumbers() {
    val file = tempFolder.newFile("bullets_and_autonum.pptx")
    ZipOutputStream(file.outputStream()).use { zos ->
      fun put(name: String, content: String) {
        zos.putNextEntry(ZipEntry(name))
        zos.write(content.toByteArray(Charsets.UTF_8))
        zos.closeEntry()
      }
      put(
        "ppt/presentation.xml",
        """<?xml version="1.0" encoding="UTF-8"?>
          <p:presentation xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
            <p:sldIdLst><p:sldId id="256" r:id="rId1"/></p:sldIdLst>
            <p:sldSz cx="9144000" cy="6858000"/>
          </p:presentation>""",
      )
      put(
        "ppt/_rels/presentation.xml.rels",
        """<?xml version="1.0" encoding="UTF-8"?>
          <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
            <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slide" Target="slides/slide1.xml"/>
          </Relationships>""",
      )
      put(
        "ppt/slides/slide1.xml",
        """<?xml version="1.0" encoding="UTF-8"?>
          <p:sld xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main" xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
            <p:cSld><p:spTree>
              <p:sp>
                <p:nvSpPr><p:cNvPr id="2" name="List"/><p:cNvSpPr/><p:nvPr/></p:nvSpPr>
                <p:spPr><a:xfrm><a:off x="914400" y="914400"/><a:ext cx="7315200" cy="4572000"/></a:xfrm></p:spPr>
                <p:txBody>
                  <a:bodyPr/>
                  <a:p>
                    <a:pPr lvl="0" marL="457200" marR="228600" indent="-228600"><a:buAutoNum type="romanUcPeriod"/></a:pPr>
                    <a:r><a:rPr sz="1800"/><a:t>FirstSection</a:t></a:r>
                  </a:p>
                  <a:p>
                    <a:pPr lvl="1" marL="914400" indent="-228600"><a:buAutoNum type="alphaLcParenR"/></a:pPr>
                    <a:r><a:rPr sz="1600"/><a:t>SubPointA</a:t></a:r>
                  </a:p>
                  <a:p>
                    <a:pPr lvl="1" marL="914400" indent="-228600"><a:buAutoNum type="alphaLcParenR"/></a:pPr>
                    <a:r><a:rPr sz="1600"/><a:t>SubPointB</a:t></a:r>
                  </a:p>
                  <a:p>
                    <a:pPr lvl="0" marL="457200" indent="-228600"><a:buAutoNum type="romanUcPeriod"/></a:pPr>
                    <a:r><a:rPr sz="1800"/><a:t>SecondSection</a:t></a:r>
                  </a:p>
                  <a:p>
                    <a:pPr lvl="1" marL="914400" indent="-228600"><a:buAutoNum type="alphaLcParenR"/></a:pPr>
                    <a:r><a:rPr sz="1600"/><a:t>ResetSubPointA</a:t></a:r>
                  </a:p>
                </p:txBody>
              </p:sp>
            </p:spTree></p:cSld>
          </p:sld>""",
      )
    }

    val html = PptxToHtml.compile(file).render(ReadingMode.WHITE)
    assertTrue(html.contains("<span class=\"sp-bu\" style=\"min-width:2.5cqw;\">I.</span>"))
    assertTrue(html.contains("<span class=\"sp-bu\" style=\"min-width:2.5cqw;\">a)</span>"))
    assertTrue(html.contains("<span class=\"sp-bu\" style=\"min-width:2.5cqw;\">b)</span>"))
    assertTrue(html.contains("<span class=\"sp-bu\" style=\"min-width:2.5cqw;\">II.</span>"))
    assertTrue(html.contains("padding-right:2.5cqw;"))
    assertTrue(html.contains("ResetSubPointA"))
  }

  @Test
  fun pptxSupportsVerticalAxisTextAndTableCellMarginsWithoutMidWordBreakCss() {
    val file = tempFolder.newFile("vert_and_table_pad.pptx")
    ZipOutputStream(file.outputStream()).use { zos ->
      fun put(name: String, content: String) {
        zos.putNextEntry(ZipEntry(name))
        zos.write(content.toByteArray(Charsets.UTF_8))
        zos.closeEntry()
      }
      put(
        "ppt/presentation.xml",
        """<?xml version="1.0" encoding="UTF-8"?>
          <p:presentation xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
            <p:sldIdLst><p:sldId id="256" r:id="rId1"/></p:sldIdLst>
            <p:sldSz cx="9144000" cy="6858000"/>
          </p:presentation>""",
      )
      put(
        "ppt/_rels/presentation.xml.rels",
        """<?xml version="1.0" encoding="UTF-8"?>
          <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
            <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slide" Target="slides/slide1.xml"/>
          </Relationships>""",
      )
      put(
        "ppt/slides/slide1.xml",
        """<?xml version="1.0" encoding="UTF-8"?>
          <p:sld xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main" xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
            <p:cSld><p:spTree>
              <p:sp>
                <p:nvSpPr><p:cNvPr id="2" name="YAxis"/><p:cNvSpPr/><p:nvPr/></p:nvSpPr>
                <p:spPr><a:xfrm><a:off x="457200" y="914400"/><a:ext cx="457200" cy="3657600"/></a:xfrm></p:spPr>
                <p:txBody>
                  <a:bodyPr vert="vert270" wrap="none" anchorCtr="1"/>
                  <a:p><a:r><a:rPr sz="1400"/><a:t>Current (mA)</a:t></a:r></a:p>
                </p:txBody>
              </p:sp>
              <p:graphicFrame>
                <p:nvGraphicFramePr><p:cNvPr id="3" name="Tbl"/><p:cNvGraphicFramePr/><p:nvPr/></p:nvGraphicFramePr>
                <p:xfrm><a:off x="1828800" y="1828800"/><a:ext cx="5486400" cy="1828800"/></p:xfrm>
                <a:graphic><a:graphicData><a:tbl>
                  <a:tblGrid><a:gridCol w="5486400"/></a:tblGrid>
                  <a:tr h="914400">
                    <a:tc>
                      <a:txBody><a:bodyPr/><a:p><a:r><a:t>BandGap</a:t></a:r></a:p></a:txBody>
                      <a:tcPr marL="182880" marR="182880" marT="91440" marB="91440"/>
                    </a:tc>
                  </a:tr>
                </a:tbl></a:graphicData></a:graphic>
              </p:graphicFrame>
            </p:spTree></p:cSld>
          </p:sld>""",
      )
    }

    val html = PptxToHtml.compile(file).render(ReadingMode.WHITE)
    assertTrue(html.contains("writing-mode:vertical-rl;") && html.contains("transform:rotate(180deg);"))
    assertTrue(html.contains("align-items:center;"))
    assertTrue(html.contains("padding:1cqw 2cqw 1cqw 2cqw;"))
    assertTrue(OoxmlHelper.SLIDE_DECK_CSS.contains("word-break: normal;"))
    assertFalse(OoxmlHelper.SLIDE_DECK_CSS.contains("word-break: break-word;"))
  }

  @Test
  fun pptxNormalizesArabicParenAndAlphaUppercaseAutoNumbersCleanly() {
    val file = tempFolder.newFile("autonum_variants.pptx")
    ZipOutputStream(file.outputStream()).use { zos ->
      fun put(name: String, content: String) {
        zos.putNextEntry(ZipEntry(name))
        zos.write(content.toByteArray(Charsets.UTF_8))
        zos.closeEntry()
      }
      put(
        "ppt/presentation.xml",
        """<?xml version="1.0" encoding="UTF-8"?>
          <p:presentation xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
            <p:sldIdLst><p:sldId id="256" r:id="rId1"/></p:sldIdLst>
            <p:sldSz cx="9144000" cy="6858000"/>
          </p:presentation>""",
      )
      put(
        "ppt/_rels/presentation.xml.rels",
        """<?xml version="1.0" encoding="UTF-8"?>
          <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
            <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slide" Target="slides/slide1.xml"/>
          </Relationships>""",
      )
      put(
        "ppt/slides/slide1.xml",
        """<?xml version="1.0" encoding="UTF-8"?>
          <p:sld xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main" xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
            <p:cSld><p:spTree>
              <p:sp>
                <p:nvSpPr><p:cNvPr id="2" name="Num"/><p:cNvSpPr/><p:nvPr/></p:nvSpPr>
                <p:spPr><a:xfrm><a:off x="914400" y="914400"/><a:ext cx="7315200" cy="3657600"/></a:xfrm></p:spPr>
                <p:txBody>
                  <a:bodyPr/>
                  <a:p><a:pPr><a:buAutoNum type="arabicParenR" startAt="3"/></a:pPr><a:r><a:t>StepThree</a:t></a:r></a:p>
                  <a:p><a:pPr><a:buAutoNum type="alphaUcPeriod"/></a:pPr><a:r><a:t>StepFour</a:t></a:r></a:p>
                </p:txBody>
              </p:sp>
            </p:spTree></p:cSld>
          </p:sld>""",
      )
    }
    val html = PptxToHtml.compile(file).render(ReadingMode.WHITE)
    assertTrue(html.contains("3) "))
    assertTrue(html.contains("A. "))
  }

  @Test
  fun pptxHandlesBodyTextRotationIndependentOfShapeBox() {
    val file = tempFolder.newFile("body_rot.pptx")
    ZipOutputStream(file.outputStream()).use { zos ->
      fun put(name: String, content: String) {
        zos.putNextEntry(ZipEntry(name))
        zos.write(content.toByteArray(Charsets.UTF_8))
        zos.closeEntry()
      }
      put(
        "ppt/presentation.xml",
        """<?xml version="1.0" encoding="UTF-8"?>
          <p:presentation xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
            <p:sldIdLst><p:sldId id="256" r:id="rId1"/></p:sldIdLst>
            <p:sldSz cx="9144000" cy="6858000"/>
          </p:presentation>""",
      )
      put(
        "ppt/_rels/presentation.xml.rels",
        """<?xml version="1.0" encoding="UTF-8"?>
          <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
            <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slide" Target="slides/slide1.xml"/>
          </Relationships>""",
      )
      put(
        "ppt/slides/slide1.xml",
        """<?xml version="1.0" encoding="UTF-8"?>
          <p:sld xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main" xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
            <p:cSld><p:spTree>
              <p:sp>
                <p:nvSpPr><p:cNvPr id="2" name="RotText"/><p:cNvSpPr/><p:nvPr/></p:nvSpPr>
                <p:spPr><a:xfrm><a:off x="914400" y="914400"/><a:ext cx="2743200" cy="914400"/></a:xfrm></p:spPr>
                <p:txBody>
                  <a:bodyPr rot="5400000"/>
                  <a:p><a:r><a:t>TiltedLabel</a:t></a:r></a:p>
                </p:txBody>
              </p:sp>
            </p:spTree></p:cSld>
          </p:sld>""",
      )
    }
    val html = PptxToHtml.compile(file).render(ReadingMode.WHITE)
    assertTrue(html.contains("transform:rotate(90deg);"))
    assertTrue(html.contains("TiltedLabel"))
  }

  @Test
  fun pptxAutoShapesCenterTextByDefaultWhileTextBoxesStayTopLeft() {
    val file = tempFolder.newFile("autoshape_vs_txbox.pptx")
    ZipOutputStream(file.outputStream()).use { zos ->
      fun put(name: String, content: String) {
        zos.putNextEntry(ZipEntry(name))
        zos.write(content.toByteArray(Charsets.UTF_8))
        zos.closeEntry()
      }
      put(
        "ppt/presentation.xml",
        """<?xml version="1.0" encoding="UTF-8"?>
          <p:presentation xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
            <p:sldIdLst><p:sldId id="256" r:id="rId1"/></p:sldIdLst>
            <p:sldSz cx="9144000" cy="6858000"/>
          </p:presentation>""",
      )
      put(
        "ppt/_rels/presentation.xml.rels",
        """<?xml version="1.0" encoding="UTF-8"?>
          <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
            <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slide" Target="slides/slide1.xml"/>
          </Relationships>""",
      )
      put(
        "ppt/slides/slide1.xml",
        """<?xml version="1.0" encoding="UTF-8"?>
          <p:sld xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main" xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
            <p:cSld><p:spTree>
              <p:sp>
                <p:nvSpPr><p:cNvPr id="2" name="DiagramBox"/><p:cNvSpPr/><p:nvPr/></p:nvSpPr>
                <p:spPr>
                  <a:xfrm><a:off x="914400" y="914400"/><a:ext cx="2743200" cy="1371600"/></a:xfrm>
                  <a:prstGeom prst="roundRect"/>
                  <a:solidFill><a:srgbClr val="1E3A8A"/></a:solidFill>
                </p:spPr>
                <p:txBody><a:bodyPr/><a:p><a:r><a:t>P-N Junction</a:t></a:r></a:p></p:txBody>
              </p:sp>
              <p:sp>
                <p:nvSpPr><p:cNvPr id="3" name="NoteBox"/><p:cNvSpPr txBox="1"/><p:nvPr/></p:nvSpPr>
                <p:spPr>
                  <a:xfrm><a:off x="914400" y="2743200"/><a:ext cx="3657600" cy="914400"/></a:xfrm>
                  <a:prstGeom prst="rect"/>
                </p:spPr>
                <p:txBody><a:bodyPr/><a:p><a:r><a:t>LeftAlignedNote</a:t></a:r></a:p></p:txBody>
              </p:sp>
            </p:spTree></p:cSld>
          </p:sld>""",
      )
    }

    val html = PptxToHtml.compile(file).render(ReadingMode.WHITE)
    assertTrue(html.contains("sp sp-dark-fill sp-ctr"))
    assertTrue(html.contains("text-align:center") && html.contains("P-N Junction"))
    assertTrue(html.contains("text-align:left") && html.contains("LeftAlignedNote"))
  }

  @Test
  fun pptxCentersOverflowingNoWrapLabelsSymmetricallyAndRendersStructuredOmmlFractions() {
    val file = tempFolder.newFile("nowrap_and_omml.pptx")
    ZipOutputStream(file.outputStream()).use { zos ->
      fun put(name: String, content: String) {
        zos.putNextEntry(ZipEntry(name))
        zos.write(content.toByteArray(Charsets.UTF_8))
        zos.closeEntry()
      }
      put(
        "ppt/presentation.xml",
        """<?xml version="1.0" encoding="UTF-8"?>
          <p:presentation xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
            <p:sldIdLst><p:sldId id="256" r:id="rId1"/></p:sldIdLst>
            <p:sldSz cx="9144000" cy="6858000"/>
          </p:presentation>""",
      )
      put(
        "ppt/_rels/presentation.xml.rels",
        """<?xml version="1.0" encoding="UTF-8"?>
          <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
            <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slide" Target="slides/slide1.xml"/>
          </Relationships>""",
      )
      put(
        "ppt/slides/slide1.xml",
        """<?xml version="1.0" encoding="UTF-8"?>
          <p:sld xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main"
                 xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"
                 xmlns:m="http://schemas.openxmlformats.org/officeDocument/2006/math"
                 xmlns:mc="http://schemas.openxmlformats.org/markup-compatibility/2006">
            <p:cSld><p:spTree>
              <p:sp>
                <p:nvSpPr><p:cNvPr id="2" name="TightLabel"/><p:cNvSpPr txBox="1"/><p:nvPr/></p:nvSpPr>
                <p:spPr><a:xfrm><a:off x="3657600" y="914400"/><a:ext cx="914400" cy="457200"/></a:xfrm></p:spPr>
                <p:txBody>
                  <a:bodyPr wrap="none"/>
                  <a:p><a:pPr algn="ctr"/><a:r><a:t>Centered Wide Label</a:t></a:r></a:p>
                </p:txBody>
              </p:sp>
              <p:sp>
                <p:nvSpPr><p:cNvPr id="3" name="Formula"/><p:cNvSpPr txBox="1"/><p:nvPr/></p:nvSpPr>
                <p:spPr><a:xfrm><a:off x="914400" y="2286000"/><a:ext cx="6400800" cy="914400"/></a:xfrm></p:spPr>
                <p:txBody>
                  <a:bodyPr/>
                  <a:p>
                    <m:oMath>
                      <m:f>
                        <m:num><m:sSub><m:e><m:r><m:t>I</m:t></m:r></m:e><m:sub><m:r><m:t>C</m:t></m:r></m:sub></m:sSub></m:num>
                        <m:den><m:sSub><m:e><m:r><m:t>I</m:t></m:r></m:e><m:sub><m:r><m:t>B</m:t></m:r></m:sub></m:sSub></m:den>
                      </m:f>
                    </m:oMath>
                    <mc:AlternateContent>
                      <mc:Choice Requires="unsupported"/>
                      <mc:Fallback><a:r><a:t> = Beta</a:t></a:r></mc:Fallback>
                    </mc:AlternateContent>
                  </a:p>
                </p:txBody>
              </p:sp>
            </p:spTree></p:cSld>
          </p:sld>""",
      )
    }

    val html = PptxToHtml.compile(file).render(ReadingMode.WHITE)
    assertTrue(html.contains("display:flex;justify-content:center;white-space:nowrap;"))
    assertTrue(html.contains("I<sub class=\"sp-sub\">C</sub>/I<sub class=\"sp-sub\">B</sub>"))
    assertTrue(html.contains(" = Beta"))
  }

  @Test
  fun pptxLoadsSlideMasterSpecificThemeAndInheritsCtrTitleFromMasterTitle() {
    val file = tempFolder.newFile("master_theme_and_ctrtitle.pptx")
    ZipOutputStream(file.outputStream()).use { zos ->
      fun put(name: String, content: String) {
        zos.putNextEntry(ZipEntry(name))
        zos.write(content.toByteArray(Charsets.UTF_8))
        zos.closeEntry()
      }
      put(
        "ppt/presentation.xml",
        """<?xml version="1.0" encoding="UTF-8"?>
          <p:presentation xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
            <p:sldIdLst><p:sldId id="256" r:id="rId1"/></p:sldIdLst>
            <p:sldSz cx="9144000" cy="6858000"/>
          </p:presentation>""",
      )
      put(
        "ppt/_rels/presentation.xml.rels",
        """<?xml version="1.0" encoding="UTF-8"?>
          <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
            <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slide" Target="slides/slide1.xml"/>
          </Relationships>""",
      )
      put(
        "ppt/slides/_rels/slide1.xml.rels",
        """<?xml version="1.0" encoding="UTF-8"?>
          <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
            <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slideLayout" Target="../slideLayouts/slideLayout1.xml"/>
          </Relationships>""",
      )
      put(
        "ppt/slideLayouts/_rels/slideLayout1.xml.rels",
        """<?xml version="1.0" encoding="UTF-8"?>
          <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
            <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slideMaster" Target="../slideMasters/slideMaster1.xml"/>
          </Relationships>""",
      )
      put(
        "ppt/slideMasters/_rels/slideMaster1.xml.rels",
        """<?xml version="1.0" encoding="UTF-8"?>
          <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
            <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/theme" Target="../theme/theme1.xml"/>
          </Relationships>""",
      )
      put(
        "ppt/theme/theme1.xml",
        """<?xml version="1.0" encoding="UTF-8"?>
          <a:theme xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
            <a:themeElements><a:clrScheme name="CustomMaster">
              <a:dk1><a:srgbClr val="112233"/></a:dk1>
              <a:lt1><a:srgbClr val="FFFFFF"/></a:lt1>
              <a:accent1><a:srgbClr val="8B1E3F"/></a:accent1>
            </a:clrScheme></a:themeElements>
          </a:theme>""",
      )
      put(
        "ppt/slideMasters/slideMaster1.xml",
        """<?xml version="1.0" encoding="UTF-8"?>
          <p:sldMaster xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main" xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
            <p:cSld><p:spTree>
              <p:sp>
                <p:nvSpPr><p:cNvPr id="2" name="MasterTitle"/><p:cNvSpPr/><p:nvPr><p:ph type="title"/></p:nvPr></p:nvSpPr>
                <p:spPr><a:xfrm><a:off x="914400" y="1371600"/><a:ext cx="7315200" cy="1371600"/></a:xfrm></p:spPr>
              </p:sp>
            </p:spTree></p:cSld>
          </p:sldMaster>""",
      )
      put(
        "ppt/slideLayouts/slideLayout1.xml",
        """<?xml version="1.0" encoding="UTF-8"?>
          <p:sldLayout xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main" xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
            <p:cSld><p:spTree>
              <p:sp>
                <p:nvSpPr><p:cNvPr id="2" name="CoverTitle"/><p:cNvSpPr/><p:nvPr><p:ph type="ctrTitle"/></p:nvPr></p:nvSpPr>
              </p:sp>
            </p:spTree></p:cSld>
          </p:sldLayout>""",
      )
      put(
        "ppt/slides/slide1.xml",
        """<?xml version="1.0" encoding="UTF-8"?>
          <p:sld xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main" xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
            <p:cSld><p:spTree>
              <p:sp>
                <p:nvSpPr><p:cNvPr id="3" name="SlideTitle"/><p:cNvSpPr/><p:nvPr><p:ph type="ctrTitle"/></p:nvPr></p:nvSpPr>
                <p:txBody><a:bodyPr/><a:p><a:r><a:rPr><a:solidFill><a:schemeClr val="accent1"/></a:solidFill></a:rPr><a:t>Semiconductors</a:t></a:r></a:p></p:txBody>
              </p:sp>
            </p:spTree></p:cSld>
          </p:sld>""",
      )
    }

    val html = PptxToHtml.compile(file).render(ReadingMode.WHITE)
    assertTrue(html.contains("#8B1E3F"))
    assertTrue(html.contains("left:10%;top:20%;"))
  }

  @Test
  fun pptxRendersSmartArtDiagramDrawingShapesInsideGraphicFrame() {
    val file = tempFolder.newFile("smartart_diagram.pptx")
    ZipOutputStream(file.outputStream()).use { zos ->
      fun put(name: String, content: String) {
        zos.putNextEntry(ZipEntry(name))
        zos.write(content.toByteArray(Charsets.UTF_8))
        zos.closeEntry()
      }
      put(
        "ppt/presentation.xml",
        """<?xml version="1.0" encoding="UTF-8"?>
          <p:presentation xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
            <p:sldIdLst><p:sldId id="256" r:id="rId1"/></p:sldIdLst>
            <p:sldSz cx="9144000" cy="6858000"/>
          </p:presentation>""",
      )
      put(
        "ppt/_rels/presentation.xml.rels",
        """<?xml version="1.0" encoding="UTF-8"?>
          <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
            <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slide" Target="slides/slide1.xml"/>
          </Relationships>""",
      )
      put(
        "ppt/slides/_rels/slide1.xml.rels",
        """<?xml version="1.0" encoding="UTF-8"?>
          <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
            <Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/diagramData" Target="../diagrams/data1.xml"/>
            <Relationship Id="rId3" Type="http://schemas.microsoft.com/office/2007/relationships/diagramDrawing" Target="../diagrams/drawing1.xml"/>
          </Relationships>""",
      )
      put(
        "ppt/diagrams/drawing1.xml",
        """<?xml version="1.0" encoding="UTF-8"?>
          <dsp:drawing xmlns:dsp="http://schemas.microsoft.com/office/drawing/2008/diagram" xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
            <dsp:spTree>
              <dsp:sp>
                <dsp:nvSpPr><dsp:cNvPr id="1" name="Node1"/><dsp:cNvSpPr/></dsp:nvSpPr>
                <dsp:spPr>
                  <a:xfrm><a:off x="0" y="0"/><a:ext cx="2743200" cy="1371600"/></a:xfrm>
                  <a:prstGeom prst="roundRect"/>
                  <a:solidFill><a:srgbClr val="2563EB"/></a:solidFill>
                </dsp:spPr>
                <dsp:txBody><a:bodyPr/><a:p><a:r><a:t>SmartArtNodeAlpha</a:t></a:r></a:p></dsp:txBody>
              </dsp:sp>
            </dsp:spTree>
          </dsp:drawing>""",
      )
      put(
        "ppt/slides/slide1.xml",
        """<?xml version="1.0" encoding="UTF-8"?>
          <p:sld xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main"
                 xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"
                 xmlns:dgm="http://schemas.openxmlformats.org/drawingml/2006/diagram"
                 xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
            <p:cSld><p:spTree>
              <p:graphicFrame>
                <p:nvGraphicFramePr><p:cNvPr id="5" name="Diagram"/><p:cNvGraphicFramePr/><p:nvPr/></p:nvGraphicFramePr>
                <p:xfrm><a:off x="914400" y="1371600"/><a:ext cx="5486400" cy="2743200"/></p:xfrm>
                <a:graphic><a:graphicData><dgm:relIds r:dm="rId2"/></a:graphicData></a:graphic>
              </p:graphicFrame>
            </p:spTree></p:cSld>
          </p:sld>""",
      )
    }

    val html = PptxToHtml.compile(file).render(ReadingMode.WHITE)
    assertTrue(html.contains("SmartArtNodeAlpha"))
    assertTrue(html.contains("left:10%;top:20%;"))
  }

  @Test
  fun pptxRespectsTableFirstRowZeroFlagWithoutForcingBoldHeaderBackground() {
    val file = tempFolder.newFile("table_no_header.pptx")
    ZipOutputStream(file.outputStream()).use { zos ->
      fun put(name: String, content: String) {
        zos.putNextEntry(ZipEntry(name))
        zos.write(content.toByteArray(Charsets.UTF_8))
        zos.closeEntry()
      }
      put(
        "ppt/presentation.xml",
        """<?xml version="1.0" encoding="UTF-8"?>
          <p:presentation xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
            <p:sldIdLst><p:sldId id="256" r:id="rId1"/></p:sldIdLst>
            <p:sldSz cx="9144000" cy="6858000"/>
          </p:presentation>""",
      )
      put(
        "ppt/_rels/presentation.xml.rels",
        """<?xml version="1.0" encoding="UTF-8"?>
          <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
            <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slide" Target="slides/slide1.xml"/>
          </Relationships>""",
      )
      put(
        "ppt/slides/slide1.xml",
        """<?xml version="1.0" encoding="UTF-8"?>
          <p:sld xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main" xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
            <p:cSld><p:spTree>
              <p:graphicFrame>
                <p:nvGraphicFramePr><p:cNvPr id="3" name="PlainTbl"/><p:cNvGraphicFramePr/><p:nvPr/></p:nvGraphicFramePr>
                <p:xfrm><a:off x="914400" y="914400"/><a:ext cx="5486400" cy="1828800"/></p:xfrm>
                <a:graphic><a:graphicData><a:tbl>
                  <a:tblPr firstRow="0"/>
                  <a:tblGrid><a:gridCol w="5486400"/></a:tblGrid>
                  <a:tr h="914400"><a:tc><a:txBody><a:bodyPr/><a:p><a:r><a:t>PlainDataCell</a:t></a:r></a:p></a:txBody></a:tc></a:tr>
                </a:tbl></a:graphicData></a:graphic>
              </p:graphicFrame>
            </p:spTree></p:cSld>
          </p:sld>""",
      )
    }

    val html = PptxToHtml.compile(file).render(ReadingMode.WHITE)
    assertTrue(html.contains("PlainDataCell"))
    assertFalse(html.contains("background:#e2e8f0;"))
    assertTrue(html.contains("overflow:visible;"))
  }
}
