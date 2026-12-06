package com.rhreader.app.converter

import com.rhreader.app.converter.OoxmlHelper.attrAnyNs
import com.rhreader.app.converter.OoxmlHelper.fmt
import com.rhreader.app.converter.OoxmlHelper.htmlEscape
import com.rhreader.app.converter.OoxmlHelper.isDarkHexColor
import com.rhreader.app.converter.OoxmlHelper.brightenAccentForDark
import com.rhreader.app.converter.OoxmlHelper.isSaturatedAccentHex
import com.rhreader.app.converter.OoxmlHelper.relIdAttr
import com.rhreader.app.converter.OoxmlHelper.safeNextText
import com.rhreader.app.converter.OoxmlHelper.skipElement
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.util.zip.ZipFile
import kotlin.math.abs

/**
 * Pure-Kotlin OOXML .pptx slide deck -> responsive HTML slide cards converter.
 */
object PptxToHtml {
    private const val EMU_PER_INCH = 914400.0

    private data class LayoutInfo(
        val placeholders: Map<String, Box> = emptyMap(),
        val bgHex: String? = null,
        val bgImgUri: String? = null,
    )

    private data class Box(
        val xIn: Double,
        val yIn: Double,
        val wIn: Double,
        val hIn: Double,
        val rotDeg: Double = 0.0,
    )

    private data class GroupTransform(
        val xIn: Double,
        val yIn: Double,
        val wIn: Double,
        val hIn: Double,
        val chXIn: Double,
        val chYIn: Double,
        val chWIn: Double,
        val chHIn: Double,
    ) {
        fun map(b: Box): Box {
            val sx = if (chWIn > 0.001) wIn / chWIn else 1.0
            val sy = if (chHIn > 0.001) hIn / chHIn else 1.0
            return Box(
                xIn = xIn + (b.xIn - chXIn) * sx,
                yIn = yIn + (b.yIn - chYIn) * sy,
                wIn = (b.wIn * sx).coerceAtLeast(0.05),
                hIn = (b.hIn * sy).coerceAtLeast(0.05),
                rotDeg = b.rotDeg,
            )
        }

        fun compose(child: GroupTransform): GroupTransform {
            val mapped = map(Box(child.xIn, child.yIn, child.wIn, child.hIn, 0.0))
            return GroupTransform(
                xIn = mapped.xIn,
                yIn = mapped.yIn,
                wIn = mapped.wIn,
                hIn = mapped.hIn,
                chXIn = child.chXIn,
                chYIn = child.chYIn,
                chWIn = child.chWIn,
                chHIn = child.chHIn,
            )
        }
    }

    fun convertToHtml(file: File, darkMode: Boolean): String = compile(file).render(darkMode)

