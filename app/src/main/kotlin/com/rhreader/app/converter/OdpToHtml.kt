package com.rhreader.app.converter

import com.rhreader.app.converter.OoxmlHelper.attrAnyNs
import com.rhreader.app.converter.OoxmlHelper.brightenAccentForDark
import com.rhreader.app.converter.OoxmlHelper.fmt
import com.rhreader.app.converter.OoxmlHelper.htmlEscape
import com.rhreader.app.converter.OoxmlHelper.isDarkHexColor
import com.rhreader.app.converter.OoxmlHelper.isSaturatedAccentHex
import com.rhreader.app.converter.OoxmlHelper.normalizeHex
import com.rhreader.app.converter.OoxmlHelper.safeNextText
import com.rhreader.app.converter.OoxmlHelper.skipElement
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.util.Base64
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot

/**
 * Pure-Kotlin OpenDocument Presentation (.odp / .otp — Google Slides & LibreOffice Impress export)
 * to pixel-proportional HTML slide deck converter.
 * - Zero third-party dependencies; serves embedded `Pictures/` (including extensionless Google Slides
 *   media & inline `<office:binary-data>`) offline via [OoxmlMediaStore].
 * - Strictly isolates `styles.xml` automatic-styles from `content.xml` automatic-styles so identically
 *   named styles (`dp1`, `gr1`, `P1`, `T1`) never collide between master pages and slide content.
 * - Populates [CompiledHtml.slides] for instant Single-Slide Focus Mode, horizontal swiping,
 *   and bottom-sheet slide scrubbing across White, Matte Cotton Paper, and Smart Dark themes.
 */
object OdpToHtml {
    private const val MAX_SLIDES = 300
    private const val MAX_GROUP_DEPTH = 24
    private const val MAX_STYLE_CHAIN = 12
    private const val DEFAULT_SLIDE_W_IN = 10.0
    private const val DEFAULT_SLIDE_H_IN = 5.625

    private val TRANSFORM_FN_REGEX = Regex("""([a-zA-Z]+)\s*\(([^)]*)\)""")
    private val LENGTH_REGEX = Regex("""^\s*([-+]?\d+(?:\.\d+)?)\s*([a-zA-Z%]*)\s*$""")
    private val CLIP_RECT_REGEX = Regex("""rect\s*\(([^)]+)\)""", RegexOption.IGNORE_CASE)
    private val WHITESPACE_REGEX = Regex("""\s+""")
    private val COMMA_OR_SPACE_REGEX = Regex("[,\\s]+")

    private data class PageDims(val wIn: Double, val hIn: Double)

    private data class OdfGradient(
        val angleDeg: Double,
        val startHex: String,
        val endHex: String,
    )

    private data class OdfStyle(
        val name: String,
        val family: String,
        val parentName: String? = null,
        // Drawing-page & graphic properties
        val fillType: String? = null,
        val fillColorHex: String? = null,
        val fillGradientName: String? = null,
        val fillImageName: String? = null,
        val opacity: Double? = null,
        val pageHidden: Boolean? = null,
        val strokeType: String? = null,
        val strokeColorHex: String? = null,
        val strokeWidthIn: Double? = null,
        val vAlign: String? = null,
        val padTIn: Double? = null,
        val padRIn: Double? = null,
        val padBIn: Double? = null,
        val padLIn: Double? = null,
        val clipRect: DoubleArray? = null,
        // Paragraph properties
        val textAlign: String? = null,
        val marLIn: Double? = null,
        val indentIn: Double? = null,
        val marTIn: Double? = null,
        val marBIn: Double? = null,
        val lineHeightFactor: Double? = null,
        val lineHeightPt: Double? = null,
        // Text properties
        val fontSizePt: Double? = null,
        val fontSizeScale: Double? = null,
        val bold: Boolean? = null,
        val italic: Boolean? = null,
        val underline: Boolean? = null,
        val strike: Boolean? = null,
        val colorHex: String? = null,
        val mono: Boolean? = null,
        val scriptKind: String? = null,
        // Table properties
        val colWidthIn: Double? = null,
        val rowHeightIn: Double? = null,
        val cellBgHex: String? = null,
        val cellVAlign: String? = null,
    ) {
        fun mergeOver(base: OdfStyle?): OdfStyle {
            if (base == null) return this
            val resolvedFontPt = when {
                fontSizePt != null -> fontSizePt
                fontSizeScale != null && base.fontSizePt != null -> (base.fontSizePt * fontSizeScale).coerceIn(4.0, 144.0)
                else -> base.fontSizePt
            }
            val resolvedFontScale = when {
                fontSizePt != null -> null
                fontSizeScale != null && base.fontSizePt != null -> null
                fontSizeScale != null -> (base.fontSizeScale ?: 1.0) * fontSizeScale
                else -> base.fontSizeScale
            }
            return OdfStyle(
                name = name,
                family = family,
                parentName = parentName,
                fillType = fillType ?: base.fillType,
                fillColorHex = fillColorHex ?: base.fillColorHex,
                fillGradientName = fillGradientName ?: base.fillGradientName,
                fillImageName = fillImageName ?: base.fillImageName,
                opacity = opacity ?: base.opacity,
                pageHidden = pageHidden ?: base.pageHidden,
                strokeType = strokeType ?: base.strokeType,
                strokeColorHex = strokeColorHex ?: base.strokeColorHex,
                strokeWidthIn = strokeWidthIn ?: base.strokeWidthIn,
                vAlign = vAlign ?: base.vAlign,
                padTIn = padTIn ?: base.padTIn,
                padRIn = padRIn ?: base.padRIn,
                padBIn = padBIn ?: base.padBIn,
                padLIn = padLIn ?: base.padLIn,
                clipRect = clipRect ?: base.clipRect,
                textAlign = textAlign ?: base.textAlign,
                marLIn = marLIn ?: base.marLIn,
                indentIn = indentIn ?: base.indentIn,
                marTIn = marTIn ?: base.marTIn,
                marBIn = marBIn ?: base.marBIn,
                lineHeightFactor = lineHeightFactor ?: base.lineHeightFactor,
                lineHeightPt = lineHeightPt ?: base.lineHeightPt,
                fontSizePt = resolvedFontPt,
                fontSizeScale = resolvedFontScale,
                bold = bold ?: base.bold,
                italic = italic ?: base.italic,
                underline = underline ?: base.underline,
                strike = strike ?: base.strike,
                colorHex = colorHex ?: base.colorHex,
                mono = mono ?: base.mono,
                scriptKind = scriptKind ?: base.scriptKind,
                colWidthIn = colWidthIn ?: base.colWidthIn,
                rowHeightIn = rowHeightIn ?: base.rowHeightIn,
                cellBgHex = cellBgHex ?: base.cellBgHex,
                cellVAlign = cellVAlign ?: base.cellVAlign,
            )
        }
    }

    private data class ListLevelDef(
        val isOrdered: Boolean,
        val bulletChar: String = "•",
        val marLIn: Double? = null,
        val indentIn: Double? = null,
    )

    private data class MasterPageInfo(
        val name: String,
        val pageLayoutName: String?,
        val bgCss: String?,
        val bgHex: String?,
        val bgImg: String?,
        val decorHtml: String,
    )

    private data class ParsedTransform(
        val txIn: Double = 0.0,
        val tyIn: Double = 0.0,
        val rotCssDeg: Double = 0.0,
        val scaleX: Double = 1.0,
        val scaleY: Double = 1.0,
        val hasRotate: Boolean = false,
    )

    private data class GroupOffset(
        val txIn: Double = 0.0,
        val tyIn: Double = 0.0,
        val scaleX: Double = 1.0,
        val scaleY: Double = 1.0,
        val rotCssDeg: Double = 0.0,
    ) {
        fun compose(tf: ParsedTransform): GroupOffset =
            GroupOffset(
                txIn = txIn + tf.txIn * scaleX,
                tyIn = tyIn + tf.tyIn * scaleY,
                scaleX = scaleX * tf.scaleX,
                scaleY = scaleY * tf.scaleY,
                rotCssDeg = rotCssDeg + tf.rotCssDeg,
            )
    }

    private class StyleContext(
        val namedStyles: HashMap<String, OdfStyle> = HashMap(),
        val defaultFamilyStyles: HashMap<String, OdfStyle> = HashMap(),
        val masterAutoStyles: HashMap<String, OdfStyle> = HashMap(),
        val contentAutoStyles: HashMap<String, OdfStyle> = HashMap(),
        val gradients: HashMap<String, OdfGradient> = HashMap(),
        val fillImages: HashMap<String, String> = HashMap(),
        val listStyles: HashMap<String, HashMap<Int, ListLevelDef>> = HashMap(),
        val pageLayouts: HashMap<String, PageDims> = HashMap(),
        val masterPages: HashMap<String, MasterPageInfo> = HashMap(),
        private val masterResolvedCache: HashMap<String, OdfStyle> = HashMap(),
        private val contentResolvedCache: HashMap<String, OdfStyle> = HashMap(),
    ) {
        var inlineMediaCounter: Int = 0

        fun resolve(name: String?, useMasterScope: Boolean): OdfStyle? {
            if (name.isNullOrEmpty()) return null
            val cache = if (useMasterScope) masterResolvedCache else contentResolvedCache
            cache[name]?.let { return it }
            val autoMap = if (useMasterScope) masterAutoStyles else contentAutoStyles
            val raw = autoMap[name] ?: namedStyles[name] ?: return null
            val chain = ArrayList<OdfStyle>(4)
            var cur: OdfStyle? = raw
            var steps = 0
            val seen = HashSet<String>()
            while (cur != null && steps < MAX_STYLE_CHAIN && seen.add(cur.name)) {
                chain.add(cur)
                cur = cur.parentName?.let { pName -> autoMap[pName] ?: namedStyles[pName] }
                steps++
            }
            var acc = defaultFamilyStyles[raw.family]
            for (i in chain.lastIndex downTo 0) {
                acc = chain[i].mergeOver(acc)
            }
            val result = acc ?: raw
            cache[name] = result
            return result
        }

        fun resolveMerged(names: List<String>, defaultFamily: String?, useMasterScope: Boolean): OdfStyle? {
            var acc: OdfStyle? = defaultFamily?.let { defaultFamilyStyles[it] }
            for (n in names) {
                val s = resolve(n, useMasterScope) ?: continue
                acc = if (acc == null) s else s.mergeOver(acc)
            }
            return acc
        }
    }

    fun convertToHtml(file: File, darkMode: Boolean): String = compile(file).render(darkMode)

