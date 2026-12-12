package com.arvex.ankplug.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

class AnkiDbHelper(context: Context) : SQLiteOpenHelper(context, "ankplug.db", null, 1) {
    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.setForeignKeyConstraintsEnabled(true)
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE decks (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                name TEXT NOT NULL,
                created_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE cards (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                deck_id INTEGER NOT NULL,
                front TEXT NOT NULL,
                back TEXT NOT NULL,
                due INTEGER NOT NULL,
                interval INTEGER NOT NULL,
                ease INTEGER NOT NULL,
                reps INTEGER NOT NULL,
                lapses INTEGER NOT NULL,
                suspended INTEGER NOT NULL DEFAULT 0,
                FOREIGN KEY(deck_id) REFERENCES decks(id) ON DELETE CASCADE
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX idx_cards_deck_due ON cards(deck_id, due, suspended)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // Keep user data intact. Add explicit, incremental migrations when the schema changes.
    }

    fun getDecks(): List<Deck> {
        val out = mutableListOf<Deck>()
        readableDatabase.query("decks", null, null, null, null, null, "name COLLATE NOCASE ASC").use { c ->
            while (c.moveToNext()) {
                out += Deck(
                    id = c.getLong(0),
                    name = c.getString(1),
                    createdAt = c.getLong(2)
                )
            }
        }
        return out
    }

    fun createDeck(name: String): Long {
        val values = ContentValues().apply {
            put("name", name.trim())
            put("created_at", System.currentTimeMillis())
        }
        return writableDatabase.insert("decks", null, values)
    }

    fun getOrCreateDeck(name: String): Long {
        val clean = name.trim().ifBlank { "Default" }
        readableDatabase.query("decks", arrayOf("id"), "name COLLATE NOCASE = ?", arrayOf(clean), null, null, null).use { c ->
            if (c.moveToFirst()) return c.getLong(0)
        }
        return createDeck(clean)
    }

    fun deleteDeck(id: Long) {
        writableDatabase.delete("cards", "deck_id = ?", arrayOf(id.toString()))
        writableDatabase.delete("decks", "id = ?", arrayOf(id.toString()))
    }

    fun addCard(deckId: Long, front: String, back: String): Long {
        val values = ContentValues().apply {
            put("deck_id", deckId)
            put("front", front.trim())
            put("back", back.trim())
            put("due", System.currentTimeMillis())
            put("interval", 0)
            put("ease", 2500)
            put("reps", 0)
            put("lapses", 0)
            put("suspended", 0)
        }
        return writableDatabase.insert("cards", null, values)
    }

    fun getCards(deckId: Long): List<CardItem> {
        val out = mutableListOf<CardItem>()
        readableDatabase.query(
            "cards", null, "deck_id = ?", arrayOf(deckId.toString()), null, null, "due ASC, id ASC"
        ).use { c ->
            while (c.moveToNext()) out += readCard(c)
        }
        return out
    }

    fun getDueCards(deckId: Long): List<CardItem> {
        val out = mutableListOf<CardItem>()
        readableDatabase.query(
            "cards",
            null,
            "deck_id = ? AND suspended = 0 AND due <= ?",
            arrayOf(deckId.toString(), System.currentTimeMillis().toString()),
            null,
            null,
            "due ASC, id ASC"
        ).use { c ->
            while (c.moveToNext()) out += readCard(c)
        }
        return out
    }

    fun countDue(deckId: Long): Int {
        readableDatabase.query(
            "cards",
            arrayOf("COUNT(*)"),
            "deck_id = ? AND suspended = 0 AND due <= ?",
            arrayOf(deckId.toString(), System.currentTimeMillis().toString()),
            null,
            null,
            null
        ).use { c ->
            return if (c.moveToFirst()) c.getInt(0) else 0
        }
    }

    fun countCards(deckId: Long): Int {
        readableDatabase.query(
            "cards", arrayOf("COUNT(*)"), "deck_id = ?", arrayOf(deckId.toString()), null, null, null
        ).use { c ->
            return if (c.moveToFirst()) c.getInt(0) else 0
        }
    }

    fun recordReview(card: CardItem, grade: Int) {
        require(grade in 0..3) { "Grade must be between 0 and 3" }
        val now = System.currentTimeMillis()
        val (interval, ease, lapses) = when (grade) {
            0 -> Triple(0, maxOf(1300, card.ease - 200), card.lapses + 1)
            1 -> Triple(maxOf(1, card.interval), maxOf(1300, card.ease - 150), card.lapses)
            3 -> Triple(maxOf(4, card.interval * 2), minOf(3200, card.ease + 150), card.lapses)
            else -> Triple(maxOf(1, card.interval + 1), card.ease, card.lapses)
        }
        // Again schedules a one-minute retry instead of immediately reloading the same due card.
        val due = if (grade == 0) now + 60_000L else now + interval * 24L * 60L * 60L * 1000L
        val values = ContentValues().apply {
            put("due", due)
            put("interval", interval)
            put("ease", ease)
            put("reps", card.reps + 1)
            put("lapses", lapses)
        }
        writableDatabase.update("cards", values, "id = ?", arrayOf(card.id.toString()))
    }

    private fun readCard(c: android.database.Cursor): CardItem {
        return CardItem(
            id = c.getLong(0),
            deckId = c.getLong(1),
            front = c.getString(2),
            back = c.getString(3),
            due = c.getLong(4),
            interval = c.getInt(5),
            ease = c.getInt(6),
            reps = c.getInt(7),
            lapses = c.getInt(8),
            suspended = c.getInt(9) == 1
        )
    }
}
