package io.github.ivoryprd.shoten.lookup

import io.github.ivoryprd.shoten.util.Hangul
import java.util.PriorityQueue

/**
 * Rule-based Korean parser: takes the particles off nouns and the endings and helper verbs off
 * verbs and adjectives, down to the form that dictionaries list (학교에서는 → 학교, 먹었어요 → 먹다).
 *
 * The rules work on the letters of the text (먹었어요 is ㅁㅓㄱㅇㅓㅆㅇㅓㅇㅛ), because an ending
 * often shares a syllable with the stem (가 + ㅂ니다 = 갑니다). Each rule takes an ending off and
 * says how it was attached; [restore] then works out which stems could be behind what is left, with
 * the irregular verbs (들어 → 들다 or 듣다). Endings that come before others (past, honorific …)
 * and helper verbs (먹고 있다) inflect like verbs, so they are rules from one dictionary form to
 * another, and are chained.
 */
object KoreanDeinflector {
    // What kind of word a candidate is (these match the "rules" of dictionary entries).
    const val VERB = 1 shl 0
    const val ADJECTIVE = 1 shl 1
    const val COPULA = 1 shl 2 // 이다

    /** Anything that takes particles: nouns, pronouns, numerals, and some adverbs. */
    const val NOUN = 1 shl 3

    /** The 하다 that is left out of 먹는다(고 하)는; not a word of its own. */
    private const val QUOTING = 1 shl 4

    private const val PREDICATE = VERB or ADJECTIVE or COPULA
    private const val DICTIONARY = PREDICATE or NOUN
    private const val ANY = DICTIONARY or QUOTING

    // What a rule can be applied to.
    private const val TEXT = 1 shl 0 // the text as found
    private const val WORD = 1 shl 1 // a dictionary form that another rule left
    private const val FINAL = 1 shl 2 // a complete form that 요 was taken off
    private const val LINK = 1 shl 3 // a verb form that a particle was taken off (먹고 of 먹고는)
    private const val QUOTE = 1 shl 4 // a plain sentence that is quoted (먹는다 of 먹는다고)

    private const val MAX_STATES = 600

    // Costs of the rules, for telling the likely readings of a word from the far-fetched ones.
    private const val USUAL = 10
    private const val COMMON = 8
    private const val CHEAP = 4
    private const val RARE = 20
    private const val IRREGULAR = 2
    private const val HELPER = 6 // a helper verb: with a space before it, there is little else it can be
    private const val LOOSE = 6 // spellings that aren't standard
    private const val NO_SPACE = 3 // a space left out

    /** How an ending is attached, which decides what can have been the stem. */
    private enum class Attach {
        /** Nothing to restore: what is left is the word. */
        WHOLE,
        /** The same after a consonant only, a vowel only, or a vowel or ㄹ (로). */
        AFTER_TAIL, AFTER_VOWEL, AFTER_VOWEL_OR_L,
        /** Right after the stem (먹고, 가고), or after a consonant only (먹습니다). */
        STEM, STEM_TAIL,
        /** The same for endings with ㄴ, before which ㄹ is dropped (사는 of 살다). */
        STEM_N,
        /** After 으 (먹으면, 들으면 of 듣다). */
        EU,
        /** Without 으, after a vowel or ㄹ (가면, 살면), or with ㄹ dropped (사니 of 살다). */
        NO_EU, NO_EU_DROP,
        /** After the 아/어 form (먹어서, 가서, 도와서). */
        A,
        /** After 이다, whose 이 may be missing after a vowel (학생이라서, 의사라서), and 아니다. */
        COPULA,
    }

    private class State(val letters: String, val form: Int, val classes: Int, val reasons: List<String>, val cost: Int)

    private class Rule(
        val attach: Attach,
        /** What the rule applies to. */
        val forms: Int,
        /** The classes it applies to. */
        val classes: Int,
        val outForm: Int,
        /** The classes of the result, or 0 for the same as before. */
        val outClasses: Int,
        /** Letters to put back before restoring the stem. */
        val put: String,
        val reason: String?,
        /** How unlikely it is; [USUAL] for an ordinary ending. */
        val cost: Int,
        val accept: ((String) -> Boolean)?,
    )

    // Lazy because the tables below are initialized after these properties.
    private val rules: Map<String, List<Rule>> by lazy { RuleSet().apply { build() }.rules }
    private val longest: Int by lazy { rules.keys.maxOf { it.length } }

    /** Maps the "rules" of the dictionary entry for [expression] to what kind of word it is. */
    fun conditionsFromRules(rules: String?, expression: String): Int {
        var mask = 0
        for (token in rules.orEmpty().split(' ')) {
            mask = mask or when (token) {
                "v" -> VERB
                "adj" -> ADJECTIVE
                "ida" -> COPULA
                "n", "pn" -> NOUN
                else -> 0
            }
        }
        if (mask != 0) return mask
        // Entries without rules are mostly nouns and adverbs, but …다 can be a verb or adjective.
        return if (expression.length > 1 && expression.endsWith("다")) NOUN or VERB or ADJECTIVE else NOUN
    }

    /** All the words that [text] can be a form of, starting with the text itself. */
    fun deinflect(text: String): List<Deinflection> {
        if (text.isEmpty()) return emptyList()
        val out = arrayListOf(Deinflection(text, 0, emptyList()))
        if (text.none { Hangul.isSyllable(it) } || text.any { Hangul.isConsonant(it) || Hangul.isVowel(it) }) return out
        // The cheapest way to each word is found first.
        val settled = HashMap<String, Int>()
        val queue = PriorityQueue<State>(32, compareBy { it.cost })
        queue.add(State(Hangul.letters(text), TEXT, ANY, emptyList(), 0))
        while (settled.size < MAX_STATES) {
            val state = queue.poll() ?: break
            val key = state.letters + state.form
            val known = settled[key] ?: 0
            val classes = state.classes and known.inv()
            if (classes == 0) continue
            settled[key] = known or classes
            if (state.form == WORD && classes and DICTIONARY != 0) {
                out.add(Deinflection(Hangul.syllables(state.letters), classes and DICTIONARY, state.reasons, state.cost))
            }
            for (length in 0..minOf(longest, state.letters.length)) {
                val at = state.letters.length - length
                for (rule in rules[state.letters.substring(at)] ?: continue) {
                    if (state.form and rule.forms == 0) continue
                    val from = classes and rule.classes
                    if (from == 0) continue
                    val left = state.letters.substring(0, at)
                    if (rule.accept != null && !rule.accept.invoke(left)) continue
                    val reasons = if (rule.reason == null || rule.reason == state.reasons.firstOrNull()) state.reasons else listOf(rule.reason) + state.reasons
                    val cost = state.cost + rule.cost
                    restore(rule.attach, left + rule.put, if (rule.outClasses != 0) rule.outClasses else from) { letters, left, extra ->
                        queue.add(State(letters, rule.outForm, left, reasons, cost + extra))
                    }
                }
            }
        }
        return out
    }