    fun compile(file: File): CompiledHtml {
        ZipFile(file).use { zip ->
            val zipIndex = OoxmlHelper.buildZipIndex(zip)
            val contentEntry = OoxmlHelper.findZipEntry(zip, "content.xml", zipIndex)
                ?: throw IllegalArgumentException("Invalid .odp file: missing content.xml")

            val ctx = StyleContext()
            val mediaStore = OoxmlMediaStore()

            // Pass 1: Read styles.xml (page dimensions, named styles, master automatic styles, master pages)
            val stylesEntry = OoxmlHelper.findZipEntry(zip, "styles.xml", zipIndex)
            if (stylesEntry != null) {
                zip.getInputStream(stylesEntry).use { stream ->
                    parseStylesDocument(OoxmlHelper.newParser(stream), ctx, zip, zipIndex, mediaStore)
                }
            }

            val defaultDims = ctx.masterPages.values.firstOrNull()
                ?.pageLayoutName?.let { ctx.pageLayouts[it] }
                ?: ctx.pageLayouts.values.firstOrNull()
                ?: PageDims(DEFAULT_SLIDE_W_IN, DEFAULT_SLIDE_H_IN)

            val visibleSlides = ArrayList<String>(16)
            val allSlides = ArrayList<String>(16)

            // Pass 2: Read content.xml (content-scoped automatic styles + presentation slides)
            zip.getInputStream(contentEntry).use { stream ->
                val p = OoxmlHelper.newParser(stream)
                var ev = p.eventType
                while (ev != XmlPullParser.END_DOCUMENT) {
                    if (ev == XmlPullParser.START_TAG) {
                        when (p.name) {
                            "styles" -> parseStyleContainer(p, ctx, zip, zipIndex, mediaStore, target = StyleTarget.NAMED)
                            "automatic-styles" -> parseStyleContainer(p, ctx, zip, zipIndex, mediaStore, target = StyleTarget.CONTENT_AUTO)
                            "page" -> {
                                if (allSlides.size < MAX_SLIDES) {
                                    val masterName = attrAnyNs(p, "master-page-name")
                                    val master = masterName?.let { ctx.masterPages[it] }
                                        ?: ctx.masterPages.values.firstOrNull()
                                    val dims = master?.pageLayoutName?.let { ctx.pageLayouts[it] } ?: defaultDims
                                    val (slideHtml, isHidden) = parseDrawPage(
                                        p = p,
                                        dims = dims,
                                        master = master,
                                        ctx = ctx,
                                        zip = zip,
                                        zipIndex = zipIndex,
                                        mediaStore = mediaStore,
                                    )
                                    allSlides.add(slideHtml)
                                    if (!isHidden) visibleSlides.add(slideHtml)
                                } else {
                                    skipElement(p)
                                }
                            }
                        }
                    }
                    ev = p.next()
                }
            }

            // Skip hidden slides unless every slide in the deck was marked hidden
            val selectedSlides = if (visibleSlides.isNotEmpty()) visibleSlides else allSlides
            val totalSlides = selectedSlides.size
            val finalizedSlides = ArrayList<String>(totalSlides)
            val bodySb = StringBuilder(16384)
            for ((idx, sectionHtml) in selectedSlides.withIndex()) {
                val finalHtml = buildString(sectionHtml.length + 72) {
                    append("<div class=\"slide-wrap\" id=\"slide-").append(idx)
                        .append("\"><div class=\"slide-num\">Slide ").append(idx + 1)
                        .append(" / ").append(totalSlides).append("</div>")
                        .append(sectionHtml)
                }
                finalizedSlides.add(finalHtml)
                bodySb.append(finalHtml)
            }
            if (totalSlides == 0) {
                bodySb.append("<p style=\"padding:16px;\">No readable slides found in this presentation.</p>")
            }

            val css = "* { box-sizing: border-box; } html, body { margin: 0; padding: 10px 10px 64px 10px; background: #e2e8f0; font-family: -apple-system, Roboto, \"Segoe UI\", sans-serif; -webkit-text-size-adjust: none; text-size-adjust: none; } .slide-wrap { margin-bottom: 14px; } .slide-num { display: inline-block; font-size: 11px; color: #475569; background: rgba(15,23,42,0.06); padding: 2px 8px; border-radius: 10px; margin: 0 0 6px 2px; font-weight: 600; } .slide { position: relative; width: 100%; container-type: inline-size; background: #ffffff; border-radius: 8px; box-shadow: 0 2px 8px rgba(0,0,0,0.10); overflow: hidden; } .slide-inner { position: absolute; inset: 0; } .sp { position: absolute; display: flex; flex-direction: column; overflow: visible; } .sp-content { width: 100%; } .sp-ctr > .sp-content { margin-top: auto; margin-bottom: auto; } .sp-bot > .sp-content { margin-top: auto; } .sp-p { margin: 0; line-height: 1.16; letter-spacing: -0.012em; white-space: pre-wrap; overflow-wrap: break-word; word-break: break-word; } .sp-blank { min-height: 0.7em; line-height: 0.7; } .sp-sup { vertical-align: super; line-height: 0; } .sp-sub { vertical-align: sub; line-height: 0; } .pic-wrap { position: absolute; overflow: hidden; } .cxn-svg { position: absolute; overflow: visible; pointer-events: none; } .ppt-table { width: 100%; height: 100%; border-collapse: collapse; table-layout: fixed; } .ppt-table td { border: 1px solid #cbd5e1; padding: 0.35cqw 0.55cqw; vertical-align: middle; overflow-wrap: break-word; } .ppt-table td.tc-dark, .ppt-table td.tc-dark .sp-p, .ppt-table td.tc-dark .t-dark, .ppt-table td.tc-dark span:not(.c-accent) { color: #f8fafc !important; }"

            return CompiledHtml(
                title = file.nameWithoutExtension,
                css = css,
                bodyHtml = bodySb.toString(),
                isSlideDeck = true,
                slides = finalizedSlides,
                mediaAssets = mediaStore.snapshotAssets(),
            )
        }
    }

    private enum class StyleTarget {
        NAMED,
        MASTER_AUTO,
        CONTENT_AUTO,
    }

    private fun parseStylesDocument(
        p: XmlPullParser,
        ctx: StyleContext,
        zip: ZipFile,
        zipIndex: Map<String, ZipEntry>,
        mediaStore: OoxmlMediaStore,
    ) {
        var ev = p.eventType
        while (ev != XmlPullParser.END_DOCUMENT) {
            if (ev == XmlPullParser.START_TAG) {
                when (p.name) {
                    "styles" -> parseStyleContainer(p, ctx, zip, zipIndex, mediaStore, StyleTarget.NAMED)
                    "automatic-styles" -> parseStyleContainer(p, ctx, zip, zipIndex, mediaStore, StyleTarget.MASTER_AUTO)
                    "master-styles" -> parseMasterStyles(p, ctx, zip, zipIndex, mediaStore)
                }
            }
            ev = p.next()
        }
    }

    private fun parseStyleContainer(
        p: XmlPullParser,
        ctx: StyleContext,
        zip: ZipFile,
        zipIndex: Map<String, ZipEntry>,
        mediaStore: OoxmlMediaStore,
        target: StyleTarget,
    ) {
        val depth = p.depth
        val destMap = when (target) {
            StyleTarget.NAMED -> ctx.namedStyles
            StyleTarget.MASTER_AUTO -> ctx.masterAutoStyles
            StyleTarget.CONTENT_AUTO -> ctx.contentAutoStyles
        }
        while (true) {
            val ev = p.next()
            if (ev == XmlPullParser.END_DOCUMENT || (ev == XmlPullParser.END_TAG && p.depth == depth)) break
            if (ev != XmlPullParser.START_TAG) continue
            when (p.name) {
                "style" -> {
                    val parsed = parseStyleElement(p)
                    if (parsed != null) destMap[parsed.name] = parsed
                }
                "default-style" -> {
                    val parsed = parseStyleElement(p, isDefault = true)
                    if (parsed != null) ctx.defaultFamilyStyles[parsed.family] = parsed
                }
                "page-layout" -> {
                    val name = attrAnyNs(p, "name")
                    val plDepth = p.depth
                    var w = DEFAULT_SLIDE_W_IN
                    var h = DEFAULT_SLIDE_H_IN
                    while (true) {
                        val pev = p.next()
                        if (pev == XmlPullParser.END_DOCUMENT || (pev == XmlPullParser.END_TAG && p.depth == plDepth)) break
                        if (pev == XmlPullParser.START_TAG && p.name == "page-layout-properties") {
                            parseLengthIn(attrAnyNs(p, "page-width"))?.takeIf { it > 0.5 }?.let { w = it }
                            parseLengthIn(attrAnyNs(p, "page-height"))?.takeIf { it > 0.5 }?.let { h = it }
                        }
                    }
                    if (!name.isNullOrEmpty()) ctx.pageLayouts[name] = PageDims(w, h)
                }
                "gradient" -> {
                    val name = attrAnyNs(p, "name")
                    val startHex = normalizeHex(attrAnyNs(p, "start-color"))
                    val endHex = normalizeHex(attrAnyNs(p, "end-color"))
                    val rawAng = parseAngleDeg(attrAnyNs(p, "angle")) ?: 0.0
                    if (!name.isNullOrEmpty() && startHex != null && endHex != null) {
                        val cssDeg = (180.0 - rawAng + 360.0) % 360.0
                        ctx.gradients[name] = OdfGradient(cssDeg, startHex, endHex)
                    }
                }
                "fill-image" -> {
                    val name = attrAnyNs(p, "name")
                    val href = attrAnyNs(p, "href")
                    if (!name.isNullOrEmpty() && !href.isNullOrEmpty()) {
                        val normPath = href.trimStart('/').removePrefix("./")
                        val url = OoxmlHelper.getMediaAssetUrl(zip, normPath, mediaStore, zipIndex)
                        if (url != null) ctx.fillImages[name] = url
                    }
                }
                "list-style" -> {
                    val name = attrAnyNs(p, "name")
                    val lsDepth = p.depth
                    val levels = HashMap<Int, ListLevelDef>()
                    while (true) {
                        val lev = p.next()
                        if (lev == XmlPullParser.END_DOCUMENT || (lev == XmlPullParser.END_TAG && p.depth == lsDepth)) break
                        if (lev != XmlPullParser.START_TAG) continue
                        if (p.name == "list-level-style-bullet" || p.name == "list-level-style-number") {
                            val isOrdered = p.name == "list-level-style-number"
                            val lvl = (attrAnyNs(p, "level")?.toIntOrNull() ?: 1).coerceIn(1, 10)
                            val rawBu = attrAnyNs(p, "bullet-char")?.takeIf { it.isNotEmpty() } ?: "•"
                            val bullet = PptxToHtml.normalizeBulletGlyph(rawBu, null) ?: "•"
                            val llDepth = p.depth
                            var marL: Double? = null
                            var indent: Double? = null
                            while (true) {
                                val subEv = p.next()
                                if (subEv == XmlPullParser.END_DOCUMENT || (subEv == XmlPullParser.END_TAG && p.depth == llDepth)) break
                                if (subEv == XmlPullParser.START_TAG) {
                                    when (p.name) {
                                        "list-level-label-alignment" -> {
                                            marL = parseLengthIn(attrAnyNs(p, "margin-left")) ?: marL
                                            indent = parseLengthIn(attrAnyNs(p, "text-indent")) ?: indent
                                        }
                                        "list-level-properties" -> {
                                            val sb = parseLengthIn(attrAnyNs(p, "space-before"))
                                            val ml = parseLengthIn(attrAnyNs(p, "min-label-width"))
                                            if (sb != null && marL == null) marL = sb + (ml ?: 0.0)
                                        }
                                    }
                                }
                            }
                            levels[lvl] = ListLevelDef(isOrdered, bullet, marL, indent)
                        }
                    }
                    if (!name.isNullOrEmpty() && levels.isNotEmpty()) ctx.listStyles[name] = levels
                }
            }
        }
    }

