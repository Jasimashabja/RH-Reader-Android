package com.rhreader.app.converter

import com.rhreader.app.converter.OoxmlHelper.attrAnyNs
import com.rhreader.app.converter.OoxmlHelper.fmt
import com.rhreader.app.converter.OoxmlHelper.htmlEscape
import com.rhreader.app.converter.OoxmlHelper.brightenAccentForDark
import com.rhreader.app.converter.OoxmlHelper.isSaturatedAccentHex
import com.rhreader.app.converter.OoxmlHelper.relIdAttr
import com.rhreader.app.converter.OoxmlHelper.safeNextText
import com.rhreader.app.converter.OoxmlHelper.sanitizeHref
import com.rhreader.app.converter.OoxmlHelper.skipElement
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.Locale

/**
 * Streaming pure-Kotlin OOXML .docx -> styled HTML converter using Android's XmlPullParser.
 */
object DocxToHtml {
    private const val MAX_NESTING_DEPTH = 24
    private data class StyleInfo(
        val basedOn: String? = null,
        val fontFamily: String? = null,
        val fontSizePt: Double? = null,
        val bold: Boolean? = null,
        val italic: Boolean? = null,
        val color: String? = null,
        val align: String? = null,
        val spaceBeforePt: Double? = null,
        val spaceAfterPt: Double? = null,
        val outlineLevel: Int? = null,
        val numId: String? = null,
        val ilvl: Int? = null,
    )

    private data class NumLevel(val format: String, val isOrdered: Boolean)
    private class DocxMediaCtx(val docPath: String, val zipIndex: Map<String, ZipEntry>, val store: OoxmlMediaStore)

    fun convertToHtml(file: File, darkMode: Boolean): String = compile(file).render(darkMode)

    fun compile(file: File): CompiledHtml {
        ZipFile(file).use { zip ->
            val zipIndex = OoxmlHelper.buildZipIndex(zip)
            val docPath = if (OoxmlHelper.findZipEntry(zip, "word/document.xml", zipIndex) != null) {
                "word/document.xml"
            } else {
                val rawTarget = OoxmlHelper.loadRels(zip, "_rels/.rels", zipIndex).values
                    .firstOrNull { it.type.contains("officeDocument", ignoreCase = true) }
                    ?.target
                if (!rawTarget.isNullOrBlank()) {
                    OoxmlHelper.resolveZipPath("", rawTarget)
                } else {
                    "word/document.xml"
                }
            }
            val docEntry = OoxmlHelper.findZipEntry(zip, docPath, zipIndex)
                ?: throw IllegalArgumentException("Invalid .docx file: missing word/document.xml")
            val rels = OoxmlHelper.loadPartRels(zip, docPath, zipIndex)
            val styles = loadStyles(zip, zipIndex)
            val resolvedCache = HashMap<String, StyleInfo>()
            val numbering = loadNumbering(zip, zipIndex)
            val mediaStore = DocxMediaCtx(docPath, zipIndex, OoxmlMediaStore())

            val bodySb = StringBuilder(32768)
            val listStack = ArrayDeque<Triple<String, String, Int>>()

            fun closeListsDownTo(level: Int) {
                while (listStack.size > level) {
                    val top = listStack.removeAt(listStack.lastIndex)
                    bodySb.append("</").append(top.first).append('>')
                }
            }

            zip.getInputStream(docEntry).use { stream ->
                val p = OoxmlHelper.newParser(stream)
                var event = p.eventType
                while (event != XmlPullParser.END_DOCUMENT) {
                    if (event == XmlPullParser.START_TAG && p.name == "body") {
                        parseBodyChildren(
                            p,
                            bodySb,
                            zip,
                            rels,
                            styles,
                            resolvedCache,
                            numbering,
                            mediaStore,
                            listStack,
                            0,
                            ::closeListsDownTo,
                        )
                        break
                    }
                    event = p.next()
                }
            }
            closeListsDownTo(0)

            val css = "* { box-sizing: border-box; } html, body { margin: 0; max-width: 720px; margin: 0 auto; padding: 16px 18px 64px 18px; color: #181a1f; background: #ffffff; font-family: -apple-system, Roboto, \"Segoe UI\", sans-serif; font-size: 15.5px; line-height: 1.5; overflow-wrap: break-word; word-wrap: break-word; } p { margin: 0 0 8px 0; } h1, h2, h3, h4, h5, h6 { color: #0f172a; line-height: 1.26; margin: 16px 0 6px 0; } h1 { font-size: 23px; font-weight: 700; color: #1e3a5f; } h2 { font-size: 19px; font-weight: 700; color: #1e3a5f; } h3 { font-size: 16.5px; font-weight: 700; color: #2b4c7e; } h4 { font-size: 15.5px; font-weight: 600; color: #334155; } p.doc-title { font-size: 26px; font-weight: 700; color: #0f172a; margin-bottom: 4px; line-height: 1.2; } p.doc-subtitle { font-size: 16px; color: #475569; margin-bottom: 14px; } .doc-math { font-style: italic; font-family: Georgia, serif; } p.doc-quote { border-left: 3px solid #9C8468; padding: 6px 12px; margin: 8px 0; color: #475569; background: #f8fafc; font-style: italic; } ul, ol { margin: 4px 0 8px 0; padding-left: 22px; } li { margin: 3px 0; } .tbl-wrap { width: 100%; overflow-x: auto; -webkit-overflow-scrolling: touch; margin: 10px 0 12px 0; } table { border-collapse: collapse; width: 100%; font-size: 14px; } td:not(.tc-dark), th:not(.tc-dark) { border: 1px solid #cbd5e1; padding: 6px 8px; vertical-align: top; text-align: left; } td.tc-dark, th.tc-dark { border: 1px solid #334155; padding: 6px 8px; vertical-align: top; text-align: left; } th { font-weight: 700; background: #f1f5f9; } td.tc-dark, th.tc-dark, td.tc-dark p, th.tc-dark p, td.tc-dark span:not(.c-accent), th.tc-dark span:not(.c-accent) { color: #f8fafc; } img { max-width: 100%; height: auto; vertical-align: middle; border-radius: 3px; } a { color: #1d4ed8; text-decoration: underline; } .page-break { border-top: 1px dashed #cbd5e1; margin: 18px 0; height: 0; }"

            return CompiledHtml(title = file.nameWithoutExtension, css = css, bodyHtml = bodySb.toString(), isSlideDeck = false, mediaAssets = mediaStore.store.snapshotAssets())
        }
    }