    private const val DA = "ㄷㅏ"

    /**
     * Calls [out] with everything that [left] can come from, given how the ending is attached:
     * the word, its classes, and an extra cost if it is less likely.
     */
    private fun restore(attach: Attach, left: String, classes: Int, out: (String, Int, Int) -> Unit) {
        val last = left.lastOrNull() ?: return
        if (last == ' ') return
        val vowel = Hangul.isVowel(last)
        val tail = Hangul.isConsonant(last)
        when (attach) {
            Attach.WHOLE -> out(left, classes, 0)
            Attach.AFTER_TAIL -> if (!vowel) out(left, classes, 0)
            Attach.AFTER_VOWEL -> if (!tail) out(left, classes, 0)
            Attach.AFTER_VOWEL_OR_L -> if (!tail || last == 'ㄹ') out(left, classes, 0)
            Attach.STEM -> out(left + DA, widen(last, classes), 0)
            Attach.STEM_TAIL -> if (tail) out(left + DA, widen(last, classes), 0)
            Attach.STEM_N -> {
                out(left + DA, widen(last, classes), 0)
                if (vowel) droppedL(left, classes, out)
                if (vowel) droppedH(left, classes, out)
            }
            Attach.EU -> when {
                last == 'ㄹ' -> of(classes, VERB) { out(left.dropLast(1) + "ㄷㄷㅏ", it, 0) } // 들으면: 듣다
                tail -> out(left + DA, widen(last, classes), 0)
                vowel -> of(classes, VERB or ADJECTIVE) { out(left + "ㅅㄷㅏ", it, 0) } // 지으면: 짓다
            }
            Attach.NO_EU, Attach.NO_EU_DROP -> {
                val drop = attach == Attach.NO_EU_DROP
                if (tail && (last != 'ㄹ' || drop)) return
                out(left + DA, classes, 0)
                if (tail) return
                if (drop) droppedL(left, classes, out)
                droppedH(left, classes, out)
                // 도우면: 돕다
                if (left.endsWith("ㅇㅜ") && Hangul.isVowel(left.getOrElse(left.length - 3) { ' ' })) {
                    of(classes, VERB or ADJECTIVE) { out(left.dropLast(2) + "ㅂㄷㅏ", it, 0) }
                }
            }
            Attach.A -> restoreA(left, classes, out)
            Attach.COPULA -> when {
                left.endsWith("ㅇㅏㄴㅣ") -> out(left + DA, ADJECTIVE, 0)
                !tail -> out(left + DA, COPULA, 0)
            }
        }
    }

    /** 있다, 없다 and the past take the endings of verbs whatever they are (있는, 예뻤는데). */
    private fun widen(last: Char, classes: Int): Int =
        if (classes and PREDICATE != 0 && (last == 'ㅆ' || last == 'ㅄ')) classes or PREDICATE else classes

    private inline fun of(classes: Int, only: Int, block: (Int) -> Unit) {
        val left = classes and only
        if (left != 0) block(left)
    }

    /** 사는: 살다 */
    private inline fun droppedL(left: String, classes: Int, out: (String, Int, Int) -> Unit) =
        of(classes, VERB or ADJECTIVE) { out(left + "ㄹㄷㅏ", it, IRREGULAR) }

    /** 그런: 그렇다 */
    private inline fun droppedH(left: String, classes: Int, out: (String, Int, Int) -> Unit) {
        if (left.last() in "ㅏㅑㅓㅕ") of(classes, ADJECTIVE) { out(left + "ㅎㄷㅏ", it, IRREGULAR) }
    }

    /** What [form] can be the 아/어 form of. */
    private fun restoreA(form: String, classes: Int, out: (String, Int, Int) -> Unit) {
        val last = form.last()
        val lead = form.getOrElse(form.length - 2) { ' ' }
        val before = form.getOrElse(form.length - 3) { ' ' } // the letter before the last syllable, if that has no tail
        val both = VERB or ADJECTIVE
        fun base(drop: Int, add: String, mask: Int = both, cost: Int = 0) =
            of(classes, mask) { out(form.dropLast(drop) + add + DA, it, cost) }

        if (lead == 'ㅇ' && (last == 'ㅏ' || last == 'ㅓ') && before != ' ') {
            if (!Hangul.isVowel(before)) {
                out(form.dropLast(2) + DA, widen(before, classes), 0) // 먹어: 먹다
                if (before == 'ㄹ') base(3, "ㄷ", VERB) // 들어: 듣다
            } else {
                base(2, "ㅅ") // 지어: 짓다
                // 되어: 되다, 학생이어: 학생이다. (지어: 지다 too, but that is mostly 져.)
                if (before !in "ㅏㅓㅡ") out(form.dropLast(2) + DA, classes, if (before in "ㅣㅗㅜ") IRREGULAR else 0)
                if (last == 'ㅏ' && before == 'ㅗ') base(1, "ㅡ") // 모아: 모으다
            }
            return
        }
        when (last) {
            'ㅏ', 'ㅓ' -> {
                if (!(lead == 'ㅎ' && last == 'ㅏ')) base(0, "") // 가: 가다, 서: 서다
                // 써: 쓰다, 바빠: 바쁘다, 따라: 따르다. ㅏ follows a syllable with ㅏ or ㅗ only.
                val previous = form.dropLast(2).lastOrNull { Hangul.isVowel(it) }
                val bright = previous == 'ㅏ' || previous == 'ㅗ' || previous == 'ㅑ'
                if (last == 'ㅓ' || bright) base(1, "ㅡ", cost = if (last == 'ㅓ' && bright) LOOSE else 0)
                if (lead == 'ㄹ' && before == 'ㄹ') base(3, "ㄹㅡ") // 빨라: 빠르다
                if (form.endsWith("ㄹㅡㄹㅓ")) base(2, "") // 푸르러: 푸르다
                if (form.endsWith("ㅍㅓ")) base(1, "ㅜ", VERB) // 퍼: 푸다
                if (form.endsWith("ㅁㅏ")) base(0, "ㄹ", VERB) // 마: 말다
            }
            'ㅐ' -> {
                if (lead == 'ㅎ') base(1, "ㅏ") // 해: 하다
                base(0, "") // 보내: 보내다
                base(1, "ㅏㅎ", ADJECTIVE) // 빨개: 빨갛다
                base(1, "ㅓㅎ", ADJECTIVE) // 그래: 그렇다
                if (lead == 'ㄹ' || lead == 'ㅉ') base(1, "ㅓ", VERB, IRREGULAR) // 그래: 그러다, 어째: 어쩌다
                if (lead in "ㄷㄹㅈ") of(classes, VERB) { out(form.dropLast(1) + "ㅏㄷㅏ", QUOTING, 0) } // 먹는대: 먹는다(고 하)다
            }
            'ㅒ' -> {
                base(1, "ㅑㅎ", ADJECTIVE) // 하얘: 하얗다
                if (lead == 'ㄴ') of(classes, VERB) { out(form.dropLast(1) + "ㅑㄷㅏ", QUOTING, 0) } // 먹냬: 먹냐(고 하)다
            }
            'ㅔ' -> {
                base(0, "") // 세: 세다
                base(1, "ㅓㅎ", ADJECTIVE) // 퍼레: 퍼렇다
            }
            'ㅖ' -> {
                base(0, "")
                base(1, "ㅕㅎ", ADJECTIVE) // 허예: 허옇다
            }
            'ㅕ' -> {
                if (form.endsWith("ㅎㅏㅇㅕ")) base(2, "") // 하여: 하다
                base(1, "ㅣ") // 마셔: 마시다
                base(0, "") // 켜: 켜다
                base(1, "ㅟ", VERB, LOOSE) // 사겨, often written for 사귀어
                if (lead == 'ㅇ' && Hangul.isVowel(before)) of(classes, COPULA) { out(form.dropLast(2) + DA, it, 0) } // 의사여(서): 의사(이)다
            }
            'ㅘ' -> {
                base(1, "ㅗ") // 봐: 보다
                if (lead == 'ㅇ' && Hangul.isVowel(before)) base(2, "ㅂ") // 도와: 돕다
                if (lead == 'ㄴ') base(1, "ㅗㅎ", VERB) // 놔: 놓다
            }
            'ㅝ' -> {
                base(1, "ㅜ") // 배워: 배우다
                if (lead == 'ㅇ' && Hangul.isVowel(before)) base(2, "ㅂ") // 더워: 덥다
            }
            'ㅙ' -> base(1, "ㅚ") // 돼: 되다
            'ㅞ' -> base(0, "") // 꿰: 꿰다
            'ㅚ' -> base(0, "", cost = LOOSE) // 되요, often written for 돼요
        }
    }

