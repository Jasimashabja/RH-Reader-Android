package com.rhreader.app.converter

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import com.rhreader.app.ReadingMode
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.URLDecoder
import java.util.Base64
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import kotlin.math.abs
import kotlin.math.roundToLong

data class MediaAsset(
    val mimeType: String,
    val bytes: ByteArray,
)

data class CompiledHtml(
    val title: String,
    val css: String,
    val bodyHtml: String,
    val isSlideDeck: Boolean = false,
    val slides: List<String> = emptyList(),
    val mediaAssets: Map<String, MediaAsset> = emptyMap(),
) {
    fun render(darkMode: Boolean, singlePageMode: Boolean = false): String =
        render(if (darkMode) ReadingMode.DARK else ReadingMode.WHITE, singlePageMode)

    /**
     * Renders a self-contained HTML string (inlining any [mediaAssets] as data URIs when [inlineMedia] is true).
     * Runtime WebView callers should use [renderForWebView] or [renderSingleSlideForWebView] to serve binary
     * assets via offline `shouldInterceptRequest` with zero Base64 duplication overhead.
     */
    fun render(
        readingMode: ReadingMode,
        singlePageMode: Boolean = false,
        inlineMedia: Boolean = true,
    ): String {
        val body = if (inlineMedia && mediaAssets.isNotEmpty()) {
            OoxmlHelper.inlineAssetUrls(bodyHtml, mediaAssets)
        } else {
            bodyHtml
        }
        return OoxmlHelper.wrapHtmlDocument(
            title = title,
            css = css,
            bodyHtml = body,
            readingMode = readingMode,
            isSlideDeck = isSlideDeck,
            singlePageMode = singlePageMode,
        )
    }

    /** Fast WebView render keeping lightweight `https://rh.local/m/<id>` URLs (100x-500x smaller HTML). */
    fun renderForWebView(readingMode: ReadingMode, singlePageMode: Boolean = false): String =
        render(readingMode = readingMode, singlePageMode = singlePageMode, inlineMedia = false)

    /** Ultra-fast (~1-3 KB) single-slide focus render with eager image decode for zero-pop preloaded slides. */
    fun renderSingleSlideForWebView(slideIndex: Int, readingMode: ReadingMode): String {
        if (slides.isEmpty()) return renderForWebView(readingMode, singlePageMode = true)
        val safeIdx = slideIndex.coerceIn(0, slides.lastIndex)
        val eagerSlideBody = slides[safeIdx].replace("loading=\"lazy\"", "loading=\"eager\" decoding=\"sync\"")
        return OoxmlHelper.wrapHtmlDocument(
            title = title,
            css = css,
            bodyHtml = eagerSlideBody,
            readingMode = readingMode,
            isSlideDeck = true,
            singlePageMode = true,
        )
    }
}

internal data class OoxmlRel(val target: String, val type: String)

internal class OoxmlMediaStore {
    private val pathToUrl = HashMap<String, String>()
    private val idToAsset = HashMap<String, MediaAsset>()
    private var totalRawBytes = 0L
    private var nextId = 0

    fun getUrl(zipPath: String): String? = pathToUrl[zipPath]

    fun putAsset(zipPath: String, mime: String, bytes: ByteArray): String? {
        pathToUrl[zipPath]?.let { return it }
        if (totalRawBytes + bytes.size.toLong() > MAX_TOTAL_RAW_MEDIA_BYTES) return null
        val id = (nextId++).toString()
        val url = "${OoxmlHelper.ASSET_URL_PREFIX}$id"
        pathToUrl[zipPath] = url
        idToAsset[id] = MediaAsset(mime, bytes)
        totalRawBytes += bytes.size.toLong()
        return url
    }

    fun snapshotAssets(): Map<String, MediaAsset> = idToAsset

    private companion object {
        const val MAX_TOTAL_RAW_MEDIA_BYTES = 24L * 1024L * 1024L
    }
}

