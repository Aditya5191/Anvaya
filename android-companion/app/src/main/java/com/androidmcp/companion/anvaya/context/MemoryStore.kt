package com.androidmcp.companion.anvaya.context

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import kotlinx.serialization.Serializable
import java.time.Instant

@Serializable
data class UserProfile(
    val name: String? = null,
    val language: String = "en",
    val speechPace: String = "normal",
    val accessibilityNeeds: String = "none",
    val communicationStyle: String = "concise",
    val onboardingComplete: Boolean = false,
)

data class MemoryEntry(
    val id: Long,
    val type: String,
    val content: String,
    val timestamp: String,
    val confidence: Double = 1.0,
)

class MemoryStore(context: Context) : SQLiteOpenHelper(
    context.applicationContext, "anvaya_memory.db", null, 2
) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS user_profile (
                key TEXT PRIMARY KEY,
                value TEXT NOT NULL
            )
        """)

        db.execSQL("""
            CREATE TABLE IF NOT EXISTS memory (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                type TEXT NOT NULL,
                content TEXT NOT NULL,
                source TEXT DEFAULT '',
                confidence REAL DEFAULT 1.0,
                created_at TEXT NOT NULL,
                updated_at TEXT NOT NULL
            )
        """)

        db.execSQL("""
            CREATE TABLE IF NOT EXISTS contact_aliases (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                alias TEXT NOT NULL COLLATE NOCASE,
                real_name TEXT NOT NULL,
                phone_number TEXT,
                relationship TEXT,
                created_at TEXT NOT NULL
            )
        """)

        db.execSQL("""
            CREATE VIRTUAL TABLE IF NOT EXISTS memory_fts USING fts4(
                content, type, tokenize=unicode61
            )
        """)

        db.execSQL("""
            CREATE TABLE IF NOT EXISTS conversation_log (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                user_text TEXT NOT NULL,
                assistant_text TEXT NOT NULL,
                created_at TEXT NOT NULL
            )
        """)
    }

    override fun onUpgrade(db: SQLiteDatabase, old: Int, new: Int) {
        if (old < 2) {
            db.execSQL("DROP TABLE IF EXISTS memory_fts")
            db.execSQL("DROP TABLE IF EXISTS memory")
            db.execSQL("DROP TABLE IF EXISTS user_profile")
            db.execSQL("DROP TABLE IF EXISTS contact_aliases")
            db.execSQL("DROP TABLE IF EXISTS conversation_log")
            onCreate(db)
        }
    }

    fun getUserProfile(): UserProfile? {
        val db = readableDatabase
        val cursor = db.rawQuery("SELECT key, value FROM user_profile", null)
        if (cursor.count == 0) { cursor.close(); return null }
        val map = mutableMapOf<String, String>()
        while (cursor.moveToNext()) {
            map[cursor.getString(0)] = cursor.getString(1)
        }
        cursor.close()
        if (map.isEmpty()) return null
        return UserProfile(
            name = map["name"],
            language = map["language"] ?: "en",
            speechPace = map["speech_pace"] ?: "normal",
            accessibilityNeeds = map["accessibility_needs"] ?: "none",
            communicationStyle = map["communication_style"] ?: "concise",
            onboardingComplete = map["onboarding_complete"] == "true",
        )
    }

    fun setProfileValue(key: String, value: String) {
        writableDatabase.execSQL(
            "INSERT OR REPLACE INTO user_profile (key, value) VALUES (?, ?)",
            arrayOf(key, value),
        )
    }

    fun saveMemory(type: String, content: String, source: String = "", confidence: Double = 1.0) {
        val now = Instant.now().toString()
        val db = writableDatabase
        db.execSQL(
            "INSERT INTO memory (type, content, source, confidence, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?)",
            arrayOf(type, content, source, confidence, now, now),
        )
        db.execSQL(
            "INSERT INTO memory_fts (content, type) VALUES (?, ?)",
            arrayOf(content, type),
        )
    }

    fun saveEpisodicMemory(userText: String, assistantText: String) {
        val now = Instant.now().toString()
        writableDatabase.execSQL(
            "INSERT INTO conversation_log (user_text, assistant_text, created_at) VALUES (?, ?, ?)",
            arrayOf(userText, assistantText, now),
        )
        val summary = "User asked: ${userText.take(200)}. Assistant: ${assistantText.take(200)}"
        saveMemory("episodic", summary, source = "conversation")
    }

    fun searchMemory(query: String, limit: Int = 5): List<MemoryEntry> {
        if (query.isBlank()) return emptyList()
        val db = readableDatabase
        val ftsQuery = query.trim().split("\\s+".toRegex()).joinToString(" OR ") { "\"$it\"" }
        val cursor = db.rawQuery("""
            SELECT m.id, m.type, m.content, m.created_at, m.confidence
            FROM memory m
            INNER JOIN memory_fts ON memory_fts.rowid = m.id
            WHERE memory_fts MATCH ?
            ORDER BY m.created_at DESC
            LIMIT ?
        """, arrayOf(ftsQuery, limit.toString()))

        val results = mutableListOf<MemoryEntry>()
        while (cursor.moveToNext()) {
            results.add(MemoryEntry(
                id = cursor.getLong(0),
                type = cursor.getString(1),
                content = cursor.getString(2),
                timestamp = cursor.getString(3),
                confidence = cursor.getDouble(4),
            ))
        }
        cursor.close()
        return results
    }

    fun saveContactAlias(alias: String, realName: String, phoneNumber: String? = null, relationship: String? = null) {
        val now = Instant.now().toString()
        writableDatabase.execSQL(
            "INSERT INTO contact_aliases (alias, real_name, phone_number, relationship, created_at) VALUES (?, ?, ?, ?, ?)",
            arrayOf(alias, realName, phoneNumber, relationship, now),
        )
        saveMemory("semantic", "Contact alias: '$alias' refers to '$realName'" +
            (if (phoneNumber != null) " ($phoneNumber)" else "") +
            (if (relationship != null) " — relationship: $relationship" else ""),
            source = "user_correction",
        )
    }

    fun resolveContactAlias(alias: String): String? {
        val cursor = readableDatabase.rawQuery(
            "SELECT real_name FROM contact_aliases WHERE alias = ? COLLATE NOCASE LIMIT 1",
            arrayOf(alias),
        )
        val result = if (cursor.moveToFirst()) cursor.getString(0) else null
        cursor.close()
        return result
    }

    fun getRecentConversations(limit: Int = 10): List<Triple<String, String, String>> {
        val cursor = readableDatabase.rawQuery(
            "SELECT user_text, assistant_text, created_at FROM conversation_log ORDER BY id DESC LIMIT ?",
            arrayOf(limit.toString()),
        )
        val results = mutableListOf<Triple<String, String, String>>()
        while (cursor.moveToNext()) {
            results.add(Triple(cursor.getString(0), cursor.getString(1), cursor.getString(2)))
        }
        cursor.close()
        return results
    }

    fun deleteMemory(id: Long) {
        writableDatabase.execSQL("DELETE FROM memory WHERE id = ?", arrayOf(id))
    }

    fun clearAllMemory() {
        val db = writableDatabase
        db.execSQL("DELETE FROM memory")
        db.execSQL("DELETE FROM memory_fts")
        db.execSQL("DELETE FROM conversation_log")
        db.execSQL("DELETE FROM contact_aliases")
    }
}
