package com.rhreader.app.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import java.io.File
import java.io.FileNotFoundException
import java.util.Locale

/**
 * Thrown when a previously saved document URI is missing, deleted, or its read permission
 * has permanently expired (e.g., temporary non-persistable grants from WhatsApp/Telegram/Gmail).
 */
internal class DocumentUnavailableException(
  message: String,
  cause: Throwable? = null,
) : Exception(message, cause)

/**
 * Thrown when a file's format is not supported by RH-Reader (e.g., video, image, audio, archive).
 */
internal class UnsupportedFormatException(
  val displayName: String,
  val extension: String,
) : Exception(
  if (extension.isNotBlank()) "RH-Reader does not support .${extension.lowercase(Locale.ROOT)} files."
  else "This file format is not supported by RH-Reader.",
)

internal data class UnsupportedFileCopy(
  val title: String,
  val body: String,
)

internal enum class DocumentAccessStatus {
  ACCESSIBLE,
  UNAVAILABLE,
  TRANSIENT_ERROR,
}

/**
 * Verifies whether incoming or saved document URIs are supported formats with durable read access.
 * - Rejects unsupported binary/media files (MP4, PNG, JPG, ZIP, APK, etc.) so they never pollute Recents.
 * - Prevents temporary non-persistable external URIs (WhatsApp, Gmail, Telegram, etc.)
 *   from polluting Recents with dead ghost entries.
 * - Recognizes both individual SAF document grants and parent SAF tree grants (`Choose Folder`),
 *   plus MediaStore URIs and readable local `file://` paths.
 * - Automatically prunes unsupported entries, deleted local files, and expired URI grants from SQLite
 *   while preserving offline cloud SAF documents during transient I/O errors.
 */
internal object DocumentAccessHelper {
  val SUPPORTED_EXTENSIONS: Set<String> = setOf(
    "pdf",
    "docx", "doc", "rtf",
    "pptx", "ppt", "odp", "otp", "ppsx", "ppsm", "potx", "pptm", "pps",
    "xlsx", "xlsm", "xls", "csv", "tsv",
    "md", "markdown", "txt", "log",
  )

  private val VIDEO_EXTENSIONS = setOf("mp4", "mkv", "mov", "webm", "avi", "3gp", "m4v", "wmv", "flv", "ts")
  private val IMAGE_EXTENSIONS = setOf("png", "jpg", "jpeg", "webp", "gif", "heic", "heif", "bmp", "svg", "tiff", "tif", "ico", "avif")
  private val AUDIO_EXTENSIONS = setOf("mp3", "wav", "m4a", "flac", "ogg", "aac", "opus", "wma", "amr")
  private val ARCHIVE_EXTENSIONS = setOf("zip", "rar", "7z", "tar", "gz", "bz2", "xz")
  private val PACKAGE_EXTENSIONS = setOf("apk", "apks", "xapk", "aab")

  /**
   * Produces concise, context-aware human copy for unsupported files without technical jargon.
   */
  /**
   * Extracts a genuine trailing file extension (1..10 ASCII alphanumeric chars after a non-leading dot).
   * Prevents decimal dots inside extensionless titles like "Ch 1.2 Notes" or ".hidden" from being misread as extensions.
   */
  internal fun extractFileExtension(fileName: String): String {
    val trimmed = fileName.trim()
    val dot = trimmed.lastIndexOf('.')
    if (dot <= 0 || dot >= trimmed.length - 1) return ""
    val candidate = trimmed.substring(dot + 1)
    if (candidate.length > 10) return ""
    for (ch in candidate) {
      val ok = (ch in 'a'..'z') || (ch in 'A'..'Z') || (ch in '0'..'9')
      if (!ok) return ""
    }
    return candidate.lowercase(Locale.ROOT)
  }