internal object OoxmlHelper {
    const val ASSET_URL_PREFIX = "https://rh.local/m/"
    internal const val SLIDE_DECK_CSS = "* { box-sizing: border-box; } html, body { margin: 0; padding: 10px 10px 64px 10px; background: #e2e8f0; font-family: -apple-system, Roboto, \"Segoe UI\", sans-serif; -webkit-text-size-adjust: none; text-size-adjust: none; } .slide-wrap { margin-bottom: 14px; } .slide-num { display: inline-block; font-size: 11px; color: #475569; background: rgba(15,23,42,0.06); padding: 2px 8px; border-radius: 10px; margin: 0 0 6px 2px; font-weight: 600; } .slide { position: relative; width: 100%; container-type: inline-size; background: #ffffff; border-radius: 8px; box-shadow: 0 2px 8px rgba(0,0,0,0.10); overflow: hidden; } .slide-inner { position: absolute; top: 0; right: 0; bottom: 0; left: 0; } .sp { position: absolute; display: flex; flex-direction: column; overflow: visible; } .sp-content { width: 100%; } .sp-ctr > .sp-content { margin-top: auto; margin-bottom: auto; } .sp-bot > .sp-content { margin-top: auto; } .sp-p { margin: 0; line-height: 1.15; letter-spacing: -0.012em; white-space: pre-wrap; overflow-wrap: break-word; word-break: normal; } .sp-bu { display: inline-block; text-indent: 0; } .sp-blank { min-height: 0.7em; line-height: 0.7; } .sp-sup { vertical-align: super; line-height: 0; } .sp-sub { vertical-align: sub; line-height: 0; } .pic-wrap { position: absolute; overflow: hidden; } .cxn-svg { position: absolute; overflow: visible; pointer-events: none; } .ppt-table { width: 100%; height: 100%; border-collapse: collapse; table-layout: fixed; } .ppt-table td { border: 1px solid #cbd5e1; padding: 0.35vw 0.55vw; padding: 0.35cqw 0.55cqw; vertical-align: middle; overflow-wrap: break-word; } .ppt-table td.tc-dark, .ppt-table td.tc-dark .sp-p, .ppt-table td.tc-dark .t-dark, .ppt-table td.tc-dark span:not(.c-accent) { color: #f8fafc !important; }"
    private const val REL_NS = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
    private const val MAX_IMAGE_DIM = 1024
    private const val DOWNSAMPLE_THRESHOLD_BYTES = 120_000
    private const val MAX_MEDIA_ENTRY_BYTES = 16 * 1024 * 1024
    private val ASSET_TOKEN_REGEX = Regex("https://rh\\.local/m/([0-9]+)")
    private val DOWNSAMPLE_EXTS = setOf("png", "jpg", "webp", "bmp")
    private val UNSUPPORTED_MEDIA_EXTS = setOf("wmf", "emf", "svm", "bin", "mp4", "mov", "avi", "wav", "mp3", "m4a")

    private val xmlFactory: XmlPullParserFactory? by lazy {
        runCatching {
            XmlPullParserFactory.newInstance().apply { isNamespaceAware = true }
        }.getOrNull()
    }

    fun newParser(stream: InputStream): XmlPullParser {
        val parser = xmlFactory?.newPullParser()
            ?: (Class.forName("org.kxml2.io.KXmlParser").getDeclaredConstructor().newInstance() as XmlPullParser).apply {
                setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
            }
        parser.setInput(BufferedInputStream(stream, 16 * 1024), "UTF-8")
        return parser
    }

    /** Builds a one-time O(1) lowercase entry index for fast OOXML archive lookups. */
    private fun normalizeZipEntryKey(name: String): String =
        name.replace('\\', '/').trimStart('/').lowercase(Locale.ROOT)

    fun buildZipIndex(zip: ZipFile): Map<String, ZipEntry> {
        val map = HashMap<String, ZipEntry>(zip.size().coerceIn(16, 4096))
        val entries = zip.entries()
        while (entries.hasMoreElements()) {
            val e = entries.nextElement()
            map.putIfAbsent(normalizeZipEntryKey(e.name), e)
        }
        return map
    }

    /**
     * Resolves a ZIP entry with exact match first, then normalized/percent-decoded match,
     * then O(1) case- and slash-insensitive index lookup (handles Windows backslash ZIP paths).
     */
    fun findZipEntry(
        zip: ZipFile,
        path: String,
        zipIndex: Map<String, ZipEntry>? = null,
    ): ZipEntry? {
        val clean = path.replace('\\', '/').trimStart('/')
        zip.getEntry(clean)?.let { return it }
        val decoded = if ('%' in clean) {
            runCatching { URLDecoder.decode(clean, "UTF-8") }.getOrNull()
        } else {
            null
        }
        if (decoded != null && decoded != clean) {
            zip.getEntry(decoded)?.let { return it }
        }
        val targetLower = normalizeZipEntryKey(decoded ?: clean)
        if (zipIndex != null) {
            return zipIndex[targetLower]
        }
        val entries = zip.entries()
        while (entries.hasMoreElements()) {
            val e = entries.nextElement()
            if (normalizeZipEntryKey(e.name) == targetLower) return e
        }
        return null
    }

