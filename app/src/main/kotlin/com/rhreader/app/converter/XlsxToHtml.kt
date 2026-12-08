package com.rhreader.app.converter

import com.rhreader.app.converter.OoxmlHelper.attrAnyNs
import com.rhreader.app.converter.OoxmlHelper.brightenAccentForDark
import com.rhreader.app.converter.OoxmlHelper.htmlEscape
import com.rhreader.app.converter.OoxmlHelper.isSaturatedAccentHex
import com.rhreader.app.converter.OoxmlHelper.normalizeHex
import com.rhreader.app.converter.OoxmlHelper.relIdAttr
import com.rhreader.app.converter.OoxmlHelper.safeNextText
import com.rhreader.app.converter.OoxmlHelper.skipElement
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * Streaming pure-Kotlin OOXML .xlsx / .xlsm -> styled multi-sheet HTML converter.
 * Supports sharedStrings (skipping phonetic rPh), inlineStr, cached formula values,
 * Excel 1900/1904 serial dates, percentages, merged cells, bold/accent styles, and sheet jump tabs.
 */
object XlsxToHtml {
    private const val MAX_ROWS_PER_SHEET = 2500
    private const val MAX_COLS_PER_SHEET = 100
    private const val MAX_SHARED_STRINGS = 100_000

    private enum class NumKind { GENERAL, DATE, DATETIME, TIME, PERCENT, NUMBER }

    private data class FontStyle(val bold: Boolean = false, val colorHex: String? = null)

    private data class CellXf(
        val numKind: NumKind = NumKind.GENERAL,
        val bold: Boolean = false,
        val colorHex: String? = null,
        val fillHex: String? = null,
    )

    private data class MergeRange(
        val r0: Int,
        val c0: Int,
        val r1: Int,
        val c1: Int,
    )

    private data class CellData(
        val text: String,
        val isNumeric: Boolean,
        val xf: CellXf,
    )

    fun convertToHtml(file: File, darkMode: Boolean): String = compile(file).render(darkMode)

