package io.github.ivoryprd.shoten.reverse

import io.github.ivoryprd.shoten.util.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GlossReaderTest {
    private fun read(json: String, tags: String = "", withText: Boolean = true): Meanings {
        @Suppress("UNCHECKED_CAST")
        return GlossReader.read(Json.parse(json) as List<Any?>, tags, withText)
    }

    private fun words(m: Meanings) = m.glosses.map { it.words.joinToString(" ") }

    @Test
    fun plainGlosses() {
        // As CC-CEDICT has them.
        val water = read("""["water; river; liquid", "(of clothes) classifier for number of washes", "CL:條|条[tiao2]", "variant of 睡[shui4]", "surname Shui"]""")
        assertEquals(listOf("water", "river", "liquid", "classifier for number of washes", "surname shui"), words(water))
        assertEquals(listOf(0, 0, 0, 1, 2), water.glosses.map { it.sense })
        assertEquals(listOf("water; river; liquid", "(of clothes) classifier for number of washes", "surname Shui"), water.senses)
        // The first ones say more about the word.
        assertEquals(water.glosses.map { it.weight }, water.glosses.map { it.weight }.sortedDescending())
        assertTrue(water.isVariant)
        assertFalse(read("""["variant (of a design)"]""").isVariant)
        assertEquals(listOf("of", "clothes", "classifier", "for", "number", "of", "washes"), water.glosses[3].withRemarks)

        assertEquals(listOf("eat", "have a meal"), words(read("""["to eat; to have a meal"]""")))
        assertTrue(read("""["to eat"]""").glosses.single().isVerb)
        assertFalse(read("""["a dog"]""").glosses.single().isVerb)
        assertEquals(listOf("dog", "hound"), words(read("""["dog, hound"]""")))
        // What follows here is about the same thing.
        assertEquals(listOf("tokyo"), words(read("""["Tokyo, the capital city of Japan"]""")))
        // Nor is this a word for water, or one for "passive".
        val elements = read("""["the four elements: earth, water, fire, and wind (Buddhism); the elements"]""")
        assertEquals(listOf("four elements", "elements"), words(elements))
        assertEquals("four elements earth water fire and wind buddhism", elements.glosses[0].withRemarks?.joinToString(" "))
        assertEquals(listOf("active"), words(read("""["active", "opposite: passive 被動|被动[bei4 dong4]"]""")))
        assertEquals(listOf("butcher", "slaughterer"), words(read("""["butcher: A person who kills animals; one who sells meat.\nslaughterer"]""")))
        assertEquals(listOf("goodbye"), read("""["good-bye"]""").glosses.single().compounds)
        assertEquals(listOf("email"), words(read("""["e-mail"]""")))
        assertTrue(read("[]").glosses.isEmpty())
        assertTrue(read("""["食べる", ""]""").glosses.isEmpty())
    }

    @Test
    fun structuredGlosses() {
        // As Jitendex has them: glosses are marked, and so is what surrounds them.
        val json = """[{"type":"structured-content","content":[
            {"tag":"div","data":{"content":"sense-group"},"content":[
                {"tag":"span","data":{"content":"part-of-speech-info","code":"v1"},"content":"1-dan"},
                {"tag":"span","data":{"content":"misc-info","code":"uk"},"content":"kana"},
                {"tag":"div","data":{"content":"sense"},"content":[
                    {"tag":"ul","data":{"content":"glossary"},"content":[{"tag":"li","content":"to eat"},{"tag":"li","content":"to dine"}]},
                    {"tag":"div","data":{"content":"extra-info"},"content":[
                        {"tag":"div","data":{"content":"sense-note"},"content":"a note"},
                        {"tag":"div","data":{"content":"example-sentence"},"content":"an example"}]}]}]},
            {"tag":"div","data":{"content":"sense-group"},"content":[
                {"tag":"span","data":{"content":"misc-info","code":"arch"},"content":"archaic"},
                {"tag":"div","data":{"content":"sense"},"content":{"tag":"ul","data":{"content":"glossary"},"content":{"tag":"li","content":"to live on"}}}]},
            {"tag":"div","data":{"content":"forms"},"content":"other forms"}]}]"""
        val meanings = read(json)
        assertEquals(listOf("eat", "dine", "live on"), words(meanings))
        assertEquals(listOf("to eat; to dine", "to live on"), meanings.senses)
        assertTrue(meanings.usuallyKana)
        // Archaic meanings count for less.
        assertTrue(meanings.glosses[2].weight < 0.6f)
        assertTrue(read(json, withText = false).senses.isEmpty())
    }

    @Test
    fun particlesCountForLess() {
        fun weight(vararg codes: String) = read(
            """[{"type":"structured-content","content":{"tag":"div","data":{"content":"sense-group"},"content":[
                ${codes.joinToString("") { """{"tag":"span","data":{"content":"part-of-speech-info","code":"$it"},"content":"$it"},""" }}
                {"tag":"div","data":{"content":"sense"},"content":{"tag":"ul","data":{"content":"glossary"},"content":{"tag":"li","content":"right?"}}}]}}]""",
        ).glosses.single().weight
        assertEquals(1f, weight("n"))
        assertTrue(weight("prt") < 1f)
        assertTrue(weight("suf") < weight("prt"))
        // It is a word by itself as well.
        assertEquals(1f, weight("prt", "int"))
        assertEquals(1f, weight("suf", "n"))
    }

    @Test
    fun koreanGlosses() {
        // As KRDICT has them: the English words, a definition and examples.
        val json = """[{"type":"structured-content","content":[
            {"tag":"div","data":{"class":"lemma"},"content":"eat; have"},
            {"tag":"div","data":{"class":"def"},"content":"To put food into one's mouth and swallow it."},
            {"tag":"details","data":{"class":"examples"},"content":[{"tag":"summary","content":"examples"},"to eat rice"]},
            {"tag":"div","data":{"class":"lemma"},"content":"drink"}]}]"""
        assertEquals(listOf("eat", "have", "drink"), words(read(json)))
        // Endings, and words that don't stand alone, are not what one looks for first.
        assertTrue(read(json, "Ending").glosses[0].weight < read(json, "Verb").glosses[0].weight)
    }

    @Test
    fun otherStructuredGlosses() {
        val json = """[{"type":"structured-content","content":{"tag":"ol","content":[
            {"tag":"li","content":["cat",{"tag":"span","data":{"class":"example"},"content":"the cat sat"}]},
            {"tag":"li","content":"tomcat"}]}}, {"type":"text","text":"feline"}, {"type":"image","path":"cat.png"}]"""
        assertEquals(listOf("cat", "tomcat", "feline"), words(read(json)))
    }
}
