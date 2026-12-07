package com.rhreader.app.converter

import com.rhreader.app.converter.OoxmlHelper.attrAnyNs
import com.rhreader.app.converter.OoxmlHelper.brightenAccentForDark
import com.rhreader.app.converter.OoxmlHelper.fmt
import com.rhreader.app.converter.OoxmlHelper.htmlEscape
import com.rhreader.app.converter.OoxmlHelper.isDarkHexColor
import com.rhreader.app.converter.OoxmlHelper.isSaturatedAccentHex
import com.rhreader.app.converter.OoxmlHelper.relIdAttr
import com.rhreader.app.converter.OoxmlHelper.safeNextText
import com.rhreader.app.converter.OoxmlHelper.skipElement
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Pure-Kotlin OOXML .pptx slide deck -> pixel-proportional HTML slide cards converter.
 * Supports:
 * - Full OOXML text style cascade (presentation defaultTextStyle -> slideMaster txStyles & clrMap
 *   -> slideLayout placeholder lstStyle -> shape lstStyle -> pPr defRPr -> rPr)
 * - PowerPoint auto-fit (<a:normAutofit fontScale="..." lnSpcReduction="..."/>) & bodyPr insets
 * - Safe vertical centering (never clips top of text), cqw + vw proportional font scaling
 * - Superscript/subscript (baseline), bullets/numbering/indentation, tables with cell fills,
 *   equations (<m:oMath>/<m:t>), <p:style> theme fillRef/fontRef, and properly composed nested groups.
 */
object PptxToHtml {
    private const val MAX_GROUP_DEPTH = 24
    private const val MAX_SLIDES = 300
    private const val EMU_PER_INCH = 914400.0

    private fun finiteDouble(raw: String?): Double? = raw?.toDoubleOrNull()?.takeIf { it.isFinite() }

    private data class LevelStyle(
        val fontSizePt: Double? = null,
        val bold: Boolean? = null,
        val italic: Boolean? = null,
        val colorHex: String? = null,
        val align: String? = null,
        val marLIn: Double? = null,
        val indentIn: Double? = null,
        val buChar: String? = null,
        val buNone: Boolean? = null,
        val buAutoNum: Boolean? = null,
    ) {
        fun mergeOver(base: LevelStyle?): LevelStyle {
            if (base == null) return this
            val effBuNone = buNone ?: if (buChar != null || buAutoNum == true) false else base.buNone
            return LevelStyle(
                fontSizePt = fontSizePt ?: base.fontSizePt,
                bold = bold ?: base.bold,
                italic = italic ?: base.italic,
                colorHex = colorHex ?: base.colorHex,
                align = align ?: base.align,
                marLIn = marLIn ?: base.marLIn,
                indentIn = indentIn ?: base.indentIn,
                buChar = if (buNone == true) null else (buChar ?: base.buChar),
                buNone = effBuNone,
                buAutoNum = if (buNone == true) false else (buAutoNum ?: base.buAutoNum),
            )
        }
    }

    private data class TxStyles(
        val title: Map<Int, LevelStyle> = emptyMap(),
        val body: Map<Int, LevelStyle> = emptyMap(),
        val other: Map<Int, LevelStyle> = emptyMap(),
    )

    private data class PlaceholderInfo(
        val box: Box? = null,
        val listStyles: Map<Int, LevelStyle> = emptyMap(),
        val anchor: String? = null,
    )