    // --- Rule tables ------------------------------------------------------------------------

    /**
     * Endings are written as in dictionaries: "(으)면" is 면 after a vowel and 으면 after a consonant,
     * "(아)서" follows the 아/어 form, "(스)ㅂ니다" is 습니다 or ㅂ니다, "(느)ㄴ다" is 는다 or ㄴ다, and
     * "(이)라서" follows a noun, with or without 이. "_" is a space that is often left out.
     */
    private class RuleSet {
        val rules = HashMap<String, MutableList<Rule>>()

        private fun rule(
            letters: String, attach: Attach, forms: Int, classes: Int, outForm: Int, outClasses: Int,
            put: String, reason: String?, cost: Int, accept: ((String) -> Boolean)?,
        ) {
            rules.getOrPut(letters) { ArrayList(2) }.add(Rule(attach, forms, classes, outForm, outClasses, put, reason, cost, accept))
        }

        /** [text] with and without its optional spaces, and the cost of leaving them out. */
        private fun spellings(text: String): List<Pair<String, Int>> {
            val at = text.indexOf('_')
            if (at < 0) return listOf(text to 0)
            val start = text.substring(0, at)
            return spellings(text.substring(at + 1)).flatMap { (rest, cost) -> listOf("$start $rest" to cost, start + rest to cost + NO_SPACE) }
        }

        private fun attachments(ending: String): List<Pair<String, Attach>> {
            val letters = Hangul.letters(ending.substringAfter(')'))
            return when {
                ending.startsWith("(으)") -> {
                    // ㄹ is dropped before ㄴ, ㅂ, ㅅ, 오 and a ㄹ that becomes the tail (살 + ㄹ까 = 살까).
                    val drop = letters[0] in "ㄴㅂㅅㅇ" || letters[0] == 'ㄹ' && !Hangul.isVowel(letters.getOrElse(1) { ' ' })
                    listOf(letters to if (drop) Attach.NO_EU_DROP else Attach.NO_EU, "ㅇㅡ$letters" to Attach.EU)
                }
                ending.startsWith("(스)") -> listOf(letters to Attach.NO_EU_DROP, "ㅅㅡ$letters" to Attach.STEM_TAIL)
                ending.startsWith("(느)") -> listOf(letters to Attach.NO_EU_DROP, "ㄴㅡ$letters" to Attach.STEM_TAIL)
                ending.startsWith("(아)") -> listOf(letters to Attach.A)
                ending.startsWith("(이)") -> listOf(letters to Attach.COPULA)
                letters.startsWith("ㄴ") -> listOf(letters to Attach.STEM_N)
                else -> listOf(letters to Attach.STEM)
            }
        }

        /** Takes [ending] off [forms] of the word classes [on] and leaves a word of the classes [of]. */
        private fun ending(ending: String, forms: Int, on: Int, of: Int, reason: String?, cost: Int) {
            for ((spelling, extra) in spellings(ending)) {
                for ((letters, attach) in attachments(spelling)) rule(letters, attach, forms, on, WORD, of, "", reason, cost + extra, null)
            }
        }

        /** Endings that end a sentence, or can (먹네, 먹어라). */
        private fun final(reason: String, vararg endings: String, of: Int = PREDICATE, cost: Int = USUAL) =
            endings.forEach { ending(it, TEXT or FINAL, of, 0, reason, cost) }

        /** Endings that link to the next clause (먹고, 먹으면); a particle can follow them. */
        private fun link(reason: String, vararg endings: String, of: Int = PREDICATE, cost: Int = USUAL) =
            endings.forEach { ending(it, TEXT or FINAL or LINK, of, 0, reason, cost) }

        /** Endings before a noun (먹는, 먹을). */
        private fun modifier(reason: String, vararg endings: String, of: Int = PREDICATE, cost: Int = USUAL) =
            endings.forEach { ending(it, TEXT, of, 0, reason, cost) }

        /** Verb forms that are used like a noun, with particles (먹기가, 먹을 때는). */
        private fun noun(reason: String, vararg endings: String, of: Int = PREDICATE, cost: Int = USUAL) =
            endings.forEach {
                ending(it, TEXT or FINAL or LINK, of, 0, reason, cost)
                ending(it, WORD, NOUN, of, reason, cost)
            }

        /** Endings and helper verbs that inflect themselves, as a word of the classes [like]. */
        private fun helper(reason: String, vararg endings: String, of: Int = VERB or ADJECTIVE, like: Int = VERB) =
            endings.forEach { ending(it, TEXT or WORD, like, of, reason, if ('_' in it) HELPER else USUAL) }

        /** The same for those that inflect like the word before them (먹지 않는, 예쁘지 않은). */
        private fun same(reason: String, vararg endings: String, of: Int = PREDICATE, cost: Int = HELPER) =
            endings.forEach { ending(it, TEXT or WORD, of, 0, reason, cost) }

