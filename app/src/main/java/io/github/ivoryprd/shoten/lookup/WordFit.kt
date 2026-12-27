package io.github.ivoryprd.shoten.lookup

import io.github.ivoryprd.shoten.ocr.CharSuggestions
import io.github.ivoryprd.shoten.reverse.WordFrequencies
import io.github.ivoryprd.shoten.util.Cjk

/**
 * How a text reads with a character in it: what the likeliest words that it can be split into
 * [cost] together (the less, the better it reads), and how long the one with the character is (0 if
 * the dictionaries don't have it).
 */
internal class Reading(val cost: Float, val wordLength: Int) {
    /** Whether the character is part of a word, not one by itself or none. */
    val makesWord: Boolean get() = wordLength > 1
}

/**
 * Tells how well a text reads with one character or another in the same place, by the words of the
 * dictionaries that it then consists of and by how common these are.
 */
class WordFit(private val source: TermSource, private val frequencies: WordFrequencies) {
    /** What a character may be, and whether it [makesWord] with those around it. */
    class Suggestion(val char: String, val makesWord: Boolean)

    /**
     * [candidates] for the character [length] long at [at] in [text], the likeliest first: those
     * with which the text reads best, weighed against how much they look like what is on the screen.
     * That puts the ones that make a word first, above all a common one, but also keeps a
     * character that is a word by itself (は, say) before one that makes a rare word by chance.
     */
    fun rank(candidates: List<CharSuggestions.Likeness>, text: String, at: Int, length: Int, language: Language): List<Suggestion> {
        if (candidates.isEmpty() || at + length > text.length) return candidates.map { Suggestion(it.char, false) }
        val readings = readings(text, at, at + length, candidates.map { it.char }, language)
        val weight = if (language == Language.KOREAN) KOREAN_WEIGHT else WEIGHT
        return candidates
            .sortedByDescending { it.likeness - weight * readings.getValue(it.char).cost }
            .map { Suggestion(it.char, readings.getValue(it.char).makesWord) }
    }

    /**
     * How [text] reads with each of [characters] in place of what is from [start] to [end]. The
     * dictionaries are searched for all of them together, which is much faster than one by one.
     */
    internal fun readings(text: String, start: Int, end: Int, characters: Collection<String>, language: Language): Map<String, Reading> {
        if (language == Language.KOREAN) return korean(text, start, end, characters)
        // The words around the character are never longer, nor go beyond punctuation.
        val before = text.substring(maxOf(0, start - MAX_WORD), start).let { s -> s.drop(s.indexOfLast(::isBreak) + 1) }
        val after = text.substring(end, minOf(text.length, end + MAX_WORD)).let { s -> s.take(s.indexOfFirst(::isBreak).let { if (it < 0) s.length else it }) }
        val pieces = HashSet<String>()
        for (part in listOf(before, after)) for (i in part.indices) for (j in i + 1..part.length) pieces.add(part.substring(i, j))
        for (c in characters) forEachPiece(before, c, after) { _, _, piece -> pieces.add(piece) }
        val costs = costsOf(pieces, language)
        fun costOf(piece: String) = costs[piece] ?: UNKNOWN * piece.length

        // What is before and after it costs the same for all: up to each place, and from there on.
        val upTo = FloatArray(before.length + 1)
        for (j in 1..before.length) upTo[j] = (0 until j).minOf { i -> upTo[i] + costOf(before.substring(i, j)) }
        val from = FloatArray(after.length + 1)
        for (i in after.length - 1 downTo 0) from[i] = (i + 1..after.length).minOf { j -> costOf(after.substring(i, j)) + from[j] }
        return characters.associateWith { c ->
            var best = Reading(Float.MAX_VALUE, 0)
            forEachPiece(before, c, after) { i, j, piece ->
                val cost = upTo[i] + costOf(piece) + from[j]
                if (cost < best.cost) best = Reading(cost, if (piece in costs) piece.length - c.length + 1 else 0)
            }
            best
        }
    }

    /** The pieces of the text that have the character [c] in them: from place i of [before] to place j of [after]. */
    private inline fun forEachPiece(before: String, c: String, after: String, action: (Int, Int, String) -> Unit) {
        for (i in before.length downTo 0) for (j in 0..after.length) {
            if (before.length - i + j < MAX_WORD) action(i, j, before.substring(i) + c + after.substring(0, j))
        }
    }

    /** What [piece] can be a form of; [cost] is for that being less likely than what is written. */
    private class Form(val piece: String, val of: Deinflection, val cost: Float)

