package io.github.ivoryprd.shoten.lookup

import io.github.ivoryprd.shoten.reverse.MeaningQuery

/** The language of a dictionary's headwords, which decides how text is scanned. */
enum class Language(val code: String) {
    JAPANESE("ja"),
    CHINESE("zh"),
    KOREAN("ko"),
    OTHER("");

    companion object {
        fun fromCode(code: String?): Language = when {
            code == null -> OTHER
            code.equals("ja", true) || code.startsWith("ja-", true) || code.equals("jpn", true) -> JAPANESE
            code.equals("zh", true) || code.startsWith("zh-", true) || code.equals("yue", true) ||
                code.equals("cmn", true) -> CHINESE
            code.equals("ko", true) || code.startsWith("ko-", true) || code.equals("kor", true) -> KOREAN
            else -> OTHER
        }
    }
}

data class TagInfo(val name: String, val category: String, val order: Int, val notes: String, val score: Int)

/** An installed dictionary as seen by the lookup engine. */
interface DictionaryRef {
    val id: String
    val title: String
    /** Lower values are shown first. */
    val priority: Int
    val language: Language
    /** "pinyin-numbered" for readings like "zhong1 wen2"; null otherwise. */
    val readingFormat: String?
    /** The dictionary's styles.css, if any. */
    val styles: String?

    fun decodeGlossary(data: ByteArray): List<Any?>
    fun tag(name: String): TagInfo?
}

class TermRow(
    val dictionary: DictionaryRef,
    val rowId: Long,
    val expression: String,
    val reading: String,
    /**
     * Alternative written form: the traditional form of a simplified Chinese headword, or the hanja
     * of a Korean one.
     */
    val alt: String?,
    val definitionTags: String,
    val rules: String,
    val score: Int,
    val sequence: Long?,
    val termTags: String,
    /** The glossary as the dictionary stores it. */
    val glossaryData: ByteArray,
) {
    /** Glossary items: strings, structured content objects, or [term, [rules]] redirects. */
    val glossary: List<Any?> by lazy { dictionary.decodeGlossary(glossaryData) }
}

class TermMetaRow(val dictionary: DictionaryRef, val expression: String, val mode: String, val data: Any?)

class KanjiRow(
    val dictionary: DictionaryRef,
    val character: String,
    val onyomi: String,
    val kunyomi: String,
    val tags: String,
    val meanings: List<String>,
    val stats: Map<String, String>,
)

/** Access to installed dictionaries. Implementations return rows of enabled dictionaries only. */
interface TermSource {
    /** Rows whose expression (or reading, if [includeReadings]) equals one of [keys]. */
    fun findTerms(keys: Collection<String>, language: Language, includeReadings: Boolean): List<TermRow>

    /** Rows of [dictionary] whose expression equals one of [expressions]. */
    fun findTermsByExpression(dictionary: DictionaryRef, expressions: Collection<String>): List<TermRow>

    fun findTermMeta(expressions: Collection<String>, language: Language): List<TermMetaRow>

    /** The entries of kanji dictionaries for [characters], from those for [language]. */
    fun findKanji(characters: Collection<String>, language: Language): List<KanjiRow>
}

class TermMatch(
    val row: TermRow,
    /** Length (in UTF-16 units) of the scanned text this match covers. */
    val sourceLength: Int,
    val reasons: List<String>,
    /** Index of the text variant (0 = text as scanned) that matched. */
    val variant: Int,
    val byReading: Boolean,
    /** Where in the scanned text the match starts. */
    val start: Int = 0,
    /** How unlikely this reading of the text is (Korean only). */
    val cost: Int = 0,
)

class TermGroup(
    val expression: String,
    val reading: String,
    val alt: String?,
    val sourceLength: Int,
    val reasons: List<String>,
    val entries: List<TermMatch>,
    val meta: List<TermMetaRow>,
)

class LookupResult(
    /** The scanned text (after normalization) the matches refer to. */
    val text: String,
    val language: Language,
    val groups: List<TermGroup>,
    /** The kanji of the word that was found, from kanji dictionaries; its hanja, in Korean. */
    val kanji: List<KanjiRow>,
    /**
     * Where in [text] the word that was found starts. 0 but for Korean, where the text can start
     * before the character looked up: at the start of its word.
     */
    val matchStart: Int = 0,
    /** The hanja of the word that was found, from the app's own table (Korean only). */
    val hanja: List<HanjaEntry> = emptyList(),
    /** The English that [groups] were found by, if this is a reverse lookup. */
    val meaning: MeaningQuery? = null,
) {
    /** The length of the word that was found: the first group is the longest match. */
    val matchLength: Int get() = groups.firstOrNull()?.sourceLength ?: 0
    val isEmpty: Boolean get() = groups.isEmpty() && kanji.isEmpty() && hanja.isEmpty()

    /** The same with [word] before others that are written like it (上手 is じょうず, うわて or かみて). */
    fun startingWith(word: TermGroup): LookupResult {
        val sorted = groups.sortedBy { g ->
            when {
                g.expression != word.expression || g.reading != word.reading -> 2
                g.alt != word.alt -> 1
                else -> 0
            }
        }
        return LookupResult(text, language, sorted, kanji, matchStart, hanja, meaning)
    }

    companion object {
        fun empty(text: String, language: Language) = LookupResult(text, language, emptyList(), emptyList())
    }
}
