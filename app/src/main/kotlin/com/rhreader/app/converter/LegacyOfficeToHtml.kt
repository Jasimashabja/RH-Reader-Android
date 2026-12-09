package com.rhreader.app.converter

import com.rhreader.app.converter.OoxmlHelper.htmlEscape
import com.rhreader.app.converter.OoxmlHelper.sanitizeHref
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.Charset
import java.util.Locale

/**
 * Pure-Kotlin reader converters for .md, .txt, .log, .csv, .rtf, and legacy binary OLE2 .doc / .ppt files.
 */
object LegacyOfficeToHtml {
    private const val MAX_TEXT_BYTES = 4 * 1024 * 1024 // 4 MB guard so giant logs never OOM WebView
    private const val MAX_BINARY_BYTES = 32 * 1024 * 1024 // 32 MB guard for legacy OLE2 .doc/.ppt
    private const val MAX_CSV_ROWS = 3000
    private const val MAX_CSV_COLS = 100
    private const val MAX_PPT_SLIDES = 300
    private val inlineCode = Regex("`([^`]+)`")
    private val inlineImage = Regex("!\\[([^\\]]*)]\\(([^)\\s]+)\\)")
    private val inlineLink = Regex("\\[([^\\]]+)]\\(([^)\\s]+)\\)")
    private val inlineUnderBold = Regex("(?<!\\w)__([^_]+)__(?!\\w)")
    private val inlineUnderItalic = Regex("(?<!\\w)_([^_]+)_(?!\\w)")
    private val inlineBold = Regex("\\*\\*([^*]+)\\*\\*")
    private val inlineItalic = Regex("\\*([^*]+)\\*")
    private val inlineStrike = Regex("~~([^~]+)~~")
    private val orderedItem = Regex("^\\d+\\.\\s+(.+)$")
    private val mdHeading = Regex("^(#{1,6})(?:\\s+(.*))?$")
    private val mdTableSep = Regex("^\\|?(?:\\s*:?-+:?\\s*\\|)+\\s*:?-+:?\\s*\\|?$")
    private val hrRule = Regex("^([-*_])\\1{2,}$")
    private val ctrlChars = Regex("[\\x00-\\x08\\x0B\\x0C\\x0E-\\x1F\\x07]")
    private val htmlStripDangerous = Regex("(?is)<(script|style|iframe|object|embed)[^>]*>.*?</\\1>")
    private val htmlBrTag = Regex("(?i)<br\\s*/?>")
    private val htmlBlockEnd = Regex("(?i)</(p|div|tr|li|h[1-6])>")
    private val htmlAnyTag = Regex("<[^>]+>")

    // Windows-1252 printable Unicode mapping for 0x80..0x9F bytes used in RTF \'xx escapes.
    private val CP1252_HIGH = charArrayOf(
        '\u20AC', '?', '\u201A', '\u0192', '\u201E', '\u2026', '\u2020', '\u2021',
        '\u02C6', '\u2030', '\u0160', '\u2039', '\u0152', '?', '\u017D', '?',
        '?', '\u2018', '\u2019', '\u201C', '\u201D', '\u2022', '\u2013', '\u2014',
        '\u02DC', '\u2122', '\u0161', '\u203A', '\u0153', '?', '\u017E', '\u0178',
    )

    fun convertToHtml(file: File, ext: String, darkMode: Boolean): String = compile(file, ext).render(darkMode)

    fun compile(file: File, ext: String): CompiledHtml =
        file.inputStream().use { input ->
            compileStream(file.nameWithoutExtension, ext, input)
        }

    /** Compiles directly from an InputStream with zero temporary disk file creation. */
    internal fun isOle2ContainerFile(file: java.io.File): Boolean =
        runCatching {
            val hdr = ByteArray(8)
            val n = file.inputStream().use { it.read(hdr) }
            n == 8 && ByteBuffer.wrap(hdr).order(ByteOrder.LITTLE_ENDIAN).getLong(0) == -0x1ee54e5e1fee3030L
        }.getOrDefault(false)

    fun compileStream(title: String, ext: String, input: InputStream): CompiledHtml {
        var detectedSlideDeck = false
        var slideFragments: List<String> = emptyList()
        val bodyHtml = when (ext.lowercase(Locale.ROOT)) {
            "md", "markdown" -> markdownToHtml(readTextBounded(input))
            "csv", "tsv" -> csvToHtml(readTextBounded(input))
            "rtf" -> rtfToHtml(readTextBounded(input))
            "doc", "ppt", "pps", "xls" -> {
                val (html, isDeck, slides) = convertLegacyBinary(readBytesBounded(input, MAX_BINARY_BYTES), ext.lowercase(Locale.ROOT))
                detectedSlideDeck = isDeck
                slideFragments = slides
                html
            }
            else -> {
                val txt = readTextBounded(input)
                if (txt.isEmpty()) "<p>Empty document.</p>" else "<pre class=\"plain\">${htmlEscape(txt)}</pre>"
            }
        }

        val css = if (detectedSlideDeck) {
            "* { box-sizing: border-box; } html, body { margin: 0; padding: 12px 12px 64px 12px; font-family: -apple-system, Roboto, \"Segoe UI\", sans-serif; font-size: 15.5px; line-height: 1.56; color: #181a1f; background: #ecedf0; overflow-wrap: break-word; } .slide-wrap { max-width: 720px; margin: 0 auto 14px auto; } .slide-num { display: inline-block; font-size: 11px; color: #475569; background: rgba(15,23,42,0.06); padding: 2px 8px; border-radius: 10px; margin: 0 0 6px 2px; font-weight: 600; } .legacy-slide { width: 100%; padding: 18px 16px; border: 1px solid #d5dbe3; border-radius: 10px; background: #ffffff; box-shadow: 0 2px 8px rgba(0,0,0,0.07); } .legacy-slide h2 { margin: 0 0 10px 0; font-size: 19px; line-height: 1.3; color: #0f172a; } .legacy-slide p { margin: 0 0 8px 0; white-space: pre-wrap; } .legacy-slide p:last-child { margin-bottom: 0; }"
        } else {
            "* { box-sizing: border-box; } html, body { margin: 0; max-width: 720px; margin: 0 auto; padding: 16px 18px 64px 18px; font-family: -apple-system, Roboto, \"Segoe UI\", sans-serif; font-size: 15.5px; line-height: 1.6; color: #181a1f; background: #ffffff; overflow-wrap: break-word; } h1, h2, h3, h4 { color: #0f172a; margin: 14px 0 6px 0; } h1 { font-size: 22px; border-bottom: 1px solid #e2e8f0; padding-bottom: 5px; } h2 { font-size: 18px; } h3 { font-size: 16px; } p { margin: 0 0 8px 0; white-space: pre-wrap; } hr { border: none; border-top: 1px solid #cbd5e1; margin: 16px 0; } ul, ol { margin: 4px 0 10px 0; padding-left: 22px; } li { margin: 3px 0; } a { color: #1d4ed8; text-decoration: underline; } pre, code { font-family: ui-monospace, monospace; font-size: 13.5px; background: #f8fafc; } .ck { color: #2b4c7e; font-weight: 600; } .cs { color: #9a3412; } .cn { color: #854d0e; } .cc { color: #64748b; font-style: italic; } pre { padding: 10px; border: 1px solid #e2e8f0; border-radius: 6px; white-space: pre-wrap; overflow-wrap: break-word; } pre.plain { background: transparent; border: none; padding: 0; font-size: 14px; line-height: 1.48; } blockquote { border-left: 3px solid #9C8468; border-radius: 0 6px 6px 0; margin: 8px 0; padding: 6px 12px; color: #475569; background: #f8fafc; } .tbl-wrap { width: 100%; overflow-x: auto; -webkit-overflow-scrolling: touch; margin: 8px 0; } table { border-collapse: collapse; width: 100%; font-size: 13.5px; } th, td { border: 1px solid #cbd5e1; padding: 6px 8px; text-align: left; } th { background: #f1f5f9; font-weight: 700; }"
        }

        return CompiledHtml(
            title = title,
            css = css,
            bodyHtml = bodyHtml,
            isSlideDeck = detectedSlideDeck,
            slides = slideFragments,
        )
    }

    private fun readBytesBounded(input: InputStream, maxBytes: Int): ByteArray {
        val out = ByteArrayOutputStream(minOf(maxBytes, 65_536))
        val buf = ByteArray(32 * 1024)
        var remaining = maxBytes
        while (remaining > 0) {
            val read = input.read(buf, 0, minOf(buf.size, remaining))
            if (read < 0) break
            if (read == 0) continue
            out.write(buf, 0, read)
            remaining -= read
        }
        return out.toByteArray()
    }

