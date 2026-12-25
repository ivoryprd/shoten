package io.github.ivoryprd.shoten

import io.github.ivoryprd.shoten.lookup.Language.CHINESE
import io.github.ivoryprd.shoten.lookup.Language.JAPANESE
import io.github.ivoryprd.shoten.lookup.Language.KOREAN
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LanguagesTest {
    @Test
    fun screensAreInTheLanguagesWithDictionaries() {
        assertEquals(listOf(JAPANESE, CHINESE, KOREAN), Languages.ofScreen(OcrMode.AUTO, Languages.ALL, last = CHINESE))
        assertEquals(listOf(KOREAN), Languages.ofScreen(OcrMode.AUTO, listOf(KOREAN), last = JAPANESE))
        // Korean first if the last one was.
        assertEquals(listOf(KOREAN, JAPANESE, CHINESE), Languages.ofScreen(OcrMode.AUTO, Languages.ALL, last = KOREAN))
        assertEquals(listOf(JAPANESE, CHINESE), Languages.ofScreen(OcrMode.AUTO, listOf(JAPANESE, CHINESE), last = KOREAN))
        assertEquals(listOf(JAPANESE), Languages.ofScreen(OcrMode.AUTO, emptyList(), last = KOREAN))
        // Or the one chosen.
        assertEquals(listOf(KOREAN), Languages.ofScreen(OcrMode.KOREAN, Languages.ALL, last = JAPANESE))
    }

    @Test
    fun textTellsItsLanguageByItsLetters() {
        assertEquals(KOREAN, Languages.byLetters("學校에서"))
        assertEquals(JAPANESE, Languages.byLetters("学校で"))
        assertNull(Languages.byLetters("学校 school"))
        assertEquals(KOREAN, Languages.ofText("한국어", Languages.ALL, chosen = JAPANESE))
        assertEquals(CHINESE, Languages.ofText("学校", Languages.ALL, chosen = CHINESE))
        // Only as far as there are dictionaries.
        assertEquals(CHINESE, Languages.ofText("学校で", listOf(CHINESE), chosen = JAPANESE))
        assertEquals(KOREAN, Languages.ofText("한국어", listOf(JAPANESE), chosen = CHINESE))
        assertEquals(JAPANESE, Languages.ofText("学校", emptyList(), chosen = JAPANESE))
    }
}
