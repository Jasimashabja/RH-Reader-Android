package com.rhreader.app.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.Handler
import android.os.Looper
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
    /** null = automatically follow default mode; true/false = manual override. */
    val themeOverride: Boolean? = null,
    val pinned: Boolean = false,
    /** Sorted distinct 0-based bookmarked page indices for this document. */
    val bookmarks: List<Int> = emptyList(),
)

/**
 * Process-wide singleton persisting reading position, zoom, pins, bookmarks, and recents in WAL-enabled SQLite.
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
                val existingPinned = getPinnedFlag(state.uriKey)
                upsertState(state.copy(pinned = state.pinned || existingPinned))
                if (maxSavedFiles > 0) trimToLimit(maxSavedFiles)
            }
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

    fun enqueueTrimToLimit(maxSavedFiles: Int, onDone: () -> Unit = {}) {
        dbExecutor.execute {
            runCatching {
                if (maxSavedFiles > 0) trimToLimit(maxSavedFiles)
            }
            mainHandler.post(onDone)
        }
    }

    /** Trims unpinned history to [maxSavedFiles] while always preserving pinned documents. */
    fun trimToLimit(maxSavedFiles: Int) {
        if (maxSavedFiles <= 0) return
        writableDatabase.execSQL(
            """
            DELETE FROM document_state
            WHERE pinned = 0 AND uri_key NOT IN (
                SELECT uri_key FROM document_state
                WHERE pinned = 0
                ORDER BY last_opened_ms DESC
                LIMIT ?
            )
            """.trimIndent(),
            arrayOf(maxSavedFiles.toString()),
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

    fun clearAllAsync(onDone: (() -> Unit)? = null) {
        dbExecutor.execute {
            runCatching { clearAll() }
            if (onDone != null) mainHandler.post(onDone)
        }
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
        val overrideInt = when (state.themeOverride) {
            null -> -1
            false -> 0
            true -> 1
        }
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
            put("theme_override", overrideInt)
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

    fun clearAll() {
        writableDatabase.delete("document_state", null, null)
    }

    private fun readRow(c: Cursor): SavedDocumentState {
        val themeOverride = when (c.getInt(10)) {
            0 -> false
            1 -> true
            else -> null
        }
        return SavedDocumentState(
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
            themeOverride = themeOverride,
            pinned = c.getInt(11) != 0,
            bookmarks = parseBookmarks(c.getString(12)),
        )
    }

    companion object {
        private const val DB_NAME = "rh_reader.db"
        private const val DB_VERSION = 4

        @Volatile
        private var instance: ReaderDatabase? = null

        fun getInstance(context: Context): ReaderDatabase =
            instance ?: synchronized(this) {
                instance ?: ReaderDatabase(context.applicationContext).also { instance = it }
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