    /**
     * Reads text up to [MAX_TEXT_BYTES] while stripping UTF-8/UTF-16 BOMs and preserving
     * valid UTF-8 multi-byte boundaries when truncating very large files.
     */
    private fun readTextBounded(input: InputStream): String {
        val out = ByteArrayOutputStream(32 * 1024)
        val buf = ByteArray(32 * 1024)
        var total = 0
        var truncated = false
        while (true) {
            val toRead = minOf(buf.size, MAX_TEXT_BYTES - total + 1)
            val read = input.read(buf, 0, toRead)
            if (read < 0) break
            if (read == 0) continue
            if (total + read > MAX_TEXT_BYTES) {
                val keep = MAX_TEXT_BYTES - total
                if (keep > 0) out.write(buf, 0, keep)
                truncated = true
                break
            }
            out.write(buf, 0, read)
            total += read
        }

        val raw = out.toByteArray()
        if (raw.isEmpty()) return ""

        val decoded = when {
            raw.size >= 3 && raw[0] == 0xEF.toByte() && raw[1] == 0xBB.toByte() && raw[2] == 0xBF.toByte() -> {
                val end = trimIncompleteUtf8Tail(raw, 3, raw.size, truncated)
                String(raw, 3, (end - 3).coerceAtLeast(0), Charsets.UTF_8)
            }
            raw.size >= 2 && raw[0] == 0xFF.toByte() && raw[1] == 0xFE.toByte() -> {
                val len = (raw.size - 2) and 1.inv()
                String(raw, 2, len, Charsets.UTF_16LE)
            }
            raw.size >= 2 && raw[0] == 0xFE.toByte() && raw[1] == 0xFF.toByte() -> {
                val len = (raw.size - 2) and 1.inv()
                String(raw, 2, len, Charsets.UTF_16BE)
            }
            else -> {
                val end = trimIncompleteUtf8Tail(raw, 0, raw.size, truncated)
                String(raw, 0, end, Charsets.UTF_8)
            }
        }
        return if (truncated) "$decoded\n\n[Truncated at 4 MB for fast mobile viewing]" else decoded
    }

    private fun trimIncompleteUtf8Tail(bytes: ByteArray, start: Int, end: Int, truncated: Boolean): Int {
        if (!truncated || end <= start) return end
        var idx = end - 1
        var back = 0
        while (idx >= start && back < 4 && (bytes[idx].toInt() and 0xC0) == 0x80) {
            idx--
            back++
        }
        if (idx < start) return end
        val lead = bytes[idx].toInt() and 0xFF
        val expectedLen = when {
            lead < 0x80 -> 1
            (lead and 0xE0) == 0xC0 -> 2
            (lead and 0xF0) == 0xE0 -> 3
            (lead and 0xF8) == 0xF0 -> 4
            else -> 1
        }
        return if (idx + expectedLen > end) idx else end
    }

    private fun markdownToHtml(md: String): String {
        val sb = StringBuilder(md.length + 256)
        val lines = md.replace("\r\n", "\n").split('\n')
        var inCode = false
        var inBlockComment = false
        var listTag: String? = null
        var i = 0

        fun closeList() {
            listTag?.let {
                sb.append("</").append(it).append('>')
                listTag = null
            }
        }

        while (i < lines.size) {
            val line = lines[i]
            if (line.trimStart().startsWith("```")) {
                closeList()
                sb.append(if (inCode) "</pre>" else "<pre>")
                inCode = !inCode
                inBlockComment = false
                i++
                continue
            }
            if (inCode) {
                val (highlighted, nextBlockState) = highlightCodeLine(line, inBlockComment)
                inBlockComment = nextBlockState
                sb.append(highlighted).append('\n')
                i++
                continue
            }
            val t = line.trim()
            if (t.isEmpty()) {
                closeList()
                i++
                continue
            }

            // GFM Markdown pipe table: header row + separator row (e.g. | --- | --- |)
            if ('|' in t && i + 1 < lines.size && mdTableSep.matches(lines[i + 1].trim())) {
                closeList()
                sb.append("<div class=\"tbl-wrap\"><table><tr>")
                for (cell in splitMdTableRow(t)) {
                    sb.append("<th>").append(inlineMd(cell)).append("</th>")
                }
                sb.append("</tr>")
                i += 2
                while (i < lines.size) {
                    val rowLine = lines[i].trim()
                    if (rowLine.isEmpty() || '|' !in rowLine) break
                    sb.append("<tr>")
                    for (cell in splitMdTableRow(rowLine)) {
                        sb.append("<td>").append(inlineMd(cell)).append("</td>")
                    }
                    sb.append("</tr>")
                    i++
                }
                sb.append("</table></div>")
                continue
            }

            val headingMatch = mdHeading.matchEntire(t)
            val orderedMatch = orderedItem.matchEntire(t)
            when {
                hrRule.matches(t) -> {
                    closeList()
                    sb.append("<hr/>")
                }
                headingMatch != null -> {
                    closeList()
                    val lvl = headingMatch.groupValues[1].length.coerceIn(1, 6)
                    val content = headingMatch.groupValues[2].trim()
                    sb.append("<h$lvl>").append(inlineMd(content)).append("</h$lvl>")
                }
                t.startsWith("- ") || t.startsWith("* ") -> {
                    if (listTag != "ul") {
                        closeList()
                        sb.append("<ul>")
                        listTag = "ul"
                    }
                    val rawItem = t.substring(2)
                    val formatted = when {
                        rawItem.startsWith("[x] ", ignoreCase = true) -> "&#9745; ${inlineMd(rawItem.substring(4))}"
                        rawItem.startsWith("[ ] ") -> "&#9744; ${inlineMd(rawItem.substring(4))}"
                        else -> inlineMd(rawItem)
                    }
                    sb.append("<li>").append(formatted).append("</li>")
                }
                orderedMatch != null -> {
                    if (listTag != "ol") {
                        closeList()
                        sb.append("<ol>")
                        listTag = "ol"
                    }
                    sb.append("<li>").append(inlineMd(orderedMatch.groupValues[1])).append("</li>")
                }
                t.startsWith("> ") -> {
                    closeList()
                    sb.append("<blockquote>").append(inlineMd(t.substring(2))).append("</blockquote>")
                }
                else -> {
                    closeList()
                    sb.append("<p>").append(inlineMd(t)).append("</p>")
                }
            }
            i++
        }
        closeList()
        if (inCode) sb.append("</pre>")
        return sb.toString()
    }

    private val codeKeywords = setOf(
        "auto", "break", "case", "char", "class", "const", "continue", "def", "default", "do",
        "double", "elif", "else", "enum", "extern", "false", "final", "float", "for", "from",
        "fun", "function", "goto", "if", "import", "in", "int", "interface", "let", "long",
        "null", "object", "override", "package", "private", "protected", "public", "register",
        "return", "short", "signed", "sizeof", "static", "struct", "switch", "this", "throw",
        "true", "try", "typedef", "union", "unsigned", "val", "var", "void", "volatile", "when", "while",
    )

    private val cPreprocessorPrefixes = listOf(
        "#include", "#define", "#ifdef", "#ifndef", "#endif", "#pragma", "#if", "#else", "#elif", "#undef",
    )