  /** Maps common unsupported MIME types to clean short extension badges, dropping noisy `octet-stream` / `vnd.*` tokens. */
  internal fun friendlyExtensionFromMime(mimeType: String?): String {
    val mime = mimeType?.trim()?.substringBefore(';')?.lowercase(Locale.ROOT).orEmpty()
    if (mime.isEmpty()) return ""
    return when (mime) {
      "application/vnd.android.package-archive" -> "apk"
      "application/epub+zip" -> "epub"
      "application/vnd.oasis.opendocument.text" -> "odt"
      "application/vnd.oasis.opendocument.spreadsheet" -> "ods"
      "application/zip", "application/x-zip-compressed" -> "zip"
      "application/x-rar-compressed", "application/vnd.rar" -> "rar"
      "application/x-7z-compressed" -> "7z"
      "application/gzip", "application/x-gzip" -> "gz"
      "video/mp4" -> "mp4"
      "video/quicktime" -> "mov"
      "video/x-matroska" -> "mkv"
      "video/webm" -> "webm"
      "video/x-msvideo" -> "avi"
      "video/3gpp" -> "3gp"
      "image/jpeg" -> "jpg"
      "image/png" -> "png"
      "image/webp" -> "webp"
      "image/gif" -> "gif"
      "image/heic" -> "heic"
      "image/heif" -> "heif"
      "image/bmp", "image/x-ms-bmp" -> "bmp"
      "image/svg+xml" -> "svg"
      "image/avif" -> "avif"
      "audio/mpeg" -> "mp3"
      "audio/mp4", "audio/x-m4a" -> "m4a"
      "audio/wav", "audio/x-wav" -> "wav"
      "audio/flac" -> "flac"
      "audio/ogg" -> "ogg"
      "audio/aac" -> "aac"
      else -> {
        val sub = mime.substringAfter('/', "")
        if (sub.length in 2..5 && sub.all { it in 'a'..'z' || it in '0'..'9' } &&
          sub != "plain" && sub != "html"
        ) sub else ""
      }
    }
  }

  /** Resolves a concrete MIME type for handing an unsupported file to external apps via "Open With". */
  internal fun guessExternalMimeType(extension: String?, rawMime: String?): String {
    val normMime = rawMime?.trim()?.substringBefore(';')?.lowercase(Locale.ROOT).orEmpty()
    if (normMime.isNotEmpty() && normMime != "*/*" && normMime != "application/octet-stream") {
      return normMime
    }
    return when (extension?.trim()?.removePrefix(".")?.lowercase(Locale.ROOT).orEmpty()) {
      "mp4", "m4v" -> "video/mp4"
      "mkv" -> "video/x-matroska"
      "mov" -> "video/quicktime"
      "webm" -> "video/webm"
      "avi" -> "video/x-msvideo"
      "3gp" -> "video/3gpp"
      "png" -> "image/png"
      "jpg", "jpeg" -> "image/jpeg"
      "webp" -> "image/webp"
      "gif" -> "image/gif"
      "heic" -> "image/heic"
      "heif" -> "image/heif"
      "bmp" -> "image/bmp"
      "svg" -> "image/svg+xml"
      "mp3" -> "audio/mpeg"
      "m4a" -> "audio/mp4"
      "wav" -> "audio/wav"
      "flac" -> "audio/flac"
      "ogg", "opus" -> "audio/ogg"
      "aac" -> "audio/aac"
      "zip" -> "application/zip"
      "rar" -> "application/x-rar-compressed"
      "7z" -> "application/x-7z-compressed"
      "apk" -> "application/vnd.android.package-archive"
      "epub" -> "application/epub+zip"
      "odt" -> "application/vnd.oasis.opendocument.text"
      "ods" -> "application/vnd.oasis.opendocument.spreadsheet"
      else -> "*/*"
    }
  }