    fun compile(file: File): CompiledHtml {
        ZipFile(file).use { zip ->
            val zipIndex = OoxmlHelper.buildZipIndex(zip)
            val wbPath = findWorkbookPath(zip, zipIndex)
            val wbEntry = OoxmlHelper.findZipEntry(zip, wbPath, zipIndex)
                ?: throw IllegalArgumentException("Invalid .xlsx file: missing workbook.xml")
            val wbRels = OoxmlHelper.loadPartRels(zip, wbPath, zipIndex)

            var use1904Dates = false
            val visibleSheets = ArrayList<Pair<String, String>>()
            val fallbackHiddenSheets = ArrayList<Pair<String, String>>()

            zip.getInputStream(wbEntry).use { stream ->
                val p = OoxmlHelper.newParser(stream)
                var ev = p.eventType
                while (ev != XmlPullParser.END_DOCUMENT) {
                    if (ev == XmlPullParser.START_TAG) {
                        when (p.name) {
                            "workbookPr" -> {
                                val v = attrAnyNs(p, "date1904")
                                use1904Dates = v == "1" || v.equals("true", ignoreCase = true)
                            }
                            "sheet" -> {
                                val nextIdx = visibleSheets.size + fallbackHiddenSheets.size + 1
                                val name = attrAnyNs(p, "name") ?: "Sheet $nextIdx"
                                val rId = relIdAttr(p, "id")
                                val state = attrAnyNs(p, "state")
                                if (!rId.isNullOrEmpty() && state != "veryHidden") {
                                    if (state == "hidden") fallbackHiddenSheets.add(name to rId)
                                    else visibleSheets.add(name to rId)
                                }
                            }
                        }
                    }
                    ev = p.next()
                }
            }
            val sheets = if (visibleSheets.isNotEmpty()) visibleSheets else fallbackHiddenSheets

            val sharedStrings = loadSharedStrings(zip, zipIndex, wbPath, wbRels)
            val cellXfs = loadStyles(zip, zipIndex, wbPath, wbRels)

            val resolvedSheets = ArrayList<Pair<String, String>>(sheets.size)
            for ((name, rId) in sheets) {
                val rel = wbRels[rId] ?: continue
                val sheetPath = OoxmlHelper.resolveZipPath(wbPath, rel.target)
                if (OoxmlHelper.findZipEntry(zip, sheetPath, zipIndex) != null) {
                    resolvedSheets.add(name to sheetPath)
                }
            }

            val bodySb = StringBuilder(32768)

            // Instant zero-JS sheet anchor tabs when workbook contains multiple sheets.
            if (resolvedSheets.size > 1) {
                bodySb.append("<nav class=\"sheet-tabs\">")
                for ((idx, pair) in resolvedSheets.withIndex()) {
                    bodySb.append("<a class=\"sheet-tab\" href=\"#s").append(idx).append("\">")
                        .append(htmlEscape(pair.first)).append("</a>")
                }
                bodySb.append("</nav>")
            }

            if (resolvedSheets.isEmpty()) {
                bodySb.append("<p>No readable worksheets found in this workbook.</p>")
            } else {
                for ((idx, pair) in resolvedSheets.withIndex()) {
                    val (sheetName, sheetPath) = pair
                    val sheetEntry = OoxmlHelper.findZipEntry(zip, sheetPath, zipIndex) ?: continue
                    bodySb.append("<section class=\"sheet-section\" id=\"s").append(idx).append("\">")
                    bodySb.append("<div class=\"sheet-title\">").append(htmlEscape(sheetName)).append("</div>")
                    zip.getInputStream(sheetEntry).use { stream ->
                        renderWorksheet(
                            parser = OoxmlHelper.newParser(stream),
                            sharedStrings = sharedStrings,
                            cellXfs = cellXfs,
                            use1904Dates = use1904Dates,
                            out = bodySb,
                        )
                    }
                    bodySb.append("</section>")
                }
            }

            val css = "* { box-sizing: border-box; } html, body { margin: 0; padding: 12px 12px 64px 12px; color: #181a1f; background: #ffffff; font-family: -apple-system, Roboto, \"Segoe UI\", sans-serif; font-size: 13.5px; line-height: 1.4; } .sheet-tabs { position: sticky; top: 0; z-index: 5; display: flex; flex-wrap: wrap; gap: 6px; padding: 8px 0; margin: 0 0 12px 0; background: rgba(255,255,255,0.88); backdrop-filter: blur(10px); } .sheet-tab { display: inline-block; padding: 5px 10px; border-radius: 8px; background: #f1f5f9; border: 1px solid #cbd5e1; color: #0f172a; font-size: 12px; font-weight: 600; text-decoration: none; } .sheet-section { margin-bottom: 20px; } .sheet-title { font-size: 13px; font-weight: 700; color: #334155; margin: 0 0 6px 2px; letter-spacing: 0.2px; } .tbl-wrap { width: 100%; overflow-x: auto; -webkit-overflow-scrolling: touch; } table.xlsx-table { border-collapse: collapse; min-width: 100%; font-size: 13px; } table.xlsx-table th, table.xlsx-table td { border: 1px solid #cbd5e1; padding: 5px 8px; vertical-align: top; text-align: left; white-space: pre-wrap; max-width: 280px; overflow-wrap: break-word; } table.xlsx-table td.num, table.xlsx-table th.num { text-align: right; white-space: nowrap; font-variant-numeric: tabular-nums; } table.xlsx-table tr:nth-child(even) td { background: rgba(15,23,42,0.025); } table.xlsx-table tr:first-child td { position: sticky; top: 0; z-index: 2; background: #f1f5f9; font-weight: 600; } .sheet-note { font-size: 12px; color: #64748b; margin: 6px 2px 0 2px; }"

            return CompiledHtml(
                title = file.nameWithoutExtension,
                css = css,
                bodyHtml = bodySb.toString(),
                isSlideDeck = false,
            )
        }
    }

    private fun findWorkbookPath(zip: ZipFile, zipIndex: Map<String, ZipEntry>): String {
        if (OoxmlHelper.findZipEntry(zip, "xl/workbook.xml", zipIndex) != null) return "xl/workbook.xml"
        val rootRels = OoxmlHelper.loadRels(zip, "_rels/.rels", zipIndex)
        val docRel = rootRels.values.firstOrNull { it.type.contains("officeDocument", ignoreCase = true) }
        if (docRel != null) return docRel.target.trimStart('/')
        return "xl/workbook.xml"
    }

