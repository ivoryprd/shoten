package io.github.ivoryprd.shoten.reverse

import io.github.ivoryprd.shoten.util.Cjk
import io.github.ivoryprd.shoten.util.Hangul

/** One of the English meanings that a dictionary entry gives. */
class Gloss(
    /** Its words, without a leading "to" or article and without remarks in parentheses. */
    val words: List<String>,
    /** All its words, those of the remarks too; null if there are none. */
    val withRemarks: List<String>?,
    /** The words with a hyphen in them, written as one: "goodbye" of "good-bye". */
    val compounds: List<String>,
    val isVerb: Boolean,
    /** How much it says about the entry: less if it comes late, or is rare or dated. */
    val weight: Float,
    /** Which sense of the entry it belongs to. */
    val sense: Int,
)

class Meanings(
    val glosses: List<Gloss>,
    /** Whether it also stands for another word, as rare characters of Chinese do ("variant of 於"). */
    val isVariant: Boolean,
    /** Whether it is a Japanese word that is mostly written in kana though it has kanji. */
    val usuallyKana: Boolean,
    /** The glosses of each sense as the dictionary has them, if they were asked for. */
    val senses: List<String>,
)

/** Reads the English meanings out of the glossaries of dictionaries. */
object GlossReader {
    /**
     * The meanings in [glossary], which is as Yomitan dictionaries have it: strings or structured
     * content. [tags] are the tags of the entry. What only explains or illustrates the meanings
     * (notes, examples, references, tables of forms) is left out. [Meanings.senses] are only
     * there if [withText].
     */
    fun read(glossary: List<Any?>, tags: String = "", withText: Boolean = false): Meanings {
        val reader = Reader(if (NOT_ALONE.any { it in tags }) AFFIX else 1f, withText)
        for (item in glossary) {
            when (item) {
                is String -> reader.sense(1f) { reader.gloss(item) }
                is Map<*, *> -> when (item["type"]) {
                    "text" -> reader.sense(1f) { reader.gloss(item["text"] as? String ?: "") }
                    "structured-content" -> reader.structured(item["content"])
                }
            }
        }
        return Meanings(reader.glosses, reader.isVariant, reader.usuallyKana, reader.texts)
    }

    private class Reader(private val base: Float, withText: Boolean) {
        val glosses = ArrayList<Gloss>()
        val texts = ArrayList<String>()

        /** What the glosses of the sense are so far. */
        private val senseText = if (withText) StringBuilder() else null
        var usuallyKana = false
            private set
        var isVariant = false
            private set
        private var senses = 0
        private var inSense = false
        private var senseWeight = 1f
        private var position = 0

        /** Whether the glossary marks what its glosses are, as Jitendex and KRDICT do. */
        private var marked = false

        /** What [read] finds is another sense, unless it is part of one already. */
        inline fun sense(weight: Float, read: () -> Unit) {
            if (inSense) return read()
            inSense = true
            senseWeight = base * weight * maxOf(SENSE_FLOOR, 1 - SENSE_STEP * senses)
            position = 0
            val before = glosses.size
            read()
            if (glosses.size > before) {
                senses++
                senseText?.let { texts.add(it.toString()) }
            }
            senseText?.setLength(0)
            inSense = false
        }

        fun structured(content: Any?) {
            marked = isMarked(content)
            walk(content, 1f)
            if (marked) return
            // Whatever text there is, block by block.
            val text = StringBuilder()
            blocks(content, text)
            for (line in text.split('\n')) if (line.isNotBlank()) sense(1f) { gloss(line) }
        }

        private fun isMarked(node: Any?): Boolean = when (node) {
            is List<*> -> node.any(::isMarked)
            is Map<*, *> -> kind(node).let { it == GLOSSARY || it == LEMMA } || isMarked(node["content"])
            else -> false
        }

        private fun walk(node: Any?, weight: Float) {
            if (!marked) return
            when (node) {
                is List<*> -> node.forEach { walk(it, weight) }
                is Map<*, *> -> {
                    val kind = kind(node)
                    when {
                        kind in SKIPPED || node["tag"] == "details" -> return
                        kind == LEMMA -> sense(weight) { gloss(text(node)) }
                        kind == GLOSSARY -> sense(weight) { children(node).forEach { gloss(text(it)) } }
                        kind == "sense-group" || kind == "sense" -> {
                            val own = weight * tagWeight(children(node))
                            if (kind == "sense") sense(own) { children(node).forEach { walk(it, own) } } else children(node).forEach { walk(it, own) }
                        }
                        else -> walk(node["content"], weight)
                    }
                }
            }
        }

