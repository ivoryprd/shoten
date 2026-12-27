package io.github.ivoryprd.shoten.lookup

import io.github.ivoryprd.shoten.util.Cjk
import io.github.ivoryprd.shoten.util.Hangul

/**
 * Finds the Korean word that a character belongs to. Korean has spaces between words, but what is
 * between them is more than a word: a noun with its particles, a verb with its endings, often
 * several nouns in a row. So unlike in Japanese and Chinese, the scan doesn't start at the
 * character but at the start of its word, and the whole word is taken apart ([KoreanDeinflector]),
 * together with the words after it if that makes an expression (고속 도로) or a verb with helper
 * verbs (할 수 있다). A word that isn't found as a whole is split into the likeliest pieces.
 */
internal class KoreanLookup(private val source: TermSource) {

    /** The [matches] for a character, in no order, and the [text] with its line breaks settled. */
    class Found(val text: String, val matches: List<TermMatch>)

    /** Part of the text and a word it can be a form of. */
    private class Candidate(val start: Int, val end: Int, val form: Deinflection)

    /**
     * Looks up the word at [at] in [raw], which should include the text before and after it. A line
     * break in [raw] is one that may be in the middle of a word.
     */
    fun find(raw: String, at: Int): Found {
        if (at !in raw.indices) return Found(raw, emptyList())
        val text = settleBreaks(raw, at)
        if (!isWordChar(text[at])) return Found(text, emptyList())
        var start = at
        while (start > 0 && at - start < MAX_BEFORE && isInWord(text[start - 1])) start--
        while (!isWordChar(text[start])) start++
        val end = wordEnd(text, start)

        // The whole word, also together with the words after it (and those alone, to compare).
        val candidates = ArrayList<Candidate>()
        val words = arrayListOf(start to end)
        while (true) {
            val (from, to) = words.last()
            if (from != start) for (form in KoreanDeinflector.deinflect(plain(text, from, to))) candidates.add(Candidate(from, to, form))
            for (form in KoreanDeinflector.deinflect(plain(text, start, to))) candidates.add(Candidate(start, to, form))
            if (text.getOrNull(to) != ' ' || to - start >= MAX_LENGTH) break
            val next = wordEnd(text, to + 1)
            if (next == to + 1) break
            words.add(to + 1 to next)
        }
        val matches = match(candidates).values
        // What the words up to each one cost apart: together they should not be much less likely.
        val apart = HashMap<Int, Int>()
        words.fold(APART) { sum, (from, to) ->
            (sum + (matches.filter { it.start == from && it.start + it.sourceLength == to }.minOfOrNull { it.cost } ?: UNKNOWN)).also { apart[to] = it }
        }
        val whole = matches.filter { m -> m.start == start && (m.sourceLength == end - start || m.cost <= apart.getValue(start + m.sourceLength)) }
        if (whole.isNotEmpty()) {
            // Also the words within it (대학 and 학생 in 대학생), but not in its particles or endings.
            val stem = if (whole.any { it.sourceLength > end - start }) end else start + stemLength(text, start, end, whole)
            return Found(text, likely(whole) + within(text, start, stem, at))
        }
        val (from, to, piece) = split(text, start, end, at)
        val found = likely(piece) + within(text, from, if (piece.isEmpty()) to else from + stemLength(text, from, to, piece), at)
        if (found.isNotEmpty() || isCut(text, at) || isCut(text, at + 1)) return Found(text, found)
        // Single syllables say little, so only if there is nothing else.
        return Found(text, match(listOf(Candidate(at, at + 1, Deinflection(text.substring(at, at + 1), 0, emptyList())))).values.toList())
    }

    /** How much of the text [from]..[to] is the word that [matches] found itself, without its particles or endings. */
    private fun stemLength(text: String, from: Int, to: Int, matches: List<TermMatch>): Int =
        text.substring(from, to).commonPrefixWith(matches.minWith(ORDER).row.expression).length

