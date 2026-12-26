package io.github.ivoryprd.shoten.reverse

import kotlin.math.pow

/** English words to find entries by, and how well the glosses of an entry say the same. */
class MeaningQuery(val text: String) {
    /** The words, without a leading "to" or article. */
    val words: List<String>

    /** Whether it is "to" do something. */
    private val isVerb: Boolean

    /** The words that may stand for each of [words] in a gloss, and how well (see [English.related]). */
    private val forms: List<MutableMap<String, Float>>
    private val weights: FloatArray
    private val joined: String

    init {
        val all = tokens(text)
        words = all.drop(English.coreStart(all)).take(MAX_WORDS)
        isVerb = all.size > 1 && all[0] == "to"
        forms = words.map { LinkedHashMap(English.related(it)) }
        weights = weights(words, LIGHT_ASKED)
        joined = words.joinToString("")
    }

    val isEmpty: Boolean get() = words.isEmpty()

    /** Which of [words] to search for: those that say something or, if none does, all of them. */
    val keys: List<Int> = words.indices.filter { weights[it] == 1f }

    fun formsOf(key: Int): Map<String, Float> = forms[key]

    /** All words as one, as some dictionaries may write them (website, web site); null if there is only one. */
    val compound: String? get() = joined.takeIf { words.size > 1 }

    /** Lets words that only begin with the one at [key] stand for it: it may not be fully typed yet. */
    fun complete(key: Int, with: Collection<String>) {
        for (word in with) forms[key].putIfAbsent(word, UNFINISHED)
    }

    /** Whether [word] of a gloss is one of those searched for. */
    fun isMatch(word: String): Boolean = keys.any { word in forms[it] } || word == joined

    /** Where in [text], as a dictionary has it, there are words searched for. */
    fun matchesIn(text: CharSequence): List<IntRange> {
        val found = ArrayList<IntRange>()
        fun add(from: Int, to: Int) {
            val last = found.lastOrNull()
            // The words of "ice cream" are one match.
            if (last != null && from - last.last == 2 && text[from - 1] in BETWEEN) found[found.size - 1] = last.first until to else found.add(from until to)
        }
        // The word before, which may belong to the next (e-mail, web site).
        var before: String? = null
        var beforeFrom = 0
        var i = 0
        while (i < text.length) {
            if (!English.isWordChar(text[i])) {
                if (text[i] !in BETWEEN || i > 0 && text[i - 1] in BETWEEN) before = null
                i++
                continue
            }
            val from = i
            while (i < text.length && (English.isWordChar(text[i]) || text[i] in APOSTROPHES)) i++
            while (text[i - 1] in APOSTROPHES) i--
            val word = English.normalize(English.fold(text.substring(from, i)).lowercase())
            before = when {
                isMatch(word) -> { add(from, i); null }
                before != null && isMatch(before + word) -> { add(beforeFrom, i); null }
                else -> word
            }
            beforeFrom = from
        }
        return found
    }

    /** How well [glosses] match: 1 for the very meaning searched for as the first one of the entry, 0 for not at all. */
    fun match(glosses: List<Gloss>): Float = best(glosses)?.second ?: 0f

    /** The one of [glosses] that matches best, and how well; null if none does. */
    fun best(glosses: List<Gloss>): Pair<Gloss, Float>? {
        var best: Gloss? = null
        var most = 0f
        // What the kinds named in a sense leave open: "railway station; train station" are more
        // about a station than either of them.
        var open = 1f
        var sense = -1
        for (gloss in glosses) {
            if (gloss.sense != sense) open = 1f
            sense = gloss.sense
            val factor = gloss.weight * if (isVerb && !gloss.isVerb) NOT_A_VERB else 1f
            if (factor <= most) continue
            var likeness = factor * match(gloss)
            if (isKind(gloss)) {
                open *= 1 - likeness
                likeness = 1 - open
            }
            if (likeness > most) {
                best = gloss
                most = likeness
            }
        }
        return best?.let { it to most }
    }

    /** Whether [gloss] is a kind of what is searched for: a "train station" for "station". */
    private fun isKind(gloss: Gloss): Boolean {
        val more = gloss.words.size - words.size
        return more > 0 && !gloss.isVerb && !English.isLight(gloss.words[more - 1]) && words.indices.all { gloss.words[more + it] in forms[it] }
    }

    private fun match(gloss: Gloss): Float {
        val full = gloss.withRemarks ?: return likeness(gloss.words, gloss.isVerb)
        val whole = likeness(full, gloss.isVerb)
        return maxOf(REMARKED * likeness(gloss.words, gloss.isVerb), if (whole > PARTIAL) REMARKED * whole else IN_REMARK * whole)
    }