    private fun parseBodyChildren(
        p: XmlPullParser,
        sb: StringBuilder,
        zip: ZipFile,
        rels: Map<String, OoxmlRel>,
        styles: Map<String, StyleInfo>,
        resolvedCache: MutableMap<String, StyleInfo>,
        numbering: Map<Pair<String, Int>, NumLevel>,
        mediaStore: DocxMediaCtx,
        listStack: ArrayDeque<Triple<String, String, Int>>,
        nestingDepth: Int = 0,
        closeListsDownTo: (Int) -> Unit,
    ) {
        if (nestingDepth >= MAX_NESTING_DEPTH) {
            skipElement(p)
            return
        }
        val bodyDepth = p.depth
        while (true) {
            val ev = p.next()
            if (ev == XmlPullParser.END_DOCUMENT || (ev == XmlPullParser.END_TAG && p.depth == bodyDepth)) break
            if (ev != XmlPullParser.START_TAG) continue
            when (p.name) {
                "p" -> parseParagraph(p, sb, zip, rels, styles, resolvedCache, numbering, mediaStore, listStack, closeListsDownTo)
                "tbl" -> {
                    closeListsDownTo(0)
                    parseTable(p, sb, zip, rels, styles, resolvedCache, numbering, mediaStore, nestingDepth + 1)
                }
                "sdt", "sdtContent", "ins" -> parseBodyChildren(
                    p, sb, zip, rels, styles, resolvedCache, numbering, mediaStore, listStack, nestingDepth + 1, closeListsDownTo,
                )
                else -> skipElement(p)
            }
        }
    }

