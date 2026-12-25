package io.github.ivoryprd.shoten

import io.github.ivoryprd.shoten.lookup.Language
import io.github.ivoryprd.shoten.util.Cjk
import io.github.ivoryprd.shoten.util.Hangul

/** Works out which language to look text up in. */
object Languages {
    /** The languages that can be looked up. */
    val ALL = listOf(Language.JAPANESE, Language.CHINESE, Language.KOREAN)

    /**
     * The languages text on the screen may be in, the likeliest first: the one chosen in the
     * settings ([mode]), or those there are dictionaries for ([installed]). Korean comes first if
     * the [last] screen was in it.
     */
    fun ofScreen(mode: OcrMode, installed: List<Language>, last: Language): List<Language> {
        if (mode.language != null) return listOf(mode.language)
        val (first, others) = installed.partition { it == Language.KOREAN && last == Language.KOREAN }
        return (first + others).ifEmpty { listOf(Language.JAPANESE) }
    }

    /**
     * The language of [text] from another app: what its letters tell, or else [chosen], since
     * Chinese characters alone can be any of them. They are also what is left to look up if there
     * are no dictionaries for the language of the letters (as in 優の良品).
     */
    fun ofText(text: String, installed: List<Language>, chosen: Language): Language {
        val letters = byLetters(text)
        return when {
            letters != null && (letters in installed || installed.isEmpty() || !Cjk.containsHan(text)) -> letters
            chosen in installed -> chosen
            else -> installed.firstOrNull() ?: chosen
        }
    }

    /** The language that the letters of [text] tell: Hangul or kana, whichever there are more of. */
    fun byLetters(text: String): Language? {
        val hangul = Cjk.codePoints(text).count { Hangul.isHangul(it) }
        val kana = Cjk.codePoints(text).count { Cjk.isKana(it) }
        return when {
            hangul == 0 && kana == 0 -> null
            hangul > kana -> Language.KOREAN
            else -> Language.JAPANESE
        }
    }
}
