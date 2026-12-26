package io.github.ivoryprd.shoten.testing

import io.github.ivoryprd.shoten.lookup.Language
import io.github.ivoryprd.shoten.lookup.TermRow
import io.github.ivoryprd.shoten.reverse.GlossReader
import io.github.ivoryprd.shoten.reverse.MeaningCollector
import io.github.ivoryprd.shoten.reverse.MeaningIndex
import io.github.ivoryprd.shoten.reverse.MeaningSource
import io.github.ivoryprd.shoten.reverse.WordFrequencies
import java.io.File

/** The index of the meanings in a [MemoryDictionary], for tests. */
class MemoryMeanings(override val dictionary: MemoryDictionary, frequencies: WordFrequencies = REAL) : MeaningIndex {
    private val collector = MeaningCollector(frequencies).also { collector ->
        // Not term.glossary, which each would keep.
        for (term in dictionary.terms) collector.add(term, GlossReader.read(dictionary.decodeGlossary(term.glossaryData), term.definitionTags))
    }
    private val rows by lazy { dictionary.terms.associateBy { it.rowId } }

    override val commonness = collector.commonness

    override fun entries(words: Collection<String>): Map<String, ByteArray> =
        words.mapNotNull { word -> collector.words[word]?.let { word to it.toByteArray() } }.toMap()

    override fun wordsWith(prefix: String, limit: Int): List<String> =
        collector.words.entries.filter { it.key.startsWith(prefix) }.sortedWith(compareBy({ -it.value.count }, { it.key })).take(limit).map { it.key }

    override fun rows(rowIds: Collection<Long>): List<TermRow> = rowIds.mapNotNull { rows[it] }

    companion object {
        /** The app's tables of common words. */
        val REAL = WordFrequencies { File("src/main/assets/$it").inputStream() }

        fun source(vararg indexes: MemoryMeanings) = MeaningSource { language, action ->
            indexes.filter { it.dictionary.language == language || it.dictionary.language == Language.OTHER }.forEach(action)
        }
    }
}
