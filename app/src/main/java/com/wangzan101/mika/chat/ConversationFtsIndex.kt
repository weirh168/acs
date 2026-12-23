package com.wangzan101.mika.chat

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import java.io.File

/**
 * Persistent full-text index for conversation episodic memory.
 * FTS5 is preferred; older Android SQLite builds fall back to FTS4 with the same API.
 */
class ConversationFtsIndex(context: Context) {
    private val db: SQLiteDatabase = SQLiteDatabase.openOrCreateDatabase(
        File(context.filesDir, "conversation-fts.db"), null,
    )
    private val lock = Any()
    private val fts5: Boolean

    init {
        db.execSQL("CREATE TABLE IF NOT EXISTS conversation_fts_state (id TEXT PRIMARY KEY, updated_at INTEGER NOT NULL)")
        fts5 = runCatching {
            db.execSQL(
                "CREATE VIRTUAL TABLE IF NOT EXISTS conversation_fts USING fts5(" +
                    "conversation_id UNINDEXED, title, body, target UNINDEXED, tokenize='trigram')",
            )
            true
        }.getOrElse {
            db.execSQL(
                "CREATE VIRTUAL TABLE IF NOT EXISTS conversation_fts USING fts4(" +
                    "conversation_id, title, body, target)",
            )
            false
        }
    }

    fun needsIndex(id: String, updatedAt: Long): Boolean = synchronized(lock) {
        db.rawQuery("SELECT updated_at FROM conversation_fts_state WHERE id = ?", arrayOf(id)).use { c ->
            !c.moveToFirst() || c.getLong(0) != updatedAt
        }
    }

    fun index(id: String, title: String, updatedAt: Long, segments: List<ConversationSearch.IndexedSegment>) =
        synchronized(lock) {
            db.beginTransaction()
            try {
                db.delete("conversation_fts", "conversation_id = ?", arrayOf(id))
                segments.forEach { seg ->
                    db.insert("conversation_fts", null, ContentValues().apply {
                        put("conversation_id", id)
                        put("title", spaced(title))
                        put("body", spaced(seg.text))
                        put("target", seg.target)
                    })
                }
                db.insertWithOnConflict(
                    "conversation_fts_state", null,
                    ContentValues().apply { put("id", id); put("updated_at", updatedAt) },
                    SQLiteDatabase.CONFLICT_REPLACE,
                )
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        }

    fun remove(id: String): Unit = synchronized(lock) {
        db.delete("conversation_fts", "conversation_id = ?", arrayOf(id))
        db.delete("conversation_fts_state", "id = ?", arrayOf(id))
    }

    /** Returns null when the query cannot be expressed safely; callers then use the file scan. */
    fun searchIds(query: String, limit: Int): Set<String>? = synchronized(lock) {
        val terms = Regex("[\\p{L}\\p{N}_-]+").findAll(query).map { it.value }.toList()
        if (terms.isEmpty()) return null
        val match = terms.joinToString(" AND ") { term ->
            if (term.any { Character.UnicodeScript.of(it.code) == Character.UnicodeScript.HAN }) {
                "\"" + term.toCharArray().joinToString(" ") + "\""
            } else {
                "\"${term.replace("\"", "\"\"")}\"*"
            }
        }
        val matched = runCatching {
            val out = LinkedHashSet<String>()
            val order = if (fts5) " ORDER BY rank" else ""
            db.rawQuery(
                "SELECT conversation_id FROM conversation_fts WHERE conversation_fts MATCH ?$order LIMIT ?",
                arrayOf(match, limit.toString()),
            ).use { c ->
                while (c.moveToNext() && out.size < limit) out += c.getString(0)
            }
            out
        }.getOrNull()
        if (!matched.isNullOrEmpty()) return matched
        // Trigram/unicode tokenizers vary across Android SQLite builds; keep a
        // substring fallback so Chinese queries still hit the indexed documents.
        return runCatching {
            val out = LinkedHashSet<String>()
            val where = terms.joinToString(" AND ") { "(body LIKE ? OR title LIKE ?)" }
            val args = terms.flatMap {
                val needle = if (it.any { ch -> Character.UnicodeScript.of(ch.code) == Character.UnicodeScript.HAN }) spaced(it) else it
                listOf("%$needle%", "%$needle%")
            } + limit.toString()
            db.rawQuery(
                "SELECT conversation_id FROM conversation_fts WHERE $where LIMIT ?", args.toTypedArray(),
            ).use { c ->
                while (c.moveToNext() && out.size < limit) out += c.getString(0)
            }
            out
        }.getOrNull()
    }

    private fun spaced(text: String): String = text.replace(Regex("([\\p{IsHan}])"), " $1 ").trim()
}