    private fun parseMasterStyles(
        p: XmlPullParser,
        ctx: StyleContext,
        zip: ZipFile,
        zipIndex: Map<String, ZipEntry>,
        mediaStore: OoxmlMediaStore,
    ) {
        val msDepth = p.depth
        while (true) {
            val ev = p.next()
            if (ev == XmlPullParser.END_DOCUMENT || (ev == XmlPullParser.END_TAG && p.depth == msDepth)) break
            if (ev == XmlPullParser.START_TAG && p.name == "master-page") {
                val mpName = attrAnyNs(p, "name") ?: "Default"
                val plName = attrAnyNs(p, "page-layout-name")
                val drawStyleName = attrAnyNs(p, "style-name")
                val dims = plName?.let { ctx.pageLayouts[it] }
                    ?: ctx.pageLayouts.values.firstOrNull()
                    ?: PageDims(DEFAULT_SLIDE_W_IN, DEFAULT_SLIDE_H_IN)
                val masterBgStyle = ctx.resolve(drawStyleName, useMasterScope = true)
                val (bgCss, bgHex, bgImg) = resolveBackgroundInfo(masterBgStyle, ctx)
                val decorSb = StringBuilder(512)
                val mpDepth = p.depth
                while (true) {
                    val mev = p.next()
                    if (mev == XmlPullParser.END_DOCUMENT || (mev == XmlPullParser.END_TAG && p.depth == mpDepth)) break
                    if (mev != XmlPullParser.START_TAG) continue
                    parseShapeElement(
                        p = p,
                        dims = dims,
                        slideBgHex = bgHex,
                        ctx = ctx,
                        zip = zip,
                        zipIndex = zipIndex,
                        mediaStore = mediaStore,
                        sb = decorSb,
                        skipPlaceholders = true,
                        useMasterScope = true,
                        groupOffset = GroupOffset(),
                        groupDepth = 0,
                    )
                }
                ctx.masterPages[mpName] = MasterPageInfo(mpName, plName, bgCss, bgHex, bgImg, decorSb.toString())
            }
        }
    }

    private fun parseStyleElement(p: XmlPullParser, isDefault: Boolean = false): OdfStyle? {
        val name = if (isDefault) "__default__" else (attrAnyNs(p, "name") ?: return null)
        val family = attrAnyNs(p, "family") ?: "graphic"
        val parentName = attrAnyNs(p, "parent-style-name")
        val depth = p.depth

        var fillType: String? = null
        var fillColorHex: String? = null
        var fillGradientName: String? = null
        var fillImageName: String? = null
        var opacity: Double? = null
        var pageHidden: Boolean? = null
        var strokeType: String? = null
        var strokeColorHex: String? = null
        var strokeWidthIn: Double? = null
        var vAlign: String? = null
        var padTIn: Double? = null; var padRIn: Double? = null; var padBIn: Double? = null; var padLIn: Double? = null
        var clipRect: DoubleArray? = null
        var textAlign: String? = null
        var marLIn: Double? = null; var indentIn: Double? = null; var marTIn: Double? = null; var marBIn: Double? = null
        var lineHeightFactor: Double? = null; var lineHeightPt: Double? = null
        var fontSizePt: Double? = null; var fontSizeScale: Double? = null
        var bold: Boolean? = null; var italic: Boolean? = null; var underline: Boolean? = null; var strike: Boolean? = null
        var colorHex: String? = null; var mono: Boolean? = null; var scriptKind: String? = null
        var colWidthIn: Double? = null; var rowHeightIn: Double? = null
        var cellBgHex: String? = null; var cellVAlign: String? = null

        while (true) {
            val ev = p.next()
            if (ev == XmlPullParser.END_DOCUMENT || (ev == XmlPullParser.END_TAG && p.depth == depth)) break
            if (ev != XmlPullParser.START_TAG) continue
            when (p.name) {
                "drawing-page-properties", "graphic-properties" -> {
                    attrAnyNs(p, "fill")?.let { fillType = it }
                    normalizeHex(attrAnyNs(p, "fill-color"))?.let { fillColorHex = it }
                    attrAnyNs(p, "fill-gradient-name")?.let { fillGradientName = it }
                    attrAnyNs(p, "fill-image-name")?.let { fillImageName = it }
                    parsePercent(attrAnyNs(p, "opacity"))?.let { opacity = it }
                    attrAnyNs(p, "visibility")?.let { vis ->
                        if (vis.equals("hidden", ignoreCase = true)) pageHidden = true
                        else if (vis.equals("visible", ignoreCase = true)) pageHidden = false
                    }
                    attrAnyNs(p, "stroke")?.let { strokeType = it }
                    normalizeHex(attrAnyNs(p, "stroke-color"))?.let { strokeColorHex = it }
                    parseLengthIn(attrAnyNs(p, "stroke-width"))?.let { strokeWidthIn = it }
                    attrAnyNs(p, "textarea-vertical-align")?.let { vAlign = it }
                    parseLengthIn(attrAnyNs(p, "padding"))?.let { all ->
                        padTIn = all; padRIn = all; padBIn = all; padLIn = all
                    }
                    parseLengthIn(attrAnyNs(p, "padding-top"))?.let { padTIn = it }
                    parseLengthIn(attrAnyNs(p, "padding-right"))?.let { padRIn = it }
                    parseLengthIn(attrAnyNs(p, "padding-bottom"))?.let { padBIn = it }
                    parseLengthIn(attrAnyNs(p, "padding-left"))?.let { padLIn = it }
                    parseClipRect(attrAnyNs(p, "clip"))?.let { clipRect = it }
                }
                "paragraph-properties" -> {
                    attrAnyNs(p, "text-align")?.let { ta ->
                        textAlign = when (ta) {
                            "center" -> "center"
                            "end", "right" -> "right"
                            "justify" -> "justify"
                            "start", "left" -> "left"
                            else -> textAlign
                        }
                    }
                    parseLengthIn(attrAnyNs(p, "margin-left"))?.let { marLIn = it }
                    parseLengthIn(attrAnyNs(p, "text-indent"))?.let { indentIn = it }
                    parseLengthIn(attrAnyNs(p, "margin-top"))?.let { marTIn = it }
                    parseLengthIn(attrAnyNs(p, "margin-bottom"))?.let { marBIn = it }
                    val rawLh = attrAnyNs(p, "line-height")
                    parseLineHeightFactor(rawLh)?.let { lineHeightFactor = it }
                    if (lineHeightFactor == null) {
                        parseFontSizePt(rawLh)?.let { lineHeightPt = it }
                    }
                }
                "text-properties" -> {
                    val rawFs = attrAnyNs(p, "font-size")
                    if (!rawFs.isNullOrBlank()) {
                        val trimmed = rawFs.trim()
                        if (trimmed.endsWith("%")) {
                            trimmed.dropLast(1).trim().toDoubleOrNull()?.takeIf { it.isFinite() && it > 5.0 }?.let {
                                fontSizeScale = (it / 100.0).coerceIn(0.25, 4.0)
                            }
                        } else {
                            parseFontSizePt(trimmed)?.let { fontSizePt = it }
                        }
                    }
                    attrAnyNs(p, "font-weight")?.let { fw ->
                        val num = fw.toIntOrNull()
                        bold = fw.equals("bold", ignoreCase = true) || (num != null && num >= 600)
                    }
                    attrAnyNs(p, "font-style")?.let { fs ->
                        italic = fs.equals("italic", ignoreCase = true) || fs.equals("oblique", ignoreCase = true)
                    }
                    attrAnyNs(p, "text-underline-style")?.let { u -> underline = u != "none" }
                    attrAnyNs(p, "text-line-through-style")?.let { s -> strike = s != "none" }
                    normalizeHex(attrAnyNs(p, "color"))?.let { colorHex = it }
                    attrAnyNs(p, "font-family")?.let { ff ->
                        val low = ff.lowercase(Locale.ROOT)
                        if (low.contains("mono") || low.contains("courier") || low.contains("consolas")) mono = true
                    }
                    attrAnyNs(p, "text-position")?.let { pos ->
                        val low = pos.lowercase(Locale.ROOT)
                        scriptKind = when {
                            low.startsWith("super") -> "sup"
                            low.startsWith("sub") -> "sub"
                            else -> {
                                val pct = low.substringBefore('%').trim().toDoubleOrNull()
                                when {
                                    pct != null && pct >= 10.0 -> "sup"
                                    pct != null && pct <= -10.0 -> "sub"
                                    else -> null
                                }
                            }
                        }
                    }
                }
                "table-column-properties" -> {
                    parseLengthIn(attrAnyNs(p, "column-width"))?.let { colWidthIn = it }
                }
                "table-row-properties" -> {
                    parseLengthIn(attrAnyNs(p, "row-height"))?.let { rowHeightIn = it }
                        ?: parseLengthIn(attrAnyNs(p, "min-row-height"))?.let { rowHeightIn = it }
                }
                "table-cell-properties" -> {
                    normalizeHex(attrAnyNs(p, "background-color"))?.let { cellBgHex = it }
                    if (cellBgHex == null && attrAnyNs(p, "fill") == "solid") {
                        normalizeHex(attrAnyNs(p, "fill-color"))?.let { cellBgHex = it }
                    }
                    attrAnyNs(p, "vertical-align")?.let { va ->
                        cellVAlign = when (va) {
                            "top" -> "top"
                            "bottom" -> "bottom"
                            "middle" -> "middle"
                            else -> cellVAlign
                        }
                    }
                }
            }
        }

        return OdfStyle(
            name = name,
            family = family,
            parentName = parentName,
            fillType = fillType,
            fillColorHex = fillColorHex,
            fillGradientName = fillGradientName,
            fillImageName = fillImageName,
            opacity = opacity,
            pageHidden = pageHidden,
            strokeType = strokeType,
            strokeColorHex = strokeColorHex,
            strokeWidthIn = strokeWidthIn,
            vAlign = vAlign,
            padTIn = padTIn,
            padRIn = padRIn,
            padBIn = padBIn,
            padLIn = padLIn,
            clipRect = clipRect,
            textAlign = textAlign,
            marLIn = marLIn,
            indentIn = indentIn,
            marTIn = marTIn,
            marBIn = marBIn,
            lineHeightFactor = lineHeightFactor,
            lineHeightPt = lineHeightPt,
            fontSizePt = fontSizePt,
            fontSizeScale = fontSizeScale,
            bold = bold,
            italic = italic,
            underline = underline,
            strike = strike,
            colorHex = colorHex,
            mono = mono,
            scriptKind = scriptKind,
            colWidthIn = colWidthIn,
            rowHeightIn = rowHeightIn,
            cellBgHex = cellBgHex,
            cellVAlign = cellVAlign,
        )
    }

    private fun resolveBackgroundInfo(st: OdfStyle?, ctx: StyleContext): Triple<String?, String?, String?> {
        if (st == null) return Triple(null, null, null)
        return when (st.fillType) {
            "none" -> Triple(null, null, null)
            "solid" -> {
                val hex = st.fillColorHex ?: return Triple(null, null, null)
                Triple(colorToCss(hex, st.opacity ?: 1.0), hex, null)
            }
            "gradient" -> {
                val grad = st.fillGradientName?.let { ctx.gradients[it] } ?: return Triple(null, null, null)
                val css = "linear-gradient(${fmt(grad.angleDeg)}deg,#${grad.startHex} 0%,#${grad.endHex} 100%)"
                Triple(css, grad.startHex, null)
            }
            "bitmap" -> {
                val url = st.fillImageName?.let { ctx.fillImages[it] }
                Triple(null, null, url)
            }
            else -> {
                val hex = st.fillColorHex
                if (hex != null) Triple(colorToCss(hex, st.opacity ?: 1.0), hex, null) else Triple(null, null, null)
            }
        }
    }

