package io.github.ivoryprd.shoten.ocr

import io.github.ivoryprd.shoten.ocr.OcrScript.CHINESE
import io.github.ivoryprd.shoten.ocr.OcrScript.JAPANESE
import io.github.ivoryprd.shoten.ocr.OcrScript.KOREAN
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ScriptChoiceTest {
    /** Lines as a recognizer reads them, each with how sure it is of its characters. */
    private fun read(script: OcrScript, vararg lines: Pair<String, Float>) = ScriptChoice.Reading(
        script,
        OcrResult(lines.map { (text, c) -> OcrBlock(listOf(OcrLine(text.map { OcrChar(it.toString(), Box(0f, 0f, 1f, 1f), c) }))) }, 100, 100),
    )

    // What the recognizers made of the same lines on a device.
    private val koreanAsKorean = read(KOREAN, "오늘 날씨가 정말 좋네요." to 0.80f, "이 책은 어디에서 샀어요?" to 0.83f, "2026년 12월 25일 금요일" to 0.88f)
    private val koreanAsJapanese = read(JAPANESE, "世子O1号召早ユ9合LCh." to 0.17f, "O|想201C]A ★0R?" to 0.17f, "2026日12留25%9%" to 0.60f)
    private val japaneseAsJapanese = read(JAPANESE, "今日はとても良い天気" to 0.82f, "iPhoneを買った" to 0.77f)
    private val japaneseAsKorean = read(KOREAN, "속E3VU1굿T하ao" to 0.11f, "LUiP아hone ottd+" to 0.40f)
    private val chineseAsJapanese = read(JAPANESE, "今天天气很好" to 0.52f)
    private val chineseAsChinese = read(CHINESE, "今天天气很好" to 0.64f)

    @Test
    fun aSureReadingIsKept() {
        assertTrue(japaneseAsJapanese.sure && koreanAsKorean.sure)
        assertNull(ScriptChoice.next(listOf(japaneseAsJapanese), listOf(CHINESE, KOREAN)))
        assertNull(ScriptChoice.next(listOf(koreanAsKorean), listOf(JAPANESE, CHINESE)))
        // Text without letters of any of the languages is fine with any.
        assertNull(ScriptChoice.next(listOf(read(KOREAN, "Hello world" to 0.8f)), listOf(JAPANESE)))
    }

    @Test
    fun koreanIsTriedForWhatTheOthersMakeNoSenseOf() {
        assertFalse(koreanAsJapanese.sure)
        assertEquals(KOREAN, ScriptChoice.next(listOf(koreanAsJapanese), listOf(CHINESE, KOREAN)))
        assertEquals(KOREAN, ScriptChoice.best(listOf(koreanAsJapanese, koreanAsKorean)).script)
        assertNull(ScriptChoice.next(listOf(koreanAsJapanese, koreanAsKorean), listOf(CHINESE)))
        // Also where nothing was read at all.
        assertEquals(KOREAN, ScriptChoice.next(listOf(read(JAPANESE)), listOf(KOREAN)))
        // Without it, the reading stays.
        assertNull(ScriptChoice.next(listOf(koreanAsJapanese), emptyList()))
    }

    @Test
    fun theOthersAreTriedAfterKorean() {
        assertEquals(JAPANESE, ScriptChoice.next(listOf(japaneseAsKorean), listOf(JAPANESE, CHINESE)))
        assertNull(ScriptChoice.next(listOf(japaneseAsKorean, japaneseAsJapanese), listOf(CHINESE)))
        assertEquals(JAPANESE, ScriptChoice.best(listOf(japaneseAsKorean, japaneseAsJapanese)).script)
    }

    @Test
    fun whatMakesNoSenseIsLookedAtAgain() {
        // A caption in heavy outlined letters: in color two of eight lines were read, upside down.
        val inColor = read(KOREAN, "물RRE" to 0.17f, "룸S2름2E 교9202" to 0.05f)
        val inGray = read(KOREAN, "한코에서 친군를 만H0요!" to 0.15f, "강남구 역삼동" to 0.23f, "2026년 그2월 25일 금요일" to 0.42f)
        assertTrue(inColor.gibberish)
        assertSame(inGray, ScriptChoice.best(listOf(inColor, inGray)))
        assertSame(koreanAsKorean, ScriptChoice.best(listOf(koreanAsKorean, inGray)))
        assertTrue(japaneseAsKorean.gibberish)
        assertFalse(koreanAsKorean.gibberish || japaneseAsJapanese.gibberish || chineseAsChinese.gibberish)
        // Text in other letters alone makes sense if the recognizer is sure of it; no text might be missed text.
        assertFalse(read(KOREAN, "Hello world" to 0.8f).gibberish)
        assertTrue(read(KOREAN, "RRE S2" to 0.17f).gibberish)
        assertTrue(read(KOREAN).gibberish)
    }

    @Test
    fun theBetterOfTwoLooksCounts() {
        val gray = read(CHINESE, "今天天气很好" to 0.7f)
        assertSame(gray, ScriptChoice.best(listOf(read(JAPANESE, "今天" to 0.2f), read(CHINESE, "今天" to 0.2f), chineseAsJapanese, gray)))
    }

    @Test
    fun textWithoutKanaIsChinese() {
        assertEquals(CHINESE, ScriptChoice.next(listOf(chineseAsJapanese), listOf(CHINESE, KOREAN)))
        assertEquals(CHINESE, ScriptChoice.best(listOf(chineseAsJapanese, chineseAsChinese)).script)
        assertNull(ScriptChoice.next(listOf(chineseAsJapanese), listOf(KOREAN)))
        assertNull(ScriptChoice.next(listOf(chineseAsJapanese, chineseAsChinese), listOf(KOREAN)))
    }

    @Test
    fun difficultFontsStayInTheirLanguage() {
        // Heavy outlined text on a photo: unsure, but far more is read than in the wrong script.
        val hard = read(JAPANESE, "今日はとても良い天気" to 0.19f, "友達と映画を見た" to 0.20f)
        assertEquals(KOREAN, ScriptChoice.next(listOf(hard), listOf(KOREAN)))
        assertEquals(JAPANESE, ScriptChoice.best(listOf(hard, japaneseAsKorean)).script)
    }
}
