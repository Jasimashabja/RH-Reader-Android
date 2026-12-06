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
    /** null = automatically follow phone system dark/light mode; true/false = manual override. */
    val themeOverride: Boolean? = null,
)

/**
 * Process-wide singleton persisting reading position, zoom, and recents in WAL-enabled SQLite.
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
                theme_override INTEGER NOT NULL DEFAULT -1
            )
            """.trimIndent(),
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS idx_document_last_opened ON document_state(last_opened_ms DESC)",
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            runCatching {
                db.execSQL("ALTER TABLE document_state ADD COLUMN theme_override INTEGER NOT NULL DEFAULT -1")
            }
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS idx_document_last_opened ON document_state(last_opened_ms DESC)",
            )
        }
    }

    /** Submits a FIFO read so document opening can run in parallel with native file loading. */
    fun submitGetState(uriKey: String): Future<SavedDocumentState?> =
        dbExecutor.submit(Callable { runCatching { getState(uriKey) }.getOrNull() })

    fun enqueueUpsert(state: SavedDocumentState) {
        dbExecutor.execute { runCatching { upsertState(state) } }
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

    fun clearAllAsync(onDone: (() -> Unit)? = null) {
        dbExecutor.execute {
            runCatching { clearAll() }
            if (onDone != null) mainHandler.post(onDone)
        }
    }

    fun getState(uriKey: String): SavedDocumentState? {
        readableDatabase.rawQuery(
            """
            SELECT uri_key, display_name, extension, page_index, total_pages,
                   scroll_y, zoom, dark_mode, single_page, last_opened_ms, theme_override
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
        val cv = ContentValues(11).apply {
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
                   scroll_y, zoom, dark_mode, single_page, last_opened_ms, theme_override
            FROM document_state ORDER BY last_opened_ms DESC LIMIT ?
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
            uriKey = c.getString(0),
            displayName = c.getString(1),
            extension = c.getString(2),
            pageIndex = c.getInt(3),
            totalPages = c.getInt(4),
            scrollY = c.getInt(5),
            zoom = c.getFloat(6).coerceAtLeast(1f),
            darkMode = c.getInt(7) != 0,
            singlePageMode = c.getInt(8) != 0,
            lastOpenedMs = c.getLong(9),
            themeOverride = themeOverride,
        )
    }

    companion object {
        private const val DB_NAME = "rh_reader.db"
        private const val DB_VERSION = 2

        @Volatile
        private var instance: ReaderDatabase? = null

        fun getInstance(context: Context): ReaderDatabase =
            instance ?: synchronized(this) {
                instance ?: ReaderDatabase(context.applicationContext).also { instance = it }
            }
    }
}
