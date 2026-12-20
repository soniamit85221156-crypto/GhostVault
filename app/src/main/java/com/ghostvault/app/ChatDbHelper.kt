package com.ghostvault.app

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONArray
import org.json.JSONObject

class ChatDbHelper(context: Context) : SQLiteOpenHelper(context, "ghostvault.db", null, 1) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS messages (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                app_key TEXT NOT NULL,
                sender TEXT NOT NULL,
                message TEXT NOT NULL,
                timestamp INTEGER NOT NULL,
                is_deleted INTEGER DEFAULT 0
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS recent_numbers (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                phone TEXT UNIQUE NOT NULL,
                timestamp INTEGER NOT NULL
            )
            """.trimIndent()
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        db.execSQL("DROP TABLE IF EXISTS messages")
        db.execSQL("DROP TABLE IF EXISTS recent_numbers")
        onCreate(db)
    }

    fun insertMessage(
        appKey: String,
        sender: String,
        message: String,
        timestamp: Long = System.currentTimeMillis(),
        isDeleted: Boolean = false
    ) {
        val db = writableDatabase
        val values = ContentValues().apply {
            put("app_key", appKey)
            put("sender", sender)
            put("message", message)
            put("timestamp", timestamp)
            put("is_deleted", if (isDeleted) 1 else 0)
        }
        db.insert("messages", null, values)
    }

    fun getChatsJson(): String {
        val db = readableDatabase
        val arr = JSONArray()
        val query = """
            SELECT m.app_key, m.sender, m.message, m.timestamp, m.is_deleted, c.msg_count
            FROM messages m
            INNER JOIN (
                SELECT app_key, sender, MAX(id) AS max_id, COUNT(*) AS msg_count
                FROM messages
                GROUP BY app_key, sender
            ) c ON m.id = c.max_id
            ORDER BY m.timestamp DESC, m.id DESC
        """.trimIndent()

        db.rawQuery(query, null).use { cursor ->
            while (cursor.moveToNext()) {
                val obj = JSONObject().apply {
                    put("appKey", cursor.getString(0))
                    put("sender", cursor.getString(1))
                    put("lastMessage", cursor.getString(2))
                    put("timestamp", cursor.getLong(3))
                    put("isDeleted", cursor.getInt(4) == 1)
                    put("count", cursor.getInt(5))
                }
                arr.put(obj)
            }
        }
        return arr.toString()
    }

    fun getMessagesForChatJson(appKey: String, sender: String): String {
        val db = readableDatabase
        val arr = JSONArray()
        val query = "SELECT message, timestamp, is_deleted FROM messages WHERE app_key = ? AND sender = ? ORDER BY timestamp ASC, id ASC"

        db.rawQuery(query, arrayOf(appKey, sender)).use { cursor ->
            while (cursor.moveToNext()) {
                val obj = JSONObject().apply {
                    put("message", cursor.getString(0))
                    put("timestamp", cursor.getLong(1))
                    put("isDeleted", cursor.getInt(2) == 1)
                }
                arr.put(obj)
            }
        }
        return arr.toString()
    }

    fun clearAllChats() {
        writableDatabase.delete("messages", null, null)
    }

    fun addRecentNumber(phone: String) {
        if (phone.isBlank()) return
        val db = writableDatabase
        val values = ContentValues().apply {
            put("phone", phone)
            put("timestamp", System.currentTimeMillis())
        }
        db.insertWithOnConflict("recent_numbers", null, values, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun getRecentNumbersJson(): String {
        val db = readableDatabase
        val arr = JSONArray()
        db.rawQuery("SELECT phone, timestamp FROM recent_numbers ORDER BY timestamp DESC LIMIT 20", null).use { cursor ->
            while (cursor.moveToNext()) {
                val obj = JSONObject().apply {
                    put("phone", cursor.getString(0))
                    put("timestamp", cursor.getLong(1))
                }
                arr.put(obj)
            }
        }
        return arr.toString()
    }
}