    private fun parseParagraph(
        p: XmlPullParser,
        sb: StringBuilder,
        zip: ZipFile,
        rels: Map<String, OoxmlRel>,
        styles: Map<String, StyleInfo>,
        resolvedCache: MutableMap<String, StyleInfo>,
        numbering: Map<Pair<String, Int>, NumLevel>,
        mediaStore: DocxMediaCtx,
        listStack: ArrayDeque<Triple<String, String, Int>>,
        closeListsDownTo: (Int) -> Unit,
    ) {
        val pDepth = p.depth
        var styleId: String? = null
        var pageBreakBefore = false
        var numId: String? = null
        var ilvl = 0
        var align: String? = null
        var spaceBefore: Double? = null
        var spaceAfter: Double? = null
        var lineMult: Double? = null
        var marginLeftPt: Double? = null
        var textIndentPt: Double? = null
        var bgHex: String? = null
        var hasBottomBorder = false
        var hasPageBreakAfter = false
        val inner = StringBuilder()

        var resolvedStyle = StyleInfo()

        while (true) {
            val ev = p.next()
            if (ev == XmlPullParser.END_DOCUMENT || (ev == XmlPullParser.END_TAG && p.depth == pDepth)) break
            if (ev != XmlPullParser.START_TAG) continue

            when (p.name) {
                "pPr" -> {
                    val prDepth = p.depth
                    while (true) {
                        val pev = p.next()
                        if (pev == XmlPullParser.END_DOCUMENT || (pev == XmlPullParser.END_TAG && p.depth == prDepth)) break
                        if (pev != XmlPullParser.START_TAG) continue
                        when (p.name) {
                            "pStyle" -> {
                                styleId = attrAnyNs(p, "val")
                                resolvedStyle = resolveStyle(styleId, styles, resolvedCache)
                            }
                            "pageBreakBefore" -> pageBreakBefore = isToggleOn(p)
                            "jc" -> align = OoxmlHelper.mapAlignment(attrAnyNs(p, "val"))
                            "spacing" -> {
                                spaceBefore = attrAnyNs(p, "before")?.toDoubleOrNull()?.takeIf { it.isFinite() }?.div(20.0)
                                spaceAfter = attrAnyNs(p, "after")?.toDoubleOrNull()?.takeIf { it.isFinite() }?.div(20.0)
                                val lineVal = attrAnyNs(p, "line")?.toIntOrNull()
                                val rule = attrAnyNs(p, "lineRule")
                                if (lineVal != null && (rule.isNullOrEmpty() || rule == "auto")) {
                                    lineMult = (lineVal / 240.0).coerceIn(1.0, 2.5)
                                }
                            }
                            "ind" -> {
                                marginLeftPt = (attrAnyNs(p, "left") ?: attrAnyNs(p, "start"))?.toDoubleOrNull()?.takeIf { it.isFinite() }?.div(20.0)
                                textIndentPt = attrAnyNs(p, "firstLine")?.toDoubleOrNull()?.takeIf { it.isFinite() }?.div(20.0)
                                    ?: attrAnyNs(p, "hanging")?.toDoubleOrNull()?.takeIf { it.isFinite() }?.div(20.0)?.let { -it }
                            }
                            "shd" -> {
                                val shdVal = attrAnyNs(p, "val")
                                val rawFill = normalizeHex(attrAnyNs(p, "fill"))
                                bgHex = if (shdVal == "nil" || rawFill.equals("FFFFFF", ignoreCase = true)) null else rawFill
                            }
                            "pBdr" -> {
                                val bdDepth = p.depth
                                while (true) {
                                    val bev = p.next()
                                    if (bev == XmlPullParser.END_DOCUMENT || (bev == XmlPullParser.END_TAG && p.depth == bdDepth)) break
                                    if (bev == XmlPullParser.START_TAG && p.name == "bottom") {
                                        val bVal = attrAnyNs(p, "val")
                                        hasBottomBorder = bVal != "none" && bVal != "nil"
                                    }
                                }
                            }
                            "numPr" -> {
                                val npDepth = p.depth
                                while (true) {
                                    val nev = p.next()
                                    if (nev == XmlPullParser.END_DOCUMENT || (nev == XmlPullParser.END_TAG && p.depth == npDepth)) break
                                    if (nev == XmlPullParser.START_TAG) {
                                        when (p.name) {
                                            "numId" -> numId = attrAnyNs(p, "val")
                                            "ilvl" -> ilvl = (attrAnyNs(p, "val")?.toIntOrNull() ?: 0).coerceIn(0, 8)
                                        }
                                    }
                                }
                            }
                            else -> skipElement(p)
                        }
                    }
                }
                "r" -> hasPageBreakAfter = parseRun(p, inner, zip, rels, resolvedStyle, mediaStore) || hasPageBreakAfter
                "hyperlink" -> {
                    val rId = relIdAttr(p, "id")
                    val href = sanitizeHref(if (!rId.isNullOrEmpty()) rels[rId]?.target else null)
                    if (!href.isNullOrEmpty()) inner.append("<a href=\"").append(htmlEscape(href)).append("\">")
                    val hDepth = p.depth
                    while (true) {
                        val hev = p.next()
                        if (hev == XmlPullParser.END_DOCUMENT || (hev == XmlPullParser.END_TAG && p.depth == hDepth)) break
                        if (hev == XmlPullParser.START_TAG) {
                            when (p.name) {
                                "r" -> hasPageBreakAfter = parseRun(p, inner, zip, rels, resolvedStyle, mediaStore) || hasPageBreakAfter
                                "del" -> skipElement(p)
                            }
                        }
                    }
                    if (!href.isNullOrEmpty()) inner.append("</a>")
                }
                "sdt", "ins" -> {
                    val sDepth = p.depth
                    while (true) {
                        val sev = p.next()
                        if (sev == XmlPullParser.END_DOCUMENT || (sev == XmlPullParser.END_TAG && p.depth == sDepth)) break
                        if (sev == XmlPullParser.START_TAG) {
                            when (p.name) {
                                "r" -> hasPageBreakAfter = parseRun(p, inner, zip, rels, resolvedStyle, mediaStore) || hasPageBreakAfter
                                "hyperlink" -> {
                                    val rId = relIdAttr(p, "id")
                                    val href = sanitizeHref(if (!rId.isNullOrEmpty()) rels[rId]?.target else null)
                                    if (!href.isNullOrEmpty()) inner.append("<a href=\"").append(htmlEscape(href)).append("\">")
                                    val hDepth = p.depth
                                    while (true) {
                                        val hev = p.next()
                                        if (hev == XmlPullParser.END_DOCUMENT || (hev == XmlPullParser.END_TAG && p.depth == hDepth)) break
                                        if (hev == XmlPullParser.START_TAG) {
                                            when (p.name) {
                                                "r" -> hasPageBreakAfter = parseRun(p, inner, zip, rels, resolvedStyle, mediaStore) || hasPageBreakAfter
                                                "del" -> skipElement(p)
                                            }
                                        }
                                    }
                                    if (!href.isNullOrEmpty()) inner.append("</a>")
                                }
                                "del" -> skipElement(p)
                            }
                        }
                    }
                }
                "oMath", "oMathPara" -> {
                    val mathTxt = collectMathText(p)
                    if (mathTxt.isNotEmpty()) {
                        inner.append("<span class=\"doc-math\">").append(htmlEscape(mathTxt)).append("</span>")
                    }
                }
                "del", "Fallback" -> skipElement(p)
                else -> skipElement(p)
            }
        }

        if (pageBreakBefore) {
            closeListsDownTo(0)
            sb.append("<div class=\"page-break\"></div>")
        }

        val effNumId = numId ?: resolvedStyle.numId
        val effIlvl = (if (numId != null) ilvl else (resolvedStyle.ilvl ?: ilvl)).coerceIn(0, 8)
        val isList = !effNumId.isNullOrEmpty() && effNumId != "0"
        if (isList) {
            val nl = effNumId?.let { numbering[it to effIlvl] }
            val ordered = nl?.isOrdered ?: false
            val listType = when (nl?.format) {
                "decimal" -> "decimal"
                "lowerLetter" -> "lower-alpha"
                "upperLetter" -> "upper-alpha"
                "lowerRoman" -> "lower-roman"
                "upperRoman" -> "upper-roman"
                else -> when (effIlvl) {
                    1 -> "circle"
                    2 -> "square"
                    else -> "disc"
                }
            }
            val tag = if (ordered) "ol" else "ul"
            val desiredDepth = effIlvl + 1
            if (listStack.size > desiredDepth) closeListsDownTo(desiredDepth)
            if (listStack.size == desiredDepth && (listStack.last().first != tag || listStack.last().second != effNumId)) {
                closeListsDownTo(desiredDepth - 1)
            }
            while (listStack.size < desiredDepth) {
                sb.append('<').append(tag).append(" style=\"list-style-type:").append(listType).append("\">")
                listStack.addLast(Triple(tag, effNumId, listStack.size))
            }
        } else {
            closeListsDownTo(0)
        }

        val effAlign = align ?: resolvedStyle.align
        val effBefore = spaceBefore ?: resolvedStyle.spaceBeforePt
        val effAfter = spaceAfter ?: resolvedStyle.spaceAfterPt
        val headingLvl = detectHeadingLevel(styleId, resolvedStyle.outlineLevel)
        val elemTag = when {
            isList -> "li"
            headingLvl in 1..6 -> "h$headingLvl"
            else -> "p"
        }
        val extraClass = if (!isList && elemTag == "p") {
            when {
                styleId.equals("Title", ignoreCase = true) -> " class=\"doc-title\""
                styleId.equals("Subtitle", ignoreCase = true) -> " class=\"doc-subtitle\""
                styleId.equals("Quote", ignoreCase = true) || styleId.equals("IntenseQuote", ignoreCase = true) -> " class=\"doc-quote\""
                else -> ""
            }
        } else ""

        val css = StringBuilder()
        if (!effAlign.isNullOrEmpty()) css.append("text-align:").append(effAlign).append(';')
        if (effBefore != null) css.append("margin-top:").append(fmt(effBefore)).append("pt;")
        if (effAfter != null) css.append("margin-bottom:").append(fmt(effAfter)).append("pt;")
        if (lineMult != null) css.append("line-height:").append(fmt(lineMult)).append(';')
        if (!isList && marginLeftPt != null && marginLeftPt > 0) css.append("margin-left:").append(fmt(marginLeftPt)).append("pt;")
        if (!isList && textIndentPt != null && kotlin.math.abs(textIndentPt) > 0.1) css.append("text-indent:").append(fmt(textIndentPt)).append("pt;")
        if (!bgHex.isNullOrEmpty()) css.append("background:#").append(bgHex).append(";padding:4px 8px;")
        if (hasBottomBorder) css.append("border-bottom:1px solid #cbd5e1;padding-bottom:4px;")

        if (inner.isEmpty() && !isList) {
            if (hasBottomBorder) sb.append("<div style=\"border-bottom:1px solid #cbd5e1;margin:8px 0;\"></div>")
            else if (!hasPageBreakAfter) sb.append("<p style=\"margin:0;height:8px;\">&nbsp;</p>")
        } else {
            sb.append('<').append(elemTag).append(extraClass)
            if (css.isNotEmpty()) sb.append(" style=\"").append(css).append('"')
            sb.append('>').append(inner).append("</").append(elemTag).append('>')
        }

        if (hasPageBreakAfter) {
            closeListsDownTo(0)
            sb.append("<div class=\"page-break\"></div>")
        }
    }