        /** What the tags among [nodes] make of the glosses beside them: rare or dated words count for less. */
        private fun tagWeight(nodes: List<Any?>): Float {
            var weight = 1f
            var affix = false
            var particle = false
            var free = false
            for (node in nodes) {
                val data = (node as? Map<*, *>)?.get("data") as? Map<*, *> ?: continue
                val code = data["code"] as? String ?: continue
                if (data["content"] == "part-of-speech-info") {
                    when (code) {
                        in AFFIXES -> affix = true
                        "prt" -> particle = true
                        else -> free = true
                    }
                } else {
                    if (code == "uk" && senses == 0) usuallyKana = true
                    weight = minOf(weight, USAGE[code] ?: 1f)
                }
            }
            return if (free) weight else if (affix) weight * AFFIX else if (particle) weight * PARTICLE else weight
        }

        /** Adds the meanings in [text], which has them separated by semicolons. */
        fun gloss(text: String) {
            senseText?.run { if (isNotEmpty()) append("; "); append(text.trim()) }
            val folded = English.fold(text)
            val words = ArrayList<String>(6)
            var all: ArrayList<String>? = null
            var compounds: ArrayList<String>? = null
            val word = StringBuilder()
            // The parts of a hyphenated word so far.
            val compound = StringBuilder()
            // How many parentheses are open, or something that is not to be ended by one: what
            // comes after a comma ("Tokyo, capital of Japan") or a colon ("the four elements:
            // earth, water…").
            var depth = 0
            var foreign = false
            var remark = 1f

            fun endWord(hyphen: Boolean = false) {
                if (word.isEmpty()) return
                val w = English.normalize(word.trim { it == '\'' }.toString())
                word.setLength(0)
                if (w.isEmpty() || w.length > MAX_WORD) return
                if (compound.isNotEmpty() && !hyphen) (compounds ?: ArrayList<String>(1).also { compounds = it }).add("$compound$w")
                if (hyphen) compound.append(w) else compound.setLength(0)
                if (depth > 0) {
                    REMARKS[w]?.let { if (words.isEmpty()) remark = minOf(remark, it) }
                    (all ?: ArrayList(words).also { all = it }).add(w)
                } else {
                    words.add(w)
                    all?.add(w)
                }
            }

            fun endGloss() {
                endWord()
                add(words, all, compounds.orEmpty(), remark, foreign)
                words.clear()
                all = null
                compounds = null
                compound.setLength(0)
                depth = 0
                foreign = false
                remark = 1f
            }

            for ((i, c) in folded.withIndex()) {
                when {
                    English.isWordChar(c) || c == '\'' -> word.append(c.lowercaseChar())
                    c == '-' && i + 1 < folded.length && English.isWordChar(folded[i + 1]) ->
                        if (!English.isPrefix(word)) endWord(hyphen = true)
                    c == '(' || c == '（' -> { endWord(); depth++ }
                    c == ')' || c == '）' -> { endWord(); if (depth % AFTER_COMMA > 0) depth-- }
                    // Pinyin, in the references of CC-CEDICT: 和尚[he2 shang5].
                    c == '[' -> { endWord(); depth += PINYIN }
                    c == ']' -> { word.setLength(0); if (depth >= PINYIN) depth -= PINYIN }
                    c == '\n' || c == ';' && (depth == 0 || depth == AFTER_COMMA) -> endGloss()
                    c == ',' && depth == 0 -> if (isAnother(folded, i + 1)) endGloss() else { endWord(); depth = AFTER_COMMA }
                    c == ':' && depth == 0 && folded.getOrNull(i + 1) == ' ' -> {
                        endWord()
                        // A definition has semicolons of its own: "butcher: A person who…; …".
                        val definition = folded.substring(i + 1).trimStart().firstOrNull()?.isUpperCase() == true
                        if (words.isNotEmpty() && words[0] !in REFERENCES) depth = if (definition) DEFINITION else AFTER_COMMA
                    }
                    else -> {
                        endWord()
                        if (depth == 0 && (Cjk.isHan(c.code) || Cjk.isKana(c.code) || Hangul.isHangul(c.code))) foreign = true
                    }
                }
                if (depth >= PINYIN) word.setLength(0)
            }
            endGloss()
        }

        /** Whether what follows a comma at [from] is another meaning ("dog, hound") rather than more about the same. */
        private fun isAnother(text: String, from: Int): Boolean {
            var i = from
            while (i < text.length && text[i] == ' ') i++
            if (i == text.length || !text[i].isLowerCase()) return false
            var spaces = 0
            while (i < text.length && text[i] !in ",;\n(") if (text[i++] == ' ') spaces++
            return spaces < MAX_SHORT
        }