    fun compile(file: File): CompiledHtml {
        ZipFile(file).use { zip ->
            val presEntry = OoxmlHelper.findZipEntry(zip, "ppt/presentation.xml")
                ?: throw IllegalArgumentException("Invalid .pptx file: missing ppt/presentation.xml")
            val presRels = OoxmlHelper.loadRels(zip, "ppt/_rels/presentation.xml.rels")

            var slideWIn = 13.333
            var slideHIn = 7.5
            val slideRelIds = ArrayList<String>()

            zip.getInputStream(presEntry).use { stream ->
                val p = OoxmlHelper.newParser(stream)
                var ev = p.eventType
                while (ev != XmlPullParser.END_DOCUMENT) {
                    if (ev == XmlPullParser.START_TAG) {
                        when (p.name) {
                            "sldSz" -> {
                                slideWIn = ((attrAnyNs(p, "cx")?.toDoubleOrNull() ?: 12192000.0) / EMU_PER_INCH)
                                    .coerceAtLeast(1.0)
                                slideHIn = ((attrAnyNs(p, "cy")?.toDoubleOrNull() ?: 6858000.0) / EMU_PER_INCH)
                                    .coerceAtLeast(1.0)
                            }
                            "sldId" -> relIdAttr(p, "id")?.let { slideRelIds.add(it) }
                        }
                    }
                    ev = p.next()
                }
            }

            val themeColors = loadThemeColors(zip, presRels)
            val mediaCache = HashMap<String, String>()
            val layoutCache = HashMap<String, LayoutInfo>()
            val masterInfoCache = HashMap<String, LayoutInfo>()
            val bodySb = StringBuilder(32768)

            val aspectPct = ((slideHIn / slideWIn) * 100.0).coerceIn(25.0, 200.0)
            val aspectRatio = (slideWIn / slideHIn).coerceIn(0.5, 4.0)
            var slideNum = 0
            for (rId in slideRelIds) {
                val rel = presRels[rId] ?: continue
                val slidePath = OoxmlHelper.resolveZipPath("ppt/presentation.xml", rel.target)
                val slideEntry = OoxmlHelper.findZipEntry(zip, slidePath) ?: continue
                slideNum++
                val slideRels = OoxmlHelper.loadPartRels(zip, slidePath)
                val layoutInfo = loadLayoutInfo(zip, slidePath, slideRels, themeColors, mediaCache, layoutCache, masterInfoCache)
                val innerSb = StringBuilder(4096)
                var bgHex: String? = layoutInfo.bgHex
                var bgImgUri: String? = layoutInfo.bgImgUri

                zip.getInputStream(slideEntry).use { stream ->
                    val p = OoxmlHelper.newParser(stream)
                    val bgInfo = parseSlideContent(
                        p = p,
                        slidePath = slidePath,
                        slideRels = slideRels,
                        slideWIn = slideWIn,
                        slideHIn = slideHIn,
                        zip = zip,
                        theme = themeColors,
                        layoutBoxes = layoutInfo.placeholders,
                        inheritedBgHex = layoutInfo.bgHex,
                        mediaCache = mediaCache,
                        sb = innerSb,
                    )
                    if (bgInfo.first != null) bgHex = bgInfo.first
                    if (bgInfo.second != null) bgImgUri = bgInfo.second
                }

                val isDarkSlide = bgImgUri != null || isDarkHexColor(bgHex)
                val slideClass = if (isDarkSlide) "slide slide-dark" else "slide slide-light"
                bodySb.append("<div class=\"slide-wrap\"><div class=\"slide-num\">Slide ").append(slideNum).append("</div>")
                bodySb.append("<section class=\"").append(slideClass).append("\" style=\"--ar:").append(fmt(aspectRatio)).append(";padding-top:").append(fmt(aspectPct)).append("%;")
                if (!bgHex.isNullOrEmpty()) {
                    bodySb.append("background:#").append(bgHex).append(';')
                }
                bodySb.append("\"><div class=\"slide-inner\">")
                bgImgUri?.let { uri ->
                    bodySb.append("<img loading=\"lazy\" decoding=\"async\" src=\"").append(uri)
                        .append("\" style=\"position:absolute;inset:0;width:100%;height:100%;object-fit:cover;\"/>")
                }
                bodySb.append(innerSb)
                bodySb.append("</div></section></div>")
            }

            if (slideNum == 0) {
                bodySb.append("<p style=\"padding:16px;\">No readable slides found in this presentation.</p>")
            }

            val css = """
                * { box-sizing: border-box; }
                html, body {
                  margin: 0;
                  padding: 10px 10px 64px 10px;
                  background: #e2e8f0;
                  font-family: -apple-system, Roboto, "Segoe UI", sans-serif;
                }
                .slide-wrap { margin-bottom: 14px; }
                .slide-num { display: inline-block; font-size: 11px; color: #475569; background: rgba(15,23,42,0.06); padding: 2px 8px; border-radius: 10px; margin: 0 0 6px 2px; font-weight: 600; }
                .slide {
                  position: relative;
                  width: 100%;
                  container-type: inline-size;
                  background: #ffffff;
                  border-radius: 10px;
                  box-shadow: 0 4px 16px rgba(0,0,0,0.14);
                  overflow: hidden;
                }
                .slide-inner {
                  position: absolute;
                  inset: 0;
                }
                .sp {
                  position: absolute;
                  display: flex;
                  flex-direction: column;
                  justify-content: flex-start;
                  overflow: hidden;
                  padding: 0.45cqw 0.7cqw;
                }
                .sp-p { margin: 0 0 0.35cqw 0; line-height: 1.18; white-space: pre-wrap; overflow-wrap: break-word; }
                .ppt-table { width: 100%; height: 100%; border-collapse: collapse; table-layout: fixed; font-size: 1.45cqw; }
                .ppt-table td { border: 1px solid #cbd5e1; padding: 3px 4px; vertical-align: middle; overflow-wrap: break-word; }
            """.trimIndent()

            return CompiledHtml(title = file.nameWithoutExtension, css = css, bodyHtml = bodySb.toString(), isSlideDeck = true)
        }
    }

    private fun parseSlideContent(
        p: XmlPullParser,
        slidePath: String,
        slideRels: Map<String, OoxmlRel>,
        slideWIn: Double,
        slideHIn: Double,
        zip: ZipFile,
        theme: Map<String, String>,
        layoutBoxes: Map<String, Box>,
        inheritedBgHex: String?,
        mediaCache: MutableMap<String, String>,
        sb: StringBuilder,
    ): Pair<String?, String?> {
        var slideBg: String? = inheritedBgHex
        var slideBgImg: String? = null
        var ev = p.eventType
        while (ev != XmlPullParser.END_DOCUMENT) {
            if (ev == XmlPullParser.START_TAG) {
                when (p.name) {
                    "Fallback" -> skipElement(p)
                    "bg" -> {
                        val (col, img) = parseBackground(p, slidePath, slideRels, zip, theme, mediaCache)
                        if (col != null) slideBg = col
                        if (img != null) slideBgImg = img
                    }
                    "sp" -> parseShape(p, slideWIn, slideHIn, theme, layoutBoxes, null, slideBg, sb)
                    "pic" -> parsePic(p, slidePath, slideRels, slideWIn, slideHIn, zip, layoutBoxes, mediaCache, null, sb)
                    "graphicFrame" -> parseTableFrame(p, slideWIn, slideHIn, theme, null, sb)
                    "grpSp" -> parseGroupShape(p, slidePath, slideRels, slideWIn, slideHIn, zip, theme, layoutBoxes, mediaCache, null, slideBg, sb)
                }
            }
            ev = p.next()
        }
        return slideBg to slideBgImg
    }