    private fun parseRun(
        p: XmlPullParser,
        inner: StringBuilder,
        zip: ZipFile,
        rels: Map<String, OoxmlRel>,
        pStyle: StyleInfo,
        mediaStore: DocxMediaCtx,
    ): Boolean {
        val rDepth = p.depth
        var bold = pStyle.bold ?: false
        var italic = pStyle.italic ?: false
        var underline = false
        var strike = false
        var vanished = false
        var vert: String? = null
        var color = pStyle.color
        var highlight: String? = null
        var szPt = pStyle.fontSizePt
        var hasPageBreak = false
        val textBuf = StringBuilder()

        fun buildRunCss(): String {
            val css = StringBuilder()
            if (bold) css.append("font-weight:700;")
            if (italic) css.append("font-style:italic;")
            if (underline && strike) css.append("text-decoration:underline line-through;")
            else if (underline) css.append("text-decoration:underline;")
            else if (strike) css.append("text-decoration:line-through;")
            if (!color.isNullOrEmpty()) css.append("color:#").append(color).append(';')
            val hl = highlight
            if (!hl.isNullOrEmpty() && hl != "none") css.append("background:").append(mapHighlight(hl)).append(';')
            szPt?.let { sz -> css.append("font-size:").append(fmt(sz)).append("pt;") }
            return css.toString()
        }

        fun flushText() {
            if (textBuf.isEmpty()) return
            var content = textBuf.toString()
            textBuf.setLength(0)
            if (vert == "superscript") content = "<sup>$content</sup>"
            else if (vert == "subscript") content = "<sub>$content</sub>"
            val css = buildRunCss()
            val col = color
            val isAccent = col != null && isSaturatedAccentHex(col) && (highlight.isNullOrEmpty() || highlight == "none")
            val accentClass = if (isAccent) " class=\"c-accent\"" else ""
            val darkVar = if (isAccent) "--dc:#${brightenAccentForDark(col)};" else ""
            if (css.isNotEmpty()) inner.append("<span").append(accentClass).append(" style=\"").append(css).append(darkVar).append("\">").append(content).append("</span>")
            else inner.append(content)
        }

        while (true) {
            val ev = p.next()
            if (ev == XmlPullParser.END_DOCUMENT || (ev == XmlPullParser.END_TAG && p.depth == rDepth)) break
            if (ev != XmlPullParser.START_TAG) continue
            when (p.name) {
                "rPr" -> {
                    val prDepth = p.depth
                    while (true) {
                        val pev = p.next()
                        if (pev == XmlPullParser.END_DOCUMENT || (pev == XmlPullParser.END_TAG && p.depth == prDepth)) break
                        if (pev != XmlPullParser.START_TAG) continue
                        when (p.name) {
                            "b" -> bold = isToggleOn(p)
                            "i" -> italic = isToggleOn(p)
                            "u" -> {
                                val uVal = attrAnyNs(p, "val")
                                underline = uVal != "none"
                            }
                            "strike", "dstrike" -> strike = isToggleOn(p)
                            "vanish", "webHidden" -> vanished = isToggleOn(p)
                            "vertAlign" -> vert = attrAnyNs(p, "val")
                            "color" -> color = normalizeHex(attrAnyNs(p, "val")) ?: color
                            "highlight" -> highlight = attrAnyNs(p, "val")
                            "sz" -> szPt = attrAnyNs(p, "val")?.toDoubleOrNull()?.takeIf { it.isFinite() }?.div(2.0) ?: szPt
                            else -> skipElement(p)
                        }
                    }
                }
                "t" -> if (vanished) skipElement(p) else textBuf.append(htmlEscape(safeNextText(p)))
                "tab" -> textBuf.append("&emsp;&emsp;")
                "cr" -> textBuf.append("<br/>")
                "noBreakHyphen" -> textBuf.append("&#8209;")
                "softHyphen" -> Unit
                "instrText", "delText" -> skipElement(p)
                "sym" -> {
                    val code = attrAnyNs(p, "char")?.toIntOrNull(16)
                    if (code != null && code in 32..0xFFFF) {
                        val mapped = if (code in 0xF000..0xF0FF) '•' else code.toChar()
                        textBuf.append(htmlEscape(mapped.toString()))
                    }
                }
                "br" -> {
                    if (attrAnyNs(p, "type") == "page") hasPageBreak = true
                    else textBuf.append("<br/>")
                }
                "AlternateContent" -> {
                    val acDepth = p.depth
                    while (true) {
                        val aev = p.next()
                        if (aev == XmlPullParser.END_DOCUMENT || (aev == XmlPullParser.END_TAG && p.depth == acDepth)) break
                        if (aev != XmlPullParser.START_TAG) continue
                        when (p.name) {
                            "Fallback" -> skipElement(p)
                            "drawing" -> {
                                flushText()
                                parseDrawingImage(p, inner, zip, rels, mediaStore)
                            }
                            "pict" -> {
                                flushText()
                                parsePictImage(p, inner, zip, rels, mediaStore)
                            }
                        }
                    }
                }
                "drawing" -> {
                    flushText()
                    parseDrawingImage(p, inner, zip, rels, mediaStore)
                }
                "pict" -> {
                    flushText()
                    parsePictImage(p, inner, zip, rels, mediaStore)
                }
                else -> skipElement(p)
            }
        }
        flushText()
        return hasPageBreak
    }

