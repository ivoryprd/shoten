package io.github.ivoryprd.shoten.lookup

import io.github.ivoryprd.shoten.dict.importer.DictionaryMetadata
import io.github.ivoryprd.shoten.testing.MemoryDictionary
import io.github.ivoryprd.shoten.testing.MemoryTermSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Lookups in Korean text through [LookupEngine]. */
class KoreanLookupTest {
    private val dict = MemoryDictionary("krdict").apply {
        var sequence = 1L
        fun add(expression: String, rules: String, stars: Int, alt: String? = null, tags: String = "", gloss: String = "\"$expression\"") =
            term(expression, "", alt, tags, rules, stars * 100 + 99, "[$gloss]", sequence++, "")

        add("학교", "n", 3, "學校")
        add("학생", "n", 3, "學生")
        add("대학", "n", 3, "大學")
        add("대학생", "n", 3, "大學生")
        add("환경", "n", 3, "環境")
        add("오염", "n", 2, "汚染")
        add("사과", "n", 3, "沙果")
        add("사과", "n", 2, "謝過")
        add("고속", "n", 2, "高速")
        add("도로", "n", 3, "道路")
        add("고속 도로", "n", 3, "高速道路")
        add("하다", "v", 3)
        add("먹다", "v", 3)
        add("먹", "n", 0)
        add("있다", "adj", 3)
        add("보다", "v", 3)
        add("나", "pn", 3)
        add("나다", "v", 3)
        add("날다", "v", 3)
        add("집", "n", 3)
        add("비빔밥", "n", 3)
        add("용", "", 0, "用", tags = "Affix")
        add("학", "", 0, "學", tags = "Affix")
        add("어린이", "n", 3)
        add("간", "n", 1, "肝")
        add("가다", "v", 3)
        add("고속도로", "", -1, gloss = """["고속 도로",["붙여쓰기"]]""")
        term("가라오께", "", null, "", "", 0, """[["가라오케",["이형태"]]]""", sequence++, "")
        add("가라오케", "n", 1)
        add("t", "n", 0)
        add("CD", "n", 1)
        add("명", "n", 3, "名")
        add("3", "n", 0)
        finish(DictionaryMetadata("KRDICT", "1", 3, Language.KOREAN, "en"))
    }
    private val engine = LookupEngine(MemoryTermSource(listOf(dict)))

    /** Looks up the character after the | in [text], and returns the result. */
    private fun tap(text: String): LookupResult {
        val at = text.indexOf('|')
        return engine.lookup(text.removeRange(at, at + 1), Language.KOREAN, at = at)
    }

    private fun words(text: String) = tap(text).groups.map { it.expression }

    @Test
    fun anyCharacterFindsItsWord() {
        for (text in listOf("저는 |학교에서 먹었다.", "저는 학|교에서 먹었다.", "저는 학교에|서 먹었다.")) {
            val r = tap(text)
            assertEquals(text, "학교", r.groups[0].expression)
            assertEquals(listOf("에서 at, from"), r.groups[0].reasons)
            // The whole word is marked, from where it starts.
            assertEquals(3, r.matchStart)
            assertEquals(4, r.matchLength)
        }
        assertEquals("먹다", words("저는 학교에서 먹었|다.")[0])
        assertEquals(emptyList<String>(), words("저는| 학교"))
        assertEquals(emptyList<String>(), words("학교|."))
    }

    @Test
    fun likelierWordsComeFirst() {
        assertEquals("나", words("|나는")[0])
        assertTrue(words("|나는").containsAll(listOf("나다", "날다")))
        // The noun 먹 (an ink stick) takes no verb endings.
        assertEquals(listOf("먹다"), words("|먹었어요"))
    }

    @Test
    fun headwordsByThemselvesComeFirst() {
        // In a sentence it's the common verb that is likelier, but not if it is all there is.
        assertEquals(listOf("가다", "간"), words("집에 |간 사람").take(2))
        assertEquals(listOf("간", "가다"), words("|간").take(2))
    }