    private fun loadLayoutInfo(
        zip: ZipFile,
        slidePath: String,
        slideRels: Map<String, OoxmlRel>,
        theme: Map<String, String>,
        mediaCache: MutableMap<String, String>,
        cache: MutableMap<String, LayoutInfo>,
        masterInfoCache: MutableMap<String, LayoutInfo>,
    ): LayoutInfo {
        val layoutRel = slideRels.values.firstOrNull { it.type.contains("slideLayout", ignoreCase = true) }
            ?: return LayoutInfo()
        val layoutPath = OoxmlHelper.resolveZipPath(slidePath, layoutRel.target)
        cache[layoutPath]?.let { return it }
        val entry = OoxmlHelper.findZipEntry(zip, layoutPath) ?: return LayoutInfo().also { cache[layoutPath] = it }
        val layoutRels = OoxmlHelper.loadPartRels(zip, layoutPath)
        val map = HashMap<String, Box>()
        var bgHex: String? = null
        var bgImg: String? = null
        zip.getInputStream(entry).use { stream ->
            val p = OoxmlHelper.newParser(stream)
            var ev = p.eventType
            while (ev != XmlPullParser.END_DOCUMENT) {
                if (ev == XmlPullParser.START_TAG) {
                    when (p.name) {
                        "bg" -> {
                            val (col, img) = parseBackground(p, layoutPath, layoutRels, zip, theme, mediaCache)
                            if (col != null) bgHex = col
                            if (img != null) bgImg = img
                        }
                        "sp" -> {
                            val spDepth = p.depth
                            var phType: String? = null
                            var phIdx: String? = null
                            var box: Box? = null
                            while (true) {
                                val sev = p.next()
                                if (sev == XmlPullParser.END_DOCUMENT || (sev == XmlPullParser.END_TAG && p.depth == spDepth)) break
                                if (sev != XmlPullParser.START_TAG) continue
                                when (p.name) {
                                    "ph" -> {
                                        phType = attrAnyNs(p, "type") ?: phType
                                        phIdx = attrAnyNs(p, "idx") ?: phIdx
                                    }
                                    "xfrm" -> if (box == null) box = readBox(p)
                                }
                            }
                            if (box != null) {
                                if (!phIdx.isNullOrEmpty()) map["idx:$phIdx"] = box
                                if (!phType.isNullOrEmpty()) map.putIfAbsent("type:$phType", box)
                            }
                        }
                    }
                }
                ev = p.next()
            }
        }
        val masterInfo = loadMasterInfo(zip, layoutPath, layoutRels, theme, mediaCache, masterInfoCache)
        for ((k, v) in masterInfo.placeholders) {
            map.putIfAbsent(k, v)
        }
        if (bgHex == null && bgImg == null) {
            bgHex = masterInfo.bgHex
            bgImg = masterInfo.bgImgUri
        }
        return LayoutInfo(map, bgHex, bgImg).also { cache[layoutPath] = it }
    }

    private fun loadMasterInfo(
        zip: ZipFile,
        layoutPath: String,
        layoutRels: Map<String, OoxmlRel>,
        theme: Map<String, String>,
        mediaCache: MutableMap<String, String>,
        cache: MutableMap<String, LayoutInfo>,
    ): LayoutInfo {
        val masterRel = layoutRels.values.firstOrNull { it.type.contains("slideMaster", ignoreCase = true) }
            ?: return LayoutInfo()
        val masterPath = OoxmlHelper.resolveZipPath(layoutPath, masterRel.target)
        cache[masterPath]?.let { return it }
        val entry = OoxmlHelper.findZipEntry(zip, masterPath) ?: return LayoutInfo().also { cache[masterPath] = it }
        val masterRels = OoxmlHelper.loadPartRels(zip, masterPath)
        val map = HashMap<String, Box>()
        var bgHex: String? = null
        var bgImg: String? = null
        zip.getInputStream(entry).use { stream ->
            val p = OoxmlHelper.newParser(stream)
            var ev = p.eventType
            while (ev != XmlPullParser.END_DOCUMENT) {
                if (ev == XmlPullParser.START_TAG) {
                    when (p.name) {
                        "bg" -> {
                            val (col, img) = parseBackground(p, masterPath, masterRels, zip, theme, mediaCache)
                            if (col != null) bgHex = col
                            if (img != null) bgImg = img
                        }
                        "sp" -> {
                            val spDepth = p.depth
                            var phType: String? = null
                            var phIdx: String? = null
                            var box: Box? = null
                            while (true) {
                                val sev = p.next()
                                if (sev == XmlPullParser.END_DOCUMENT || (sev == XmlPullParser.END_TAG && p.depth == spDepth)) break
                                if (sev != XmlPullParser.START_TAG) continue
                                when (p.name) {
                                    "ph" -> {
                                        phType = attrAnyNs(p, "type") ?: phType
                                        phIdx = attrAnyNs(p, "idx") ?: phIdx
                                    }
                                    "xfrm" -> if (box == null) box = readBox(p)
                                }
                            }
                            if (box != null) {
                                if (!phIdx.isNullOrEmpty()) map["idx:$phIdx"] = box
                                if (!phType.isNullOrEmpty()) map.putIfAbsent("type:$phType", box)
                            }
                        }
                    }
                }
                ev = p.next()
            }
        }
        return LayoutInfo(map, bgHex, bgImg).also { cache[masterPath] = it }
    }

