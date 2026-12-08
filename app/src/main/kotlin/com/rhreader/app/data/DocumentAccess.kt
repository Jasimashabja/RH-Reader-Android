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

internal enum class DocumentAccessStatus {
  ACCESSIBLE,
  UNAVAILABLE,
  TRANSIENT_ERROR,
}

/**
 * Verifies whether incoming or saved document URIs have durable read access.
 * - Prevents temporary non-persistable external URIs (WhatsApp, Gmail, Telegram, etc.)
 *   from polluting Recents with dead ghost entries.
 * - Recognizes both individual SAF document grants and parent SAF tree grants (`Choose Folder`),
 *   plus MediaStore URIs and readable local `file://` paths.
 * - Automatically detects and prunes deleted local files or expired URI grants from SQLite
 *   while preserving offline cloud SAF documents during transient I/O errors.
 */
internal object DocumentAccessHelper {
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
   * Partitions saved recents into `(keptDocuments, unavailableUriKeysToPrune)`.
   * Both `ACCESSIBLE` and `TRANSIENT_ERROR` entries are kept; `UNAVAILABLE` entries are pruned.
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
