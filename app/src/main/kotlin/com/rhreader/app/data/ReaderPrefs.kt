package com.rhreader.app.data

import android.content.Context
import android.content.SharedPreferences
import com.rhreader.app.ReadingMode
import java.io.File
import java.util.Locale

enum class LibraryTheme {
  SYSTEM,
  PAPER,
  ESPRESSO,
}

enum class PdfLayoutDefault {
  CONTINUOUS,
  SINGLE_PAGE,
}

/**
 * Single immutable user-preferences model loaded once at cold start.
 * Zero SharedPreferences reads occur inside rendering hot paths.
 */
data class ReaderPrefs(
  val libraryTheme: LibraryTheme = LibraryTheme.SYSTEM,
  val defaultReadingMode: ReadingMode = ReadingMode.WHITE,
  val autoDarkAtNight: Boolean = false,
  val defaultPdfLayout: PdfLayoutDefault = PdfLayoutDefault.CONTINUOUS,
  val paperAutoTrim: Boolean = true,
  val keepScreenAwake: Boolean = false,
  val hapticFeedback: Boolean = true,
  val officeTextScale: Int = DEFAULT_OFFICE_TEXT_SCALE,
  val recentLimit: Int = ALL_RECENT_LIMIT,
  val linkedFolderUris: Set<String> = emptySet(),
) {
  /** Resolves the initial reading mode for newly opened documents (saved per-file mode takes precedence). */
  fun resolveInitialReadingMode(isSystemNight: Boolean): ReadingMode =
    if (autoDarkAtNight && isSystemNight) ReadingMode.DARK else defaultReadingMode

  /** Resolves whether the Home library uses Dark Espresso (`true`) or Natural Paper (`false`). */
  fun resolveLibraryDark(isSystemNight: Boolean): Boolean =
    when (libraryTheme) {
      LibraryTheme.SYSTEM -> isSystemNight
      LibraryTheme.PAPER -> false
      LibraryTheme.ESPRESSO -> true
    }

  /** SQLite trim cap: positive integer for bounded recents, or 0 for unlimited. */
  val maxSavedFilesForDb: Int
    get() = if (recentLimit <= 0) 0 else recentLimit

  fun sanitized(): ReaderPrefs =
    copy(
      officeTextScale = sanitizeOfficeTextScale(officeTextScale),
      recentLimit = normalizeRecentLimit(recentLimit),
    )

  companion object {
    const val ALL_RECENT_LIMIT = -1
    const val DEFAULT_OFFICE_TEXT_SCALE = 100
    val VALID_OFFICE_TEXT_SCALES = intArrayOf(90, 100, 115, 130)
    val VALID_RECENT_LIMITS = intArrayOf(5, 10, 20, 50, ALL_RECENT_LIMIT)

    fun sanitizeOfficeTextScale(raw: Int): Int =
      if (raw in VALID_OFFICE_TEXT_SCALES) raw else DEFAULT_OFFICE_TEXT_SCALE

    fun normalizeRecentLimit(raw: Int): Int =
      when {
        raw <= 0 -> ALL_RECENT_LIMIT
        raw in VALID_RECENT_LIMITS -> raw
        else -> ALL_RECENT_LIMIT
      }
  }
}

internal interface PrefEditor {
  fun putString(key: String, value: String)
  fun putInt(key: String, value: Int)
  fun putBoolean(key: String, value: Boolean)
  fun putStringSet(key: String, values: Set<String>)
}

internal interface PrefStore {
  fun contains(key: String): Boolean
  fun getBoolean(key: String, defaultValue: Boolean): Boolean
  fun getInt(key: String, defaultValue: Int): Int
  fun getString(key: String, defaultValue: String?): String?
  fun getStringSet(key: String): Set<String>
  fun edit(block: PrefEditor.() -> Unit)
}