    private fun parseBackground(
        p: XmlPullParser,
        slidePath: String,
        slideRels: Map<String, OoxmlRel>,
        zip: ZipFile,
        theme: Map<String, String>,
        mediaCache: MutableMap<String, String>,
    ): Pair<String?, String?> {
        val bgDepth = p.depth
        var col: String? = null
        var imgUri: String? = null
        while (true) {
            val ev = p.next()
            if (ev == XmlPullParser.END_DOCUMENT || (ev == XmlPullParser.END_TAG && p.depth == bgDepth)) break
            if (ev != XmlPullParser.START_TAG) continue
            when (p.name) {
                "solidFill", "bgRef" -> col = readColorFromContainer(p, theme) ?: col
                "blip" -> {
                    val rId = relIdAttr(p, "embed") ?: attrAnyNs(p, "embed")
                    val rel = if (!rId.isNullOrEmpty()) slideRels[rId] else null
                    if (rel != null) {
                        val zp = OoxmlHelper.resolveZipPath(slidePath, rel.target)
                        imgUri = OoxmlHelper.getMediaDataUri(zip, zp, mediaCache) ?: imgUri
                    }
                }
            }
        }
        return col to imgUri
    }

    private fun parseGroupShape(
        p: XmlPullParser,
        slidePath: String,
        slideRels: Map<String, OoxmlRel>,
        slideWIn: Double,
        slideHIn: Double,
        zip: ZipFile,
        theme: Map<String, String>,
        layoutBoxes: Map<String, Box>,
        mediaCache: MutableMap<String, String>,
        parentTransform: GroupTransform?,
        slideBg: String?,
        sb: StringBuilder,
    ) {
        val gDepth = p.depth
        var localTransform: GroupTransform? = null
        while (true) {
            val ev = p.next()
            if (ev == XmlPullParser.END_DOCUMENT || (ev == XmlPullParser.END_TAG && p.depth == gDepth)) break
            if (ev != XmlPullParser.START_TAG) continue
            when (p.name) {
                "grpSpPr" -> {
                    val prDepth = p.depth
                    while (true) {
                        val gev = p.next()
                        if (gev == XmlPullParser.END_DOCUMENT || (gev == XmlPullParser.END_TAG && p.depth == prDepth)) break
                        if (gev == XmlPullParser.START_TAG && p.name == "xfrm") {
                            val raw = readGroupTransform(p)
                            localTransform = if (raw != null && parentTransform != null) {
                                val mapped = parentTransform.map(Box(raw.xIn, raw.yIn, raw.wIn, raw.hIn))
                                raw.copy(xIn = mapped.xIn, yIn = mapped.yIn, wIn = mapped.wIn, hIn = mapped.hIn)
                            } else {
                                raw
                            }
                        }
                    }
                }
                "Fallback" -> skipElement(p)
                "sp" -> {
                    val eff = if (parentTransform != null && localTransform != null) parentTransform.compose(localTransform) else (localTransform ?: parentTransform)
                    parseShape(p, slideWIn, slideHIn, theme, layoutBoxes, eff, slideBg, sb)
                }
                "pic" -> {
                    val eff = if (parentTransform != null && localTransform != null) parentTransform.compose(localTransform) else (localTransform ?: parentTransform)
                    parsePic(p, slidePath, slideRels, slideWIn, slideHIn, zip, layoutBoxes, mediaCache, eff, sb)
                }
                "graphicFrame" -> {
                    val eff = if (parentTransform != null && localTransform != null) parentTransform.compose(localTransform) else (localTransform ?: parentTransform)
                    parseTableFrame(p, slideWIn, slideHIn, theme, eff, sb)
                }
                "grpSp" -> {
                    val eff = if (parentTransform != null && localTransform != null) parentTransform.compose(localTransform) else (localTransform ?: parentTransform)
                    parseGroupShape(p, slidePath, slideRels, slideWIn, slideHIn, zip, theme, layoutBoxes, mediaCache, eff, slideBg, sb)
                }
            }
        }
    }

