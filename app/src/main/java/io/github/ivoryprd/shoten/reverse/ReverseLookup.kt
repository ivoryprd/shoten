package io.github.ivoryprd.shoten.reverse

import io.github.ivoryprd.shoten.lookup.Language
import io.github.ivoryprd.shoten.lookup.TermMatch
import io.github.ivoryprd.shoten.lookup.TermRow
import java.util.PriorityQueue

/**
 * Finds words by their English meaning. The indexes tell which entries have the words searched
 * for and roughly how well they match; the glosses of the best are then compared in full.
 */
class ReverseLookup(private val source: MeaningSource) {
    private class Hit(val row: TermRow, val score: Float)

    /** The entries that mean what [query] says, the best first; [sourceLength] is that of the text it is from. */
    fun find(query: MeaningQuery, language: Language, sourceLength: Int = 0): List<TermMatch> {
        if (query.isEmpty) return emptyList()
        val hits = ArrayList<Hit>()
        source.forEach(language) { index ->
            val common = index.commonness
            val best = candidates(index, query, common)
            for (row in index.rows(best)) {
                val likeness = query.match(GlossReader.read(row.glossary, row.definitionTags).glosses)
                if (likeness > 0) hits.add(Hit(row, likeness * factor(common, row.rowId.toInt())))
            }
        }
        val order = compareByDescending<Hit> { it.score }.thenBy { it.row.dictionary.priority }.thenBy { it.row.rowId }
        val seen = HashSet<String>()
        val threshold = (hits.maxOfOrNull { it.score } ?: 0f) * LEAST
        return hits.sortedWith(order)
            // An entry can have several rows, for each way to write it.
            .filter { hit -> hit.score >= threshold && (hit.row.sequence.let { it == null || it == 0L } || seen.add(hit.row.dictionary.id + ':' + hit.row.sequence)) }
            .map { TermMatch(it.row, sourceLength, emptyList(), 0, false) }
    }

    /** The entries of [index] that have words of [query], the most promising ones. */
    private fun candidates(index: MeaningIndex, query: MeaningQuery, common: ByteArray): List<Long> {
        val words = LinkedHashSet<String>()
        for (key in query.keys) words.addAll(query.formsOf(key).keys)
        query.compound?.let { words.add(it) }
        val entries = HashMap<String?, ByteArray>(index.entries(words))
        val last = query.keys.last()
        if (last == query.words.size - 1 && query.formsOf(last).keys.none { it in entries } && query.words[last].length >= MIN_PREFIX) {
            val longer = index.wordsWith(query.words[last], MAX_LONGER)
            query.complete(last, longer)
            entries.putAll(index.entries(longer))
        }
        if (entries.isEmpty()) return emptyList()

        val sum = FloatArray(common.size)
        val best = FloatArray(common.size)
        val seenIn = ByteArray(common.size)
        val count = ByteArray(common.size)
        var touched = IntArray(256)
        var size = 0
        fun touch(entry: Int) {
            if (count[entry].toInt() != 0) return
            if (size == touched.size) touched = touched.copyOf(size * 2)
            touched[size++] = entry
        }
        for ((i, key) in query.keys.withIndex()) {
            for ((word, likeness) in query.formsOf(key)) {
                PostingList.forEach(entries[word] ?: continue) { entry, quality ->
                    if (entry < common.size) {
                        val q = quality * likeness
                        if (seenIn[entry].toInt() != i + 1) {
                            touch(entry)
                            seenIn[entry] = (i + 1).toByte()
                            count[entry]++
                            best[entry] = q
                            sum[entry] += q
                        } else if (q > best[entry]) {
                            sum[entry] += q - best[entry]
                            best[entry] = q
                        }
                    }
                }
            }
        }
        // All the words written as one count for all of them.
        entries[query.compound]?.let { data ->
            PostingList.forEach(data) { entry, quality ->
                if (entry < common.size) {
                    touch(entry)
                    count[entry] = query.keys.size.toByte()
                    sum[entry] = maxOf(sum[entry], quality.toFloat() * query.keys.size)
                }
            }
        }

        // Those with all the words come first, unless they only mention them.
        val limit = if (query.words.size == 1) MAX_CANDIDATES else MAX_CANDIDATES * 2
        val top = PriorityQueue<Int>(limit + 1, compareBy { best[it] })
        for (i in 0 until size) {
            val entry = touched[i]
            best[entry] = sum[entry] * count[entry] * count[entry] * factor(common, entry)
            if (top.size < limit) {
                top.add(entry)
            } else if (best[entry] > best[top.peek()!!]) {
                top.poll()
                top.add(entry)
            }
        }
        return top.map { it.toLong() }
    }

    private fun factor(common: ByteArray, entry: Int): Float =
        1 - COMMONNESS + COMMONNESS * (common.getOrElse(entry) { 0 }.toInt() and 0xFF) / 255f

    companion object {
        /** How much of the score is up to how common the word is. */
        private const val COMMONNESS = 0.7f

        /** Entries that match so much less than the best one are left out. */
        private const val LEAST = 0.15f
        private const val MAX_CANDIDATES = 120
        private const val MIN_PREFIX = 2
        private const val MAX_LONGER = 20
    }
}