  internal fun describeUnsupportedFile(
    extension: String?,
    mimeType: String? = null,
    canOpenExternally: Boolean = false,
  ): UnsupportedFileCopy {
    val ext = extension?.trim()?.removePrefix(".")?.lowercase(Locale.ROOT).orEmpty()
    val mime = mimeType?.trim()?.lowercase(Locale.ROOT).orEmpty()
    val label = if (ext.isNotEmpty()) ".$ext" else ""
    val actionHint = if (canOpenExternally) {
      "Not added to Recents. Open it in another app or pick a document."
    } else {
      "Not added to Recents. Choose a supported document instead."
    }

    val title = when {
      ext in VIDEO_EXTENSIONS || mime.startsWith("video/") ->
        if (label.isNotEmpty()) "Can’t play $label videos" else "Videos aren’t supported"
      ext in IMAGE_EXTENSIONS || mime.startsWith("image/") ->
        if (label.isNotEmpty()) "Can’t view $label images" else "Images aren’t supported"
      ext in AUDIO_EXTENSIONS || mime.startsWith("audio/") ->
        if (label.isNotEmpty()) "Can’t play $label audio" else "Audio files aren’t supported"
      ext in ARCHIVE_EXTENSIONS || mime == "application/zip" || mime == "application/x-rar-compressed" ->
        if (label.isNotEmpty()) "Can’t open $label archives" else "Archives aren’t supported"
      ext in PACKAGE_EXTENSIONS || mime == "application/vnd.android.package-archive" ->
        if (label.isNotEmpty()) "Can’t install $label packages" else "App packages aren’t supported"
      label.isNotEmpty() -> "Can’t open $label files"
      else -> "File format not supported"
    }
    return UnsupportedFileCopy(title = title, body = actionHint)
  }

  fun isSlideShowExtension(extension: String?): Boolean {
    val norm = extension?.trim()?.removePrefix(".")?.lowercase(Locale.ROOT).orEmpty()
    return norm == "ppsx" || norm == "ppsm" || norm == "pps"
  }

  fun isSupportedExtension(extension: String?): Boolean {
    if (extension.isNullOrBlank()) return false
    val norm = extension.trim().removePrefix(".").lowercase(Locale.ROOT)
    return norm in SUPPORTED_EXTENSIONS
  }

  /**
   * Checks whether a leading byte sample looks like human-readable plain text (UTF-8 / UTF-16 / ASCII)
   * rather than a binary media file (MP4, PNG, JPEG, WebP, GIF, ZIP, MP3, APK, ELF, etc.).
   */
  internal fun isLikelyPlainTextBytes(sample: ByteArray, length: Int): Boolean {
    val len = minOf(sample.size, length)
    if (len <= 0) return true

    // UTF-8 BOM (EF BB BF) or UTF-16 BOM (FF FE / FE FF) -> genuine text
    if (len >= 3 &&
      sample[0] == 0xEF.toByte() && sample[1] == 0xBB.toByte() && sample[2] == 0xBF.toByte()
    ) return true
    if (len >= 2 && (
        (sample[0] == 0xFF.toByte() && sample[1] == 0xFE.toByte()) ||
          (sample[0] == 0xFE.toByte() && sample[1] == 0xFF.toByte())
      )
    ) return true

    // Explicit known binary/media magic headers (PNG, JPEG, GIF, RIFF/WebP/AVI, MP4 ftyp, ID3/MP3, OGG, FLAC, MKV, GZIP, ZIP, ELF, BMP, 7z)
    if (len >= 4) {
      val b0 = sample[0].toInt() and 0xFF
      val b1 = sample[1].toInt() and 0xFF
      val b2 = sample[2].toInt() and 0xFF
      val b3 = sample[3].toInt() and 0xFF
      if (b0 == 0x89 && b1 == 0x50 && b2 == 0x4E && b3 == 0x47) return false // PNG
      if (b0 == 0xFF && b1 == 0xD8 && b2 == 0xFF) return false // JPEG
      if (b0 == 0x47 && b1 == 0x49 && b2 == 0x46 && b3 == 0x38) return false // GIF
      if (b0 == 0x52 && b1 == 0x49 && b2 == 0x46 && b3 == 0x46) return false // RIFF (WebP/WAV/AVI)
      if (b0 == 0x50 && b1 == 0x4B && (b2 == 0x03 || b2 == 0x05 || b2 == 0x07)) return false // ZIP/APK/JAR
      if (b0 == 0x1F && b1 == 0x8B) return false // GZIP
      if (b0 == 0x7F && b1 == 0x45 && b2 == 0x4C && b3 == 0x46) return false // ELF
      if (b0 == 0x49 && b1 == 0x44 && b2 == 0x33) return false // MP3 ID3
      if (b0 == 0x4F && b1 == 0x67 && b2 == 0x67 && b3 == 0x53) return false // OGG
      if (b0 == 0x66 && b1 == 0x4C && b2 == 0x61 && b3 == 0x43) return false // FLAC
      if (b0 == 0x1A && b1 == 0x45 && b2 == 0xDF && b3 == 0xA3) return false // MKV/WebM
      if (b0 == 0x37 && b1 == 0x7A && b2 == 0xBC && b3 == 0xAF) return false // 7z
      if (b0 == 0x52 && b1 == 0x61 && b2 == 0x72 && b3 == 0x21) return false // RAR
      if (b0 == 0x42 && b1 == 0x4D && len >= 14 && (sample[6].toInt() == 0 && sample[7].toInt() == 0)) return false // BMP
      if (len >= 8 &&
        sample[4] == 'f'.code.toByte() && sample[5] == 't'.code.toByte() &&
        sample[6] == 'y'.code.toByte() && sample[7] == 'p'.code.toByte()
      ) return false // MP4/MOV/HEIC/M4A
    }

    var controlCount = 0
    for (i in 0 until len) {
      val b = sample[i].toInt() and 0xFF
      if (b == 0) return false // NUL byte in non-UTF16 stream = binary
      if (b < 0x09 || (b in 0x0E..0x1F) || b == 0x7F) {
        controlCount++
      }
    }
    return controlCount * 100 <= len * 10
  }