    private fun parseShape(
        p: XmlPullParser,
        slideWIn: Double,
        slideHIn: Double,
        theme: Map<String, String>,
        layoutBoxes: Map<String, Box>,
        groupTransform: GroupTransform?,
        slideBg: String?,
        sb: StringBuilder,
    ) {
        val spDepth = p.depth
        var phType: String? = null
        var phIdx: String? = null
        var box: Box? = null
        var fillCol: String? = null
        var vAnchor: String? = null
        val paragraphsHtml = StringBuilder()

        while (true) {
            val ev = p.next()
            if (ev == XmlPullParser.END_DOCUMENT || (ev == XmlPullParser.END_TAG && p.depth == spDepth)) break
            if (ev != XmlPullParser.START_TAG) continue
            when (p.name) {
                "ph" -> {
                    phType = attrAnyNs(p, "type") ?: phType
                    phIdx = attrAnyNs(p, "idx") ?: phIdx
                }
                "spPr" -> {
                    val prDepth = p.depth
                    while (true) {
                        val sev = p.next()
                        if (sev == XmlPullParser.END_DOCUMENT || (sev == XmlPullParser.END_TAG && p.depth == prDepth)) break
                        if (sev != XmlPullParser.START_TAG) continue
                        when (p.name) {
                            "xfrm" -> box = readBox(p)
                            "solidFill" -> if (p.depth == prDepth + 1) fillCol = readColorFromContainer(p, theme)
                            else -> skipElement(p)
                        }
                    }
                }
                "txBody" -> {
                    val defaultTextHex = if (isDarkHexColor(fillCol ?: slideBg)) "f8fafc" else "0f172a"
                    val anchor = parseTxBody(p, phType, slideWIn, theme, defaultTextHex, paragraphsHtml)
                    if (anchor != null) vAnchor = anchor
                }
            }
        }

        if (paragraphsHtml.isEmpty() && fillCol.isNullOrEmpty()) return
        val inheritedBox = phIdx?.let { layoutBoxes["idx:$it"] } ?: phType?.let { layoutBoxes["type:$it"] }
        val rawBox = box ?: inheritedBox ?: when (phType) {
            "title", "ctrTitle" -> Box(0.5, 0.35, slideWIn - 1.0, slideHIn * 0.18)
            "subTitle" -> Box(0.8, slideHIn * 0.32, slideWIn - 1.6, slideHIn * 0.18)
            "ftr", "dt", "sldNum" -> Box(0.5, slideHIn - 0.55, slideWIn - 1.0, 0.4)
            else -> Box(0.5, slideHIn * 0.24, slideWIn - 1.0, slideHIn * 0.65)
        }
        val b = groupTransform?.map(rawBox) ?: rawBox
        val leftPct = (b.xIn / slideWIn) * 100.0
        val topPct = (b.yIn / slideHIn) * 100.0
        val wPct = (b.wIn / slideWIn).coerceAtLeast(0.02) * 100.0
        val hPct = (b.hIn / slideHIn).coerceAtLeast(0.02) * 100.0

        val spClass = when {
            fillCol.isNullOrEmpty() -> "sp"
            isDarkHexColor(fillCol) -> "sp sp-dark-fill"
            isSaturatedAccentHex(fillCol) -> "sp sp-accent-fill"
            else -> "sp sp-light-fill"
        }
        sb.append("<div class=\"").append(spClass).append("\" style=\"left:").append(fmt(leftPct)).append("%;top:").append(fmt(topPct))
            .append("%;width:").append(fmt(wPct)).append("%;height:").append(fmt(hPct)).append("%;")
        val effAnchor = vAnchor ?: if (phType == "title" || phType == "ctrTitle") "ctr" else "t"
        when (effAnchor) {
            "ctr" -> sb.append("justify-content:center;")
            "b" -> sb.append("justify-content:flex-end;")
        }
        if (!fillCol.isNullOrEmpty()) sb.append("background:#").append(fillCol).append(";border-radius:4px;")
        if (abs(b.rotDeg) > 0.5) sb.append("transform:rotate(").append(fmt(b.rotDeg)).append("deg);")
        sb.append("\">").append(paragraphsHtml).append("</div>")
    }