        /** Takes [text] off, puts [put] in its place, and leaves the rest as it is. */
        private fun replace(
            text: String, forms: Int, outForm: Int, reason: String?, put: String = "",
            on: Int = ANY, of: Int = 0, attach: Attach = Attach.WHOLE, cost: Int = USUAL, accept: ((String) -> Boolean)? = null,
        ) {
            for ((spelling, extra) in spellings(text)) {
                rule(Hangul.letters(spelling), attach, forms, on, outForm, of, Hangul.letters(put), reason, cost + extra, accept)
            }
        }

        /**
         * Particles, as "after a consonant|after a vowel" if they differ. After [last] ones only 요
         * can follow; the others can be followed by more particles.
         */
        private fun particle(reason: String, vararg particles: String, last: Boolean = false, cost: Int = USUAL) {
            val forms = TEXT or FINAL or if (last) 0 else WORD
            for (p in particles) {
                val pair = p.split('|')
                if (pair.size == 1) {
                    replace(p, forms, WORD, reason, on = NOUN, cost = cost)
                } else {
                    replace(pair[0], forms, WORD, reason, on = NOUN, cost = cost, attach = Attach.AFTER_TAIL)
                    val attach = if (pair[1].startsWith("로")) Attach.AFTER_VOWEL_OR_L else Attach.AFTER_VOWEL
                    replace(pair[1], forms, WORD, reason, on = NOUN, cost = cost, attach = attach)
                }
            }
        }

        fun build() {
            polite()
            endings()
            beforeOtherEndings()
            helpers()
            quotes()
            copula()
            particles()
            words()
        }

        private fun polite() {
            final("formal", "(스)ㅂ니다", "(스)ㅂ니까", "(스)ㅂ죠", "(스)ㅂ지요", "(스)ㅂ네", "(스)ㅂ디다", "(스)ㅂ디까")
            final("formal", "읍니다", "읍니까", cost = LOOSE + USUAL) // the spelling before 1988
            final("polite", "(아)요")
            replace("요", TEXT, FINAL, "polite", cost = CHEAP)
            // These are the honorific with another ending: 가세요 is 가시 + 어요.
            replace("세요", TEXT or FINAL, WORD, "polite", put = "시다", on = PREDICATE)
            replace("쇼", TEXT, WORD, "polite", put = "시다", on = VERB)
            replace("십시오", TEXT, WORD, "formal request", put = "시다", on = VERB)
            replace("십시요", TEXT, WORD, "formal request", put = "시다", on = VERB, cost = LOOSE + USUAL)
            replace("십시다", TEXT, WORD, "let's", put = "시다", on = VERB)

            // 했습니다만, 하겠다마는
            for (p in listOf("만", "마는")) replace(p, TEXT, FINAL, "but", accept = { it.endsWith("ㄷㅏ") || it.endsWith("ㄲㅏ") })

            // Particles after a verb form.
            for (p in listOf("은", "는")) replace(p, TEXT or FINAL, LINK, "topic")
            for (p in listOf("도", "까지도")) replace(p, TEXT or FINAL, LINK, "also, even")
            for (p in listOf("만", "만은", "만이")) replace(p, TEXT or FINAL, LINK, "only")
            replace("를", TEXT or FINAL, LINK, "object")
            replace("가", TEXT or FINAL, LINK, "subject", accept = { it.endsWith("ㅈㅣ") })
            replace("들", TEXT or FINAL, LINK, "plural", cost = RARE)
            replace("까지", TEXT or FINAL, LINK, "until, even")
            replace("부터", TEXT or FINAL, LINK, "from")
            replace("조차", TEXT or FINAL, LINK, "even")
            replace("나마", TEXT or FINAL, LINK, "at least")
            replace("라도", TEXT or FINAL, LINK, "at least, even")
            replace("나", TEXT or FINAL, LINK, "or", accept = { it.endsWith("ㄱㅔ") })
            replace("ㄴ", TEXT or FINAL, LINK, "topic", accept = { left -> SHORT_TOPIC_ENDINGS.any { left.length > it.length && left.endsWith(it) } })
            replace("ㄹ", TEXT or FINAL, LINK, "object", accept = { it.endsWith("ㅈㅣ") })
        }