        private fun add(words: List<String>, all: List<String>?, compounds: List<String>, remark: Float, foreign: Boolean) {
            // All in parentheses: "(honorific prefix)".
            val main = words.ifEmpty { all } ?: return
            if (main.isEmpty()) return
            if (foreign && main[0] in REFERENCES) {
                if ("variant" in main) isVariant = true
                return
            }
            val start = English.coreStart(main)
            // Where senses are marked, their glosses go from the closest to the loosest.
            val order = if (marked) maxOf(ORDERED_FLOOR, 1 - ORDERED_STEP * position++) else maxOf(POSITION_FLOOR, 1 - POSITION_STEP * position++)
            val weight = senseWeight * remark * order
            glosses.add(
                Gloss(
                    main.subList(start, minOf(main.size, start + MAX_WORDS)).toList(),
                    all?.takeIf { words.isNotEmpty() }?.let { it.subList(English.coreStart(it), minOf(it.size, MAX_WORDS)).toList() },
                    compounds,
                    main[0] == "to" && main.size > 1,
                    weight,
                    senses,
                ),
            )
        }
    }

    private fun kind(node: Map<*, *>): String? {
        val data = node["data"] as? Map<*, *> ?: return null
        return data["content"] as? String ?: data["class"] as? String
    }

    private fun children(node: Map<*, *>): List<Any?> = node["content"].let { it as? List<*> ?: listOf(it) }

    private fun text(node: Any?): String = StringBuilder().also { append(node, it) }.toString()

    private fun append(node: Any?, out: StringBuilder) {
        when (node) {
            is String -> out.append(node)
            is List<*> -> node.forEach { append(it, out) }
            is Map<*, *> -> when (node["tag"]) {
                "rt", "rp" -> Unit
                "br" -> out.append('\n')
                else -> append(node["content"], out)
            }
        }
    }

    /** Appends the text of [node] with each block on a line of its own. */
    private fun blocks(node: Any?, out: StringBuilder) {
        when (node) {
            is String -> out.append(node)
            is List<*> -> node.forEach { blocks(it, out) }
            is Map<*, *> -> {
                val tag = node["tag"]
                if (tag == "rt" || tag == "rp" || tag == "details" || kind(node)?.lowercase()?.let { k -> ASIDE.any { it in k } } == true) return
                val block = tag == "br" || tag in BLOCKS
                if (block) out.append('\n')
                blocks(node["content"], out)
                if (block) out.append('\n')
            }
        }
    }

    private const val GLOSSARY = "glossary"
    private const val LEMMA = "lemma"
    private const val SENSE_STEP = 0.12f
    private const val SENSE_FLOOR = 0.5f
    private const val POSITION_STEP = 0.05f
    private const val POSITION_FLOOR = 0.75f
    private const val ORDERED_STEP = 0.09f
    private const val ORDERED_FLOOR = 0.6f
    private const val AFFIX = 0.7f
    private const val PARTICLE = 0.85f
    private const val MAX_WORD = 30
    private const val MAX_WORDS = 16
    private const val MAX_SHORT = 3
    private const val AFTER_COMMA = 100
    private const val DEFINITION = 200
    private const val PINYIN = 10_000

    private val SKIPPED = setOf("forms", "attribution", "redirect-glossary", "xref", "antonym", "sense-note", "lang-source", "example-sentence", "info-gloss", "examples", "def")
    private val BLOCKS = setOf("div", "p", "li", "ul", "ol", "table", "tr", "td", "th", "summary")
    private val ASIDE = listOf("example", "etymology", "attribution", "backlink", "tag", "form", "note", "xref", "grammar", "head")

    /** Parts of speech (of Jitendex) that are not words by themselves. */
    private val AFFIXES = setOf("pref", "suf", "n-pref", "n-suf", "ctr")

    /** The same in the tags of KRDICT. */
    private val NOT_ALONE = listOf("Affix", "Bound", "Ending", "Particle")

    /** How much glosses count that have these tags (of Jitendex). */
    private val USAGE = HashMap<String, Float>().apply {
        "arch obs rare dated hist vulg derog X sl net-sl chn m-sl joc poet".split(' ').forEach { put(it, 0.6f) }
        "hon hum pol col fam male fem form euph sens".split(' ').forEach { put(it, 0.9f) }
    }

    /** The same for remarks in parentheses before a gloss: "(old) to go". */
    private val REMARKS = mapOf("old" to 0.6f, "archaic" to 0.6f, "dialect" to 0.6f, "slang" to 0.7f, "vulgar" to 0.6f, "literary" to 0.7f, "bound" to 0.7f)

    /** What glosses begin with that only refer to other words, which follow in Chinese characters. */
    private val REFERENCES = (
        "variant old archaic see also same cl used erhua contracted abbr abbreviation short another alternative dialectal mandarin opposite cf"
        ).split(' ').toHashSet()
}
