package com.rhreader.app.data

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import com.rhreader.app.ui.FolderCategory
import java.io.File
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

data class DeviceDocument(
  val uriKey: String,
  val displayName: String,
  val extension: String,
  val folderName: String,
  val folderPath: String,
  val sizeBytes: Long,
  val lastModifiedMs: Long,
)

enum class DeviceSortOrder(val label: String) {
  NEWEST("Newest"),
  NAME("Name"),
  SIZE("Size"),
}

/**
 * Fast, zero-dependency, iterative off-thread scanner for all supported documents across mobile storage:
 * - Full storage scan (Downloads, Documents, WhatsApp/Telegram Android/media folders, SD cards) when
 *   All Files Access (API 30+) or READ_EXTERNAL_STORAGE (API 26–29) is granted.
 * - Custom linked SAF folder trees (`ACTION_OPEN_DOCUMENT_TREE`) with recursive traversal.
 * - Safe MediaStore fallback when full storage permission has not yet been granted.
 */
internal object DeviceDocumentScanner {
  const val MAX_SCAN_DEPTH = 10
  const val MAX_SCAN_FILES = 3000

  val SUPPORTED_EXTENSIONS: Set<String> = DocumentAccessHelper.SUPPORTED_EXTENSIONS

  private val SKIPPED_DIR_NAMES: Set<String> = setOf(
    "cache", "code_cache", "lost.dir", "thumbnails", ".thumbnails",
    ".trash", ".trashed", "node_modules", ".git", "obb", "backups",
    // Media-only folders (thousands of photos/videos/audio files) skipped for 5x-20x faster scans
    "dcim", "pictures", "movies", "music", "ringtones", "notifications",
    "alarms", "podcasts", "audiobooks", "recordings", "screenshots", "camera",
    "whatsapp images", "whatsapp video", "whatsapp audio", "whatsapp voice notes",
    "whatsapp animated gifs", "whatsapp stickers", "whatsapp profile photos",
    "whatsapp business images", "whatsapp business video", "whatsapp business voice notes",
    "telegram images", "telegram video", "telegram audio",
    "miui", "coloros",
  )