    private fun parseDrawPage(
        p: XmlPullParser,
        dims: PageDims,
        master: MasterPageInfo?,
        ctx: StyleContext,
        zip: ZipFile,
        zipIndex: Map<String, ZipEntry>,
        mediaStore: OoxmlMediaStore,
    ): Pair<String, Boolean> {
        val pageDepth = p.depth
        val pageStyleName = attrAnyNs(p, "style-name")
        val pageStyle = ctx.resolve(pageStyleName, useMasterScope = false)
        val isHidden = pageStyle?.pageHidden == true ||
            attrAnyNs(p, "visibility").equals("hidden", ignoreCase = true)
        val (pageBgCss, pageBgHex, pageBgImg) = resolveBackgroundInfo(pageStyle, ctx)

        val effBgCss = pageBgCss ?: master?.bgCss
        val effBgHex = pageBgHex ?: master?.bgHex
        val effBgImg = pageBgImg ?: master?.bgImg

        val innerSb = StringBuilder(2048)
        while (true) {
            val ev = p.next()
            if (ev == XmlPullParser.END_DOCUMENT || (ev == XmlPullParser.END_TAG && p.depth == pageDepth)) break
            if (ev != XmlPullParser.START_TAG) continue
            parseShapeElement(
                p = p,
                dims = dims,
                slideBgHex = effBgHex,
                ctx = ctx,
                zip = zip,
                zipIndex = zipIndex,
                mediaStore = mediaStore,
                sb = innerSb,
                skipPlaceholders = false,
                useMasterScope = false,
                groupOffset = GroupOffset(),
                groupDepth = 0,
            )
        }

        val aspectPct = ((dims.hIn / dims.wIn) * 100.0).coerceIn(25.0, 200.0)
        val aspectRatio = (dims.wIn / dims.hIn).coerceIn(0.5, 4.0)
        val isDarkSlide = effBgImg != null || isDarkHexColor(effBgHex)
        val slideClass = if (isDarkSlide) "slide slide-dark" else "slide slide-light"

        val sb = StringBuilder(innerSb.length + (master?.decorHtml?.length ?: 0) + 192)
        sb.append("<section class=\"").append(slideClass).append("\" style=\"--ar:").append(fmt(aspectRatio))
            .append(";padding-top:").append(fmt(aspectPct)).append("%;")
        if (!effBgCss.isNullOrEmpty()) {
            sb.append("background:").append(effBgCss).append(';')
        }
        sb.append("\"><div class=\"slide-inner\">")
        if (!effBgImg.isNullOrEmpty()) {
            sb.append("<img loading=\"lazy\" src=\"").append(effBgImg)
                .append("\" style=\"position:absolute;inset:0;width:100%;height:100%;object-fit:cover;pointer-events:none;\"/>")
        }
        if (master != null && master.decorHtml.isNotEmpty()) {
            sb.append(master.decorHtml)
        }
        sb.append(innerSb)
        sb.append("</div></section></div>")
        return sb.toString() to isHidden
    }

    private fun parseShapeElement(
        p: XmlPullParser,
        dims: PageDims,
        slideBgHex: String?,
        ctx: StyleContext,
        zip: ZipFile,
        zipIndex: Map<String, ZipEntry>,
        mediaStore: OoxmlMediaStore,
        sb: StringBuilder,
        skipPlaceholders: Boolean,
        useMasterScope: Boolean,
        groupOffset: GroupOffset,
        groupDepth: Int,
    ) {
        when (p.name) {
            "notes", "animations", "par", "page-thumbnail", "annotation", "tracked-changes" -> skipElement(p)
            "g" -> {
                if (groupDepth >= MAX_GROUP_DEPTH) {
                    skipElement(p)
                    return
                }
                val gTf = parseTransform(attrAnyNs(p, "transform"))
                val nextOffset = groupOffset.compose(gTf)
                val gDepth = p.depth
                while (true) {
                    val ev = p.next()
                    if (ev == XmlPullParser.END_DOCUMENT || (ev == XmlPullParser.END_TAG && p.depth == gDepth)) break
                    if (ev != XmlPullParser.START_TAG) continue
                    parseShapeElement(
                        p, dims, slideBgHex, ctx, zip, zipIndex, mediaStore, sb,
                        skipPlaceholders, useMasterScope, nextOffset, groupDepth + 1,
                    )
                }
            }
            "frame" -> parseFrame(p, dims, slideBgHex, ctx, zip, zipIndex, mediaStore, sb, skipPlaceholders, useMasterScope, groupOffset)
            "custom-shape", "rect", "ellipse", "circle", "caption" ->
                parseGraphicShape(p, dims, slideBgHex, ctx, sb, skipPlaceholders, useMasterScope, groupOffset)
            "line", "connector" -> parseLineOrConnector(p, dims, ctx, useMasterScope, groupOffset, sb)
            "path", "polyline", "polygon" -> parseVectorShape(p, dims, slideBgHex, ctx, useMasterScope, groupOffset, sb)
        }
    }

    private fun parseFrame(
        p: XmlPullParser,
        dims: PageDims,
        slideBgHex: String?,
        ctx: StyleContext,
        zip: ZipFile,
        zipIndex: Map<String, ZipEntry>,
        mediaStore: OoxmlMediaStore,
        sb: StringBuilder,
        skipPlaceholders: Boolean,
        useMasterScope: Boolean,
        groupOffset: GroupOffset,
    ) {
        val fDepth = p.depth
        val presClass = attrAnyNs(p, "class")
        val isPlaceholder = !presClass.isNullOrEmpty() ||
            attrAnyNs(p, "placeholder").equals("true", ignoreCase = true)
        if (skipPlaceholders && isPlaceholder) {
            skipElement(p)
            return
        }
        if (presClass == "notes") {
            skipElement(p)
            return
        }

        val styleNames = collectStyleNames(p)
        val style = ctx.resolveMerged(styleNames, defaultFamily = "graphic", useMasterScope = useMasterScope)
        val tf = parseTransform(attrAnyNs(p, "transform"))
        val rawX = parseLengthIn(attrAnyNs(p, "x"))
        val rawY = parseLengthIn(attrAnyNs(p, "y"))
        val xIn = groupOffset.txIn + ((rawX ?: 0.0) + tf.txIn) * groupOffset.scaleX
        val yIn = groupOffset.tyIn + ((rawY ?: 0.0) + tf.tyIn) * groupOffset.scaleY
        val wIn = (parseLengthIn(attrAnyNs(p, "width")) ?: (dims.wIn * 0.85)) * abs(tf.scaleX * groupOffset.scaleX)
        val hIn = (parseLengthIn(attrAnyNs(p, "height")) ?: (dims.hIn * 0.2)) * abs(tf.scaleY * groupOffset.scaleY)
        val effRotDeg = tf.rotCssDeg + groupOffset.rotCssDeg

        var imgUrl: String? = null
        val textSb = StringBuilder()
        val tableSb = StringBuilder()

        while (true) {
            val ev = p.next()
            if (ev == XmlPullParser.END_DOCUMENT || (ev == XmlPullParser.END_TAG && p.depth == fDepth)) break
            if (ev != XmlPullParser.START_TAG) continue
            when (p.name) {
                "text-box" -> {
                    val (_, bgHexFromStyle, _) = resolveBackgroundInfo(style, ctx)
                    val bgHex = bgHexFromStyle ?: slideBgHex
                    val defHex = style?.colorHex ?: if (isDarkHexColor(bgHex)) "f8fafc" else "0f172a"
                    val defPt = style?.fontSizePt ?: defaultPtForPresClass(presClass)
                    parseTextContainer(p, dims.wIn, ctx, style, defHex, defPt, presClass, useMasterScope, defaultCenterAlign = false, out = textSb)
                }
                "image" -> {
                    val candidateUrl = readDrawImageElement(p, zip, zipIndex, mediaStore, ctx)
                    if (imgUrl == null && candidateUrl != null) {
                        imgUrl = candidateUrl
                    }
                }
                "table" -> {
                    parseOdfTable(p, dims.wIn, ctx, useMasterScope, tableSb)
                }
                "object", "object-ole", "plugin" -> skipElement(p)
            }
        }

        val leftPct = (xIn / dims.wIn) * 100.0
        val topPct = (yIn / dims.hIn) * 100.0
        val wPct = (wIn / dims.wIn).coerceAtLeast(0.005) * 100.0
        val hPct = (hIn / dims.hIn).coerceAtLeast(0.005) * 100.0
        val flipH = (tf.scaleX * groupOffset.scaleX) < 0.0
        val flipV = (tf.scaleY * groupOffset.scaleY) < 0.0
        val rotCss = buildTransformCss(effRotDeg, tf.hasRotate, flipH && textSb.isEmpty() && tableSb.isEmpty(), flipV && textSb.isEmpty() && tableSb.isEmpty())

        if (tableSb.isNotEmpty()) {
            sb.append("<div style=\"position:absolute;left:").append(fmt(leftPct))
                .append("%;top:").append(fmt(topPct)).append("%;width:")
                .append(fmt(wPct)).append("%;height:").append(fmt(hPct))
                .append("%;overflow:hidden;").append(rotCss).append("\">")
                .append(tableSb).append("</div>")
            return
        }

        if (imgUrl != null && textSb.isEmpty()) {
            val clip = style?.clipRect
            if (clip != null && wIn > 0.05 && hIn > 0.05) {
                val ct = (clip[0] / hIn).coerceIn(0.0, 0.9)
                val cr = (clip[1] / wIn).coerceIn(0.0, 0.9)
                val cb = (clip[2] / hIn).coerceIn(0.0, 0.9)
                val cl = (clip[3] / wIn).coerceIn(0.0, 0.9)
                val visW = (1.0 - cl - cr).coerceAtLeast(0.05)
                val visH = (1.0 - ct - cb).coerceAtLeast(0.05)
                sb.append("<div class=\"pic-wrap\" style=\"left:").append(fmt(leftPct))
                    .append("%;top:").append(fmt(topPct)).append("%;width:")
                    .append(fmt(wPct)).append("%;height:").append(fmt(hPct)).append("%;")
                    .append(rotCss).append("\"><img loading=\"lazy\" src=\"").append(imgUrl)
                    .append("\" style=\"position:absolute;left:").append(fmt(-(cl / visW) * 100.0))
                    .append("%;top:").append(fmt(-(ct / visH) * 100.0))
                    .append("%;width:").append(fmt((1.0 / visW) * 100.0))
                    .append("%;height:").append(fmt((1.0 / visH) * 100.0))
                    .append("%;object-fit:fill;\"/></div>")
            } else {
                sb.append("<img loading=\"lazy\" src=\"").append(imgUrl)
                    .append("\" style=\"position:absolute;left:").append(fmt(leftPct))
                    .append("%;top:").append(fmt(topPct)).append("%;width:")
                    .append(fmt(wPct)).append("%;height:").append(fmt(hPct))
                    .append("%;object-fit:fill;").append(rotCss).append("\"/>")
            }
            return
        }

        val (fillCss, fillHex, fillImg) = resolveBackgroundInfo(style, ctx)
        val strokeCss = buildStrokeCss(style, dims.wIn)
        if (textSb.isEmpty() && fillCss == null && fillImg == null && strokeCss == null) return

        emitOdfShapeBox(
            leftPct = leftPct,
            topPct = topPct,
            wPct = wPct,
            hPct = hPct,
            slideWIn = dims.wIn,
            style = style,
            presClass = presClass,
            defaultCenterV = false,
            fillCss = fillCss,
            fillHex = fillHex,
            fillImg = fillImg ?: imgUrl,
            strokeCss = strokeCss,
            borderRadiusCss = null,
            rotCss = rotCss,
            textHtml = textSb,
            sb = sb,
        )
    }