        private fun endings() {
            final("-아/어", "(아)")
            ending("(아)", LINK, PREDICATE, 0, "-아/어", RARE)
            final("-네 exclamation", "네")
            final("-구나 exclamation", "구나", "군", "구만", "구먼", "구려", "로구나", "로군", "로구만", "로구먼", "로다", "도다")
            final("-구나 exclamation", "는구나", "는군", "는구만", "는구먼", "는구려", "는도다", of = VERB)
            final("-지 isn't it", "지", "죠", "잖아", "잖니", "잖냐")
            ending("지", LINK, PREDICATE, 0, "-지 not", USUAL + LOOSE)
            final("-거든 you see, if", "거든", "거들랑", "걸랑")
            link("-(으)니 as, so", "(으)니")
            final("question", "나", of = VERB)
            final("question", "나", of = ADJECTIVE, cost = USUAL + LOOSE)
            final("question", "니", "냐", "느냐", "는가", "는고", "는감", "는담", "던가", "던고", "던감", "더냐")
            final("question", "(으)냐", "(으)ㄴ가", "(으)ㄴ고", "(으)ㄴ감", "ㄴ담", of = ADJECTIVE or COPULA)
            final("-(으)ㄹ까 shall, maybe", "(으)ㄹ까", "(으)ㄹ꼬", "(으)ㄹ쏘냐", "(으)ㄹ까나")
            final("-(으)ㄹ게 I will", "(으)ㄹ게", "(으)ㄹ께", of = VERB, cost = USUAL + IRREGULAR)
            final("-(으)ㄹ래 want to", "(으)ㄹ래", "(으)ㄹ란다", "(으)ㄹ랍니다", of = VERB)
            final("-(으)ㄹ걸 probably, should have", "(으)ㄹ걸", "(으)ㄹ껄")
            final("-(으)ㄹ라 might", "(으)ㄹ라", "(으)ㄹ세라", cost = RARE)
            final("-는걸 exclamation", "는걸", "던걸")
            final("-는걸 exclamation", "(으)ㄴ걸", of = ADJECTIVE or COPULA)
            final("let's", "자", "자꾸나", "(으)ㅂ시다", of = VERB)
            final("let's", "(으)ㄹ거나", of = VERB, cost = RARE)
            for (end in listOf("세", "세나")) replace(end, TEXT, WORD, "let's", put = "다", on = VERB, cost = RARE)
            final("imperative", "(아)라", "(으)라", "거라", "너라", "(으)려무나", "(으)렴", "게나", of = VERB)
            final("exclamation", "(아)라", of = ADJECTIVE)
            final("-(으)소서 please", "(으)소서", "(으)시옵소서", "(으)옵소서", of = VERB)
            final("-(으)마 I promise", "(으)마", "(으)ㅁ세", of = VERB, cost = RARE)
            final("-(으)오 formal", "(으)오", "소", "(으)우", "(으)옵", cost = RARE)
            final("-(으)리라 will", "(으)리", "(으)리라", "(으)리오", "(으)리다", "(으)랴", "(으)ㄹ지어다", "(으)ㄹ지니라", cost = RARE)
            final("-더라 recalled", "더라", "더라고", "더군", "더구나", "더구만", "더구먼", "더구려", "데", "더이다", "더라니까", "더라니")
            final("-고말고 of course", "고말고", "다마다")
            final("-것다 surely", "것다", "(으)렷다", cost = RARE)
            final("plain present", "(느)ㄴ다", of = VERB)
            final("-느니라 plain", "느니라", "(으)니라")
            modifier("-는 modifier", "는", of = VERB)
            modifier("past modifier", "(으)ㄴ", of = VERB)
            modifier("modifier", "(으)ㄴ", of = ADJECTIVE or COPULA, cost = USUAL - 1)
            // 자랑스런 is short for 자랑스러운.
            replace("스런", TEXT, WORD, "modifier", put = "스럽다", on = ADJECTIVE)
            modifier("future modifier", "(으)ㄹ", cost = USUAL + IRREGULAR)
            modifier("-던 modifier", "던")

            link("-고 and", "고", "고서")
            link("-고야 only after", "고야", "고서야")
            link("-고자 in order to", "고자")
            link("-곤 and then", "곤")
            link("-거나 or", "거나")
            link("-거나 whether", "건", "거니", cost = RARE)
            link("-거니와 besides", "거니와", "(으)려니와")
            link("-건만 but", "건만", "건마는", "건만은")
            link("-건대 if I", "건대")
            link("-거늘 since", "거늘", "거니만큼")
            link("-게 so that, -ly", "게", "게끔")
            link("-길래 because", "길래", "관데")
            link("-기에 because", "기에", cost = USUAL + LOOSE)
            link("-기로서니 even if", "기로서", "기로서니")
            link("-느라고 because of doing", "느라고", "느라", of = VERB)
            link("-느니 rather than", "느니", of = VERB)
            link("-는데 but, and", "는데", "던데")
            link("-는데 but, and", "(으)ㄴ데", of = ADJECTIVE or COPULA)
            link("-는바 as", "는바", "던바", "(으)ㄴ바", "(으)ㄴ즉")
            link("-는지 whether", "는지", "던지", "(으)ㄹ는지", "(으)ㄹ런지", "(으)ㄹ른지")
            link("-(으)ㄹ지 whether", "(으)ㄹ지", cost = USUAL + IRREGULAR)
            link("-는지 whether", "(으)ㄴ지", of = ADJECTIVE or COPULA)
            link("-다가 while", "다가")
            link("-다가 while", "다", cost = RARE)
            link("-다시피 as", "다시피")
            link("-더니 and then", "더니", "더니만", "더니마는")
            link("-더라도 even if", "더라도")
            link("-더라면 if … had", "더라면", "던들")
            link("-도록 so that, until", "도록")
            link("-든지 whether, or", "든지", "든가", "던지")
            link("-든지 whether, or", "든", cost = USUAL + LOOSE)
            link("-듯이 as if", "듯이", "듯")
            link("-디 very", "디", of = ADJECTIVE)
            link("-(으)ㄴ들 even if", "(으)ㄴ들", cost = RARE)
            link("-(으)나 but", "(으)나", "(으)나마")
            link("-(으)니까 because", "(으)니까", "(으)니깐")
            link("-(으)니만큼 since", "(으)니만큼", "느니만큼", "(으)ㄴ만큼", "는만큼", "(으)ㄹ만큼", "(으)리만큼")
            link("-(으)되 but", "(으)되", "로되", cost = RARE)
            link("-(으)락 now … now", "(으)락", "(으)ㄹ락", cost = RARE)
            link("-(으)러 in order to", "(으)러", of = VERB)
            link("-(으)려고 intending to", "(으)려고", "(으)ㄹ려고", "(으)ㄹ라고", of = VERB)
            link("-(으)려고 intending to", "(으)려", of = VERB, cost = USUAL + LOOSE)
            link("-(으)며 and, while", "(으)며")
            link("-(으)면 if", "(으)면", "(으)면야")
            link("-(으)면서 while", "(으)면서")
            link("-(으)매 because", "(으)매", cost = RARE)
            link("-(으)므로 because", "(으)므로")
            link("-(으)ㄹ수록 the more", "(으)ㄹ수록")
            link("-(으)ㄹ지라도 even if", "(으)ㄹ지라도", "(으)ㄹ지언정", "(으)ㄹ망정")
            link("-(으)ㄹ뿐더러 not only", "(으)ㄹ뿐더러")
            link("-(으)ㄹ라치면 when", "(으)ㄹ라치면")
            link("-(으)ㄹ밖에 no choice", "(으)ㄹ밖에")
            link("-(으)련만 would, but", "(으)련만", "(으)련마는")
            link("-아/어다가 and take", "(아)다가", "(아)다", of = VERB)
            link("-아/어도 even if", "(아)도")
            link("-아/어서 so, and then", "(아)서")
            link("-아/어서야 only after", "(아)서야")
            link("-아/어야 only if", "(아)야", "(아)야만")
            link("-아/어야지 should", "(아)야지", "(아)야죠")
            link("-자마자 as soon as", "자마자", of = VERB)
            link("-지만 but", "지만", "지마는")

            noun("-기 noun form", "기")
            noun("-(으)ㅁ noun form", "(으)ㅁ", of = VERB or ADJECTIVE)
            noun("-(으)ㅁ noun form", "(으)ㅁ", of = COPULA, cost = USUAL + LOOSE)
            // The tail ㄻ of 만듦, 삶
            replace("ㄻ", TEXT or FINAL, WORD, "-(으)ㅁ noun form", put = "ㄹ다", on = VERB or ADJECTIVE)
            replace("ㄻ", WORD, WORD, "-(으)ㅁ noun form", put = "ㄹ다", on = NOUN, of = VERB or ADJECTIVE)
        }

        private fun beforeOtherEndings() {
            // The past is the 아/어 form with the tail ㅆ: 먹었다, 갔다.
            replace("ㅆ다", TEXT or WORD, WORD, "past", on = PREDICATE, attach = Attach.A, cost = CHEAP)
            same("-겠- will, would", "겠다", cost = CHEAP)
            same("honorific", "(으)시다", cost = CHEAP)
            helper("-(으)려고 intending to", "(으)려다", "(으)려고_하다", "(으)려고_들다", "(으)려_하다", "(으)ㄹ려고_하다", "(으)ㄹ라고_하다")
        }

