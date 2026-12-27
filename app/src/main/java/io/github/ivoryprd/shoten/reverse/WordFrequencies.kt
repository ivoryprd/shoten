package io.github.ivoryprd.shoten.reverse

import io.github.ivoryprd.shoten.lookup.Language
import io.github.ivoryprd.shoten.lookup.TermRow
import java.io.InputStream

/**
 * How common words are, which decides between several that mean the same. Japanese and Chinese go
 * by the app's tables of common words (made by tools/word_frequency.py from wordfreq), Korean by
 * the stars that KRDICT gives to the words learners should know first.
 */
class WordFrequencies(private val open: (String) -> InputStream) {
    private val tables = HashMap<Language, Map<String, Float>>()

    /** How common the word of [row] is, 0 to 1, which has these [meanings]. */
    fun of(row: TermRow, meanings: Meanings): Float {
        val tags = row.definitionTags + ' ' + row.termTags
        return when (row.dictionary.language) {
            Language.JAPANESE -> {
                val written = table(Language.JAPANESE)[row.expression] ?: 0f
                val read = if (meanings.usuallyKana) table(Language.JAPANESE)[row.reading] ?: 0f else 0f
                val common = '★' in tags
                // Single kanji are counted in the words they are part of, too.
                val counted = if (!common && row.expression.length == 1) written * UNSURE else written
                (1 - STAR) * maxOf(counted, read) + if (common) STAR else 0f
            }
            Language.CHINESE -> {
                val words = table(Language.CHINESE)
                val common = words[row.expression] ?: row.alt?.let { words[it] } ?: 0f
                // Names have capitals in their pinyin.
                if (row.reading.firstOrNull()?.isUpperCase() == true) common / 2 else common
            }
            Language.KOREAN -> 0.12f + 0.29f * tags.count { it == '★' }.coerceAtMost(3)
            Language.OTHER -> 0f
        }
    }

    /** How common [word] is in Japanese or Chinese, 0 to 1, or null if it is rare. */
    fun of(word: String, language: Language): Float? = table(language)[word]

    /** Each line has the words of one step in frequency, the commonest first (after a header that tells where they are from). */
    private fun table(language: Language): Map<String, Float> = tables.getOrPut(language) {
        val out = HashMap<String, Float>()
        val lines = open("frequency/${language.code}.txt").bufferedReader().use { it.readLines() }.dropWhile { it.startsWith("#") }
        for ((i, line) in lines.withIndex()) for (word in line.split(' ')) if (word.isNotEmpty()) out[word] = 1f - STEP * i
        out
    }

    companion object {
        /** What is left of how common a word is when that is more likely true of another one written like it. */
        const val UNSURE = 0.6f

        /** What the ★ of Jitendex's common words adds. */
        private const val STAR = 0.15f

        /** How much less common the words in each line of a table are than those in the line before. */
        private const val STEP = 0.027f
    }
}