private class AndroidPrefStore(
  private val prefs: SharedPreferences,
) : PrefStore {
  override fun contains(key: String): Boolean = prefs.contains(key)
  override fun getBoolean(key: String, defaultValue: Boolean): Boolean = prefs.getBoolean(key, defaultValue)
  override fun getInt(key: String, defaultValue: Int): Int = prefs.getInt(key, defaultValue)
  override fun getString(key: String, defaultValue: String?): String? = prefs.getString(key, defaultValue)
  override fun getStringSet(key: String): Set<String> = prefs.getStringSet(key, emptySet())?.toSet() ?: emptySet()

  override fun edit(block: PrefEditor.() -> Unit) {
    val editor = prefs.edit()
    val wrapper = object : PrefEditor {
      override fun putString(key: String, value: String) {
        editor.putString(key, value)
      }

      override fun putInt(key: String, value: Int) {
        editor.putInt(key, value)
      }

      override fun putBoolean(key: String, value: Boolean) {
        editor.putBoolean(key, value)
      }

      override fun putStringSet(key: String, values: Set<String>) {
        editor.putStringSet(key, HashSet(values))
      }
    }
    wrapper.block()
    editor.apply()
  }
}

/** Pure-Kotlin in-memory PrefStore enabling fast JVM unit tests without Robolectric. */
internal class InMemoryPrefStore(
  initial: Map<String, Any> = emptyMap(),
) : PrefStore {
  private val map = HashMap<String, Any>(initial)

  override fun contains(key: String): Boolean = map.containsKey(key)
  override fun getBoolean(key: String, defaultValue: Boolean): Boolean = (map[key] as? Boolean) ?: defaultValue
  override fun getInt(key: String, defaultValue: Int): Int = (map[key] as? Int) ?: defaultValue
  override fun getString(key: String, defaultValue: String?): String? = (map[key] as? String) ?: defaultValue
  @Suppress("UNCHECKED_CAST")
  override fun getStringSet(key: String): Set<String> = (map[key] as? Set<String>)?.toSet() ?: emptySet()

  override fun edit(block: PrefEditor.() -> Unit) {
    val wrapper = object : PrefEditor {
      override fun putString(key: String, value: String) {
        map[key] = value
      }

      override fun putInt(key: String, value: Int) {
        map[key] = value
      }

      override fun putBoolean(key: String, value: Boolean) {
        map[key] = value
      }

      override fun putStringSet(key: String, values: Set<String>) {
        map[key] = values.toSet()
      }
    }
    wrapper.block()
  }
}

/**
 * Manages [ReaderPrefs] over SharedPreferences (`rh_reader_prefs`) with lossless v8.8 migration.
 */
