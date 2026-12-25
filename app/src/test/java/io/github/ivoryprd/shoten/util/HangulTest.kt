package io.github.ivoryprd.shoten.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.text.Normalizer

class HangulTest {
    @Test
    fun takesSyllablesApart() {
        assertEquals("ㅁㅓㄱㄷㅏ", Hangul.letters("먹다"))
        assertEquals("ㅇㅓㅄㄷㅏ", Hangul.letters("없다"))
        assertEquals("ㅃㅏㄹㄱㅏㅎㄷㅏ", Hangul.letters("빨갛다"))
        assertEquals("KㅂㅜㄴㅈㅏㅇA", Hangul.letters("K분장A"))
        assertEquals("學ㄱㅛ", Hangul.letters("學교"))
    }

    @Test
    fun putsSyllablesTogether() {
        for (s in listOf("먹다", "없다", "빨갛다", "아이", "안녕하세요", "값이 싸다", "읽었습니다", "K-드라마", "꽃잎", "뷁", "學교")) {
            assertEquals(s, Hangul.syllables(Hangul.letters(s)))
        }
        // A consonant before a vowel starts the next syllable.
        assertEquals("가나", Hangul.syllables("ㄱㅏㄴㅏ"))
        assertEquals("간", Hangul.syllables("ㄱㅏㄴ"))
        // These can't be tails.
        assertEquals("가ㄸ", Hangul.syllables("ㄱㅏㄸ"))
    }

    @Test
    fun everySyllableSurvivesTheRoundTrip() {
        val all = String(CharArray(0xD7A3 - 0xAC00 + 1) { (0xAC00 + it).toChar() })
        assertEquals(all, Hangul.syllables(Hangul.letters(all)))
    }

    @Test
    fun classifiesCharacters() {
        assertTrue(Hangul.isHangul('가'.code))
        assertTrue(Hangul.isHangul('힣'.code))
        assertTrue(Hangul.isHangul('ㅋ'.code))
        assertFalse(Hangul.isHangul('學'.code))
        assertFalse(Hangul.isHangul('あ'.code))
        assertFalse(Hangul.isSyllable('ㅋ'))
        assertTrue(Hangul.contains("BTS는"))
        assertFalse(Hangul.contains("ㅋㅋ BTS"))
        assertTrue(Hangul.hasTail('각'))
        assertFalse(Hangul.hasTail('가'))
    }

    @Test
    fun normalizesSeparateLetters() {
        val decomposed = Normalizer.normalize("한국어", Normalizer.Form.NFD)
        assertEquals(8, decomposed.length)
        assertEquals("한국어", Hangul.normalize(decomposed))
        assertEquals("한국어 é", Hangul.normalize("한국어 é"))
    }
}