    /** Reads `<draw:image>` supporting both `xlink:href` archive paths and inline `<office:binary-data>` base64. */
    private fun readDrawImageElement(
        p: XmlPullParser,
        zip: ZipFile,
        zipIndex: Map<String, ZipEntry>,
        mediaStore: OoxmlMediaStore,
        ctx: StyleContext,
    ): String? {
        val imgDepth = p.depth
        val href = attrAnyNs(p, "href")
        var inlineBase64: String? = null
        while (true) {
            val ev = p.next()
            if (ev == XmlPullParser.END_DOCUMENT || (ev == XmlPullParser.END_TAG && p.depth == imgDepth)) break
            if (ev == XmlPullParser.START_TAG && p.name == "binary-data") {
                inlineBase64 = safeNextText(p)
            }
        }
        if (!href.isNullOrEmpty()) {
            val norm = href.trimStart('/').removePrefix("./")
            OoxmlHelper.getMediaAssetUrl(zip, norm, mediaStore, zipIndex)?.let { return it }
        }
        if (!inlineBase64.isNullOrBlank()) {
            val cleaned = WHITESPACE_REGEX.replace(inlineBase64, "")
            val decoded = runCatching { Base64.getDecoder().decode(cleaned) }.getOrNull()
            if (decoded != null && decoded.isNotEmpty()) {
                val key = "inline_odp_${ctx.inlineMediaCounter++}"
                return OoxmlHelper.registerInlineMediaBytes(key, decoded, mediaStore)
            }
        }
        return null
    }

    private fun parseGraphicShape(
        p: XmlPullParser,
        dims: PageDims,
        slideBgHex: String?,
        ctx: StyleContext,
        sb: StringBuilder,
        skipPlaceholders: Boolean,
        useMasterScope: Boolean,
        groupOffset: GroupOffset,
    ) {
        val tagName = p.name
        val sDepth = p.depth
        val presClass = attrAnyNs(p, "class")
        if (skipPlaceholders && !presClass.isNullOrEmpty()) {
            skipElement(p)
            return
        }

        val styleNames = collectStyleNames(p)
        val style = ctx.resolveMerged(styleNames, defaultFamily = "graphic", useMasterScope = useMasterScope)
        val tf = parseTransform(attrAnyNs(p, "transform"))
        val rawX = parseLengthIn(attrAnyNs(p, "x"))
        val rawY = parseLengthIn(attrAnyNs(p, "y"))
        val xIn = groupOffset.txIn + ((rawX ?: 0.0) + tf.txIn) * groupOffset.scaleX
        val yIn = groupOffset.tyIn + ((rawY ?: 0.0) + tf.tyIn) * groupOffset.scaleY
        val wIn = (parseLengthIn(attrAnyNs(p, "width")) ?: 0.0) * abs(tf.scaleX * groupOffset.scaleX)
        val hIn = (parseLengthIn(attrAnyNs(p, "height")) ?: 0.0) * abs(tf.scaleY * groupOffset.scaleY)
        val cornerRadiusIn = parseLengthIn(attrAnyNs(p, "corner-radius"))
        val effRotDeg = tf.rotCssDeg + groupOffset.rotCssDeg

        var enhancedType: String? = null
        val textSb = StringBuilder()
        val (fillCss, fillHex, fillImg) = resolveBackgroundInfo(style, ctx)
        val bgHex = fillHex ?: slideBgHex
        val defHex = style?.colorHex ?: if (isDarkHexColor(bgHex)) "f8fafc" else "0f172a"
        val defPt = style?.fontSizePt ?: 16.0
        val defaultCenterText = tagName == "custom-shape" || tagName == "ellipse" || tagName == "circle"

        var paraCount = 0
        while (true) {
            val ev = p.next()
            if (ev == XmlPullParser.END_DOCUMENT || (ev == XmlPullParser.END_TAG && p.depth == sDepth)) break
            if (ev != XmlPullParser.START_TAG) continue
            when (p.name) {
                "enhanced-geometry" -> {
                    enhancedType = attrAnyNs(p, "type") ?: enhancedType
                    skipElement(p)
                }
                "text-box" -> {
                    parseTextContainer(p, dims.wIn, ctx, style, defHex, defPt, presClass, useMasterScope, defaultCenterText, textSb)
                }
                "p", "h" -> {
                    parseParagraphElement(p, dims.wIn, ctx, style, defHex, defPt, presClass, useMasterScope, defaultCenterText, null, 0, paraCount, textSb)
                    paraCount++
                }
                "list" -> {
                    paraCount = parseListElement(p, dims.wIn, ctx, style, defHex, defPt, presClass, useMasterScope, defaultCenterText, null, 1, paraCount, textSb)
                }
            }
        }

        if (wIn <= 0.005 && hIn <= 0.005) return
        val strokeCss = buildStrokeCss(style, dims.wIn)
        if (textSb.isEmpty() && fillCss == null && fillImg == null && strokeCss == null) return

        val leftPct = (xIn / dims.wIn) * 100.0
        val topPct = (yIn / dims.hIn) * 100.0
        val wPct = (wIn / dims.wIn).coerceAtLeast(0.002) * 100.0
        val hPct = (hIn / dims.hIn).coerceAtLeast(0.002) * 100.0
        val flipH = (tf.scaleX * groupOffset.scaleX) < 0.0
        val flipV = (tf.scaleY * groupOffset.scaleY) < 0.0
        val rotCss = buildTransformCss(effRotDeg, tf.hasRotate, flipH && textSb.isEmpty(), flipV && textSb.isEmpty())
        val radiusCss = when {
            tagName == "ellipse" || tagName == "circle" || enhancedType == "ellipse" -> "50%"
            cornerRadiusIn != null && cornerRadiusIn > 0.005 -> "${fmt(((cornerRadiusIn / dims.wIn) * 100.0).coerceAtMost(10.0))}cqw"
            enhancedType?.contains("round-rectangle", ignoreCase = true) == true -> "0.8cqw"
            else -> null
        }

        emitOdfShapeBox(
            leftPct = leftPct,
            topPct = topPct,
            wPct = wPct,
            hPct = hPct,
            slideWIn = dims.wIn,
            style = style,
            presClass = presClass,
            defaultCenterV = defaultCenterText,
            fillCss = fillCss,
            fillHex = fillHex,
            fillImg = fillImg,
            strokeCss = strokeCss,
            borderRadiusCss = radiusCss,
            rotCss = rotCss,
            textHtml = textSb,
            sb = sb,
        )
    }

    /** Renders `<draw:path>`, `<draw:polyline>`, and `<draw:polygon>` as crisp proportional inline SVGs. */
    private fun parseVectorShape(
        p: XmlPullParser,
        dims: PageDims,
        slideBgHex: String?,
        ctx: StyleContext,
        useMasterScope: Boolean,
        groupOffset: GroupOffset,
        sb: StringBuilder,
    ) {
        val tagName = p.name
        val vDepth = p.depth
        val styleNames = collectStyleNames(p)
        val style = ctx.resolveMerged(styleNames, defaultFamily = "graphic", useMasterScope = useMasterScope)
        val tf = parseTransform(attrAnyNs(p, "transform"))
        val rawX = parseLengthIn(attrAnyNs(p, "x"))
        val rawY = parseLengthIn(attrAnyNs(p, "y"))
        val xIn = groupOffset.txIn + ((rawX ?: 0.0) + tf.txIn) * groupOffset.scaleX
        val yIn = groupOffset.tyIn + ((rawY ?: 0.0) + tf.tyIn) * groupOffset.scaleY
        val wIn = (parseLengthIn(attrAnyNs(p, "width")) ?: 0.0) * abs(tf.scaleX * groupOffset.scaleX)
        val hIn = (parseLengthIn(attrAnyNs(p, "height")) ?: 0.0) * abs(tf.scaleY * groupOffset.scaleY)
        val viewBox = attrAnyNs(p, "viewBox")?.trim()?.takeIf { it.isNotEmpty() } ?: "0 0 1000 1000"
        val pathD = attrAnyNs(p, "d")?.trim()
        val points = attrAnyNs(p, "points")?.trim()
        val effRotDeg = tf.rotCssDeg + groupOffset.rotCssDeg

        val (_, fillHex, _) = resolveBackgroundInfo(style, ctx)
        val bgHex = fillHex ?: slideBgHex
        val defHex = style?.colorHex ?: if (isDarkHexColor(bgHex)) "f8fafc" else "0f172a"
        val textSb = StringBuilder()
        var paraCount = 0
        while (true) {
            val ev = p.next()
            if (ev == XmlPullParser.END_DOCUMENT || (ev == XmlPullParser.END_TAG && p.depth == vDepth)) break
            if (ev != XmlPullParser.START_TAG) continue
            if (p.name == "p" || p.name == "h") {
                parseParagraphElement(p, dims.wIn, ctx, style, defHex, style?.fontSizePt ?: 14.0, null, useMasterScope, true, null, 0, paraCount, textSb)
                paraCount++
            }
        }

        if (wIn <= 0.005 && hIn <= 0.005) return
        val hasGeom = (tagName == "path" && !pathD.isNullOrEmpty()) ||
            ((tagName == "polyline" || tagName == "polygon") && !points.isNullOrEmpty())
        if (!hasGeom) return

        val leftPct = (xIn / dims.wIn) * 100.0
        val topPct = (yIn / dims.hIn) * 100.0
        val wPct = (wIn / dims.wIn).coerceAtLeast(0.002) * 100.0
        val hPct = (hIn / dims.hIn).coerceAtLeast(0.002) * 100.0
        val flipH = (tf.scaleX * groupOffset.scaleX) < 0.0
        val flipV = (tf.scaleY * groupOffset.scaleY) < 0.0
        val rotCss = buildTransformCss(effRotDeg, tf.hasRotate, flipH, flipV)

        val svgFill = when {
            tagName == "polyline" || style?.fillType == "none" -> "none"
            fillHex != null -> colorToCss(fillHex, style?.opacity ?: 1.0)
            else -> "none"
        }
        val svgStroke = if (style?.strokeType == "none") {
            "none"
        } else {
            val sh = style?.strokeColorHex ?: if (svgFill == "none") "475569" else null
            if (sh != null) colorToCss(sh, style?.opacity ?: 1.0) else "none"
        }
        val swCqw = (((style?.strokeWidthIn ?: 0.015) / dims.wIn) * 100.0).coerceIn(0.12, 1.8)

        sb.append("<svg class=\"cxn-svg\" viewBox=\"").append(htmlEscape(viewBox))
            .append("\" preserveAspectRatio=\"none\" style=\"left:").append(fmt(leftPct))
            .append("%;top:").append(fmt(topPct)).append("%;width:").append(fmt(wPct))
            .append("%;height:").append(fmt(hPct)).append("%;").append(rotCss).append("\">")
        when (tagName) {
            "path" -> {
                sb.append("<path d=\"").append(htmlEscape(pathD ?: "")).append("\" fill=\"")
                    .append(svgFill).append("\" stroke=\"").append(svgStroke)
                    .append("\" stroke-width=\"").append(fmt(swCqw)).append("cqw\" vector-effect=\"non-scaling-stroke\"/>")
            }
            "polyline" -> {
                sb.append("<polyline points=\"").append(htmlEscape(points ?: ""))
                    .append("\" fill=\"none\" stroke=\"").append(svgStroke)
                    .append("\" stroke-width=\"").append(fmt(swCqw)).append("cqw\" vector-effect=\"non-scaling-stroke\"/>")
            }
            else -> {
                sb.append("<polygon points=\"").append(htmlEscape(points ?: ""))
                    .append("\" fill=\"").append(svgFill).append("\" stroke=\"").append(svgStroke)
                    .append("\" stroke-width=\"").append(fmt(swCqw)).append("cqw\" vector-effect=\"non-scaling-stroke\"/>")
            }
        }
        sb.append("</svg>")

        if (textSb.isNotEmpty()) {
            sb.append("<div class=\"sp sp-ctr\" style=\"left:").append(fmt(leftPct))
                .append("%;top:").append(fmt(topPct)).append("%;width:").append(fmt(wPct))
                .append("%;height:").append(fmt(hPct)).append("%;").append(rotCss)
                .append("\"><div class=\"sp-content\">").append(textSb).append("</div></div>")
        }
    }