        private fun helpers() {
            val both = VERB or ADJECTIVE
            // Negation, with the particles that can follow 지.
            for (ji in listOf("지", "지는", "진", "지도", "지를", "질", "지만", "지가", "지조차")) {
                same("negative", "${ji}_않다", "${ji}_아니하다")
                same("cannot", "${ji}_못하다")
                helper("don't", "${ji}_말다", of = VERB)
            }
            helper("progressive", "고_있다", "고는_있다", "고만_있다", "고_앉다", of = VERB, like = both)
            helper("progressive honorific", "고_계시다", of = VERB)
            helper("want to", "고_싶다", "고는_싶다", "고도_싶다", "고만_싶다", "고프다", like = ADJECTIVE)
            helper("want to", "고_싶어_하다", "고_싶어_지다")
            helper("finish", "고_나다", of = VERB)
            helper("end up", "고_말다", of = VERB)
            helper("after", "고_보다")
            helper("used to", "곤_하다", "고는_하다")
            helper("try", "(아)_보다", of = VERB)
            helper("for someone", "(아)_주다", "(아)_드리다", "(아)_달라다", of = VERB)
            helper("completely", "(아)_버리다", "(아)_치우다", of = VERB)
            helper("in advance, keep", "(아)_놓다", "(아)_두다", of = VERB)
            helper("manage to", "(아)_내다", of = VERB)
            helper("go on", "(아)_가다", "(아)_나가다")
            helper("come to", "(아)_오다")
            helper("resulting state", "(아)_있다", "(아)_계시다", of = VERB, like = both)
            helper("repeatedly", "(아)_대다", "(아)_쌓다", of = VERB)
            helper("extremely", "(아)_죽다", "(아)_빠지다", "(아)_터지다")
            helper("look", "(아)_보이다", of = ADJECTIVE)
            helper("become", "(아)지다", "(아)_지다", of = ADJECTIVE)
            helper("passive", "(아)지다", "(아)_지다", of = VERB)
            helper("feel, show", "(아)하다", "(아)_하다", of = ADJECTIVE)
            helper("must", "(아)야_하다", "(아)야_되다", "(아)야만_하다", "(아)야겠다", of = PREDICATE, like = both)
            helper("may", "(아)도_되다", "(아)도_좋다", "(아)도_괜찮다", of = PREDICATE, like = both)
            helper("must not", "(아)서는_안_되다", "(아)선_안_되다", "(으)면_안_되다", like = both)
            helper("just need to", "(으)면_되다", of = PREDICATE, like = both)
            helper("I wish", "(으)면_좋겠다", "(으)면_하다", "(으)면_싶다", of = PREDICATE, like = both)
            helper("come to", "게_되다", like = both)
            helper("make, let", "게_하다", "게_만들다", "도록_하다", "게끔_하다")
            helper("begin to", "기_시작하다")
            helper("decide to", "기로_하다", of = VERB)
            helper("emphasis", "기는_하다", "긴_하다", "기도_하다", "기만_하다", "기나_하다", of = PREDICATE, like = both)
            helper("easy to", "기_쉽다", "기가_쉽다", like = ADJECTIVE)
            helper("hard to", "기_어렵다", "기가_어렵다", "기_힘들다", "기가_힘들다", like = both)
            helper("bound to", "기_마련이다", "게_마련이다", "기_십상이다", like = COPULA)
            helper("it seems", "나_보다", "는가_보다", "(으)ㄴ가_보다", "(으)ㄹ까_보다", "나_싶다", "는가_싶다", "(으)ㄴ가_싶다", "(으)ㄹ까_싶다", of = PREDICATE, like = both)
            helper("or", "거나_하다", "든지_하다", "든가_하다", of = PREDICATE)
            helper("can", "(으)ㄹ_수_있다", "(으)ㄹ_수가_있다", "(으)ㄹ_수도_있다", "(으)ㄹ_수는_있다", "(으)ㄹ_순_있다", of = PREDICATE, like = both)
            helper("cannot", "(으)ㄹ_수_없다", "(으)ㄹ_수가_없다", "(으)ㄹ_수도_없다", "(으)ㄹ_수는_없다", "(으)ㄹ_순_없다", of = PREDICATE, like = both)
            helper("have no choice but to", "(으)ㄹ_수밖에_없다", "는_수밖에_없다", of = PREDICATE, like = both)
            helper("cannot any more", "다_못하다")
            helper("about to", "(으)ㄹ락_말락_하다")
            helper("will, probably", "(으)ㄹ_것이다", "(으)ㄹ_거다", "(으)ㄹ_터이다", "(으)ㄹ_테다", of = PREDICATE, like = PREDICATE)
            helper("know how to", "(으)ㄹ_줄_알다", "(으)ㄹ_줄도_알다", "(으)ㄹ_줄을_알다", of = VERB)
            helper("not know how to", "(으)ㄹ_줄_모르다", "(으)ㄹ_줄도_모르다", "(으)ㄹ_줄을_모르다", of = VERB)
            helper("worth", "(으)ㄹ_만하다", "(으)ㄹ_만_하다", like = ADJECTIVE)
            helper("almost", "(으)ㄹ_뻔하다", "(으)ㄹ_뻔_하다", like = both)
            helper("likely", "(으)ㄹ_법하다", "(으)ㄹ_성싶다", like = ADJECTIVE)
            helper("just", "(으)ㄹ_뿐이다", "(으)ㄹ_따름이다", of = PREDICATE, like = COPULA)
            helper("can't be", "(으)ㄹ_리가_없다", "(으)ㄹ_리_없다", "(으)ㄹ_리는_없다", of = PREDICATE, like = both)
            helper("in the middle of", "는_중이다", of = VERB, like = COPULA)
            helper("have done before", "(으)ㄴ_적이_있다", "(으)ㄴ_적_있다", "(으)ㄴ_적도_있다", like = both)
            helper("have never", "(으)ㄴ_적이_없다", "(으)ㄴ_적_없다", "(으)ㄴ_적은_없다", "(으)ㄴ_적도_없다", like = both)
            for ((modifier, of) in listOf("는" to VERB, "(으)ㄴ" to PREDICATE, "(으)ㄹ" to PREDICATE, "던" to PREDICATE)) {
                helper("it seems", "${modifier}_것_같다", "${modifier}_거_같다", "${modifier}_듯하다", "${modifier}_듯_하다", "${modifier}_듯싶다", of = of, like = ADJECTIVE)
                helper("it seems", "${modifier}_모양이다", of = of, like = COPULA)
            }
            for ((modifier, of) in listOf("는" to VERB, "(으)ㄴ" to PREDICATE)) {
                helper("pretend to", "${modifier}_척하다", "${modifier}_척_하다", "${modifier}_체하다", "${modifier}_체_하다", of = of)
                helper("rather", "${modifier}_편이다", "${modifier}_셈이다", "${modifier}_법이다", of = of, like = COPULA)
                helper("the fact is", "${modifier}_것이다", "${modifier}_거다", of = of, like = COPULA)
            }
            link("-아/어 가지고 so, with", "(아)_가지고", "(아)_가지구", "(아)_갖고")
            link("-아/어 봤자 even if", "(아)_봤자", "(아)_보았자")
            link("-(으)ㄹ 테니까 will, so", "(으)ㄹ_테니까", "(으)ㄹ_테니")
            link("-(으)ㄹ 텐데 would, but", "(으)ㄹ_텐데")
            link("because", "기_때문에", "기_때문")
            link("in order to", "기_위해", "기_위해서", "기_위하여", "기_위한")
            noun("before", "기_전에", "기_전")
            noun("after", "(으)ㄴ_후에", "(으)ㄴ_후", "(으)ㄴ_뒤에", "(으)ㄴ_뒤", "(으)ㄴ_다음에", "(으)ㄴ_다음", of = VERB)
            noun("since", "(으)ㄴ_지", of = VERB)
            noun("when", "(으)ㄹ_때")
            noun("while", "는_동안", "는_동안에", "는_중에", "는_도중에", "는_사이", "는_사이에", of = VERB)
            link("as", "는_대로", of = VERB)
            link("as", "(으)ㄴ_대로")
            link("with, while being", "(으)ㄴ_채로", "(으)ㄴ_채", of = VERB)
            link("because of", "는_바람에", "는_통에", of = VERB)
        }