    private fun loadSharedStrings(
        zip: ZipFile,
        zipIndex: Map<String, ZipEntry>,
        wbPath: String,
        wbRels: Map<String, OoxmlRel>,
    ): List<String> {
        val rel = wbRels.values.firstOrNull { it.type.contains("sharedStrings", ignoreCase = true) }
        val ssPath = if (rel != null) OoxmlHelper.resolveZipPath(wbPath, rel.target) else "xl/sharedStrings.xml"
        val entry = OoxmlHelper.findZipEntry(zip, ssPath, zipIndex) ?: return emptyList()

        val list = ArrayList<String>(256)
        zip.getInputStream(entry).use { stream ->
            val p = OoxmlHelper.newParser(stream)
            var ev = p.eventType
            while (ev != XmlPullParser.END_DOCUMENT && list.size < MAX_SHARED_STRINGS) {
                if (ev == XmlPullParser.START_TAG && p.name == "si") {
                    val siDepth = p.depth
                    val sb = StringBuilder()
                    while (true) {
                        val sev = p.next()
                        if (sev == XmlPullParser.END_DOCUMENT || (sev == XmlPullParser.END_TAG && p.depth == siDepth)) break
                        if (sev != XmlPullParser.START_TAG) continue
                        when (p.name) {
                            "rPh" -> skipElement(p) // Skip East Asian phonetic ruby hints
                            "t" -> sb.append(safeNextText(p))
                        }
                    }
                    list.add(sb.toString())
                }
                ev = p.next()
            }
        }
        return list
    }

    private fun loadStyles(
        zip: ZipFile,
        zipIndex: Map<String, ZipEntry>,
        wbPath: String,
        wbRels: Map<String, OoxmlRel>,
    ): List<CellXf> {
        val rel = wbRels.values.firstOrNull { it.type.contains("styles", ignoreCase = true) }
        val stPath = if (rel != null) OoxmlHelper.resolveZipPath(wbPath, rel.target) else "xl/styles.xml"
        val entry = OoxmlHelper.findZipEntry(zip, stPath, zipIndex) ?: return emptyList()

        val customNumFmts = HashMap<Int, String>()
        val fonts = ArrayList<FontStyle>()
        val fills = ArrayList<String?>()
        val xfs = ArrayList<CellXf>()

        zip.getInputStream(entry).use { stream ->
            val p = OoxmlHelper.newParser(stream)
            var ev = p.eventType
            while (ev != XmlPullParser.END_DOCUMENT) {
                if (ev == XmlPullParser.START_TAG) {
                    when (p.name) {
                        "numFmt" -> {
                            val id = attrAnyNs(p, "numFmtId")?.toIntOrNull()
                            val code = attrAnyNs(p, "formatCode")
                            if (id != null && !code.isNullOrEmpty()) customNumFmts[id] = code
                        }
                        "fonts" -> {
                            val d = p.depth
                            while (true) {
                                val fev = p.next()
                                if (fev == XmlPullParser.END_DOCUMENT || (fev == XmlPullParser.END_TAG && p.depth == d)) break
                                if (fev == XmlPullParser.START_TAG && p.name == "font") {
                                    fonts.add(parseFont(p))
                                }
                            }
                        }
                        "fills" -> {
                            val d = p.depth
                            while (true) {
                                val fev = p.next()
                                if (fev == XmlPullParser.END_DOCUMENT || (fev == XmlPullParser.END_TAG && p.depth == d)) break
                                if (fev == XmlPullParser.START_TAG && p.name == "fill") {
                                    fills.add(parseFill(p))
                                }
                            }
                        }
                        "cellXfs" -> {
                            val d = p.depth
                            while (true) {
                                val xev = p.next()
                                if (xev == XmlPullParser.END_DOCUMENT || (xev == XmlPullParser.END_TAG && p.depth == d)) break
                                if (xev == XmlPullParser.START_TAG && p.name == "xf") {
                                    val numFmtId = attrAnyNs(p, "numFmtId")?.toIntOrNull() ?: 0
                                    val fontId = attrAnyNs(p, "fontId")?.toIntOrNull() ?: -1
                                    val fillId = attrAnyNs(p, "fillId")?.toIntOrNull() ?: -1
                                    val font = fonts.getOrNull(fontId) ?: FontStyle()
                                    val fill = fills.getOrNull(fillId)
                                    val kind = classifyNumFmt(numFmtId, customNumFmts[numFmtId])
                                    xfs.add(CellXf(kind, font.bold, font.colorHex, fill))
                                }
                            }
                        }
                    }
                }
                ev = p.next()
            }
        }
        return xfs
    }