    private fun parseDrawingImage(
        p: XmlPullParser,
        inner: StringBuilder,
        zip: ZipFile,
        rels: Map<String, OoxmlRel>,
        mediaStore: DocxMediaCtx,
    ) {
        val dDepth = p.depth
        var relId: String? = null
        val txbxBuf = StringBuilder()
        while (true) {
            val ev = p.next()
            if (ev == XmlPullParser.END_DOCUMENT || (ev == XmlPullParser.END_TAG && p.depth == dDepth)) break
            if (ev != XmlPullParser.START_TAG) continue
            when (p.name) {
                "Fallback" -> skipElement(p)
                "blip" -> relId = relIdAttr(p, "embed") ?: attrAnyNs(p, "embed") ?: relId
                "txbxContent" -> {
                    val tbDepth = p.depth
                    while (true) {
                        val tev = p.next()
                        if (tev == XmlPullParser.END_DOCUMENT || (tev == XmlPullParser.END_TAG && p.depth == tbDepth)) break
                        if (tev == XmlPullParser.START_TAG) {
                            when (p.name) {
                                "t" -> txbxBuf.append(htmlEscape(safeNextText(p)))
                                "br", "cr" -> txbxBuf.append("<br/>")
                                "del" -> skipElement(p)
                            }
                        } else if (tev == XmlPullParser.END_TAG && p.name == "p" && txbxBuf.isNotEmpty()) {
                            txbxBuf.append("<br/>")
                        }
                    }
                }
            }
        }
        if (!relId.isNullOrEmpty()) appendRelImage(relId, inner, zip, rels, mediaStore)
        if (txbxBuf.isNotEmpty()) {
            inner.append("<div style=\"border-left:2px solid #94a3b8;padding:4px 8px;margin:4px 0;\">")
                .append(txbxBuf)
                .append("</div>")
        }
    }

