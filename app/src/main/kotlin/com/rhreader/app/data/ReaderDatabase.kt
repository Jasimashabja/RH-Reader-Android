package com.rhreader.app.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.Handler
import android.os.Looper
import com.rhreader.app.ReadingMode
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.Future

data class SavedDocumentState(
    val uriKey: String,
    val displayName: String,
    val extension: String,
    val pageIndex: Int,
    val totalPages: Int,
    val scrollY: Int,
    val zoom: Float,
    val darkMode: Boolean,
    val singlePageMode: Boolean,
    val lastOpenedMs: Long,
    /** null = follow app default; otherwise per-document saved reading mode (WHITE/DARK/PAPER). */
    val savedReadingMode: ReadingMode? = null,
    val pinned: Boolean = false,
    /** Sorted distinct 0-based bookmarked page indices for this document. */
    val bookmarks: List<Int> = emptyList(),
)

data class LibraryDbStats(
    val recentCount: Int = 0,
    val unpinnedCount: Int = 0,
    val starredCount: Int = 0,
    val bookmarkCount: Int = 0,
    val schemaVersion: Int = 4,
)

/**
 * Process-wide singleton persisting reading position, zoom, pins, bookmarks, and recents in WAL-enabled SQLite v4.
 * All async operations execute strictly FIFO on a single background thread so exiting a document
 * always commits before Home queries recents.
 */