    /** [matches] without the far-fetched forms, where the same text is more likely something else. */
    private fun likely(matches: List<TermMatch>): List<TermMatch> {
        val best = matches.groupBy { it.sourceLength }.mapValues { (_, m) -> m.minOf { it.cost } }
        return matches.filter { it.reasons.isEmpty() || it.cost <= best.getValue(it.sourceLength) + FAR_FETCHED }
    }

    /**
     * Text can wrap in the middle of a word or at a space, which looks the same. The word is joined
     * if that makes one, or else ends there. The text keeps its length: [JOINER] takes the break's place.
     */
    private fun settleBreaks(raw: String, at: Int): String {
        if ('\n' !in raw) return raw
        val text = StringBuilder(raw)
        for (i in text.indices) {
            if (text[i] != '\n') continue
            text[i] = ' '
            var from = i
            while (from > 0 && isInWord(text[from - 1])) from--
            var to = i + 1
            while (to < text.length && isWordChar(text[to])) to++
            if (from == i || to == i + 1 || to <= at || i > at + MAX_LENGTH || to - from > MAX_LENGTH) continue
            val joined = plain(text, from, i) + text.substring(i + 1, to)
            if (match(KoreanDeinflector.deinflect(joined).map { Candidate(0, joined.length, it) }).isNotEmpty()) text[i] = JOINER
        }
        return text.toString()
    }

    /** The dictionary entries for [candidates]: for each entry and part of the text, the likeliest match. */
    private fun match(candidates: List<Candidate>): Map<Any, TermMatch> {
        if (candidates.isEmpty()) return emptyMap()
        val byWord = candidates.groupBy { it.form.text }
        val best = LinkedHashMap<Any, TermMatch>()
        for (row in source.findTerms(byWord.keys, Language.KOREAN, includeReadings = false)) {
            val conditions = conditionsOf(row)
            for (c in byWord[row.expression] ?: continue) {
                if (c.form.conditions != 0 && conditions and c.form.conditions == 0) continue
                val m = TermMatch(row, c.end - c.start, c.form.reasons, variant = 0, byReading = false, c.start, costOf(row) + costOfForm(row, c.form))
                val key = listOf(row.dictionary.id, row.rowId, c.start, c.end)
                val old = best[key]
                if (old == null || m.cost < old.cost) best[key] = m
            }
        }
        return best
    }

    /** The words of two or more syllables in the text [from]..[to] that include the character at [at], as they stand. */
    private fun within(text: String, from: Int, to: Int, at: Int): List<TermMatch> {
        if (at !in from until to) return emptyList()
        val candidates = ArrayList<Candidate>()
        for (i in from..at) for (j in at + 1..to) {
            if (isCut(text, i) || isCut(text, j)) continue
            val word = plain(text, i, j)
            if (word.length > 1) candidates.add(Candidate(i, j, Deinflection(word, 0, emptyList())))
        }
        return match(candidates).values.map { TermMatch(it.row, it.sourceLength, it.reasons, WITHIN, false, it.start, it.cost) }
    }