    private fun parsePictImage(
        p: XmlPullParser,
        inner: StringBuilder,
        zip: ZipFile,
        rels: Map<String, OoxmlRel>,
        mediaStore: DocxMediaCtx,
    ) {
        val dDepth = p.depth
        var relId: String? = null
        while (true) {
            val ev = p.next()
            if (ev == XmlPullParser.END_DOCUMENT || (ev == XmlPullParser.END_TAG && p.depth == dDepth)) break
            if (ev == XmlPullParser.START_TAG && p.name == "imagedata") {
                relId = relIdAttr(p, "id") ?: attrAnyNs(p, "id")
            }
        }
        if (!relId.isNullOrEmpty()) appendRelImage(relId, inner, zip, rels, mediaStore)
    }

    private fun appendRelImage(
        relId: String,
        inner: StringBuilder,
        zip: ZipFile,
        rels: Map<String, OoxmlRel>,
        mediaStore: DocxMediaCtx,
    ) {
        val rel = rels[relId] ?: return
        val zipPath = OoxmlHelper.resolveZipPath(mediaStore.docPath, rel.target)
        val uri = OoxmlHelper.getMediaAssetUrl(zip, zipPath, mediaStore.store, mediaStore.zipIndex) ?: return
        inner.append("<img loading=\"lazy\" decoding=\"async\" src=\"").append(uri).append("\" />")
    }

    private fun parseTable(
        p: XmlPullParser,
        sb: StringBuilder,
        zip: ZipFile,
        rels: Map<String, OoxmlRel>,
        styles: Map<String, StyleInfo>,
        resolvedCache: MutableMap<String, StyleInfo>,
        numbering: Map<Pair<String, Int>, NumLevel>,
        mediaStore: DocxMediaCtx,
        nestingDepth: Int = 0,
    ) {
        if (nestingDepth >= MAX_NESTING_DEPTH) {
            skipElement(p)
            return
        }
        val tblDepth = p.depth
        sb.append("<div class=\"tbl-wrap\"><table>")
        while (true) {
            val ev = p.next()
            if (ev == XmlPullParser.END_DOCUMENT || (ev == XmlPullParser.END_TAG && p.depth == tblDepth)) break
            if (ev != XmlPullParser.START_TAG) continue
            if (p.name == "tr") {
                val trDepth = p.depth
                var isHeader = false
                val rowSb = StringBuilder()
                while (true) {
                    val rev = p.next()
                    if (rev == XmlPullParser.END_DOCUMENT || (rev == XmlPullParser.END_TAG && p.depth == trDepth)) break
                    if (rev != XmlPullParser.START_TAG) continue
                    when (p.name) {
                        "trPr" -> {
                            val prDepth = p.depth
                            while (true) {
                                val pev = p.next()
                                if (pev == XmlPullParser.END_DOCUMENT || (pev == XmlPullParser.END_TAG && p.depth == prDepth)) break
                                if (pev == XmlPullParser.START_TAG && p.name == "tblHeader") isHeader = true
                            }
                        }
                        "tc" -> parseTableCell(p, rowSb, isHeader, zip, rels, styles, resolvedCache, numbering, mediaStore, nestingDepth + 1)
                        else -> skipElement(p)
                    }
                }
                sb.append("<tr>").append(rowSb).append("</tr>")
            } else {
                skipElement(p)
            }
        }
        sb.append("</table></div>")
    }

    private fun parseTableCell(
        p: XmlPullParser,
        rowSb: StringBuilder,
        isHeader: Boolean,
        zip: ZipFile,
        rels: Map<String, OoxmlRel>,
        styles: Map<String, StyleInfo>,
        resolvedCache: MutableMap<String, StyleInfo>,
        numbering: Map<Pair<String, Int>, NumLevel>,
        mediaStore: DocxMediaCtx,
        nestingDepth: Int = 0,
    ) {
        if (nestingDepth >= MAX_NESTING_DEPTH) {
            skipElement(p)
            return
        }
        val tcDepth = p.depth
        var colspan = 1
        var fillHex: String? = null
        val cellBody = StringBuilder()
        val dummyStack = ArrayDeque<Triple<String, String, Int>>()

        while (true) {
            val ev = p.next()
            if (ev == XmlPullParser.END_DOCUMENT || (ev == XmlPullParser.END_TAG && p.depth == tcDepth)) break
            if (ev != XmlPullParser.START_TAG) continue
            when (p.name) {
                "tcPr" -> {
                    val prDepth = p.depth
                    while (true) {
                        val pev = p.next()
                        if (pev == XmlPullParser.END_DOCUMENT || (pev == XmlPullParser.END_TAG && p.depth == prDepth)) break
                        if (pev != XmlPullParser.START_TAG) continue
                        when (p.name) {
                            "gridSpan" -> colspan = (attrAnyNs(p, "val")?.toIntOrNull() ?: 1).coerceIn(1, 100)
                            "shd" -> {
                                val rawFill = normalizeHex(attrAnyNs(p, "fill"))
                                fillHex = if (rawFill.equals("FFFFFF", ignoreCase = true)) null else rawFill
                            }
                            else -> skipElement(p)
                        }
                    }
                }
                "p" -> parseParagraph(p, cellBody, zip, rels, styles, resolvedCache, numbering, mediaStore, dummyStack) {
                    while (dummyStack.size > it) cellBody.append("</").append(dummyStack.removeAt(dummyStack.lastIndex).first).append('>')
                }
                "tbl" -> parseTable(p, cellBody, zip, rels, styles, resolvedCache, numbering, mediaStore, nestingDepth + 1)
                "sdt", "sdtContent", "ins" -> parseBodyChildren(
                    p, cellBody, zip, rels, styles, resolvedCache, numbering, mediaStore, dummyStack, nestingDepth + 1,
                ) {
                    while (dummyStack.size > it) cellBody.append("</").append(dummyStack.removeAt(dummyStack.lastIndex).first).append('>')
                }
                else -> skipElement(p)
            }
        }
        while (dummyStack.isNotEmpty()) cellBody.append("</").append(dummyStack.removeAt(dummyStack.lastIndex).first).append('>')

        val tag = if (isHeader) "th" else "td"
        rowSb.append('<').append(tag)
        if (colspan > 1) rowSb.append(" colspan=\"").append(colspan).append('"')
        if (!fillHex.isNullOrEmpty()) {
            val darkFill = OoxmlHelper.isDarkHexColor(fillHex)
            if (darkFill) rowSb.append(" class=\"tc-dark\"")
            rowSb.append(" style=\"background:#").append(fillHex).append(';')
            if (darkFill) rowSb.append("color:#f8fafc;")
            rowSb.append('"')
        }
        rowSb.append('>').append(if (cellBody.isEmpty()) "&nbsp;" else cellBody).append("</").append(tag).append('>')
    }

