package io.github.ivoryprd.shoten.reverse

import io.github.ivoryprd.shoten.lookup.Language
import io.github.ivoryprd.shoten.lookup.LookupEngine
import io.github.ivoryprd.shoten.testing.MemoryDictionary
import io.github.ivoryprd.shoten.testing.MemoryMeanings
import io.github.ivoryprd.shoten.testing.MemoryTermSource
import io.github.ivoryprd.shoten.util.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReverseLookupTest {
    private fun dictionary(language: Language, id: String = "test", block: MemoryDictionary.() -> Unit) =
        MemoryDictionary(id).also {
            it.language = language
            it.block()
        }

    private fun MemoryDictionary.add(expression: String, reading: String, vararg glosses: String, sequence: Long? = null, tags: String = "") =
        term(expression, reading, null, tags, "", 0, Json.write(glosses.toList()), sequence, "")

    private fun engine(vararg dictionaries: MemoryDictionary) =
        LookupEngine(MemoryTermSource(dictionaries.toList()), null, MemoryMeanings.source(*dictionaries.map { MemoryMeanings(it) }.toTypedArray()))

    private fun LookupEngine.find(text: String, language: Language = Language.JAPANESE) = lookupMeaning(text, language).groups.map { it.expression }

    @Test
    fun findsWordsByWhatTheyMean() {
        val engine = engine(
            dictionary(Language.JAPANESE) {
                add("水", "みず", "water (esp. cool or cold)", tags = "★")
                add("水道", "すいどう", "water supply; running water")
                add("水時計", "みずどけい", "water clock")
                add("犬", "いぬ", "dog (Canis familiaris); hound")
                add("食べる", "たべる", "to eat")
                add("召し上がる", "めしあがる", "to eat; to drink")
                add("食事", "しょくじ", "meal; dinner")
                add("駅", "えき", "railway station; train station")
            },
        )
        // Not the water clock, which is a rare word and only has to do with water.
        assertEquals(listOf("水", "水道"), engine.find("water"))
        assertEquals("水時計", engine.find("water clock").first())
        assertEquals(listOf("食べる", "召し上がる"), engine.find("eat"))
        assertEquals(listOf("食べる", "召し上がる"), engine.find("to eat"))
        // Other forms of the words will do.
        assertEquals("食べる", engine.find("ate").first())
        assertEquals("犬", engine.find("Dogs").first())
        assertEquals("駅", engine.find("train station").first())
        // A word that isn't finished yet.
        assertEquals("駅", engine.find("train stat").first())
        assertTrue(engine.find("bicycle").isEmpty())
        assertTrue(engine.find("water", Language.CHINESE).isEmpty())
        assertTrue(engine.find(" ").isEmpty())
    }

    @Test
    fun kindsOfAThingAddUp() {
        fun match(query: String, meaning: String) = MeaningQuery(query).match(GlossReader.read(listOf(meaning)).glosses)
        // What kind it is matters less if that can be said in several ways.
        assertTrue(match("station", "railway station; train station") > match("station", "railway station"))
        assertTrue(match("station", "railway station; train station") < match("station", "station"))
        assertEquals(match("station", "station wagon"), match("station", "station wagon; station car"), 0.001f)
        // Going out isn't a kind of going, nor is going off.
        assertEquals(match("go", "to go out"), match("go", "to go out; to go off"), 0.001f)
    }

    @Test
    fun commonWordsComeFirst() {
        // Both mean nothing but "cat".
        val japanese = dictionary(Language.JAPANESE) {
            add("女猫", "めねこ", "cat")
            add("猫", "ねこ", "cat")
        }
        assertEquals(listOf("猫", "女猫"), engine(japanese).find("cat"))
        val korean = dictionary(Language.KOREAN) {
            add("서적", "서적", "book", tags = "★")
            add("책", "책", "book", tags = "★★★")
        }
        assertEquals(listOf("책", "서적"), engine(korean).find("book", Language.KOREAN))
        val chinese = dictionary(Language.CHINESE) {
            add("狗", "gou3", "dog")
            add("犬", "quan3", "dog")
        }
        assertEquals(listOf("狗", "犬"), engine(chinese).find("dog", Language.CHINESE))
    }

    @Test
    fun rareEntriesOfCommonCharactersComeLater() {
        val chinese = dictionary(Language.CHINESE) {
            add("于", "yu2", "to go", "to take", "variant of 於|于[yu2]")
            add("于", "yu2", "(of time or place) in; at; on", "to; toward", "from; out of")
            add("去", "qu4", "to go")
            add("喝", "he1", "to drink", "variant of 嗬[he1]")
            add("喝", "he4", "to shout")
            add("饮", "yin3", "to drink")
        }
        assertEquals(listOf("去", "于"), engine(chinese).find("go", Language.CHINESE))
        // That it is a variant as well says nothing if it is the main entry.
        assertEquals(listOf("喝", "饮"), engine(chinese).find("drink", Language.CHINESE))
        // Characters are counted in all the words that have them, which says little about 洗 by itself.
        val japanese = dictionary(Language.JAPANESE) {
            add("洗", "せん", "washing machine")
            add("洗濯機", "せんたくき", "washing machine", tags = "★")
        }
        assertEquals(listOf("洗濯機", "洗"), engine(japanese).find("washing machine"))
    }

    @Test
    fun entriesWithSeveralSpellingsAreFoundOnce() {
        val engine = engine(
            dictionary(Language.JAPANESE) {
                add("分かる", "わかる", "to understand", sequence = 7)
                add("解る", "わかる", "to understand", sequence = 7)
                add("理解", "りかい", "understanding", sequence = 8)
            },
        )
        assertEquals(listOf("分かる", "理解"), engine.find("understand"))
    }

    @Test
    fun wordsWrittenLikeTheTextComeFirst() {
        val engine = engine(
            dictionary(Language.JAPANESE) {
                add("コンパクトディスク", "コンパクトディスク", "compact disc; CD")
                add("ＣＤ", "シーディー", "compact disc")
            },
        )
        assertEquals(listOf("ＣＤ", "コンパクトディスク"), engine.find("CD"))
        val result = engine.lookupMeaning("a CD player", Language.JAPANESE, 2, 4)
        assertEquals(2, result.matchStart)
        assertEquals(2, result.matchLength)
        assertEquals("CD", result.meaning?.text)
    }

    @Test
    fun everyDictionaryIsSearched() {
        val engine = engine(
            dictionary(Language.JAPANESE, "a") { add("猫", "ねこ", "cat") },
            dictionary(Language.JAPANESE, "b") {
                add("猫", "ねこ", "cat; feline")
                add("雄猫", "おねこ", "tomcat; male cat")
            },
        )
        val groups = engine.lookupMeaning("cat", Language.JAPANESE).groups
        assertEquals(listOf("猫", "雄猫"), groups.map { it.expression })
        assertEquals(listOf("a", "b"), groups[0].entries.map { it.row.dictionary.id })
    }

    private fun matches(query: String, text: String) = MeaningQuery(query).matchesIn(text).map { text.substring(it) }

    @Test
    fun findsTheWordsInTheTextOfAGloss() {
        assertEquals(listOf("Water", "waters"), matches("water", "Water; the waters of a river (watering)").take(2))
        assertEquals(listOf("ice cream"), matches("ice cream", "vanilla ice cream"))
        assertEquals(listOf("e-mail"), matches("email", "an e-mail address"))
        assertEquals(listOf("web site"), matches("website", "a web site"))
        assertEquals(listOf("café"), matches("cafe", "a café’s owner").map { it.removeSuffix("’s") })
        assertTrue(matches("water", "fire").isEmpty())
        // Not the small words, unless there are no others.
        assertEquals(listOf("listen"), matches("listen to", "to listen to"))
        assertEquals(listOf("to"), matches("to", "up to"))
    }

    @Test
    fun tellsTheGlossThatMatchesBest() {
        val glosses = GlossReader.read(listOf("bank (of a river); shore", "bank (for money)", "bench")).glosses
        assertEquals(0, MeaningQuery("bank").best(glosses)?.first?.sense)
        assertEquals(1, MeaningQuery("money bank").best(glosses)?.first?.sense)
        assertEquals(2, MeaningQuery("bench").best(glosses)?.first?.sense)
        assertNull(MeaningQuery("tree").best(glosses))
        assertEquals(0f, MeaningQuery("tree").match(glosses))
        assertTrue(MeaningQuery("").isEmpty)
        assertFalse(MeaningQuery("the").isEmpty)
    }

    @Test
    fun postingListsKeepEntriesAndTheirQuality() {
        val entries = listOf(1 to 255, 2 to 1, 130 to 77, 20_000 to 200, 5_000_000 to 128)
        val list = PostingList().apply { for ((entry, quality) in entries) add(entry, quality) }
        assertEquals(entries.size, list.count)
        val read = ArrayList<Pair<Int, Int>>()
        PostingList.forEach(list.toByteArray()) { entry, quality -> read.add(entry to quality) }
        assertEquals(entries, read)
    }
}
