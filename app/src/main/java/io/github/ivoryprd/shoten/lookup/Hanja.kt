package io.github.ivoryprd.shoten.lookup

import io.github.ivoryprd.shoten.util.Cjk
import io.github.ivoryprd.shoten.util.Hangul
import java.io.InputStream
import java.text.Normalizer

/** A hanja in the app's own table. */
data class HanjaEntry(
    val character: String,
    /** Its Korean names, which are a meaning and the reading (배울 학), by reading: "풍류 악 · 좋아할 요". */
    val names: String,
    /** Its meaning in English. */
    val meaning: String,
    val strokes: Int,
    /** Whether it is one of the 1,800 hanja taught in schools. */
    val basic: Boolean,
)

/** The table of hanja that comes with the app (made by tools/hanja_table.py), read when first needed. */
class HanjaTable(open: () -> InputStream) {
    private val lines: Map<String, String> by lazy {
        val map = HashMap<String, String>(12000)
        open().bufferedReader().useLines { lines ->
            for (line in lines) if (!line.startsWith("#")) map[line.substringBefore('\t')] = line
        }
        map
    }

    operator fun get(character: String): HanjaEntry? {
        val fields = lines[character]?.split('\t') ?: return null
        return HanjaEntry(
            character = fields[0],
            names = fields.getOrElse(1) { "" },
            meaning = fields.getOrElse(2) { "" },
            strokes = fields.getOrNull(3)?.toIntOrNull() ?: 0,
            basic = fields.getOrNull(4) == "B",
        )
    }
}

/** Finds the hanja of Korean words and which syllable each belongs to. */
object Hanja {
    /**
     * The hanja that a dictionary entry gives for the word [expression], or null: 學校 for 학교,
     * 工夫하다 for 공부하다, 空港bus for 공항버스, or 沙果/砂果 for 사과, which has two spellings.
     */
    fun find(expression: String, reading: String, glossary: List<Any?>): String? {
        if (!Hangul.contains(expression) || Cjk.containsHan(expression)) return null
        // Some dictionaries have the hanja where Japanese ones have the reading.
        val text = if (Cjk.containsHan(reading)) reading else origin(glossary)
        return text?.trim()?.takeIf { Cjk.containsHan(it.replace(BRACKETS, "")) }
    }

    /** The origin of the word in the structured content of KRDICT and similar dictionaries, or of Wiktionary. */
    private fun origin(node: Any?): String? = when (node) {
        is List<*> -> node.firstNotNullOfOrNull { origin(it) }
        is Map<*, *> -> {
            val data = node["data"] as? Map<*, *>
            when {
                data?.get("class") == "origin" -> text(node["content"])
                data?.get("content") == "Grammar-content" -> WIKTIONARY_HANJA.find(text(node["content"]))?.groupValues?.get(1)
                else -> origin(node["content"])
            }
        }
        else -> null
    }

    private fun text(node: Any?): String = when (node) {
        is String -> node
        is List<*> -> node.joinToString("") { text(it) }
        is Map<*, *> -> text(node["content"])
        else -> ""
    }

    /**
     * Splits [word], written in Hangul, into segments with the hanja of each syllable that has one:
     * 공부하다 with 工夫하다 becomes 공(工) 부(夫) 하다. Null if they don't fit together.
     */
    fun distribute(word: String, hanja: String): List<FuriganaSegment>? {
        val segments = align(word, 0, Cjk.codePoints(firstSpelling(hanja)).toList(), 0) ?: return null
        if (segments.none { it.ruby != null }) return null
        // Neighbors without hanja go together.
        val out = ArrayList<FuriganaSegment>()
        for (s in segments) {
            val last = out.lastOrNull()
            if (s.ruby == null && last != null && last.ruby == null) out[out.size - 1] = FuriganaSegment(last.text + s.text, null) else out.add(s)
        }
        return out
    }

    /** The first of the spellings in [hanja] if there are several (沙果/砂果), without marks and notes. */
    fun firstSpelling(hanja: String): String {
        // Marks for changed loanwords and irregular readings say nothing here.
        val spellings = normalize(hanja).filterNot { it in "←▼▽△-" }.replace(BRACKETS, "").split(OR)
        // The last one has the rest of the word (連繫/聯繫되다).
        return spellings.first().let { if (spellings.size > 1) it + spellings.last().drop(it.length) else it }
    }

    private fun align(word: String, at: Int, spelling: List<Int>, from: Int): List<FuriganaSegment>? {
        if (at == word.length) return if (from == spelling.size) emptyList() else null
        val c = word[at]
        // Wiktionary has only 認定 for 인정되다.
        if (from == spelling.size) return word.substring(at).takeIf { it.length > 1 && it.endsWith("다") }?.let { listOf(FuriganaSegment(it, null)) }
        val cp = spelling[from]
        fun plain(next: Int) = align(word, at + 1, spelling, next)?.let { listOf(FuriganaSegment(c.toString(), null)) + it }
        return when {
            cp == c.code -> plain(from + 1)
            cp == ' '.code -> align(word, at, spelling, from + 1)
            c == ' ' || c == '-' -> plain(from)
            c.isDigit() -> plain(from + 1) ?: plain(from) // 第五 for 제5
            Cjk.isHan(cp) -> if (!Hangul.isSyllable(c)) null else align(word, at + 1, spelling, from + 1)?.let {
                listOf(FuriganaSegment(c.toString(), String(Character.toChars(cp)))) + it
            }
            Hangul.isSyllable(cp) -> null
            else -> {
                // Part of a loanword (空港bus), which takes up any number of syllables.
                var end = from
                while (end < spelling.size && !Cjk.isHan(spelling[end]) && !Hangul.isSyllable(spelling[end])) end++
                plain(end) ?: plain(from)
            }
        }
    }

    /** Characters that only exist for compatibility with old encodings as the ones they stand for. */
    fun normalize(s: String): String = Normalizer.normalize(s, Normalizer.Form.NFC)

    private val BRACKETS = Regex("\\[[^]]*]")
    private val OR = Regex("[/／，]| and ")
    private val WIKTIONARY_HANJA = Regex("\\bhanja ([^,()]+)")
}