    /**
     * Splits the word [start]..[end], which isn't in the dictionaries, into the likeliest pieces
     * that are (환경오염이 into 환경 and 오염이), and returns the one at [at] and its matches.
     */
    private fun split(text: String, start: Int, end: Int, at: Int): Split {
        val candidates = ArrayList<Candidate>()
        for (i in start until end) for (j in i + 1..minOf(end, i + MAX_PIECE)) {
            if (!isWordChar(text[i]) || !isWordChar(text[j - 1]) || isCut(text, i) || isCut(text, j)) continue
            for (form in KoreanDeinflector.deinflect(plain(text, i, j))) candidates.add(Candidate(i, j, form))
        }
        val pieces = match(candidates).values
            .map { m -> TermMatch(m.row, m.sourceLength, m.reasons, 0, false, m.start, costOfPiece(m, start, end)) }
            .groupBy { it.start to it.start + it.sourceLength }
        // The cheapest way to each position: with a piece from the dictionaries, or one that isn't known.
        val cost = IntArray(end + 1) { Int.MAX_VALUE }
        val from = IntArray(end + 1)
        cost[start] = 0
        for (j in start + 1..end) for (i in start until j) {
            val c = cost[i] + minOf(costOfUnknown(text, i, j), pieces[i to j]?.minOf { it.cost } ?: Int.MAX_VALUE)
            if (c < cost[j]) {
                cost[j] = c
                from[j] = i
            }
        }
        var to = end
        while (from[to] > at) to = from[to]
        val unknown = costOfUnknown(text, from[to], to)
        return Split(from[to], to, pieces[from[to] to to]?.takeIf { p -> p.minOf { it.cost } <= unknown }.orEmpty(), cost[end])
    }

    /** A piece of a word, from [start] to [end], and what all of the word's pieces cost. */
    private data class Split(val start: Int, val end: Int, val matches: List<TermMatch>, val cost: Int)

    /**
     * How likely the word at [at] in [raw] (see [find]) is, with whatever is attached to it. A
     * syllable is not part of a word just because it has particles (코에서) or can be a rare form
     * with some (걺에서).
     */
    fun read(raw: String, at: Int): Reading {
        if (at !in raw.indices || !isWordChar(raw[at])) return Reading((PIECE + UNKNOWN).toFloat(), 0)
        val text = settleBreaks(raw, at)
        var start = at
        while (start > 0 && at - start < MAX_BEFORE && isInWord(text[start - 1])) start--
        while (!isWordChar(text[start])) start++
        val piece = split(text, start, wordEnd(text, start), at)
        val best = piece.matches.minByOrNull { it.cost } ?: return Reading(piece.cost.toFloat(), 0)
        val word = best.row.expression
        val isWord = word.length > (if (isVerb(best.row)) 2 else 1) || isVerb(best.row) && best.cost <= PIECE + LIKELY_FORM
        return Reading(piece.cost.toFloat(), if (isWord) piece.end - piece.start else 1)
    }