        /**
         * 먹는다고 (하다) quotes the sentence 먹는다. 고 하 is often left out, and the rest attaches to
         * the quote: 먹는다는, 먹는답니다, 먹는대요. So a quote followed by 다 is a verb of its own here.
         */
        private fun quotes() {
            for (end in listOf("다", "냐", "라", "자")) {
                replace(end + "고", TEXT or FINAL or LINK, QUOTE, "quoted", put = end, on = PREDICATE)
                replace(end + "구", TEXT or FINAL, QUOTE, "quoted", put = end, on = PREDICATE, cost = USUAL + LOOSE)
                replace(end + "고_하다", TEXT or WORD, QUOTE, "quoted", put = end, on = VERB, of = PREDICATE)
                replace(end + "다", WORD, QUOTE, "quoted", put = end, on = VERB or QUOTING, of = PREDICATE)
                replace(end + "면", TEXT or FINAL or LINK, QUOTE, "if", put = end, on = PREDICATE)
                replace(end + "니까", TEXT or FINAL, QUOTE, "I said", put = end, on = PREDICATE)
                replace(end + "니", TEXT or FINAL, QUOTE, "surprise", put = end, on = PREDICATE)
                replace(end + "ㅂ시고", TEXT, QUOTE, "claiming to", put = end, on = PREDICATE)
            }
            // The quoted sentence.
            ending("(느)ㄴ다", QUOTE, VERB, 0, null, 0)
            replace("다", QUOTE, WORD, null, put = "다", on = PREDICATE, of = ADJECTIVE or COPULA, cost = 0)
            replace("ㅆ다", QUOTE, WORD, null, put = "ㅆ다", on = PREDICATE, of = PREDICATE, cost = 0)
            ending("느냐", QUOTE, VERB, 0, "question", CHEAP)
            ending("(으)냐", QUOTE, ADJECTIVE or COPULA, 0, "question", CHEAP)
            ending("냐", QUOTE, PREDICATE, 0, "question", CHEAP)
            ending("(으)라", QUOTE, VERB, 0, "imperative", CHEAP)
            ending("(이)라", QUOTE, PREDICATE, 0, null, 0)
            ending("더라", QUOTE, PREDICATE, 0, "-더라 recalled", CHEAP)
            ending("(으)리라", QUOTE, PREDICATE, 0, "-(으)리라 will", CHEAP)
            ending("자", QUOTE, VERB, 0, "let's", CHEAP)
        }

        /** 이다 (to be) after a noun; its 이 is often left out after a vowel. */
        private fun copula() {
            replace("이다", TEXT or WORD, WORD, "to be", on = COPULA, of = NOUN)
            replace("다", WORD, WORD, "to be", on = COPULA, of = NOUN, attach = Attach.AFTER_VOWEL, cost = USUAL + CHEAP)
            replace("다", TEXT, WORD, "to be", on = COPULA, of = NOUN, attach = Attach.AFTER_VOWEL, cost = USUAL + CHEAP, accept = { it.length > 3 })
            final("polite", "(이)에요", "(이)예요", "(이)어요", "(이)여요")
            replace("이야", TEXT or FINAL, WORD, "to be", on = NOUN)
            replace("야", TEXT or FINAL, WORD, "to be", on = NOUN, attach = Attach.AFTER_VOWEL)
            final("to be", "(이)야")
            link("-(이)라서 because", "(이)라서")
            link("-(이)라도 even if", "(이)라도")
            link("-(이)라야 only if", "(이)라야", "(이)라야만")
            link("-(이)라 as, not", "(이)라")
            link("-(이)요 and", "(이)요", cost = RARE)
        }

