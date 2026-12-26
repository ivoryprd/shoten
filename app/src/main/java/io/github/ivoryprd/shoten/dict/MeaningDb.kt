package io.github.ivoryprd.shoten.dict

import android.database.sqlite.SQLiteDatabase
import io.github.ivoryprd.shoten.dict.importer.ImportCancelledException
import io.github.ivoryprd.shoten.lookup.DictionaryRef
import io.github.ivoryprd.shoten.lookup.TermRow
import io.github.ivoryprd.shoten.reverse.GlossReader
import io.github.ivoryprd.shoten.reverse.MeaningCollector
import io.github.ivoryprd.shoten.reverse.MeaningIndex
import io.github.ivoryprd.shoten.reverse.Meanings
import io.github.ivoryprd.shoten.reverse.WordFrequencies
import io.github.ivoryprd.shoten.util.Json
import io.github.ivoryprd.shoten.util.asJsonArray
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.Future

/** The index of the meanings in [terms], for reverse lookup: a file of its own beside the dictionary's. */
class MeaningDb(file: File, private val terms: DictionaryDb) : MeaningIndex, Closeable {
    private val db = SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS)

    override val dictionary: DictionaryRef get() = terms

    override val commonness: ByteArray = ByteArrayOutputStream().also { out ->
        db.rawQuery("SELECT data FROM commonness ORDER BY id", null).use { c -> while (c.moveToNext()) out.write(c.getBlob(0)) }
    }.toByteArray()

    override fun entries(words: Collection<String>): Map<String, ByteArray> {
        val out = HashMap<String, ByteArray>()
        for (chunk in words.chunked(MAX_WORDS_PER_QUERY)) {
            val placeholders = List(chunk.size) { "?" }.joinToString(",")
            db.rawQuery("SELECT word, entries FROM words WHERE word IN ($placeholders)", chunk.toTypedArray()).use { c ->
                while (c.moveToNext()) out[c.getString(0)] = c.getBlob(1)
            }
        }
        return out
    }

    override fun wordsWith(prefix: String, limit: Int): List<String> {
        val out = ArrayList<String>()
        db.rawQuery("SELECT word FROM words WHERE word >= ? AND word < ? ORDER BY count DESC, word LIMIT $limit", arrayOf(prefix, prefix + '\uFFFF')).use { c ->
            while (c.moveToNext()) out.add(c.getString(0))
        }
        return out
    }

    override fun rows(rowIds: Collection<Long>): List<TermRow> = terms.terms(rowIds)

    override fun close() = db.close()

    companion object {
        /** Raised when indexes made before are no longer what this version of the app would make. */
        const val VERSION = 1
        private const val MAX_WORDS_PER_QUERY = 200

        /** Rows hold no more than fits well into the window that Android reads them through (2 MB). */
        private const val COMMONNESS_CHUNK = 256 * 1024
        private const val TERMS_CHUNK = 500
        private const val MAX_THREADS = 4

        /** Writes the index of [dictionary] to [file], a new one. */
        fun build(dictionary: DictionaryDb, file: File, frequencies: WordFrequencies, isCancelled: () -> Boolean, onProgress: (Float) -> Unit) {
            val collector = MeaningCollector(frequencies)
            val last = dictionary.lastTerm
            // One processor is left for what the user does meanwhile.
            val threads = (Runtime.getRuntime().availableProcessors() - 1).coerceIn(1, MAX_THREADS)
            val readers = Executors.newFixedThreadPool(threads)
            try {
                val reading = ArrayDeque<Future<List<Pair<TermRow, Meanings>>>>()
                var next = 1L
                var done = 0L
                while (next <= last || reading.isNotEmpty()) {
                    if (isCancelled()) throw ImportCancelledException()
                    while (next <= last && reading.size < threads * 2) {
                        val terms = dictionary.terms(next, next + TERMS_CHUNK - 1)
                        next += TERMS_CHUNK
                        reading.add(readers.submit(Callable { read(terms, dictionary) }))
                    }
                    for ((term, meanings) in reading.removeFirst().get()) collector.add(term, meanings)
                    done += TERMS_CHUNK
                    onProgress(READ_SHARE * minOf(done, last) / last)
                }
            } finally {
                readers.shutdownNow()
            }
            write(collector, file, isCancelled) { onProgress(READ_SHARE + (1 - READ_SHARE) * it) }
        }

        /** How much of the time it takes to read the dictionary; the rest is for writing the index. */
        private const val READ_SHARE = 0.9f

        private fun read(terms: List<TermRow>, dictionary: DictionaryDb): List<Pair<TermRow, Meanings>> =
            dictionary.glossaryDecoder().use { decoder ->
                terms.mapNotNull { term ->
                    // (An entry that can't be read can't be found; the others can.)
                    val glossary = runCatching { Json.parse(decoder.decode(term.glossaryData)).asJsonArray() }.getOrNull() ?: return@mapNotNull null
                    GlossReader.read(glossary, term.definitionTags).takeIf { it.glosses.isNotEmpty() }?.let { term to it }
                }
            }

        private fun write(collector: MeaningCollector, file: File, isCancelled: () -> Boolean, onProgress: (Float) -> Unit) {
            SQLiteDatabase.openDatabase(
                file.path, null,
                SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.CREATE_IF_NECESSARY or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
            ).use { db ->
                db.disableWriteAheadLogging()
                db.execSQL("PRAGMA synchronous=OFF")
                db.execSQL("CREATE TABLE words (word TEXT PRIMARY KEY NOT NULL, count INTEGER NOT NULL, entries BLOB NOT NULL) WITHOUT ROWID")
                db.execSQL("CREATE TABLE commonness (id INTEGER PRIMARY KEY, data BLOB NOT NULL)")
                db.beginTransaction()
                try {
                    db.compileStatement("INSERT INTO words (word, count, entries) VALUES (?,?,?)").use { insert ->
                        // In order, they are written one after the other.
                        val words = collector.words.keys.sorted()
                        words.forEachIndexed { i, word ->
                            if (i % 1000 == 0) {
                                if (isCancelled()) throw ImportCancelledException()
                                onProgress(i.toFloat() / words.size)
                            }
                            val entries = collector.words.getValue(word)
                            insert.bindString(1, word)
                            insert.bindLong(2, entries.count.toLong())
                            insert.bindBlob(3, entries.toByteArray())
                            insert.executeInsert()
                        }
                    }
                    db.compileStatement("INSERT INTO commonness (data) VALUES (?)").use { insert ->
                        val commonness = collector.commonness
                        for (from in commonness.indices step COMMONNESS_CHUNK) {
                            insert.bindBlob(1, commonness.copyOfRange(from, minOf(from + COMMONNESS_CHUNK, commonness.size)))
                            insert.executeInsert()
                        }
                    }
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
            }
        }
    }
}