    fun loadRels(
        zip: ZipFile,
        relsPath: String,
        zipIndex: Map<String, ZipEntry>? = null,
    ): Map<String, OoxmlRel> {
        val entry = findZipEntry(zip, relsPath, zipIndex) ?: return emptyMap()
        val map = HashMap<String, OoxmlRel>()
        zip.getInputStream(entry).use { stream ->
            val parser = newParser(stream)
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                if (event == XmlPullParser.START_TAG && parser.name == "Relationship") {
                    val id = parser.getAttributeValue(null, "Id")
                    val target = parser.getAttributeValue(null, "Target")
                    val type = parser.getAttributeValue(null, "Type") ?: ""
                    if (!id.isNullOrEmpty() && !target.isNullOrEmpty()) {
                        map[id] = OoxmlRel(target, type)
                    }
                }
                event = parser.next()
            }
        }
        return map
    }

    fun loadPartRels(
        zip: ZipFile,
        partPath: String,
        zipIndex: Map<String, ZipEntry>? = null,
    ): Map<String, OoxmlRel> {
        val slash = partPath.lastIndexOf('/')
        val dir = if (slash > 0) partPath.substring(0, slash) else ""
        val file = if (slash >= 0) partPath.substring(slash + 1) else partPath
        val relsPath = if (dir.isEmpty()) "_rels/$file.rels" else "$dir/_rels/$file.rels"
        return loadRels(zip, relsPath, zipIndex)
    }

    fun resolveZipPath(basePart: String, target: String): String {
        val normTarget = target.replace('\\', '/')
        val stack = ArrayDeque<String>()
        if (!normTarget.startsWith("/")) {
            val slash = basePart.lastIndexOf('/')
            val dir = if (slash > 0) basePart.substring(0, slash) else ""
            for (seg in dir.split('/')) {
                if (seg.isNotEmpty()) stack.addLast(seg)
            }
        }
        for (seg in normTarget.split('/')) {
            when (seg) {
                "", "." -> Unit
                ".." -> if (stack.isNotEmpty()) stack.removeAt(stack.lastIndex)
                else -> stack.addLast(seg)
            }
        }
        return stack.joinToString("/")
    }

    /**
     * Reads an OOXML relationship attribute (`r:id`, `r:embed`, etc.), prioritizing the
     * official relationships namespace so `<p:sldId id="256" r:id="rId2"/>` never picks `id="256"`.
     */
    fun relIdAttr(parser: XmlPullParser, localName: String = "id"): String? {
        parser.getAttributeValue(REL_NS, localName)?.let { if (it.isNotEmpty()) return it }
        var fallback: String? = null
        for (i in 0 until parser.attributeCount) {
            if (parser.getAttributeName(i) == localName) {
                val ns = parser.getAttributeNamespace(i) ?: ""
                val v = parser.getAttributeValue(i)
                if (ns.contains("relationships", ignoreCase = true)) return v
                if (fallback == null || v.startsWith("rId", ignoreCase = true)) {
                    fallback = v
                }
            }
        }
        return fallback
    }

    /**
     * Registers a binary image into [mediaStore] and returns a tiny `https://rh.local/m/<id>` URL
     * (zero Base64 duplication across repeated Slide Master/Layout backgrounds!).
     */
    /** Sniffs PNG, JPEG, GIF, WebP, BMP, or SVG from raw bytes (handles extensionless Google Slides / ODF images). */
    internal fun sniffImageFormat(bytes: ByteArray): Pair<String, String>? {
        if (bytes.size < 4) return null
        if (bytes.size >= 8 &&
            bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte() &&
            bytes[2] == 0x4E.toByte() && bytes[3] == 0x47.toByte()
        ) return "image/png" to "png"
        if (bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() && bytes[2] == 0xFF.toByte()) {
            return "image/jpeg" to "jpg"
        }
        if (bytes.size >= 6 &&
            bytes[0] == 'G'.code.toByte() && bytes[1] == 'I'.code.toByte() && bytes[2] == 'F'.code.toByte()
        ) return "image/gif" to "gif"
        if (bytes.size >= 12 &&
            bytes[0] == 'R'.code.toByte() && bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'F'.code.toByte() && bytes[3] == 'F'.code.toByte() &&
            bytes[8] == 'W'.code.toByte() && bytes[9] == 'E'.code.toByte() &&
            bytes[10] == 'B'.code.toByte() && bytes[11] == 'P'.code.toByte()
        ) return "image/webp" to "webp"
        if (bytes[0] == 'B'.code.toByte() && bytes[1] == 'M'.code.toByte()) {
            return "image/bmp" to "bmp"
        }
        val head = String(bytes, 0, minOf(bytes.size, 256), Charsets.UTF_8).trimStart()
        if (head.startsWith("<svg", ignoreCase = true) ||
            (head.startsWith("<?xml", ignoreCase = true) && head.contains("<svg", ignoreCase = true))
        ) {
            return "image/svg+xml" to "svg"
        }
        return null
    }

    fun registerInlineMediaBytes(
        cacheKey: String,
        rawBytes: ByteArray,
        mediaStore: OoxmlMediaStore,
    ): String? {
        mediaStore.getUrl(cacheKey)?.let { return it }
        if (rawBytes.isEmpty() || rawBytes.size > MAX_MEDIA_ENTRY_BYTES) return null
        val (detectedMime, detectedExt) = sniffImageFormat(rawBytes) ?: return null
        var bytes = rawBytes
        var mime = detectedMime
        if (bytes.size > DOWNSAMPLE_THRESHOLD_BYTES && detectedExt in DOWNSAMPLE_EXTS) {
            downsampleImageIfNeeded(bytes, detectedExt)?.let { (resized, newMime) ->
                bytes = resized
                mime = newMime
            }
        }
        return mediaStore.putAsset(cacheKey, mime, bytes)
    }

    fun getMediaAssetUrl(
        zip: ZipFile,
        zipPath: String,
        mediaStore: OoxmlMediaStore,
        zipIndex: Map<String, ZipEntry>? = null,
    ): String? {
        mediaStore.getUrl(zipPath)?.let { return it }
        val entry = findZipEntry(zip, zipPath, zipIndex) ?: return null
        if (entry.size > MAX_MEDIA_ENTRY_BYTES) return null
        val rawExt = entry.name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        // Reject known non-renderable vector binaries early before reading huge payloads
        if (rawExt in UNSUPPORTED_MEDIA_EXTS) return null
        var bytes = readEntryBounded(zip, entry, MAX_MEDIA_ENTRY_BYTES) ?: return null
        val extMime = when (rawExt) {
            "png" -> "image/png" to "png"
            "jpg", "jpeg", "jfif" -> "image/jpeg" to "jpg"
            "gif" -> "image/gif" to "gif"
            "webp" -> "image/webp" to "webp"
            "svg" -> "image/svg+xml" to "svg"
            "bmp" -> "image/bmp" to "bmp"
            else -> null
        }
        val (resolvedMime, resolvedExt) = extMime ?: sniffImageFormat(bytes) ?: return null
        var mime = resolvedMime
        if (bytes.size > DOWNSAMPLE_THRESHOLD_BYTES && resolvedExt in DOWNSAMPLE_EXTS) {
            downsampleImageIfNeeded(bytes, resolvedExt)?.let { (resized, newMime) ->
                bytes = resized
                mime = newMime
            }
        }
        return mediaStore.putAsset(zipPath, mime, bytes)
    }

    internal fun inlineAssetUrls(html: String, assets: Map<String, MediaAsset>): String {
        if (assets.isEmpty() || ASSET_URL_PREFIX !in html) return html
        val encodedCache = HashMap<String, String>(assets.size)
        return ASSET_TOKEN_REGEX.replace(html) { m ->
            val id = m.groupValues[1]
            encodedCache[id] ?: run {
                val asset = assets[id] ?: return@replace m.value
                val dataUri = "data:${asset.mimeType};base64,${Base64.getEncoder().encodeToString(asset.bytes)}"
                encodedCache[id] = dataUri
                dataUri
            }
        }
    }

    private fun readEntryBounded(
        zip: ZipFile,
        entry: ZipEntry,
        maxBytes: Int,
    ): ByteArray? =
        zip.getInputStream(entry).use { input ->
            val out = ByteArrayOutputStream(entry.size.coerceIn(1024L, 256_000L).toInt())
            val buf = ByteArray(16 * 1024)
            var total = 0
            while (true) {
                val read = input.read(buf)
                if (read < 0) break
                if (read == 0) continue
                total += read
                if (total > maxBytes) return null
                out.write(buf, 0, read)
            }
            out.toByteArray()
        }

    private fun downsampleImageIfNeeded(raw: ByteArray, ext: String): Pair<ByteArray, String>? =
        runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(raw, 0, raw.size, bounds)
            val maxSide = maxOf(bounds.outWidth, bounds.outHeight)
            if (maxSide <= 0) return@runCatching null
            if (maxSide <= MAX_IMAGE_DIM && ext != "bmp") return@runCatching null

            var sample = 1
            while (maxSide / sample > MAX_IMAGE_DIM) sample *= 2
            val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
            val bmp = BitmapFactory.decodeByteArray(raw, 0, raw.size, decodeOpts) ?: return@runCatching null
            try {
                val out = ByteArrayOutputStream((raw.size / 3).coerceAtLeast(1024))
                val hasAlpha = (ext == "png" || ext == "webp") && bmp.hasAlpha()
                if (hasAlpha) {
                    val fmt = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        Bitmap.CompressFormat.WEBP_LOSSY
                    } else {
                        @Suppress("DEPRECATION")
                        Bitmap.CompressFormat.WEBP
                    }
                    bmp.compress(fmt, 82, out)
                    out.toByteArray() to "image/webp"
                } else {
                    bmp.compress(Bitmap.CompressFormat.JPEG, 80, out)
                    out.toByteArray() to "image/jpeg"
                }
            } finally {
                bmp.recycle()
            }
        }.getOrNull()

    fun sanitizeHref(raw: String?): String? {
        val trimmed = raw?.trim() ?: return null
        if (trimmed.isEmpty()) return null
        val lower = trimmed.lowercase(Locale.ROOT)
        return when {
            lower.startsWith("https://") || lower.startsWith("http://") || lower.startsWith("mailto:") -> trimmed
            else -> null
        }
    }

    fun normalizeHex(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val h = raw.trim().trimStart('#')
        if (h.length != 6 || h.equals("auto", ignoreCase = true)) return null
        for (c in h) {
            val ok = (c in '0'..'9') || (c in 'a'..'f') || (c in 'A'..'F')
            if (!ok) return null
        }
        return h
    }

    fun isDarkHexColor(hex6: String?): Boolean {
        if (hex6 == null || hex6.length != 6) return false
        val r = hex6.substring(0, 2).toIntOrNull(16) ?: return false
        val g = hex6.substring(2, 4).toIntOrNull(16) ?: return false
        val b = hex6.substring(4, 6).toIntOrNull(16) ?: return false
        val luma = (0.299 * r + 0.587 * g + 0.114 * b)
        return luma < 115.0
    }

    /** True for saturated accent colors (red/blue/green/etc.) whose dark-mode hue should be preserved. */
    fun isSaturatedAccentHex(hex6: String?): Boolean {
        if (hex6 == null || hex6.length != 6) return false
        val r = hex6.substring(0, 2).toIntOrNull(16) ?: return false
        val g = hex6.substring(2, 4).toIntOrNull(16) ?: return false
        val b = hex6.substring(4, 6).toIntOrNull(16) ?: return false
        val mx = maxOf(r, maxOf(g, b))
        val mn = minOf(r, minOf(g, b))
        val luma = 0.299 * r + 0.587 * g + 0.114 * b
        return (mx - mn) >= 50 && luma >= 45.0
    }

    /**
     * Lifts dark saturated Office accent colors (e.g. #1D4ED8, #B91C1C, #15803D) to crisp
     * WCAG-readable luminous tints of the exact same hue for dark obsidian surfaces.
     */
    fun brightenAccentForDark(hex6: String): String {
        if (hex6.length != 6) return "E2E8F0"
        val r = hex6.substring(0, 2).toIntOrNull(16) ?: return "E2E8F0"
        val g = hex6.substring(2, 4).toIntOrNull(16) ?: return "E2E8F0"
        val b = hex6.substring(4, 6).toIntOrNull(16) ?: return "E2E8F0"
        val luma = 0.299 * r + 0.587 * g + 0.114 * b
        if (luma >= 145.0) return hex6.uppercase(Locale.ROOT)
        val mx = maxOf(r, maxOf(g, b)).coerceAtLeast(1)
        val scale = 255.0 / mx.toDouble()
        var nr = r + ((r * scale).coerceAtMost(255.0) - r) * 0.55
        var ng = g + ((g * scale).coerceAtMost(255.0) - g) * 0.55
        var nb = b + ((b * scale).coerceAtMost(255.0) - b) * 0.55
        val nluma = 0.299 * nr + 0.587 * ng + 0.114 * nb
        if (nluma < 158.0) {
            val lift = ((158.0 - nluma) / (250.0 - nluma).coerceAtLeast(1.0)).coerceIn(0.0, 0.75)
            nr += (250.0 - nr) * lift
            ng += (250.0 - ng) * lift
            nb += (250.0 - nb) * lift
        }
        val ir = nr.roundToLong().toInt().coerceIn(0, 255)
        val ig = ng.roundToLong().toInt().coerceIn(0, 255)
        val ib = nb.roundToLong().toInt().coerceIn(0, 255)
        return String.format(Locale.US, "%02X%02X%02X", ir, ig, ib)
    }

    fun mapAlignment(valStr: String?): String? = when (valStr) {
        "center", "ctr" -> "center"
        "right", "end", "r" -> "right"
        "both", "distribute", "just" -> "justify"
        "left", "start", "l" -> "left"
        else -> null
    }

    fun htmlEscape(text: String): String {
        val len = text.length
        if (len == 0) return ""
        var firstSpecial = -1
        for (i in 0 until len) {
            when (text[i]) {
                '&', '<', '>', '"', '\'' -> {
                    firstSpecial = i
                    break
                }
            }
        }
        if (firstSpecial < 0) return text
        val sb = StringBuilder(len + 16)
        if (firstSpecial > 0) sb.append(text, 0, firstSpecial)
        for (i in firstSpecial until len) {
            when (val ch = text[i]) {
                '&' -> sb.append("&amp;")
                '<' -> sb.append("&lt;")
                '>' -> sb.append("&gt;")
                '"' -> sb.append("&quot;")
                '\'' -> sb.append("&#39;")
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    fun attrAnyNs(parser: XmlPullParser, localName: String): String? {
        for (i in 0 until parser.attributeCount) {
            if (parser.getAttributeName(i) == localName) {
                return parser.getAttributeValue(i)
            }
        }
        return null
    }

    fun skipElement(parser: XmlPullParser) {
        val startDepth = parser.depth
        while (true) {
            val ev = parser.next()
            if (ev == XmlPullParser.END_DOCUMENT || (ev == XmlPullParser.END_TAG && parser.depth == startDepth)) {
                return
            }
        }
    }

    /** Safely reads text content of the current element without throwing if malformed nested XML appears. */
    fun safeNextText(parser: XmlPullParser): String {
        val depth = parser.depth
        val sb = StringBuilder()
        while (true) {
            val ev = parser.next()
            if (ev == XmlPullParser.END_DOCUMENT || (ev == XmlPullParser.END_TAG && parser.depth == depth)) {
                break
            }
            if (ev == XmlPullParser.TEXT) {
                sb.append(parser.text ?: "")
            }
        }
        return sb.toString()
    }

    /** Formats a Double cleanly without NaN/Infinity/locale comma issues or intermediate padStart/trimEnd allocations. */
    fun fmt(v: Double): String {
        if (!v.isFinite()) return "0"
        val clamped = v.coerceIn(-1_000_000.0, 1_000_000.0)
        val rounded = (clamped * 1000.0).roundToLong()
        if (rounded == 0L) return "0"
        val neg = rounded < 0L
        val absR = abs(rounded)
        val whole = absR / 1000L
        val frac = (absR % 1000L).toInt()
        if (frac == 0) return if (neg) "-$whole" else whole.toString()
        val d0 = frac / 100
        val d1 = (frac / 10) % 10
        val d2 = frac % 10
        val sb = StringBuilder(14)
        if (neg) sb.append('-')
        sb.append(whole).append('.').append(('0'.code + d0).toChar())
        if (d2 != 0) {
            sb.append(('0'.code + d1).toChar()).append(('0'.code + d2).toChar())
        } else if (d1 != 0) {
            sb.append(('0'.code + d1).toChar())
        }
        return sb.toString()
    }

    fun mimeTypeForExtension(extension: String): String =
        when (extension.lowercase(Locale.ROOT)) {
            "pdf" -> "application/pdf"
            "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
            "pptx" -> "application/vnd.openxmlformats-officedocument.presentationml.presentation"
            "ppsx" -> "application/vnd.openxmlformats-officedocument.presentationml.slideshow"
            "ppsm" -> "application/vnd.ms-powerpoint.slideshow.macroenabled.12"
            "potx" -> "application/vnd.openxmlformats-officedocument.presentationml.template"
            "pptm" -> "application/vnd.ms-powerpoint.presentation.macroenabled.12"
            "odp" -> "application/vnd.oasis.opendocument.presentation"
            "otp" -> "application/vnd.oasis.opendocument.presentation-template"
            "xlsx", "xlsm" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
            "doc" -> "application/msword"
            "ppt", "pps" -> "application/vnd.ms-powerpoint"
            "xls" -> "application/vnd.ms-excel"
            "md", "markdown" -> "text/markdown"
            "csv" -> "text/csv"
            "rtf" -> "application/rtf"
            else -> "text/plain"
        }

    fun wrapHtmlDocument(
        title: String,
        css: String,
        bodyHtml: String,
        darkMode: Boolean,
        isSlideDeck: Boolean = false,
        singlePageMode: Boolean = false,
    ): String = wrapHtmlDocument(
        title = title,
        css = css,
        bodyHtml = bodyHtml,
        readingMode = if (darkMode) ReadingMode.DARK else ReadingMode.WHITE,
        isSlideDeck = isSlideDeck,
        singlePageMode = singlePageMode,
    )

    fun wrapHtmlDocument(
        title: String,
        css: String,
        bodyHtml: String,
        readingMode: ReadingMode,
        isSlideDeck: Boolean = false,
        singlePageMode: Boolean = false,
    ): String {
        val deckGestureCss = if (isSlideDeck) {
            "html, body { touch-action: manipulation; } "
        } else {
            ""
        }
        val themeCss = when {
            readingMode == ReadingMode.WHITE -> if (isSlideDeck) {
                ":root { color-scheme: light; } html, body { background: #ecedf0 !important; } html, body, .slide, .sp, .sp-p { -webkit-text-size-adjust: none !important; text-size-adjust: none !important; }"
            } else {
                ":root { color-scheme: light; }"
            }
            readingMode == ReadingMode.PAPER && isSlideDeck -> ":root { color-scheme: light; } html, body, .slide, .sp, .sp-p { -webkit-text-size-adjust: none !important; text-size-adjust: none !important; } html, body { background-color: #ebe2d4 !important; color: #26211d !important; } .slide-num { color: #7d7165 !important; background: transparent !important; } .slide.slide-light { background: #f4ede0 !important; box-shadow: none !important; border-radius: 4px !important; } .slide.slide-light .sp-light-fill { background: #efe5d9 !important; } .slide.slide-light .sp:not(.sp-accent-fill) .sp-p.t-dark, .slide.slide-light .sp:not(.sp-accent-fill) .t-dark, .slide.slide-light .ppt-table td:not(.tc-dark) .t-dark { color: #26211d !important; } .slide.slide-light .ppt-table td { border-color: #e2d7c7 !important; } .slide.slide-light .ppt-table tr:first-child td:not(.tc-dark):not(.tc-accent), .slide.slide-light .ppt-table td.tc-light { background: #efe5d9 !important; } .slide.slide-light .ppt-table td.tc-dark, .slide.slide-light .ppt-table td.tc-dark .sp-p, .slide.slide-light .ppt-table td.tc-dark span:not(.c-accent) { color: #f8fafc !important; } .slide.slide-dark { box-shadow: none !important; } .slide.legacy-slide { background: #f4ede0 !important; border: none !important; color: #26211d !important; box-shadow: none !important; } .slide.legacy-slide h1, .slide.legacy-slide h2, .slide.legacy-slide p { color: #26211d !important; }"
            readingMode == ReadingMode.PAPER -> ":root { color-scheme: light; } html, body { background-color: #f4ede0 !important; background-image: url(\"data:image/svg+xml,%3Csvg xmlns='http://www.w3.org/2000/svg' width='180' height='180'%3E%3Cfilter id='n'%3E%3CfeTurbulence type='fractalNoise' baseFrequency='0.78 0.58' numOctaves='3' stitchTiles='stitch'/%3E%3CfeColorMatrix type='saturate' values='0.18'/%3E%3C/filter%3E%3Crect width='180' height='180' filter='url(%23n)' opacity='0.068'/%3E%3C/svg%3E\") !important; color: #26211d !important; font-family: Georgia, \"Noto Serif\", \"Droid Serif\", serif !important; line-height: 1.65 !important; padding: 16px 16px 64px 16px !important; } p, li, div, td:not(.tc-dark) { color: #26211d !important; } td.tc-dark, th.tc-dark, td.tc-dark p, th.tc-dark p, td.tc-dark span:not(.c-accent), th.tc-dark span:not(.c-accent) { color: #f8fafc !important; } span:not(.c-accent):not(.ck):not(.cs):not(.cn):not(.cc) { color: #26211d !important; } .ck { color: #495e7a !important; font-weight: 600; } .cs { color: #964b3b !important; } .cn { color: #8b672f !important; } .cc { color: #7e7469 !important; font-style: italic; } h1, h2, h3, h4, h5, h6, h1 span:not(.c-accent), h2 span:not(.c-accent), h3 span:not(.c-accent), h4 span:not(.c-accent), p.doc-title, p.doc-title span:not(.c-accent) { color: #211c18 !important; border-color: #e5dcd0 !important; font-weight: 700 !important; } p.doc-subtitle, blockquote { color: #5c5247 !important; } pre, code { font-family: ui-monospace, \"Roboto Mono\", monospace !important; background: #efe5d9 !important; border: none !important; box-shadow: none !important; color: #26211d !important; border-radius: 6px !important; } pre { padding: 12px 14px !important; } code { padding: 2px 5px !important; } blockquote, p.doc-quote { background: #efe5d9 !important; border: none !important; border-left: 2px solid #c9ba9f !important; color: #4a4138 !important; } th { background: #efe5d9 !important; border-color: #e2d7c7 !important; color: #26211d !important; } td { border-color: #e2d7c7 !important; } a, a span { color: #4a5e78 !important; } img { filter: saturate(0.90) contrast(0.97) brightness(0.97) !important; } .sheet-tabs { background: rgba(244,237,224,0.95) !important; } .sheet-tab { background: #efe5d9 !important; border-color: #e2d7c7 !important; color: #26211d !important; } table.xlsx-table tr:nth-child(even) td { background: rgba(38,33,29,0.025); } .sheet-title { color: #211c18 !important; } .sheet-note { color: #7d7165 !important; } table.xlsx-table tr:first-child td { background: #efe5d9 !important; } .page-break, hr { border-color: #e5dcd0 !important; }"
            isSlideDeck -> ":root { color-scheme: dark; } html, body, .slide, .sp, .sp-p { -webkit-text-size-adjust: none !important; text-size-adjust: none !important; } html, body { background: #0c0e14 !important; color: #e2e8f0 !important; } .slide-num { color: #cbd5e1 !important; background: rgba(255,255,255,0.08) !important; } .slide.slide-light { background: #141720 !important; box-shadow: 0 2px 10px rgba(0,0,0,0.45); } .slide.slide-light .sp-light-fill { background: #1e2331 !important; } .slide.slide-light .sp:not(.sp-accent-fill) .sp-p.t-dark { color: #e2e8f0 !important; } .slide.slide-light .sp:not(.sp-accent-fill) .t-dark, .slide.slide-light .ppt-table .t-dark { color: #eef2f6 !important; } .slide.slide-light .sp:not(.sp-accent-fill) .c-accent, .slide.slide-light .ppt-table .c-accent { color: var(--dc) !important; } .slide.slide-light .ppt-table td { border-color: #334155 !important; } .slide.slide-light .ppt-table tr:first-child td:not(.tc-dark):not(.tc-accent), .slide.slide-light .ppt-table td.tc-light { background: #1e293b !important; } .slide.slide-light .ppt-table td.tc-dark, .slide.slide-light .ppt-table td.tc-dark .sp-p, .slide.slide-light .ppt-table td.tc-dark span:not(.c-accent) { color: #f8fafc !important; } .slide.slide-light img, .slide.slide-dark img { filter: none !important; } .slide.slide-dark { box-shadow: 0 2px 10px rgba(0,0,0,0.5); } .slide.legacy-slide { background: #141720 !important; border-color: #334155 !important; color: #e2e8f0 !important; } .slide.legacy-slide h1, .slide.legacy-slide h2, .slide.legacy-slide p { color: #e2e8f0 !important; }"
            else -> ":root { color-scheme: dark; } html, body { background: #101218 !important; color: #e2e8f0 !important; } p, li, div, td { color: #e2e8f0 !important; } span:not(.c-accent):not(.ck):not(.cs):not(.cn):not(.cc) { color: #e2e8f0 !important; } .ck { color: #93b4e8 !important; font-weight: 600; } .cs { color: #e5a98a !important; } .cn { color: #e2c07d !important; } .cc { color: #8a94a6 !important; font-style: italic; } span.c-accent { color: var(--dc) !important; } p[style*=\"background\"], td[style*=\"background\"] { background: #181c26 !important; } span[style*=\"background\"] { color: #0f172a !important; } h1, h2, h3, h4, h5, h6, h1 span:not(.c-accent), h2 span:not(.c-accent), h3 span:not(.c-accent), h4 span:not(.c-accent), p.doc-title, p.doc-title span:not(.c-accent) { color: #f1f5f9 !important; } p.doc-subtitle, blockquote { color: #cbd5e1 !important; } blockquote, pre, code, th { background: #1a1f2b !important; border-color: #334155 !important; color: #e2e8f0 !important; } td { border-color: #334155 !important; } a, a span { color: #60a5fa !important; } img { filter: none !important; } .sheet-tabs { background: rgba(16,18,24,0.88) !important; } .sheet-tab { background: #1a1f2b !important; border-color: #334155 !important; color: #f1f5f9 !important; } table.xlsx-table tr:nth-child(even) td { background: rgba(255,255,255,0.025); } .sheet-title { color: #f1f5f9 !important; } .sheet-note { color: #94a3b8 !important; } table.xlsx-table tr:first-child td { background: #1a1f2b !important; } .legacy-slide { background: #151923 !important; border-color: #334155 !important; } .page-break, hr { border-color: #334155 !important; }"
        }
        // Single-Slide Focus mode renders ONLY the active slide centered cleanly inside 100vw x 100vh
        // (zero competing horizontal CSS scrollers, zero scroll-snap-stop glitches, native Android swipe!).
        val deckModeCss = when {
            isSlideDeck && singlePageMode ->
                "html { width: 100% !important; height: 100% !important; max-width: none !important; margin: 0 !important; padding: 0 !important; overflow: hidden !important; } body { width: 100% !important; min-height: 100vh !important; max-width: none !important; margin: 0 !important; padding: 12px 10px !important; overflow: hidden !important; display: flex !important; flex-direction: column !important; justify-content: center !important; align-items: center !important; } .slide-wrap { width: 100% !important; margin: 0 !important; display: flex !important; flex-direction: column !important; justify-content: center !important; align-items: center !important; content-visibility: visible !important; } .slide-num { align-self: flex-start; margin-left: 4px; } .slide:not(.legacy-slide) { width: 100% !important; max-width: calc(82vh * var(--ar, 1.7778)) !important; } @supports (aspect-ratio: 1 / 1) { .slide:not(.legacy-slide) { width: min(100%, calc(82vh * var(--ar, 1.7778))) !important; height: auto !important; padding-top: 0 !important; aspect-ratio: var(--ar, 1.7778) !important; max-height: 84vh !important; } } .slide.legacy-slide { width: 100% !important; max-width: 720px !important; max-height: 82vh !important; overflow-y: auto !important; }"
            isSlideDeck ->
                ".slide-wrap { content-visibility: auto; contain-intrinsic-size: auto 56vw; }"
            else -> ""
        }
        return buildString(bodyHtml.length + css.length + deckGestureCss.length + themeCss.length + deckModeCss.length + 256) {
            append("<!DOCTYPE html><html lang=\"en\"><head><meta charset=\"utf-8\"/>")
            append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1.0, maximum-scale=5.0, user-scalable=yes\"/>")
            append("<title>").append(htmlEscape(title)).append("</title><style>")
            append(css)
            append(deckGestureCss)
            append(themeCss)
            append(deckModeCss)
            append("</style></head><body>")
            append(bodyHtml)
            append("</body></html>")
        }
    }
}