    private fun parseLineOrConnector(
        p: XmlPullParser,
        dims: PageDims,
        ctx: StyleContext,
        useMasterScope: Boolean,
        groupOffset: GroupOffset,
        sb: StringBuilder,
    ) {
        val style = ctx.resolveMerged(collectStyleNames(p), defaultFamily = "graphic", useMasterScope = useMasterScope)
        val x1 = groupOffset.txIn + (parseLengthIn(attrAnyNs(p, "x1")) ?: 0.0) * groupOffset.scaleX
        val y1 = groupOffset.tyIn + (parseLengthIn(attrAnyNs(p, "y1")) ?: 0.0) * groupOffset.scaleY
        val x2 = groupOffset.txIn + (parseLengthIn(attrAnyNs(p, "x2")) ?: 0.0) * groupOffset.scaleX
        val y2 = groupOffset.tyIn + (parseLengthIn(attrAnyNs(p, "y2")) ?: 0.0) * groupOffset.scaleY
        skipElement(p)

        if (style?.strokeType == "none") return
        val strokeHex = style?.strokeColorHex ?: "475569"
        val strokeWIn = style?.strokeWidthIn ?: 0.015
        val dashed = style?.strokeType == "dash"

        val minX = minOf(x1, x2); val maxX = maxOf(x1, x2)
        val minY = minOf(y1, y2); val maxY = maxOf(y1, y2)
        val wIn = maxX - minX
        val hIn = maxY - minY
        if (wIn <= 0.005 && hIn <= 0.005) return

        val leftPct = (minX / dims.wIn) * 100.0
        val topPct = (minY / dims.hIn) * 100.0
        val wPct = (wIn / dims.wIn).coerceAtLeast(0.002) * 100.0
        val hPct = (hIn / dims.hIn).coerceAtLeast(0.002) * 100.0
        val sx1 = if (wIn <= 0.01) "50" else if (x1 <= x2) "0" else "100"
        val sx2 = if (wIn <= 0.01) "50" else if (x1 <= x2) "100" else "0"
        val sy1 = if (hIn <= 0.01) "50" else if (y1 <= y2) "0" else "100"
        val sy2 = if (hIn <= 0.01) "50" else if (y1 <= y2) "100" else "0"
        val swCqw = ((strokeWIn / dims.wIn) * 100.0).coerceIn(0.12, 1.8)

        sb.append("<svg class=\"cxn-svg\" viewBox=\"0 0 100 100\" preserveAspectRatio=\"none\" style=\"left:")
            .append(fmt(leftPct)).append("%;top:").append(fmt(topPct)).append("%;width:")
            .append(fmt(wPct)).append("%;height:").append(fmt(hPct)).append("%;\">")
            .append("<line x1=\"").append(sx1).append("\" y1=\"").append(sy1)
            .append("\" x2=\"").append(sx2).append("\" y2=\"").append(sy2)
            .append("\" stroke=\"").append(colorToCss(strokeHex, style?.opacity ?: 1.0))
            .append("\" stroke-width=\"").append(fmt(swCqw)).append("cqw\" vector-effect=\"non-scaling-stroke\"")
        if (dashed) sb.append(" stroke-dasharray=\"6 4\"")
        sb.append("/></svg>")
    }

    private fun buildTransformCss(
        rotDeg: Double,
        fromOdfTransform: Boolean,
        flipH: Boolean = false,
        flipV: Boolean = false,
    ): String {
        val parts = ArrayList<String>(3)
        if (abs(rotDeg) > 0.5) parts.add("rotate(${fmt(rotDeg)}deg)")
        if (flipH) parts.add("scaleX(-1)")
        if (flipV) parts.add("scaleY(-1)")
        if (parts.isEmpty()) return ""
        val orig = if (fromOdfTransform && abs(rotDeg) > 0.5) "transform-origin:0 0;" else ""
        return "${orig}transform:${parts.joinToString(" ")};"
    }

    private fun emitOdfShapeBox(
        leftPct: Double,
        topPct: Double,
        wPct: Double,
        hPct: Double,
        slideWIn: Double,
        style: OdfStyle?,
        presClass: String?,
        defaultCenterV: Boolean,
        fillCss: String?,
        fillHex: String?,
        fillImg: String?,
        strokeCss: String?,
        borderRadiusCss: String?,
        rotCss: String,
        textHtml: StringBuilder,
        sb: StringBuilder,
    ) {
        val anchorClass = when (style?.vAlign) {
            "middle" -> " sp-ctr"
            "bottom" -> " sp-bot"
            "top" -> ""
            else -> if (defaultCenterV || presClass == "title") " sp-ctr" else ""
        }
        val opacity = style?.opacity ?: 1.0
        val spClass = when {
            fillCss == null -> "sp$anchorClass"
            fillHex != null && opacity >= 0.45 && isDarkHexColor(fillHex) -> "sp sp-dark-fill$anchorClass"
            fillHex != null && opacity >= 0.45 && isSaturatedAccentHex(fillHex) -> "sp sp-accent-fill$anchorClass"
            opacity >= 0.85 -> "sp sp-light-fill$anchorClass"
            else -> "sp$anchorClass"
        }

        val padT = (((style?.padTIn ?: 0.05) / slideWIn) * 100.0).coerceIn(0.0, 4.0)
        val padR = (((style?.padRIn ?: 0.09) / slideWIn) * 100.0).coerceIn(0.0, 5.0)
        val padB = (((style?.padBIn ?: 0.05) / slideWIn) * 100.0).coerceIn(0.0, 4.0)
        val padL = (((style?.padLIn ?: 0.09) / slideWIn) * 100.0).coerceIn(0.0, 5.0)

        sb.append("<div class=\"").append(spClass).append("\" style=\"left:").append(fmt(leftPct))
            .append("%;top:").append(fmt(topPct)).append("%;width:").append(fmt(wPct))
            .append("%;height:").append(fmt(hPct)).append("%;")
        if (textHtml.isNotEmpty()) {
            sb.append("padding:").append(fmt(padT)).append("cqw ").append(fmt(padR)).append("cqw ")
                .append(fmt(padB)).append("cqw ").append(fmt(padL)).append("cqw;")
        }
        if (fillCss != null) sb.append("background:").append(fillCss).append(';')
        if (strokeCss != null) sb.append("border:").append(strokeCss).append(';')
        if (borderRadiusCss != null) sb.append("border-radius:").append(borderRadiusCss).append(';')
        if (!fillImg.isNullOrEmpty()) sb.append("overflow:hidden;")
        if (rotCss.isNotEmpty()) sb.append(rotCss)
        sb.append("\">")
        if (!fillImg.isNullOrEmpty()) {
            sb.append("<img loading=\"lazy\" src=\"").append(fillImg)
                .append("\" style=\"position:absolute;inset:0;width:100%;height:100%;object-fit:cover;z-index:0;\"/>")
        }
        if (textHtml.isNotEmpty()) {
            sb.append("<div class=\"sp-content\" style=\"position:relative;z-index:1;\">").append(textHtml).append("</div>")
        }
        sb.append("</div>")
    }

    private fun parseTextContainer(
        p: XmlPullParser,
        slideWIn: Double,
        ctx: StyleContext,
        shapeStyle: OdfStyle?,
        defaultTextHex: String,
        defaultFontPt: Double,
        presClass: String?,
        useMasterScope: Boolean,
        defaultCenterAlign: Boolean,
        out: StringBuilder,
    ) {
        val tbDepth = p.depth
        var paraCount = 0
        while (true) {
            val ev = p.next()
            if (ev == XmlPullParser.END_DOCUMENT || (ev == XmlPullParser.END_TAG && p.depth == tbDepth)) break
            if (ev != XmlPullParser.START_TAG) continue
            when (p.name) {
                "p", "h" -> {
                    parseParagraphElement(p, slideWIn, ctx, shapeStyle, defaultTextHex, defaultFontPt, presClass, useMasterScope, defaultCenterAlign, null, 0, paraCount, out)
                    paraCount++
                }
                "list" -> {
                    paraCount = parseListElement(p, slideWIn, ctx, shapeStyle, defaultTextHex, defaultFontPt, presClass, useMasterScope, defaultCenterAlign, null, 1, paraCount, out)
                }
            }
        }
    }

    private fun parseListElement(
        p: XmlPullParser,
        slideWIn: Double,
        ctx: StyleContext,
        shapeStyle: OdfStyle?,
        defaultTextHex: String,
        defaultFontPt: Double,
        presClass: String?,
        useMasterScope: Boolean,
        defaultCenterAlign: Boolean,
        inheritedListStyle: String?,
        level: Int,
        initialParaCount: Int,
        out: StringBuilder,
    ): Int {
        val lDepth = p.depth
        val listStyleName = attrAnyNs(p, "style-name") ?: inheritedListStyle
        val levelDef = listStyleName?.let { ctx.listStyles[it]?.get(level) }
        var itemNum = 0
        var paraCount = initialParaCount
        while (true) {
            val ev = p.next()
            if (ev == XmlPullParser.END_DOCUMENT || (ev == XmlPullParser.END_TAG && p.depth == lDepth)) break
            if (ev != XmlPullParser.START_TAG) continue
            if (p.name == "list-item" || p.name == "list-header") {
                val isHeader = p.name == "list-header"
                val liDepth = p.depth
                var firstParaInItem = true
                while (true) {
                    val iev = p.next()
                    if (iev == XmlPullParser.END_DOCUMENT || (iev == XmlPullParser.END_TAG && p.depth == liDepth)) break
                    if (iev != XmlPullParser.START_TAG) continue
                    when (p.name) {
                        "p", "h" -> {
                            val prefix = if (!isHeader && firstParaInItem) {
                                if (levelDef?.isOrdered == true) "${++itemNum}. " else "${htmlEscape(levelDef?.bulletChar ?: "•")} "
                            } else {
                                null
                            }
                            parseParagraphElement(p, slideWIn, ctx, shapeStyle, defaultTextHex, defaultFontPt, presClass, useMasterScope, defaultCenterAlign, prefix, level, paraCount, out, levelDef)
                            firstParaInItem = false
                            paraCount++
                        }
                        "list" -> {
                            paraCount = parseListElement(p, slideWIn, ctx, shapeStyle, defaultTextHex, defaultFontPt, presClass, useMasterScope, defaultCenterAlign, listStyleName, (level + 1).coerceAtMost(9), paraCount, out)
                        }
                    }
                }
            }
        }
        return paraCount
    }