  fun hasFullStoragePermission(context: Context): Boolean =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
      Environment.isExternalStorageManager()
    } else {
      context.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
    }

  /** Scans all accessible storage roots + linked SAF folders off the main thread. */
  fun scanAllDocuments(
    context: Context,
    linkedTreeUris: Set<String>,
    cancelled: AtomicBoolean = AtomicBoolean(false),
  ): List<DeviceDocument> {
    val results = ArrayList<DeviceDocument>(128)
    val seenUriKeys = HashSet<String>(256)
    val seenFileSig = HashSet<String>(256)

    fun addIfUnique(doc: DeviceDocument) {
      if (results.size >= MAX_SCAN_FILES) return
      if (!seenUriKeys.add(doc.uriKey)) return
      val sig = "${doc.displayName.lowercase(Locale.ROOT)}|${doc.sizeBytes}|${doc.lastModifiedMs / 1000L}"
      if (!seenFileSig.add(sig)) return
      results.add(doc)
    }

    val fullAccess = hasFullStoragePermission(context)
    if (fullAccess) {
      val roots = collectStorageRoots(context)
      for (root in roots) {
        if (cancelled.get() || results.size >= MAX_SCAN_FILES) break
        val found = scanDirectoryRoot(root, cancelled, MAX_SCAN_FILES - results.size)
        for (doc in found) addIfUnique(doc)
      }
    }

    // Scan any user-linked SAF folders (works even without MANAGE_EXTERNAL_STORAGE, e.g. SD cards)
    for (treeStr in linkedTreeUris) {
      if (cancelled.get() || results.size >= MAX_SCAN_FILES) break
      val treeUri = runCatching { Uri.parse(treeStr) }.getOrNull() ?: continue
      val found = scanSafTree(context, treeUri, cancelled, MAX_SCAN_FILES - results.size)
      for (doc in found) addIfUnique(doc)
    }

    // If neither full storage nor linked folders returned anything, probe MediaStore for any visible docs
    if (!fullAccess && results.isEmpty() && !cancelled.get()) {
      val mediaDocs = scanMediaStoreFallback(context, cancelled, MAX_SCAN_FILES)
      for (doc in mediaDocs) addIfUnique(doc)
    }

    results.sortByDescending { it.lastModifiedMs }
    return results
  }

  private fun collectStorageRoots(context: Context): List<File> {
    val roots = ArrayList<File>(2)
    val seenCanon = HashSet<String>()

    fun addRoot(dir: File?) {
      if (dir == null || !dir.isDirectory || !dir.canRead()) return
      val canon = runCatching { dir.canonicalPath }.getOrDefault(dir.absolutePath)
      if (seenCanon.add(canon)) roots.add(dir)
    }

    @Suppress("DEPRECATION")
    addRoot(runCatching { Environment.getExternalStorageDirectory() }.getOrNull())

    // Discover secondary mounted SD cards via /Android/data/<pkg>/files prefix stripping
    runCatching {
      context.getExternalFilesDirs(null)?.forEach { appDir ->
        val path = appDir?.absolutePath ?: return@forEach
        val marker = path.indexOf("/Android/data/")
        if (marker > 0) {
          addRoot(File(path.substring(0, marker)))
        }
      }
    }
    return roots
  }

  /**
   * Pure File-based iterative DFS scanner (no recursion overflow, symlink-cycle safe, 100% JVM-testable).
   */
  internal fun scanDirectoryRoot(
    root: File,
    cancelled: AtomicBoolean = AtomicBoolean(false),
    maxFiles: Int = MAX_SCAN_FILES,
  ): List<DeviceDocument> {
    if (!root.isDirectory || !root.canRead() || maxFiles <= 0) return emptyList()
    val rootPath = root.absolutePath.replace('\\', '/').trimEnd('/')
    val out = ArrayList<DeviceDocument>(128)
    val visitedDirs = HashSet<String>(128)
    val stack = ArrayDeque<Pair<File, Int>>()
    stack.addLast(root to 0)

    while (stack.isNotEmpty() && !cancelled.get() && out.size < maxFiles) {
      val (dir, depth) = stack.removeAt(stack.lastIndex)
      val canon = runCatching { dir.canonicalPath }.getOrNull() ?: continue
      if (!visitedDirs.add(canon)) continue

      val children = runCatching { dir.listFiles() }.getOrNull() ?: continue
      val dirPath = dir.absolutePath
      var cachedFolderLabel: String? = null
      for (child in children) {
        if (cancelled.get() || out.size >= maxFiles) break
        val name = child.name
        if (name.isEmpty() || name.startsWith(".")) continue
        if (child.isDirectory) {
          if (depth < MAX_SCAN_DEPTH) {
            val relPath = child.absolutePath.replace('\\', '/').removePrefix(rootPath).trimStart('/')
            if (!shouldSkipDirectory(name, relPath.lowercase(Locale.ROOT))) {
              stack.addLast(child to (depth + 1))
            }
          }
        } else if (child.isFile) {
          val ext = extractSupportedExtension(name) ?: continue
          val size = child.length()
          if (size <= 0L) continue
          val folderLabel = cachedFolderLabel ?: friendlyFolderName(dirPath, rootPath).also { cachedFolderLabel = it }
          out.add(
            DeviceDocument(
              uriKey = Uri.fromFile(child).toString(),
              displayName = name,
              extension = ext,
              folderName = folderLabel,
              folderPath = dirPath,
              sizeBytes = size,
              lastModifiedMs = child.lastModified(),
            ),
          )
        }
      }
    }
    return out
  }

  private fun scanSafTree(
    context: Context,
    treeUri: Uri,
    cancelled: AtomicBoolean,
    maxFiles: Int,
  ): List<DeviceDocument> {
    if (maxFiles <= 0) return emptyList()
    val out = ArrayList<DeviceDocument>(64)
    val rootDocId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull() ?: return emptyList()
    val rootLabel = friendlySafFolderName(rootDocId)
    val projection = arrayOf(
      DocumentsContract.Document.COLUMN_DOCUMENT_ID,
      DocumentsContract.Document.COLUMN_DISPLAY_NAME,
      DocumentsContract.Document.COLUMN_MIME_TYPE,
      DocumentsContract.Document.COLUMN_SIZE,
      DocumentsContract.Document.COLUMN_LAST_MODIFIED,
    )
    val stack = ArrayDeque<Triple<String, String, Int>>()
    stack.addLast(Triple(rootDocId, rootLabel, 0))
    val visited = HashSet<String>(64)

    while (stack.isNotEmpty() && !cancelled.get() && out.size < maxFiles) {
      val (docId, folderLabel, depth) = stack.removeAt(stack.lastIndex)
      if (!visited.add(docId)) continue
      val childrenUri = runCatching { DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId) }.getOrNull()
        ?: continue
      runCatching {
        context.contentResolver.query(childrenUri, projection, null, null, null)?.use { c ->
          val idCol = c.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
          val nameCol = c.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
          val mimeCol = c.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
          val sizeCol = c.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
          val modCol = c.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
          if (idCol < 0 || nameCol < 0) return@use
          val readableTreePath = docId.substringAfter(':', docId).trim('/').ifBlank { folderLabel }
          while (c.moveToNext() && !cancelled.get() && out.size < maxFiles) {
            val childId = if (!c.isNull(idCol)) c.getString(idCol) else null
            val name = if (!c.isNull(nameCol)) c.getString(nameCol) else null
            if (childId.isNullOrEmpty() || name.isNullOrEmpty() || name.startsWith(".")) continue
            val mime = if (mimeCol >= 0 && !c.isNull(mimeCol)) c.getString(mimeCol) ?: "" else ""
            val size = if (sizeCol >= 0 && !c.isNull(sizeCol)) c.getLong(sizeCol).coerceAtLeast(0L) else 0L
            val modMs = if (modCol >= 0 && !c.isNull(modCol)) c.getLong(modCol).coerceAtLeast(0L) else 0L
            if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
              val childRelLower = if (readableTreePath.isBlank() || readableTreePath == rootLabel) {
                name.lowercase(Locale.ROOT)
              } else {
                "${readableTreePath.trimEnd('/')}/$name".lowercase(Locale.ROOT)
              }
              if (depth < MAX_SCAN_DEPTH && !shouldSkipDirectory(name, childRelLower)) {
                stack.addLast(Triple(childId, friendlyFolderName(name, ""), depth + 1))
              }
            } else {
              val ext = extractSupportedExtension(name) ?: continue
              val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, childId)
              out.add(
                DeviceDocument(
                  uriKey = docUri.toString(),
                  displayName = name,
                  extension = ext,
                  folderName = folderLabel,
                  folderPath = readableTreePath,
                  sizeBytes = size,
                  lastModifiedMs = modMs,
                ),
              )
            }
          }
        }
      }
    }
    return out
  }

  private fun scanMediaStoreFallback(
    context: Context,
    cancelled: AtomicBoolean,
    maxFiles: Int,
  ): List<DeviceDocument> {
    val out = ArrayList<DeviceDocument>(32)
    val uri = MediaStore.Files.getContentUri("external")
    val cols = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
      arrayOf(
        MediaStore.Files.FileColumns._ID,
        MediaStore.Files.FileColumns.DISPLAY_NAME,
        MediaStore.Files.FileColumns.SIZE,
        MediaStore.Files.FileColumns.DATE_MODIFIED,
        MediaStore.Files.FileColumns.RELATIVE_PATH,
      )
    } else {
      @Suppress("DEPRECATION")
      arrayOf(
        MediaStore.Files.FileColumns._ID,
        MediaStore.Files.FileColumns.DISPLAY_NAME,
        MediaStore.Files.FileColumns.SIZE,
        MediaStore.Files.FileColumns.DATE_MODIFIED,
        MediaStore.Files.FileColumns.DATA,
      )
    }
    runCatching {
      context.contentResolver.query(
        uri,
        cols,
        "${MediaStore.Files.FileColumns.SIZE} > 0",
        null,
        "${MediaStore.Files.FileColumns.DATE_MODIFIED} DESC",
      )?.use { c ->
        val idCol = c.getColumnIndex(MediaStore.Files.FileColumns._ID)
        val nameCol = c.getColumnIndex(MediaStore.Files.FileColumns.DISPLAY_NAME)
        val sizeCol = c.getColumnIndex(MediaStore.Files.FileColumns.SIZE)
        val modCol = c.getColumnIndex(MediaStore.Files.FileColumns.DATE_MODIFIED)
        val pathCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
          c.getColumnIndex(MediaStore.Files.FileColumns.RELATIVE_PATH)
        } else {
          @Suppress("DEPRECATION")
          c.getColumnIndex(MediaStore.Files.FileColumns.DATA)
        }
        if (idCol < 0 || nameCol < 0) return@use
        while (c.moveToNext() && !cancelled.get() && out.size < maxFiles) {
          if (c.isNull(idCol) || c.isNull(nameCol)) continue
          val id = c.getLong(idCol)
          val name = c.getString(nameCol) ?: continue
          if (name.startsWith(".")) continue
          val ext = extractSupportedExtension(name) ?: continue
          val size = if (sizeCol >= 0 && !c.isNull(sizeCol)) c.getLong(sizeCol).coerceAtLeast(0L) else 0L
          val modSec = if (modCol >= 0 && !c.isNull(modCol)) c.getLong(modCol).coerceAtLeast(0L) else 0L
          val rawColPath = if (pathCol >= 0 && !c.isNull(pathCol)) c.getString(pathCol) ?: "" else ""
          val folderDir = extractMediaStoreFolderPath(rawColPath, isRelativePathColumn = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
          val itemUri = ContentUris.withAppendedId(uri, id)
          out.add(
            DeviceDocument(
              uriKey = itemUri.toString(),
              displayName = name,
              extension = ext,
              folderName = friendlyFolderName(folderDir, ""),
              folderPath = folderDir,
              sizeBytes = size,
              lastModifiedMs = modSec * 1000L,
            ),
          )
        }
      }
    }
    return out
  }

  internal fun extractMediaStoreFolderPath(rawPath: String, isRelativePathColumn: Boolean): String {
    val norm = rawPath.replace('\\', '/').trimEnd('/')
    if (norm.isEmpty()) return ""
    return if (isRelativePathColumn) norm else norm.substringBeforeLast('/', "")
  }

  internal fun extractSupportedExtension(fileName: String): String? {
    val dot = fileName.lastIndexOf('.')
    if (dot <= 0 || dot >= fileName.length - 1) return null
    val ext = fileName.substring(dot + 1).lowercase(Locale.ROOT)
    return if (ext in SUPPORTED_EXTENSIONS) ext else null
  }

  /**
   * Skips hidden/system/app-private directories (`Android/data`, `Android/obb`, caches, thumbnails)
   * while explicitly ALLOWING `Android/media` so WhatsApp & Telegram documents are discovered.
   */
  internal fun shouldSkipDirectory(dirName: String, relPathLower: String): Boolean {
    val low = dirName.lowercase(Locale.ROOT)
    if (low.startsWith(".") || low in SKIPPED_DIR_NAMES) return true
    if (relPathLower == "android/data" || relPathLower.startsWith("android/data/")) return true
    if (relPathLower == "android/obb" || relPathLower.startsWith("android/obb/")) return true
    if (relPathLower == "android/obj" || relPathLower.startsWith("android/obj/")) return true
    return false
  }

  /** Maps raw Android storage paths to concise, readable folder names (e.g. WhatsApp, Telegram, Downloads). */
  private val STORAGE_ROOT_PREFIX_REGEX = Regex("^(?:storage/emulated/\\d+|sdcard)(?:/|$)", RegexOption.IGNORE_CASE)

  internal fun friendlyFolderName(parentPath: String, rootPath: String): String {
    val cleanParent = parentPath.replace('\\', '/').trimEnd('/')
    val cleanRoot = rootPath.replace('\\', '/').trimEnd('/')
    val rawRel = if (cleanRoot.isNotEmpty() && cleanParent.startsWith(cleanRoot)) {
      cleanParent.removePrefix(cleanRoot).trimStart('/')
    } else {
      cleanParent.trimStart('/')
    }
    val rel = if (cleanRoot.isEmpty()) {
      rawRel.replaceFirst(STORAGE_ROOT_PREFIX_REGEX, "").trimStart('/')
    } else {
      rawRel
    }
    if (rel.isEmpty()) return "Internal Storage"
    val low = rel.lowercase(Locale.ROOT)
    return when {
      low.contains("whatsapp") -> "WhatsApp"
      low.contains("telegram") -> "Telegram"
      low == "download" || low == "downloads" || low.startsWith("download/") -> {
        val sub = rel.substringAfter('/', "")
        if (sub.isEmpty()) "Downloads" else sub.substringAfterLast('/')
      }
      low == "documents" || low == "document" -> "Documents"
      else -> rel.substringAfterLast('/').ifBlank { "Storage" }
    }
  }

  internal fun friendlySafFolderName(docId: String): String {
    val path = docId.substringAfter(':', docId).trim('/')
    return if (path.isEmpty()) "Linked Folder" else friendlyFolderName(path, "")
  }

  /** Returns top folders sorted by file count descending (then alphabetically). */
  internal fun extractFolderCounts(docs: List<DeviceDocument>): List<Pair<String, Int>> {
    if (docs.isEmpty()) return emptyList()
    val counts = HashMap<String, Int>()
    for (d in docs) {
      counts[d.folderName] = (counts[d.folderName] ?: 0) + 1
    }
    return counts.entries
      .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key.lowercase(Locale.ROOT) })
      .map { it.key to it.value }
  }

  /** Pure filter + sort pipeline for the Files tab (supports category, folder, search query, and sort order). */
  internal fun filterAndSort(
    docs: List<DeviceDocument>,
    categoryFilter: FolderCategory?,
    folderFilter: String?,
    query: String,
    sort: DeviceSortOrder,
  ): List<DeviceDocument> {
    val q = query.trim()
    val filtered = docs.filter { doc ->
      val okCat = categoryFilter == null || FolderCategory.fromExtension(doc.extension) == categoryFilter
      val okFolder = folderFilter == null || doc.folderName.equals(folderFilter, ignoreCase = true)
      val okQuery = q.isEmpty() ||
        doc.displayName.contains(q, ignoreCase = true) ||
        doc.extension.contains(q, ignoreCase = true) ||
        doc.folderName.contains(q, ignoreCase = true)
      okCat && okFolder && okQuery
    }
    return when (sort) {
      DeviceSortOrder.NEWEST -> filtered.sortedByDescending { it.lastModifiedMs }
      DeviceSortOrder.NAME -> filtered.sortedBy { it.displayName.lowercase(Locale.ROOT) }
      DeviceSortOrder.SIZE -> filtered.sortedByDescending { it.sizeBytes }
    }
  }
}