    private fun parseFont(p: XmlPullParser): FontStyle {
        val depth = p.depth
        var bold = false
        var colorHex: String? = null
        while (true) {
            val ev = p.next()
            if (ev == XmlPullParser.END_DOCUMENT || (ev == XmlPullParser.END_TAG && p.depth == depth)) break
            if (ev != XmlPullParser.START_TAG) continue
            when (p.name) {
                "b" -> {
                    val v = attrAnyNs(p, "val")
                    bold = v == null || (v != "0" && !v.equals("false", ignoreCase = true))
                }
                "color" -> {
                    val rgb = attrAnyNs(p, "rgb")
                    if (rgb != null) {
                        val stripped = if (rgb.length == 8) rgb.substring(2) else rgb
                        colorHex = normalizeHex(stripped)
                    }
                }
            }
        }
        return FontStyle(bold, colorHex)
    }

    private fun parseFill(p: XmlPullParser): String? {
        val depth = p.depth
        var patternType: String? = null
        var fgHex: String? = null
        while (true) {
            val ev = p.next()
            if (ev == XmlPullParser.END_DOCUMENT || (ev == XmlPullParser.END_TAG && p.depth == depth)) break
            if (ev != XmlPullParser.START_TAG) continue
            when (p.name) {
                "patternFill" -> patternType = attrAnyNs(p, "patternType")
                "fgColor" -> {
                    val rgb = attrAnyNs(p, "rgb")
                    if (rgb != null) {
                        val stripped = if (rgb.length == 8) rgb.substring(2) else rgb
                        fgHex = normalizeHex(stripped)
                    }
                }
            }
        }
        if (patternType == null || patternType == "none" || patternType == "gray125") return null
        if (fgHex.equals("FFFFFF", ignoreCase = true) || fgHex.equals("000000", ignoreCase = true)) return null
        return fgHex
    }

    private fun classifyNumFmt(id: Int, customCode: String?): NumKind {
        when (id) {
            9, 10 -> return NumKind.PERCENT
            14, 15, 16, 17 -> return NumKind.DATE
            18, 19, 20, 21, 45, 46, 47 -> return NumKind.TIME
            22 -> return NumKind.DATETIME
            in 1..4, in 37..40, in 48..49 -> return NumKind.NUMBER
        }
        if (customCode.isNullOrEmpty()) return NumKind.GENERAL
        // Strip quoted text & [bracket] tokens (e.g. [Red], [$USD]) before inspecting format tokens.
        val cleaned = buildString(customCode.length) {
            var inQuote = false
            var inBracket = false
            for (ch in customCode) {
                when {
                    ch == '"' -> inQuote = !inQuote
                    !inQuote && ch == '[' -> inBracket = true
                    !inQuote && ch == ']' -> inBracket = false
                    !inQuote && !inBracket -> append(ch.lowercaseChar())
                }
            }
        }
        if ('%' in cleaned) return NumKind.PERCENT
        val hasDate = 'y' in cleaned || 'd' in cleaned
        val hasTime = 'h' in cleaned || 's' in cleaned
        return when {
            hasDate && hasTime -> NumKind.DATETIME
            hasDate -> NumKind.DATE
            hasTime -> NumKind.TIME
            '0' in cleaned || '#' in cleaned -> NumKind.NUMBER
            else -> NumKind.GENERAL
        }
    }