    private fun likeness(gloss: List<String>, verb: Boolean): Float {
        if (gloss.size == words.size) {
            var product = 1f
            for (i in words.indices) product *= forms[i][gloss[i]] ?: 0f
            if (product > 0) return product
        } else if (gloss.joinToString("") == joined) {
            return JOINED
        }
        val glossWeights = weights(gloss)
        val head = head(gloss, glossWeights, verb)
        var covered = 0f
        var asked = 0f
        var alike = 0f
        var last = -1
        var adjacent = true
        var hasHead = false
        for (i in words.indices) {
            val at = find(forms[i], gloss, last + 1)
            if (at < 0) {
                if (weights[i] == 1f) adjacent = false
                continue
            }
            if (last >= 0 && at != last + 1) adjacent = false
            last = at
            covered += glossWeights[at]
            asked += weights[i]
            alike += weights[i] * forms[i].getValue(gloss[at])
            if (at == head) hasHead = true
        }
        if (asked == 0f) return 0f
        val share = asked / weights.sum()
        return alike / asked * share * share * share * partial(minOf(1f, covered / glossWeights.sum()), hasHead) * if (adjacent) 1f else SCATTERED
    }

    /** Where in [gloss] one of [forms] is, from [from] on if it is there, or -1. */
    private fun find(forms: Map<String, Float>, gloss: List<String>, from: Int): Int {
        for (i in from until gloss.size) if (gloss[i] in forms) return i
        for (i in 0 until minOf(from, gloss.size)) if (gloss[i] in forms) return i
        return -1
    }

    companion object {
        private const val MAX_WORDS = 8

        /** What words like "of" count for in a gloss, and in what is searched for. */
        private const val LIGHT = 0.2f
        private const val LIGHT_ASKED = 0.1f
        private const val UNFINISHED = 0.6f
        private const val NOT_A_VERB = 0.8f
        private const val REMARKED = 0.97f
        private const val IN_REMARK = 0.4f
        private const val JOINED = 0.98f
        private const val SCATTERED = 0.7f
        private const val PARTIAL = 0.9f
        private const val SHARE_EXPONENT = 1.3f
        private const val NOT_HEAD = 0.8f
        private const val BETWEEN = " -"
        private const val APOSTROPHES = "'’"
        private val PREPOSITIONS = "of in on at for by with from to that which as".split(' ').toHashSet()

        private fun tokens(text: String): List<String> {
            val out = ArrayList<String>()
            var prefix = ""
            val parts = English.fold(text).lowercase().map { if (English.isWordChar(it) || it == '\'') it else ' ' }.joinToString("").split(' ')
            for (part in parts) {
                val word = prefix + English.normalize(part.trim('\''))
                prefix = ""
                if (word.isEmpty()) continue
                // "e mail" and "t-shirt" are compared as "email" and "tshirt".
                if (word.length == 1 && English.isPrefix(word) && word != "a" && word != "i") prefix = word else out.add(word)
            }
            if (prefix.isNotEmpty()) out.add(prefix)
            return out
        }

        /** What each of [words] counts for: little for "of" and the like, unless there is nothing else. */
        fun weights(words: List<String>, light: Float = LIGHT): FloatArray {
            val out = FloatArray(words.size) { if (English.isLight(words[it])) light else 1f }
            if (out.none { it == 1f }) out.fill(1f)
            return out
        }

        /** The word that a gloss is about: "station" of "railway station" and "station in Tokyo", "eat" of "to eat breakfast". */
        fun head(gloss: List<String>, weights: FloatArray, verb: Boolean): Int {
            if (verb) return weights.indexOfFirst { it == 1f }
            var end = gloss.size
            for (i in 1 until gloss.size) {
                if (gloss[i] in PREPOSITIONS) {
                    end = i
                    break
                }
            }
            for (i in end - 1 downTo 0) if (weights[i] == 1f) return i
            return weights.indexOfLast { it == 1f }
        }

        /** How well words match that are only a [share] of a gloss. */
        fun partial(share: Float, hasHead: Boolean): Float = share.pow(SHARE_EXPONENT) * if (hasHead) 1f else NOT_HEAD

        /** Calls [add] with each word worth searching for in [gloss], and how well it matches by itself. */
        fun eachWord(gloss: Gloss, add: (String, Float) -> Unit) {
            val remarked = if (gloss.withRemarks != null) REMARKED else 1f
            each(gloss.words, gloss.isVerb, remarked * gloss.weight, null, add)
            gloss.withRemarks?.let { each(it, gloss.isVerb, IN_REMARK * gloss.weight, gloss.words, add) }
            for (word in gloss.compounds) add(word, JOINED * gloss.weight)
        }

        private fun each(words: List<String>, verb: Boolean, weight: Float, but: List<String>?, add: (String, Float) -> Unit) {
            if (words.size == 1) {
                if (but == null || words[0] !in but) add(words[0], weight)
                return
            }
            val weights = weights(words)
            val total = weights.sum()
            val head = head(words, weights, verb)
            for ((i, word) in words.withIndex()) {
                if (weights[i] < 1f || but != null && word in but) continue
                add(word, weight * partial(weights[i] / total, i == head))
            }
        }
    }
}