    private data class LayoutInfo(
        val placeholders: Map<String, PlaceholderInfo> = emptyMap(),
        val bgHex: String? = null,
        val bgImgUri: String? = null,
        val txStyles: TxStyles = TxStyles(),
        val clrMap: Map<String, String> = emptyMap(),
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

    private data class BodyProps(
        val anchor: String? = null,
        val lInsIn: Double? = null,
        val rInsIn: Double? = null,
        val tInsIn: Double? = null,
        val bInsIn: Double? = null,
        val fontScale: Double = 1.0,
        val lnSpcReduction: Double = 0.0,
        val noWrap: Boolean = false,
    )

    fun convertToHtml(file: File, darkMode: Boolean): String = compile(file).render(darkMode)

    fun compile(file: File): CompiledHtml {
        ZipFile(file).use { zip ->
            val zipIndex = OoxmlHelper.buildZipIndex(zip)
            val presPath = if (OoxmlHelper.findZipEntry(zip, "ppt/presentation.xml", zipIndex) != null) {
                "ppt/presentation.xml"
            } else {
                val rawTarget = OoxmlHelper.loadRels(zip, "_rels/.rels", zipIndex).values
                    .firstOrNull { it.type.contains("officeDocument", ignoreCase = true) }
                    ?.target
                if (!rawTarget.isNullOrBlank()) OoxmlHelper.resolveZipPath("", rawTarget) else "ppt/presentation.xml"
            }
            val presEntry = OoxmlHelper.findZipEntry(zip, presPath, zipIndex)
                ?: throw IllegalArgumentException("Invalid .pptx file: missing ppt/presentation.xml")
            val presRels = OoxmlHelper.loadPartRels(zip, presPath, zipIndex)

            val baseThemeColors = loadThemeColors(zip, presPath, presRels, zipIndex)
            var slideWIn = 13.333
            var slideHIn = 7.5
            val slideRelIds = ArrayList<String>()
            var presDefaultStyles: Map<Int, LevelStyle> = emptyMap()

            zip.getInputStream(presEntry).use { stream ->
                val p = OoxmlHelper.newParser(stream)
                var ev = p.eventType
                while (ev != XmlPullParser.END_DOCUMENT) {
                    if (ev == XmlPullParser.START_TAG) {
                        when (p.name) {
                            "sldSz" -> {
                                slideWIn = ((finiteDouble(attrAnyNs(p, "cx")) ?: 12192000.0) / EMU_PER_INCH)
                                    .coerceAtLeast(1.0)
                                slideHIn = ((finiteDouble(attrAnyNs(p, "cy")) ?: 6858000.0) / EMU_PER_INCH)
                                    .coerceAtLeast(1.0)
                            }
                            "sldId" -> relIdAttr(p, "id")?.let {
                                if (slideRelIds.size < MAX_SLIDES) slideRelIds.add(it)
                            }
                            "defaultTextStyle" -> presDefaultStyles = parseListStyle(p, baseThemeColors)
                        }
                    }
                    ev = p.next()
                }
            }

            val mediaStore = OoxmlMediaStore()
            val layoutCache = HashMap<String, LayoutInfo>()
            val masterInfoCache = HashMap<String, LayoutInfo>()
            val slideFragments = ArrayList<String>(slideRelIds.size)
            val bodySb = StringBuilder(16384)

            val aspectPct = ((slideHIn / slideWIn) * 100.0).coerceIn(25.0, 200.0)
            val aspectRatio = (slideWIn / slideHIn).coerceIn(0.5, 4.0)
            var slideNum = 0
            for (rId in slideRelIds) {
                val rel = presRels[rId] ?: continue
                val slidePath = OoxmlHelper.resolveZipPath(presPath, rel.target)
                val slideEntry = OoxmlHelper.findZipEntry(zip, slidePath, zipIndex) ?: continue
                slideNum++
                val slideRels = OoxmlHelper.loadPartRels(zip, slidePath, zipIndex)
                val layoutInfo = loadLayoutInfo(
                    zip = zip,
                    zipIndex = zipIndex,
                    slidePath = slidePath,
                    slideRels = slideRels,
                    baseTheme = baseThemeColors,
                    mediaStore = mediaStore,
                    cache = layoutCache,
                    masterInfoCache = masterInfoCache,
                )
                val slideTheme = applyColorMap(baseThemeColors, layoutInfo.clrMap)
                val innerSb = StringBuilder(2048)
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
                        zipIndex = zipIndex,
                        theme = slideTheme,
                        layoutInfo = layoutInfo,
                        presDefaultStyles = presDefaultStyles,
                        mediaStore = mediaStore,
                        sb = innerSb,
                    )
                    if (bgInfo.first != null) bgHex = bgInfo.first
                    if (bgInfo.second != null) bgImgUri = bgInfo.second
                }

                val isDarkSlide = bgImgUri != null || isDarkHexColor(bgHex)
                val slideClass = if (isDarkSlide) "slide slide-dark" else "slide slide-light"
                val slideSb = StringBuilder(innerSb.length + 256)
                slideSb.append("<div class=\"slide-wrap\" id=\"slide-").append(slideNum - 1)
                    .append("\"><div class=\"slide-num\">Slide ").append(slideNum)
                    .append(" / ").append(slideRelIds.size.coerceAtLeast(slideNum)).append("</div>")
                slideSb.append("<section class=\"").append(slideClass).append("\" style=\"--ar:").append(fmt(aspectRatio))
                    .append(";padding-top:").append(fmt(aspectPct)).append("%;")
                if (!bgHex.isNullOrEmpty()) {
                    slideSb.append("background:#").append(bgHex).append(';')
                }
                slideSb.append("\"><div class=\"slide-inner\">")
                bgImgUri?.let { uri ->
                    slideSb.append("<img loading=\"lazy\" src=\"").append(uri)
                        .append("\" style=\"position:absolute;inset:0;width:100%;height:100%;object-fit:cover;\"/>")
                }
                slideSb.append(innerSb)
                slideSb.append("</div></section></div>")
                val slideHtml = slideSb.toString()
                slideFragments.add(slideHtml)
                bodySb.append(slideHtml)
            }

            if (slideNum == 0) {
                bodySb.append("<p style=\"padding:16px;\">No readable slides found in this presentation.</p>")
            }

            val css = "* { box-sizing: border-box; } html, body { margin: 0; padding: 10px 10px 64px 10px; background: #e2e8f0; font-family: -apple-system, Roboto, \"Segoe UI\", sans-serif; -webkit-text-size-adjust: none; text-size-adjust: none; } .slide-wrap { margin-bottom: 14px; } .slide-num { display: inline-block; font-size: 11px; color: #475569; background: rgba(15,23,42,0.06); padding: 2px 8px; border-radius: 10px; margin: 0 0 6px 2px; font-weight: 600; } .slide { position: relative; width: 100%; container-type: inline-size; background: #ffffff; border-radius: 8px; box-shadow: 0 2px 8px rgba(0,0,0,0.10); overflow: hidden; } .slide-inner { position: absolute; inset: 0; } .sp { position: absolute; display: flex; flex-direction: column; overflow: visible; } .sp-content { width: 100%; } .sp-ctr > .sp-content { margin-top: auto; margin-bottom: auto; } .sp-bot > .sp-content { margin-top: auto; } .sp-p { margin: 0 0 0.25cqw 0; line-height: 1.16; white-space: pre-wrap; overflow-wrap: break-word; word-break: break-word; } .sp-p:last-child { margin-bottom: 0; } .sp-blank { min-height: 0.7em; line-height: 0.7; } .sp-sup { vertical-align: super; line-height: 0; } .sp-sub { vertical-align: sub; line-height: 0; } .ppt-table { width: 100%; height: 100%; border-collapse: collapse; table-layout: fixed; } .ppt-table td { border: 1px solid #cbd5e1; padding: 0.35cqw 0.55cqw; vertical-align: middle; overflow-wrap: break-word; } .ppt-table td.tc-dark, .ppt-table td.tc-dark .sp-p, .ppt-table td.tc-dark .t-dark, .ppt-table td.tc-dark span:not(.c-accent) { color: #f8fafc !important; }"

            return CompiledHtml(
                title = file.nameWithoutExtension,
                css = css,
                bodyHtml = bodySb.toString(),
                isSlideDeck = true,
                slides = slideFragments,
                mediaAssets = mediaStore.snapshotAssets(),
            )
        }
    }

    private fun parseSlideContent(
        p: XmlPullParser,
        slidePath: String,
        slideRels: Map<String, OoxmlRel>,
        slideWIn: Double,
        slideHIn: Double,
        zip: ZipFile,
        zipIndex: Map<String, ZipEntry>,
        theme: Map<String, String>,
        layoutInfo: LayoutInfo,
        presDefaultStyles: Map<Int, LevelStyle>,
        mediaStore: OoxmlMediaStore,
        sb: StringBuilder,
    ): Pair<String?, String?> {
        var slideBg: String? = layoutInfo.bgHex
        var slideBgImg: String? = null
        var effTheme = theme
        var ev = p.eventType
        while (ev != XmlPullParser.END_DOCUMENT) {
            if (ev == XmlPullParser.START_TAG) {
                when (p.name) {
                    "Fallback" -> skipElement(p)
                    "overrideClrMapping" -> {
                        val ovr = readClrMapAttrs(p)
                        if (ovr.isNotEmpty()) effTheme = applyColorMap(theme, ovr)
                    }
                    "bg" -> {
                        val (col, img) = parseBackground(p, slidePath, slideRels, zip, zipIndex, effTheme, mediaStore)
                        if (col != null) slideBg = col
                        if (img != null) slideBgImg = img
                    }
                    "sp" -> parseShape(p, slidePath, slideRels, slideWIn, slideHIn, zip, zipIndex, effTheme, layoutInfo, presDefaultStyles, mediaStore, null, slideBg, sb)
                    "pic" -> parsePic(p, slidePath, slideRels, slideWIn, slideHIn, zip, zipIndex, layoutInfo.placeholders, mediaStore, null, sb)
                    "graphicFrame" -> parseTableFrame(p, slideWIn, slideHIn, effTheme, layoutInfo.txStyles.other, presDefaultStyles, null, sb)
                    "grpSp" -> parseGroupShape(p, slidePath, slideRels, slideWIn, slideHIn, zip, zipIndex, effTheme, layoutInfo, presDefaultStyles, mediaStore, null, slideBg, sb)
                }
            }
            ev = p.next()
        }
        return slideBg to slideBgImg
    }

    private fun loadLayoutInfo(
        zip: ZipFile,
        zipIndex: Map<String, ZipEntry>,
        slidePath: String,
        slideRels: Map<String, OoxmlRel>,
        baseTheme: Map<String, String>,
        mediaStore: OoxmlMediaStore,
        cache: MutableMap<String, LayoutInfo>,
        masterInfoCache: MutableMap<String, LayoutInfo>,
    ): LayoutInfo {
        val layoutRel = slideRels.values.firstOrNull { it.type.contains("slideLayout", ignoreCase = true) }
            ?: return LayoutInfo()
        val layoutPath = OoxmlHelper.resolveZipPath(slidePath, layoutRel.target)
        cache[layoutPath]?.let { return it }
        val entry = OoxmlHelper.findZipEntry(zip, layoutPath, zipIndex) ?: return LayoutInfo().also { cache[layoutPath] = it }
        val layoutRels = OoxmlHelper.loadPartRels(zip, layoutPath, zipIndex)
        val masterInfo = loadMasterInfo(zip, zipIndex, layoutPath, layoutRels, baseTheme, mediaStore, masterInfoCache)
        val effTheme = applyColorMap(baseTheme, masterInfo.clrMap)

        val map = HashMap<String, PlaceholderInfo>()
        var bgHex: String? = null
        var bgImg: String? = null
        var layoutClrMap: Map<String, String> = masterInfo.clrMap
        zip.getInputStream(entry).use { stream ->
            val p = OoxmlHelper.newParser(stream)
            var ev = p.eventType
            while (ev != XmlPullParser.END_DOCUMENT) {
                if (ev == XmlPullParser.START_TAG) {
                    when (p.name) {
                        "overrideClrMapping" -> {
                            val ovr = readClrMapAttrs(p)
                            if (ovr.isNotEmpty()) layoutClrMap = layoutClrMap + ovr
                        }
                        "bg" -> {
                            val (col, img) = parseBackground(p, layoutPath, layoutRels, zip, zipIndex, effTheme, mediaStore)
                            if (col != null) bgHex = col
                            if (img != null) bgImg = img
                        }
                        "sp" -> parsePlaceholderTemplate(p, effTheme, map)
                    }
                }
                ev = p.next()
            }
        }

        // Merge master placeholder info underneath layout placeholder info
        for ((k, masterPh) in masterInfo.placeholders) {
            val existing = map[k]
            if (existing == null) {
                map[k] = masterPh
            } else {
                map[k] = PlaceholderInfo(
                    box = existing.box ?: masterPh.box,
                    listStyles = mergeLevelMaps(masterPh.listStyles, existing.listStyles),
                    anchor = existing.anchor ?: masterPh.anchor,
                )
            }
        }
        if (bgHex == null && bgImg == null) {
            bgHex = masterInfo.bgHex
            bgImg = masterInfo.bgImgUri
        }
        return LayoutInfo(map, bgHex, bgImg, masterInfo.txStyles, layoutClrMap).also { cache[layoutPath] = it }
    }

    private fun loadMasterInfo(
        zip: ZipFile,
        zipIndex: Map<String, ZipEntry>,
        layoutPath: String,
        layoutRels: Map<String, OoxmlRel>,
        baseTheme: Map<String, String>,
        mediaStore: OoxmlMediaStore,
        cache: MutableMap<String, LayoutInfo>,
    ): LayoutInfo {
        val masterRel = layoutRels.values.firstOrNull { it.type.contains("slideMaster", ignoreCase = true) }
            ?: return LayoutInfo()
        val masterPath = OoxmlHelper.resolveZipPath(layoutPath, masterRel.target)
        cache[masterPath]?.let { return it }
        val entry = OoxmlHelper.findZipEntry(zip, masterPath, zipIndex) ?: return LayoutInfo().also { cache[masterPath] = it }
        val masterRels = OoxmlHelper.loadPartRels(zip, masterPath, zipIndex)
        val map = HashMap<String, PlaceholderInfo>()
        var bgHex: String? = null
        var bgImg: String? = null
        var clrMap: Map<String, String> = emptyMap()
        var titleStyle: Map<Int, LevelStyle> = emptyMap()
        var bodyStyle: Map<Int, LevelStyle> = emptyMap()
        var otherStyle: Map<Int, LevelStyle> = emptyMap()

        // First quick pass for clrMap so master colors resolve accurately
        zip.getInputStream(entry).use { stream ->
            val p = OoxmlHelper.newParser(stream)
            var ev = p.eventType
            while (ev != XmlPullParser.END_DOCUMENT) {
                if (ev == XmlPullParser.START_TAG && p.name == "clrMap") {
                    clrMap = readClrMapAttrs(p)
                    break
                }
                ev = p.next()
            }
        }
        val effTheme = applyColorMap(baseTheme, clrMap)

        zip.getInputStream(entry).use { stream ->
            val p = OoxmlHelper.newParser(stream)
            var ev = p.eventType
            while (ev != XmlPullParser.END_DOCUMENT) {
                if (ev == XmlPullParser.START_TAG) {
                    when (p.name) {
                        "bg" -> {
                            val (col, img) = parseBackground(p, masterPath, masterRels, zip, zipIndex, effTheme, mediaStore)
                            if (col != null) bgHex = col
                            if (img != null) bgImg = img
                        }
                        "sp" -> parsePlaceholderTemplate(p, effTheme, map)
                        "titleStyle" -> titleStyle = parseListStyle(p, effTheme)
                        "bodyStyle" -> bodyStyle = parseListStyle(p, effTheme)
                        "otherStyle" -> otherStyle = parseListStyle(p, effTheme)
                    }
                }
                ev = p.next()
            }
        }
        return LayoutInfo(
            placeholders = map,
            bgHex = bgHex,
            bgImgUri = bgImg,
            txStyles = TxStyles(titleStyle, bodyStyle, otherStyle),
            clrMap = clrMap,
        ).also { cache[masterPath] = it }
    }

    private fun parsePlaceholderTemplate(
        p: XmlPullParser,
        theme: Map<String, String>,
        out: MutableMap<String, PlaceholderInfo>,
    ) {
        val spDepth = p.depth
        var hasPh = false
        var phType: String? = null
        var phIdx: String? = null
        var box: Box? = null
        var lstStyles: Map<Int, LevelStyle> = emptyMap()
        var anchor: String? = null
        while (true) {
            val sev = p.next()
            if (sev == XmlPullParser.END_DOCUMENT || (sev == XmlPullParser.END_TAG && p.depth == spDepth)) break
            if (sev != XmlPullParser.START_TAG) continue
            when (p.name) {
                "ph" -> {
                    hasPh = true
                    phType = attrAnyNs(p, "type") ?: phType
                    phIdx = attrAnyNs(p, "idx") ?: phIdx
                }
                "xfrm" -> if (box == null) box = readBox(p)
                "bodyPr" -> anchor = attrAnyNs(p, "anchor") ?: anchor
                "lstStyle" -> lstStyles = parseListStyle(p, theme)
            }
        }
        if (!hasPh) return
        val effectiveType = phType ?: "body"
        val info = PlaceholderInfo(box, lstStyles, anchor)
        if (!phIdx.isNullOrEmpty()) out["idx:$phIdx"] = info
        out.putIfAbsent("type:$effectiveType", info)
        if (effectiveType == "obj") out.putIfAbsent("type:body", info)
        if (effectiveType == "body") out.putIfAbsent("type:obj", info)
    }

    private fun parseListStyle(p: XmlPullParser, theme: Map<String, String>): Map<Int, LevelStyle> {
        val lsDepth = p.depth
        val map = HashMap<Int, LevelStyle>()
        while (true) {
            val ev = p.next()
            if (ev == XmlPullParser.END_DOCUMENT || (ev == XmlPullParser.END_TAG && p.depth == lsDepth)) break
            if (ev != XmlPullParser.START_TAG) continue
            val name = p.name
            val lvl = when {
                name == "defPPr" -> -1
                name.startsWith("lvl") && name.endsWith("pPr") && name.length == 7 -> {
                    (name[3] - '1').takeIf { it in 0..8 }
                }
                else -> null
            }
            if (lvl != null) {
                map[lvl] = parseParagraphPropsAsLevelStyle(p, theme)
            }
        }
        return map
    }

    private fun parseParagraphPropsAsLevelStyle(p: XmlPullParser, theme: Map<String, String>): LevelStyle {
        val prDepth = p.depth
        val align = OoxmlHelper.mapAlignment(attrAnyNs(p, "algn"))
        val marLIn = finiteDouble(attrAnyNs(p, "marL"))?.let { it / EMU_PER_INCH }
        val indentIn = finiteDouble(attrAnyNs(p, "indent"))?.let { it / EMU_PER_INCH }
        var fontSizePt: Double? = null
        var bold: Boolean? = null
        var italic: Boolean? = null
        var colorHex: String? = null
        var buChar: String? = null
        var buNone: Boolean? = null
        var buAutoNum: Boolean? = null

        while (true) {
            val ev = p.next()
            if (ev == XmlPullParser.END_DOCUMENT || (ev == XmlPullParser.END_TAG && p.depth == prDepth)) break
            if (ev != XmlPullParser.START_TAG) continue
            when (p.name) {
                "buNone" -> buNone = true
                "buChar" -> {
                    buNone = false
                    buChar = attrAnyNs(p, "char")
                }
                "buAutoNum" -> {
                    buNone = false
                    buAutoNum = true
                }
                "defRPr" -> {
                    finiteDouble(attrAnyNs(p, "sz"))?.let { fontSizePt = it / 100.0 }
                    when (attrAnyNs(p, "b")) {
                        "1", "true" -> bold = true
                        "0", "false" -> bold = false
                    }
                    when (attrAnyNs(p, "i")) {
                        "1", "true" -> italic = true
                        "0", "false" -> italic = false
                    }
                    val rprDepth = p.depth
                    while (true) {
                        val cev = p.next()
                        if (cev == XmlPullParser.END_DOCUMENT || (cev == XmlPullParser.END_TAG && p.depth == rprDepth)) break
                        if (cev == XmlPullParser.START_TAG && p.depth == rprDepth + 1 && p.name == "solidFill") {
                            colorHex = readColorFromContainer(p, theme) ?: colorHex
                        }
                    }
                }
            }
        }
        return LevelStyle(fontSizePt, bold, italic, colorHex, align, marLIn, indentIn, buChar, buNone, buAutoNum)
    }

    private fun mergeLevelMaps(base: Map<Int, LevelStyle>, over: Map<Int, LevelStyle>): Map<Int, LevelStyle> {
        if (base.isEmpty()) return over
        if (over.isEmpty()) return base
        val out = HashMap(base)
        for ((k, v) in over) {
            out[k] = v.mergeOver(out[k])
        }
        return out
    }

    private fun parseBackground(
        p: XmlPullParser,
        slidePath: String,
        slideRels: Map<String, OoxmlRel>,
        zip: ZipFile,
        zipIndex: Map<String, ZipEntry>,
        theme: Map<String, String>,
        mediaStore: OoxmlMediaStore,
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
                "gradFill" -> if (col == null) col = readColorFromContainer(p, theme)
                "blip" -> {
                    val rId = relIdAttr(p, "embed") ?: attrAnyNs(p, "embed")
                    val rel = if (!rId.isNullOrEmpty()) slideRels[rId] else null
                    if (rel != null) {
                        val zp = OoxmlHelper.resolveZipPath(slidePath, rel.target)
                        imgUri = OoxmlHelper.getMediaAssetUrl(zip, zp, mediaStore, zipIndex) ?: imgUri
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
        zipIndex: Map<String, ZipEntry>,
        theme: Map<String, String>,
        layoutInfo: LayoutInfo,
        presDefaultStyles: Map<Int, LevelStyle>,
        mediaStore: OoxmlMediaStore,
        parentTransform: GroupTransform?,
        slideBg: String?,
        sb: StringBuilder,
        nestingDepth: Int = 0,
    ) {
        if (nestingDepth >= MAX_GROUP_DEPTH) {
            skipElement(p)
            return
        }
        val gDepth = p.depth
        var composedTransform: GroupTransform? = parentTransform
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
                            if (raw != null) {
                                composedTransform = if (parentTransform != null) parentTransform.compose(raw) else raw
                            }
                        }
                    }
                }
                "Fallback" -> skipElement(p)
                "sp" -> parseShape(p, slidePath, slideRels, slideWIn, slideHIn, zip, zipIndex, theme, layoutInfo, presDefaultStyles, mediaStore, composedTransform, slideBg, sb)
                "pic" -> parsePic(p, slidePath, slideRels, slideWIn, slideHIn, zip, zipIndex, layoutInfo.placeholders, mediaStore, composedTransform, sb)
                "graphicFrame" -> parseTableFrame(p, slideWIn, slideHIn, theme, layoutInfo.txStyles.other, presDefaultStyles, composedTransform, sb)
                "grpSp" -> parseGroupShape(p, slidePath, slideRels, slideWIn, slideHIn, zip, zipIndex, theme, layoutInfo, presDefaultStyles, mediaStore, composedTransform, slideBg, sb, nestingDepth + 1)
            }
        }
    }

    private fun parseShape(
        p: XmlPullParser,
        slidePath: String,
        slideRels: Map<String, OoxmlRel>,
        slideWIn: Double,
        slideHIn: Double,
        zip: ZipFile,
        zipIndex: Map<String, ZipEntry>,
        theme: Map<String, String>,
        layoutInfo: LayoutInfo,
        presDefaultStyles: Map<Int, LevelStyle>,
        mediaStore: OoxmlMediaStore,
        groupTransform: GroupTransform?,
        slideBg: String?,
        sb: StringBuilder,
    ) {
        val spDepth = p.depth
        var hasPh = false
        var phType: String? = null
        var phIdx: String? = null
        var box: Box? = null
        var fillCol: String? = null
        var fillImgUri: String? = null
        var noFill = false
        var styleFillCol: String? = null
        var styleFontCol: String? = null
        var bodyProps = BodyProps()
        val paragraphsHtml = StringBuilder()

        while (true) {
            val ev = p.next()
            if (ev == XmlPullParser.END_DOCUMENT || (ev == XmlPullParser.END_TAG && p.depth == spDepth)) break
            if (ev != XmlPullParser.START_TAG) continue
            when (p.name) {
                "ph" -> {
                    hasPh = true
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
                            "noFill" -> if (p.depth == prDepth + 1) noFill = true
                            "solidFill" -> if (p.depth == prDepth + 1) fillCol = readColorFromContainer(p, theme)
                            "gradFill" -> if (p.depth == prDepth + 1 && fillCol == null) fillCol = readColorFromContainer(p, theme)
                            "blipFill" -> if (p.depth == prDepth + 1) {
                                val bfDepth = p.depth
                                while (true) {
                                    val bev = p.next()
                                    if (bev == XmlPullParser.END_DOCUMENT || (bev == XmlPullParser.END_TAG && p.depth == bfDepth)) break
                                    if (bev == XmlPullParser.START_TAG && p.name == "blip") {
                                        val rId = relIdAttr(p, "embed") ?: attrAnyNs(p, "embed")
                                        val rel = if (!rId.isNullOrEmpty()) slideRels[rId] else null
                                        if (rel != null) {
                                            val zp = OoxmlHelper.resolveZipPath(slidePath, rel.target)
                                            fillImgUri = OoxmlHelper.getMediaAssetUrl(zip, zp, mediaStore, zipIndex) ?: fillImgUri
                                        }
                                    }
                                }
                            }
                            else -> skipElement(p)
                        }
                    }
                }
                "style" -> {
                    val stDepth = p.depth
                    while (true) {
                        val sev = p.next()
                        if (sev == XmlPullParser.END_DOCUMENT || (sev == XmlPullParser.END_TAG && p.depth == stDepth)) break
                        if (sev != XmlPullParser.START_TAG) continue
                        when (p.name) {
                            "fillRef" -> {
                                val idx = attrAnyNs(p, "idx")?.toIntOrNull() ?: 0
                                val c = readColorFromContainer(p, theme)
                                if (idx > 0 && c != null) styleFillCol = c
                            }
                            "fontRef" -> {
                                styleFontCol = readColorFromContainer(p, theme) ?: styleFontCol
                            }
                            else -> skipElement(p)
                        }
                    }
                }
                "txBody" -> {
                    val effPhType = if (hasPh) (phType ?: "body") else null
                    val inheritedPh = phIdx?.let { layoutInfo.placeholders["idx:$it"] }
                        ?: effPhType?.let { layoutInfo.placeholders["type:$it"] }
                    val masterLevelMap = when (effPhType) {
                        "title", "ctrTitle" -> layoutInfo.txStyles.title
                        "body", "obj", "subTitle" -> layoutInfo.txStyles.body
                        else -> layoutInfo.txStyles.other
                    }
                    val inheritedStyles = mergeLevelMaps(
                        mergeLevelMaps(presDefaultStyles, masterLevelMap),
                        inheritedPh?.listStyles ?: emptyMap(),
                    )
                    val effectiveFill = if (noFill) null else (fillCol ?: styleFillCol)
                    val bgForContrast = effectiveFill ?: slideBg
                    val defaultTextHex = styleFontCol
                        ?: if (isDarkHexColor(bgForContrast)) "f8fafc" else (theme["tx1"] ?: "0f172a")
                    bodyProps = parseTxBody(
                        p = p,
                        phType = effPhType,
                        slideWIn = slideWIn,
                        theme = theme,
                        inheritedStyles = inheritedStyles,
                        defaultTextHex = defaultTextHex,
                        out = paragraphsHtml,
                    )
                }
            }
        }

        val effectiveFill = if (noFill) null else (fillCol ?: styleFillCol)
        val effectiveImg = if (noFill) null else fillImgUri
        if (paragraphsHtml.isEmpty() && effectiveFill.isNullOrEmpty() && effectiveImg.isNullOrEmpty()) return

        val effPhType = if (hasPh) (phType ?: "body") else null
        val inheritedPh = phIdx?.let { layoutInfo.placeholders["idx:$it"] }
            ?: effPhType?.let { layoutInfo.placeholders["type:$it"] }
        if (box == null && inheritedPh?.box == null && !hasPh && paragraphsHtml.isEmpty()) return
        val rawBox = box ?: inheritedPh?.box ?: when (effPhType) {
            "title", "ctrTitle" -> Box(0.5, 0.35, slideWIn - 1.0, slideHIn * 0.16)
            "subTitle" -> Box(0.8, slideHIn * 0.32, slideWIn - 1.6, slideHIn * 0.18)
            "ftr", "dt", "sldNum" -> Box(0.5, slideHIn - 0.52, slideWIn - 1.0, 0.42)
            else -> Box(0.5, slideHIn * 0.22, slideWIn - 1.0, slideHIn * 0.66)
        }
        val b = groupTransform?.map(rawBox) ?: rawBox
        val leftPct = (b.xIn / slideWIn) * 100.0
        val topPct = (b.yIn / slideHIn) * 100.0
        val wPct = (b.wIn / slideWIn).coerceAtLeast(0.02) * 100.0
        val hPct = (b.hIn / slideHIn).coerceAtLeast(0.02) * 100.0

        val effAnchor = bodyProps.anchor ?: inheritedPh?.anchor
            ?: if (effPhType == "title" || effPhType == "ctrTitle") "ctr" else "t"
        val anchorClass = when (effAnchor) {
            "ctr" -> " sp-ctr"
            "b" -> " sp-bot"
            else -> ""
        }
        val spClass = when {
            effectiveFill.isNullOrEmpty() -> "sp$anchorClass"
            isDarkHexColor(effectiveFill) -> "sp sp-dark-fill$anchorClass"
            isSaturatedAccentHex(effectiveFill) -> "sp sp-accent-fill$anchorClass"
            else -> "sp sp-light-fill$anchorClass"
        }

        // Convert bodyPr insets (PowerPoint defaults: 0.1in H, 0.05in V) to cqw proportional to slide width
        val padT = (((bodyProps.tInsIn ?: 0.04) / slideWIn) * 100.0).coerceIn(0.0, 3.0)
        val padR = (((bodyProps.rInsIn ?: 0.08) / slideWIn) * 100.0).coerceIn(0.0, 4.0)
        val padB = (((bodyProps.bInsIn ?: 0.04) / slideWIn) * 100.0).coerceIn(0.0, 3.0)
        val padL = (((bodyProps.lInsIn ?: 0.08) / slideWIn) * 100.0).coerceIn(0.0, 4.0)

        sb.append("<div class=\"").append(spClass).append("\" style=\"left:").append(fmt(leftPct))
            .append("%;top:").append(fmt(topPct)).append("%;width:").append(fmt(wPct))
            .append("%;height:").append(fmt(hPct)).append("%;padding:")
            .append(fmt(padT)).append("cqw ").append(fmt(padR)).append("cqw ")
            .append(fmt(padB)).append("cqw ").append(fmt(padL)).append("cqw;")
        if (!effectiveFill.isNullOrEmpty()) sb.append("background:#").append(effectiveFill).append(";border-radius:4px;")
        else if (!effectiveImg.isNullOrEmpty()) sb.append("border-radius:4px;")
        if (abs(b.rotDeg) > 0.5) sb.append("transform:rotate(").append(fmt(b.rotDeg)).append("deg);")
        sb.append("\">")
        if (!effectiveImg.isNullOrEmpty()) {
            sb.append("<img loading=\"lazy\" decoding=\"async\" src=\"").append(effectiveImg)
                .append("\" style=\"position:absolute;inset:0;width:100%;height:100%;object-fit:cover;z-index:0;\"/>")
        }
        if (paragraphsHtml.isNotEmpty()) {
            sb.append("<div class=\"sp-content\" style=\"position:relative;z-index:1;\">").append(paragraphsHtml).append("</div>")
        }
        sb.append("</div>")
    }

    private fun parseBodyPr(p: XmlPullParser): BodyProps {
        val bpDepth = p.depth
        val anchor = attrAnyNs(p, "anchor")
        val lIns = finiteDouble(attrAnyNs(p, "lIns"))?.let { it / EMU_PER_INCH }
        val rIns = finiteDouble(attrAnyNs(p, "rIns"))?.let { it / EMU_PER_INCH }
        val tIns = finiteDouble(attrAnyNs(p, "tIns"))?.let { it / EMU_PER_INCH }
        val bIns = finiteDouble(attrAnyNs(p, "bIns"))?.let { it / EMU_PER_INCH }
        val noWrap = attrAnyNs(p, "wrap") == "none"
        var fontScale = 1.0
        var lnSpcReduction = 0.0
        while (true) {
            val ev = p.next()
            if (ev == XmlPullParser.END_DOCUMENT || (ev == XmlPullParser.END_TAG && p.depth == bpDepth)) break
            if (ev != XmlPullParser.START_TAG) continue
            if (p.name == "normAutofit") {
                finiteDouble(attrAnyNs(p, "fontScale"))?.let { fs ->
                    fontScale = (fs / 100000.0).coerceIn(0.35, 1.0)
                }
                finiteDouble(attrAnyNs(p, "lnSpcReduction"))?.let { lr ->
                    lnSpcReduction = (lr / 100000.0).coerceIn(0.0, 0.5)
                }
            }
        }
        return BodyProps(anchor, lIns, rIns, tIns, bIns, fontScale, lnSpcReduction, noWrap)
    }

    private fun parseTxBody(
        p: XmlPullParser,
        phType: String?,
        slideWIn: Double,
        theme: Map<String, String>,
        inheritedStyles: Map<Int, LevelStyle>,
        defaultTextHex: String,
        out: StringBuilder,
    ): BodyProps {
        val tbDepth = p.depth
        var bodyProps = BodyProps()
        var effectiveStyles = inheritedStyles
        val fallbackPtBase = when (phType) {
            "ctrTitle" -> 38.0
            "title" -> 28.0
            "subTitle" -> 20.0
            "ftr", "dt", "sldNum" -> 11.0
            else -> 18.0
        }
        var autoNumIdx = 0
        var paraCount = 0

        while (true) {
            val ev = p.next()
            if (ev == XmlPullParser.END_DOCUMENT || (ev == XmlPullParser.END_TAG && p.depth == tbDepth)) break
            if (ev != XmlPullParser.START_TAG) continue
            when (p.name) {
                "bodyPr" -> {
                    bodyProps = parseBodyPr(p)
                    continue
                }
                "lstStyle" -> {
                    val shapeStyles = parseListStyle(p, theme)
                    effectiveStyles = mergeLevelMaps(effectiveStyles, shapeStyles)
                    continue
                }
            }
            if (p.name != "p") continue

            val pDepth = p.depth
            var lvl = 0
            var explicitAlign: String? = null
            var explicitMarLIn: Double? = null
            var explicitNoBullet: Boolean? = null
            var explicitBuChar: String? = null
            var explicitAutoNum = false
            var pDefSz: Double? = null
            var pDefBold: Boolean? = null
            var pDefItalic: Boolean? = null
            var pDefCol: String? = null
            var spcBefPt: Double? = null
            var spcAftPt: Double? = null
            var lnSpcFactor: Double? = null
            val runs = StringBuilder()

            // Helper to resolve inherited level style lazily once lvl is known
            fun resolveLevel(): LevelStyle {
                val defLvl = effectiveStyles[-1]
                val curLvl = effectiveStyles[lvl] ?: effectiveStyles[0]
                return (curLvl ?: LevelStyle()).mergeOver(defLvl)
            }

            while (true) {
                val pev = p.next()
                if (pev == XmlPullParser.END_DOCUMENT || (pev == XmlPullParser.END_TAG && p.depth == pDepth)) break
                if (pev != XmlPullParser.START_TAG) continue
                when (p.name) {
                    "Fallback" -> skipElement(p)
                    "pPr" -> {
                        lvl = (attrAnyNs(p, "lvl")?.toIntOrNull() ?: 0).coerceIn(0, 8)
                        explicitAlign = OoxmlHelper.mapAlignment(attrAnyNs(p, "algn")) ?: explicitAlign
                        finiteDouble(attrAnyNs(p, "marL"))?.let { explicitMarLIn = it / EMU_PER_INCH }
                        val prDepth = p.depth
                        while (true) {
                            val bev = p.next()
                            if (bev == XmlPullParser.END_DOCUMENT || (bev == XmlPullParser.END_TAG && p.depth == prDepth)) break
                            if (bev != XmlPullParser.START_TAG) continue
                            when (p.name) {
                                "buNone" -> explicitNoBullet = true
                                "buChar" -> {
                                    explicitNoBullet = false
                                    explicitBuChar = attrAnyNs(p, "char")
                                }
                                "buAutoNum" -> {
                                    explicitNoBullet = false
                                    explicitAutoNum = true
                                    attrAnyNs(p, "startAt")?.toIntOrNull()?.let { start ->
                                        if (autoNumIdx == 0) autoNumIdx = start - 1
                                    }
                                }
                                "spcBef" -> spcBefPt = readSpacingPts(p)
                                "spcAft" -> spcAftPt = readSpacingPts(p)
                                "lnSpc" -> lnSpcFactor = readLineSpacingFactor(p)
                                "defRPr" -> {
                                    finiteDouble(attrAnyNs(p, "sz"))?.let { pDefSz = it / 100.0 }
                                    when (attrAnyNs(p, "b")) {
                                        "1", "true" -> pDefBold = true
                                        "0", "false" -> pDefBold = false
                                    }
                                    when (attrAnyNs(p, "i")) {
                                        "1", "true" -> pDefItalic = true
                                        "0", "false" -> pDefItalic = false
                                    }
                                    val rprDepth = p.depth
                                    while (true) {
                                        val cev = p.next()
                                        if (cev == XmlPullParser.END_DOCUMENT || (cev == XmlPullParser.END_TAG && p.depth == rprDepth)) break
                                        if (cev == XmlPullParser.START_TAG && p.depth == rprDepth + 1 && p.name == "solidFill") {
                                            pDefCol = readColorFromContainer(p, theme) ?: pDefCol
                                        }
                                    }
                                }
                            }
                        }
                    }
                    "r", "fld" -> {
                        val lvlStyle = resolveLevel()
                        val lvlFallbackPt = (fallbackPtBase - lvl * 2.0).coerceAtLeast(10.0)
                        val rDepth = p.depth
                        var sz = pDefSz ?: lvlStyle.fontSizePt ?: lvlFallbackPt
                        var bold = pDefBold ?: lvlStyle.bold ?: (phType == "title" || phType == "ctrTitle")
                        var italic = pDefItalic ?: lvlStyle.italic ?: false
                        var underline = false
                        var strike = false
                        var baseline = 0
                        var col: String? = pDefCol ?: lvlStyle.colorHex
                        val txtSb = StringBuilder()
                        while (true) {
                            val rev = p.next()
                            if (rev == XmlPullParser.END_DOCUMENT || (rev == XmlPullParser.END_TAG && p.depth == rDepth)) break
                            if (rev != XmlPullParser.START_TAG) continue
                            when (p.name) {
                                "rPr" -> {
                                    finiteDouble(attrAnyNs(p, "sz"))?.let { rawSz ->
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
                                    attrAnyNs(p, "baseline")?.toIntOrNull()?.let { bVal ->
                                        baseline = bVal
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
                                "t" -> txtSb.append(safeNextText(p))
                            }
                        }
                        val txt = txtSb.toString()
                        if (txt.isNotEmpty()) {
                            val effCol = col ?: defaultTextHex
                            val isAccent = isSaturatedAccentHex(effCol)
                            val baseClass = when {
                                isAccent -> "c-accent"
                                isDarkHexColor(effCol) -> "t-dark"
                                else -> ""
                            }
                            val scriptClass = when {
                                baseline >= 10000 -> "sp-sup"
                                baseline <= -10000 -> "sp-sub"
                                else -> ""
                            }
                            val cls = listOf(baseClass, scriptClass).filter { it.isNotEmpty() }.joinToString(" ")
                            val darkVar = if (isAccent) "--dc:#${brightenAccentForDark(effCol)};" else ""
                            val scriptMul = if (scriptClass.isNotEmpty()) 0.68 else 1.0
                            val scaledPt = (sz * bodyProps.fontScale * scriptMul).coerceIn(4.0, 144.0)
                            val cqw = ((scaledPt / (slideWIn * 72.0)) * 100.0).coerceIn(0.35, 18.0)
                            val cqwStr = fmt(cqw)
                            runs.append("<span")
                            if (cls.isNotEmpty()) runs.append(" class=\"").append(cls).append('"')
                            runs.append(" style=\"font-size:").append(cqwStr).append("vw;font-size:").append(cqwStr)
                                .append("cqw;color:#").append(effCol).append(';').append(darkVar)
                            if (bold) runs.append("font-weight:700;")
                            if (italic) runs.append("font-style:italic;")
                            if (underline && strike) runs.append("text-decoration:underline line-through;")
                            else if (underline) runs.append("text-decoration:underline;")
                            else if (strike) runs.append("text-decoration:line-through;")
                            runs.append("\">").append(htmlEscape(txt)).append("</span>")
                        }
                    }
                    "oMath", "oMathPara", "m" -> {
                        val mathTxt = collectMathText(p)
                        if (mathTxt.isNotEmpty()) {
                            val lvlStyle = resolveLevel()
                            val sz = (pDefSz ?: lvlStyle.fontSizePt ?: fallbackPtBase) * bodyProps.fontScale
                            val cqw = fmt(((sz.coerceIn(6.0, 96.0) / (slideWIn * 72.0)) * 100.0).coerceIn(0.55, 14.0))
                            val effCol = pDefCol ?: lvlStyle.colorHex ?: defaultTextHex
                            val mClass = if (isDarkHexColor(effCol)) " class=\"t-dark\"" else ""
                            runs.append("<span").append(mClass)
                                .append(" style=\"font-style:italic;font-family:serif;font-size:").append(cqw)
                                .append("vw;font-size:").append(cqw).append("cqw;color:#").append(effCol).append(";\">")
                                .append(htmlEscape(mathTxt)).append("</span>")
                        }
                    }
                    "br" -> runs.append("<br/>")
                    "tab" -> runs.append("&emsp;")
                }
            }

            val lvlStyle = resolveLevel()
            val hasAutoNum = explicitAutoNum || (explicitNoBullet != true && lvlStyle.buAutoNum == true)
            if (!hasAutoNum) autoNumIdx = 0

            val pScaledPt = ((pDefSz ?: lvlStyle.fontSizePt ?: (fallbackPtBase - lvl * 2.0).coerceAtLeast(10.0)) * bodyProps.fontScale)
                .coerceIn(5.0, 144.0)
            val pCqwStr = fmt(((pScaledPt / (slideWIn * 72.0)) * 100.0).coerceIn(0.45, 18.0))
            val pColor = pDefCol ?: lvlStyle.colorHex ?: defaultTextHex
            val pClass = if (isDarkHexColor(pColor)) "sp-p t-dark" else "sp-p"

            if (runs.isNotEmpty()) {
                val align = explicitAlign ?: lvlStyle.align ?: if (phType == "ctrTitle" || phType == "subTitle") "center" else "left"
                val defaultNoBullet = phType == null || phType == "title" || phType == "ctrTitle" || phType == "subTitle" || phType == "ftr" || phType == "dt" || phType == "sldNum"
                val noBullet = explicitNoBullet ?: lvlStyle.buNone ?: defaultNoBullet
                val safeBu = explicitBuChar ?: lvlStyle.buChar
                val prefix = when {
                    noBullet -> ""
                    hasAutoNum -> "${++autoNumIdx}. "
                    !safeBu.isNullOrEmpty() -> "${htmlEscape(safeBu)} "
                    phType == "body" || phType == "obj" -> "• "
                    else -> ""
                }
                val effMarLIn = explicitMarLIn ?: lvlStyle.marLIn ?: (if (lvl > 0) lvl * 0.28 else 0.0)
                val padLeftCqw = ((effMarLIn / slideWIn) * 100.0).coerceIn(0.0, 28.0)
                val baseLineH = ((lnSpcFactor ?: 1.16) - bodyProps.lnSpcReduction).coerceIn(0.95, 2.2)

                out.append("<div class=\"").append(pClass).append("\" style=\"text-align:").append(align)
                    .append(";color:#").append(pColor)
                    .append(";font-size:").append(pCqwStr).append("vw;font-size:").append(pCqwStr).append("cqw;")
                    .append("line-height:").append(fmt(baseLineH)).append(';')
                if (padLeftCqw > 0.15) out.append("padding-left:").append(fmt(padLeftCqw)).append("cqw;")
                if (spcBefPt != null && paraCount > 0) {
                    val mt = ((spcBefPt / (slideWIn * 72.0)) * 100.0).coerceIn(0.0, 5.0)
                    out.append("margin-top:").append(fmt(mt)).append("cqw;")
                }
                if (spcAftPt != null) {
                    val mb = ((spcAftPt / (slideWIn * 72.0)) * 100.0).coerceIn(0.0, 5.0)
                    out.append("margin-bottom:").append(fmt(mb)).append("cqw;")
                }
                if (bodyProps.noWrap) out.append("white-space:nowrap;")
                out.append("\">").append(prefix).append(runs).append("</div>")
                paraCount++
            } else if (paraCount > 0) {
                // Preserve intentional blank paragraph spacing inside multi-paragraph boxes
                out.append("<div class=\"sp-p sp-blank\" style=\"font-size:").append(pCqwStr)
                    .append("vw;font-size:").append(pCqwStr).append("cqw;\">&nbsp;</div>")
                paraCount++
            }
        }
        return bodyProps
    }

    private fun readSpacingPts(p: XmlPullParser): Double? {
        val depth = p.depth
        var pts: Double? = null
        while (true) {
            val ev = p.next()
            if (ev == XmlPullParser.END_DOCUMENT || (ev == XmlPullParser.END_TAG && p.depth == depth)) break
            if (ev == XmlPullParser.START_TAG && p.name == "spcPts") {
                finiteDouble(attrAnyNs(p, "val"))?.let { pts = it / 100.0 }
            }
        }
        return pts
    }

    private fun readLineSpacingFactor(p: XmlPullParser): Double? {
        val depth = p.depth
        var factor: Double? = null
        while (true) {
            val ev = p.next()
            if (ev == XmlPullParser.END_DOCUMENT || (ev == XmlPullParser.END_TAG && p.depth == depth)) break
            if (ev == XmlPullParser.START_TAG && p.name == "spcPct") {
                finiteDouble(attrAnyNs(p, "val"))?.let { factor = (it / 100000.0) * 1.15 }
            }
        }
        return factor
    }

    private fun collectMathText(p: XmlPullParser): String {
        val depth = p.depth
        val sb = StringBuilder()
        while (true) {
            val ev = p.next()
            if (ev == XmlPullParser.END_DOCUMENT || (ev == XmlPullParser.END_TAG && p.depth == depth)) break
            if (ev == XmlPullParser.START_TAG && p.name == "t") {
                sb.append(safeNextText(p))
            }
        }
        return sb.toString().trim()
    }

    private fun parsePic(
        p: XmlPullParser,
        slidePath: String,
        rels: Map<String, OoxmlRel>,
        slideWIn: Double,
        slideHIn: Double,
        zip: ZipFile,
        zipIndex: Map<String, ZipEntry>,
        placeholders: Map<String, PlaceholderInfo>,
        mediaStore: OoxmlMediaStore,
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
        val inheritedBox = phIdx?.let { placeholders["idx:$it"]?.box } ?: phType?.let { placeholders["type:$it"]?.box }
        val rawBox = box ?: inheritedBox ?: return
        val b = groupTransform?.map(rawBox) ?: rawBox
        val rel = rels[rId] ?: return
        val zp = OoxmlHelper.resolveZipPath(slidePath, rel.target)
        val uri = OoxmlHelper.getMediaAssetUrl(zip, zp, mediaStore, zipIndex) ?: return
        val leftPct = (b.xIn / slideWIn) * 100.0
        val topPct = (b.yIn / slideHIn) * 100.0
        val wPct = (b.wIn / slideWIn).coerceAtLeast(0.01) * 100.0
        val hPct = (b.hIn / slideHIn).coerceAtLeast(0.01) * 100.0
        sb.append("<img loading=\"lazy\" decoding=\"async\" src=\"").append(uri).append("\" style=\"position:absolute;left:")
            .append(fmt(leftPct)).append("%;top:").append(fmt(topPct)).append("%;width:")
            .append(fmt(wPct)).append("%;height:").append(fmt(hPct)).append("%;object-fit:")
            .append(if (box != null) "fill;" else "contain;")
        if (abs(b.rotDeg) > 0.5) sb.append("transform:rotate(").append(fmt(b.rotDeg)).append("deg);")
        sb.append("\"/>")
    }

    private data class TableCell(val html: String, val fillHex: String?, val colSpan: Int = 1, val rowSpan: Int = 1, val skip: Boolean = false)

    private fun parseTableFrame(
        p: XmlPullParser,
        slideWIn: Double,
        slideHIn: Double,
        theme: Map<String, String>,
        otherStyles: Map<Int, LevelStyle>,
        presDefaultStyles: Map<Int, LevelStyle>,
        groupTransform: GroupTransform?,
        sb: StringBuilder,
    ) {
        val gfDepth = p.depth
        var box: Box? = null
        val rows = ArrayList<List<TableCell>>()
        val tableStyles = mergeLevelMaps(presDefaultStyles, otherStyles)
        while (true) {
            val ev = p.next()
            if (ev == XmlPullParser.END_DOCUMENT || (ev == XmlPullParser.END_TAG && p.depth == gfDepth)) break
            if (ev != XmlPullParser.START_TAG) continue
            when (p.name) {
                "xfrm" -> if (box == null) box = readBox(p)
                "tr" -> {
                    val trDepth = p.depth
                    val cells = ArrayList<TableCell>()
                    while (true) {
                        val tev = p.next()
                        if (tev == XmlPullParser.END_DOCUMENT || (tev == XmlPullParser.END_TAG && p.depth == trDepth)) break
                        if (tev == XmlPullParser.START_TAG && p.name == "tc") {
                            val gridSpan = (attrAnyNs(p, "gridSpan")?.toIntOrNull() ?: 1).coerceIn(1, 50)
                            val rowSpan = (attrAnyNs(p, "rowSpan")?.toIntOrNull() ?: 1).coerceIn(1, 50)
                            val hMerge = attrAnyNs(p, "hMerge")
                            val vMerge = attrAnyNs(p, "vMerge")
                            val isMergedCont = hMerge == "1" || hMerge.equals("true", ignoreCase = true) ||
                                vMerge == "1" || vMerge.equals("true", ignoreCase = true)
                            val cellBuf = StringBuilder()
                            var cellFill: String? = null
                            val tcDepth = p.depth
                            while (true) {
                                val cev = p.next()
                                if (cev == XmlPullParser.END_DOCUMENT || (cev == XmlPullParser.END_TAG && p.depth == tcDepth)) break
                                if (cev != XmlPullParser.START_TAG) continue
                                when (p.name) {
                                    "txBody" -> {
                                        if (!isMergedCont) {
                                            val defCol = if (isDarkHexColor(cellFill)) "f8fafc" else (theme["tx1"] ?: "0f172a")
                                            parseTxBody(p, null, slideWIn, theme, tableStyles, defCol, cellBuf)
                                        } else {
                                            skipElement(p)
                                        }
                                    }
                                    "tcPr" -> {
                                        val prDepth = p.depth
                                        while (true) {
                                            val pev = p.next()
                                            if (pev == XmlPullParser.END_DOCUMENT || (pev == XmlPullParser.END_TAG && p.depth == prDepth)) break
                                            if (pev == XmlPullParser.START_TAG && p.depth == prDepth + 1 && p.name == "solidFill") {
                                                cellFill = readColorFromContainer(p, theme) ?: cellFill
                                            }
                                        }
                                    }
                                }
                            }
                            cells.add(TableCell(cellBuf.toString(), cellFill, gridSpan, rowSpan, isMergedCont))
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
            for (c in row) {
                if (c.skip) continue
                val tdClass = when {
                    c.fillHex.isNullOrEmpty() -> if (idx == 0) "tc-light" else ""
                    isDarkHexColor(c.fillHex) -> "tc-dark"
                    isSaturatedAccentHex(c.fillHex) -> "tc-accent"
                    else -> "tc-light"
                }
                sb.append("<td")
                if (c.colSpan > 1) sb.append(" colspan=\"").append(c.colSpan).append('"')
                if (c.rowSpan > 1) sb.append(" rowspan=\"").append(c.rowSpan).append('"')
                if (tdClass.isNotEmpty()) sb.append(" class=\"").append(tdClass).append('"')
                if (!c.fillHex.isNullOrEmpty()) {
                    sb.append(" style=\"background:#").append(c.fillHex).append(';')
                    if (isDarkHexColor(c.fillHex)) sb.append("color:#f8fafc;")
                    if (idx == 0) sb.append("font-weight:700;")
                    sb.append('"')
                } else if (idx == 0) {
                    sb.append(" style=\"background:#e2e8f0;font-weight:700;\"")
                }
                sb.append('>').append(c.html).append("</td>")
            }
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
        val rot = (finiteDouble(attrAnyNs(p, "rot")) ?: 0.0) / 60000.0
        while (true) {
            val ev = p.next()
            if (ev == XmlPullParser.END_DOCUMENT || (ev == XmlPullParser.END_TAG && p.depth == xDepth)) break
            if (ev != XmlPullParser.START_TAG) continue
            when (p.name) {
                "off" -> {
                    x = (finiteDouble(attrAnyNs(p, "x")) ?: 0.0) / EMU_PER_INCH
                    y = (finiteDouble(attrAnyNs(p, "y")) ?: 0.0) / EMU_PER_INCH
                }
                "ext" -> {
                    w = (finiteDouble(attrAnyNs(p, "cx")) ?: 0.0) / EMU_PER_INCH
                    h = (finiteDouble(attrAnyNs(p, "cy")) ?: 0.0) / EMU_PER_INCH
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
                    x = (finiteDouble(attrAnyNs(p, "x")) ?: 0.0) / EMU_PER_INCH
                    y = (finiteDouble(attrAnyNs(p, "y")) ?: 0.0) / EMU_PER_INCH
                }
                "ext" -> {
                    w = (finiteDouble(attrAnyNs(p, "cx")) ?: 0.0) / EMU_PER_INCH
                    h = (finiteDouble(attrAnyNs(p, "cy")) ?: 0.0) / EMU_PER_INCH
                }
                "chOff" -> {
                    cx = (finiteDouble(attrAnyNs(p, "x")) ?: 0.0) / EMU_PER_INCH
                    cy = (finiteDouble(attrAnyNs(p, "y")) ?: 0.0) / EMU_PER_INCH
                }
                "chExt" -> {
                    cw = (finiteDouble(attrAnyNs(p, "cx")) ?: 0.0) / EMU_PER_INCH
                    ch = (finiteDouble(attrAnyNs(p, "cy")) ?: 0.0) / EMU_PER_INCH
                }
            }
        }
        return if (w > 0.01 && h > 0.01) GroupTransform(x, y, w, h, cx, cy, cw, ch) else null
    }

    private fun readClrMapAttrs(p: XmlPullParser): Map<String, String> {
        val out = HashMap<String, String>()
        for (k in listOf("bg1", "tx1", "bg2", "tx2", "accent1", "accent2", "accent3", "accent4", "accent5", "accent6", "hlink", "folHlink")) {
            attrAnyNs(p, k)?.let { out[k] = it }
        }
        return out
    }

    private fun applyColorMap(baseTheme: Map<String, String>, clrMap: Map<String, String>): Map<String, String> {
        if (clrMap.isEmpty()) return baseTheme
        val mapped = HashMap(baseTheme)
        for ((logical, target) in clrMap) {
            baseTheme[target]?.let { mapped[logical] = it }
        }
        return mapped
    }

    private fun loadThemeColors(
        zip: ZipFile,
        presPath: String,
        presRels: Map<String, OoxmlRel>,
        zipIndex: Map<String, ZipEntry>,
    ): Map<String, String> {
        val colors = HashMap<String, String>().apply {
            put("dk1", "000000"); put("lt1", "FFFFFF"); put("dk2", "1F2937"); put("lt2", "F1F5F9")
            put("accent1", "2563EB"); put("accent2", "EA580C"); put("accent3", "64748B")
            put("accent4", "D97706"); put("accent5", "0284C7"); put("accent6", "16A34A")
            put("hlink", "1D4ED8"); put("folHlink", "7C3AED")
            put("tx1", "000000"); put("bg1", "FFFFFF"); put("tx2", "1F2937"); put("bg2", "F1F5F9")
        }
        val rel = presRels.values.firstOrNull { it.type.contains("theme", ignoreCase = true) } ?: return colors
        val path = OoxmlHelper.resolveZipPath(presPath, rel.target)
        val entry = OoxmlHelper.findZipEntry(zip, path, zipIndex) ?: return colors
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
        colors["tx2"] = colors["dk2"] ?: "1F2937"
        colors["bg2"] = colors["lt2"] ?: "F1F5F9"
        return colors
    }

    private fun readColorFromContainer(p: XmlPullParser, theme: Map<String, String>): String? {
        val depth = p.depth
        var hex: String? = null
        var tint: Double? = null
        var shade: Double? = null
        var lumMod: Double? = null
        var lumOff: Double? = null
        while (true) {
            val ev = p.next()
            if (ev == XmlPullParser.END_DOCUMENT || (ev == XmlPullParser.END_TAG && p.depth == depth)) break
            if (ev != XmlPullParser.START_TAG) continue
            when (p.name) {
                "srgbClr" -> if (hex == null) hex = attrAnyNs(p, "val")
                "sysClr" -> if (hex == null) hex = attrAnyNs(p, "lastClr")
                "schemeClr" -> if (hex == null) hex = theme[attrAnyNs(p, "val")]
                "tint" -> finiteDouble(attrAnyNs(p, "val"))?.let { tint = it / 100000.0 }
                "shade" -> finiteDouble(attrAnyNs(p, "val"))?.let { shade = it / 100000.0 }
                "lumMod" -> finiteDouble(attrAnyNs(p, "val"))?.let { lumMod = it / 100000.0 }
                "lumOff" -> finiteDouble(attrAnyNs(p, "val"))?.let { lumOff = it / 100000.0 }
            }
        }
        val norm = OoxmlHelper.normalizeHex(hex) ?: return null
        if (tint == null && shade == null && lumMod == null && lumOff == null) return norm
        return applyColorTransforms(norm, tint, shade, lumMod, lumOff)
    }

    private fun applyColorTransforms(
        hex: String,
        tint: Double?,
        shade: Double?,
        lumMod: Double?,
        lumOff: Double?,
    ): String {
        var r = hex.substring(0, 2).toInt(16) / 255.0
        var g = hex.substring(2, 4).toInt(16) / 255.0
        var b = hex.substring(4, 6).toInt(16) / 255.0
        if (shade != null) {
            val s = shade.coerceIn(0.0, 1.0)
            r *= s; g *= s; b *= s
        }
        if (tint != null) {
            val t = tint.coerceIn(0.0, 1.0)
            r = r * t + (1.0 - t)
            g = g * t + (1.0 - t)
            b = b * t + (1.0 - t)
        }
        if (lumMod != null || lumOff != null) {
            val m = (lumMod ?: 1.0).coerceIn(0.0, 2.0)
            val o = (lumOff ?: 0.0).coerceIn(-1.0, 1.0)
            r = (r * m + o).coerceIn(0.0, 1.0)
            g = (g * m + o).coerceIn(0.0, 1.0)
            b = (b * m + o).coerceIn(0.0, 1.0)
        }
        val ri = (r * 255.0).roundToInt().coerceIn(0, 255)
        val gi = (g * 255.0).roundToInt().coerceIn(0, 255)
        val bi = (b * 255.0).roundToInt().coerceIn(0, 255)
        return String.format(java.util.Locale.ROOT, "%02X%02X%02X", ri, gi, bi)
    }
}
