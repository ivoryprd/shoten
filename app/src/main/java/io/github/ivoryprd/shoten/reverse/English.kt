package io.github.ivoryprd.shoten.reverse

import io.github.ivoryprd.shoten.util.Cjk
import io.github.ivoryprd.shoten.util.Hangul
import java.text.Normalizer

/** English words, as far as searching for words by their meaning needs to know them. */
object English {
    /**
     * Words that say little about a meaning ("to listen to", "to wash one's hands"): they count
     * for less where glosses are compared, and are only searched for if there is nothing else.
     */
    private val LIGHT = (
        "a an the to of or and be is are am in on at for by with from as it its that this than one's oneself " +
            "someone something somebody somewhere sth sb etc eg ie esp you your my his her their our very get become have do"
        ).split(' ').toHashSet()

    fun isLight(word: String): Boolean = word in LIGHT

    /** [text] without accents, and with plain apostrophes and letters: "Café" is found by "cafe". */
    fun fold(text: String): String {
        if (text.all { it.code < 0x80 }) return text
        val out = StringBuilder(text.length)
        for (c in Normalizer.normalize(text, Normalizer.Form.NFKD)) {
            when {
                c == '’' || c == '‘' -> out.append('\'')
                Character.getType(c) != Character.NON_SPACING_MARK.toInt() -> out.append(c)
            }
        }
        return out.toString()
    }

    /** Whether [c] is part of a word: letters and digits, but not those of the languages looked up. */
    fun isWordChar(c: Char): Boolean = when {
        c.code < 0x80 -> c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9'
        else -> c.isLetter() && !Cjk.isJapanese(c.code) && !Hangul.isHangul(c.code)
    }

    /** Whether [text] has words to search for by meaning, and nothing in the languages looked up. */
    fun isMeaning(text: String): Boolean =
        text.any(::isWordChar) && Cjk.codePoints(text).none { Cjk.isJapanese(it) || Hangul.isHangul(it) }

    /**
     * The English word at [index] of [text], or null if there is none: words of the languages
     * looked up can have Latin letters too (Tシャツ).
     */
    fun wordAt(text: String, index: Int): IntRange? {
        fun isLetter(i: Int) = i in text.indices && isWordChar(text[i])
        fun isPart(i: Int) = isLetter(i) || i in text.indices && text[i] in WITHIN_WORDS && isLetter(i - 1) && isLetter(i + 1)
        fun isOther(i: Int) = i in text.indices && (Cjk.isJapanese(text[i].code) || Hangul.isHangul(text[i].code))
        if (!isPart(index)) return null
        var from = index
        while (isPart(from - 1)) from--
        var to = index
        while (isPart(to + 1)) to++
        return if (isOther(from - 1) || isOther(to + 1) || (from..to).none { text[it].isLetter() }) null else from..to
    }

    /** The first English word of [text] that says something, or just the first if none does. */
    fun firstWord(text: String): IntRange? {
        var first: IntRange? = null
        var i = 0
        while (i < text.length) {
            val word = wordAt(text, i++) ?: continue
            if (!isLight(normalize(fold(text.substring(word)).lowercase()))) return word
            if (first == null) first = word
            i = word.last + 1
        }
        return first
    }

    /** [word] as it is compared: "driver's" is "driver", and "don't" is "dont". */
    fun normalize(word: String): String = when {
        '\'' !in word || word == "one's" -> word
        word.endsWith("'s") -> word.dropLast(2)
        else -> word.replace("'", "")
    }

    /** Whether [part], before a hyphen, belongs to the word after it: "e-mail" is compared as "email", "co-worker" as "coworker". */
    fun isPrefix(part: CharSequence): Boolean = part.length == 1 && part[0] in 'a'..'z' || part.contentEquals("co") || part.contentEquals("re")

    /** Where the meaning of [words] starts, after the "to" of a verb, an article or "be". */
    fun coreStart(words: List<String>): Int {
        var i = 0
        while (i < words.size - 1 && words[i] in LEADING) i++
        return i
    }