    private fun highlightCodeLine(line: String, startInBlockComment: Boolean): Pair<String, Boolean> {
        if (line.isEmpty()) return "" to startInBlockComment
        val sb = StringBuilder(line.length + 32)
        var i = 0
        val n = line.length
        var inBlock = startInBlockComment
        var seenNonWs = false

        while (i < n) {
            if (inBlock) {
                val end = line.indexOf("*/", i)
                if (end >= 0) {
                    sb.append("<span class=\"cc\">").append(htmlEscape(line.substring(i, end + 2))).append("</span>")
                    i = end + 2
                    inBlock = false
                    seenNonWs = true
                } else {
                    sb.append("<span class=\"cc\">").append(htmlEscape(line.substring(i))).append("</span>")
                    return sb.toString() to true
                }
                continue
            }

            val c = line[i]
            when {
                // C/Java/Kotlin/JS single-line comment
                (c == '/' && i + 1 < n && line[i + 1] == '/') -> {
                    sb.append("<span class=\"cc\">").append(htmlEscape(line.substring(i))).append("</span>")
                    return sb.toString() to false
                }
                // C preprocessor directive (e.g. #include, #define) vs Python/Shell comment (even when indented)
                c == '#' -> {
                    val tail = line.substring(i)
                    val isDirective = !seenNonWs && cPreprocessorPrefixes.any { pref ->
                        tail.startsWith(pref) && (tail.length == pref.length || !tail[pref.length].isLetterOrDigit())
                    }
                    val cls = if (isDirective) "ck" else "cc"
                    sb.append("<span class=\"").append(cls).append("\">").append(htmlEscape(tail)).append("</span>")
                    return sb.toString() to false
                }
                // Block comment: /* ... */ (supports multi-line spans!)
                c == '/' && i + 1 < n && line[i + 1] == '*' -> {
                    val end = line.indexOf("*/", i + 2)
                    if (end >= 0) {
                        sb.append("<span class=\"cc\">").append(htmlEscape(line.substring(i, end + 2))).append("</span>")
                        i = end + 2
                        seenNonWs = true
                    } else {
                        sb.append("<span class=\"cc\">").append(htmlEscape(line.substring(i))).append("</span>")
                        return sb.toString() to true
                    }
                }
                // Double-quoted string literal
                c == '"' -> {
                    seenNonWs = true
                    var j = i + 1
                    while (j < n) {
                        val ch = line[j]
                        if (ch == '\\' && j + 1 < n) { j += 2; continue }
                        j++
                        if (ch == '"') break
                    }
                    sb.append("<span class=\"cs\">").append(htmlEscape(line.substring(i, j))).append("</span>")
                    i = j
                }
                // Single-quoted char/string literal ONLY when closed on the same line (protects Rust lifetimes like 'a)
                c == '\'' -> {
                    seenNonWs = true
                    var j = i + 1
                    var closed = false
                    while (j < n) {
                        val ch = line[j]
                        if (ch == '\\' && j + 1 < n) { j += 2; continue }
                        j++
                        if (ch == '\'') { closed = true; break }
                    }
                    if (closed) {
                        sb.append("<span class=\"cs\">").append(htmlEscape(line.substring(i, j))).append("</span>")
                        i = j
                    } else {
                        sb.append("&#39;")
                        i++
                    }
                }
                // Numeric literal
                c.isDigit() -> {
                    seenNonWs = true
                    var j = i + 1
                    while (j < n && (line[j].isLetterOrDigit() || line[j] == '.' || line[j] == '_')) j++
                    sb.append("<span class=\"cn\">").append(htmlEscape(line.substring(i, j))).append("</span>")
                    i = j
                }
                // Identifier / keyword
                c.isLetter() || c == '_' -> {
                    seenNonWs = true
                    var j = i + 1
                    while (j < n && (line[j].isLetterOrDigit() || line[j] == '_')) j++
                    val word = line.substring(i, j)
                    if (word in codeKeywords) {
                        sb.append("<span class=\"ck\">").append(word).append("</span>")
                    } else {
                        sb.append(word)
                    }
                    i = j
                }
                else -> {
                    if (!c.isWhitespace()) seenNonWs = true
                    when (c) {
                        '&' -> sb.append("&amp;")
                        '<' -> sb.append("&lt;")
                        '>' -> sb.append("&gt;")
                        else -> sb.append(c)
                    }
                    i++
                }
            }
        }
        return sb.toString() to false
    }

    private fun splitMdTableRow(row: String): List<String> {
        val trimmed = row.trim().removePrefix("|").removeSuffix("|")
        return trimmed.split('|').map { it.trim() }
    }

    private fun inlineMd(text: String): String {
        val tokens = ArrayList<String>(4)
        var enc = htmlEscape(text)
        // Protect inline code & links so asterisks inside code or URLs aren't mangled into <em>/<strong>.
        enc = inlineCode.replace(enc) { match ->
            val idx = tokens.size
            tokens.add("<code>${match.groupValues[1]}</code>")
            "\u0000$idx\u0000"
        }
        enc = inlineImage.replace(enc) { match ->
            val alt = match.groupValues[1].ifBlank { "Image" }
            val idx = tokens.size
            tokens.add("<code>[Image: $alt]</code>")
            "\u0000$idx\u0000"
        }
        enc = inlineLink.replace(enc) { match ->
            val label = match.groupValues[1]
            val rawUrl = match.groupValues[2].replace("&amp;", "&")
            val safe = sanitizeHref(rawUrl)
            val idx = tokens.size
            tokens.add(if (safe != null) "<a href=\"${htmlEscape(safe)}\">$label</a>" else label)
            "\u0000$idx\u0000"
        }
        enc = inlineBold.replace(enc, "<strong>$1</strong>")
        enc = inlineUnderBold.replace(enc, "<strong>$1</strong>")
        enc = inlineItalic.replace(enc, "<em>$1</em>")
        enc = inlineUnderItalic.replace(enc, "<em>$1</em>")
        enc = inlineStrike.replace(enc, "<del>$1</del>")
        if (tokens.isNotEmpty()) {
            for (i in tokens.indices.reversed()) {
                enc = enc.replace("\u0000$i\u0000", tokens[i])
            }
        }
        return enc
    }

    /** Full RFC-4180 CSV/TSV parser supporting quoted commas, escaped quotes, and multiline quoted cells. */
    private fun csvToHtml(csv: String): String {
        val normalized = csv.replace("\r\n", "\n").replace('\r', '\n')
        val firstLineEnd = normalized.indexOf('\n').let { if (it < 0) normalized.length else it }
        val headerSample = normalized.substring(0, firstLineEnd)
        if (normalized.isBlank()) return ""
        val delimiter = detectDelimiter(headerSample)

        val (rows, truncated) = parseCsvRows(normalized, delimiter)
        if (rows.isEmpty()) return ""
        val sb = StringBuilder(minOf(csv.length + 256, 2_000_000)).append("<div class=\"tbl-wrap\"><table>")
        for ((i, row) in rows.withIndex()) {
            val tag = if (i == 0) "th" else "td"
            sb.append("<tr>")
            for (cell in row) {
                sb.append('<').append(tag).append('>')
                    .append(htmlEscape(cell).replace("\n", "<br/>"))
                    .append("</").append(tag).append('>')
            }
            sb.append("</tr>")
        }
        sb.append("</table></div>")
        if (truncated) {
            sb.append("<p class=\"sheet-note\">Showing up to ")
                .append(MAX_CSV_ROWS).append(" rows × ")
                .append(MAX_CSV_COLS).append(" columns for fast mobile viewing.</p>")
        }
        return sb.toString()
    }

    private fun detectDelimiter(headerLine: String): Char {
        var commas = 0
        var tabs = 0
        var semis = 0
        var inQuotes = false
        for (c in headerLine) {
            if (c == '"') inQuotes = !inQuotes
            else if (!inQuotes) {
                when (c) {
                    ',' -> commas++
                    '\t' -> tabs++
                    ';' -> semis++
                }
            }
        }
        return when {
            tabs > commas && tabs >= semis -> '\t'
            semis > commas && semis > tabs -> ';'
            else -> ','
        }
    }

    private fun parseCsvRows(csv: String, delimiter: Char): Pair<List<List<String>>, Boolean> {
        val rows = ArrayList<List<String>>()
        var curRow = ArrayList<String>(8)
        val curCell = StringBuilder()
        var inQuotes = false
        var truncated = false
        var i = 0
        val n = csv.length

        while (i < n) {
            val c = csv[i]
            when {
                inQuotes && c == '"' -> {
                    if (i + 1 < n && csv[i + 1] == '"') {
                        curCell.append('"')
                        i++
                    } else {
                        inQuotes = false
                    }
                }
                !inQuotes && c == '"' && curCell.isEmpty() -> inQuotes = true
                !inQuotes && c == delimiter -> {
                    if (curRow.size < MAX_CSV_COLS) {
                        curRow.add(curCell.toString().trim())
                    } else {
                        truncated = true
                    }
                    curCell.setLength(0)
                }
                !inQuotes && c == '\n' -> {
                    if (curRow.size < MAX_CSV_COLS) {
                        curRow.add(curCell.toString().trim())
                    } else {
                        truncated = true
                    }
                    curCell.setLength(0)
                    if (curRow.any { it.isNotEmpty() }) {
                        if (rows.size >= MAX_CSV_ROWS) {
                            truncated = true
                            return rows to true
                        }
                        rows.add(curRow)
                    }
                    curRow = ArrayList(8)
                }
                else -> {
                    if (curRow.size < MAX_CSV_COLS) curCell.append(c)
                }
            }
            i++
        }
        if (curCell.isNotEmpty() || curRow.isNotEmpty()) {
            if (curRow.size < MAX_CSV_COLS) {
                curRow.add(curCell.toString().trim())
            } else {
                truncated = true
            }
            if (curRow.any { it.isNotEmpty() }) {
                if (rows.size < MAX_CSV_ROWS) {
                    rows.add(curRow)
                } else {
                    truncated = true
                }
            }
        }
        return rows to truncated
    }

    private fun rtfToHtml(rtf: String): String {
        val plain = extractRtfPlainText(rtf)
        return plain.split('\n').joinToString("") { "<p>${htmlEscape(it)}</p>" }
    }