    private fun renderWorksheet(
        parser: XmlPullParser,
        sharedStrings: List<String>,
        cellXfs: List<CellXf>,
        use1904Dates: Boolean,
        out: StringBuilder,
    ) {
        val rowsMap = LinkedHashMap<Int, HashMap<Int, CellData>>()
        val merges = ArrayList<MergeRange>()
        var minRow = Int.MAX_VALUE
        var maxRow = -1
        var maxCol = -1
        var truncatedRows = false
        var truncatedCols = false
        var nextRowIdx = 0

        var ev = parser.eventType
        while (ev != XmlPullParser.END_DOCUMENT) {
            if (ev == XmlPullParser.START_TAG) {
                when (parser.name) {
                    "row" -> {
                        val rowDepth = parser.depth
                        val explicitRow = attrAnyNs(parser, "r")?.toIntOrNull()?.minus(1)?.takeIf { it >= 0 }
                        val rowIdx = explicitRow ?: nextRowIdx
                        nextRowIdx = rowIdx + 1
                        if (rowIdx >= MAX_ROWS_PER_SHEET) {
                            truncatedRows = true
                            skipElement(parser)
                        } else {
                            val rowCells = rowsMap.getOrPut(rowIdx) { HashMap() }
                            var nextCol = 0
                            while (true) {
                                val rev = parser.next()
                                if (rev == XmlPullParser.END_DOCUMENT || (rev == XmlPullParser.END_TAG && parser.depth == rowDepth)) break
                                if (rev == XmlPullParser.START_TAG && parser.name == "c") {
                                    val ref = attrAnyNs(parser, "r")
                                    val colIdx = parseColFromRef(ref) ?: nextCol
                                    nextCol = colIdx + 1
                                    if (colIdx !in 0 until MAX_COLS_PER_SHEET) {
                                        if (colIdx >= MAX_COLS_PER_SHEET) truncatedCols = true
                                        skipElement(parser)
                                        continue
                                    }
                                    val type = attrAnyNs(parser, "t")
                                    val styleIdx = attrAnyNs(parser, "s")?.toIntOrNull() ?: -1
                                    val xf = cellXfs.getOrNull(styleIdx) ?: CellXf()
                                    val cell = parseCell(parser, type, xf, sharedStrings, use1904Dates)
                                    if (cell != null && cell.text.isNotEmpty()) {
                                        rowCells[colIdx] = cell
                                        if (rowIdx < minRow) minRow = rowIdx
                                        if (rowIdx > maxRow) maxRow = rowIdx
                                        if (colIdx > maxCol) maxCol = colIdx
                                    }
                                }
                            }
                            if (rowCells.isEmpty()) rowsMap.remove(rowIdx)
                        }
                    }
                    "mergeCell" -> {
                        parseMergeRange(attrAnyNs(parser, "ref"))?.let { mr ->
                            if (mr.r0 < MAX_ROWS_PER_SHEET && mr.c0 < MAX_COLS_PER_SHEET) {
                                merges.add(mr)
                            }
                        }
                    }
                }
            }
            ev = parser.next()
        }

        if (maxRow < 0 || maxCol < 0) {
            out.append("<p class=\"sheet-note\">Empty worksheet.</p>")
            return
        }

        val startRow = minRow.coerceAtLeast(0)
        val clampedMaxCol = maxCol.coerceAtMost(MAX_COLS_PER_SHEET - 1)
        val mergeOrigins = HashMap<Long, MergeRange>(merges.size)
        val coveredCells = HashSet<Long>(merges.size * 2)
        val rowsWithMerges = BooleanArray(maxRow + 1)
        for (m in merges) {
            val r0 = m.r0.coerceAtLeast(startRow)
            val r1 = m.r1.coerceAtMost(maxRow)
            val c0 = m.c0.coerceAtLeast(0)
            val c1 = m.c1.coerceAtMost(clampedMaxCol)
            if (r1 < r0 || c1 < c0) continue
            val clipped = MergeRange(r0, c0, r1, c1)
            mergeOrigins[cellKey(r0, c0)] = clipped
            for (r in r0..r1) {
                rowsWithMerges[r] = true
                for (c in c0..c1) {
                    if (r != r0 || c != c0) coveredCells.add(cellKey(r, c))
                }
            }
        }

        out.append("<div class=\"tbl-wrap\"><table class=\"xlsx-table\">")
        for (r in startRow..maxRow) {
            val rowCells = rowsMap[r]
            if (rowCells == null && !rowsWithMerges[r]) continue
            out.append("<tr>")
            for (c in 0..clampedMaxCol) {
                val k = cellKey(r, c)
                if (coveredCells.contains(k)) continue
                val merge = mergeOrigins[k]
                val cell = rowCells?.get(c)
                val xf = cell?.xf
                val isDarkFill = xf?.fillHex != null && OoxmlHelper.isDarkHexColor(xf.fillHex)
                out.append("<td")
                val tdClass = when {
                    cell?.isNumeric == true && isDarkFill -> "num tc-dark"
                    cell?.isNumeric == true -> "num"
                    isDarkFill -> "tc-dark"
                    else -> ""
                }
                if (tdClass.isNotEmpty()) out.append(" class=\"").append(tdClass).append('"')
                if (merge != null) {
                    val cs = merge.c1 - merge.c0 + 1
                    val rs = merge.r1 - merge.r0 + 1
                    if (cs > 1) out.append(" colspan=\"").append(cs).append('"')
                    if (rs > 1) out.append(" rowspan=\"").append(rs).append('"')
                }
                if (xf != null && (xf.bold || xf.fillHex != null)) {
                    out.append(" style=\"")
                    if (xf.bold) out.append("font-weight:700;")
                    if (xf.fillHex != null) {
                        out.append("background:#").append(xf.fillHex).append(';')
                        if (isDarkFill) out.append("color:#f8fafc;")
                    }
                    out.append('"')
                }
                out.append('>')
                if (cell == null || cell.text.isEmpty()) {
                    out.append("&nbsp;")
                } else {
                    val col = xf?.colorHex
                    if (col != null && isSaturatedAccentHex(col)) {
                        out.append("<span class=\"c-accent\" style=\"color:#").append(col)
                            .append(";--dc:#").append(brightenAccentForDark(col)).append(";\">")
                            .append(htmlEscape(cell.text)).append("</span>")
                    } else {
                        out.append(htmlEscape(cell.text))
                    }
                }
                out.append("</td>")
            }
            out.append("</tr>")
        }
        out.append("</table></div>")

        if (truncatedRows || truncatedCols) {
            out.append("<p class=\"sheet-note\">Showing up to ")
                .append(MAX_ROWS_PER_SHEET).append(" rows × ")
                .append(MAX_COLS_PER_SHEET).append(" columns for fast mobile viewing.</p>")
        }
    }