    private fun parseTxBody(
        p: XmlPullParser,
        phType: String?,
        slideWIn: Double,
        theme: Map<String, String>,
        defaultTextHex: String,
        out: StringBuilder,
    ): String? {
        val tbDepth = p.depth
        val defaultPt = when (phType) {
            "ctrTitle" -> 36.0
            "title" -> 28.0
            "subTitle" -> 20.0
            "ftr", "dt", "sldNum" -> 11.0
            else -> 18.0
        }
        val defaultCqw = ((defaultPt / (slideWIn * 72.0)) * 100.0).coerceIn(1.1, 8.5)
        var bodyAnchor: String? = null
        var autoNumIdx = 0
        while (true) {
            val ev = p.next()
            if (ev == XmlPullParser.END_DOCUMENT || (ev == XmlPullParser.END_TAG && p.depth == tbDepth)) break
            if (ev != XmlPullParser.START_TAG) continue
            if (p.name == "bodyPr") {
                bodyAnchor = attrAnyNs(p, "anchor") ?: bodyAnchor
                continue
            }
            if (p.name != "p") continue

            val pDepth = p.depth
            var align = if (phType == "ctrTitle" || phType == "subTitle") "center" else "left"
            var noBullet = phType == "title" || phType == "ctrTitle" || phType == "subTitle"
            var buChar: String? = null
            var hasAutoNum = false
            val runs = StringBuilder()

            while (true) {
                val pev = p.next()
                if (pev == XmlPullParser.END_DOCUMENT || (pev == XmlPullParser.END_TAG && p.depth == pDepth)) break
                if (pev != XmlPullParser.START_TAG) continue
                when (p.name) {
                    "pPr" -> {
                        align = OoxmlHelper.mapAlignment(attrAnyNs(p, "algn")) ?: align
                        val prDepth = p.depth
                        while (true) {
                            val bev = p.next()
                            if (bev == XmlPullParser.END_DOCUMENT || (bev == XmlPullParser.END_TAG && p.depth == prDepth)) break
                            if (bev != XmlPullParser.START_TAG) continue
                            when (p.name) {
                                "buNone" -> noBullet = true
                                "buChar" -> {
                                    noBullet = false
                                    buChar = attrAnyNs(p, "char")
                                }
                                "buAutoNum" -> {
                                    noBullet = false
                                    hasAutoNum = true
                                    attrAnyNs(p, "startAt")?.toIntOrNull()?.let { start ->
                                        if (autoNumIdx == 0) autoNumIdx = start - 1
                                    }
                                }
                            }
                        }
                    }
                    "r", "fld" -> {
                        val rDepth = p.depth
                        var sz = defaultPt
                        var bold = phType == "title" || phType == "ctrTitle"
                        var italic = false
                        var underline = false
                        var strike = false
                        var col: String? = null
                        var txt = ""
                        while (true) {
                            val rev = p.next()
                            if (rev == XmlPullParser.END_DOCUMENT || (rev == XmlPullParser.END_TAG && p.depth == rDepth)) break
                            if (rev != XmlPullParser.START_TAG) continue
                            when (p.name) {
                                "rPr" -> {
                                    attrAnyNs(p, "sz")?.toDoubleOrNull()?.let { rawSz ->
                                        sz = rawSz / 100.0
                                    }
                                    when (attrAnyNs(p, "b")) {
                                        "1", "true" -> bold = true
                                        "0", "false" -> bold = false
                                    }
                                    when (attrAnyNs(p, "i")) {
                                        "1", "true" -> italic = true
                                        "0", "false" -> italic = false
                                    }
                                    attrAnyNs(p, "u")?.let { uVal ->
                                        underline = uVal != "none"
                                    }
                                    attrAnyNs(p, "strike")?.let { sVal ->
                                        strike = sVal != "noStrike"
                                    }
                                    val rprDepth = p.depth
                                    while (true) {
                                        val cev = p.next()
                                        if (cev == XmlPullParser.END_DOCUMENT || (cev == XmlPullParser.END_TAG && p.depth == rprDepth)) break
                                        if (cev == XmlPullParser.START_TAG && p.depth == rprDepth + 1 && p.name == "solidFill") {
                                            col = readColorFromContainer(p, theme) ?: col
                                        }
                                    }
                                }
                                "t" -> txt += safeNextText(p)
                            }
                        }
                        if (txt.isNotEmpty()) {
                            val effCol = col ?: defaultTextHex
                            val isAccent = isSaturatedAccentHex(effCol)
                            val runClass = when {
                                isAccent -> " class=\"c-accent\""
                                isDarkHexColor(effCol) -> " class=\"t-dark\""
                                else -> ""
                            }
                            val darkVar = if (isAccent) "--dc:#${brightenAccentForDark(effCol)};" else ""
                            val cqw = ((sz.coerceAtLeast(8.0) / (slideWIn * 72.0)) * 100.0).coerceIn(1.15, 11.0)
                            runs.append("<span").append(runClass).append(" style=\"font-size:").append(fmt(cqw)).append("cqw;line-height:1.18;color:#")
                                .append(effCol).append(';').append(darkVar)
                            if (bold) runs.append("font-weight:700;")
                            if (italic) runs.append("font-style:italic;")
                            if (underline && strike) runs.append("text-decoration:underline line-through;")
                            else if (underline) runs.append("text-decoration:underline;")
                            else if (strike) runs.append("text-decoration:line-through;")
                            runs.append("\">").append(htmlEscape(txt)).append("</span>")
                        }
                    }
                    "br" -> runs.append("<br/>")
                    "tab" -> runs.append("&emsp;")
                }
            }
            if (!hasAutoNum) autoNumIdx = 0
            if (runs.isNotEmpty()) {
                val safeBu = buChar
                val prefix = when {
                    noBullet -> ""
                    hasAutoNum -> "${++autoNumIdx}. "
                    !safeBu.isNullOrEmpty() -> "${htmlEscape(safeBu)} "
                    else -> ""
                }
                val pClass = if (isDarkHexColor(defaultTextHex)) "sp-p t-dark" else "sp-p"
                out.append("<div class=\"").append(pClass).append("\" style=\"text-align:").append(align)
                    .append(";color:#").append(defaultTextHex)
                    .append(";font-size:").append(fmt(defaultCqw)).append("cqw;\">")
                    .append(prefix).append(runs).append("</div>")
            }
        }
        return bodyAnchor
    }