class ReaderDatabase private constructor(context: Context) : SQLiteOpenHelper(
    context.applicationContext,
    DB_NAME,
    null,
    DB_VERSION,
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val dbExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "rh-db").apply { isDaemon = true }
    }

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.enableWriteAheadLogging()
        db.execSQL("PRAGMA synchronous = NORMAL")
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS document_state (
                uri_key TEXT PRIMARY KEY,
                display_name TEXT NOT NULL,
                extension TEXT NOT NULL,
                page_index INTEGER NOT NULL DEFAULT 0,
                total_pages INTEGER NOT NULL DEFAULT 0,
                scroll_y INTEGER NOT NULL DEFAULT 0,
                zoom REAL NOT NULL DEFAULT 1.0,
                dark_mode INTEGER NOT NULL DEFAULT 0,
                single_page INTEGER NOT NULL DEFAULT 0,
                last_opened_ms INTEGER NOT NULL DEFAULT 0,
                theme_override INTEGER NOT NULL DEFAULT -1,
                pinned INTEGER NOT NULL DEFAULT 0,
                bookmarks_csv TEXT NOT NULL DEFAULT ''
            )
            """.trimIndent(),
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS idx_document_last_opened ON document_state(pinned DESC, last_opened_ms DESC)",
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            runCatching {
                db.execSQL("ALTER TABLE document_state ADD COLUMN theme_override INTEGER NOT NULL DEFAULT -1")
            }
        }
        if (oldVersion < 3) {
            runCatching {
                db.execSQL("ALTER TABLE document_state ADD COLUMN pinned INTEGER NOT NULL DEFAULT 0")
            }
            runCatching {
                db.execSQL("DROP INDEX IF EXISTS idx_document_last_opened")
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS idx_document_last_opened ON document_state(pinned DESC, last_opened_ms DESC)",
                )
            }
        }
        if (oldVersion < 4) {
            runCatching {
                db.execSQL("ALTER TABLE document_state ADD COLUMN bookmarks_csv TEXT NOT NULL DEFAULT ''")
            }
        }
    }

    /** Submits a FIFO read so document opening can run in parallel with native file loading. */
    fun submitGetState(uriKey: String): Future<SavedDocumentState?> =
        dbExecutor.submit(Callable { runCatching { getState(uriKey) }.getOrNull() })

    fun enqueueUpsert(state: SavedDocumentState, maxSavedFiles: Int = 0) {
        dbExecutor.execute {
            runCatching {
                val db = writableDatabase
                db.beginTransaction()
                try {
                    val existingPinned = getPinnedFlag(state.uriKey)
                    upsertState(state.copy(pinned = state.pinned || existingPinned))
                    if (maxSavedFiles > 0) trimToLimit(maxSavedFiles)
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
            }
        }
    }

    /**
     * Toggles [pinned] for a device document without ever wiping saved reading progress, zoom, mode, or bookmarks.
     * Updates only the `pinned` column if the row already exists; inserts a fresh pinned row only when absent and [pinned] is true.
     */
    fun setOrInsertPinnedAsync(
        uriKey: String,
        displayName: String,
        extension: String,
        pinned: Boolean,
        maxSavedFiles: Int = 0,
        onDone: (() -> Unit)? = null,
    ) {
        dbExecutor.execute {
            runCatching {
                val db = writableDatabase
                db.beginTransaction()
                try {
                    val cv = ContentValues(1).apply { put("pinned", if (pinned) 1 else 0) }
                    val updated = db.update("document_state", cv, "uri_key = ?", arrayOf(uriKey))
                    if (updated == 0 && pinned) {
                        upsertState(
                            SavedDocumentState(
                                uriKey = uriKey,
                                displayName = displayName,
                                extension = extension,
                                pageIndex = 0,
                                totalPages = 0,
                                scrollY = 0,
                                zoom = 1f,
                                darkMode = false,
                                singlePageMode = false,
                                lastOpenedMs = System.currentTimeMillis(),
                                pinned = true,
                            ),
                        )
                        if (maxSavedFiles > 0) trimToLimit(maxSavedFiles)
                    }
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
            }
            if (onDone != null) mainHandler.post(onDone)
        }
    }

    fun setPinnedBatchAsync(uriKeys: List<String>, pinned: Boolean, onDone: (() -> Unit)? = null) {
        if (uriKeys.isEmpty()) {
            if (onDone != null) mainHandler.post(onDone)
            return
        }
        dbExecutor.execute {
            runCatching {
                val db = writableDatabase
                val cv = ContentValues(1).apply { put("pinned", if (pinned) 1 else 0) }
                db.beginTransaction()
                try {
                    for (key in uriKeys) {
                        db.update("document_state", cv, "uri_key = ?", arrayOf(key))
                    }
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
            }
            if (onDone != null) mainHandler.post(onDone)
        }
    }

    fun enqueueUpsertBatch(states: List<SavedDocumentState>, maxSavedFiles: Int = 0, onDone: (() -> Unit)? = null) {
        if (states.isEmpty()) {
            if (onDone != null) mainHandler.post(onDone)
            return
        }
        dbExecutor.execute {
            runCatching {
                val db = writableDatabase
                db.beginTransaction()
                try {
                    for (state in states) {
                        val existingPinned = getPinnedFlag(state.uriKey)
                        upsertState(state.copy(pinned = state.pinned || existingPinned))
                    }
                    if (maxSavedFiles > 0) trimToLimit(maxSavedFiles)
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
            }
            if (onDone != null) mainHandler.post(onDone)
        }
    }

    fun enqueueTrimToLimit(maxSavedFiles: Int, onDone: (Int) -> Unit = {}) {
        dbExecutor.execute {
            val removed = runCatching {
                if (maxSavedFiles > 0) trimToLimit(maxSavedFiles) else 0
            }.getOrDefault(0)
            mainHandler.post { onDone(removed) }
        }
    }

    /** Trims unpinned history to [maxSavedFiles] while always preserving pinned/starred documents and bookmarks. */
    fun trimToLimit(maxSavedFiles: Int): Int {
        if (maxSavedFiles <= 0) return 0
        return writableDatabase.delete(
            "document_state",
            """
            pinned = 0 AND uri_key NOT IN (
                SELECT uri_key FROM document_state
                WHERE pinned = 0
                ORDER BY last_opened_ms DESC
                LIMIT ?
            )
            """.trimIndent(),
            arrayOf(maxSavedFiles.toString()),
        )
    }

    fun getLibraryStatsAsync(onResult: (LibraryDbStats) -> Unit) {
        dbExecutor.execute {
            val stats = runCatching { getLibraryStats() }.getOrDefault(LibraryDbStats())
            mainHandler.post { onResult(stats) }
        }
    }

    fun getLibraryStats(): LibraryDbStats {
        var total = 0
        var starred = 0
        var bookmarks = 0
        readableDatabase.rawQuery(
            "SELECT pinned, bookmarks_csv FROM document_state",
            null,
        ).use { c ->
            while (c.moveToNext()) {
                total++
                if (c.getInt(0) != 0) starred++
                bookmarks += countBookmarksFast(c.getString(1))
            }
        }
        return LibraryDbStats(
            recentCount = total,
            unpinnedCount = (total - starred).coerceAtLeast(0),
            starredCount = starred,
            bookmarkCount = bookmarks,
            schemaVersion = DB_VERSION,
        )
    }

    fun listRecentDocumentsAsync(limit: Int = 200, onResult: (List<SavedDocumentState>) -> Unit) {
        dbExecutor.execute {
            val list = runCatching { listRecentDocuments(limit) }.getOrDefault(emptyList())
            mainHandler.post { onResult(list) }
        }
    }

    fun deleteStateAsync(uriKey: String, onDone: (() -> Unit)? = null) {
        dbExecutor.execute {
            runCatching { deleteState(uriKey) }
            if (onDone != null) mainHandler.post(onDone)
        }
    }

    fun deleteStatesBatchAsync(uriKeys: List<String>, onDone: (() -> Unit)? = null) {
        if (uriKeys.isEmpty()) {
            if (onDone != null) mainHandler.post(onDone)
            return
        }
        dbExecutor.execute {
            runCatching {
                val db = writableDatabase
                db.beginTransaction()
                try {
                    for (key in uriKeys) {
                        db.delete("document_state", "uri_key = ?", arrayOf(key))
                    }
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
            }
            if (onDone != null) mainHandler.post(onDone)
        }
    }

    fun clearHistoryAsync(includeStarred: Boolean, onDone: (Int) -> Unit = {}) {
        dbExecutor.execute {
            val removed = runCatching { clearHistory(includeStarred) }.getOrDefault(0)
            mainHandler.post { onDone(removed) }
        }
    }

    /**
     * Clears reading history. When [includeStarred] is false, deletes only non-starred entries
     * so starred documents and their bookmarks remain intact.
     */
    fun clearHistory(includeStarred: Boolean): Int =
        if (includeStarred) {
            writableDatabase.delete("document_state", null, null)
        } else {
            writableDatabase.delete("document_state", "pinned = 0", null)
        }

    private fun getPinnedFlag(uriKey: String): Boolean {
        readableDatabase.rawQuery(
            "SELECT pinned FROM document_state WHERE uri_key = ? LIMIT 1",
            arrayOf(uriKey),
        ).use { c ->
            return c.moveToFirst() && c.getInt(0) != 0
        }
    }

    fun getState(uriKey: String): SavedDocumentState? {
        readableDatabase.rawQuery(
            """
            SELECT uri_key, display_name, extension, page_index, total_pages,
                   scroll_y, zoom, dark_mode, single_page, last_opened_ms, theme_override, pinned, bookmarks_csv
            FROM document_state WHERE uri_key = ? LIMIT 1
            """.trimIndent(),
            arrayOf(uriKey),
        ).use { c ->
            if (!c.moveToFirst()) return null
            return readRow(c)
        }
    }

    fun upsertState(state: SavedDocumentState) {
        val modeCode = encodeReadingMode(state.savedReadingMode)
        val cv = ContentValues(13).apply {
            put("uri_key", state.uriKey)
            put("display_name", state.displayName)
            put("extension", state.extension)
            put("page_index", state.pageIndex)
            put("total_pages", state.totalPages)
            put("scroll_y", state.scrollY)
            put("zoom", state.zoom)
            put("dark_mode", if (state.darkMode) 1 else 0)
            put("single_page", if (state.singlePageMode) 1 else 0)
            put("last_opened_ms", state.lastOpenedMs)
            put("theme_override", modeCode)
            put("pinned", if (state.pinned) 1 else 0)
            put("bookmarks_csv", serializeBookmarks(state.bookmarks))
        }
        writableDatabase.insertWithOnConflict(
            "document_state",
            null,
            cv,
            SQLiteDatabase.CONFLICT_REPLACE,
        )
    }

    fun listRecentDocuments(limit: Int = 200): List<SavedDocumentState> {
        val result = ArrayList<SavedDocumentState>()
        readableDatabase.rawQuery(
            """
            SELECT uri_key, display_name, extension, page_index, total_pages,
                   scroll_y, zoom, dark_mode, single_page, last_opened_ms, theme_override, pinned, bookmarks_csv
            FROM document_state
            ORDER BY pinned DESC, last_opened_ms DESC
            LIMIT ?
            """.trimIndent(),
            arrayOf(limit.toString()),
        ).use { c ->
            while (c.moveToNext()) {
                result.add(readRow(c))
            }
        }
        return result
    }

    fun deleteState(uriKey: String) {
        writableDatabase.delete("document_state", "uri_key = ?", arrayOf(uriKey))
    }

    private fun readRow(c: Cursor): SavedDocumentState =
        SavedDocumentState(
            uriKey = c.getString(0) ?: "",
            displayName = c.getString(1) ?: "Document",
            extension = c.getString(2) ?: "pdf",
            pageIndex = c.getInt(3).coerceAtLeast(0),
            totalPages = c.getInt(4).coerceAtLeast(0),
            scrollY = c.getInt(5).coerceAtLeast(0),
            zoom = c.getFloat(6).let { if (it.isFinite()) it.coerceIn(1f, 4.5f) else 1f },
            darkMode = c.getInt(7) != 0,
            singlePageMode = c.getInt(8) != 0,
            lastOpenedMs = c.getLong(9),
            savedReadingMode = decodeReadingMode(c.getInt(10)),
            pinned = c.getInt(11) != 0,
            bookmarks = parseBookmarks(c.getString(12)),
        )

    companion object {
        private const val DB_NAME = "rh_reader.db"
        const val DB_VERSION = 4

        @Volatile
        private var instance: ReaderDatabase? = null

        fun getInstance(context: Context): ReaderDatabase =
            instance ?: synchronized(this) {
                instance ?: ReaderDatabase(context.applicationContext).also { instance = it }
            }

        internal fun encodeReadingMode(mode: ReadingMode?): Int =
            when (mode) {
                ReadingMode.WHITE -> 0
                ReadingMode.DARK -> 1
                ReadingMode.PAPER -> 2
                null -> -1
            }

        internal fun decodeReadingMode(code: Int): ReadingMode? =
            when (code) {
                0 -> ReadingMode.WHITE
                1 -> ReadingMode.DARK
                2 -> ReadingMode.PAPER
                else -> null
            }

        /**
         * Pure-Kotlin reference implementation of the SQLite `trimToLimit` rule:
         * keeps all pinned/starred items (with their bookmarks intact) and the newest [maxUnpinned] unpinned items.
         */
        internal fun pruneRecentsPreservingStarred(
            items: List<SavedDocumentState>,
            maxUnpinned: Int,
        ): Pair<List<SavedDocumentState>, Int> {
            if (maxUnpinned <= 0) return items to 0
            val pinned = items.filter { it.pinned }
            val unpinnedSorted = items.filter { !it.pinned }.sortedByDescending { it.lastOpenedMs }
            val keptUnpinned = unpinnedSorted.take(maxUnpinned)
            val removedCount = (unpinnedSorted.size - keptUnpinned.size).coerceAtLeast(0)
            val combined = (pinned + keptUnpinned).sortedWith(
                compareByDescending<SavedDocumentState> { it.pinned }.thenByDescending { it.lastOpenedMs },
            )
            return combined to removedCount
        }

        internal fun countBookmarksFast(csv: String?): Int {
            if (csv.isNullOrBlank()) return 0
            var count = 0
            var inToken = false
            for (ch in csv) {
                if (ch in '0'..'9') {
                    if (!inToken) {
                        inToken = true
                        count++
                    }
                } else if (ch == ',') {
                    inToken = false
                }
            }
            return count
        }

        internal fun serializeBookmarks(pages: List<Int>): String =
            pages.asSequence()
                .filter { it >= 0 }
                .distinct()
                .sorted()
                .take(64)
                .joinToString(",")

        internal fun parseBookmarks(csv: String?): List<Int> {
            if (csv.isNullOrBlank()) return emptyList()
            val out = ArrayList<Int>()
            for (part in csv.split(',')) {
                val n = part.trim().toIntOrNull()
                if (n != null && n >= 0) out.add(n)
            }
            return out.distinct().sorted()
        }
    }
}
