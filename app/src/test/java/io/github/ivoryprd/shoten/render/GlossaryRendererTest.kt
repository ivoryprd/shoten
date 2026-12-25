package io.github.ivoryprd.shoten.render

import android.app.Application
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.LeadingMarginSpan
import android.text.style.RelativeSizeSpan
import android.view.View
import io.github.ivoryprd.shoten.testing.MemoryDictionary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class GlossaryRendererTest {
    private val links = object : LinkHandler {
        override fun onLookup(query: String) = Unit
        override fun onOpenUrl(url: String) = Unit
        override fun onShowNote(text: String) = Unit
    }
    private val accent = 0xFF3F51B5.toInt()
    private val theme = RenderTheme(2f, 30f, 0xFF000000.toInt(), 0xFF666666.toInt(), accent, 0xFF1A62D6.toInt(), 0xFFDDDDDD.toInt(), 0xFF222222.toInt(), false)

    private fun render(glossaryJson: String, styles: String? = null): Spanned {
        val dict = MemoryDictionary("test").apply { this.styles = styles }
        dict.term("見る", "みる", null, "", "v1", 0, glossaryJson, null, "")
        val blocks = GlossaryRenderer(theme, links).render(dict.terms.single())
        return (blocks.single() as GlossBlock.Text).text as Spanned
    }

    /** Jitendex's structure: groups of senses, each sense a list of glosses and an example. */
    private val jitendex = """
        [{"type": "structured-content", "content": {"tag": "ul", "data": {"content": "sense-groups"}, "content": [
          {"tag": "li", "data": {"content": "sense-group"}, "content": [
            {"tag": "span", "data": {"class": "tag", "content": "part-of-speech-info"}, "content": "1-dan"},
            {"tag": "ol", "content": [
              {"tag": "li", "style": {"listStyleType": "\"①\""}, "data": {"content": "sense"}, "content": [
                {"tag": "ul", "data": {"content": "glossary"}, "content": [{"tag": "li", "content": "to see"}, {"tag": "li", "content": "to look"}]},
                {"tag": "div", "data": {"class": "extra-box", "content": "example-sentence"}, "content": [
                  {"tag": "div", "data": {"content": "example-sentence-a"}, "content": ["本を", {"tag": "span", "data": {"content": "example-keyword"}, "content": "見る"}]},
                  {"tag": "div", "data": {"content": "example-sentence-b"}, "content": "I read a book."}
                ]}
              ]},
              {"tag": "li", "style": {"listStyleType": "\"②\""}, "data": {"content": "sense"}, "content": [
                {"tag": "ul", "data": {"content": "glossary"}, "content": [{"tag": "li", "content": "to examine"}]}
              ]}
            ]}
          ]},
          {"tag": "li", "data": {"content": "sense-group"}, "content": [
            {"tag": "ol", "content": [
              {"tag": "li", "style": {"listStyleType": "\"③\""}, "data": {"content": "sense"}, "content": "to try"}
            ]}
          ]}
        ]}}]
    """.trimIndent()

    private val jitendexStyles = """
        ul[data-sc-content="sense-groups"] { list-style-type: "＊"; }
        div[data-sc-class="extra-box"] { border-style: none none none solid; margin-top: 0.5rem; margin-bottom: 0.5rem; }
        div[data-sc-content="example-sentence"] { border-color: var(--text-color, #333); }
    """.trimIndent()

    @Test
    fun glossesOfASenseShareALine() {
        val text = render(jitendex, jitendexStyles)
        val lines = text.toString().split('\n')
        assertTrue(lines.toString(), "to see; to look" in lines)
        assertTrue(lines.toString(), "to examine" in lines)
        assertTrue(lines.toString(), "to try" in lines)
    }

    @Test
    fun sensesAreNumberedInOrder() {
        val text = render(jitendex, jitendexStyles)
        val markers = text.getSpans(0, text.length, NumberMarkerSpan::class.java).sortedBy { text.getSpanStart(it) }
        assertEquals(listOf("to see", "to examine", "to try"), markers.map { text.substring(text.getSpanStart(it)).substringBefore(';').substringBefore('\n') })
        // No "＊" markers for groups of senses.
        assertTrue(text.getSpans(0, text.length, MarkerSpan::class.java).isEmpty())
    }

    @Test
    fun outerParagraphSpansComeFirst() {
        val text = render(jitendex, jitendexStyles)
        // The example's bar is inside the sense; the sense's number must be laid out (indent) first.
        val example = text.indexOf("本を")
        val spans = text.getSpans(example, example + 1, android.text.style.LeadingMarginSpan::class.java)
        assertEquals(2, spans.size)
        assertTrue(spans[0] is NumberMarkerSpan)
        assertTrue(spans[1] is BarSpan)
    }

    @Test
    fun sensesAndGroupsAreSpacedApart() {
        val text = render(jitendex, jitendexStyles)
        fun spaceBefore(s: String): Int {
            val at = text.indexOf(s)
            return text.getSpans(at - 1, at, SpaceBelowSpan::class.java).filter { text.getSpanEnd(it) == at }.maxOfOrNull { it.space } ?: 0
        }
        // The example box's margins are 0.5rem (15 px); like in CSS, adjacent margins collapse.
        assertEquals(15, spaceBefore("本を"))
        assertEquals(maxOf(15, (6 * theme.density).toInt()), spaceBefore("to examine"))
        assertEquals((12 * theme.density).toInt(), spaceBefore("to try"))
    }

    @Test
    fun exampleKeywordUsesTheAccentColor() {
        val text = render(jitendex, jitendexStyles)
        val at = text.indexOf("本を見る") + 2
        val colors = text.getSpans(at, at + 1, ForegroundColorSpan::class.java)
        assertEquals(accent, colors.last().foregroundColor)
    }

    @Test
    fun innerColorsWin() {
        val text = render("""[{"type": "structured-content", "content": {"tag": "span", "style": {"color": "red"}, "content": ["a", {"tag": "span", "style": {"color": "blue"}, "content": "b"}]}}]""")
        val at = text.indexOf('b')
        // Spans are applied in order, so the last one decides the color.
        assertEquals(0xFF0000FF.toInt(), text.getSpans(at, at + 1, ForegroundColorSpan::class.java).last().foregroundColor)
    }

    @Test
    fun plainGlossariesAreNumbered() {
        val text = render("""["to see", "to look"]""")
        assertEquals("to see\nto look", text.toString())
        assertEquals(2, text.getSpans(0, text.length, NumberMarkerSpan::class.java).size)
    }

    @Test
    fun numbersOfMarkers() {
        assertEquals(3, GlossaryRenderer.numberOf("③"))
        assertEquals(21, GlossaryRenderer.numberOf("㉑"))
        assertEquals(12, GlossaryRenderer.numberOf("12."))
        assertNull(GlossaryRenderer.numberOf("•"))
        assertNull(GlossaryRenderer.numberOf("a."))
        assertNull(GlossaryRenderer.numberOf(""))
    }

    /** KRDICT's structure: senses with a definition, related words and examples folded away. */
    private val krdict = """
        [{"type": "structured-content", "content": {"tag": "div", "data": {"class": "entry"}, "lang": "ko", "content": [
          {"tag": "div", "data": {"class": "head"}, "content": [{"tag": "span", "data": {"class": "origin"}, "content": "開閉"}]},
          {"tag": "ol", "data": {"class": "senses"}, "content": [
            {"tag": "li", "content": [
              {"tag": "span", "data": {"class": "lemma"}, "lang": "en", "content": "open"},
              {"tag": "div", "data": {"class": "def"}, "lang": "en", "content": "To be opened."},
              {"tag": "div", "data": {"class": "rel"}, "content": [{"tag": "span", "data": {"class": "rel-type"}, "content": "반대말"}, " 닫히다, 문 닫다02, -ㄴ담"]},
              {"tag": "details", "data": {"class": "examples"}, "lang": "ko", "content": [
                {"tag": "summary", "content": "Examples 3"},
                {"tag": "div", "data": {"class": "ex-phrases"}, "content": "문이 열리다."},
                {"tag": "ul", "data": {"class": "ex-list"}, "content": [{"tag": "li", "content": "문이 열렸다."}, {"tag": "li", "content": "가게가 열렸다."}]}
              ]}
            ]},
            {"tag": "li", "content": [
              {"tag": "span", "data": {"class": "lemma"}, "lang": "en", "content": "begin"},
              {"tag": "details", "open": true, "content": [{"tag": "summary", "content": [{"tag": "div", "content": "More"}]}, "Inside"]},
              {"tag": "div", "data": {"class": "def"}, "content": "After it."}
            ]}
          ]}
        ]}}]
    """.trimIndent()

    private val krdictStyles = """
        [data-sc-class="entry"] { --accent: #2a9d8f; --tint: rgba(128, 128, 128, 0.16); --muted: color-mix(in srgb, currentColor 68%, transparent); }
        [data-sc-class="lemma"] { font-weight: bold; }
        [data-sc-class="origin"], [data-sc-class="rel"] { color: var(--muted); }
        [data-sc-class="rel-type"] { background: var(--tint); }
        [data-sc-class="examples"] { font-size: 0.92em; }
        [data-sc-class="ex-phrases"], [data-sc-class="ex-list"] { border-left: 2px solid var(--accent); }
    """.trimIndent()

    private fun blocks(glossaryJson: String, styles: String?, shown: String? = null): List<GlossBlock> {
        val dict = MemoryDictionary("test").apply { this.styles = styles }
        dict.term("열리다", "", null, "", "v", 0, glossaryJson, null, "")
        return GlossaryRenderer(theme, links).render(dict.terms.single(), shown)
    }

    private fun margin(text: CharSequence, at: Int): Int =
        (text as Spanned).getSpans(at, at + 1, LeadingMarginSpan::class.java).sumOf { it.getLeadingMargin(true) }

    @Test
    fun sectionsAreFoldedAway() {
        val blocks = blocks(krdict, krdictStyles)
        assertEquals(listOf("Text", "Fold", "Text", "Fold", "Text"), blocks.map { it.javaClass.simpleName })
        val first = blocks[0] as GlossBlock.Text
        assertEquals("開閉\nopen\nTo be opened.\n반대말 닫히다, 문 닫다02, -ㄴ담", first.text.toString())
        val examples = blocks[1] as GlossBlock.Fold
        assertEquals("\uFFFCExamples 3", examples.summary.toString())
        assertFalse(examples.isOpen)
        assertEquals(1, (examples.summary as Spanned).getSpans(0, 1, FoldArrowSpan::class.java).size)
        // The next sense is as far below it as below a sense without examples.
        assertTrue(examples.spaceBelow > 0)
        assertEquals(0, first.spaceBelow)

        // What is in it is a list by itself, not on one line as short lists in a sense are, in the
        // style of the section, and indented like the sense, whose number isn't repeated.
        val inside = (examples.content.single() as GlossBlock.Text).text as Spanned
        assertEquals("문이 열리다.\n문이 열렸다.\n가게가 열렸다.", inside.toString())
        val sense = margin(first.text, first.text.indexOf("open"))
        assertTrue(sense > 0)
        assertEquals(sense, margin(examples.summary, 0))
        assertTrue(margin(inside, 0) > sense)
        assertEquals(1, (first.text as Spanned).getSpans(0, first.text.length, NumberMarkerSpan::class.java).size)
        for (text in listOf(examples.summary as Spanned, inside)) assertEquals(0, text.getSpans(0, text.length, NumberMarkerSpan::class.java).size)
        assertEquals(0.92f, inside.getSpans(0, inside.length, RelativeSizeSpan::class.java).single().sizeChange, 0.001f)
        assertEquals(2, inside.getSpans(0, inside.length, MarkerSpan::class.java).size)

        // The second sense has its number, and goes on after a section that is open from the start.
        val second = blocks[2] as GlossBlock.Text
        assertEquals("begin", second.text.toString())
        assertEquals(1, (second.text as Spanned).getSpans(0, second.text.length, NumberMarkerSpan::class.java).size)
        val more = blocks[3] as GlossBlock.Fold
        assertTrue(more.isOpen)
        assertEquals("\uFFFCMore", more.summary.toString())
        assertEquals("Inside", (more.content.single() as GlossBlock.Text).text.toString())
        val after = blocks[4] as GlossBlock.Text
        assertEquals("After it.", after.text.toString())
        assertEquals(sense, margin(after.text, 0))
        assertEquals(0, (after.text as Spanned).getSpans(0, after.text.length, NumberMarkerSpan::class.java).size)
    }

    @Test
    fun hanjaOverTheHeadwordAreNotRepeated() {
        assertEquals("open", (blocks(krdict, krdictStyles, "開閉")[0] as GlossBlock.Text).text.lines().first())
        // Others are.
        assertEquals("開閉", (blocks(krdict, krdictStyles, "開門")[0] as GlossBlock.Text).text.lines().first())
    }

    @Test
    fun relatedKoreanWordsOpenTheirEntries() {
        val looked = ArrayList<String>()
        val dict = MemoryDictionary("test").apply { styles = krdictStyles }
        dict.term("열리다", "", null, "", "v", 0, krdict, null, "")
        val renderer = GlossaryRenderer(theme, object : LinkHandler by links {
            override fun onLookup(query: String) {
                looked += query
            }
        })
        val text = (renderer.render(dict.terms.single())[0] as GlossBlock.Text).text as Spanned
        val view = View(RuntimeEnvironment.getApplication())
        val spans = text.getSpans(0, text.length, ActionSpan::class.java).sortedBy { text.getSpanStart(it) }
        spans.forEach { it.onClick(view) }
        // By word (without the number of the homonym or the hyphen), and not the label before them.
        assertEquals(listOf("닫히다", "문 닫다", "ㄴ담"), looked)
        // The label is on a tint, in the color of the text around it.
        assertEquals(1, text.getSpans(0, text.length, ChipSpan::class.java).size)
    }
}