  fun getPersistedReadUris(context: Context): Set<String> =
    runCatching {
      context.contentResolver.persistedUriPermissions
        .asSequence()
        .filter { it.isReadPermission }
        .map { it.uri.toString() }
        .toHashSet()
    }.getOrDefault(emptySet())

  /**
   * Returns true if [uriKey] is directly persisted OR is a child document under a persisted SAF tree URI
   * (e.g. `content://.../tree/primary%3ADownload/document/primary%3ADownload%2Fnotes.pdf` covered by
   * persisted tree `content://.../tree/primary%3ADownload`).
   */
  internal fun isCoveredByPersistedGrants(uriKey: String, persistedReadUris: Set<String>): Boolean {
    if (uriKey in persistedReadUris) return true
    val treeIdx = uriKey.indexOf("/tree/")
    if (treeIdx > 0) {
      val docIdx = uriKey.indexOf("/document/", startIndex = treeIdx + 6)
      if (docIdx > treeIdx) {
        val parentTreeUri = uriKey.substring(0, docIdx)
        if (parentTreeUri in persistedReadUris) return true
      }
    }
    return false
  }

  /**
   * Attempts to acquire (or confirm existing) persistable read access for [uri].
   * Returns `true` only if the URI can safely be reopened in future sessions (SAF persistable grant,
   * child of a persisted SAF tree, MediaStore URI, or readable local `file://` path), and `false`
   * for temporary external grants like WhatsApp.
   */
  fun tryPersistReadAccess(context: Context, uri: Uri): Boolean {
    return when (uri.scheme?.lowercase(Locale.ROOT)) {
      "file" -> {
        val path = uri.path ?: return false
        val file = File(path)
        file.isFile && file.canRead()
      }
      "content" -> {
        val target = uri.toString()
        if (target.lowercase(Locale.ROOT).startsWith("content://media/")) return true
        val resolver = context.contentResolver
        val taken = runCatching {
          resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
          true
        }.getOrDefault(false)
        if (taken) return true
        val persisted = getPersistedReadUris(context)
        isCoveredByPersistedGrants(target, persisted)
      }
      else -> false
    }
  }