    private fun parseParagraphElement(
        p: XmlPullParser,
        slideWIn: Double,
        ctx: StyleContext,
        shapeStyle: OdfStyle?,
        defaultTextHex: String,
        defaultFontPt: Double,
        presClass: String?,
        useMasterScope: Boolean,
        defaultCenterAlign: Boolean,
        listPrefix: String?,
        listLevel: Int,
        paraCount: Int,
        out: StringBuilder,
        listLevelDef: ListLevelDef? = null,
    ) {
        val pDepth = p.depth
        val pStyle = ctx.resolve(attrAnyNs(p, "style-name"), useMasterScope)
        val baseStyle = when {
            shapeStyle != null && pStyle != null -> pStyle.mergeOver(shapeStyle)
            else -> pStyle ?: shapeStyle
        }
        val runs = StringBuilder()

        fun resolveEffectiveFontPt(eff: OdfStyle?): Double {
            val base = eff?.fontSizePt ?: defaultFontPt
            val scaled = if (eff?.fontSizePt == null && eff?.fontSizeScale != null) base * eff.fontSizeScale else base
            return scaled.coerceIn(4.0, 144.0)
        }

        fun appendStyledSpan(rawText: String, spanStyle: OdfStyle?, href: String? = null) {
            if (rawText.isEmpty()) return
            val eff = if (spanStyle != null) spanStyle.mergeOver(baseStyle) else baseStyle
            val sz = resolveEffectiveFontPt(eff)
            val scriptMul = if (eff?.scriptKind != null) 0.68 else 1.0
            val cqwStr = fmt(((sz * scriptMul / (slideWIn * 72.0)) * 100.0).coerceIn(0.35, 18.0))
            val effCol = eff?.colorHex ?: defaultTextHex
            val isAccent = isSaturatedAccentHex(effCol)
            val baseClass = when {
                isAccent -> "c-accent"
                isDarkHexColor(effCol) -> "t-dark"
                else -> ""
            }
            val scriptClass = when (eff?.scriptKind) {
                "sup" -> "sp-sup"
                "sub" -> "sp-sub"
                else -> ""
            }
            val cls = when {
                baseClass.isEmpty() -> scriptClass
                scriptClass.isEmpty() -> baseClass
                else -> "$baseClass $scriptClass"
            }
            val darkVar = if (isAccent) "--dc:#${brightenAccentForDark(effCol)};" else ""

            val safeHref = OoxmlHelper.sanitizeHref(href)
            if (safeHref != null) {
                runs.append("<a href=\"").append(htmlEscape(safeHref)).append("\" style=\"color:inherit;\">")
            }
            runs.append("<span")
            if (cls.isNotEmpty()) runs.append(" class=\"").append(cls).append('"')
            runs.append(" style=\"font-size:").append(cqwStr).append("vw;font-size:").append(cqwStr)
                .append("cqw;color:#").append(effCol).append(';').append(darkVar)
            if (eff?.bold == true) runs.append("font-weight:700;")
            if (eff?.italic == true) runs.append("font-style:italic;")
            if (eff?.mono == true) runs.append("font-family:ui-monospace,monospace;")
            val u = eff?.underline == true
            val s = eff?.strike == true
            if (u && s) runs.append("text-decoration:underline line-through;")
            else if (u) runs.append("text-decoration:underline;")
            else if (s) runs.append("text-decoration:line-through;")
            runs.append("\">").append(htmlEscape(rawText)).append("</span>")
            if (safeHref != null) runs.append("</a>")
        }

        fun readInlineContent(endDepth: Int, inheritedSpanStyle: OdfStyle?, inheritedHref: String?) {
            val pendingText = StringBuilder()
            fun flushPending() {
                if (pendingText.isNotEmpty()) {
                    appendStyledSpan(pendingText.toString(), inheritedSpanStyle, inheritedHref)
                    pendingText.setLength(0)
                }
            }
            while (true) {
                val ev = p.next()
                if (ev == XmlPullParser.END_DOCUMENT || (ev == XmlPullParser.END_TAG && p.depth == endDepth)) break
                when (ev) {
                    XmlPullParser.TEXT -> pendingText.append(p.text ?: "")
                    XmlPullParser.START_TAG -> when (p.name) {
                        "span" -> {
                            flushPending()
                            val st = ctx.resolve(attrAnyNs(p, "style-name"), useMasterScope)
                            val merged = if (st != null) st.mergeOver(inheritedSpanStyle) else inheritedSpanStyle
                            readInlineContent(p.depth, merged, inheritedHref)
                        }
                        "a" -> {
                            flushPending()
                            val href = attrAnyNs(p, "href") ?: inheritedHref
                            readInlineContent(p.depth, inheritedSpanStyle, href)
                        }
                        "s" -> {
                            val cnt = (attrAnyNs(p, "c")?.toIntOrNull() ?: 1).coerceIn(1, 32)
                            for (i in 0 until cnt) pendingText.append(' ')
                            skipElement(p)
                        }
                        "tab" -> {
                            flushPending()
                            runs.append("&emsp;")
                            skipElement(p)
                        }
                        "line-break" -> {
                            flushPending()
                            runs.append("<br/>")
                            skipElement(p)
                        }
                        "annotation", "note", "tracked-changes", "change-marks", "alphabetical-index-mark" -> {
                            flushPending()
                            skipElement(p)
                        }
                        else -> {
                            flushPending()
                            readInlineContent(p.depth, inheritedSpanStyle, inheritedHref)
                        }
                    }
                }
            }
            flushPending()
        }

        readInlineContent(pDepth, null, null)

        val pPt = resolveEffectiveFontPt(baseStyle)
        val pCqwStr = fmt(((pPt / (slideWIn * 72.0)) * 100.0).coerceIn(0.45, 18.0))
        val pColor = baseStyle?.colorHex ?: defaultTextHex
        val pClass = if (isDarkHexColor(pColor)) "sp-p t-dark" else "sp-p"

        if (runs.isNotEmpty()) {
            val align = baseStyle?.textAlign
                ?: if (defaultCenterAlign || presClass == "title" || presClass == "subtitle") "center" else "left"
            val marLIn = baseStyle?.marLIn ?: listLevelDef?.marLIn ?: (if (listLevel > 0) listLevel * 0.25 else 0.0)
            val indentIn = baseStyle?.indentIn ?: listLevelDef?.indentIn ?: 0.0
            val padLeftCqw = ((marLIn / slideWIn) * 100.0).coerceIn(0.0, 28.0)
            val indentCqw = ((indentIn / slideWIn) * 100.0).coerceIn(-padLeftCqw, 12.0)
            val rawLineH = baseStyle?.lineHeightFactor
                ?: baseStyle?.lineHeightPt?.let { it / pPt.coerceAtLeast(6.0) }
                ?: 1.16
            val lineH = rawLineH.coerceIn(0.95, 2.2)

            out.append("<div class=\"").append(pClass).append("\" style=\"text-align:").append(align)
                .append(";color:#").append(pColor)
                .append(";font-size:").append(pCqwStr).append("vw;font-size:").append(pCqwStr).append("cqw;")
                .append("line-height:").append(fmt(lineH)).append(';')
            if (padLeftCqw > 0.1) out.append("padding-left:").append(fmt(padLeftCqw)).append("cqw;")
            if (abs(indentCqw) > 0.1) out.append("text-indent:").append(fmt(indentCqw)).append("cqw;")
            baseStyle?.marTIn?.takeIf { it > 0.005 && paraCount > 0 }?.let { mt ->
                out.append("margin-top:").append(fmt(((mt / slideWIn) * 100.0).coerceAtMost(5.0))).append("cqw;")
            }
            baseStyle?.marBIn?.takeIf { it > 0.005 }?.let { mb ->
                out.append("margin-bottom:").append(fmt(((mb / slideWIn) * 100.0).coerceAtMost(5.0))).append("cqw;")
            }
            out.append("\">")
            if (!listPrefix.isNullOrEmpty()) out.append(listPrefix)
            out.append(runs).append("</div>")
        } else if (paraCount > 0) {
            out.append("<div class=\"sp-p sp-blank\" style=\"font-size:").append(pCqwStr)
                .append("vw;font-size:").append(pCqwStr).append("cqw;\">&nbsp;</div>")
        }
    }

    private data class OdfCell(
        val html: String,
        val bgHex: String?,
        val colSpan: Int = 1,
        val rowSpan: Int = 1,
        val vAlign: String? = null,
    )

    private data class OdfRow(
        val heightIn: Double?,
        val cells: List<OdfCell>,
    )