    /** What those of [pieces] cost that are words or forms of one (about -log10 of how often the word occurs). */
    private fun costsOf(pieces: Set<String>, language: Language): Map<String, Float> {
        val japanese = language == Language.JAPANESE
        val forms = HashMap<String, MutableList<Form>>()
        fun add(form: Form) = forms.getOrPut(form.of.text) { ArrayList(1) }.add(form)
        for (piece in pieces) {
            if (!japanese) {
                add(Form(piece, Deinflection(piece, 0, emptyList()), 0f))
                continue
            }
            for (form in Deinflector.deinflect(piece)) add(Form(piece, form, form.reasons.size * FORM))
            // Many words are written in katakana now and then (ネコ).
            val hiragana = Cjk.katakanaToHiragana(piece)
            if (hiragana != piece && piece.all(::isKana)) add(Form(piece, Deinflection(hiragana, 0, emptyList()), IN_KATAKANA))
        }
        val costs = HashMap<String, Float>()
        fun found(row: TermRow, key: String, more: Float) {
            val word = costOf(row, key, language) + more
            for (form in forms[key] ?: return) {
                if (form.of.conditions != 0 && Deinflector.conditionsFromRules(row.rules) and form.of.conditions == 0) continue
                val cost = word + form.cost
                if (cost < (costs[form.piece] ?: Float.MAX_VALUE)) costs[form.piece] = cost
            }
        }
        // Only words all in kana can be how an entry is read.
        val (kana, others) = forms.keys.partition { japanese && it.all(::isKana) }
        for (row in source.findTerms(others, language, includeReadings = false)) found(row, row.expression, 0f)
        for (row in if (kana.isEmpty()) emptyList() else source.findTerms(kana, language, includeReadings = true)) {
            found(row, row.expression, 0f)
            if (row.reading != row.expression) found(row, row.reading, READING)
        }
        return costs
    }

    private fun costOf(row: TermRow, word: String, language: Language): Float {
        val common = frequencies.of(word, language) ?: frequencies.of(row.expression, language) ?: row.alt?.let { frequencies.of(it, language) } ?: return RARE
        return COMMONEST + (1 - common) * RANGE
    }

    private fun korean(text: String, start: Int, end: Int, characters: Collection<String>): Map<String, Reading> {
        // Each time, what was missing is looked up for all the characters together. (A word joined
        // across a line break is only found then, and what it consists of the next time.)
        val rows = HashMap<String, List<TermRow>>()
        val missing = HashSet<String>()
        val lookup = KoreanLookup(Words { keys -> keys.flatMap { rows[it] ?: emptyList<TermRow>().also { _ -> missing.add(it) } } })
        while (true) {
            val readings = characters.associateWith { c -> lookup.read(text.replaceRange(start, end, c), start) }
            if (missing.isEmpty()) return readings
            val found = source.findTerms(missing, Language.KOREAN, includeReadings = false).groupBy { it.expression }
            missing.associateWithTo(rows) { found[it].orEmpty() }
            missing.clear()
        }
    }

    private class Words(private val find: (Collection<String>) -> List<TermRow>) : TermSource {
        override fun findTerms(keys: Collection<String>, language: Language, includeReadings: Boolean) = find(keys)
        override fun findTermsByExpression(dictionary: DictionaryRef, expressions: Collection<String>) = emptyList<TermRow>()
        override fun findTermMeta(expressions: Collection<String>, language: Language) = emptyList<TermMetaRow>()
        override fun findKanji(characters: Collection<String>, language: Language) = emptyList<KanjiRow>()
    }

    private fun isKana(c: Char) = Cjk.isKana(c.code)

    private fun isBreak(c: Char) = Cjk.isScanTerminator(c.code) || c.isWhitespace()

    companion object {
        /** How many characters words have at most, as far as this goes. */
        const val MAX_WORD = 8

        /** Costs: of the commonest word, how much more the rarest in the tables has, of words that aren't there, and of a character that is no word. */
        private const val COMMONEST = 2.5f
        private const val RANGE = 5.55f
        private const val RARE = 9f
        private const val UNKNOWN = 11f

        /** What each step of a form adds, and a word being written as it is read, or in katakana. */
        private const val FORM = 0.3f
        private const val READING = 1f
        private const val IN_KATAKANA = 0.5f

        /** How much the cost counts against how much a character looks like the image; [KoreanLookup] has its own costs. */
        private const val WEIGHT = 0.04f
        private const val KOREAN_WEIGHT = 0.008f
    }
}