    /** The basic forms that [word] may be a form of: "went" of go, "studies" of study. */
    fun bases(word: String): Map<String, Float> {
        val out = LinkedHashMap<String, Float>()
        IRREGULAR[word]?.forEach { out[it] = BASE }
        if (word in NO_FORMS) return out
        fun add(base: String, likeness: Float) {
            if (base.length > 1 && base != word) out.putIfAbsent(base, likeness)
        }
        if (word.endsWith("ies") && word.length > 4) add(word.dropLast(3) + "y", BASE)
        if (word.endsWith("es") && word.length > 4 && word.dropLast(2).let { w -> w.endsWith("o") || HISSING.any { w.endsWith(it) } }) add(word.dropLast(2), BASE)
        if (word.endsWith("s") && !word.endsWith("ss") && word.length > 3) add(word.dropLast(1), BASE)
        for (ending in listOf("ing", "ed")) {
            if (!word.endsWith(ending) || word.length < ending.length + 3) continue
            val stem = word.dropLast(ending.length)
            // Caring is of care, not of car.
            if (!alwaysDoubles(stem)) add(stem, DERIVED)
            add(stem + "e", DERIVED)
            if (stem[stem.length - 1] == stem[stem.length - 2] && doubles(stem.dropLast(1))) add(stem.dropLast(1), DERIVED)
            if (ending == "ed" && stem.endsWith("i")) add(stem.dropLast(1) + "y", DERIVED)
        }
        return out
    }

    /**
     * The words that may stand for [word] in a gloss, itself among them, and how well each does
     * (1 for the word itself). Not all of them need exist: "flowering", "flowerred".
     */
    fun related(word: String): Map<String, Float> {
        val out = LinkedHashMap<String, Float>()
        out[word] = 1f
        fun add(other: String, likeness: Float) {
            if (likeness > (out[other] ?: 0f)) out[other] = likeness
        }
        /** Adds what a rule makes of a word, unless it is another word. */
        fun addForm(form: String, likeness: Float) {
            if (form !in NO_FORMS) add(form, likeness)
        }
        spellings(word).forEach { add(it, SPELLING) }
        SYNONYMS[word]?.forEach { add(it, SYNONYM) }
        val bases = bases(word)
        for ((base, likeness) in bases) {
            add(base, likeness)
            spellings(base).forEach { add(it, likeness * SPELLING) }
        }
        for ((base, likeness) in bases + (word to 1f)) {
            FORMS[base]?.forEach { add(it, likeness * FORM) }
            if (base.length < 3 || isLight(base)) continue
            val y = base.endsWith("y") && base[base.length - 2] !in VOWELS
            addForm(if (y) base.dropLast(1) + "ies" else if (HISSING.any { base.endsWith(it) }) base + "es" else base + "s", likeness * FORM)
            if (!alwaysDoubles(base)) {
                addForm(if (y) base.dropLast(1) + "ied" else if (base.endsWith("e")) base + "d" else base + "ed", likeness * DERIVED)
                addForm(if (base.endsWith("e") && KEEPING_E.none { base.endsWith(it) }) base.dropLast(1) + "ing" else base + "ing", likeness * DERIVED)
            }
            if (doubles(base)) for (ending in listOf("ed", "ing")) addForm(base + base.last() + ending, likeness * DERIVED)
        }
        return out
    }

    /** Whether [word] ends in one consonant after one vowel, which is mostly doubled before endings: stop, stopped (but rain, rained). */
    private fun doubles(word: String): Boolean {
        val end = word.length - 1
        if (end < 1 || word[end] in VOWELS || word[end] in "wxy" || word[end - 1] !in VOWELS) return false
        return end < 2 || word[end - 2] !in VOWELS || end > 2 && word[end - 3] == 'q'
    }

    /** Whether that is so because it is a single syllable. In longer words it is up to the stress: open, opened. */
    private fun alwaysDoubles(word: String): Boolean = doubles(word) && word.dropLast(2).none { it in VOWELS }

    /** Other spellings that [word] has in British or American English, as far as rules tell. */
    private fun spellings(word: String): List<String> = buildList {
        for ((a, b, stem) in SPELLINGS) {
            if (word.endsWith(a) && word.length >= a.length + stem) add(word.dropLast(a.length) + b)
            if (word.endsWith(b) && word.length >= b.length + stem) add(word.dropLast(b.length) + a)
        }
    }

    /** What other forms of a word count for: "left" is rather that than a form of "leave". */
    private const val SPELLING = 0.97f
    private const val FORM = 0.9f
    private const val BASE = 0.8f
    private const val DERIVED = 0.7f
    private const val SYNONYM = 0.6f
    private const val VOWELS = "aeiou"
    private const val WITHIN_WORDS = "'’-"
    private val HISSING = listOf("s", "x", "z", "ch", "sh")
    private val KEEPING_E = listOf("ee", "oe", "ye")
    private val LEADING = setOf("to", "a", "an", "the", "be")