    private fun parsePic(
        p: XmlPullParser,
        slidePath: String,
        rels: Map<String, OoxmlRel>,
        slideWIn: Double,
        slideHIn: Double,
        zip: ZipFile,
        layoutBoxes: Map<String, Box>,
        mediaCache: MutableMap<String, String>,
        groupTransform: GroupTransform?,
        sb: StringBuilder,
    ) {
        val picDepth = p.depth
        var rId: String? = null
        var phType: String? = null
        var phIdx: String? = null
        var box: Box? = null
        while (true) {
            val ev = p.next()
            if (ev == XmlPullParser.END_DOCUMENT || (ev == XmlPullParser.END_TAG && p.depth == picDepth)) break
            if (ev != XmlPullParser.START_TAG) continue
            when (p.name) {
                "ph" -> {
                    phType = attrAnyNs(p, "type") ?: phType
                    phIdx = attrAnyNs(p, "idx") ?: phIdx
                }
                "blip" -> rId = relIdAttr(p, "embed") ?: attrAnyNs(p, "embed") ?: rId
                "xfrm" -> box = readBox(p)
            }
        }
        val inheritedBox = phIdx?.let { layoutBoxes["idx:$it"] } ?: phType?.let { layoutBoxes["type:$it"] }
        val rawBox = box ?: inheritedBox ?: return
        val b = groupTransform?.map(rawBox) ?: rawBox
        val rel = rels[rId] ?: return
        val zp = OoxmlHelper.resolveZipPath(slidePath, rel.target)
        val uri = OoxmlHelper.getMediaDataUri(zip, zp, mediaCache) ?: return
        val leftPct = (b.xIn / slideWIn) * 100.0
        val topPct = (b.yIn / slideHIn) * 100.0
        val wPct = (b.wIn / slideWIn).coerceAtLeast(0.01) * 100.0
        val hPct = (b.hIn / slideHIn).coerceAtLeast(0.01) * 100.0
        sb.append("<img loading=\"lazy\" decoding=\"async\" src=\"").append(uri).append("\" style=\"position:absolute;left:")
            .append(fmt(leftPct)).append("%;top:").append(fmt(topPct)).append("%;width:")
            .append(fmt(wPct)).append("%;height:").append(fmt(hPct)).append("%;object-fit:").append(if (box != null) "fill;" else "contain;")
        if (abs(b.rotDeg) > 0.5) sb.append("transform:rotate(").append(fmt(b.rotDeg)).append("deg);")
        sb.append("\"/>")
    }

    private fun parseTableFrame(
        p: XmlPullParser,
        slideWIn: Double,
        slideHIn: Double,
        theme: Map<String, String>,
        groupTransform: GroupTransform?,
        sb: StringBuilder,
    ) {
        val gfDepth = p.depth
        var box: Box? = null
        val rows = ArrayList<List<String>>()
        while (true) {
            val ev = p.next()
            if (ev == XmlPullParser.END_DOCUMENT || (ev == XmlPullParser.END_TAG && p.depth == gfDepth)) break
            if (ev != XmlPullParser.START_TAG) continue
            when (p.name) {
                "xfrm" -> if (box == null) box = readBox(p)
                "tr" -> {
                    val trDepth = p.depth
                    val cells = ArrayList<String>()
                    while (true) {
                        val tev = p.next()
                        if (tev == XmlPullParser.END_DOCUMENT || (tev == XmlPullParser.END_TAG && p.depth == trDepth)) break
                        if (tev == XmlPullParser.START_TAG && p.name == "tc") {
                            val cellBuf = StringBuilder()
                            val tcDepth = p.depth
                            while (true) {
                                val cev = p.next()
                                if (cev == XmlPullParser.END_DOCUMENT || (cev == XmlPullParser.END_TAG && p.depth == tcDepth)) break
                                if (cev == XmlPullParser.START_TAG && p.name == "txBody") {
                                    parseTxBody(p, null, slideWIn, theme, "0f172a", cellBuf)
                                }
                            }
                            cells.add(cellBuf.toString())
                        }
                    }
                    rows.add(cells)
                }
            }
        }
        val rawBox = box ?: return
        val b = groupTransform?.map(rawBox) ?: rawBox
        if (rows.isEmpty()) return
        val leftPct = (b.xIn / slideWIn) * 100.0
        val topPct = (b.yIn / slideHIn) * 100.0
        val wPct = (b.wIn / slideWIn) * 100.0
        val hPct = (b.hIn / slideHIn) * 100.0
        sb.append("<div style=\"position:absolute;left:").append(fmt(leftPct)).append("%;top:")
            .append(fmt(topPct)).append("%;width:").append(fmt(wPct)).append("%;height:")
            .append(fmt(hPct)).append("%;overflow:hidden;\"><table class=\"ppt-table\">")
        for ((idx, row) in rows.withIndex()) {
            sb.append("<tr>")
            val bg = if (idx == 0) " style=\"background:#e2e8f0;font-weight:700;\"" else ""
            for (c in row) sb.append("<td").append(bg).append('>').append(c).append("</td>")
            sb.append("</tr>")
        }
        sb.append("</table></div>")
    }

