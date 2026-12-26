package io.github.ivoryprd.shoten.reverse

import io.github.ivoryprd.shoten.lookup.DictionaryRef
import io.github.ivoryprd.shoten.lookup.Language
import io.github.ivoryprd.shoten.lookup.TermRow

/** Which entries of a dictionary have which words in their glosses. */
interface MeaningIndex {
    val dictionary: DictionaryRef

    /** The entries that have each of [words], as [PostingList] encodes them; words that none has are left out. */
    fun entries(words: Collection<String>): Map<String, ByteArray>

    /** Up to [limit] of the words that begin with [prefix], those that most entries have first. */
    fun wordsWith(prefix: String, limit: Int): List<String>

    /** How common the word of each entry is, 0 to 255, by row id. */
    val commonness: ByteArray

    fun rows(rowIds: Collection<Long>): List<TermRow>
}

/** Gives access to the indexes of installed dictionaries. */
fun interface MeaningSource {
    /** Calls [action] with the index of each enabled dictionary for [language] that has one. It is only valid within the call. */
    fun forEach(language: Language, action: (MeaningIndex) -> Unit)
}

/**
 * A growing list of entries in ascending order, with how well each matches (1 to 255). Encoded as
 * the difference to the entry before, seven bits a byte, and a byte for the quality.
 */
class PostingList {
    private var data = ByteArray(6)
    private var size = 0
    private var last = 0
    var count = 0
        private set

    fun add(entry: Int, quality: Int) {
        if (size + 6 > data.size) data = data.copyOf(data.size * 2)
        var delta = entry - last
        last = entry
        while (delta >= 0x80) {
            data[size++] = (delta and 0x7F or 0x80).toByte()
            delta = delta ushr 7
        }
        data[size++] = delta.toByte()
        data[size++] = quality.toByte()
        count++
    }

    fun toByteArray(): ByteArray = data.copyOf(size)

    companion object {
        inline fun forEach(data: ByteArray, action: (entry: Int, quality: Int) -> Unit) {
            var at = 0
            var entry = 0
            while (at < data.size) {
                var shift = 0
                while (true) {
                    val b = data[at++].toInt()
                    entry += (b and 0x7F) shl shift
                    if (b >= 0) break
                    shift += 7
                }
                action(entry, data[at++].toInt() and 0xFF)
            }
        }
    }
}

/** Collects what [MeaningIndex] has, entry by entry in ascending order of their row ids. */
class MeaningCollector(private val frequencies: WordFrequencies) {
    val words = HashMap<String, PostingList>()
    private var common = ByteArray(1 shl 14)
    private var entries = 0
    private val found = HashMap<String, Float>()
    private var sequence = 0L
    private val inSequence = HashSet<List<List<String>>>()

    /** Entries for a single Chinese character that is also a variant of another one, and how many meanings they give. */
    private class Variant(val entry: Int, val character: String, val meanings: Int)

    private val variants = ArrayList<Variant>()

    /** The most meanings that an entry gives for a Chinese character. */
    private val mostMeanings = HashMap<String, Int>()

    /** Adds the entry of [row], which means [meanings]. */
    fun add(row: TermRow, meanings: Meanings) {
        if (meanings.glosses.isEmpty()) return
        // Entries have a row for each way to write them (分かる, 解る), the main one first. It is enough.
        val number = row.sequence ?: 0L
        if (number != sequence) inSequence.clear()
        sequence = number
        if (number != 0L && !inSequence.add(meanings.glosses.map { it.words })) return

        for (gloss in meanings.glosses) MeaningQuery.eachWord(gloss) { word, quality -> if (quality > (found[word] ?: 0f)) found[word] = quality }
        val entry = row.rowId.toInt()
        val commonness = frequencies.of(row, meanings)
        for ((word, quality) in found) {
            words.getOrPut(word) { PostingList() }.add(entry, (quality * 255).toInt().coerceIn(1, 255))
        }
        found.clear()
        if (entry >= common.size) common = common.copyOf(maxOf(entry + 1, common.size * 2))
        common[entry] = (commonness * 255).toInt().coerceIn(0, 255).toByte()
        entries = entry + 1
        if (row.dictionary.language == Language.CHINESE && row.expression.length == 1) {
            val count = meanings.glosses.size
            if (meanings.isVariant) variants.add(Variant(entry, row.expression, count))
            mostMeanings[row.expression] = maxOf(count, mostMeanings[row.expression] ?: 0)
        }
    }

    /** See [MeaningIndex.commonness]. To be read when all entries are added. */
    val commonness: ByteArray get() {
        val out = common.copyOf(entries)
        for (v in variants) {
            // Not what makes it common: 于 as a variant of 於 is "to go", by itself "at; to; from…".
            if (mostMeanings.getValue(v.character) > v.meanings) out[v.entry] = ((out[v.entry].toInt() and 0xFF) * WordFrequencies.UNSURE).toInt().toByte()
        }
        return out
    }
}
