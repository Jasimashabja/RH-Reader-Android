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
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Pure-Kotlin OOXML .pptx slide deck -> pixel-proportional HTML slide cards converter.
 * Supports:
 * - Full OOXML style & geometry cascade (presentation defaultTextStyle -> slideMaster txStyles,
 *   clrMap & decor graphics -> slideLayout placeholders & decor -> slide shapes, groups & tables)
 * - Exact image cropping (<a:srcRect>), flips (flipH/flipV), rotations, and composed nested groups
 * - Shape preset geometry (rect, roundRect, ellipse), borders (<a:ln>), translucent colors (<a:alpha>),
 *   multi-stop gradients (<a:gradFill>), and connectors/lines (<p:cxnSp>)
 * - Exact table column grids (<a:tblGrid>) and row heights (<a:tr h>)
 * - PowerPoint auto-fit (<a:normAutofit>), bodyPr insets, hanging indents (marL + indent),
 *   exact paragraph/line spacing (spcPts & spcPct), superscript/subscript, and equations (<m:oMath>).
 */
object PptxToHtml {
    private const val MAX_GROUP_DEPTH = 24
    private const val MAX_SLIDES = 300
    private const val EMU_PER_INCH = 914400.0
    private val CLRMAP_KEYS = arrayOf("bg1", "tx1", "bg2", "tx2", "accent1", "accent2", "accent3", "accent4", "accent5", "accent6", "hlink", "folHlink")

    private val PRESET_COLORS = mapOf(
        "white" to "FFFFFF", "black" to "000000", "red" to "FF0000", "green" to "008000",
        "blue" to "0000FF", "yellow" to "FFFF00", "cyan" to "00FFFF", "magenta" to "FF00FF",
        "gray" to "808080", "grey" to "808080", "darkgray" to "A9A9A9", "darkgrey" to "A9A9A9",
        "lightgray" to "D3D3D3", "lightgrey" to "D3D3D3", "silver" to "C0C0C0", "dimgray" to "696969",
        "navy" to "000080", "darkblue" to "00008B", "darkred" to "8B0000", "darkgreen" to "006400",
        "orange" to "FFA500", "darkorange" to "FF8C00", "gold" to "FFD700", "purple" to "800080",
        "teal" to "008080", "maroon" to "800000", "olive" to "808000", "indigo" to "4B0082",
        "brown" to "A52A2A", "pink" to "FFC0CB", "coral" to "FF7F50", "crimson" to "DC143C",
        "royalblue" to "4169E1", "steelblue" to "4682B4", "slategray" to "708090", "whitesmoke" to "F5F5F5",
        "ivory" to "FFFFF0", "beige" to "F5F5DC", "linen" to "FAF0E6", "snow" to "FFFAFA",
    )

    private fun isAttrTrue(raw: String?): Boolean =
        raw == "1" || raw.equals("true", ignoreCase = true)

    private fun finiteDouble(raw: String?): Double? = raw?.toDoubleOrNull()?.takeIf { it.isFinite() }

    private data class ColorSpec(
        val hex: String,
        val alpha: Double = 1.0,
    ) {
        fun toCss(): String {
            if (alpha >= 0.995) return "#$hex"
            val r = hex.substring(0, 2).toIntOrNull(16) ?: 0
            val g = hex.substring(2, 4).toIntOrNull(16) ?: 0
            val b = hex.substring(4, 6).toIntOrNull(16) ?: 0
            return "rgba($r,$g,$b,${fmt(alpha.coerceIn(0.0, 1.0))})"
        }

        val isOpaqueDark: Boolean
            get() = alpha >= 0.45 && isDarkHexColor(hex)

        /** True when white #F8FAFC text provides better contrast than dark ink (covers medium-dark PowerPoint blue/red/green headers). */
        val needsWhiteText: Boolean
            get() {
                if (alpha < 0.45 || hex.length != 6) return false
                val r = hex.substring(0, 2).toIntOrNull(16) ?: return false
                val g = hex.substring(2, 4).toIntOrNull(16) ?: return false
                val b = hex.substring(4, 6).toIntOrNull(16) ?: return false
                return (0.299 * r + 0.587 * g + 0.114 * b) < 135.0
            }

        val isOpaqueAccent: Boolean
            get() = alpha >= 0.45 && isSaturatedAccentHex(hex)
    }

    private data class FillSpec(
        val cssBackground: String,
        val primaryColor: ColorSpec? = null,
    )

    private data class LineSpec(
        val color: ColorSpec,
        val widthIn: Double,
        val dashed: Boolean = false,
    )

    private data class CropRect(
        val l: Double = 0.0,
        val t: Double = 0.0,
        val r: Double = 0.0,
        val b: Double = 0.0,
    ) {
        val hasCrop: Boolean
            get() = abs(l) > 0.002 || abs(t) > 0.002 || abs(r) > 0.002 || abs(b) > 0.002
    }

