package io.github.ivoryprd.shoten.render

import android.app.Application
import android.graphics.Typeface
import android.text.Spanned
import android.text.style.StyleSpan
import android.view.View
import io.github.ivoryprd.shoten.Prefs
import io.github.ivoryprd.shoten.dict.importer.DictionaryMetadata
import io.github.ivoryprd.shoten.lookup.HanjaTable
import io.github.ivoryprd.shoten.lookup.Language
import io.github.ivoryprd.shoten.lookup.LookupEngine
import io.github.ivoryprd.shoten.lookup.TermGroup
import io.github.ivoryprd.shoten.testing.MemoryDictionary
import io.github.ivoryprd.shoten.testing.MemoryMeanings
import io.github.ivoryprd.shoten.testing.MemoryTermSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ResultPresenterTest {
    private val opened = ArrayList<String>()
    private val links = object : LinkHandler {
        override fun onLookup(query: String) = Unit
        override fun onOpenUrl(url: String) = Unit
        override fun onShowNote(text: String) = Unit
        override fun onLookupKanji(character: String) {
            opened += character
        }
        override fun onOpenWord(word: TermGroup) {
            opened += word.expression
        }
    }
    private val theme = RenderTheme(2f, 30f, 0xFF000000.toInt(), 0xFF666666.toInt(), 0xFF3F51B5.toInt(), 0xFF1A62D6.toInt(), 0xFFDDDDDD.toInt(), 0xFF222222.toInt(), false)
    private val presenter = ResultPresenter(theme, Prefs(RuntimeEnvironment.getApplication()), links)

    private val words = MemoryDictionary("words").apply {
        term("強い", "つよい", null, "", "adj-i", 0, "[\"strong\"]", null, "")
        finish(DictionaryMetadata("words", "1", 3, Language.JAPANESE, "en"))
    }

    /** As in KANJIDIC: dozens of stats, most of them indices of other dictionaries. */
    private val kanjidic = MemoryDictionary("KANJIDIC").apply {
        tag("jouyou", "frequent", -5, "included in list of regular-use characters", 0)
        tag("strokes", "misc", 0, "Stroke count", 0)
        tag("grade", "misc", 0, "Grade level", 0)
        tag("jlpt", "misc", 0, "JLPT level", 0)
        tag("freq", "misc", 0, "Frequency", 0)
        tag("skip", "class", 0, "SKIP code", 0)
        tag("ucs", "code", 0, "Unicode", 0)
        tag("heisig", "index", 0, "Remembering the Kanji", 0)
        kanji(
            "強", "キョウ ゴウ", "つよ.い し.いる -づよ", "jouyou", "[\"strong\"]",
            """{"strokes":"11","grade":"2","jlpt":"3","freq":"112","skip":"1-3-8","ucs":"5f37","heisig":"1235"}""",
        )
        finish(DictionaryMetadata("KANJIDIC", "1", 3, Language.JAPANESE, "en"))
    }

    private fun present(vararg dictionaries: MemoryDictionary, text: String = "強い") =
        presenter.present(LookupEngine(MemoryTermSource(dictionaries.toList())).lookup(text, Language.JAPANESE))

    @Test
    fun kanjiEntryShowsReadingsMeaningsAndKeyFacts() {
        val raw = present(words, kanjidic).kanji.single().body.toString()
        // Readings and facts don't wrap inside.
        assertTrue(raw.contains("つ\u2060よ\u2060い"))
        assertTrue(raw.contains("11\u00A0strokes"))
        val body = raw.replace("\u2060", "").replace('\u00A0', ' ')
        assertEquals(
            """
            strong
            On  キョウ、ゴウ
            Kun  つよい、しいる、-づよ
            11 strokes  ·  Grade 2  ·  JLPT 3 (old)  ·  Frequency #112
            """.trimIndent(),
            body,
        )
        assertFalse(body.contains("1235"))
        assertFalse(body.contains("1-3-8"))
    }

    @Test
    fun okuriganaIsMuted() {
        val body = present(words, kanjidic).kanji.single().body as Spanned
        // つ, よ (as is), い (muted), with word joiners between.
        val start = body.indexOf("つ\u2060よ\u2060い")
        fun muted(i: Int) = body.getSpans(i, i + 1, android.text.style.ForegroundColorSpan::class.java).isNotEmpty()
        assertFalse(muted(start))
        assertFalse(muted(start + 2))
        assertTrue(muted(start + 4))
    }

    @Test
    fun hanjaAreShownOverKoreanWords() {
        val korean = MemoryDictionary("korean").apply {
            term("공부하다", "공부하다", "工夫하다", "", "v", 399, "[\"study\"]", 1, "")
            term("學校", "학교", null, "", "n", 399, "[\"school\"]", 2, "")
            term("남한", "남한", "南韓國", "", "n", 399, "[\"South Korea\"]", 3, "")
            finish(DictionaryMetadata("korean", "1", 3, Language.KOREAN, "en"))
        }
        val table = HanjaTable { "工\t장인 공\tlabor, work\t3\tB\n樂\t즐거울 락(낙), 즐길 락(낙) · 풍류 악\thappy\t15".byteInputStream() }
        val engine = LookupEngine(MemoryTermSource(listOf(korean)), table)
        val rendered = presenter.present(engine.lookup("공부했어요", Language.KOREAN))
        val header = rendered.groups.first().header as Spanned
        assertEquals("공부하다", header.toString())
        // Its first two syllables have a hanja above them, and open it.
        fun <T> texts(type: Class<T>) = header.getSpans(0, header.length, type).map { header.subSequence(header.getSpanStart(it), header.getSpanEnd(it)).toString() }
        assertEquals(listOf("공", "부"), texts(RubySpan::class.java))
        assertEquals(listOf("공", "부"), texts(ActionSpan::class.java))
        header.getSpans(0, 1, ActionSpan::class.java).single().onClick(View(RuntimeEnvironment.getApplication()))
        assertEquals(listOf("工"), opened)
        assertEquals("labor, work\n장인 공\n3 strokes  ·  Taught in schools", rendered.kanji.single().body.toString().replace("\u2060", "").replace('\u00A0', ' '))
        assertEquals("past › polite", rendered.groups.first().reasons.toString())

        // A word in hanja has its reading above it, and hanja that don't fit go beside the word.
        assertEquals("學校", presenter.present(engine.lookup("學校", Language.KOREAN)).groups.first().header.toString())
        assertEquals("남한  南韓國", presenter.present(engine.lookup("남한", Language.KOREAN)).groups.first().header.toString())
        val names = presenter.present(engine.lookupKanji("樂", Language.KOREAN)).kanji.single().body.toString()
        assertTrue(names.replace("\u2060", "").replace('\u00A0', ' ').contains("즐거울 락(낙), 즐길 락(낙) · 풍류 악"))
    }

    @Test
    fun headwordKanjiOpenTheirEntries() {
        val header = present(words, kanjidic).groups.single().header as Spanned
        val spans = header.getSpans(0, header.length, ActionSpan::class.java)
        assertEquals(1, spans.size)
        assertEquals("強", header.subSequence(header.getSpanStart(spans[0]), header.getSpanEnd(spans[0])).toString())
        spans[0].onClick(View(RuntimeEnvironment.getApplication()))
        assertEquals(listOf("強"), opened)

        // Without a kanji dictionary they are plain text.
        val plain = present(words).groups.single().header as Spanned
        assertTrue(plain.getSpans(0, plain.length, ActionSpan::class.java).isEmpty())
    }

    /** What the entries of [dictionary] that mean [text] look like in the list of them. */
    private fun gists(text: String, dictionary: MemoryDictionary) = presenter.present(
        LookupEngine(MemoryTermSource(listOf(dictionary)), null, MemoryMeanings.source(MemoryMeanings(dictionary))).lookupMeaning(text, dictionary.language),
    ).groups

    private fun RenderedGroup.gist() = (entries.single().blocks.single() as GlossBlock.Text).text as Spanned

    private fun bold(text: Spanned) = text.getSpans(0, text.length, StyleSpan::class.java).filter { it.style == Typeface.BOLD }
        .map { text.substring(text.getSpanStart(it), text.getSpanEnd(it)) }

    @Test
    fun wordsFoundByMeaningAreShownInBrief() {
        val cedict = MemoryDictionary("CC-CEDICT").apply {
            term("水", "shui3", null, "", "", 0, """["water; river", "to swim (used mostly in 會水|会水[hui4 shui3])", "beverage", "(slang) poor", "surname Shui"]""", null, "")
            term("浇", "jiao1", "澆", "", "", 0, """["to pour liquid", "to irrigate (using a waterwheel)", "to water"]""", null, "")
            finish(DictionaryMetadata("CC-CEDICT", "1", 1, Language.CHINESE, "en", readingFormat = "pinyin-numbered"))
        }
        val (water, pour) = gists("water", cedict)
        // The pinyin is beside the word, and that in the meanings is readable too.
        assertEquals("水  shuǐ", water.header.toString())
        assertEquals("1\u00A0water; river   2\u00A0to swim (used mostly in 會水|会水[huì shuǐ])   3\u00A0beverage   4\u00A0(slang) poor", water.gist().toString())
        assertEquals(listOf("water"), bold(water.gist()))
        // The first meaning and the one that was searched for.
        assertEquals("浇  澆  jiāo", pour.header.toString())
        assertEquals("1\u00A0to pour liquid   3\u00A0to water", pour.gist().toString())
        assertEquals(listOf("water"), bold(pour.gist()))
        pour.open!!.invoke()
        assertEquals(listOf("浇"), opened)
    }

    @Test
    fun onlyTheStartOfALongFirstMeaningIsShown() {
        val dictionary = MemoryDictionary("words").apply {
            term("掛ける", "かける", null, "", "v1", 0, """["to hang up (e.g. a coat, a picture on the wall); to let hang; to suspend (from)", "to phone"]""", null, "")
            finish(DictionaryMetadata("words", "1", 3, Language.JAPANESE, "en"))
        }
        val group = gists("phone", dictionary).single()
        assertEquals("1\u00A0to hang up (e.g. a coat, a picture on…   2\u00A0to phone", group.gist().toString())
        assertEquals(Locale.JAPANESE, group.locale)
        // One meaning needs no number.
        assertEquals("strong", gists("strong", words).single().gist().toString())
    }
}