    private fun loadStyles(zip: ZipFile, zipIndex: Map<String, ZipEntry>): Map<String, StyleInfo> {
        val entry = OoxmlHelper.findZipEntry(zip, "word/styles.xml", zipIndex) ?: return emptyMap()
        val dict = HashMap<String, StyleInfo>()
        zip.getInputStream(entry).use { stream ->
            val p = OoxmlHelper.newParser(stream)
            var ev = p.eventType
            while (ev != XmlPullParser.END_DOCUMENT) {
                if (ev == XmlPullParser.START_TAG && p.name == "style") {
                    val id = attrAnyNs(p, "styleId")
                    val stDepth = p.depth
                    var basedOn: String? = null
                    var align: String? = null
                    var spBefore: Double? = null
                    var spAfter: Double? = null
                    var outline: Int? = null
                    var font: String? = null
                    var sz: Double? = null
                    var bold: Boolean? = null
                    var italic: Boolean? = null
                    var color: String? = null
                    var stNumId: String? = null
                    var stIlvl: Int? = null

                    while (true) {
                        val sev = p.next()
                        if (sev == XmlPullParser.END_DOCUMENT || (sev == XmlPullParser.END_TAG && p.depth == stDepth)) break
                        if (sev != XmlPullParser.START_TAG) continue
                        when (p.name) {
                            "basedOn" -> basedOn = attrAnyNs(p, "val")
                            "jc" -> align = OoxmlHelper.mapAlignment(attrAnyNs(p, "val"))
                            "spacing" -> {
                                spBefore = attrAnyNs(p, "before")?.toDoubleOrNull()?.takeIf { it.isFinite() }?.div(20.0)
                                spAfter = attrAnyNs(p, "after")?.toDoubleOrNull()?.takeIf { it.isFinite() }?.div(20.0)
                            }
                            "outlineLvl" -> outline = attrAnyNs(p, "val")?.toIntOrNull()
                            "rFonts" -> font = attrAnyNs(p, "ascii") ?: font
                            "sz" -> sz = attrAnyNs(p, "val")?.toDoubleOrNull()?.takeIf { it.isFinite() }?.div(2.0)
                            "b" -> bold = isToggleOn(p)
                            "i" -> italic = isToggleOn(p)
                            "color" -> color = normalizeHex(attrAnyNs(p, "val")) ?: color
                            "numPr" -> {
                                val npDepth = p.depth
                                while (true) {
                                    val nev = p.next()
                                    if (nev == XmlPullParser.END_DOCUMENT || (nev == XmlPullParser.END_TAG && p.depth == npDepth)) break
                                    if (nev == XmlPullParser.START_TAG) {
                                        when (p.name) {
                                            "numId" -> stNumId = attrAnyNs(p, "val")
                                            "ilvl" -> stIlvl = (attrAnyNs(p, "val")?.toIntOrNull() ?: 0).coerceIn(0, 8)
                                        }
                                    }
                                }
                            }
                            "tblStylePr" -> skipElement(p)
                        }
                    }
                    if (!id.isNullOrEmpty()) {
                        dict[id] = StyleInfo(basedOn, font, sz, bold, italic, color, align, spBefore, spAfter, outline, stNumId, stIlvl)
                    }
                }
                ev = p.next()
            }
        }
        return dict
    }

