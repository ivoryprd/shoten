package io.github.ivoryprd.shoten.lookup

import io.github.ivoryprd.shoten.dict.importer.DictionaryMetadata
import io.github.ivoryprd.shoten.testing.MemoryDictionary
import io.github.ivoryprd.shoten.testing.MemoryTermSource
import io.github.ivoryprd.shoten.util.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class HanjaTest {
    private fun fit(word: String, hanja: String): String? =
        Hanja.distribute(word, hanja)?.joinToString(" ") { it.text + (it.ruby?.let { r -> "($r)" } ?: "") }

    @Test
    fun putsHanjaOverTheirSyllables() {
        assertEquals("학(學) 교(校)", fit("학교", "學校"))
        assertEquals("공(工) 부(夫) 하다", fit("공부하다", "工夫하다"))
        assertEquals("공(空) 항(港) 버스", fit("공항버스", "空港bus"))
        assertEquals("곤 색(色)", fit("곤색", "kon[紺]色"))
        assertEquals("고(高) 층(層)  아파트", fit("고층 아파트", "高層←apartment"))
        // Several spellings: the first, with the rest of the word from the last.
        assertEquals("사(沙) 과(果)", fit("사과", "沙果/砂果"))
        assertEquals("연(連) 계(繫) 되다", fit("연계되다", "連繫/聯繫되다"))
        // Wiktionary's ways to write them.
        assertEquals("인(認) 정(定) 되다", fit("인정되다", "認定"))
        assertEquals("제(第) 5 공(共) 화(和) 국(國)", fit("제5공화국", "第五共和國"))
        // Compatibility characters become the ones they stand for.
        assertEquals("금(金)", fit("금", "\uF90A"))
    }

    @Test
    fun givesUpWhereTheyDoNotFit() {
        assertNull(fit("학교", "學校舍"))
        assertNull(fit("전방위", "方位"))
        assertNull(fit("사무라이", "samurai[侍]"))
        assertNull(fit("컴퓨터", "computer"))
    }

    @Test
    fun findsHanjaInDictionaryEntries() {
        fun glossary(json: String) = Json.parse(json) as List<*>
        val krdict = glossary("""[{"type":"structured-content","content":{"tag":"div","data":{"class":"entry"},"content":[{"tag":"div","data":{"class":"head"},"content":[{"tag":"span","data":{"class":"hw"},"content":"사과"},{"tag":"span","data":{"class":"origin"},"content":"沙果/砂果"}]},"apple"]}}]""")
        assertEquals("沙果/砂果", Hanja.find("사과", "", krdict))
        val wiktionary = glossary("""[{"type":"structured-content","content":[{"tag":"div","data":{"content":"Grammar-content"},"content":"학생 • (haksaeng) (counter 명(名), hanja 學生)"}]}]""")
        assertEquals("學生", Hanja.find("학생", "", wiktionary))
        // Loanwords have an origin too, but no hanja.
        assertNull(Hanja.find("컴퓨터", "", glossary("""[{"type":"structured-content","content":{"tag":"span","data":{"class":"origin"},"content":"computer"}}]""")))
        assertNull(Hanja.find("도쿄", "", glossary("""[{"type":"structured-content","content":{"tag":"span","data":{"class":"origin"},"content":"Tôkyô[東京]"}}]""")))
        assertNull(Hanja.find("나무", "", listOf("tree")))
        // Where Japanese dictionaries have the reading.
        assertEquals("學校", Hanja.find("학교", "學校", listOf("school")))
        // Not for words of other languages, or written in hanja.
        assertNull(Hanja.find("学校", "がっこう", krdict))
        assertNull(Hanja.find("學校", "학교", krdict))
    }

    private val table = HanjaTable {
        """
        # A comment
        學	배울 학	learning, knowledge; school	16	B
        校	학교 교	school; military field officer	10	B
        丐	빌 개	beggar	4
        """.trimIndent().byteInputStream()
    }

    @Test
    fun readsTheTable() {
        assertEquals(HanjaEntry("學", "배울 학", "learning, knowledge; school", 16, true), table["學"])
        assertEquals(false, table["丐"]?.basic)
        assertNull(table["猫"])
        assertNull(table["#"])
    }

    @Test
    fun theAppsTableIsComplete() {
        val file = listOf("src/main/assets/hanja.txt", "app/src/main/assets/hanja.txt").map(::File).first { it.exists() }
        val all = HanjaTable { file.inputStream() }
        for (c in listOf("學", "校", "國", "語", "漢", "字")) assertNotNull(c, all[c])
        assertEquals("배울 학", all["學"]?.names)
        assertEquals("즐거울 락(낙)", all["樂"]?.names?.substringBefore(","))
        assertTrue(all["樂"]!!.names.contains("풍류 악"))
        val lines = file.readLines().filter { !it.startsWith("#") }
        // All that are taught in schools but one, a variant that Unihan has no reading for.
        assertEquals(1799, lines.count { it.endsWith("\tB") })
        // Both sources ask for their notice to go with the data.
        val notice = file.readLines().takeWhile { it.startsWith("#") }.joinToString("\n")
        assertTrue(notice.contains("Copyright (c) 2005,2006 Choe Hwanjin") && notice.contains("UNICODE LICENSE V3"))
    }

    @Test
    fun hanjaOfTheWordFoundAreShown() {
        val dict = MemoryDictionary("krdict").apply {
            term("학교", "학교", "學校", "", "n", 399, "[\"school\"]", 1, "")
            term("學校", "학교", null, "", "n", 399, "[\"school\"]", 1, "")
            term("나무", "나무", null, "", "n", 399, "[\"tree\"]", 2, "")
            finish(DictionaryMetadata("KRDICT", "1", 3, Language.KOREAN, "en"))
        }
        val kanjidic = MemoryDictionary("KANJIDIC").apply {
            kanji("校", "コウ", "", "", "[\"school\"]", "{}")
            finish(DictionaryMetadata("KANJIDIC", "1", 3, Language.JAPANESE, "en"))
        }
        val hanjaDictionary = MemoryDictionary("Hanja").apply {
            kanji("校", "교", "학교", "", "[\"school\"]", "{}")
            finish(DictionaryMetadata("Hanja", "1", 3, Language.KOREAN, "en"))
        }
        val engine = LookupEngine(MemoryTermSource(listOf(dict, kanjidic, hanjaDictionary)), table)
        val r = engine.lookup("학교에서", Language.KOREAN, at = 3)
        assertEquals("학교", r.groups[0].expression)
        assertEquals(listOf("學", "校"), r.hanja.map { it.character })
        // From Korean dictionaries only.
        assertEquals(listOf("Hanja"), r.kanji.map { it.dictionary.id })
        // Also of a word written in hanja, or a hanja that isn't part of a known word.
        assertEquals(listOf("學", "校"), engine.lookup("學校에서", Language.KOREAN).hanja.map { it.character })
        assertEquals(listOf("丐"), engine.lookup("丐", Language.KOREAN).hanja.map { it.character })
        assertTrue(engine.lookup("나무가", Language.KOREAN).hanja.isEmpty())

        assertEquals(listOf("學"), engine.lookupKanji("學", Language.KOREAN).hanja.map { it.character })
        assertTrue(engine.lookupKanji("猫", Language.KOREAN).isEmpty)
        // Japanese lookups don't show the entries of hanja dictionaries.
        assertEquals(listOf("KANJIDIC"), engine.lookupKanji("校", Language.JAPANESE).kanji.map { it.dictionary.id })
    }
}