    private fun decodeCp1252Byte(b: Int): Char =
        if (b in 0x80..0x9F) CP1252_HIGH[b - 0x80] else b.toChar()

    private fun extractRtfPlainText(rtf: String): String {
        if (rtf.isEmpty()) return ""
        val sb = StringBuilder(rtf.length / 2)
        val skipStack = ArrayDeque<Boolean>()
        val ucStack = ArrayDeque<Int>()
        var skip = false
        var uc = 1
        var skipNext = 0
        var i = 0
        while (i < rtf.length && sb.length < 4_000_000) {
            val c = rtf[i]
            when {
                c == '{' -> {
                    skipStack.addLast(skip)
                    ucStack.addLast(uc)
                    skipNext = 0
                }
                c == '}' -> {
                    skip = if (skipStack.isNotEmpty()) skipStack.removeAt(skipStack.lastIndex) else false
                    uc = if (ucStack.isNotEmpty()) ucStack.removeAt(ucStack.lastIndex) else 1
                    skipNext = 0
                }
                c == '\r' || c == '\n' -> Unit
                c == '\\' -> {
                    if (i + 1 >= rtf.length) break
                    val next = rtf[++i]
                    when (next) {
                        '\\', '{', '}' -> {
                            if (!skip && skipNext == 0) sb.append(next)
                            if (skipNext > 0) skipNext--
                        }
                        '\r', '\n' -> {
                            if (!skip) sb.append('\n')
                            if (next == '\r' && i + 1 < rtf.length && rtf[i + 1] == '\n') i++
                        }
                        '*' -> skip = true
                        '\'' -> {
                            if (i + 2 < rtf.length) {
                                val hex = rtf.substring(i + 1, i + 3).toIntOrNull(16)
                                if (hex != null) {
                                    i += 2
                                    if (!skip && skipNext == 0) sb.append(decodeCp1252Byte(hex))
                                    if (skipNext > 0) skipNext--
                                }
                            }
                        }
                        '~' -> if (!skip) sb.append(' ')
                        '-', '_' -> if (!skip) sb.append('-')
                        else -> {
                            if (!next.isLetter()) {
                                // Non-letter RTF control symbol (e.g., \:, \|, \!) -> consume without rewinding.
                            } else {
                                val wStart = i
                                while (i < rtf.length && rtf[i].isLetter()) i++
                                val word = rtf.substring(wStart, i)
                                var param: Int? = null
                                if (i < rtf.length && (rtf[i] == '-' || rtf[i].isDigit())) {
                                    val nStart = i
                                    if (rtf[i] == '-') i++
                                    while (i < rtf.length && rtf[i].isDigit()) i++
                                    param = rtf.substring(nStart, i).toIntOrNull()
                                }
                                if (i < rtf.length && rtf[i] == ' ') i++
                                i--
                                if (word in SKIP_RTF_WORDS) {
                                    skip = true
                                } else if (word == "uc" && param != null) {
                                    uc = param.coerceAtLeast(0)
                                } else if (!skip) {
                                    when (word) {
                                        "par", "line" -> sb.append('\n')
                                        "tab" -> sb.append('\t')
                                        "emdash" -> sb.append('\u2014')
                                        "endash" -> sb.append('\u2013')
                                        "bullet" -> sb.append('\u2022')
                                        "lquote" -> sb.append('\u2018')
                                        "rquote" -> sb.append('\u2019')
                                        "ldblquote" -> sb.append('\u201C')
                                        "rdblquote" -> sb.append('\u201D')
                                        "u" -> if (param != null) {
                                            val code = if (param < 0) param + 65536 else param
                                            if (code in 0..0xFFFF) sb.append(code.toChar())
                                            skipNext = uc
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                skipNext > 0 -> skipNext--
                !skip -> sb.append(c)
            }
            i++
        }
        return sb.toString()
    }

    private fun convertLegacyBinary(bytes: ByteArray, ext: String): Triple<String, Boolean, List<String>> {
        if (bytes.size < 8) return Triple("<p>Empty legacy document.</p>", false, emptyList())
        val isOle2 = bytes.size >= 512 &&
            ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).getLong(0) == -0x1ee54e5e1fee3030L
        if (!isOle2) {
            val probe = String(bytes, 0, minOf(bytes.size, 256), Charsets.UTF_8).trimStart()
            if (probe.startsWith("{\\rtf", ignoreCase = true)) {
                return Triple(rtfToHtml(String(bytes, Charsets.UTF_8)), false, emptyList())
            }
            if (probe.startsWith("<html", ignoreCase = true) ||
                probe.startsWith("<!doctype", ignoreCase = true) ||
                probe.startsWith("<meta", ignoreCase = true) ||
                probe.startsWith("<body", ignoreCase = true) ||
                probe.startsWith("<table", ignoreCase = true)
            ) {
                return Triple(sanitizeHtmlDocumentFallback(String(bytes, Charsets.UTF_8)), false, emptyList())
            }
            val msg = if (bytes.size < 512) "<p>Unsupported or corrupted legacy file.</p>" else "<p>Unsupported binary document format.</p>"
            return Triple(msg, false, emptyList())
        }

        val streams = readOleStreams(bytes)
        if (streams.containsKey("EncryptedPackage") || streams.containsKey("EncryptionInfo")) {
            throw IllegalArgumentException("This file is password-protected and cannot be opened.")
        }
        val hasPptStream = streams.containsKey("PowerPoint Document")
        val hasWordStream = streams.containsKey("WordDocument")
        val xlsStream = streams["Workbook"] ?: streams["Book"]

        if (ext == "xls" || (xlsStream != null && !hasWordStream && !hasPptStream)) {
            val wb = xlsStream ?: return Triple("<p>No readable worksheet found in this .xls file.</p>", false, emptyList())
            return Triple(extractXlsHtml(wb), false, emptyList())
        }
        if (ext == "ppt" || ext == "pps" || (hasPptStream && !hasWordStream)) {
            val ppt = streams["PowerPoint Document"]
                ?: return Triple("<p>No readable slide text found.</p>", true, emptyList())
            val slides = extractPptSlides(ppt, streams["Current User"]).take(MAX_PPT_SLIDES)
            val fragments = ArrayList<String>(slides.size)
            val sb = StringBuilder()
            for ((i, s) in slides.withIndex()) {
                val slideSb = StringBuilder(512)
                slideSb.append("<div class=\"slide-wrap\" id=\"slide-").append(i)
                    .append("\"><div class=\"slide-num\">Slide ")
                    .append(i + 1).append(" / ").append(slides.size)
                    .append("</div><section class=\"slide legacy-slide\">")
                for ((idx, block) in s.withIndex()) {
                    val lines = block.split('\n').map { it.trim() }.filter { it.isNotEmpty() }
                    if (lines.isEmpty()) continue
                    if (idx == 0 && lines.size == 1 && lines[0].length <= 120) {
                        slideSb.append("<h2>").append(htmlEscape(lines[0])).append("</h2>")
                    } else {
                        for (line in lines) {
                            slideSb.append("<p>").append(htmlEscape(line)).append("</p>")
                        }
                    }
                }
                slideSb.append("</section></div>")
                val frag = slideSb.toString()
                fragments.add(frag)
                sb.append(frag)
            }
            val html = sb.toString().ifEmpty { "<p>No readable slide text found.</p>" }
            return Triple(html, true, fragments)
        }

        val wordDoc = streams["WordDocument"]
            ?: return Triple("<p>Unable to read legacy .doc file.</p>", false, emptyList())
        val paras = extractDocParagraphs(wordDoc, streams)
        return Triple(paras.joinToString("") { "<p>${htmlEscape(it)}</p>" }, false, emptyList())
    }

    internal fun cleanWordBinaryText(raw: String): List<String> {
        // Strip hidden Word field instructions (0x13 .. 0x14) while preserving visible display values (0x14 .. 0x15).
        val sb = StringBuilder(raw.length)
        var fieldDepth = 0
        var inInstruction = false
        for (ch in raw) {
            when (ch.code) {
                0x13 -> {
                    fieldDepth++
                    inInstruction = true
                }
                0x14 -> {
                    if (fieldDepth > 0) inInstruction = false
                }
                0x15 -> {
                    if (fieldDepth > 0) fieldDepth--
                    inInstruction = false
                }
                0x07 -> {
                    if (!inInstruction) sb.append("  ")
                }
                0x0B, 0x0C, 0x0D -> {
                    if (!inInstruction) sb.append('\n')
                }
                else -> if (!inInstruction) sb.append(ch)
            }
        }
        return sb.toString().split('\n')
            .map { ctrlChars.replace(it, " ").trim() }
            .filter { it.isNotEmpty() }
    }

    private fun extractDocParagraphs(wordDoc: ByteArray, streams: Map<String, ByteArray>): List<String> {
        if (wordDoc.size < 0x01AA) return listOf("Unable to read legacy .doc structure.")
        val bb = ByteBuffer.wrap(wordDoc).order(ByteOrder.LITTLE_ENDIAN)
        val fibFlags = bb.getShort(0x000A).toInt() and 0xFFFF
        val primaryTable = if ((fibFlags and 0x0200) != 0) "1Table" else "0Table"
        val fallbackTable = if (primaryTable == "1Table") "0Table" else "1Table"
        val fcClx = bb.getInt(0x01A2)
        val lcbClx = bb.getInt(0x01A6)
        val table = streams[primaryTable] ?: streams[fallbackTable]

        val rawText = if (table != null && fcClx > 0 && lcbClx > 0 && fcClx.toLong() + lcbClx.toLong() <= table.size) {
            tryReadPieceTable(wordDoc, table, fcClx, lcbClx)
        } else null

        val text = rawText
            ?: extractAsciiUtf16Runs(wordDoc, 0x0800).takeIf { it.isNotBlank() }
            ?: extractAsciiLatin1Runs(wordDoc, 0x0400)
        return cleanWordBinaryText(text)
    }

    private fun extractAsciiLatin1Runs(buf: ByteArray, start: Int): String {
        val sb = StringBuilder()
        val run = StringBuilder()
        var i = start.coerceAtMost(buf.size)
        while (i < buf.size) {
            val b = buf[i].toInt() and 0xFF
            if (b == 13 || b == 10 || b == 9 || b in 32..126) {
                run.append(b.toChar())
            } else {
                if (run.length >= 6) {
                    sb.append(run).append('\n')
                }
                run.setLength(0)
            }
            i++
        }
        if (run.length >= 6) sb.append(run)
        return sb.toString()
    }

    private fun tryReadPieceTable(wordDoc: ByteArray, table: ByteArray, off: Int, len: Int): String? {
        val tb = ByteBuffer.wrap(table, off, len).order(ByteOrder.LITTLE_ENDIAN)
        var pos = 0
        while (pos < len && table[off + pos].toInt() == 0x01) {
            if (pos + 3 > len) return null
            val cb = tb.getShort(off + pos + 1).toInt() and 0xFFFF
            pos += 3 + cb
        }
        if (pos + 5 > len || table[off + pos].toInt() != 0x02) return null
        val lcb = tb.getInt(off + pos + 1)
        if (lcb < 12 || pos.toLong() + 5L + lcb.toLong() > len) return null
        val plcBase = off + pos + 5
        val n = (lcb - 4) / 12
        val sb = StringBuilder()
        val maxDocChars = 4_000_000
        for (i in 0 until n) {
            if (sb.length >= maxDocChars) break
            val cpStart = tb.getInt(plcBase + i * 4).toLong()
            val cpEnd = tb.getInt(plcBase + (i + 1) * 4).toLong()
            val countLong = cpEnd - cpStart
            if (countLong <= 0L || countLong > 5_000_000L) continue
            val count = countLong.toInt()
            val fcRaw = tb.getInt(plcBase + (n + 1) * 4 + i * 8 + 2).toLong() and 0xFFFFFFFFL
            val compressed = (fcRaw and 0x40000000L) != 0L
            val fc = (fcRaw and 0x3FFFFFFFL).toInt()
            if (compressed) {
                val bOff = fc / 2
                if (bOff in 0 until wordDoc.size) {
                    val bLen = minOf(count, wordDoc.size - bOff)
                    if (bLen > 0) sb.append(String(wordDoc, bOff, bLen, cp1252Charset))
                }
            } else if (fc in 0 until wordDoc.size) {
                val bLen = minOf(count * 2, wordDoc.size - fc) and 1.inv()
                if (bLen >= 2) sb.append(String(wordDoc, fc, bLen, Charsets.UTF_16LE))
            }
        }
        return sb.toString().takeIf { it.isNotBlank() }
    }

    private fun extractAsciiUtf16Runs(buf: ByteArray, start: Int): String {
        val sb = StringBuilder()
        val bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN)
        var i = start
        while (i + 1 < buf.size) {
            val c = (bb.getShort(i).toInt() and 0xFFFF).toChar()
            if (c == '\r' || c == '\n' || (c.code in 32..126)) sb.append(c)
            else if (sb.isNotEmpty() && sb.last() != '\n') sb.append('\n')
            i += 2
        }
        return sb.toString()
    }

    private val cp1252Charset: Charset = runCatching { Charset.forName("windows-1252") }.getOrDefault(Charsets.ISO_8859_1)

    /**
     * Spec-accurate PowerPoint 97-2003 (.ppt) slide text extractor:
     * 1. Follows Current User -> UserEditAtom -> PersistDirectoryAtom chain so incremental edits
     *    only yield LIVE slides in exact presentation order (no deleted ghost slides).
     * 2. Merges SlideListWithText (instance 0 = slides) with each live SlideContainer (0x03EE),
     *    skipping MainMaster (0x03F8), Notes (0x03F0), and Handout (0x0FC9) boilerplate.
     * 3. Decodes TextBytesAtom (0x0FA8) using Windows-1252 and converts 0x0B/0x0D soft/hard breaks.
     */
    internal fun extractPptSlides(ppt: ByteArray, currentUser: ByteArray? = null): List<List<String>> {
        val bb = ByteBuffer.wrap(ppt).order(ByteOrder.LITTLE_ENDIAN)

        fun cleanPptText(raw: String): String {
            val sb = StringBuilder(raw.length)
            for (ch in raw) {
                when (ch.code) {
                    0x0B, 0x0D -> sb.append('\n')
                    0x09, 0x0A -> sb.append(ch)
                    else -> if (ch.code >= 0x20 && ch.code != 0x7F && ch.code != 0xFFFD) sb.append(ch)
                }
            }
            return sb.toString().lines().map { it.trim() }.filter { it.isNotEmpty() }.joinToString("\n")
        }

        fun decodeTextAtom(recType: Int, dataOffset: Int, len: Int): String? {
            if (dataOffset < 0 || len <= 0 || dataOffset + len > ppt.size) return null
            val raw = when (recType) {
                0x0FA0 -> if (len >= 2) String(ppt, dataOffset, len and 1.inv(), Charsets.UTF_16LE) else return null
                0x0FA8 -> String(ppt, dataOffset, len, cp1252Charset)
                else -> return null
            }
            return cleanPptText(raw).takeIf { it.isNotEmpty() }
        }

        fun extractTextsInRange(startPos: Int, endPos: Int): List<String> {
            val out = ArrayList<String>()
            var p = startPos
            val limit = minOf(endPos, ppt.size)
            while (p + 8 <= limit) {
                val verInst = bb.getShort(p).toInt() and 0xFFFF
                val ver = verInst and 0x0F
                val recType = bb.getShort(p + 2).toInt() and 0xFFFF
                val recLen = bb.getInt(p + 4).toLong() and 0xFFFFFFFFL
                val nextEnd = p + 8L + recLen
                if (ver == 0x0F) {
                    // Skip nested master/notes containers if encountered
                    if (recType == 0x03F8 || recType == 0x03F0 || recType == 0x0FC9) {
                        if (nextEnd > limit || nextEnd <= p) break
                        p = nextEnd.toInt()
                    } else {
                        p += 8
                    }
                    continue
                }
                if (nextEnd > limit) break
                if (recType == 0x0FA0 || recType == 0x0FA8) {
                    decodeTextAtom(recType, p + 8, (nextEnd - (p + 8L)).toInt().coerceAtLeast(0))?.let { out.add(it) }
                }
                p = nextEnd.toInt()
            }
            return out
        }

        // Step 1: Locate latest UserEditAtom offset (from Current User stream or last 0x0FF5 record in ppt)
        var latestUserEditOff = -1
        if (currentUser != null && currentUser.size >= 24) {
            val cub = ByteBuffer.wrap(currentUser).order(ByteOrder.LITTLE_ENDIAN)
            val recType = cub.getShort(2).toInt() and 0xFFFF
            if (recType == 0x0FF6) {
                val off = cub.getInt(16)
                if (off in 0..(ppt.size - 32)) latestUserEditOff = off
            }
        }
        if (latestUserEditOff < 0) {
            var scan = 0
            while (scan + 8 <= ppt.size) {
                val ver = bb.getShort(scan).toInt() and 0x0F
                val recType = bb.getShort(scan + 2).toInt() and 0xFFFF
                val recLen = bb.getInt(scan + 4).toLong() and 0xFFFFFFFFL
                if (recType == 0x0FF5 && scan + 8L + recLen <= ppt.size) {
                    latestUserEditOff = scan
                }
                if (ver == 0x0F) {
                    scan += 8
                } else {
                    if (scan + 8L + recLen > ppt.size) break
                    scan += 8 + recLen.toInt()
                }
            }
        }

        // Step 2: Walk UserEditAtom chain (newest -> oldest) to build authoritative persistId -> offset map
        if (latestUserEditOff >= 0 && latestUserEditOff + 32 <= ppt.size) {
            val persistMap = HashMap<Int, Int>()
            var docPersistId = -1
            var editOff = latestUserEditOff
            val visitedEdits = HashSet<Int>()
            var hops = 0
            while (editOff >= 0 && editOff + 32 <= ppt.size && visitedEdits.add(editOff) && hops < 256) {
                hops++
                val recType = bb.getShort(editOff + 2).toInt() and 0xFFFF
                if (recType != 0x0FF5) break
                val prevEditOff = bb.getInt(editOff + 16)
                val persistDirOff = bb.getInt(editOff + 20)
                if (docPersistId < 0) docPersistId = bb.getInt(editOff + 24)

                // Parse PersistDirectoryAtom (0x1772): newer entries win via putIfAbsent
                if (persistDirOff in 0..(ppt.size - 8)) {
                    val pdType = bb.getShort(persistDirOff + 2).toInt() and 0xFFFF
                    val pdLen = bb.getInt(persistDirOff + 4).toLong() and 0xFFFFFFFFL
                    val pdEnd = minOf(persistDirOff + 8L + pdLen, ppt.size.toLong()).toInt()
                    if (pdType == 0x1772) {
                        var dp = persistDirOff + 8
                        while (dp + 4 <= pdEnd) {
                            val header = bb.getInt(dp)
                            dp += 4
                            val startId = header and 0x000FFFFF
                            val count = (header ushr 20) and 0x0FFF
                            if (count <= 0 || dp + count * 4 > pdEnd) break
                            for (k in 0 until count) {
                                val objOff = bb.getInt(dp)
                                dp += 4
                                if (objOff >= 0 && objOff + 8 <= ppt.size) {
                                    persistMap.putIfAbsent(startId + k, objOff)
                                }
                            }
                        }
                    }
                }
                editOff = if (prevEditOff > 0 && prevEditOff != editOff) prevEditOff else -1
            }

            // Step 3: Parse DocumentContainer (0x03E8) -> SlideListWithText (0x0FF0, instance 0 = slides)
            val docOff = persistMap[docPersistId]
            if (docOff != null && docOff + 8 <= ppt.size && (bb.getShort(docOff + 2).toInt() and 0xFFFF) == 0x03E8) {
                val docLen = bb.getInt(docOff + 4).toLong() and 0xFFFFFFFFL
                val docEnd = minOf(docOff + 8L + docLen, ppt.size.toLong()).toInt()
                val liveSlides = ArrayList<List<String>>()
                var dp = docOff + 8
                while (dp + 8 <= docEnd) {
                    val verInst = bb.getShort(dp).toInt() and 0xFFFF
                    val ver = verInst and 0x0F
                    val inst = (verInst ushr 4) and 0x0FFF
                    val recType = bb.getShort(dp + 2).toInt() and 0xFFFF
                    val recLen = bb.getInt(dp + 4).toLong() and 0xFFFFFFFFL
                    val recEnd = minOf(dp + 8L + recLen, docEnd.toLong()).toInt()

                    if (recType == 0x0FF0 && inst == 0) {
                        // SlideListWithText for actual presentation slides (inst 0)
                        var sp = dp + 8
                        var curPersistId = -1
                        var curSltTexts = ArrayList<String>()

                        fun flushLiveSlide() {
                            if (curPersistId < 0 && curSltTexts.isEmpty()) return
                            val merged = ArrayList<String>()
                            val seen = HashSet<String>()
                            for (t in curSltTexts) {
                                if (seen.add(t)) merged.add(t)
                            }
                            val slideOff = persistMap[curPersistId]
                            if (slideOff != null && slideOff + 8 <= ppt.size) {
                                val sType = bb.getShort(slideOff + 2).toInt() and 0xFFFF
                                val sLen = bb.getInt(slideOff + 4).toLong() and 0xFFFFFFFFL
                                if (sType == 0x03EE) {
                                    for (t in extractTextsInRange(slideOff + 8, minOf(slideOff + 8L + sLen, ppt.size.toLong()).toInt())) {
                                        if (seen.add(t)) merged.add(t)
                                    }
                                }
                            }
                            if (merged.isNotEmpty()) liveSlides.add(merged)
                            curPersistId = -1
                            curSltTexts = ArrayList()
                        }

                        while (sp + 8 <= recEnd) {
                            val sVer = bb.getShort(sp).toInt() and 0x0F
                            val sType = bb.getShort(sp + 2).toInt() and 0xFFFF
                            val sLen = bb.getInt(sp + 4).toLong() and 0xFFFFFFFFL
                            val sEnd = minOf(sp + 8L + sLen, recEnd.toLong()).toInt()
                            if (sVer == 0x0F) {
                                sp += 8
                                continue
                            }
                            when (sType) {
                                0x03F3 -> { // SlidePersistAtom
                                    flushLiveSlide()
                                    if (sp + 12 <= sEnd) curPersistId = bb.getInt(sp + 8)
                                }
                                0x0FA0, 0x0FA8 -> {
                                    decodeTextAtom(sType, sp + 8, (sEnd - (sp + 8)).coerceAtLeast(0))?.let { curSltTexts.add(it) }
                                }
                            }
                            if (sEnd <= sp + 8 && sLen > 0) break
                            sp = sEnd
                        }
                        flushLiveSlide()
                        dp = recEnd
                        continue
                    }

                    if (ver == 0x0F) {
                        dp += 8
                    } else {
                        if (recEnd <= dp) break
                        dp = recEnd
                    }
                }
                if (liveSlides.isNotEmpty()) return liveSlides
            }
        }

        // Step 4: Clean container-aware fallback (strictly skips MainMaster 0x03F8, Notes 0x03F0, Handout 0x0FC9)
        val fallbackSlides = ArrayList<List<String>>()
        var pos = 0
        while (pos + 8 <= ppt.size) {
            val ver = bb.getShort(pos).toInt() and 0x0F
            val recType = bb.getShort(pos + 2).toInt() and 0xFFFF
            val recLen = bb.getInt(pos + 4).toLong() and 0xFFFFFFFFL
            val recEnd = minOf(pos + 8L + recLen, ppt.size.toLong()).toInt()
            if (ver == 0x0F) {
                when (recType) {
                    0x03F8, 0x03F0, 0x0FC9 -> {
                        // Skip Master / Notes / Handout containers entirely
                        if (recEnd <= pos) break
                        pos = recEnd
                    }
                    0x03EE -> {
                        val texts = extractTextsInRange(pos + 8, recEnd)
                        if (texts.isNotEmpty()) fallbackSlides.add(texts)
                        if (recEnd <= pos) break
                        pos = recEnd
                    }
                    else -> pos += 8
                }
            } else {
                if (pos + 8L + recLen > ppt.size) break
                pos = recEnd
            }
        }
        return fallbackSlides
    }


    /** Pure-Kotlin BIFF8 (.xls Excel 97-2003) Workbook stream extractor. */
    internal fun extractXlsHtml(wb: ByteArray): String {
        val bb = ByteBuffer.wrap(wb).order(ByteOrder.LITTLE_ENDIAN)
        val sheetNames = ArrayList<String>()
        val sst = ArrayList<String>()
        val sheets = ArrayList<LinkedHashMap<Int, HashMap<Int, String>>>()
        var curSheet: LinkedHashMap<Int, HashMap<Int, String>>? = null
        var pendingFormulaRow = -1
        var pendingFormulaCol = -1
        var pos = 0

        fun decodeRk(rk: Int): String {
            val isInt = (rk and 0x02) != 0
            val div100 = (rk and 0x01) != 0
            var v = if (isInt) (rk shr 2).toDouble() else {
                val bits = (rk and 0xFFFFFFFC.toInt()).toLong() shl 32
                java.lang.Double.longBitsToDouble(bits)
            }
            if (div100) v /= 100.0
            if (!v.isFinite()) return ""
            val longV = v.toLong()
            return if (v == longV.toDouble() && kotlin.math.abs(v) < 1e15) {
                longV.toString()
            } else {
                String.format(java.util.Locale.US, "%.4f", v).trimEnd('0').trimEnd('.')
            }
        }

        while (pos + 4 <= wb.size) {
            val recType = bb.getShort(pos).toInt() and 0xFFFF
            val recLen = bb.getShort(pos + 2).toInt() and 0xFFFF
            val dataStart = pos + 4
            if (dataStart + recLen > wb.size) break
            when (recType) {
                0x0809 -> { // BOF
                    if (recLen >= 4) {
                        val subType = bb.getShort(dataStart + 2).toInt() and 0xFFFF
                        if (subType == 0x0010) { // Worksheet
                            curSheet = LinkedHashMap()
                            sheets.add(curSheet)
                        }
                    }
                }
                0x0085 -> { // BOUNDSHEET
                    if (recLen >= 8) {
                        val cch = wb[dataStart + 6].toInt() and 0xFF
                        val flags = wb[dataStart + 7].toInt() and 0xFF
                        val isUtf16 = (flags and 0x01) != 0
                        val byteLen = if (isUtf16) cch * 2 else cch
                        if (dataStart + 8 + byteLen <= dataStart + recLen) {
                            val name = if (isUtf16) {
                                String(wb, dataStart + 8, byteLen, Charsets.UTF_16LE)
                            } else {
                                String(wb, dataStart + 8, byteLen, Charsets.ISO_8859_1)
                            }
                            sheetNames.add(name)
                        }
                    }
                }
                0x00FC -> { // SST (Shared String Table)
                    if (recLen >= 8) {
                        val uniqueCount = bb.getInt(dataStart + 4).coerceIn(0, 50_000)
                        var p = dataStart + 8
                        val end = dataStart + recLen
                        for (i in 0 until uniqueCount) {
                            if (p + 3 > end) break
                            val cch = bb.getShort(p).toInt() and 0xFFFF
                            val flags = wb[p + 2].toInt() and 0xFF
                            p += 3
                            val isUtf16 = (flags and 0x01) != 0
                            val hasExt = (flags and 0x04) != 0
                            val hasRich = (flags and 0x08) != 0
                            val rtRuns = if (hasRich && p + 2 <= end) { val r = bb.getShort(p).toInt() and 0xFFFF; p += 2; r } else 0
                            val extLen = if (hasExt && p + 4 <= end) { val e = bb.getInt(p); p += 4; e } else 0
                            if (extLen < 0) break
                            val byteLen = if (isUtf16) cch * 2 else cch
                            val skipTail = rtRuns.toLong() * 4L + extLen.toLong()
                            if (p.toLong() + byteLen.toLong() > end.toLong()) break
                            val s = if (isUtf16) String(wb, p, byteLen, Charsets.UTF_16LE) else String(wb, p, byteLen, Charsets.ISO_8859_1)
                            sst.add(s)
                            val nextP = p.toLong() + byteLen.toLong() + skipTail
                            if (nextP > end.toLong() || nextP < p.toLong()) break
                            p = nextP.toInt()
                        }
                    }
                }
                0x00FD -> { // LABELSST
                    val sh = curSheet
                    if (sh != null && recLen >= 10) {
                        val row = bb.getShort(dataStart).toInt() and 0xFFFF
                        val col = bb.getShort(dataStart + 2).toInt() and 0xFFFF
                        val idx = bb.getInt(dataStart + 6)
                        if (row < 2000 && col < 100 && idx in sst.indices) {
                            sh.getOrPut(row) { HashMap() }[col] = sst[idx]
                        }
                    }
                }
                0x0204 -> { // LABEL
                    val sh = curSheet
                    if (sh != null && recLen >= 9) {
                        val row = bb.getShort(dataStart).toInt() and 0xFFFF
                        val col = bb.getShort(dataStart + 2).toInt() and 0xFFFF
                        val cch = bb.getShort(dataStart + 6).toInt() and 0xFFFF
                        val isUtf16 = (wb[dataStart + 8].toInt() and 0x01) != 0
                        val byteLen = if (isUtf16) cch * 2 else cch
                        if (row < 2000 && col < 100 && dataStart + 9 + byteLen <= dataStart + recLen) {
                            val s = if (isUtf16) String(wb, dataStart + 9, byteLen, Charsets.UTF_16LE) else String(wb, dataStart + 9, byteLen, Charsets.ISO_8859_1)
                            sh.getOrPut(row) { HashMap() }[col] = s
                        }
                    }
                }
                0x0203 -> { // NUMBER
                    val sh = curSheet
                    if (sh != null && recLen >= 14) {
                        val row = bb.getShort(dataStart).toInt() and 0xFFFF
                        val col = bb.getShort(dataStart + 2).toInt() and 0xFFFF
                        val v = bb.getDouble(dataStart + 6)
                        if (row < 2000 && col < 100 && v.isFinite()) {
                            val lv = v.toLong()
                            val str = if (v == lv.toDouble() && kotlin.math.abs(v) < 1e15) lv.toString() else String.format(java.util.Locale.US, "%.4f", v).trimEnd('0').trimEnd('.')
                            sh.getOrPut(row) { HashMap() }[col] = str
                        }
                    }
                }
                0x027E -> { // RK
                    val sh = curSheet
                    if (sh != null && recLen >= 10) {
                        val row = bb.getShort(dataStart).toInt() and 0xFFFF
                        val col = bb.getShort(dataStart + 2).toInt() and 0xFFFF
                        if (row < 2000 && col < 100) {
                            sh.getOrPut(row) { HashMap() }[col] = decodeRk(bb.getInt(dataStart + 6))
                        }
                    }
                }
                0x00BD -> { // MULRK
                    val sh = curSheet
                    if (sh != null && recLen >= 12) {
                        val row = bb.getShort(dataStart).toInt() and 0xFFFF
                        val firstCol = bb.getShort(dataStart + 2).toInt() and 0xFFFF
                        val count = (recLen - 6) / 6
                        if (row < 2000) {
                            val rowMap = sh.getOrPut(row) { HashMap() }
                            for (k in 0 until count) {
                                val col = firstCol + k
                                if (col < 100) rowMap[col] = decodeRk(bb.getInt(dataStart + 4 + k * 6 + 2))
                            }
                        }
                    }
                }
                0x0205 -> { // BOOLERR
                    val sh = curSheet
                    if (sh != null && recLen >= 8) {
                        val row = bb.getShort(dataStart).toInt() and 0xFFFF
                        val col = bb.getShort(dataStart + 2).toInt() and 0xFFFF
                        val valByte = wb[dataStart + 6].toInt() and 0xFF
                        val isErr = wb[dataStart + 7].toInt() != 0
                        if (row < 2000 && col < 100 && !isErr) {
                            sh.getOrPut(row) { HashMap() }[col] = if (valByte != 0) "TRUE" else "FALSE"
                        }
                    }
                }
                0x0006 -> { // FORMULA (cached numeric, boolean, or string result in following 0x0207 STRING record)
                    val sh = curSheet
                    pendingFormulaRow = -1
                    pendingFormulaCol = -1
                    if (sh != null && recLen >= 14) {
                        val row = bb.getShort(dataStart).toInt() and 0xFFFF
                        val col = bb.getShort(dataStart + 2).toInt() and 0xFFFF
                        if (row < 2000 && col < 100) {
                            val b12 = wb[dataStart + 12].toInt() and 0xFF
                            val b13 = wb[dataStart + 13].toInt() and 0xFF
                            if (b12 == 0xFF && b13 == 0xFF) {
                                when (wb[dataStart + 6].toInt() and 0xFF) {
                                    0 -> {
                                        pendingFormulaRow = row
                                        pendingFormulaCol = col
                                    }
                                    1 -> {
                                        val boolVal = (wb[dataStart + 8].toInt() and 0xFF) != 0
                                        sh.getOrPut(row) { HashMap() }[col] = if (boolVal) "TRUE" else "FALSE"
                                    }
                                }
                            } else {
                                val v = bb.getDouble(dataStart + 6)
                                if (v.isFinite()) {
                                    val lv = v.toLong()
                                    val str = if (v == lv.toDouble() && kotlin.math.abs(v) < 1e15) {
                                        lv.toString()
                                    } else {
                                        String.format(java.util.Locale.US, "%.4f", v).trimEnd('0').trimEnd('.')
                                    }
                                    sh.getOrPut(row) { HashMap() }[col] = str
                                }
                            }
                        }
                    }
                }
                0x0207 -> { // STRING (cached string value immediately following a 0x0006 FORMULA record)
                    val sh = curSheet
                    if (sh != null && pendingFormulaRow >= 0 && pendingFormulaCol >= 0 && recLen >= 3) {
                        val cch = bb.getShort(dataStart).toInt() and 0xFFFF
                        val isUtf16 = (wb[dataStart + 2].toInt() and 0x01) != 0
                        val byteLen = if (isUtf16) cch * 2 else cch
                        if (dataStart + 3 + byteLen <= dataStart + recLen) {
                            val s = if (isUtf16) String(wb, dataStart + 3, byteLen, Charsets.UTF_16LE) else String(wb, dataStart + 3, byteLen, cp1252Charset)
                            if (s.isNotEmpty()) sh.getOrPut(pendingFormulaRow) { HashMap() }[pendingFormulaCol] = s
                        }
                    }
                    pendingFormulaRow = -1
                    pendingFormulaCol = -1
                }
            }
            pos = dataStart + recLen
        }

        if (sheets.isEmpty()) return "<p>No readable cells found in this .xls workbook.</p>"
        val sb = StringBuilder(4096)
        for ((idx, rowsMap) in sheets.withIndex()) {
            val title = sheetNames.getOrNull(idx) ?: "Sheet ${idx + 1}"
            sb.append("<section class=\"sheet-section\"><div class=\"sheet-title\">")
                .append(htmlEscape(title)).append("</div>")
            if (rowsMap.isEmpty()) {
                sb.append("<p class=\"sheet-note\">Empty worksheet.</p></section>")
                continue
            }
            val maxCol = rowsMap.values.maxOfOrNull { it.keys.maxOrNull() ?: 0 }?.coerceAtMost(99) ?: 0
            sb.append("<div class=\"tbl-wrap\"><table class=\"xlsx-table\">")
            for (r in rowsMap.keys.sorted()) {
                val cols = rowsMap[r] ?: continue
                sb.append("<tr>")
                for (c in 0..maxCol) {
                    val txt = cols[c]
                    sb.append("<td>").append(if (txt.isNullOrEmpty()) "&nbsp;" else htmlEscape(txt)).append("</td>")
                }
                sb.append("</tr>")
            }
            sb.append("</table></div></section>")
        }
        return sb.toString()
    }

    private fun sanitizeHtmlDocumentFallback(rawHtml: String): String {
        val stripped = rawHtml
            .replace(htmlStripDangerous, "")
            .replace(htmlBrTag, "\n")
            .replace(htmlBlockEnd, "\n")
            .replace(htmlAnyTag, "")
            .replace("&nbsp;", " ")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
        val lines = stripped.replace('\r', '\n').split('\n').map { it.trim() }.filter { it.isNotEmpty() }
        return if (lines.isEmpty()) "<p>Empty document.</p>" else lines.joinToString("") { "<p>${htmlEscape(it)}</p>" }
    }

    internal fun readOleStreams(data: ByteArray, maxTotalExtractedBytes: Long = 64L * 1024L * 1024L): Map<String, ByteArray> {
        val result = HashMap<String, ByteArray>()
        if (data.size < 512) return result
        val bb = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        val majorVer = bb.getShort(26).toInt() and 0xFFFF
        val sectorShift = bb.getShort(30).toInt() and 0xFFFF
        val miniShift = bb.getShort(32).toInt() and 0xFFFF
        if (sectorShift !in 6..16) return result
        val sectorSize = 1 shl sectorShift
        val miniSectorSize = if (miniShift in 3..sectorShift) 1 shl miniShift else 64
        val firstDir = bb.getInt(48)
        val miniCutoff = bb.getInt(56).takeIf { it in 64..65536 } ?: 4096
        val firstMiniFat = bb.getInt(60)
        val firstDifat = bb.getInt(68)
        val numDifat = bb.getInt(72).coerceIn(0, 1024)
        val maxFatEntries = minOf((data.size / sectorSize) + 1024, 262_144)
        val seenFatSectors = HashSet<Int>()
        val fat = ArrayList<Int>()
        fun appendFatSector(sec: Int) {
            if (fat.size >= maxFatEntries || !seenFatSectors.add(sec)) return
            val off = (sec.toLong() + 1L) * sectorSize
            if (off < 0 || off + sectorSize > data.size) return
            val offInt = off.toInt()
            val count = minOf(sectorSize / 4, maxFatEntries - fat.size)
            for (j in 0 until count) fat.add(bb.getInt(offInt + j * 4))
        }
        for (i in 0 until 109) {
            val sec = bb.getInt(76 + i * 4)
            if (sec < 0) break
            appendFatSector(sec)
        }
        var difatSec = firstDifat
        var difatRead = 0
        val seenDifat = HashSet<Int>()
        while (difatSec >= 0 && difatRead < numDifat && seenDifat.add(difatSec)) {
            val off = (difatSec.toLong() + 1L) * sectorSize
            if (off < 0 || off + sectorSize > data.size) break
            val offInt = off.toInt()
            val entriesPerDifat = (sectorSize / 4) - 1
            for (j in 0 until entriesPerDifat) {
                val sec = bb.getInt(offInt + j * 4)
                if (sec >= 0) appendFatSector(sec)
            }
            difatSec = bb.getInt(offInt + entriesPerDifat * 4)
            difatRead++
        }
        fun readChain(startSec: Int, maxLen: Int = Int.MAX_VALUE): ByteArray {
            val out = ByteArrayOutputStream()
            var cur = startSec
            val seen = HashSet<Int>()
            while (cur in 0 until fat.size && seen.add(cur) && out.size() < maxLen) {
                val off = (cur.toLong() + 1L) * sectorSize
                if (off < 0 || off + sectorSize > data.size) break
                val copy = minOf(sectorSize, maxLen - out.size())
                out.write(data, off.toInt(), copy)
                cur = fat[cur]
            }
            return out.toByteArray()
        }
        val dir = readChain(firstDir, data.size)
        val db = ByteBuffer.wrap(dir).order(ByteOrder.LITTLE_ENDIAN)

        // Read MiniFAT + Root Entry mini-stream container for small (<4 KB) streams like 0Table/1Table.
        val miniFat = ArrayList<Int>()
        if (firstMiniFat >= 0) {
            val mfBytes = readChain(firstMiniFat, data.size)
            val mfb = ByteBuffer.wrap(mfBytes).order(ByteOrder.LITTLE_ENDIAN)
            for (i in 0 until mfBytes.size / 4) miniFat.add(mfb.getInt(i * 4))
        }
        var miniContainer = ByteArray(0)
        if (dir.size >= 128 && dir[66].toInt() == 5) {
            val rootStart = db.getInt(116)
            val rootSize = db.getInt(120)
            if (rootStart >= 0 && rootSize > 0) {
                miniContainer = readChain(rootStart, minOf(rootSize, data.size))
            }
        }
        fun readMiniChain(startSec: Int, maxLen: Int): ByteArray {
            val out = ByteArrayOutputStream(maxLen.coerceIn(64, 4096))
            var cur = startSec
            val seen = HashSet<Int>()
            while (cur in 0 until miniFat.size && seen.add(cur) && out.size() < maxLen) {
                val off = cur.toLong() * miniSectorSize
                if (off < 0 || off + miniSectorSize > miniContainer.size) break
                val copy = minOf(miniSectorSize, maxLen - out.size())
                out.write(miniContainer, off.toInt(), copy)
                cur = miniFat[cur]
            }
            return out.toByteArray()
        }

        var off = 0
        var totalExtractedBytes = 0L
        while (off + 128 <= dir.size && totalExtractedBytes < maxTotalExtractedBytes) {
            if (dir[off + 66].toInt() == 2) {
                val nLen = db.getShort(off + 64).toInt() and 0xFFFF
                if (nLen in 2..64) {
                    val name = String(dir, off, (nLen - 2) and 1.inv(), Charsets.UTF_16LE)
                    val startSec = db.getInt(off + 116)
                    val rawSz = if (majorVer >= 4) {
                        db.getLong(off + 120).coerceAtLeast(0L)
                    } else {
                        db.getInt(off + 120).toLong() and 0xFFFFFFFFL
                    }
                    val remainingBudget = (maxTotalExtractedBytes - totalExtractedBytes).coerceAtMost(Int.MAX_VALUE.toLong())
                    val safeSz = minOf(rawSz, data.size.toLong(), remainingBudget).toInt()
                    if (safeSz > 0 && startSec >= 0) {
                        val extracted = if (safeSz >= miniCutoff) {
                            readChain(startSec, safeSz)
                        } else if (miniContainer.isNotEmpty() && miniFat.isNotEmpty()) {
                            readMiniChain(startSec, safeSz)
                        } else {
                            readChain(startSec, safeSz)
                        }
                        totalExtractedBytes += extracted.size.toLong()
                        result[name] = extracted
                    }
                }
            }
            off += 128
        }
        return result
    }

    private val SKIP_RTF_WORDS = setOf(
        "fonttbl", "colortbl", "stylesheet", "info", "pict", "object",
        "header", "footer", "headerl", "headerr", "headerf", "footerl", "footerr", "footerf", "fldinst",
    )
}