    private fun parseOdfTable(
        p: XmlPullParser,
        slideWIn: Double,
        ctx: StyleContext,
        useMasterScope: Boolean,
        sb: StringBuilder,
    ) {
        val tDepth = p.depth
        val colWidths = ArrayList<Double>()
        val rows = ArrayList<OdfRow>()
        while (true) {
            val ev = p.next()
            if (ev == XmlPullParser.END_DOCUMENT || (ev == XmlPullParser.END_TAG && p.depth == tDepth)) break
            if (ev != XmlPullParser.START_TAG) continue
            when (p.name) {
                "table-column" -> {
                    val rep = (attrAnyNs(p, "number-columns-repeated")?.toIntOrNull() ?: 1).coerceIn(1, 50)
                    val w = ctx.resolve(attrAnyNs(p, "style-name"), useMasterScope)?.colWidthIn ?: 1.0
                    for (i in 0 until rep) {
                        if (colWidths.size < 50) colWidths.add(w)
                    }
                    skipElement(p)
                }
                "table-row" -> {
                    val trDepth = p.depth
                    val rowRepeat = (attrAnyNs(p, "number-rows-repeated")?.toIntOrNull() ?: 1).coerceIn(1, 32)
                    val rowH = ctx.resolve(attrAnyNs(p, "style-name"), useMasterScope)?.rowHeightIn
                    val cells = ArrayList<OdfCell>()
                    while (true) {
                        val rev = p.next()
                        if (rev == XmlPullParser.END_DOCUMENT || (rev == XmlPullParser.END_TAG && p.depth == trDepth)) break
                        if (rev != XmlPullParser.START_TAG) continue
                        when (p.name) {
                            "covered-table-cell" -> skipElement(p)
                            "table-cell" -> {
                                val cellStyle = ctx.resolve(attrAnyNs(p, "style-name"), useMasterScope)
                                val colSpan = (attrAnyNs(p, "number-columns-spanned")?.toIntOrNull() ?: 1).coerceIn(1, 50)
                                val rowSpan = (attrAnyNs(p, "number-rows-spanned")?.toIntOrNull() ?: 1).coerceIn(1, 50)
                                val cellRepeat = (attrAnyNs(p, "number-columns-repeated")?.toIntOrNull() ?: 1).coerceIn(1, 50)
                                val bgHex = cellStyle?.cellBgHex ?: cellStyle?.fillColorHex
                                val defHex = if (needsWhiteInk(bgHex)) "f8fafc" else "0f172a"
                                val cellSb = StringBuilder()
                                parseTextContainer(p, slideWIn, ctx, cellStyle, defHex, 14.0, null, useMasterScope, defaultCenterAlign = false, out = cellSb)
                                val cellHtml = cellSb.toString()
                                val cell = OdfCell(cellHtml, bgHex, colSpan, rowSpan, cellStyle?.cellVAlign)
                                val maxCols = if (colWidths.isNotEmpty()) colWidths.size.coerceAtMost(50) else 50
                                val reps = if (cellHtml.isEmpty() && bgHex == null) minOf(cellRepeat, (maxCols - cells.size).coerceAtLeast(1)) else cellRepeat
                                for (r in 0 until reps) {
                                    if (cells.size < maxCols) cells.add(cell)
                                }
                            }
                        }
                    }
                    val hasAnyRowContent = cells.any { it.html.isNotEmpty() || it.bgHex != null }
                    val effectiveRowReps = if (hasAnyRowContent) rowRepeat else minOf(rowRepeat, 2)
                    for (rr in 0 until effectiveRowReps) {
                        if (rows.size < 200) rows.add(OdfRow(rowH, cells))
                    }
                }
            }
        }
        if (rows.isEmpty()) return

        sb.append("<table class=\"ppt-table\">")
        val totalColW = colWidths.sum()
        if (colWidths.isNotEmpty() && totalColW > 0.05) {
            sb.append("<colgroup>")
            for (cw in colWidths) {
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
                val wantsWhite = needsWhiteInk(c.bgHex)
                val tdClass = when {
                    c.bgHex == null -> if (idx == 0) "tc-light" else ""
                    wantsWhite -> "tc-dark"
                    isSaturatedAccentHex(c.bgHex) -> "tc-accent"
                    else -> "tc-light"
                }
                sb.append("<td")
                if (c.colSpan > 1) sb.append(" colspan=\"").append(c.colSpan).append('"')
                if (c.rowSpan > 1) sb.append(" rowspan=\"").append(c.rowSpan).append('"')
                if (tdClass.isNotEmpty()) sb.append(" class=\"").append(tdClass).append('"')
                if (c.bgHex != null || idx == 0 || c.vAlign != null) {
                    sb.append(" style=\"")
                    if (c.bgHex != null) {
                        sb.append("background:#").append(c.bgHex).append(';')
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
        sb.append("</table>")
    }

    private fun buildStrokeCss(style: OdfStyle?, slideWIn: Double): String? {
        if (style == null || style.strokeType == "none" || style.strokeType == null) return null
        val hex = style.strokeColorHex ?: return null
        val lw = (((style.strokeWidthIn ?: 0.014) / slideWIn) * 100.0).coerceIn(0.08, 1.2)
        val kind = if (style.strokeType == "dash") "dashed" else "solid"
        return "${fmt(lw)}cqw $kind ${colorToCss(hex, style.opacity ?: 1.0)}"
    }

    private fun defaultPtForPresClass(presClass: String?): Double =
        when (presClass) {
            "title" -> 32.0
            "subtitle" -> 20.0
            "footer", "date-time", "page-number" -> 11.0
            else -> 18.0
        }

    private fun needsWhiteInk(hex6: String?): Boolean {
        if (hex6 == null || hex6.length != 6) return false
        val r = hex6.substring(0, 2).toIntOrNull(16) ?: return false
        val g = hex6.substring(2, 4).toIntOrNull(16) ?: return false
        val b = hex6.substring(4, 6).toIntOrNull(16) ?: return false
        return (0.299 * r + 0.587 * g + 0.114 * b) < 135.0
    }

    private fun colorToCss(hex: String, alpha: Double): String {
        if (alpha >= 0.995) return "#$hex"
        val r = hex.substring(0, 2).toIntOrNull(16) ?: 0
        val g = hex.substring(2, 4).toIntOrNull(16) ?: 0
        val b = hex.substring(4, 6).toIntOrNull(16) ?: 0
        return "rgba($r,$g,$b,${fmt(alpha.coerceIn(0.0, 1.0))})"
    }

    private fun collectStyleNames(p: XmlPullParser): List<String> {
        var presStyle: String? = null
        var otherStyle: String? = null
        for (i in 0 until p.attributeCount) {
            if (p.getAttributeName(i) == "style-name") {
                val ns = p.getAttributeNamespace(i) ?: ""
                val v = p.getAttributeValue(i)
                if (v.isNullOrEmpty()) continue
                if (ns.contains("presentation", ignoreCase = true)) {
                    presStyle = v
                } else {
                    otherStyle = v
                }
            }
        }
        val out = ArrayList<String>(2)
        if (presStyle != null) out.add(presStyle)
        if (otherStyle != null && otherStyle != presStyle) out.add(otherStyle)
        return out
    }

    internal fun parseLengthIn(raw: String?): Double? {
        if (raw.isNullOrBlank()) return null
        val m = LENGTH_REGEX.matchEntire(raw) ?: return null
        val v = m.groupValues[1].toDoubleOrNull()?.takeIf { it.isFinite() } ?: return null
        return when (m.groupValues[2].lowercase(Locale.ROOT)) {
            "in" -> v
            "cm" -> v / 2.54
            "mm" -> v / 25.4
            "pt" -> v / 72.0
            "pc" -> v / 6.0
            "px" -> v / 96.0
            "" -> v / 72.0
            else -> null
        }
    }

    private fun parseFontSizePt(raw: String?): Double? {
        if (raw.isNullOrBlank()) return null
        val m = LENGTH_REGEX.matchEntire(raw) ?: return null
        val v = m.groupValues[1].toDoubleOrNull()?.takeIf { it.isFinite() } ?: return null
        return when (m.groupValues[2].lowercase(Locale.ROOT)) {
            "pt", "" -> v
            "px" -> v * 0.75
            "in" -> v * 72.0
            "cm" -> (v / 2.54) * 72.0
            "mm" -> (v / 25.4) * 72.0
            else -> null
        }
    }

    private fun parsePercent(raw: String?): Double? {
        if (raw.isNullOrBlank()) return null
        val trimmed = raw.trim()
        return if (trimmed.endsWith("%")) {
            trimmed.dropLast(1).trim().toDoubleOrNull()?.let { (it / 100.0).coerceIn(0.0, 1.0) }
        } else {
            trimmed.toDoubleOrNull()?.coerceIn(0.0, 1.0)
        }
    }

    private fun parseLineHeightFactor(raw: String?): Double? {
        if (raw.isNullOrBlank()) return null
        val trimmed = raw.trim()
        if (trimmed.equals("normal", ignoreCase = true)) return 1.16
        if (trimmed.endsWith("%")) {
            val pct = trimmed.dropLast(1).trim().toDoubleOrNull()?.takeIf { it.isFinite() } ?: return null
            return (pct / 100.0).coerceIn(0.85, 2.4)
        }
        trimmed.toDoubleOrNull()?.takeIf { it.isFinite() && it in 0.7..3.0 }?.let { return it }
        return null
    }

    private fun parseAngleDeg(raw: String?): Double? {
        if (raw.isNullOrBlank()) return null
        val trimmed = raw.trim().lowercase(Locale.ROOT)
        return when {
            trimmed.endsWith("deg") -> trimmed.removeSuffix("deg").trim().toDoubleOrNull()
            trimmed.endsWith("rad") -> trimmed.removeSuffix("rad").trim().toDoubleOrNull()?.let { Math.toDegrees(it) }
            else -> trimmed.toDoubleOrNull()?.let { if (abs(it) > 360.0) it / 10.0 else it }
        }
    }

    private fun parseClipRect(raw: String?): DoubleArray? {
        if (raw.isNullOrBlank()) return null
        val m = CLIP_RECT_REGEX.find(raw) ?: return null
        val parts = m.groupValues[1].split(COMMA_OR_SPACE_REGEX).filter { it.isNotEmpty() }
        if (parts.size != 4) return null
        val t = parseLengthIn(parts[0]) ?: 0.0
        val r = parseLengthIn(parts[1]) ?: 0.0
        val b = parseLengthIn(parts[2]) ?: 0.0
        val l = parseLengthIn(parts[3]) ?: 0.0
        if (t <= 0.001 && r <= 0.001 && b <= 0.001 && l <= 0.001) return null
        return doubleArrayOf(t, r, b, l)
    }

    private fun parseTransform(raw: String?): ParsedTransform {
        if (raw.isNullOrBlank()) return ParsedTransform()
        var tx = 0.0; var ty = 0.0; var rotDeg = 0.0; var sx = 1.0; var sy = 1.0; var hasRot = false
        for (m in TRANSFORM_FN_REGEX.findAll(raw)) {
            val fn = m.groupValues[1].lowercase(Locale.ROOT)
            val args = m.groupValues[2].trim().split(COMMA_OR_SPACE_REGEX).filter { it.isNotEmpty() }
            when (fn) {
                "translate" -> {
                    if (args.isNotEmpty()) {
                        tx += parseLengthIn(args[0]) ?: 0.0
                        if (args.size >= 2) ty += parseLengthIn(args[1]) ?: 0.0
                    }
                }
                "rotate" -> {
                    if (args.isNotEmpty()) {
                        val rad = args[0].toDoubleOrNull()?.takeIf { it.isFinite() } ?: 0.0
                        rotDeg -= Math.toDegrees(rad)
                        hasRot = true
                    }
                }
                "scale" -> {
                    if (args.isNotEmpty()) {
                        val x = args[0].toDoubleOrNull()?.takeIf { it.isFinite() && abs(it) > 0.01 } ?: 1.0
                        val y = if (args.size >= 2) (args[1].toDoubleOrNull()?.takeIf { it.isFinite() && abs(it) > 0.01 } ?: x) else x
                        sx *= x; sy *= y
                    }
                }
                "matrix" -> {
                    if (args.size >= 6) {
                        val a = args[0].toDoubleOrNull() ?: 1.0
                        val b = args[1].toDoubleOrNull() ?: 0.0
                        val c = args[2].toDoubleOrNull() ?: 0.0
                        val d = args[3].toDoubleOrNull() ?: 1.0
                        val e = parseLengthIn(args[4]) ?: 0.0
                        val f = parseLengthIn(args[5]) ?: 0.0
                        tx += e; ty += f
                        val detSign = if (a * d - b * c < 0.0) -1.0 else 1.0
                        val msx = hypot(a, b).takeIf { it > 0.01 } ?: 1.0
                        val msy = (hypot(c, d) * detSign).takeIf { abs(it) > 0.01 } ?: 1.0
                        sx *= msx; sy *= msy
                        val mRot = Math.toDegrees(atan2(b, a))
                        if (abs(mRot) > 0.5) {
                            rotDeg += mRot
                            hasRot = true
                        }
                    }
                }
            }
        }
        return ParsedTransform(tx, ty, rotDeg, sx, sy, hasRot)
    }
}
