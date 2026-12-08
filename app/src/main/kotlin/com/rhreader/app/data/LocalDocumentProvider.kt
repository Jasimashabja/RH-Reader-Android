package com.rhreader.app.data

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import com.rhreader.app.converter.OoxmlHelper
import java.io.File
import java.io.FileNotFoundException
import java.util.Locale

/**
 * Strictly read-only, non-exported ContentProvider for safely sharing local `file://` documents
 * via Android's `ACTION_SEND` chooser without `FileUriExposedException` and with zero AndroidX dependencies.
 * Refuses write modes, refuses app-private directories, and allows only supported document extensions.
 */
class LocalDocumentProvider : ContentProvider() {
  override fun onCreate(): Boolean = true

  override fun query(
    uri: Uri,
    projection: Array<out String>?,
    selection: String?,
    selectionArgs: Array<out String>?,
    sortOrder: String?,
  ): Cursor? {
    val file = resolveAllowedFile(uri) ?: return null
    val cols = projection?.takeIf { it.isNotEmpty() }
      ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
    val cursor = MatrixCursor(cols, 1)
    val row = Array<Any?>(cols.size) { idx ->
      when (cols[idx]) {
        OpenableColumns.DISPLAY_NAME -> file.name
        OpenableColumns.SIZE -> file.length()
        else -> null
      }
    }
    cursor.addRow(row)
    return cursor
  }

  override fun getType(uri: Uri): String? {
    val file = resolveAllowedFile(uri) ?: return null
    val ext = DeviceDocumentScanner.extractSupportedExtension(file.name) ?: return null
    return OoxmlHelper.mimeTypeForExtension(ext)
  }

  override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
    if (!mode.equals("r", ignoreCase = true)) {
      throw SecurityException("Read-only provider")
    }
    val file = resolveAllowedFile(uri) ?: throw FileNotFoundException("File unavailable")
    return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
  }

  override fun insert(uri: Uri, values: ContentValues?): Uri? = null
  override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
  override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0

  private fun resolveAllowedFile(uri: Uri): File? {
    val ctx = context ?: return null
    val rawPath = uri.getQueryParameter(PARAM_PATH) ?: return null
    return validateShareableFile(rawPath, ctx.dataDir.canonicalPath)
  }

  internal companion object {
    const val AUTHORITY_SUFFIX = ".localfiles"
    const val PATH_SEGMENT = "doc"
    const val PARAM_PATH = "path"

    fun authorityFor(context: Context): String = "${context.packageName}$AUTHORITY_SUFFIX"

    /**
     * Converts a local `file://` document URI into a safe, grantable `content://` share URI,
     * or returns an existing `content://` URI unchanged.
     */
    fun resolveShareableUri(context: Context, uri: Uri): Uri? {
      return when (uri.scheme?.lowercase(Locale.ROOT)) {
        "content" -> uri
        "file" -> {
          val rawPath = uri.path ?: return null
          val validated = validateShareableFile(rawPath, context.dataDir.canonicalPath) ?: return null
          Uri.Builder()
            .scheme("content")
            .authority(authorityFor(context))
            .appendPath(PATH_SEGMENT)
            .appendPath(validated.name)
            .appendQueryParameter(PARAM_PATH, validated.canonicalPath)
            .build()
        }
        else -> null
      }
    }

    internal fun validateShareableFile(rawPath: String, appDataDirCanonical: String): File? {
      if (rawPath.isBlank()) return null
      val file = File(rawPath)
      val canon = runCatching { file.canonicalPath }.getOrNull()?.replace('\\', '/') ?: return null
      val dataRoot = appDataDirCanonical.replace('\\', '/').trimEnd('/')
      if (dataRoot.isNotEmpty() && (canon == dataRoot || canon.startsWith("$dataRoot/"))) {
        return null
      }
      val lowCanon = canon.lowercase(Locale.ROOT)
      if ("/android/data/" in lowCanon || "/android/obb/" in lowCanon) {
        return null
      }
      if (!file.isFile || !file.canRead()) return null
      if (DeviceDocumentScanner.extractSupportedExtension(file.name) == null) return null
      return file
    }
  }
}