    private data class LevelStyle(
        val fontSizePt: Double? = null,
        val bold: Boolean? = null,
        val italic: Boolean? = null,
        val colorHex: String? = null,
        val align: String? = null,
        val marLIn: Double? = null,
        val indentIn: Double? = null,
        val buChar: String? = null,
        val buFont: String? = null,
        val buNone: Boolean? = null,
        val buAutoNum: Boolean? = null,
        val spcBefPt: Double? = null,
        val spcAftPt: Double? = null,
        val lnSpcFactor: Double? = null,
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
                buFont = if (buNone == true) null else (buFont ?: base.buFont),
                buNone = effBuNone,
                buAutoNum = if (buNone == true) false else (buAutoNum ?: base.buAutoNum),
                spcBefPt = spcBefPt ?: base.spcBefPt,
                spcAftPt = spcAftPt ?: base.spcAftPt,
                lnSpcFactor = lnSpcFactor ?: base.lnSpcFactor,
            )
        }
    }

    private data class TxStyles(
        val title: Map<Int, LevelStyle> = emptyMap(),
        val body: Map<Int, LevelStyle> = emptyMap(),
        val other: Map<Int, LevelStyle> = emptyMap(),
    )

    private data class BodyProps(
        val anchor: String? = null,
        val lInsIn: Double? = null,
        val rInsIn: Double? = null,
        val tInsIn: Double? = null,
        val bInsIn: Double? = null,
        val fontScale: Double = 1.0,
        val lnSpcReduction: Double = 0.0,
        val noWrap: Boolean = false,
        val anchorCtr: Boolean = false,
        val hasBodyPr: Boolean = false,
    ) {
        fun mergeOver(base: BodyProps?): BodyProps {
            if (base == null) return this
            return BodyProps(
                anchor = anchor ?: base.anchor,
                lInsIn = lInsIn ?: base.lInsIn,
                rInsIn = rInsIn ?: base.rInsIn,
                tInsIn = tInsIn ?: base.tInsIn,
                bInsIn = bInsIn ?: base.bInsIn,
                fontScale = if (fontScale != 1.0) fontScale else base.fontScale,
                lnSpcReduction = if (lnSpcReduction != 0.0) lnSpcReduction else base.lnSpcReduction,
                noWrap = noWrap || base.noWrap,
                anchorCtr = anchorCtr || base.anchorCtr,
                hasBodyPr = hasBodyPr || base.hasBodyPr,
            )
        }
    }

    private data class PlaceholderInfo(
        val phType: String? = null,
        val box: Box? = null,
        val listStyles: Map<Int, LevelStyle> = emptyMap(),
        val bodyProps: BodyProps? = null,
        val prstGeom: String? = null,
        val fillSpec: FillSpec? = null,
        val lineSpec: LineSpec? = null,
    )

    private data class LayoutInfo(
        val placeholders: Map<String, PlaceholderInfo> = emptyMap(),
        val bgFill: FillSpec? = null,
        val bgImgUri: String? = null,
        val txStyles: TxStyles = TxStyles(),
        val clrMap: Map<String, String> = emptyMap(),
        val decorHtml: String = "",
    )

    private data class Box(
        val xIn: Double,
        val yIn: Double,
        val wIn: Double,
        val hIn: Double,
        val rotDeg: Double = 0.0,
        val flipH: Boolean = false,
        val flipV: Boolean = false,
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
        val rotDeg: Double = 0.0,
        val flipH: Boolean = false,
        val flipV: Boolean = false,
    ) {
        fun fontScaleFactor(): Double {
            val sx = if (chWIn > 0.001) wIn / chWIn else 1.0
            val sy = if (chHIn > 0.001) hIn / chHIn else 1.0
            return minOf(sx, sy).coerceIn(0.25, 4.0)
        }

        fun map(b: Box): Box {
            val sx = if (chWIn > 0.001) wIn / chWIn else 1.0
            val sy = if (chHIn > 0.001) hIn / chHIn else 1.0
            val mappedW = (b.wIn * sx).coerceAtLeast(0.0)
            val mappedH = (b.hIn * sy).coerceAtLeast(0.0)
            var relX = (b.xIn - chXIn) * sx
            var relY = (b.yIn - chYIn) * sy
            if (flipH) relX = wIn - relX - mappedW
            if (flipV) relY = hIn - relY - mappedH

            var outX = xIn + relX
            var outY = yIn + relY
            if (abs(rotDeg) > 0.5) {
                val gcx = xIn + wIn * 0.5
                val gcy = yIn + hIn * 0.5
                val bcx = outX + mappedW * 0.5
                val bcy = outY + mappedH * 0.5
                val rad = Math.toRadians(rotDeg)
                val cosA = cos(rad)
                val sinA = sin(rad)
                val dx = bcx - gcx
                val dy = bcy - gcy
                val ncx = gcx + dx * cosA - dy * sinA
                val ncy = gcy + dx * sinA + dy * cosA
                outX = ncx - mappedW * 0.5
                outY = ncy - mappedH * 0.5
            }

            val effRot = if (flipH xor flipV) rotDeg - b.rotDeg else rotDeg + b.rotDeg
            return Box(
                xIn = outX,
                yIn = outY,
                wIn = mappedW,
                hIn = mappedH,
                rotDeg = effRot,
                flipH = b.flipH xor flipH,
                flipV = b.flipV xor flipV,
            )
        }

        fun compose(child: GroupTransform): GroupTransform {
            val mapped = map(Box(child.xIn, child.yIn, child.wIn, child.hIn, child.rotDeg, child.flipH, child.flipV))
            return GroupTransform(
                xIn = mapped.xIn,
                yIn = mapped.yIn,
                wIn = mapped.wIn,
                hIn = mapped.hIn,
                chXIn = child.chXIn,
                chYIn = child.chYIn,
                chWIn = child.chWIn,
                chHIn = child.chHIn,
                rotDeg = mapped.rotDeg,
                flipH = mapped.flipH,
                flipV = mapped.flipV,
            )
        }
    }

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
                ?: throw IllegalArgumentException("Invalid presentation file: missing ppt/presentation.xml")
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
            val visibleSlideTemplates = ArrayList<String>(slideRelIds.size)
            val allSlideTemplates = ArrayList<String>(slideRelIds.size)
            val bodySb = StringBuilder(16384)

            val aspectPct = ((slideHIn / slideWIn) * 100.0).coerceIn(25.0, 200.0)
            val aspectRatio = (slideWIn / slideHIn).coerceIn(0.5, 4.0)
            for (rId in slideRelIds) {
                val rel = presRels[rId] ?: continue
                val slidePath = OoxmlHelper.resolveZipPath(presPath, rel.target)
                val slideEntry = OoxmlHelper.findZipEntry(zip, slidePath, zipIndex) ?: continue
                val slideRels = OoxmlHelper.loadPartRels(zip, slidePath, zipIndex)
                val layoutInfo = loadLayoutInfo(
                    zip = zip,
                    zipIndex = zipIndex,
                    slidePath = slidePath,
                    slideRels = slideRels,
                    slideWIn = slideWIn,
                    slideHIn = slideHIn,
                    baseTheme = baseThemeColors,
                    presDefaultStyles = presDefaultStyles,
                    mediaStore = mediaStore,
                    cache = layoutCache,
                    masterInfoCache = masterInfoCache,
                )
                val slideTheme = applyColorMap(baseThemeColors, layoutInfo.clrMap)
                val innerSb = StringBuilder(2048)
                var bgFill: FillSpec? = layoutInfo.bgFill
                var bgImgUri: String? = layoutInfo.bgImgUri
                var showMasterShapes = true
                var hiddenSlide = false

                zip.getInputStream(slideEntry).use { stream ->
                    val p = OoxmlHelper.newParser(stream)
                    val slideMeta = parseSlideContent(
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
                    if (slideMeta.bgFill != null) bgFill = slideMeta.bgFill
                    if (slideMeta.bgImgUri != null) bgImgUri = slideMeta.bgImgUri
                    showMasterShapes = slideMeta.showMasterSp
                    hiddenSlide = slideMeta.isHiddenSlide
                }

                val isDarkSlide = bgImgUri != null || (bgFill?.primaryColor?.isOpaqueDark == true)
                val slideClass = if (isDarkSlide) "slide slide-dark" else "slide slide-light"
                val sectionSb = StringBuilder(innerSb.length + layoutInfo.decorHtml.length + 192)
                sectionSb.append("<section class=\"").append(slideClass).append("\" style=\"--ar:").append(fmt(aspectRatio))
                    .append(";padding-top:").append(fmt(aspectPct)).append("%;")
                bgFill?.let { bf ->
                    sectionSb.append("background:").append(bf.cssBackground).append(';')
                }
                sectionSb.append("\"><div class=\"slide-inner\">")
                bgImgUri?.let { uri ->
                    sectionSb.append("<img loading=\"lazy\" src=\"").append(uri)
                        .append("\" style=\"position:absolute;top:0;right:0;bottom:0;left:0;width:100%;height:100%;object-fit:cover;pointer-events:none;\"/>")
                }
                if (showMasterShapes && layoutInfo.decorHtml.isNotEmpty()) {
                    sectionSb.append(layoutInfo.decorHtml)
                }
                sectionSb.append(innerSb)
                sectionSb.append("</div></section></div>")
                val sectionHtml = sectionSb.toString()
                allSlideTemplates.add(sectionHtml)
                if (!hiddenSlide) visibleSlideTemplates.add(sectionHtml)
            }

            val selectedTemplates = if (visibleSlideTemplates.isNotEmpty()) visibleSlideTemplates else allSlideTemplates
            val totalSlides = selectedTemplates.size
            val slideFragments = ArrayList<String>(totalSlides)
            for ((idx, sectionHtml) in selectedTemplates.withIndex()) {
                val finalHtml = buildString(sectionHtml.length + 72) {
                    append("<div class=\"slide-wrap\" id=\"slide-").append(idx)
                        .append("\"><div class=\"slide-num\">Slide ").append(idx + 1)
                        .append(" / ").append(totalSlides).append("</div>")
                        .append(sectionHtml)
                }
                slideFragments.add(finalHtml)
                bodySb.append(finalHtml)
            }

            if (totalSlides == 0) {
                bodySb.append("<p style=\"padding:16px;\">No readable slides found in this presentation.</p>")
            }

            val css = OoxmlHelper.SLIDE_DECK_CSS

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

    private data class SlideParseResult(
        val bgFill: FillSpec?,
        val bgImgUri: String?,
        val showMasterSp: Boolean,
        val isHiddenSlide: Boolean = false,
    )

    /**
     * Evaluates OOXML `<mc:AlternateContent>` blocks cleanly without dropping fallback previews
     * (equations, charts, media poster frames) or double-rendering when `<mc:Choice>` already emitted content.
     */
    private fun parseAlternateContent(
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
        nestingDepth: Int,
        skipPlaceholders: Boolean,
    ) {
        val acDepth = p.depth
        var choiceRendered = false
        while (true) {
            val ev = p.next()
            if (ev == XmlPullParser.END_DOCUMENT || (ev == XmlPullParser.END_TAG && p.depth == acDepth)) break
            if (ev != XmlPullParser.START_TAG) continue
            when (p.name) {
                "Choice" -> {
                    val cDepth = p.depth
                    val choiceBuf = StringBuilder()
                    while (true) {
                        val cev = p.next()
                        if (cev == XmlPullParser.END_DOCUMENT || (cev == XmlPullParser.END_TAG && p.depth == cDepth)) break
                        if (cev != XmlPullParser.START_TAG) continue
                        dispatchSlideElement(
                            p, slidePath, slideRels, slideWIn, slideHIn, zip, zipIndex, theme, layoutInfo,
                            presDefaultStyles, mediaStore, groupTransform, slideBg, choiceBuf, nestingDepth, skipPlaceholders,
                        )
                    }
                    if (choiceBuf.isNotEmpty()) {
                        sb.append(choiceBuf)
                        choiceRendered = true
                    }
                }
                "Fallback" -> {
                    if (choiceRendered) {
                        skipElement(p)
                    } else {
                        val fDepth = p.depth
                        while (true) {
                            val fev = p.next()
                            if (fev == XmlPullParser.END_DOCUMENT || (fev == XmlPullParser.END_TAG && p.depth == fDepth)) break
                            if (fev != XmlPullParser.START_TAG) continue
                            dispatchSlideElement(
                                p, slidePath, slideRels, slideWIn, slideHIn, zip, zipIndex, theme, layoutInfo,
                                presDefaultStyles, mediaStore, groupTransform, slideBg, sb, nestingDepth, skipPlaceholders,
                            )
                        }
                    }
                }
            }
        }
    }

    private fun dispatchSlideElement(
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
        nestingDepth: Int,
        skipPlaceholders: Boolean,
    ) {
        when (p.name) {
            "AlternateContent" -> parseAlternateContent(
                p, slidePath, slideRels, slideWIn, slideHIn, zip, zipIndex, theme, layoutInfo,
                presDefaultStyles, mediaStore, groupTransform, slideBg, sb, nestingDepth, skipPlaceholders,
            )
            "sp" -> parseShape(
                p, slidePath, slideRels, slideWIn, slideHIn, zip, zipIndex, theme, layoutInfo,
                presDefaultStyles, mediaStore, groupTransform, slideBg, sb, skipPlaceholders,
            )
            "cxnSp" -> parseConnector(p, slideWIn, slideHIn, theme, groupTransform, sb)
            "pic" -> parsePic(p, slidePath, slideRels, slideWIn, slideHIn, zip, zipIndex, theme, layoutInfo.placeholders, mediaStore, groupTransform, sb, skipPlaceholders)
            "graphicFrame" -> parseTableFrame(p, slideWIn, slideHIn, theme, layoutInfo.txStyles.other, presDefaultStyles, groupTransform, sb)
            "grpSp" -> parseGroupShape(
                p, slidePath, slideRels, slideWIn, slideHIn, zip, zipIndex, theme, layoutInfo,
                presDefaultStyles, mediaStore, groupTransform, slideBg, sb, nestingDepth + 1, skipPlaceholders,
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
    ): SlideParseResult {
        var slideBgFill: FillSpec? = layoutInfo.bgFill
        var slideBgImg: String? = null
        var showMasterSp = true
        var isHiddenSlide = false
        var effTheme = theme
        var ev = p.eventType
        while (ev != XmlPullParser.END_DOCUMENT) {
            if (ev == XmlPullParser.START_TAG) {
                when (p.name) {
                    "sld" -> {
                        val sm = attrAnyNs(p, "showMasterSp")
                        if (sm == "0" || sm.equals("false", ignoreCase = true)) showMasterSp = false
                        val sh = attrAnyNs(p, "show")
                        if (sh == "0" || sh.equals("false", ignoreCase = true)) isHiddenSlide = true
                    }
                    "AlternateContent" -> parseAlternateContent(
                        p, slidePath, slideRels, slideWIn, slideHIn, zip, zipIndex, effTheme,
                        layoutInfo, presDefaultStyles, mediaStore, null, slideBgFill?.primaryColor?.hex, sb,
                        nestingDepth = 0, skipPlaceholders = false,
                    )
                    "Fallback" -> skipElement(p)
                    "overrideClrMapping" -> {
                        val ovr = readClrMapAttrs(p)
                        if (ovr.isNotEmpty()) effTheme = applyColorMap(theme, ovr)
                    }
                    "bg" -> {
                        val (fill, img) = parseBackground(p, slidePath, slideRels, zip, zipIndex, effTheme, mediaStore)
                        if (fill != null) slideBgFill = fill
                        if (img != null) slideBgImg = img
                    }
                    "sp" -> parseShape(
                        p, slidePath, slideRels, slideWIn, slideHIn, zip, zipIndex, effTheme,
                        layoutInfo, presDefaultStyles, mediaStore, null, slideBgFill?.primaryColor?.hex, sb,
                        skipPlaceholders = false,
                    )
                    "cxnSp" -> parseConnector(p, slideWIn, slideHIn, effTheme, null, sb)
                    "pic" -> parsePic(p, slidePath, slideRels, slideWIn, slideHIn, zip, zipIndex, effTheme, layoutInfo.placeholders, mediaStore, null, sb)
                    "graphicFrame" -> parseTableFrame(p, slideWIn, slideHIn, effTheme, layoutInfo.txStyles.other, presDefaultStyles, null, sb)
                    "grpSp" -> parseGroupShape(
                        p, slidePath, slideRels, slideWIn, slideHIn, zip, zipIndex, effTheme,
                        layoutInfo, presDefaultStyles, mediaStore, null, slideBgFill?.primaryColor?.hex, sb,
                        skipPlaceholders = false,
                    )
                }
            }
            ev = p.next()
        }
        return SlideParseResult(slideBgFill, slideBgImg, showMasterSp, isHiddenSlide)
    }

    private fun loadLayoutInfo(
        zip: ZipFile,
        zipIndex: Map<String, ZipEntry>,
        slidePath: String,
        slideRels: Map<String, OoxmlRel>,
        slideWIn: Double,
        slideHIn: Double,
        baseTheme: Map<String, String>,
        presDefaultStyles: Map<Int, LevelStyle>,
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
        val masterInfo = loadMasterInfo(
            zip, zipIndex, layoutPath, layoutRels, slideWIn, slideHIn, baseTheme, presDefaultStyles, mediaStore, masterInfoCache,
        )
        var layoutClrMap: Map<String, String> = masterInfo.clrMap
        var effTheme = applyColorMap(baseTheme, layoutClrMap)

        val map = HashMap<String, PlaceholderInfo>()
        var bgFill: FillSpec? = null
        var bgImg: String? = null
        var showMasterSp = true
        val layoutDecorSb = StringBuilder(512)
        val emptyLayoutForDecor = LayoutInfo(txStyles = masterInfo.txStyles, clrMap = layoutClrMap)

        zip.getInputStream(entry).use { stream ->
            val p = OoxmlHelper.newParser(stream)
            var ev = p.eventType
            while (ev != XmlPullParser.END_DOCUMENT) {
                if (ev == XmlPullParser.START_TAG) {
                    when (p.name) {
                        "sldLayout" -> {
                            val sm = attrAnyNs(p, "showMasterSp")
                            if (sm == "0" || sm.equals("false", ignoreCase = true)) showMasterSp = false
                        }
                        "Fallback" -> skipElement(p)
                        "overrideClrMapping" -> {
                            val ovr = readClrMapAttrs(p)
                            if (ovr.isNotEmpty()) {
                                layoutClrMap = layoutClrMap + ovr
                                effTheme = applyColorMap(baseTheme, layoutClrMap)
                            }
                        }
                        "bg" -> {
                            val (fill, img) = parseBackground(p, layoutPath, layoutRels, zip, zipIndex, effTheme, mediaStore)
                            if (fill != null) bgFill = fill
                            if (img != null) bgImg = img
                        }
                        "sp" -> parseTemplateShapeOrDecor(
                            p, layoutPath, layoutRels, slideWIn, slideHIn, zip, zipIndex, effTheme,
                            emptyLayoutForDecor, presDefaultStyles, mediaStore,
                            (bgFill ?: masterInfo.bgFill)?.primaryColor?.hex, map, layoutDecorSb,
                        )
                        "cxnSp" -> parseConnector(p, slideWIn, slideHIn, effTheme, null, layoutDecorSb)
                        "pic" -> parsePic(p, layoutPath, layoutRels, slideWIn, slideHIn, zip, zipIndex, effTheme, emptyMap(), mediaStore, null, layoutDecorSb, skipPlaceholders = true)
                        "grpSp" -> parseGroupShape(
                            p, layoutPath, layoutRels, slideWIn, slideHIn, zip, zipIndex, effTheme,
                            emptyLayoutForDecor, presDefaultStyles, mediaStore, null,
                            (bgFill ?: masterInfo.bgFill)?.primaryColor?.hex, layoutDecorSb,
                            skipPlaceholders = true,
                        )
                    }
                }
                ev = p.next()
            }
        }

        // First: enrich every layout placeholder (including idx:N entries!) from matching master placeholder by key OR phType!
        for ((k, existing) in HashMap(map)) {
            val masterMatch = masterInfo.placeholders[k]
                ?: existing.phType?.let { masterInfo.placeholders["type:$it"] }
            if (masterMatch != null) {
                map[k] = PlaceholderInfo(
                    phType = existing.phType ?: masterMatch.phType,
                    box = existing.box ?: masterMatch.box,
                    listStyles = mergeLevelMaps(masterMatch.listStyles, existing.listStyles),
                    bodyProps = existing.bodyProps?.mergeOver(masterMatch.bodyProps) ?: masterMatch.bodyProps,
                    prstGeom = existing.prstGeom ?: masterMatch.prstGeom,
                    fillSpec = existing.fillSpec ?: masterMatch.fillSpec,
                    lineSpec = existing.lineSpec ?: masterMatch.lineSpec,
                )
            }
        }
        // Second: bring in any master placeholders not overridden by the layout.
        for ((k, masterPh) in masterInfo.placeholders) {
            if (!map.containsKey(k)) {
                map[k] = masterPh
            }
        }
        if (bgFill == null && bgImg == null) {
            bgFill = masterInfo.bgFill
            bgImg = masterInfo.bgImgUri
        }
        val combinedDecor = buildString {
            if (showMasterSp && masterInfo.decorHtml.isNotEmpty()) append(masterInfo.decorHtml)
            append(layoutDecorSb)
        }
        return LayoutInfo(map, bgFill, bgImg, masterInfo.txStyles, layoutClrMap, combinedDecor).also { cache[layoutPath] = it }
    }

    private fun loadMasterInfo(
        zip: ZipFile,
        zipIndex: Map<String, ZipEntry>,
        layoutPath: String,
        layoutRels: Map<String, OoxmlRel>,
        slideWIn: Double,
        slideHIn: Double,
        baseTheme: Map<String, String>,
        presDefaultStyles: Map<Int, LevelStyle>,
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
        var bgFill: FillSpec? = null
        var bgImg: String? = null
        var clrMap: Map<String, String> = emptyMap()
        var titleStyle: Map<Int, LevelStyle> = emptyMap()
        var bodyStyle: Map<Int, LevelStyle> = emptyMap()
        var otherStyle: Map<Int, LevelStyle> = emptyMap()
        val masterDecorSb = StringBuilder(512)

        // Pass 1: read clrMap and txStyles first so Pass 2 master decorative shapes inherit full styles!
        zip.getInputStream(entry).use { stream ->
            val p = OoxmlHelper.newParser(stream)
            var ev = p.eventType
            var tmpTheme = baseTheme
            while (ev != XmlPullParser.END_DOCUMENT) {
                if (ev == XmlPullParser.START_TAG) {
                    when (p.name) {
                        "clrMap" -> {
                            clrMap = readClrMapAttrs(p)
                            tmpTheme = applyColorMap(baseTheme, clrMap)
                        }
                        "titleStyle" -> titleStyle = parseListStyle(p, tmpTheme)
                        "bodyStyle" -> bodyStyle = parseListStyle(p, tmpTheme)
                        "otherStyle" -> otherStyle = parseListStyle(p, tmpTheme)
                    }
                }
                ev = p.next()
            }
        }
        val effTheme = applyColorMap(baseTheme, clrMap)
        val masterTxStyles = TxStyles(titleStyle, bodyStyle, otherStyle)
        val emptyLayoutForDecor = LayoutInfo(txStyles = masterTxStyles, clrMap = clrMap)

        zip.getInputStream(entry).use { stream ->
            val p = OoxmlHelper.newParser(stream)
            var ev = p.eventType
            while (ev != XmlPullParser.END_DOCUMENT) {
                if (ev == XmlPullParser.START_TAG) {
                    when (p.name) {
                        "Fallback", "txStyles" -> skipElement(p)
                        "bg" -> {
                            val (fill, img) = parseBackground(p, masterPath, masterRels, zip, zipIndex, effTheme, mediaStore)
                            if (fill != null) bgFill = fill
                            if (img != null) bgImg = img
                        }
                        "sp" -> parseTemplateShapeOrDecor(
                            p, masterPath, masterRels, slideWIn, slideHIn, zip, zipIndex, effTheme,
                            emptyLayoutForDecor, presDefaultStyles, mediaStore,
                            bgFill?.primaryColor?.hex, map, masterDecorSb,
                        )
                        "cxnSp" -> parseConnector(p, slideWIn, slideHIn, effTheme, null, masterDecorSb)
                        "pic" -> parsePic(p, masterPath, masterRels, slideWIn, slideHIn, zip, zipIndex, effTheme, emptyMap(), mediaStore, null, masterDecorSb, skipPlaceholders = true)
                        "grpSp" -> parseGroupShape(
                            p, masterPath, masterRels, slideWIn, slideHIn, zip, zipIndex, effTheme,
                            emptyLayoutForDecor, presDefaultStyles, mediaStore, null,
                            bgFill?.primaryColor?.hex, masterDecorSb,
                            skipPlaceholders = true,
                        )
                    }
                }
                ev = p.next()
            }
        }
        return LayoutInfo(
            placeholders = map,
            bgFill = bgFill,
            bgImgUri = bgImg,
            txStyles = TxStyles(titleStyle, bodyStyle, otherStyle),
            clrMap = clrMap,
            decorHtml = masterDecorSb.toString(),
        ).also { cache[masterPath] = it }
    }

    /**
     * Parses a `<p:sp>` inside a Slide Master or Slide Layout:
     * - If it has `<p:ph>`, records its geometry/bodyPr/listStyles into [outPh] (never draws prompt text!).
     * - If it does NOT have `<p:ph>` (decorative header bar, card, sidebar, badge), renders it into [decorSb].
     */
    private fun parseTemplateShapeOrDecor(
        p: XmlPullParser,
        partPath: String,
        partRels: Map<String, OoxmlRel>,
        slideWIn: Double,
        slideHIn: Double,
        zip: ZipFile,
        zipIndex: Map<String, ZipEntry>,
        theme: Map<String, String>,
        layoutInfo: LayoutInfo,
        presDefaultStyles: Map<Int, LevelStyle>,
        mediaStore: OoxmlMediaStore,
        slideBgHex: String?,
        outPh: MutableMap<String, PlaceholderInfo>,
        decorSb: StringBuilder,
    ) {
        val spDepth = p.depth
        var hasPh = false
        var phType: String? = null
        var phIdx: String? = null
        var box: Box? = null
        var lstStyles: Map<Int, LevelStyle> = emptyMap()
        var bodyProps: BodyProps? = null
        var prstGeom: String? = null
        var fillSpec: FillSpec? = null
        var fillImgUri: String? = null
        var fillCrop = CropRect()
        var lineSpec: LineSpec? = null
        var noFill = false
        var noLine = false
        var styleFill: FillSpec? = null
        var styleLine: LineSpec? = null
        var styleFontHex: String? = null
        val parasSb = StringBuilder()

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
                "spPr" -> {
                    val prDepth = p.depth
                    while (true) {
                        val bev = p.next()
                        if (bev == XmlPullParser.END_DOCUMENT || (bev == XmlPullParser.END_TAG && p.depth == prDepth)) break
                        if (bev != XmlPullParser.START_TAG) continue
                        when (p.name) {
                            "xfrm" -> if (box == null) box = readBox(p, allowZeroDim = true)
                            "prstGeom" -> prstGeom = attrAnyNs(p, "prst") ?: prstGeom
                            "noFill" -> if (p.depth == prDepth + 1) noFill = true
                            "solidFill" -> if (p.depth == prDepth + 1) {
                                readColorFromContainer(p, theme)?.let { fillSpec = FillSpec(it.toCss(), it) }
                            }
                            "gradFill" -> if (p.depth == prDepth + 1 && fillSpec == null) {
                                fillSpec = readGradientFill(p, theme)
                            }
                            "blipFill" -> if (p.depth == prDepth + 1) {
                                val (uri, crop) = readBlipFill(p, partPath, partRels, zip, zipIndex, mediaStore)
                                if (uri != null) {
                                    fillImgUri = uri
                                    fillCrop = crop
                                }
                            }
                            "ln" -> if (p.depth == prDepth + 1) {
                                val ln = readLineSpec(p, theme)
                                if (ln == null) noLine = true else lineSpec = ln
                            }
                            else -> skipElement(p)
                        }
                    }
                }
                "style" -> {
                    val stDepth = p.depth
                    while (true) {
                        val bev = p.next()
                        if (bev == XmlPullParser.END_DOCUMENT || (bev == XmlPullParser.END_TAG && p.depth == stDepth)) break
                        if (bev != XmlPullParser.START_TAG) continue
                        when (p.name) {
                            "fillRef" -> {
                                val idx = attrAnyNs(p, "idx")?.toIntOrNull() ?: 0
                                val c = readColorFromContainer(p, theme)
                                if (idx > 0 && c != null) styleFill = FillSpec(c.toCss(), c)
                            }
                            "lnRef" -> {
                                val idx = attrAnyNs(p, "idx")?.toIntOrNull() ?: 0
                                val c = readColorFromContainer(p, theme)
                                if (idx > 0 && c != null) styleLine = LineSpec(c, 0.014)
                            }
                            "fontRef" -> styleFontHex = readColorFromContainer(p, theme)?.hex ?: styleFontHex
                            else -> skipElement(p)
                        }
                    }
                }
                "txBody" -> {
                    if (hasPh) {
                        val tbDepth = p.depth
                        while (true) {
                            val tev = p.next()
                            if (tev == XmlPullParser.END_DOCUMENT || (tev == XmlPullParser.END_TAG && p.depth == tbDepth)) break
                            if (tev != XmlPullParser.START_TAG) continue
                            when (p.name) {
                                "bodyPr" -> bodyProps = parseBodyPr(p)
                                "lstStyle" -> lstStyles = parseListStyle(p, theme)
                                else -> skipElement(p)
                            }
                        }
                    } else {
                        val effFill = if (noFill) null else (fillSpec ?: styleFill)
                        val bgForContrast = effFill?.primaryColor?.hex ?: slideBgHex
                        val defTextHex = styleFontHex
                            ?: if (isDarkHexColor(bgForContrast)) "f8fafc" else (theme["tx1"] ?: "0f172a")
                        bodyProps = parseTxBody(
                            p = p,
                            phType = null,
                            slideWIn = slideWIn,
                            theme = theme,
                            inheritedStyles = mergeLevelMaps(presDefaultStyles, layoutInfo.txStyles.other),
                            inheritedBodyProps = null,
                            defaultTextHex = defTextHex,
                            groupFontScale = 1.0,
                            out = parasSb,
                        )
                    }
                }
            }
        }

        val effFill = if (noFill) null else (fillSpec ?: styleFill)
        val effLine = if (noLine) null else (lineSpec ?: styleLine)
        if (hasPh) {
            val effectiveType = phType ?: "body"
            val info = PlaceholderInfo(
                phType = effectiveType,
                box = box,
                listStyles = lstStyles,
                bodyProps = bodyProps,
                prstGeom = prstGeom,
                fillSpec = effFill,
                lineSpec = effLine,
            )
            if (!phIdx.isNullOrEmpty()) outPh["idx:$phIdx"] = info
            outPh.putIfAbsent("type:$effectiveType", info)
            if (effectiveType == "obj") outPh.putIfAbsent("type:body", info)
            if (effectiveType == "body") outPh.putIfAbsent("type:obj", info)
            return
        }

        // Non-placeholder decorative master/layout shape -> emit into decorSb behind slide content!
        val effImg = if (noFill) null else fillImgUri
        val b = box ?: return
        if (effFill == null && effImg == null && effLine == null && parasSb.isEmpty()) return
        emitShapeDiv(
            b = b,
            slideWIn = slideWIn,
            slideHIn = slideHIn,
            effPhType = null,
            bodyProps = bodyProps ?: BodyProps(),
            effectiveFill = effFill,
            effectiveImg = effImg,
            fillCrop = fillCrop,
            effectiveLine = effLine,
            prstGeom = prstGeom,
            paragraphsHtml = parasSb,
            sb = decorSb,
        )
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
        var buFont: String? = null
        var buNone: Boolean? = null
        var buAutoNum: Boolean? = null
        var spcBefPt: Double? = null
        var spcAftPt: Double? = null
        var lnSpcFactor: Double? = null

        while (true) {
            val ev = p.next()
            if (ev == XmlPullParser.END_DOCUMENT || (ev == XmlPullParser.END_TAG && p.depth == prDepth)) break
            if (ev != XmlPullParser.START_TAG) continue
            when (p.name) {
                "buNone" -> buNone = true
                "buFont" -> buFont = attrAnyNs(p, "typeface") ?: buFont
                "buChar" -> {
                    buNone = false
                    buChar = attrAnyNs(p, "char")
                }
                "buAutoNum" -> {
                    buNone = false
                    buAutoNum = true
                }
                "spcBef" -> spcBefPt = readSpacing(p, fontSizePt ?: 18.0)
                "spcAft" -> spcAftPt = readSpacing(p, fontSizePt ?: 18.0)
                "lnSpc" -> lnSpcFactor = readLineSpacingFactor(p, fontSizePt ?: 18.0)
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
                            colorHex = readColorFromContainer(p, theme)?.hex ?: colorHex
                        }
                    }
                }
            }
        }
        return LevelStyle(
            fontSizePt, bold, italic, colorHex, align, marLIn, indentIn, buChar, buFont, buNone, buAutoNum,
            spcBefPt, spcAftPt, lnSpcFactor,
        )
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
    ): Pair<FillSpec?, String?> {
        val bgDepth = p.depth
        var fill: FillSpec? = null
        var imgUri: String? = null
        while (true) {
            val ev = p.next()
            if (ev == XmlPullParser.END_DOCUMENT || (ev == XmlPullParser.END_TAG && p.depth == bgDepth)) break
            if (ev != XmlPullParser.START_TAG) continue
            when (p.name) {
                "solidFill", "bgRef" -> readColorFromContainer(p, theme)?.let { fill = FillSpec(it.toCss(), it) }
                "gradFill" -> if (fill == null) fill = readGradientFill(p, theme)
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
        return fill to imgUri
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
        skipPlaceholders: Boolean = false,
    ) {
        if (nestingDepth >= MAX_GROUP_DEPTH) {
            skipElement(p)
            return
        }
        val gDepth = p.depth
        var composedTransform: GroupTransform? = parentTransform
        var isHiddenGroup = false
        while (true) {
            val ev = p.next()
            if (ev == XmlPullParser.END_DOCUMENT || (ev == XmlPullParser.END_TAG && p.depth == gDepth)) break
            if (ev != XmlPullParser.START_TAG) continue
            when (p.name) {
                "cNvPr" -> if (p.depth == gDepth + 2 && isAttrTrue(attrAnyNs(p, "hidden"))) isHiddenGroup = true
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
                "AlternateContent" -> if (isHiddenGroup) skipElement(p) else parseAlternateContent(
                    p, slidePath, slideRels, slideWIn, slideHIn, zip, zipIndex, theme, layoutInfo,
                    presDefaultStyles, mediaStore, composedTransform, slideBg, sb, nestingDepth, skipPlaceholders,
                )
                "Fallback" -> skipElement(p)
                "sp" -> if (isHiddenGroup) skipElement(p) else parseShape(
                    p, slidePath, slideRels, slideWIn, slideHIn, zip, zipIndex, theme, layoutInfo,
                    presDefaultStyles, mediaStore, composedTransform, slideBg, sb, skipPlaceholders,
                )
                "cxnSp" -> if (isHiddenGroup) skipElement(p) else parseConnector(p, slideWIn, slideHIn, theme, composedTransform, sb)
                "pic" -> if (isHiddenGroup) skipElement(p) else parsePic(p, slidePath, slideRels, slideWIn, slideHIn, zip, zipIndex, theme, layoutInfo.placeholders, mediaStore, composedTransform, sb, skipPlaceholders)
                "graphicFrame" -> if (isHiddenGroup) skipElement(p) else parseTableFrame(p, slideWIn, slideHIn, theme, layoutInfo.txStyles.other, presDefaultStyles, composedTransform, sb)
                "grpSp" -> if (isHiddenGroup) skipElement(p) else parseGroupShape(
                    p, slidePath, slideRels, slideWIn, slideHIn, zip, zipIndex, theme, layoutInfo,
                    presDefaultStyles, mediaStore, composedTransform, slideBg, sb, nestingDepth + 1, skipPlaceholders,
                )
            }
        }
    }

    private fun parseConnector(
        p: XmlPullParser,
        slideWIn: Double,
        slideHIn: Double,
        theme: Map<String, String>,
        groupTransform: GroupTransform?,
        sb: StringBuilder,
    ) {
        val cDepth = p.depth
        var isHidden = false
        var box: Box? = null
        var lineSpec: LineSpec? = null
        var styleLine: LineSpec? = null
        while (true) {
            val ev = p.next()
            if (ev == XmlPullParser.END_DOCUMENT || (ev == XmlPullParser.END_TAG && p.depth == cDepth)) break
            if (ev != XmlPullParser.START_TAG) continue
            when (p.name) {
                "cNvPr" -> if (p.depth == cDepth + 2 && isAttrTrue(attrAnyNs(p, "hidden"))) isHidden = true
                "spPr" -> {
                    val prDepth = p.depth
                    while (true) {
                        val sev = p.next()
                        if (sev == XmlPullParser.END_DOCUMENT || (sev == XmlPullParser.END_TAG && p.depth == prDepth)) break
                        if (sev != XmlPullParser.START_TAG) continue
                        when (p.name) {
                            "xfrm" -> box = readBox(p, allowZeroDim = true)
                            "ln" -> if (p.depth == prDepth + 1) lineSpec = readLineSpec(p, theme)
                            else -> skipElement(p)
                        }
                    }
                }
                "style" -> {
                    val stDepth = p.depth
                    while (true) {
                        val sev = p.next()
                        if (sev == XmlPullParser.END_DOCUMENT || (sev == XmlPullParser.END_TAG && p.depth == stDepth)) break
                        if (sev == XmlPullParser.START_TAG && p.name == "lnRef") {
                            val idx = attrAnyNs(p, "idx")?.toIntOrNull() ?: 0
                            val c = readColorFromContainer(p, theme)
                            if (idx > 0 && c != null) styleLine = LineSpec(c, 0.014)
                        }
                    }
                }
            }
        }
        if (isHidden) return
        val rawBox = box ?: return
        val line = lineSpec ?: styleLine ?: return
        val b = groupTransform?.map(rawBox) ?: rawBox
        emitConnectorSvg(b, slideWIn, slideHIn, line, sb)
    }

    private fun emitConnectorSvg(
        b: Box,
        slideWIn: Double,
        slideHIn: Double,
        line: LineSpec,
        sb: StringBuilder,
    ) {
        val isHoriz = b.hIn <= 0.02
        val isVert = b.wIn <= 0.02
        if (isHoriz && isVert) return

        val strokePx = ((line.widthIn / slideWIn) * 100.0).coerceIn(0.12, 1.8)
        val leftPct = (b.xIn / slideWIn) * 100.0
        val topPct = (b.yIn / slideHIn) * 100.0
        val wPct = (b.wIn / slideWIn).coerceAtLeast(0.002) * 100.0
        val hPct = (b.hIn / slideHIn).coerceAtLeast(0.002) * 100.0

        val x1 = if (b.flipH) "100" else "0"
        val x2 = if (b.flipH) "0" else "100"
        val y1 = if (isHoriz) "50" else if (b.flipV) "100" else "0"
        val y2 = if (isHoriz) "50" else if (b.flipV) "0" else "100"
        val sx1 = if (isVert) "50" else x1
        val sx2 = if (isVert) "50" else x2

        sb.append("<svg class=\"cxn-svg\" viewBox=\"0 0 100 100\" preserveAspectRatio=\"none\" style=\"left:")
            .append(fmt(leftPct)).append("%;top:").append(fmt(topPct)).append("%;width:")
            .append(fmt(wPct)).append("%;height:").append(fmt(hPct)).append("%;")
        if (abs(b.rotDeg) > 0.5) sb.append("transform:rotate(").append(fmt(b.rotDeg)).append("deg);")
        sb.append("\"><line x1=\"").append(sx1).append("\" y1=\"").append(y1)
            .append("\" x2=\"").append(sx2).append("\" y2=\"").append(y2)
            .append("\" stroke=\"").append(line.color.toCss())
            .append("\" stroke-width=\"").append(fmt(strokePx)).append("cqw\" vector-effect=\"non-scaling-stroke\"")
        if (line.dashed) sb.append(" stroke-dasharray=\"6 4\"")
        sb.append("/></svg>")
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
        skipPlaceholders: Boolean = false,
    ) {
        val spDepth = p.depth
        var isHidden = false
        var hasPh = false
        var phType: String? = null
        var phIdx: String? = null
        var box: Box? = null
        var prstGeom: String? = null
        var fillSpec: FillSpec? = null
        var fillImgUri: String? = null
        var fillCrop = CropRect()
        var lineSpec: LineSpec? = null
        var noFill = false
        var noLine = false
        var styleFill: FillSpec? = null
        var styleLine: LineSpec? = null
        var styleFontCol: String? = null
        var bodyProps = BodyProps()
        val paragraphsHtml = StringBuilder()

        while (true) {
            val ev = p.next()
            if (ev == XmlPullParser.END_DOCUMENT || (ev == XmlPullParser.END_TAG && p.depth == spDepth)) break
            if (ev != XmlPullParser.START_TAG) continue
            when (p.name) {
                "cNvPr" -> if (p.depth == spDepth + 2 && isAttrTrue(attrAnyNs(p, "hidden"))) isHidden = true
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
                            "xfrm" -> box = readBox(p, allowZeroDim = true)
                            "prstGeom" -> prstGeom = attrAnyNs(p, "prst") ?: prstGeom
                            "noFill" -> if (p.depth == prDepth + 1) noFill = true
                            "solidFill" -> if (p.depth == prDepth + 1) {
                                readColorFromContainer(p, theme)?.let { fillSpec = FillSpec(it.toCss(), it) }
                            }
                            "gradFill" -> if (p.depth == prDepth + 1 && fillSpec == null) {
                                fillSpec = readGradientFill(p, theme)
                            }
                            "blipFill" -> if (p.depth == prDepth + 1) {
                                val (uri, crop) = readBlipFill(p, slidePath, slideRels, zip, zipIndex, mediaStore)
                                if (uri != null) {
                                    fillImgUri = uri
                                    fillCrop = crop
                                }
                            }
                            "ln" -> if (p.depth == prDepth + 1) {
                                val ln = readLineSpec(p, theme)
                                if (ln == null) noLine = true else lineSpec = ln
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
                                if (idx > 0 && c != null) styleFill = FillSpec(c.toCss(), c)
                            }
                            "lnRef" -> {
                                val idx = attrAnyNs(p, "idx")?.toIntOrNull() ?: 0
                                val c = readColorFromContainer(p, theme)
                                if (idx > 0 && c != null) styleLine = LineSpec(c, 0.014)
                            }
                            "fontRef" -> {
                                styleFontCol = readColorFromContainer(p, theme)?.hex ?: styleFontCol
                            }
                            else -> skipElement(p)
                        }
                    }
                }
                "txBody" -> {
                    if (skipPlaceholders && hasPh) {
                        skipElement(p)
                        continue
                    }
                    val inheritedPh = phIdx?.let { layoutInfo.placeholders["idx:$it"] }
                        ?: phType?.let { layoutInfo.placeholders["type:$it"] }
                        ?: if (hasPh) layoutInfo.placeholders["type:body"] else null
                    val effPhType = if (hasPh) (phType ?: inheritedPh?.phType ?: "body") else null
                    val masterLevelMap = when (effPhType) {
                        "title", "ctrTitle" -> layoutInfo.txStyles.title
                        "body", "obj", "subTitle" -> layoutInfo.txStyles.body
                        else -> layoutInfo.txStyles.other
                    }
                    val inheritedStyles = mergeLevelMaps(
                        mergeLevelMaps(presDefaultStyles, masterLevelMap),
                        inheritedPh?.listStyles ?: emptyMap(),
                    )
                    val effectiveFill = if (noFill) null else (fillSpec ?: styleFill ?: inheritedPh?.fillSpec)
                    val bgForContrast = effectiveFill?.primaryColor?.takeIf { it.alpha >= 0.45 }?.hex ?: slideBg
                    val defaultTextHex = styleFontCol
                        ?: if (isDarkHexColor(bgForContrast)) "f8fafc" else (theme["tx1"] ?: "0f172a")
                    bodyProps = parseTxBody(
                        p = p,
                        phType = effPhType,
                        slideWIn = slideWIn,
                        theme = theme,
                        inheritedStyles = inheritedStyles,
                        inheritedBodyProps = inheritedPh?.bodyProps,
                        defaultTextHex = defaultTextHex,
                        groupFontScale = groupTransform?.fontScaleFactor() ?: 1.0,
                        out = paragraphsHtml,
                    )
                }
            }
        }

        if (isHidden || (skipPlaceholders && hasPh)) return

        val inheritedPh = phIdx?.let { layoutInfo.placeholders["idx:$it"] }
            ?: phType?.let { layoutInfo.placeholders["type:$it"] }
            ?: if (hasPh) layoutInfo.placeholders["type:body"] else null
        val effectiveFill = if (noFill) null else (fillSpec ?: styleFill ?: inheritedPh?.fillSpec)
        val effectiveImg = if (noFill) null else fillImgUri
        val effectiveLine = if (noLine) null else (lineSpec ?: styleLine ?: inheritedPh?.lineSpec)
        if (paragraphsHtml.isEmpty() && effectiveFill == null && effectiveImg.isNullOrEmpty() && effectiveLine == null) return
        val effPhType = if (hasPh) (phType ?: inheritedPh?.phType ?: "body") else null
        if (box == null && inheritedPh?.box == null && !hasPh && paragraphsHtml.isEmpty()) return
        val rawBox = box ?: inheritedPh?.box ?: when (effPhType) {
            "title", "ctrTitle" -> Box(0.5, 0.35, slideWIn - 1.0, slideHIn * 0.16)
            "subTitle" -> Box(0.8, slideHIn * 0.32, slideWIn - 1.6, slideHIn * 0.18)
            "ftr", "dt", "sldNum" -> Box(0.5, slideHIn - 0.52, slideWIn - 1.0, 0.42)
            else -> Box(0.5, slideHIn * 0.22, slideWIn - 1.0, slideHIn * 0.66)
        }
        val b = groupTransform?.map(rawBox) ?: rawBox
        val effBodyProps = bodyProps.mergeOver(inheritedPh?.bodyProps)
        emitShapeDiv(
            b = b,
            slideWIn = slideWIn,
            slideHIn = slideHIn,
            effPhType = effPhType,
            bodyProps = effBodyProps,
            effectiveFill = effectiveFill,
            effectiveImg = effectiveImg,
            fillCrop = fillCrop,
            effectiveLine = effectiveLine,
            prstGeom = prstGeom ?: inheritedPh?.prstGeom,
            paragraphsHtml = paragraphsHtml,
            sb = sb,
        )
    }

    private fun emitShapeDiv(
        b: Box,
        slideWIn: Double,
        slideHIn: Double,
        effPhType: String?,
        bodyProps: BodyProps,
        effectiveFill: FillSpec?,
        effectiveImg: String?,
        fillCrop: CropRect,
        effectiveLine: LineSpec?,
        prstGeom: String?,
        paragraphsHtml: StringBuilder,
        sb: StringBuilder,
    ) {
        val leftPct = (b.xIn / slideWIn) * 100.0
        val topPct = (b.yIn / slideHIn) * 100.0
        val minWFrac = if (paragraphsHtml.isNotEmpty()) 0.015 else 0.0015
        val minHFrac = if (paragraphsHtml.isNotEmpty()) 0.015 else 0.0015
        val wPct = (b.wIn / slideWIn).coerceAtLeast(minWFrac) * 100.0
        val hPct = (b.hIn / slideHIn).coerceAtLeast(minHFrac) * 100.0

        val effAnchor = bodyProps.anchor
            ?: if (effPhType == "title" || effPhType == "ctrTitle") "ctr" else "t"
        val anchorClass = when (effAnchor) {
            "ctr" -> " sp-ctr"
            "b" -> " sp-bot"
            else -> ""
        }
        if ((prstGeom == "line" || prstGeom == "straightConnector1") &&
            effectiveFill == null && effectiveImg.isNullOrEmpty() && paragraphsHtml.isEmpty() && effectiveLine != null
        ) {
            emitConnectorSvg(b, slideWIn, slideHIn, effectiveLine, sb)
            return
        }

        val spClass = when {
            effectiveFill == null -> "sp$anchorClass"
            effectiveFill.primaryColor?.isOpaqueDark == true -> "sp sp-dark-fill$anchorClass"
            effectiveFill.primaryColor?.isOpaqueAccent == true -> "sp sp-accent-fill$anchorClass"
            (effectiveFill.primaryColor?.alpha ?: 1.0) >= 0.85 -> "sp sp-light-fill$anchorClass"
            else -> "sp$anchorClass"
        }

        // Convert bodyPr insets (PowerPoint defaults: 0.10in H, 0.05in V) to cqw proportional to slide width
        val padT = (((bodyProps.tInsIn ?: 0.05) / slideWIn) * 100.0).coerceIn(0.0, 4.0)
        val padR = (((bodyProps.rInsIn ?: 0.10) / slideWIn) * 100.0).coerceIn(0.0, 5.0)
        val padB = (((bodyProps.bInsIn ?: 0.05) / slideWIn) * 100.0).coerceIn(0.0, 4.0)
        val padL = (((bodyProps.lInsIn ?: 0.10) / slideWIn) * 100.0).coerceIn(0.0, 5.0)

        val borderRadiusCss = radiusForPresetGeom(prstGeom)
        val transformCss = buildTransformCss(b.rotDeg, b.flipH && paragraphsHtml.isEmpty(), b.flipV && paragraphsHtml.isEmpty())

        sb.append("<div class=\"").append(spClass).append("\" style=\"left:").append(fmt(leftPct))
            .append("%;top:").append(fmt(topPct)).append("%;width:").append(fmt(wPct))
            .append("%;height:").append(fmt(hPct)).append("%;")
        if (paragraphsHtml.isNotEmpty()) {
            sb.append("padding:").append(fmt(padT)).append("cqw ").append(fmt(padR)).append("cqw ")
                .append(fmt(padB)).append("cqw ").append(fmt(padL)).append("cqw;")
        }
        if (effectiveFill != null) {
            sb.append("background:").append(effectiveFill.cssBackground).append(';')
        }
        if (effectiveLine != null) {
            val lw = ((effectiveLine.widthIn / slideWIn) * 100.0).coerceIn(0.08, 1.2)
            val lStyle = if (effectiveLine.dashed) "dashed" else "solid"
            sb.append("border:").append(fmt(lw)).append("cqw ").append(lStyle).append(' ')
                .append(effectiveLine.color.toCss()).append(';')
        }
        if (borderRadiusCss != null) {
            sb.append("border-radius:").append(borderRadiusCss).append(';')
        }
        if (!effectiveImg.isNullOrEmpty()) {
            sb.append("overflow:hidden;")
        }
        if (transformCss.isNotEmpty()) {
            sb.append("transform:").append(transformCss).append(';')
        }
        sb.append("\">")
        if (!effectiveImg.isNullOrEmpty()) {
            emitCroppedImg(effectiveImg, fillCrop, zZero = true, sb = sb)
        }
        if (paragraphsHtml.isNotEmpty()) {
            sb.append("<div class=\"sp-content\" style=\"position:relative;z-index:1;\">").append(paragraphsHtml).append("</div>")
        }
        sb.append("</div>")
    }

    private fun radiusForPresetGeom(prst: String?): String? =
        when (prst) {
            "ellipse" -> "50%"
            "roundRect", "snip1Rect", "snip2SameRect", "round1Rect", "round2SameRect" -> "0.8cqw"
            "flowChartTerminator" -> "999px"
            else -> null
        }

    private fun buildTransformCss(rotDeg: Double, flipH: Boolean, flipV: Boolean): String {
        val parts = ArrayList<String>(3)
        if (abs(rotDeg) > 0.5) parts.add("rotate(${fmt(rotDeg)}deg)")
        if (flipH) parts.add("scaleX(-1)")
        if (flipV) parts.add("scaleY(-1)")
        return parts.joinToString(" ")
    }

    private fun emitCroppedImg(
        uri: String,
        crop: CropRect,
        zZero: Boolean,
        sb: StringBuilder,
        fitMode: String = "fill",
    ) {
        sb.append("<img loading=\"lazy\" src=\"").append(uri).append("\" style=\"position:absolute;")
        if (crop.hasCrop) {
            val visW = (1.0 - crop.l - crop.r).coerceAtLeast(0.02)
            val visH = (1.0 - crop.t - crop.b).coerceAtLeast(0.02)
            val imgLeft = -(crop.l / visW) * 100.0
            val imgTop = -(crop.t / visH) * 100.0
            val imgW = (1.0 / visW) * 100.0
            val imgH = (1.0 / visH) * 100.0
            sb.append("left:").append(fmt(imgLeft)).append("%;top:").append(fmt(imgTop))
                .append("%;width:").append(fmt(imgW)).append("%;height:").append(fmt(imgH))
                .append("%;object-fit:fill;")
        } else {
            sb.append("top:0;right:0;bottom:0;left:0;width:100%;height:100%;object-fit:").append(fitMode).append(';')
        }
        if (zZero) sb.append("z-index:0;")
        sb.append("\"/>")
    }

    private fun readBlipFill(
        p: XmlPullParser,
        partPath: String,
        partRels: Map<String, OoxmlRel>,
        zip: ZipFile,
        zipIndex: Map<String, ZipEntry>,
        mediaStore: OoxmlMediaStore,
    ): Pair<String?, CropRect> {
        val bfDepth = p.depth
        var imgUri: String? = null
        var crop = CropRect()
        while (true) {
            val ev = p.next()
            if (ev == XmlPullParser.END_DOCUMENT || (ev == XmlPullParser.END_TAG && p.depth == bfDepth)) break
            if (ev != XmlPullParser.START_TAG) continue
            when (p.name) {
                "blip", "svgBlip" -> {
                    val rId = relIdAttr(p, "embed") ?: attrAnyNs(p, "embed") ?: relIdAttr(p, "link")
                    val rel = if (!rId.isNullOrEmpty()) partRels[rId] else null
                    if (rel != null && !rel.target.startsWith("http://", ignoreCase = true) && !rel.target.startsWith("https://", ignoreCase = true)) {
                        val zp = OoxmlHelper.resolveZipPath(partPath, rel.target)
                        val resolved = OoxmlHelper.getMediaAssetUrl(zip, zp, mediaStore, zipIndex)
                        if (resolved != null && (imgUri == null || p.name == "blip")) {
                            imgUri = resolved
                        }
                    }
                }
                "srcRect" -> {
                    val l = ((finiteDouble(attrAnyNs(p, "l")) ?: 0.0) / 100000.0).coerceIn(-0.5, 0.95)
                    val t = ((finiteDouble(attrAnyNs(p, "t")) ?: 0.0) / 100000.0).coerceIn(-0.5, 0.95)
                    val r = ((finiteDouble(attrAnyNs(p, "r")) ?: 0.0) / 100000.0).coerceIn(-0.5, 0.95)
                    val b = ((finiteDouble(attrAnyNs(p, "b")) ?: 0.0) / 100000.0).coerceIn(-0.5, 0.95)
                    crop = CropRect(l, t, r, b)
                }
            }
        }
        return imgUri to crop
    }

    private fun readLineSpec(p: XmlPullParser, theme: Map<String, String>): LineSpec? {
        val lnDepth = p.depth
        val wIn = ((finiteDouble(attrAnyNs(p, "w")) ?: 12700.0) / EMU_PER_INCH).coerceIn(0.005, 0.25)
        var col: ColorSpec? = null
        var noFill = false
        var dashed = false
        while (true) {
            val ev = p.next()
            if (ev == XmlPullParser.END_DOCUMENT || (ev == XmlPullParser.END_TAG && p.depth == lnDepth)) break
            if (ev != XmlPullParser.START_TAG) continue
            when (p.name) {
                "noFill" -> noFill = true
                "solidFill" -> col = readColorFromContainer(p, theme) ?: col
                "prstDash" -> {
                    val v = attrAnyNs(p, "val")
                    if (v != null && v != "solid") dashed = true
                }
            }
        }
        if (noFill || col == null) return null
        return LineSpec(col, wIn, dashed)
    }

    private fun parseBodyPr(p: XmlPullParser): BodyProps {
        val bpDepth = p.depth
        val anchor = attrAnyNs(p, "anchor")
        val lIns = finiteDouble(attrAnyNs(p, "lIns"))?.let { it / EMU_PER_INCH }
        val rIns = finiteDouble(attrAnyNs(p, "rIns"))?.let { it / EMU_PER_INCH }
        val tIns = finiteDouble(attrAnyNs(p, "tIns"))?.let { it / EMU_PER_INCH }
        val bIns = finiteDouble(attrAnyNs(p, "bIns"))?.let { it / EMU_PER_INCH }
        val noWrap = attrAnyNs(p, "wrap") == "none"
        val anchorCtr = attrAnyNs(p, "anchorCtr").let { it == "1" || it.equals("true", ignoreCase = true) }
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
        return BodyProps(anchor, lIns, rIns, tIns, bIns, fontScale, lnSpcReduction, noWrap, anchorCtr, hasBodyPr = true)
    }

    private fun isMonospaceTypeface(face: String?): Boolean {
        if (face.isNullOrBlank()) return false
        val low = face.lowercase(Locale.ROOT)
        return low.contains("mono") || low.contains("courier") || low.contains("consolas") ||
            low.contains("menlo") || low.contains("fira code") || low.contains("jetbrains")
    }

    /**
     * Maps Microsoft proprietary Wingdings/Symbol bullet characters (missing on Android)
     * to crisp standard Unicode equivalents so real PowerPoint bullet lists never show garbled letters.
     */
    internal fun normalizeBulletGlyph(rawChar: String?, fontFace: String?): String? {
        if (rawChar.isNullOrEmpty()) return null
        val face = fontFace?.lowercase(Locale.ROOT) ?: ""
        val isSymbolFont = face.contains("wingding") || face.contains("webding") || face == "symbol"
        val ch = rawChar[0]
        if (isSymbolFont) {
            return when (ch) {
                'l', '•', '', '' -> "•"
                'n', '§', '', '' -> "▪"
                'o', 'q', '', '' -> "▫"
                'u', 'v', '', '' -> "❖"
                'ü', '' -> "✓"
                'Ø', 'à', 'è', 'Þ', '', '', '' -> "➔"
                '–', '-', '' -> "–"
                else -> if (ch.code in 0xF000..0xF0FF || ch.isLetter()) "•" else rawChar
            }
        }
        // Private-Use-Area symbol codepoints even when buFont is inherited/omitted
        return when (ch) {
            '', '' -> "•"
            '', '' -> "▪"
            '', '' -> "▫"
            '', '' -> "❖"
            '' -> "✓"
            '', '' -> "➔"
            else -> rawChar
        }
    }

    private fun parseTxBody(
        p: XmlPullParser,
        phType: String?,
        slideWIn: Double,
        theme: Map<String, String>,
        inheritedStyles: Map<Int, LevelStyle>,
        inheritedBodyProps: BodyProps?,
        defaultTextHex: String,
        groupFontScale: Double,
        out: StringBuilder,
    ): BodyProps {
        val tbDepth = p.depth
        var bodyProps = inheritedBodyProps ?: BodyProps()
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
                    bodyProps = parseBodyPr(p).mergeOver(inheritedBodyProps)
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
            var explicitIndentIn: Double? = null
            var explicitNoBullet: Boolean? = null
            var explicitBuChar: String? = null
            var explicitBuFont: String? = null
            var explicitAutoNum = false
            var pDefSz: Double? = null
            var pDefBold: Boolean? = null
            var pDefItalic: Boolean? = null
            var pDefCol: String? = null
            var spcBefPt: Double? = null
            var spcAftPt: Double? = null
            var lnSpcFactor: Double? = null
            val runs = StringBuilder()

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
                        finiteDouble(attrAnyNs(p, "indent"))?.let { explicitIndentIn = it / EMU_PER_INCH }
                        val refPt = pDefSz ?: resolveLevel().fontSizePt ?: fallbackPtBase
                        val prDepth = p.depth
                        while (true) {
                            val bev = p.next()
                            if (bev == XmlPullParser.END_DOCUMENT || (bev == XmlPullParser.END_TAG && p.depth == prDepth)) break
                            if (bev != XmlPullParser.START_TAG) continue
                            when (p.name) {
                                "buNone" -> explicitNoBullet = true
                                "buFont" -> explicitBuFont = attrAnyNs(p, "typeface") ?: explicitBuFont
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
                                "spcBef" -> spcBefPt = readSpacing(p, refPt)
                                "spcAft" -> spcAftPt = readSpacing(p, refPt)
                                "lnSpc" -> lnSpcFactor = readLineSpacingFactor(p, refPt)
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
                                            pDefCol = readColorFromContainer(p, theme)?.hex ?: pDefCol
                                        }
                                    }
                                }
                            }
                        }
                    }
                    "endParaRPr" -> {
                        if (pDefSz == null) {
                            finiteDouble(attrAnyNs(p, "sz"))?.let { pDefSz = it / 100.0 }
                        }
                        skipElement(p)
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
                        var mono = false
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
                                        if (cev == XmlPullParser.START_TAG && p.depth == rprDepth + 1) {
                                            when (p.name) {
                                                "solidFill" -> col = readColorFromContainer(p, theme)?.hex ?: col
                                                "latin" -> if (isMonospaceTypeface(attrAnyNs(p, "typeface"))) mono = true
                                            }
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
                            val cls = when {
                                baseClass.isEmpty() -> scriptClass
                                scriptClass.isEmpty() -> baseClass
                                else -> "$baseClass $scriptClass"
                            }
                            val darkVar = if (isAccent) "--dc:#${brightenAccentForDark(effCol)};" else ""
                            val scriptMul = if (scriptClass.isNotEmpty()) 0.68 else 1.0
                            val scaledPt = (sz * bodyProps.fontScale * groupFontScale * scriptMul).coerceIn(4.0, 144.0)
                            val cqw = ((scaledPt / (slideWIn * 72.0)) * 100.0).coerceIn(0.35, 18.0)
                            val cqwStr = fmt(cqw)
                            runs.append("<span")
                            if (cls.isNotEmpty()) runs.append(" class=\"").append(cls).append('"')
                            runs.append(" style=\"font-size:").append(cqwStr).append("vw;font-size:").append(cqwStr)
                                .append("cqw;color:#").append(effCol).append(';').append(darkVar)
                            if (bold) runs.append("font-weight:700;")
                            if (italic) runs.append("font-style:italic;")
                            if (mono) runs.append("font-family:ui-monospace,monospace;")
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
                            val sz = (pDefSz ?: lvlStyle.fontSizePt ?: fallbackPtBase) * bodyProps.fontScale * groupFontScale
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

            val pScaledPt = ((pDefSz ?: lvlStyle.fontSizePt ?: (fallbackPtBase - lvl * 2.0).coerceAtLeast(10.0)) * bodyProps.fontScale * groupFontScale)
                .coerceIn(5.0, 144.0)
            val pCqwStr = fmt(((pScaledPt / (slideWIn * 72.0)) * 100.0).coerceIn(0.45, 18.0))
            val pColor = pDefCol ?: lvlStyle.colorHex ?: defaultTextHex
            val pClass = if (isDarkHexColor(pColor)) "sp-p t-dark" else "sp-p"

            if (runs.isNotEmpty()) {
                val align = explicitAlign ?: lvlStyle.align ?: if (bodyProps.anchorCtr || phType == "ctrTitle" || phType == "subTitle") "center" else "left"
                val defaultNoBullet = phType == null || phType == "title" || phType == "ctrTitle" || phType == "subTitle" || phType == "ftr" || phType == "dt" || phType == "sldNum"
                val noBullet = explicitNoBullet ?: lvlStyle.buNone ?: defaultNoBullet
                val rawBu = explicitBuChar ?: lvlStyle.buChar
                val rawBuFont = explicitBuFont ?: lvlStyle.buFont
                val safeBu = normalizeBulletGlyph(rawBu, rawBuFont)
                val prefix = when {
                    noBullet -> ""
                    hasAutoNum -> "${++autoNumIdx}. "
                    !safeBu.isNullOrEmpty() -> "${htmlEscape(safeBu)} "
                    phType == "body" || phType == "obj" -> "• "
                    else -> ""
                }
                val effMarLIn = explicitMarLIn ?: lvlStyle.marLIn ?: (if (lvl > 0) lvl * 0.25 else 0.0)
                val effIndentIn = explicitIndentIn ?: lvlStyle.indentIn ?: 0.0
                val padLeftCqw = ((effMarLIn / slideWIn) * 100.0).coerceIn(0.0, 28.0)
                val rawIndentCqw = ((effIndentIn / slideWIn) * 100.0).coerceIn(-padLeftCqw, 12.0)
                val effLnSpc = lnSpcFactor ?: lvlStyle.lnSpcFactor ?: 1.15
                val baseLineH = (effLnSpc - bodyProps.lnSpcReduction).coerceIn(0.95, 2.2)
                val effSpcBef = spcBefPt ?: lvlStyle.spcBefPt
                val effSpcAft = spcAftPt ?: lvlStyle.spcAftPt

                out.append("<div class=\"").append(pClass).append("\" style=\"text-align:").append(align)
                    .append(";color:#").append(pColor)
                    .append(";font-size:").append(pCqwStr).append("vw;font-size:").append(pCqwStr).append("cqw;")
                    .append("line-height:").append(fmt(baseLineH)).append(';')
                if (padLeftCqw > 0.1) out.append("padding-left:").append(fmt(padLeftCqw)).append("cqw;")
                if (abs(rawIndentCqw) > 0.1) out.append("text-indent:").append(fmt(rawIndentCqw)).append("cqw;")
                if (effSpcBef != null && paraCount > 0) {
                    val mt = ((effSpcBef / (slideWIn * 72.0)) * 100.0).coerceIn(0.0, 5.0)
                    out.append("margin-top:").append(fmt(mt)).append("cqw;")
                }
                if (effSpcAft != null) {
                    val mb = ((effSpcAft / (slideWIn * 72.0)) * 100.0).coerceIn(0.0, 5.0)
                    out.append("margin-bottom:").append(fmt(mb)).append("cqw;")
                }
                if (bodyProps.noWrap) out.append("white-space:nowrap;")
                out.append("\">").append(prefix).append(runs).append("</div>")
                paraCount++
            } else if (paraCount > 0) {
                out.append("<div class=\"sp-p sp-blank\" style=\"font-size:").append(pCqwStr)
                    .append("vw;font-size:").append(pCqwStr).append("cqw;\">&nbsp;</div>")
                paraCount++
            }
        }
        return bodyProps
    }

    private fun readSpacing(p: XmlPullParser, refFontPt: Double): Double? {
        val depth = p.depth
        var pts: Double? = null
        while (true) {
            val ev = p.next()
            if (ev == XmlPullParser.END_DOCUMENT || (ev == XmlPullParser.END_TAG && p.depth == depth)) break
            if (ev != XmlPullParser.START_TAG) continue
            when (p.name) {
                "spcPts" -> finiteDouble(attrAnyNs(p, "val"))?.let { pts = it / 100.0 }
                "spcPct" -> finiteDouble(attrAnyNs(p, "val"))?.let { pts = (it / 100000.0) * refFontPt }
            }
        }
        return pts
    }

    private fun readLineSpacingFactor(p: XmlPullParser, refFontPt: Double): Double? {
        val depth = p.depth
        var factor: Double? = null
        while (true) {
            val ev = p.next()
            if (ev == XmlPullParser.END_DOCUMENT || (ev == XmlPullParser.END_TAG && p.depth == depth)) break
            if (ev != XmlPullParser.START_TAG) continue
            when (p.name) {
                "spcPct" -> finiteDouble(attrAnyNs(p, "val"))?.let { factor = (it / 100000.0) * 1.05 }
                "spcPts" -> finiteDouble(attrAnyNs(p, "val"))?.let { pt ->
                    val safeRef = refFontPt.coerceAtLeast(6.0)
                    factor = (pt / 100.0) / safeRef
                }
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
        theme: Map<String, String>,
        placeholders: Map<String, PlaceholderInfo>,
        mediaStore: OoxmlMediaStore,
        groupTransform: GroupTransform?,
        sb: StringBuilder,
        skipPlaceholders: Boolean = false,
    ) {
        val picDepth = p.depth
        var isHidden = false
        var imgUri: String? = null
        var crop = CropRect()
        var hasPh = false
        var phType: String? = null
        var phIdx: String? = null
        var box: Box? = null
        var prstGeom: String? = null
        var lineSpec: LineSpec? = null
        while (true) {
            val ev = p.next()
            if (ev == XmlPullParser.END_DOCUMENT || (ev == XmlPullParser.END_TAG && p.depth == picDepth)) break
            if (ev != XmlPullParser.START_TAG) continue
            when (p.name) {
                "cNvPr" -> if (p.depth == picDepth + 2 && isAttrTrue(attrAnyNs(p, "hidden"))) isHidden = true
                "ph" -> {
                    hasPh = true
                    phType = attrAnyNs(p, "type") ?: phType
                    phIdx = attrAnyNs(p, "idx") ?: phIdx
                }
                "blipFill" -> {
                    val (u, c) = readBlipFill(p, slidePath, rels, zip, zipIndex, mediaStore)
                    if (u != null) imgUri = u
                    if (c.hasCrop) crop = c
                }
                "spPr" -> {
                    val prDepth = p.depth
                    while (true) {
                        val sev = p.next()
                        if (sev == XmlPullParser.END_DOCUMENT || (sev == XmlPullParser.END_TAG && p.depth == prDepth)) break
                        if (sev != XmlPullParser.START_TAG) continue
                        when (p.name) {
                            "xfrm" -> box = readBox(p)
                            "prstGeom" -> prstGeom = attrAnyNs(p, "prst") ?: prstGeom
                            "ln" -> if (p.depth == prDepth + 1) lineSpec = readLineSpec(p, theme)
                            else -> skipElement(p)
                        }
                    }
                }
                "xfrm" -> if (box == null) box = readBox(p)
            }
        }
        if (isHidden || (skipPlaceholders && hasPh)) return
        val inheritedPh = phIdx?.let { placeholders["idx:$it"] } ?: phType?.let { placeholders["type:$it"] }
        val rawBox = box ?: inheritedPh?.box ?: return
        val b = groupTransform?.map(rawBox) ?: rawBox
        val uri = imgUri ?: return

        val leftPct = (b.xIn / slideWIn) * 100.0
        val topPct = (b.yIn / slideHIn) * 100.0
        val wPct = (b.wIn / slideWIn).coerceAtLeast(0.005) * 100.0
        val hPct = (b.hIn / slideHIn).coerceAtLeast(0.005) * 100.0
        val radiusCss = radiusForPresetGeom(prstGeom ?: inheritedPh?.prstGeom)
        val transformCss = buildTransformCss(b.rotDeg, b.flipH, b.flipV)

        if (crop.hasCrop || radiusCss != null || lineSpec != null) {
            sb.append("<div class=\"pic-wrap\" style=\"left:").append(fmt(leftPct))
                .append("%;top:").append(fmt(topPct)).append("%;width:")
                .append(fmt(wPct)).append("%;height:").append(fmt(hPct)).append("%;")
            if (radiusCss != null) sb.append("border-radius:").append(radiusCss).append(';')
            if (lineSpec != null) {
                val lw = ((lineSpec.widthIn / slideWIn) * 100.0).coerceIn(0.08, 1.2)
                sb.append("border:").append(fmt(lw)).append("cqw solid ").append(lineSpec.color.toCss()).append(';')
            }
            if (transformCss.isNotEmpty()) sb.append("transform:").append(transformCss).append(';')
            sb.append("\">")
            emitCroppedImg(uri, crop, zZero = false, sb = sb, fitMode = if (box != null || crop.hasCrop) "fill" else "contain")
            sb.append("</div>")
        } else {
            sb.append("<img loading=\"lazy\" src=\"").append(uri).append("\" style=\"position:absolute;left:")
                .append(fmt(leftPct)).append("%;top:").append(fmt(topPct)).append("%;width:")
                .append(fmt(wPct)).append("%;height:").append(fmt(hPct)).append("%;object-fit:")
                .append(if (box != null) "fill;" else "contain;")
            if (transformCss.isNotEmpty()) sb.append("transform:").append(transformCss).append(';')
            sb.append("\"/>")
        }
    }

    private data class TableCell(
        val html: String,
        val fill: FillSpec?,
        val colSpan: Int = 1,
        val rowSpan: Int = 1,
        val skip: Boolean = false,
        val vAlign: String? = null,
    )

    private data class TableRow(
        val heightIn: Double?,
        val cells: List<TableCell>,
    )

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
        val colWidthsIn = ArrayList<Double>()
        val rows = ArrayList<TableRow>()
        val tableStyles = mergeLevelMaps(presDefaultStyles, otherStyles)
        val groupFontScale = groupTransform?.fontScaleFactor() ?: 1.0

        while (true) {
            val ev = p.next()
            if (ev == XmlPullParser.END_DOCUMENT || (ev == XmlPullParser.END_TAG && p.depth == gfDepth)) break
            if (ev != XmlPullParser.START_TAG) continue
            when (p.name) {
                "xfrm" -> if (box == null) box = readBox(p)
                "gridCol" -> {
                    val w = (finiteDouble(attrAnyNs(p, "w")) ?: 0.0) / EMU_PER_INCH
                    if (w > 0.01) colWidthsIn.add(w)
                }
                "tr" -> {
                    val trDepth = p.depth
                    val rowH = finiteDouble(attrAnyNs(p, "h"))?.let { it / EMU_PER_INCH }?.takeIf { it > 0.01 }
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
                            var cellFill: FillSpec? = null
                            var cellVAlign: String? = null
                            val tcDepth = p.depth
                            while (true) {
                                val cev = p.next()
                                if (cev == XmlPullParser.END_DOCUMENT || (cev == XmlPullParser.END_TAG && p.depth == tcDepth)) break
                                if (cev != XmlPullParser.START_TAG) continue
                                when (p.name) {
                                    "txBody" -> {
                                        if (!isMergedCont) {
                                            val defCol = if (cellFill?.primaryColor?.needsWhiteText == true) "f8fafc" else (theme["tx1"] ?: "0f172a")
                                            parseTxBody(p, null, slideWIn, theme, tableStyles, null, defCol, groupFontScale, cellBuf)
                                        } else {
                                            skipElement(p)
                                        }
                                    }
                                    "tcPr" -> {
                                        cellVAlign = when (attrAnyNs(p, "anchor")) {
                                            "t" -> "top"
                                            "b" -> "bottom"
                                            "ctr" -> "middle"
                                            else -> cellVAlign
                                        }
                                        val prDepth = p.depth
                                        while (true) {
                                            val pev = p.next()
                                            if (pev == XmlPullParser.END_DOCUMENT || (pev == XmlPullParser.END_TAG && p.depth == prDepth)) break
                                            if (pev == XmlPullParser.START_TAG && p.depth == prDepth + 1) {
                                                when (p.name) {
                                                    "solidFill" -> readColorFromContainer(p, theme)?.let { cellFill = FillSpec(it.toCss(), it) }
                                                    "gradFill" -> if (cellFill == null) cellFill = readGradientFill(p, theme)
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                            cells.add(TableCell(cellBuf.toString(), cellFill, gridSpan, rowSpan, isMergedCont, cellVAlign))
                        }
                    }
                    rows.add(TableRow(rowH, cells))
                }
            }
        }
        val rawBox = box ?: return
        val b = groupTransform?.map(rawBox) ?: rawBox
        if (rows.isEmpty()) return
        val leftPct = (b.xIn / slideWIn) * 100.0
        val topPct = (b.yIn / slideHIn) * 100.0
        val wPct = (b.wIn / slideWIn).coerceAtLeast(0.02) * 100.0
        val hPct = (b.hIn / slideHIn).coerceAtLeast(0.02) * 100.0

        sb.append("<div style=\"position:absolute;left:").append(fmt(leftPct)).append("%;top:")
            .append(fmt(topPct)).append("%;width:").append(fmt(wPct)).append("%;height:")
            .append(fmt(hPct)).append("%;overflow:hidden;\"><table class=\"ppt-table\">")
        val totalColW = colWidthsIn.sum()
        if (colWidthsIn.isNotEmpty() && totalColW > 0.05) {
            sb.append("<colgroup>")
            for (cw in colWidthsIn) {
                sb.append("<col style=\"width:").append(fmt((cw / totalColW) * 100.0)).append("%\"/>")
            }
            sb.append("</colgroup>")
        }
        val totalRowH = rows.mapNotNull { it.heightIn }.sum()
        val useRowH = rows.all { it.heightIn != null } && totalRowH > 0.05
        for ((idx, row) in rows.withIndex()) {
            sb.append("<tr")
            if (useRowH && row.heightIn != null) {
                sb.append(" style=\"height:").append(fmt((row.heightIn / totalRowH) * 100.0)).append("%\"")
            }
            sb.append('>')
            for (c in row.cells) {
                if (c.skip) continue
                val wantsWhite = c.fill?.primaryColor?.needsWhiteText == true
                val tdClass = when {
                    c.fill == null -> if (idx == 0) "tc-light" else ""
                    wantsWhite -> "tc-dark"
                    c.fill.primaryColor?.isOpaqueAccent == true -> "tc-accent"
                    else -> "tc-light"
                }
                sb.append("<td")
                if (c.colSpan > 1) sb.append(" colspan=\"").append(c.colSpan).append('"')
                if (c.rowSpan > 1) sb.append(" rowspan=\"").append(c.rowSpan).append('"')
                if (tdClass.isNotEmpty()) sb.append(" class=\"").append(tdClass).append('"')
                val hasStyle = c.fill != null || idx == 0 || c.vAlign != null
                if (hasStyle) {
                    sb.append(" style=\"")
                    if (c.fill != null) {
                        sb.append("background:").append(c.fill.cssBackground).append(';')
                        if (wantsWhite) sb.append("color:#f8fafc;")
                    } else if (idx == 0) {
                        sb.append("background:#e2e8f0;")
                    }
                    if (idx == 0) sb.append("font-weight:700;")
                    if (c.vAlign != null) sb.append("vertical-align:").append(c.vAlign).append(';')
                    sb.append('"')
                }
                sb.append('>').append(c.html).append("</td>")
            }
            sb.append("</tr>")
        }
        sb.append("</table></div>")
    }

    private fun readBox(p: XmlPullParser, allowZeroDim: Boolean = false): Box? {
        val xDepth = p.depth
        var x = 0.0
        var y = 0.0
        var w = 0.0
        var h = 0.0
        val rot = (finiteDouble(attrAnyNs(p, "rot")) ?: 0.0) / 60000.0
        val flipH = attrAnyNs(p, "flipH").let { it == "1" || it.equals("true", ignoreCase = true) }
        val flipV = attrAnyNs(p, "flipV").let { it == "1" || it.equals("true", ignoreCase = true) }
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
        val valid = if (allowZeroDim) (w > 0.005 || h > 0.005) else (w > 0.01 && h > 0.01)
        return if (valid) Box(x, y, w, h, rot, flipH, flipV) else null
    }

    private fun readGroupTransform(p: XmlPullParser): GroupTransform? {
        val xDepth = p.depth
        var x = 0.0; var y = 0.0; var w = 0.0; var h = 0.0
        var cx = 0.0; var cy = 0.0; var cw = 0.0; var ch = 0.0
        val rot = (finiteDouble(attrAnyNs(p, "rot")) ?: 0.0) / 60000.0
        val flipH = attrAnyNs(p, "flipH").let { it == "1" || it.equals("true", ignoreCase = true) }
        val flipV = attrAnyNs(p, "flipV").let { it == "1" || it.equals("true", ignoreCase = true) }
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
        return if (w > 0.01 && h > 0.01) GroupTransform(x, y, w, h, cx, cy, cw, ch, rot, flipH, flipV) else null
    }

    private fun readClrMapAttrs(p: XmlPullParser): Map<String, String> {
        val out = HashMap<String, String>()
        for (k in CLRMAP_KEYS) {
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
                            val col = readColorFromContainer(p, colors)?.hex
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

    private fun readGradientFill(p: XmlPullParser, theme: Map<String, String>): FillSpec? {
        val gDepth = p.depth
        val stops = ArrayList<Pair<Double, ColorSpec>>(4)
        var cssAngleDeg = 180.0
        while (true) {
            val ev = p.next()
            if (ev == XmlPullParser.END_DOCUMENT || (ev == XmlPullParser.END_TAG && p.depth == gDepth)) break
            if (ev != XmlPullParser.START_TAG) continue
            when (p.name) {
                "gs" -> {
                    val pos = ((finiteDouble(attrAnyNs(p, "pos")) ?: 0.0) / 1000.0).coerceIn(0.0, 100.0)
                    readColorFromContainer(p, theme)?.let { stops.add(pos to it) }
                }
                "lin" -> {
                    finiteDouble(attrAnyNs(p, "ang"))?.let { rawAng ->
                        // OOXML linear angle: 0° = left-to-right (CSS 90°), clockwise.
                        cssAngleDeg = ((rawAng / 60000.0) + 90.0) % 360.0
                    }
                }
            }
        }
        if (stops.isEmpty()) return null
        stops.sortBy { it.first }
        if (stops.size == 1) {
            val c = stops[0].second
            return FillSpec(c.toCss(), c)
        }
        val grad = buildString {
            append("linear-gradient(").append(fmt(cssAngleDeg)).append("deg")
            for ((pos, col) in stops) {
                append(',').append(col.toCss()).append(' ').append(fmt(pos)).append('%')
            }
            append(')')
        }
        return FillSpec(grad, stops.first().second)
    }

    private fun readColorFromContainer(p: XmlPullParser, theme: Map<String, String>): ColorSpec? {
        val depth = p.depth
        var hex: String? = null
        var tint: Double? = null
        var shade: Double? = null
        var lumMod: Double? = null
        var lumOff: Double? = null
        var alpha = 1.0
        while (true) {
            val ev = p.next()
            if (ev == XmlPullParser.END_DOCUMENT || (ev == XmlPullParser.END_TAG && p.depth == depth)) break
            if (ev != XmlPullParser.START_TAG) continue
            when (p.name) {
                "srgbClr" -> if (hex == null) hex = attrAnyNs(p, "val")
                "sysClr" -> if (hex == null) hex = attrAnyNs(p, "lastClr")
                "schemeClr" -> if (hex == null) hex = theme[attrAnyNs(p, "val")]
                "prstClr" -> if (hex == null) hex = PRESET_COLORS[attrAnyNs(p, "val")?.lowercase(Locale.ROOT)]
                "scrgbClr" -> if (hex == null) {
                    val rr = ((finiteDouble(attrAnyNs(p, "r")) ?: 0.0) / 100000.0 * 255.0).roundToInt().coerceIn(0, 255)
                    val gg = ((finiteDouble(attrAnyNs(p, "g")) ?: 0.0) / 100000.0 * 255.0).roundToInt().coerceIn(0, 255)
                    val bb = ((finiteDouble(attrAnyNs(p, "b")) ?: 0.0) / 100000.0 * 255.0).roundToInt().coerceIn(0, 255)
                    hex = String.format(Locale.ROOT, "%02X%02X%02X", rr, gg, bb)
                }
                "tint" -> finiteDouble(attrAnyNs(p, "val"))?.let { tint = it / 100000.0 }
                "shade" -> finiteDouble(attrAnyNs(p, "val"))?.let { shade = it / 100000.0 }
                "lumMod" -> finiteDouble(attrAnyNs(p, "val"))?.let { lumMod = it / 100000.0 }
                "lumOff" -> finiteDouble(attrAnyNs(p, "val"))?.let { lumOff = it / 100000.0 }
                "alpha" -> finiteDouble(attrAnyNs(p, "val"))?.let { alpha = (it / 100000.0).coerceIn(0.0, 1.0) }
            }
        }
        val norm = OoxmlHelper.normalizeHex(hex) ?: return null
        val finalHex = if (tint == null && shade == null && lumMod == null && lumOff == null) {
            norm
        } else {
            applyColorTransforms(norm, tint, shade, lumMod, lumOff)
        }
        return ColorSpec(finalHex, alpha)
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
        return String.format(Locale.ROOT, "%02X%02X%02X", ri, gi, bi)
    }
}