  /** Probes whether an already-persisted URI or local `file://` path still exists and is readable. */
  fun probeUriReadable(context: Context, uriKey: String): DocumentAccessStatus {
    val uri = runCatching { Uri.parse(uriKey) }.getOrNull() ?: return DocumentAccessStatus.UNAVAILABLE
    return when (uri.scheme?.lowercase(Locale.ROOT)) {
      "file" -> {
        val path = uri.path ?: return DocumentAccessStatus.UNAVAILABLE
        val file = File(path)
        if (file.isFile && file.canRead()) DocumentAccessStatus.ACCESSIBLE else DocumentAccessStatus.UNAVAILABLE
      }
      "content" -> {
        try {
          context.contentResolver.openAssetFileDescriptor(uri, "r")?.use {
            DocumentAccessStatus.ACCESSIBLE
          } ?: DocumentAccessStatus.UNAVAILABLE
        } catch (_: SecurityException) {
          DocumentAccessStatus.UNAVAILABLE
        } catch (_: FileNotFoundException) {
          DocumentAccessStatus.UNAVAILABLE
        } catch (_: IllegalArgumentException) {
          DocumentAccessStatus.UNAVAILABLE
        } catch (_: UnsupportedOperationException) {
          DocumentAccessStatus.UNAVAILABLE
        } catch (_: Throwable) {
          // Temporary provider/network I/O error (e.g., offline cloud SAF document) -> keep entry.
          DocumentAccessStatus.TRANSIENT_ERROR
        }
      }
      else -> DocumentAccessStatus.UNAVAILABLE
    }
  }

  /**
   * Pure decision logic for a saved [uriKey] given the OS set of [persistedReadUris].
   * Any non-MediaStore `content://` URI not covered by [persistedReadUris] is rejected in O(1) without Binder IPC.
   */
  internal fun evaluateSavedUri(
    uriKey: String,
    persistedReadUris: Set<String>,
    probeOpen: () -> DocumentAccessStatus,
  ): DocumentAccessStatus {
    if (uriKey.isBlank()) return DocumentAccessStatus.UNAVAILABLE
    val lower = uriKey.lowercase(Locale.ROOT)
    return when {
      lower.startsWith("file://") -> probeOpen()
      lower.startsWith("content://media/") -> probeOpen()
      lower.startsWith("content://") -> {
        if (!isCoveredByPersistedGrants(uriKey, persistedReadUris)) {
          DocumentAccessStatus.UNAVAILABLE
        } else {
          probeOpen()
        }
      }
      else -> DocumentAccessStatus.UNAVAILABLE
    }
  }

  /**
   * Partitions saved recents into `(keptDocuments, unavailableOrUnsupportedUriKeysToPrune)`.
   * Unsupported extensions (MP4, PNG, JPG, ZIP, etc.) are pruned immediately without probing.
   * Both `ACCESSIBLE` and `TRANSIENT_ERROR` supported entries are kept; `UNAVAILABLE` entries are pruned.
   */
  internal fun partitionAccessible(
    items: List<SavedDocumentState>,
    persistedReadUris: Set<String>,
    probeOpen: (uriKey: String) -> DocumentAccessStatus,
  ): Pair<List<SavedDocumentState>, List<String>> {
    if (items.isEmpty()) return emptyList<SavedDocumentState>() to emptyList()
    val kept = ArrayList<SavedDocumentState>(items.size)
    val staleKeys = ArrayList<String>()
    for (item in items) {
      if (!isSupportedExtension(item.extension)) {
        staleKeys.add(item.uriKey)
        continue
      }
      val status = evaluateSavedUri(item.uriKey, persistedReadUris) { probeOpen(item.uriKey) }
      if (status == DocumentAccessStatus.UNAVAILABLE) {
        staleKeys.add(item.uriKey)
      } else {
        kept.add(item)
      }
    }
    return kept to staleKeys
  }
}