    private fun readBox(p: XmlPullParser): Box? {
        val xDepth = p.depth
        var x = 0.0
        var y = 0.0
        var w = 0.0
        var h = 0.0
        val rot = (attrAnyNs(p, "rot")?.toDoubleOrNull() ?: 0.0) / 60000.0
        while (true) {
            val ev = p.next()
            if (ev == XmlPullParser.END_DOCUMENT || (ev == XmlPullParser.END_TAG && p.depth == xDepth)) break
            if (ev != XmlPullParser.START_TAG) continue
            when (p.name) {
                "off" -> {
                    x = (attrAnyNs(p, "x")?.toDoubleOrNull() ?: 0.0) / EMU_PER_INCH
                    y = (attrAnyNs(p, "y")?.toDoubleOrNull() ?: 0.0) / EMU_PER_INCH
                }
                "ext" -> {
                    w = (attrAnyNs(p, "cx")?.toDoubleOrNull() ?: 0.0) / EMU_PER_INCH
                    h = (attrAnyNs(p, "cy")?.toDoubleOrNull() ?: 0.0) / EMU_PER_INCH
                }
            }
        }
        return if (w > 0.01 && h > 0.01) Box(x, y, w, h, rot) else null
    }

    private fun readGroupTransform(p: XmlPullParser): GroupTransform? {
        val xDepth = p.depth
        var x = 0.0; var y = 0.0; var w = 0.0; var h = 0.0
        var cx = 0.0; var cy = 0.0; var cw = 0.0; var ch = 0.0
        while (true) {
            val ev = p.next()
            if (ev == XmlPullParser.END_DOCUMENT || (ev == XmlPullParser.END_TAG && p.depth == xDepth)) break
            if (ev != XmlPullParser.START_TAG) continue
            when (p.name) {
                "off" -> {
                    x = (attrAnyNs(p, "x")?.toDoubleOrNull() ?: 0.0) / EMU_PER_INCH
                    y = (attrAnyNs(p, "y")?.toDoubleOrNull() ?: 0.0) / EMU_PER_INCH
                }
                "ext" -> {
                    w = (attrAnyNs(p, "cx")?.toDoubleOrNull() ?: 0.0) / EMU_PER_INCH
                    h = (attrAnyNs(p, "cy")?.toDoubleOrNull() ?: 0.0) / EMU_PER_INCH
                }
                "chOff" -> {
                    cx = (attrAnyNs(p, "x")?.toDoubleOrNull() ?: 0.0) / EMU_PER_INCH
                    cy = (attrAnyNs(p, "y")?.toDoubleOrNull() ?: 0.0) / EMU_PER_INCH
                }
                "chExt" -> {
                    cw = (attrAnyNs(p, "cx")?.toDoubleOrNull() ?: 0.0) / EMU_PER_INCH
                    ch = (attrAnyNs(p, "cy")?.toDoubleOrNull() ?: 0.0) / EMU_PER_INCH
                }
            }
        }
        return if (w > 0.01 && h > 0.01) GroupTransform(x, y, w, h, cx, cy, cw, ch) else null
    }

    private fun loadThemeColors(zip: ZipFile, presRels: Map<String, OoxmlRel>): Map<String, String> {
        val colors = HashMap<String, String>().apply {
            put("dk1", "000000"); put("lt1", "FFFFFF"); put("dk2", "1F2937"); put("lt2", "F1F5F9")
            put("accent1", "2563EB"); put("accent2", "EA580C"); put("accent3", "64748B")
            put("tx1", "000000"); put("bg1", "FFFFFF")
        }
        val rel = presRels.values.firstOrNull { it.type.contains("theme", ignoreCase = true) } ?: return colors
        val path = OoxmlHelper.resolveZipPath("ppt/presentation.xml", rel.target)
        val entry = OoxmlHelper.findZipEntry(zip, path) ?: return colors
        zip.getInputStream(entry).use { stream ->
            val p = OoxmlHelper.newParser(stream)
            var ev = p.eventType
            while (ev != XmlPullParser.END_DOCUMENT) {
                if (ev == XmlPullParser.START_TAG && p.name == "clrScheme") {
                    val csDepth = p.depth
                    while (true) {
                        val cev = p.next()
                        if (cev == XmlPullParser.END_DOCUMENT || (cev == XmlPullParser.END_TAG && p.depth == csDepth)) break
                        if (cev == XmlPullParser.START_TAG && p.depth == csDepth + 1) {
                            val key = p.name
                            val col = readColorFromContainer(p, colors)
                            if (col != null) colors[key] = col
                        }
                    }
                    break
                }
                ev = p.next()
            }
        }
        colors["tx1"] = colors["dk1"] ?: "000000"
        colors["bg1"] = colors["lt1"] ?: "FFFFFF"
        return colors
    }

    private fun readColorFromContainer(p: XmlPullParser, theme: Map<String, String>): String? {
        val depth = p.depth
        var hex: String? = null
        while (true) {
            val ev = p.next()
            if (ev == XmlPullParser.END_DOCUMENT || (ev == XmlPullParser.END_TAG && p.depth == depth)) break
            if (ev != XmlPullParser.START_TAG) continue
            when (p.name) {
                "srgbClr" -> hex = attrAnyNs(p, "val")
                "sysClr" -> hex = attrAnyNs(p, "lastClr")
                "schemeClr" -> hex = theme[attrAnyNs(p, "val")]
            }
        }
        return OoxmlHelper.normalizeHex(hex)
    }
}