class SettingsRepository internal constructor(
  private val store: PrefStore,
) {
  constructor(context: Context) : this(
    AndroidPrefStore(context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)),
  )

  @Volatile
  private var cachedPrefs: ReaderPrefs = loadFromStore()

  val current: ReaderPrefs
    get() = cachedPrefs

  fun update(transform: (ReaderPrefs) -> ReaderPrefs): ReaderPrefs {
    val next = transform(cachedPrefs).sanitized()
    if (next == cachedPrefs) return next
    cachedPrefs = next
    persist(next)
    return next
  }

  private fun loadFromStore(): ReaderPrefs {
    val libraryTheme = when {
      store.contains(KEY_LIBRARY_THEME) -> {
        val raw = store.getString(KEY_LIBRARY_THEME, null)
        runCatching { if (raw != null) LibraryTheme.valueOf(raw) else LibraryTheme.SYSTEM }
          .getOrDefault(LibraryTheme.SYSTEM)
      }
      store.contains(LEGACY_KEY_DARK_MODE) -> {
        // Lossless upgrade from v8.8 boolean `app_dark_mode` preference.
        if (store.getBoolean(LEGACY_KEY_DARK_MODE, false)) LibraryTheme.ESPRESSO else LibraryTheme.PAPER
      }
      else -> LibraryTheme.SYSTEM
    }

    val defaultMode = runCatching {
      val raw = store.getString(KEY_DEFAULT_READING_MODE, null)
      if (raw != null) ReadingMode.valueOf(raw) else ReadingMode.WHITE
    }.getOrDefault(ReadingMode.WHITE)

    val autoDarkAtNight = store.getBoolean(KEY_AUTO_DARK_AT_NIGHT, false)

    val defaultPdfLayout = runCatching {
      val raw = store.getString(KEY_DEFAULT_PDF_LAYOUT, null)
      if (raw != null) PdfLayoutDefault.valueOf(raw) else PdfLayoutDefault.CONTINUOUS
    }.getOrDefault(PdfLayoutDefault.CONTINUOUS)

    val paperAutoTrim = store.getBoolean(KEY_PAPER_AUTO_TRIM, true)
    val keepScreenAwake = store.getBoolean(KEY_KEEP_SCREEN_AWAKE, false)
    val hapticFeedback = store.getBoolean(KEY_HAPTIC_FEEDBACK, true)
    val officeTextScale = ReaderPrefs.sanitizeOfficeTextScale(
      store.getInt(KEY_OFFICE_TEXT_SCALE, ReaderPrefs.DEFAULT_OFFICE_TEXT_SCALE),
    )
    val recentLimit = ReaderPrefs.normalizeRecentLimit(
      store.getInt(KEY_MAX_SAVED_FILES, ReaderPrefs.ALL_RECENT_LIMIT),
    )
    val linkedFolderUris = store.getStringSet(KEY_LINKED_FOLDER_URIS)
      .asSequence()
      .filter { it.isNotBlank() }
      .take(16)
      .toSet()

    return ReaderPrefs(
      libraryTheme = libraryTheme,
      defaultReadingMode = defaultMode,
      autoDarkAtNight = autoDarkAtNight,
      defaultPdfLayout = defaultPdfLayout,
      paperAutoTrim = paperAutoTrim,
      keepScreenAwake = keepScreenAwake,
      hapticFeedback = hapticFeedback,
      officeTextScale = officeTextScale,
      recentLimit = recentLimit,
      linkedFolderUris = linkedFolderUris,
    )
  }

  private fun persist(prefs: ReaderPrefs) {
    store.edit {
      putString(KEY_LIBRARY_THEME, prefs.libraryTheme.name)
      putString(KEY_DEFAULT_READING_MODE, prefs.defaultReadingMode.name)
      putBoolean(KEY_AUTO_DARK_AT_NIGHT, prefs.autoDarkAtNight)
      putString(KEY_DEFAULT_PDF_LAYOUT, prefs.defaultPdfLayout.name)
      putBoolean(KEY_PAPER_AUTO_TRIM, prefs.paperAutoTrim)
      putBoolean(KEY_KEEP_SCREEN_AWAKE, prefs.keepScreenAwake)
      putBoolean(KEY_HAPTIC_FEEDBACK, prefs.hapticFeedback)
      putInt(KEY_OFFICE_TEXT_SCALE, prefs.officeTextScale)
      putInt(KEY_MAX_SAVED_FILES, prefs.recentLimit)
      putStringSet(KEY_LINKED_FOLDER_URIS, prefs.linkedFolderUris)
    }
  }

  companion object {
    const val PREFS_NAME = "rh_reader_prefs"
    const val KEY_MAX_SAVED_FILES = "max_saved_files"
    const val LEGACY_KEY_DARK_MODE = "app_dark_mode"
    const val KEY_LIBRARY_THEME = "library_theme"
    const val KEY_DEFAULT_READING_MODE = "default_reading_mode"
    const val KEY_AUTO_DARK_AT_NIGHT = "auto_dark_at_night"
    const val KEY_DEFAULT_PDF_LAYOUT = "default_pdf_layout"
    const val KEY_PAPER_AUTO_TRIM = "paper_auto_trim"
    const val KEY_KEEP_SCREEN_AWAKE = "keep_screen_awake"
    const val KEY_HAPTIC_FEEDBACK = "haptic_feedback"
    const val KEY_OFFICE_TEXT_SCALE = "office_text_scale"
    const val KEY_LINKED_FOLDER_URIS = "linked_folder_uris"
  }
}

/**
 * Pure File-based helper for calculating and clearing RH-Reader's cover thumbnail & temp stream caches.
 * Never touches SQLite databases, starred records, or user preferences.
 */
internal object CacheStorageHelper {
  const val THUMB_DIR_NAME = "rh_thumbs"