    private fun parseCell(
        p: XmlPullParser,
        type: String?,
        xf: CellXf,
        sharedStrings: List<String>,
        use1904Dates: Boolean,
    ): CellData? {
        val depth = p.depth
        var rawValue: String? = null
        val inlineBuf = StringBuilder()

        while (true) {
            val ev = p.next()
            if (ev == XmlPullParser.END_DOCUMENT || (ev == XmlPullParser.END_TAG && p.depth == depth)) break
            if (ev != XmlPullParser.START_TAG) continue
            when (p.name) {
                "v" -> rawValue = safeNextText(p)
                "is" -> {
                    val isDepth = p.depth
                    while (true) {
                        val iev = p.next()
                        if (iev == XmlPullParser.END_DOCUMENT || (iev == XmlPullParser.END_TAG && p.depth == isDepth)) break
                        if (iev == XmlPullParser.START_TAG) {
                            when (p.name) {
                                "rPh" -> skipElement(p)
                                "t" -> inlineBuf.append(safeNextText(p))
                            }
                        }
                    }
                }
                else -> skipElement(p)
            }
        }

        return when (type) {
            "s" -> {
                val idx = rawValue?.trim()?.toIntOrNull() ?: return null
                val s = sharedStrings.getOrNull(idx) ?: return null
                CellData(s, isNumeric = false, xf = xf)
            }
            "inlineStr" -> {
                if (inlineBuf.isEmpty()) null else CellData(inlineBuf.toString(), isNumeric = false, xf = xf)
            }
            "b" -> {
                val v = rawValue?.trim()
                val b = v == "1" || v.equals("true", ignoreCase = true)
                CellData(if (b) "TRUE" else "FALSE", isNumeric = false, xf = xf)
            }
            "e", "str" -> {
                val s = rawValue ?: return null
                CellData(s, isNumeric = false, xf = xf)
            }
            else -> {
                val v = rawValue?.trim() ?: return null
                if (v.isEmpty()) return null
                val num = v.toDoubleOrNull()?.takeIf { it.isFinite() }
                if (num == null || !num.isFinite()) {
                    CellData(v, isNumeric = false, xf = xf)
                } else {
                    val formatted = formatNumber(num, xf.numKind, use1904Dates)
                    val rightAlign = xf.numKind == NumKind.GENERAL || xf.numKind == NumKind.NUMBER || xf.numKind == NumKind.PERCENT
                    CellData(formatted, isNumeric = rightAlign, xf = xf)
                }
            }
        }
    }

