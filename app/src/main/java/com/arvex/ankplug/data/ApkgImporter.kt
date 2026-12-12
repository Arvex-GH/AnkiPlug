package com.arvex.ankplug.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import org.json.JSONObject
import org.jsoup.Jsoup
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipFile

object ApkgImporter {
    private const val MAX_APKG_BYTES = 512L * 1024 * 1024
    private const val MAX_COLLECTION_BYTES = 256L * 1024 * 1024

    fun importApkg(context: Context, uri: Uri, db: AnkiDbHelper): Int {
        val work = File(context.cacheDir, "apkg-${System.currentTimeMillis()}").apply { mkdirs() }
        try {
            val apkg = File(work, "import.apkg")
            context.contentResolver.openInputStream(uri)?.use { input ->
                apkg.outputStream().use { output -> copyLimited(input, output, MAX_APKG_BYTES) }
            } ?: throw IllegalArgumentException("Could not read .apkg file")

            ZipFile(apkg).use { zip ->
                val entries = zip.entries().asSequence().filterNot { it.isDirectory }.toList()
                val collectionEntry = entries.firstOrNull { File(it.name).name == "collection.anki21" }
                    ?: entries.firstOrNull { File(it.name).name == "collection.anki2" }
                    ?: throw IllegalArgumentException("No Anki collection found in .apkg")
                if (collectionEntry.size > MAX_COLLECTION_BYTES) {
                    throw IllegalArgumentException("Anki collection is too large to import")
                }

                // Media files are deliberately skipped in v1, so only materialize the SQLite collection.
                val collection = File(work, File(collectionEntry.name).name)
                zip.getInputStream(collectionEntry).use { input ->
                    collection.outputStream().use { output ->
                        copyLimited(input, output, MAX_COLLECTION_BYTES)
                    }
                }
                return importCollection(collection, db)
            }
        } finally {
            work.deleteRecursively()
        }
    }

    private fun importCollection(collection: File, db: AnkiDbHelper): Int {
        var imported = 0
        SQLiteDatabase.openDatabase(collection.path, null, SQLiteDatabase.OPEN_READONLY).use { anki ->
            val deckMap = mutableMapOf<Long, Long>()
            anki.query("col", arrayOf("decks"), null, null, null, null, null).use { c ->
                if (c.moveToFirst()) {
                    val json = JSONObject(c.getString(0))
                    json.keys().forEach { key ->
                        val oldId = key.toLongOrNull() ?: return@forEach
                        val name = json.optJSONObject(key)?.optString("name").orEmpty().ifBlank { "Imported deck" }
                        deckMap[oldId] = db.getOrCreateDeck(name.replace("::", " / "))
                    }
                }
            }
            if (deckMap.isEmpty()) deckMap[1L] = db.getOrCreateDeck("Imported deck")

            anki.rawQuery(
                "SELECT cards.did, notes.flds FROM cards JOIN notes ON notes.id = cards.nid ORDER BY cards.id",
                null
            ).use { c ->
                while (c.moveToNext()) {
                    val fields = c.getString(1)
                        .split("\u001f")
                        .map { Jsoup.parse(it).text().trim() }
                    val front = fields.firstOrNull().orEmpty()
                    val back = fields.getOrNull(1).orEmpty()
                    if (front.isBlank() && back.isBlank()) continue
                    val deckId = deckMap[c.getLong(0)] ?: deckMap.values.first()
                    db.addCard(deckId, front, back)
                    imported++
                }
            }
        }
        return imported
    }

    private fun copyLimited(input: InputStream, output: OutputStream, limit: Long) {
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        var copied = 0L
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            copied += read
            if (copied > limit) throw IllegalArgumentException("Import file exceeds the supported size limit")
            output.write(buffer, 0, read)
        }
    }
}