    /** Endings (or whole words) that are spelled in two ways, and how long the word must be before them. */
    private val SPELLINGS = (
        "our or 2,tre ter 2,ise ize 2,isation ization 2,yse yze 2,ogue og 2,ence ense 2,lled led 4,lling ling 4,grey gray 0,tyre tire 0,plough plow 0," +
            "programme program 0,doughnut donut 0,pyjamas pajamas 0,moustache mustache 0,jewellery jewelry 0,yoghurt yogurt 0,mould mold 0,cosy cozy 0," +
            "aluminium aluminum 0,whisky whiskey 0,ageing aging 0,sceptical skeptical 0"
        ).split(',').map { it.split(' ') }.map { (a, b, stem) -> Triple(a, b, stem.toInt()) }

    /** Words that only look like forms of others (of new, good, even, she, her…), or have come to mean something else (training, parking). */
    private val NO_FORMS = (
        "news goods means shorts odds thing shed need seed feed weed evening herring inning outing longing lasting " +
            "training parking boxing booking bearing cupping stocking stockings"
        ).split(' ').toHashSet()

    /** Words for the same thing that are not told by their letters, for glosses that have only one of them. */
    private val SYNONYMS: Map<String, List<String>> = HashMap<String, List<String>>().apply {
        val sets = "autumn fall,mum mom mother mommy mummy,dad father daddy papa,film movie,holiday vacation,lorry truck,lift elevator," +
            "flat apartment,rubbish trash garbage,football soccer,trousers pants,sweets candy,biscuit cookie,petrol gasoline," +
            "underground subway metro,aeroplane airplane plane,tv television,phone telephone,photo photograph picture,fridge refrigerator," +
            "bike bicycle,exam examination,bye goodbye,hi hello,maths math mathematics,ok okay,shop store,ill sick,tap faucet," +
            "pavement sidewalk,postbox mailbox,chemist pharmacy,motorway highway,kid child,big large,begin start,shut close"
        for (set in sets.split(',')) {
            val words = set.split(' ')
            for (word in words) put(word, words - word)
        }
    }

    /** The basic forms of words, and the forms of basic ones that can be told in a gloss. */
    private val IRREGULAR = HashMap<String, MutableList<String>>()
    private val FORMS = HashMap<String, List<String>>()

    init {
        // Those with a * are mostly other words in glosses (a saw, the left, a rose).
        val table = "be am is are was were been being,have has had having,do does did done,go goes went gone,eat ate eaten,drink drank drunk," +
            "see saw* seen,buy bought,bring brought,think thought,teach taught,catch caught,fight fought,seek sought,child children,man men," +
            "woman women,foot feet,tooth teeth,mouse mice,goose geese,person people,run ran,write wrote written,speak spoke* spoken," +
            "take took taken,give gave given,come came,get got gotten getting,become became becoming,make made,say said,know knew known,grow grew grown,throw threw thrown," +
            "fly flew flown,draw drew drawn,leave left*,feel felt*,keep kept,sleep slept,sweep swept,meet met,lead led,feed fed,sit sat," +
            "stand stood,understand understood,tell told,sell sold,find found*,hear heard,lose lost,hold held,wear wore worn,tear tore torn," +
            "break broke* broken,choose chose chosen,steal stole* stolen,wake woke woken,forget forgot forgotten,begin began begun,sing sang sung," +
            "swim swam swum,ring rang rung,win won*,hang hung,send sent,spend spent,lend lent*,build built,bend bent,pay paid,lie lay* lain lying," +
            "die dying,tie tying,ride rode ridden,drive drove* driven,rise rose* risen,fall fell* fallen,shoot shot,stick stuck,strike struck," +
            "bite bit* bitten,hide hid hidden,shake shook shaken,freeze froze frozen,blow blew blown,dig dug,shine shone,knife knives,wife wives," +
            "life lives,leaf leaves,wolf wolves,half halves,shelf shelves,thief thieves,potato potatoes,tomato tomatoes,hero heroes"
        for (line in table.split(',')) {
            val words = line.split(' ')
            FORMS[words[0]] = words.drop(1).filter { !it.endsWith('*') }
            for (form in words.drop(1)) IRREGULAR.getOrPut(form.removeSuffix("*")) { ArrayList(1) }.add(words[0])
        }
    }
}