    companion object {
        /** Stands for a line break in the middle of a word: a character without width. */
        const val JOINER = '\u2060'

        /** Why KRDICT points from one entry to another, in English. */
        val REDIRECTS = mapOf(
            "이형태" to "variant",
            "변이형" to "variant",
            "붙여쓰기" to "without a space",
            "문법‧표현" to "expression",
        )

        /** The [TermMatch.variant] of words within the word that was looked for. */
        private const val WITHIN = 1

        private const val MAX_BEFORE = 16
        private const val MAX_LENGTH = 24
        private const val MAX_PIECE = 12

        /** The word itself first, then by length, then by how likely it is. */
        val ORDER: Comparator<TermMatch> = compareBy(
            { it.variant },
            { -it.sourceLength },
            { it.cost },
            { -it.row.expression.length },
            { it.row.dictionary.priority },
            { -it.row.score },
            { it.row.rowId },
        )

        // --- How likely a word is ---------------------------------------------------------------

        // Costs by the level of a word, from none to three stars (the scores of KRDICT are 0-99 for
        // words without a star, 100-199 with one, and so on). Rare nouns look like forms of common
        // verbs more often than the other way around. Fitted to KRDICT's example sentences.
        private val VERB_COSTS = intArrayOf(8, 6, 5, 0)
        private val OTHER_COSTS = intArrayOf(13, 12, 5, 0)
        private const val UNKNOWN_LEVEL = 8

        /** For a noun of one syllable with particles, which is more often something else. */
        private const val SHORT = 3
        private const val AFFIX = 15

        /** What a form of a verb with a stem of one syllable costs at most that isn't likely by chance (갔어요, but not 걺에서). */
        private const val LIKELY_FORM = 15

        /** How much less likely than apart words can be together. */
        private const val APART = 8

        /** How much less likely than the best one a form can be. */
        private const val FAR_FETCHED = 13

        // For the pieces of a word.
        private const val PIECE = 10
        private const val SHORT_PIECE = 14
        private const val SHORT_AFFIX = 4
        private const val INNER_FORM = 6
        private const val UNKNOWN = 20
        private const val UNKNOWN_SYLLABLE = 10

        private fun tags(row: TermRow) = row.definitionTags.replace('\u00A0', ' ')

        fun isAffix(row: TermRow) = tags(row).contains("Affix")

        /** What kind of word [row] is, for the particles and endings it can take. */
        fun conditionsOf(row: TermRow): Int =
            if (row.rules.isEmpty() && tags(row).let { t -> AS_THEY_STAND.any { it in t } }) 0 else KoreanDeinflector.conditionsFromRules(row.rules, row.expression)

        /** KRDICT's tags of words that don't take particles or endings. */
        private val AS_THEY_STAND = listOf("Affix", "Determiner", "Ending of a Word", "Expression", "Particle")

        private fun isVerb(row: TermRow) = row.rules.split(' ').any { it == "v" || it == "adj" }

        /** How rare the word itself is. */
        fun costOf(row: TermRow): Int {
            val level = if (row.score == 0) UNKNOWN_LEVEL else (if (isVerb(row)) VERB_COSTS else OTHER_COSTS)[(row.score / 100).coerceIn(0, 3)]
            return level + if (isAffix(row)) AFFIX else 0
        }

        /** How unlikely [form] is for the word [row]. */
        fun costOfForm(row: TermRow, form: Deinflection): Int =
            form.cost + if (form.reasons.isNotEmpty() && row.expression.length == 1 && row.expression !in SHORT_AND_COMMON) SHORT else 0

        private val SHORT_AND_COMMON = setOf("나", "너", "저", "이", "그", "뭐", "걔", "얘", "쟤", "것", "거", "수")

        /** Pronouns, numerals and bound nouns (명, 년): short words that often stand next to others without a space. */
        private fun isClosed(row: TermRow) = row.rules.split(' ').contains("pn")

        /** What [m] costs as a piece of the word [start]..[end]. */
        private fun costOfPiece(m: TermMatch, start: Int, end: Int): Int {
            val affix = isAffix(m.row)
            val short = if (m.row.expression.length > 1) 0 else if (affix || isClosed(m.row)) SHORT_AFFIX else SHORT_PIECE
            return PIECE + m.cost + short -
                (if (affix && m.sourceLength < end - start) AFFIX else 0) +
                (if (m.reasons.isNotEmpty() && m.start + m.sourceLength < end) INNER_FORM else 0)
        }

        private fun costOfUnknown(text: String, from: Int, to: Int): Int =
            // A number or a Latin word is a piece of its own.
            if ((from until to).none { Hangul.isSyllable(text[it]) }) PIECE else UNKNOWN + (to - from) * UNKNOWN_SYLLABLE

        // --- Text -------------------------------------------------------------------------------

        fun isWordChar(c: Char): Boolean = c.isLetterOrDigit()

        private fun isInWord(c: Char) = isWordChar(c) || c == JOINER

        /** Whether [i] is in the middle of a Latin word or a number (but not between them: 3kg). */
        private fun isCut(text: String, i: Int) =
            i in 1 until text.length && Cjk.isLatin(text[i - 1]) && Cjk.isLatin(text[i]) && text[i - 1].isDigit() == text[i].isDigit()

        private fun wordEnd(text: String, from: Int): Int {
            var i = from
            while (i < text.length && isInWord(text[i]) && i - from < MAX_LENGTH) i++
            return i
        }

        /** The text without the line breaks in it. */
        private fun plain(text: CharSequence, from: Int, to: Int): String = buildString(to - from) {
            for (i in from until to) if (text[i] != JOINER) append(text[i])
        }
    }
}