    private fun formatNumber(value: Double, kind: NumKind, use1904Dates: Boolean): String {
        return when (kind) {
            NumKind.DATE -> formatExcelDate(value, use1904Dates, includeTime = false)
            NumKind.DATETIME -> formatExcelDate(value, use1904Dates, includeTime = true)
            NumKind.TIME -> formatExcelTime(value)
            NumKind.PERCENT -> {
                val pct = value * 100.0
                "${cleanDecimal(pct, maxDecimals = 2)}%"
            }
            NumKind.NUMBER, NumKind.GENERAL -> cleanDecimal(value, maxDecimals = 6)
        }
    }

    internal fun formatExcelDate(serial: Double, use1904: Boolean, includeTime: Boolean): String {
        if (!serial.isFinite() || serial < 0.0 || serial > 2_958_465.0) {
            return cleanDecimal(serial, maxDecimals = 4)
        }
        var wholeDays = floor(serial).toLong()
        val frac = (serial - wholeDays).coerceIn(0.0, 1.0)
        var mins = if (includeTime) (frac * 24.0 * 60.0).roundToInt() else 0
        if (mins >= 24 * 60) {
            wholeDays += 1L
            mins = 0
        }
        val date = if (use1904) {
            LocalDate.of(1904, 1, 1).plusDays(wholeDays)
        } else {
            // Excel 1900 epoch with Lotus 1-2-3 fake leap day (Feb 29, 1900 = serial 60).
            val adjusted = if (wholeDays >= 60L) wholeDays - 1L else wholeDays
            LocalDate.of(1899, 12, 31).plusDays(adjusted)
        }
        val dateStr = date.toString()
        if (!includeTime || (mins == 0 && frac <= 0.0001)) return dateStr
        return String.format(Locale.US, "%s %02d:%02d", dateStr, mins / 60, mins % 60)
    }

    internal fun formatExcelTime(serial: Double): String {
        if (!serial.isFinite()) return ""
        val frac = (serial - floor(serial)).coerceIn(0.0, 0.999999)
        val totalMinutes = (frac * 24.0 * 60.0).roundToInt() % (24 * 60)
        val hh = totalMinutes / 60
        val mm = totalMinutes % 60
        return String.format(Locale.US, "%02d:%02d", hh, mm)
    }

    private fun cleanDecimal(v: Double, maxDecimals: Int): String {
        if (!v.isFinite()) return "0"
        if (abs(v) < 1e-12) return "0"
        val bd = runCatching {
            BigDecimal.valueOf(v)
                .setScale(maxDecimals, RoundingMode.HALF_UP)
                .stripTrailingZeros()
        }.getOrNull() ?: return v.toString()
        return bd.toPlainString()
    }

    internal fun parseColFromRef(ref: String?): Int? {
        if (ref.isNullOrEmpty()) return null
        var col = 0
        var seenLetter = false
        for (ch in ref) {
            val u = ch.uppercaseChar()
            if (u in 'A'..'Z') {
                col = col * 26 + (u - 'A' + 1)
                if (col > 16_384) return null
                seenLetter = true
            } else {
                break
            }
        }
        return if (seenLetter) col - 1 else null
    }

    private fun parseRowFromRef(ref: String?): Int? {
        if (ref.isNullOrEmpty()) return null
        var idx = 0
        while (idx < ref.length && ref[idx].isLetter()) idx++
        return ref.substring(idx).toIntOrNull()?.minus(1)?.takeIf { it >= 0 }
    }

    private fun parseMergeRange(ref: String?): MergeRange? {
        if (ref.isNullOrEmpty()) return null
        val colon = ref.indexOf(':')
        if (colon <= 0 || colon >= ref.length - 1) return null
        val a = ref.substring(0, colon)
        val b = ref.substring(colon + 1)
        val c0 = parseColFromRef(a) ?: return null
        val r0 = parseRowFromRef(a) ?: return null
        val c1 = parseColFromRef(b) ?: return null
        val r1 = parseRowFromRef(b) ?: return null
        return MergeRange(minOf(r0, r1), minOf(c0, c1), maxOf(r0, r1), maxOf(c0, c1))
    }

    private fun cellKey(row: Int, col: Int): Long = (row.toLong() shl 20) or (col.toLong() and 0xFFFFFL)
}