  fun computeCoverAndTempBytes(cacheDir: File): Long {
    var total = 0L
    val thumbDir = File(cacheDir, THUMB_DIR_NAME)
    if (thumbDir.isDirectory) {
      thumbDir.listFiles()?.forEach { f ->
        if (f.isFile) total += f.length().coerceAtLeast(0L)
      }
    }
    if (cacheDir.isDirectory) {
      cacheDir.listFiles()?.forEach { f ->
        if (f.isFile && (f.name.startsWith("rh_pdf_") || f.name.startsWith("rh_doc_"))) {
          total += f.length().coerceAtLeast(0L)
        }
      }
    }
    return total
  }

  fun clearCoverAndTempCache(cacheDir: File): Long {
    var freed = 0L
    val thumbDir = File(cacheDir, THUMB_DIR_NAME)
    if (thumbDir.isDirectory) {
      thumbDir.listFiles()?.forEach { f ->
        if (f.isFile) {
          val sz = f.length().coerceAtLeast(0L)
          if (runCatching { f.delete() }.getOrDefault(false)) {
            freed += sz
          }
        }
      }
    }
    if (cacheDir.isDirectory) {
      cacheDir.listFiles()?.forEach { f ->
        if (f.isFile && (f.name.startsWith("rh_pdf_") || f.name.startsWith("rh_doc_"))) {
          val sz = f.length().coerceAtLeast(0L)
          if (runCatching { f.delete() }.getOrDefault(false)) {
            freed += sz
          }
        }
      }
    }
    return freed
  }

  fun formatByteSize(bytes: Long): String {
    val safe = bytes.coerceAtLeast(0L)
    if (safe < 1024L) return "$safe B"
    val kb = safe / 1024.0
    if (kb < 1024.0) return String.format(Locale.US, "%.1f KB", kb)
    val mb = kb / 1024.0
    if (mb < 1024.0) return String.format(Locale.US, "%.1f MB", mb)
    val gb = mb / 1024.0
    return String.format(Locale.US, "%.2f GB", gb)
  }
}

/**
 * Centralized app version, attribution, and diagnostic-report formatting helpers.
 * Keeps Settings About card, Engine Diagnostics sheet, and unit tests strictly in sync.
 */
internal object AppBuildInfo {
  const val APP_NAME = "RH-Reader"
  const val VERSION_NAME = "18.8"
  const val VERSION_CODE = 103
  const val CREATOR = "Jasim Ashabja"
  const val LICENSE_NAME = "MIT License"
  const val COPYRIGHT_YEAR = "2026"

  val versionDisplay: String = "v$VERSION_NAME"
  val versionBuildDisplay: String = "v$VERSION_NAME ($VERSION_CODE)"

  fun formatEngineSummary(primaryAbi: String, nativeKernelReady: Boolean): String {
    val abi = primaryAbi.trim().ifBlank { "arm64-v8a" }
    val kernel = if (nativeKernelReady) "C11 NEON" else "Kotlin Engine"
    return "$abi · $kernel · 16 KB ELF"
  }

  fun formatShortCertFingerprint(sha256Bytes: ByteArray): String {
    if (sha256Bytes.size < 8) return "Signed"
    val hex = CharArray(sha256Bytes.size * 2)
    val digits = "0123456789ABCDEF"
    for (i in sha256Bytes.indices) {
      val v = sha256Bytes[i].toInt() and 0xFF
      hex[i * 2] = digits[v ushr 4]
      hex[i * 2 + 1] = digits[v and 0x0F]
    }
    val head = "${hex[0]}${hex[1]}:${hex[2]}${hex[3]}:${hex[4]}${hex[5]}"
    val n = hex.size
    val tail = "${hex[n - 6]}${hex[n - 5]}:${hex[n - 4]}${hex[n - 3]}:${hex[n - 2]}${hex[n - 1]}"
    return "SHA-256 $head…$tail"
  }

  fun formatDiagnosticReport(rows: List<Pair<String, String>>): String =
    buildString {
      append(APP_NAME).append(' ').append(versionBuildDisplay).append('\n')
      for ((k, v) in rows) {
        append(k).append(": ").append(v).append('\n')
      }
    }.trimEnd()
}
