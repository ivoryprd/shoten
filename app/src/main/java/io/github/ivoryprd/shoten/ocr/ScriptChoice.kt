package io.github.ivoryprd.shoten.ocr

import io.github.ivoryprd.shoten.lookup.Language
import io.github.ivoryprd.shoten.util.Cjk
import io.github.ivoryprd.shoten.util.Hangul

/** The recognizers for text: there is one for each language. */
enum class OcrScript(val language: Language) {
    JAPANESE(Language.JAPANESE),
    CHINESE(Language.CHINESE),
    KOREAN(Language.KOREAN);

    /** Whether [cp] is one of the letters that only text in this script has (not Latin ones, digits or punctuation). */
    fun isOwn(cp: Int): Boolean = when (this) {
        JAPANESE -> Cjk.isJapanese(cp)
        CHINESE -> Cjk.isHan(cp)
        KOREAN -> Hangul.isHangul(cp)
    }

    companion object {
        fun of(language: Language) = entries.firstOrNull { it.language == language } ?: JAPANESE
    }
}

/**
 * Works out which recognizer fits a screen whose language isn't known, trying one after the other.
 * Each reads any text, but makes gibberish of the others' and is unsure of it: of its own letters it
 * is 50-85 % sure on average (20-50 % with difficult fonts), of those it takes others' for 10-20 %.
 */
internal object ScriptChoice {
    class Reading(val script: OcrScript, val result: OcrResult) {
        private val lines = result.blocks.flatMap { it.lines }
        private val own = lines.flatMap { it.chars }.filter { c -> c.text.isNotBlank() && script.isOwn(c.text.codePointAt(0)) }

        /** How much there is of the script's own letters, counted by how sure the recognizer is of each. */
        val weight: Float = own.sumOf { it.confidence.toDouble() }.toFloat()

        /** How sure the recognizer is of the script's own letters (null if there are none). */
        val confidence: Float? = if (own.isEmpty()) null else weight / own.size

        /** Whether the recognizer is sure enough of what it read not to try another. */
        val sure: Boolean
            get() {
                fun count(line: OcrLine) = line.chars.count { it.text.isNotBlank() }
                val all = lines.sumOf(::count)
                val unsure = lines.filter { (LineSheet.confidence(it) ?: 1f) < SURE }.sumOf(::count)
                return all > 0 && unsure < UNSURE_SHARE * all && (confidence ?: 1f) >= SURE
            }

        /** Whether what was read makes no sense, or nothing was. */
        val gibberish: Boolean
            get() {
                val all = lines.flatMap { it.chars }.filter { it.text.isNotBlank() }
                return all.isEmpty() || (confidence ?: (all.sumOf { it.confidence.toDouble() }.toFloat() / all.size)) < GIBBERISH
            }

        /** Without kana (which Japanese text nearly always has), it is probably Chinese. */
        val looksChinese: Boolean get() = own.isNotEmpty() && own.none { Cjk.isKana(it.text.codePointAt(0)) }
    }

    /** Which of the recognizers [left] to try after the [readings] so far, or null if the best of those will do. */
    fun next(readings: List<Reading>, left: List<OcrScript>): OcrScript? {
        val best = best(readings)
        val chinese = OcrScript.CHINESE in left && best.script == OcrScript.JAPANESE && best.looksChinese
        val korean = OcrScript.KOREAN in left && !best.sure
        return when {
            chinese && korean -> if ((best.confidence ?: 0f) < GIBBERISH) OcrScript.KOREAN else OcrScript.CHINESE
            chinese -> OcrScript.CHINESE
            korean -> OcrScript.KOREAN
            best.script == OcrScript.KOREAN && !best.sure -> left.firstOrNull()
            else -> null
        }
    }

    /** The one of the [readings] (which aren't empty; there can be several with a script) in the text's own language. */
    fun best(readings: List<Reading>): Reading {
        val best = readings.maxBy { it.weight }
        if (best.script == OcrScript.KOREAN) return best
        // Both read most of each other's characters.
        fun bestIn(script: OcrScript) = readings.filter { it.script == script }.maxByOrNull { it.weight }
        val chinese = bestIn(OcrScript.CHINESE)?.takeIf { it.weight > 0f }
        return if (chinese != null && bestIn(OcrScript.JAPANESE)?.looksChinese == true) chinese else best
    }

    /** The confidence from which on a reading is likely right, whatever the font. */
    private const val SURE = 0.4f

    /** How much of the text may be in lines the recognizer isn't sure of. */
    private const val UNSURE_SHARE = 0.25f

    /** The confidence below which text is rather in another script than in a difficult font. */
    const val GIBBERISH = 0.25f
}
