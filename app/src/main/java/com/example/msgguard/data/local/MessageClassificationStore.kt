package com.example.msgguard.data.local

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/** Keeps AI results for every SMS row, independently of the small inbox preview history. */
class MessageClassificationStore(context: Context) :
    SQLiteOpenHelper(context.applicationContext, DATABASE_NAME, null, DATABASE_VERSION) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE $TABLE_NAME (
                sms_id INTEGER PRIMARY KEY,
                sender TEXT NOT NULL,
                body TEXT NOT NULL,
                is_ad INTEGER NOT NULL,
                message_date INTEGER NOT NULL,
                classified_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            db.execSQL("ALTER TABLE $TABLE_NAME ADD COLUMN message_date INTEGER NOT NULL DEFAULT 0")
        }
    }

    @Synchronized
    fun save(smsId: Long, sender: String, body: String, isAdvertisement: Boolean, messageDate: Long) {
        val values = android.content.ContentValues().apply {
            put("sms_id", smsId)
            put("sender", sender)
            put("body", body)
            put("is_ad", if (isAdvertisement) 1 else 0)
            put("message_date", messageDate)
            put("classified_at", System.currentTimeMillis())
        }
        writableDatabase.insertWithOnConflict(TABLE_NAME, null, values, SQLiteDatabase.CONFLICT_REPLACE)
    }

    @Synchronized
    fun isClassified(smsId: Long): Boolean =
        readableDatabase.query(
            TABLE_NAME,
            arrayOf("sms_id"),
            "sms_id = ?",
            arrayOf(smsId.toString()),
            null,
            null,
            null,
            "1"
        ).use { it.moveToFirst() }

    @Synchronized
    fun latestBySender(): List<Pair<String, Boolean>> {
        val latest = linkedMapOf<String, Boolean>()
        readableDatabase.query(
            TABLE_NAME,
            arrayOf("sender", "is_ad"),
            null,
            null,
            null,
            null,
            "message_date DESC, sms_id DESC"
        ).use { cursor ->
            while (cursor.moveToNext()) {
                latest.putIfAbsent(cursor.getString(0), cursor.getInt(1) == 1)
            }
        }
        return latest.map { it.key to it.value }
    }

    @Synchronized
    fun advertisementIds(): List<Long> {
        val ids = mutableListOf<Long>()
        readableDatabase.query(
            TABLE_NAME,
            arrayOf("sms_id"),
            "is_ad = ?",
            arrayOf("1"),
            null,
            null,
            null
        ).use { cursor ->
            while (cursor.moveToNext()) ids += cursor.getLong(0)
        }
        return ids
    }

    companion object {
        private const val DATABASE_NAME = "message_classifications.db"
        private const val DATABASE_VERSION = 2
        private const val TABLE_NAME = "classifications"
    }
}
