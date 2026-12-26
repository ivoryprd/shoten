package io.github.ivoryprd.shoten.reverse

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EnglishTest {
    @Test
    fun tellsEnglishFromTheLanguagesLookedUp() {
        for (text in listOf("water", "to eat", "Café", "ice-cream", "don’t")) assertTrue(text, English.isMeaning(text))
        for (text in listOf("水", "たべる", "먹다", "Tシャツ", "CD를", "カラオケ box", "…", "")) assertFalse(text, English.isMeaning(text))
    }

    private fun wordAt(text: String, at: String): String? = English.wordAt(text, text.indexOf(at))?.let { text.substring(it) }

    @Test
    fun findsTheEnglishWordAtAPosition() {
        assertEquals("driver’s", wordAt("the driver’s seat", "r’s"))
        assertEquals("ice-cream", wordAt("some ice-cream.", "cream"))
        assertEquals("ice-cream", wordAt("some ice-cream.", "-"))
        assertEquals("café", wordAt("a café – open", "afé"))
        assertNull(wordAt("a café – open", "–"))
        assertNull(wordAt("room 101 is open", "101"))
        // These are words of the languages looked up.
        for (text in listOf("Tシャツ", "NHKの番組", "3人", "CD를")) assertNull(text, English.wordAt(text, 0))
        assertEquals("sale", wordAt("今日 sale です", "ale"))
    }

    @Test
    fun startsAtAWordThatSaysSomething() {
        fun first(text: String) = English.firstWord(text)?.let { text.substring(it) }
        assertEquals("weather", first("The weather is beautiful today"))
        assertEquals("cats", first("“It’s the cats’ home”"))
        assertEquals("It’s", first("It’s the"))
        assertEquals(null, first("…"))
    }

    @Test
    fun knowsWordsThatOnlyLookLikeForms() {
        fun check(word: String, vararg others: String) {
            for (other in others) {
                assertFalse("$word → $other", other in English.related(word))
                assertFalse("$other → $word", word in English.related(other))
            }
        }
        check("the", "thing", "thed")
        check("she", "shed")
        check("her", "herring")
        check("see", "seed")
        check("fee", "feed")
        check("new", "news")
        check("good", "goods")
        check("mean", "means")
        check("even", "evening")
        check("car", "caring", "cared")
        check("hat", "hated", "hating")
        check("rat", "rating", "rated")
        check("train", "training")
        check("ear", "earring")
        check("fill", "filed", "filing")
        check("us", "uses")
        // What these are the past of is understood, but in glosses they are other words.
        for ((past, verb) in listOf("saw" to "see", "left" to "leave", "rose" to "rise", "won" to "win", "bit" to "bite")) {
            assertTrue(verb in English.related(past))
            assertFalse(past in English.related(verb))
        }
    }

    @Test
    fun knowsFormsOfWords() {
        fun check(word: String, vararg others: String) {
            val related = English.related(word)
            assertEquals(1f, related[word])
            for (other in others) assertTrue("$word → $other", (related[other] ?: 0f) in 0.4f..0.99f)
        }
        check("ate", "eat", "eaten", "eating", "eats")
        check("studies", "study", "studied", "studying")
        check("running", "run", "ran")
        check("stop", "stopped", "stopping")
        check("make", "making", "made")
        check("box", "boxes")
        check("children", "child")
        check("colour", "color")
        check("organize", "organise")
        check("caring", "care")
        check("hated", "hate")
        check("open", "opened", "opening")
        check("controlled", "control")
        check("quit", "quitting")
        check("travelled", "traveled", "travel")
        check("see", "seen", "sees", "seeing")
        check("agree", "agreed", "agreeing")
        check("uses", "use")
        check("gray", "grey")
        check("fall", "fallen", "autumn")
        assertFalse("bus" in English.related("bu"))
    }

    @Test
    fun foldsAccentsAndWidths() {
        assertEquals("cafe", English.fold("café"))
        assertEquals("CD", English.fold("ＣＤ"))
        assertEquals("don't", English.fold("don’t"))
        assertEquals("driver", English.normalize("driver's"))
        assertEquals("dont", English.normalize("don't"))
    }
}