    private fun resolveStyle(
        styleId: String?,
        styles: Map<String, StyleInfo>,
        cache: MutableMap<String, StyleInfo>,
    ): StyleInfo {
        if (styleId.isNullOrEmpty()) return StyleInfo()
        cache[styleId]?.let { return it }
        val cur = styles[styleId] ?: return StyleInfo().also { cache[styleId] = it }
        if (cur.basedOn.isNullOrEmpty()) return cur.also { cache[styleId] = it }

        val chain = ArrayList<StyleInfo>()
        val seen = HashSet<String>()
        var id: String? = styleId
        while (!id.isNullOrEmpty() && seen.add(id)) {
            val st = styles[id] ?: break
            chain.add(st)
            id = st.basedOn
        }
        val resolved = StyleInfo(
            fontFamily = chain.firstNotNullOfOrNull { it.fontFamily },
            fontSizePt = chain.firstNotNullOfOrNull { it.fontSizePt },
            bold = chain.firstNotNullOfOrNull { it.bold },
            italic = chain.firstNotNullOfOrNull { it.italic },
            color = chain.firstNotNullOfOrNull { it.color },
            align = chain.firstNotNullOfOrNull { it.align },
            spaceBeforePt = chain.firstNotNullOfOrNull { it.spaceBeforePt },
            spaceAfterPt = chain.firstNotNullOfOrNull { it.spaceAfterPt },
            outlineLevel = chain.firstNotNullOfOrNull { it.outlineLevel },
            numId = chain.firstNotNullOfOrNull { it.numId },
            ilvl = chain.firstNotNullOfOrNull { it.ilvl },
        )
        cache[styleId] = resolved
        return resolved
    }

    private fun loadNumbering(zip: ZipFile, zipIndex: Map<String, ZipEntry>): Map<Pair<String, Int>, NumLevel> {
        val entry = OoxmlHelper.findZipEntry(zip, "word/numbering.xml", zipIndex) ?: return emptyMap()
        val absMap = HashMap<String, MutableMap<Int, NumLevel>>()
        val numToAbs = HashMap<String, String>()
        val result = HashMap<Pair<String, Int>, NumLevel>()
        zip.getInputStream(entry).use { stream ->
            val p = OoxmlHelper.newParser(stream)
            var ev = p.eventType
            while (ev != XmlPullParser.END_DOCUMENT) {
                if (ev == XmlPullParser.START_TAG) {
                    when (p.name) {
                        "abstractNum" -> {
                            val aid = attrAnyNs(p, "abstractNumId")
                            val aDepth = p.depth
                            val lvls = HashMap<Int, NumLevel>()
                            while (true) {
                                val aev = p.next()
                                if (aev == XmlPullParser.END_DOCUMENT || (aev == XmlPullParser.END_TAG && p.depth == aDepth)) break
                                if (aev == XmlPullParser.START_TAG && p.name == "lvl") {
                                    val ilvl = attrAnyNs(p, "ilvl")?.toIntOrNull() ?: 0
                                    val lDepth = p.depth
                                    var fmt = "bullet"
                                    while (true) {
                                        val lev = p.next()
                                        if (lev == XmlPullParser.END_DOCUMENT || (lev == XmlPullParser.END_TAG && p.depth == lDepth)) break
                                        if (lev == XmlPullParser.START_TAG && p.name == "numFmt") {
                                            fmt = attrAnyNs(p, "val") ?: "bullet"
                                        }
                                    }
                                    lvls[ilvl] = NumLevel(fmt, fmt != "bullet" && fmt != "none")
                                }
                            }
                            if (!aid.isNullOrEmpty()) absMap[aid] = lvls
                        }
                        "num" -> {
                            val nid = attrAnyNs(p, "numId")
                            val nDepth = p.depth
                            var aid: String? = null
                            while (true) {
                                val nev = p.next()
                                if (nev == XmlPullParser.END_DOCUMENT || (nev == XmlPullParser.END_TAG && p.depth == nDepth)) break
                                if (nev == XmlPullParser.START_TAG && p.name == "abstractNumId") {
                                    aid = attrAnyNs(p, "val")
                                }
                            }
                            if (!nid.isNullOrEmpty() && !aid.isNullOrEmpty()) {
                                numToAbs[nid] = aid
                            }
                        }
                    }
                }
                ev = p.next()
            }
        }
        for ((nid, aid) in numToAbs) {
            absMap[aid]?.forEach { (k, v) -> result[nid to k] = v }
        }
        return result
    }

    private fun detectHeadingLevel(styleId: String?, outlineLvl: Int?): Int? {
        if (!styleId.isNullOrEmpty()) {
            if (styleId.startsWith("Heading", ignoreCase = true)) {
                val h = styleId.substring("Heading".length).toIntOrNull()
                if (h in 1..6) return h
            }
            if (styleId.length == 2 && (styleId[0] == 'H' || styleId[0] == 'h') && styleId[1].isDigit()) {
                return styleId[1] - '0'
            }
        }
        if (outlineLvl != null && outlineLvl in 0..5) return outlineLvl + 1
        return null
    }

    private fun isToggleOn(p: XmlPullParser): Boolean {
        val v = attrAnyNs(p, "val") ?: return true
        return v != "0" && !v.equals("false", ignoreCase = true)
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

    private fun normalizeHex(raw: String?): String? = OoxmlHelper.normalizeHex(raw)

    private fun mapHighlight(hl: String): String = when (hl.lowercase(Locale.ROOT)) {
        "yellow" -> "#fef08a"
        "green" -> "#bbf7d0"
        "cyan" -> "#a5f3fc"
        "magenta" -> "#f5d0fe"
        "blue" -> "#bfdbfe"
        "red" -> "#fecaca"
        "lightgray", "lightgrey" -> "#e2e8f0"
        else -> "#fef08a"
    }
}