        private fun particles() {
            particle("은/는 topic", "은|는", last = true, cost = COMMON)
            replace("이", TEXT or FINAL, WORD, "이/가 subject", on = NOUN, cost = COMMON, attach = Attach.AFTER_TAIL)
            // 나, 너 and 저 have forms of their own: 내가, 네가, 제가.
            replace("가", TEXT or FINAL, WORD, "이/가 subject", on = NOUN, cost = COMMON, attach = Attach.AFTER_VOWEL, accept = { it !in listOf("ㄴㅏ", "ㄴㅓ", "ㅈㅓ") })
            particle("께서 subject", "께서")
            particle("을/를 object", "을|를", last = true, cost = COMMON)
            particle("의 possessive", "의", last = true, cost = COMMON)
            particle("에 at, to", "에", cost = COMMON)
            particle("에서 at, from", "에서", cost = COMMON)
            particle("에게 to", "에게", "에게로")
            particle("한테 to", "한테", "한테로")
            particle("께 to", "께")
            particle("더러 to", "더러", "보고", cost = USUAL + LOOSE)
            particle("에게서 from", "에게서", "한테서")
            particle("(으)로부터 from", "으로부터|로부터")
            particle("에다가 onto, to", "에다", "에다가", "에게다", "에게다가", "한테다", "한테다가", "에로")
            particle("에의 of, at", "에의", last = true)
            particle("(으)로 by, to, as", "으로|로", "으로다가|로다가", cost = COMMON)
            particle("(으)로서 as", "으로서|로서")
            particle("(으)로써 by means of", "으로써|로써")
            particle("까지 until, even", "까지")
            particle("부터 from, since", "부터")
            particle("만 only", "만", cost = COMMON)
            particle("뿐 only", "뿐")
            particle("도 also, even", "도", cost = COMMON)
            particle("밖에 nothing but", "밖에")
            particle("조차 even", "조차")
            particle("마저 even", "마저")
            particle("마다 every", "마다")
            particle("처럼 like", "처럼")
            particle("같이 like", "_같이", "마냥")
            particle("만큼 as much as", "만큼", "만치")
            particle("보다 than", "보다")
            particle("대로 according to", "대로")
            particle("커녕 let alone", "커녕", "은커녕|는커녕")
            particle("(이)나 or, as many as", "이나|나")
            particle("(이)나마 at least", "이나마|나마")
            particle("(이)라도 at least, even", "이라도|라도")
            particle("(이)란 as for", "이란|란", "을랑|를랑", "일랑|ㄹ랑")
            particle("와/과 with, and", "과|와", cost = COMMON)
            particle("(이)랑 with, and", "이랑|랑")
            // 하고 is also a form of 하다: 공부하고 is 공부하다 rather than 공부 with 하고.
            particle("하고 with, and", "하고", "하며", cost = RARE)
            particle("(이)며 and", "이며|며")
            particle("(이)든 or", "이든|든", "이든지|든지", "이든가|든가", "이라든지|라든지", "이라든가|라든가", "이라거나|라거나")
            particle("(이)야말로 precisely", "이야말로|야말로")
            particle("(이)라고 quoted", "이라고|라고", cost = USUAL + LOOSE)
            particle("치고 for a", "치고", "치고는", "치고서", cost = RARE)
            particle("따라 on, that", "_따라")
            particle("토록 throughout, so", "토록")
            particle("마따나 as … says", "마따나", last = true)
            particle("깨나 quite some", "깨나", last = true)
            particle("인들 even", "인들|ㄴ들", last = true, cost = RARE)
            particle("씩 each", "씩")
            particle("끼리 among", "끼리")
            particle("쯤 about", "쯤")
            particle("들 plural", "들", cost = USUAL + IRREGULAR)
            particle("님 honorific", "님", cost = USUAL + LOOSE)
            particle("polite", "이요|요", last = true)
            replace("요", TEXT, WORD, "polite", on = NOUN, attach = Attach.AFTER_TAIL, cost = USUAL + IRREGULAR)
            particle("네 and family", "네", cost = RARE)
            particle("calling", "아|야", "이여|여", "이시여|시여", last = true, cost = RARE)
            // 여기서 for 여기에서
            replace("서", TEXT or FINAL or WORD, WORD, "에서 at, from", on = NOUN, cost = USUAL + LOOSE, accept = { Hangul.syllables(it).length > 1 })
            // 는 and 를 are often only a tail: 난, 에선, 날.
            replace("ㄴ", TEXT or FINAL, WORD, "은/는 topic", on = NOUN, cost = CHEAP) { left ->
                left in PRONOUNS || SHORT_TOPIC_PARTICLES.any { left.length > it.length && left.endsWith(it) }
            }
            replace("ㄹ", TEXT or FINAL, WORD, "을/를 object", on = NOUN, cost = CHEAP, accept = { it in PRONOUNS || it.endsWith("ㅇㅔ") })

            // 공부하다, if only 공부 is listed.
            // 거 is mostly followed by a form of 이다 that starts like one of 걸다: 겁니다, 건데, 거니까.
            replace("다", WORD, WORD, "to be", on = COPULA, of = NOUN, cost = -HELPER, accept = { it == "ㄱㅓ" })
            for (verb in listOf("하다", "되다", "시키다", "당하다", "받다", "드리다", "스럽다", "롭다", "답다")) {
                replace(verb, TEXT or WORD, WORD, "-$verb", on = VERB or ADJECTIVE, of = NOUN, accept = { Hangul.syllables(it).length > 1 })
            }
            replace("하다", TEXT or WORD, WORD, "-하다", on = VERB, of = NOUN, cost = CHEAP, accept = { it == "ㅁㅝ" }) // 뭐해?
            replace("적", TEXT or WORD, WORD, "-적 -ic, -al", on = NOUN, cost = USUAL + LOOSE, accept = { Hangul.syllables(it).length > 1 })
        }

        /**
         * Words that change before a particle, and short forms of common words that look like
         * something else.
         */
        private fun words() {
            fun form(text: String, word: String, vararg reasons: String, of: Int = NOUN, cost: Int = CHEAP, forms: Int = TEXT or FINAL) =
                replace(text, forms, WORD, reasons.joinToString(" › "), put = word, on = of, cost = cost, accept = { it.isEmpty() })
            for ((short, word) in listOf("내" to "나", "네" to "너", "니" to "너", "제" to "저")) {
                form(short + "가", word, "이/가 subject")
                form(short, word, "의 possessive", forms = TEXT or FINAL or WORD)
                form(short + "게", word, "에게 to", forms = TEXT or FINAL or WORD)
            }
            form("누가", "누구", "이/가 subject")
            for (this_ in listOf("이", "그", "저", "요", "고", "")) form(this_ + "게", this_ + "것", "이/가 subject")
            form("무얼", "무엇", "을/를 object")
            for ((some, word) in listOf("누군가" to "누구", "무언가" to "무엇", "뭔가" to "뭐", "어딘가" to "어디", "언젠가" to "언제")) form(some, word, "-ㄴ가 some-", forms = TEXT or FINAL or WORD)
            form("말야", "말", "to be")
            form("이라는", "이다", "quoted", "-는 modifier", of = COPULA)
            form("드시다", "들다", "honorific", of = VERB, forms = TEXT or WORD) // 드세요 looks like 드세다

            // These are nearly always the verb.
            val verbs = mapOf(
                "-아/어" to "위해 위하다 대해 대하다 인해 인하다 따라 따르다 당해 당하다 가 가다 나와 나오다",
                "-고 and" to "보고 보다",
                "past modifier" to "간 가다 오른 오르다",
                "future modifier" to "볼 보다 올 오다 오를 오르다",
                "question" to "하나 하다",
                "polite request" to "마세요 말다",
                "formal request" to "마십시오 말다",
            )
            for ((reason, pairs) in verbs) for ((text, word) in pairs.split(' ').chunked(2).map { it[0] to it[1] }) {
                form(text, word, reason, of = VERB, forms = if (reason == "question") FINAL else TEXT)
            }
            // Even though 해 is also a year, and 건 a matter.
            form("해", "하다", "-아/어", of = VERB, cost = -IRREGULAR)
            form("건", "거", "은/는 topic", cost = -IRREGULAR)
        }
    }

    /** Pronouns whose 는 and 를 are often only the tail ㄴ or ㄹ. */
    private val PRONOUNS: Set<String> = listOf(
        "나", "너", "저", "거", "이거", "그거", "저거", "요거", "고거", "조거", "우리", "너희", "저희", "자기", "여기", "거기", "저기",
        "요기", "어디", "누구", "뭐", "무어", "언제", "얘", "걔", "쟤", "니", "오빠", "언니", "누나", "엄마", "아빠",
    ).mapTo(HashSet()) { Hangul.letters(it) }

    /** Particles and endings after which 는 is often only the tail ㄴ (에선, 하긴). */
    private val SHORT_TOPIC_PARTICLES: List<String> =
        listOf("에서", "께서", "게서", "테서", "로서", "에", "에게", "한테", "까지", "부터", "으로", "로", "보다").map { Hangul.letters(it) }
    private val SHORT_TOPIC_ENDINGS: List<String> = listOf("서", "고", "지", "기", "게", "다가", "면").map { Hangul.letters(it) }
}