    @Test
    fun wordsWithTheSameHangulStayApart() {
        val groups = tap("|사과를").groups
        assertEquals(listOf("사과" to "沙果", "사과" to "謝過"), groups.map { it.expression to it.alt })
    }

    @Test
    fun wordsWithinTheWordFollow() {
        assertEquals(listOf("대학생", "학생"), words("대학|생이"))
        assertEquals(setOf("대학생", "대학", "학생"), words("대|학생이").toSet())
        assertEquals("대학생", words("대|학생이")[0])
    }

    @Test
    fun wordsTogetherMakeAnExpression() {
        val r = tap("|고속 도로에서")
        assertEquals("고속 도로", r.groups[0].expression)
        assertEquals(7, r.matchLength)
        assertTrue("고속" in r.groups.map { it.expression })

        val can = tap("이제 |할 수 있어요")
        assertEquals("하다", can.groups[0].expression)
        assertEquals(listOf("can", "polite"), can.groups[0].reasons)
        assertEquals(3, can.matchStart)
        assertEquals(7, can.matchLength)
    }

    @Test
    fun splitsWordsThatAreNotInTheDictionary() {
        val first = tap("환|경오염이")
        assertEquals("환경", first.groups[0].expression)
        assertEquals(0 to 2, first.matchStart to first.matchLength)
        val second = tap("환경오|염이")
        assertEquals("오염", second.groups[0].expression)
        assertEquals(2 to 3, second.matchStart to second.matchLength)
        assertEquals("집", words("비빔밥|집에서")[0])
        assertEquals("용", words("어린이|용")[0])
    }

    @Test
    fun lineBreaksAreJoinedOnlyIfThatMakesAWord() {
        val joined = tap("학\n|교에서 먹었다")
        assertEquals("학교", joined.groups[0].expression)
        assertEquals(0 to 5, joined.matchStart to joined.matchLength)
        assertEquals("학교", words("|학\n교에서")[0])
        // 나는 | 학교에: two words, not one.
        val apart = tap("나는\n|학교에")
        assertEquals("학교", apart.groups[0].expression)
        assertEquals(3, apart.matchStart)
        assertEquals("나", words("|나는\n학교에")[0])
        assertEquals(listOf("progressive", "polite"), tap("|먹고\n있어요").groups[0].reasons)
    }

    @Test
    fun latinWordsAreNotCutIntoLetters() {
        for (text in listOf("|to listen", "listen |to", "lis|ten", "1|34", "|CDs")) {
            assertTrue(text, words(text).none { it == "t" || it == "3" || it == "CD" })
        }
        assertEquals("t", words("|t")[0])
        assertEquals("CD", words("|CD를 샀다")[0])
        assertEquals("CD", words("C|D를 샀다")[0])
        // A number and what it counts are two words even without a space.
        assertEquals("명", words("3|명")[0])
        assertEquals("3", words("|3명")[0])
        assertEquals("t", words("3|t")[0])
    }

    @Test
    fun followsRedirects() {
        val r = tap("|가라오께에서")
        assertEquals("가라오케", r.groups[0].expression)
        assertTrue("variant" in r.groups[0].reasons)
    }

    @Test
    fun otherLanguagesReadFromTheCharacterOn() {
        val ja = MemoryDictionary("ja").apply {
            term("学校", "がっこう", null, "", "", 1, "[\"school\"]", 1, "")
            finish(DictionaryMetadata("ja", "1", 3, Language.JAPANESE, "en"))
        }
        val r = LookupEngine(MemoryTermSource(listOf(dict, ja))).lookup("私の学校", Language.JAPANESE, at = 2)
        assertEquals("学校", r.groups[0].expression)
        assertEquals(0, r.matchStart)
        assertEquals(2, r.matchLength)
        // Korean dictionaries aren't searched for Japanese text.
        assertTrue(LookupEngine(MemoryTermSource(listOf(dict))).lookup("学校", Language.JAPANESE).groups.isEmpty())
    }
}
