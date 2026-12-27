package io.github.ivoryprd.shoten.ocr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class OcrResultTest {
    /** A horizontal line of 20px wide characters starting at x, y. */
    private fun line(text: String, x: Float, y: Float): List<Pair<String, Box?>> =
        text.mapIndexed { i, c -> c.toString() to Box(x + i * 20, y, x + i * 20 + 20, y + 20) }

    private val result = OcrResult(
        listOf(
            OcrBlock(
                listOf(
                    OcrResult.buildLine(listOf("食べさせ" to Box(0f, 0f, 80f, 20f)), listOf(line("食べさせ", 0f, 0f))),
                    OcrResult.buildLine(listOf("られなかった" to Box(0f, 30f, 120f, 50f)), listOf(line("られなかった", 0f, 30f))),
                ),
            ),
            OcrBlock(listOf(OcrResult.buildLine(listOf("Hello" to Box(0f, 100f, 100f, 120f), "world" to Box(110f, 100f, 210f, 120f)), null))),
        ),
        300, 200,
    )

    @Test
    fun hitTestsCharacters() {
        assertEquals(CharPosition(0, 0, 1), result.hitTest(30f, 10f, 5f))
        assertEquals(CharPosition(0, 1, 0), result.hitTest(10f, 40f, 5f))
        // Slightly outside a character but within the slop.
        assertEquals(CharPosition(0, 0, 0), result.hitTest(-3f, 10f, 5f))
        assertNull(result.hitTest(250f, 10f, 5f))
        assertNull(result.hitTest(10f, 25f, 2f))
    }

    @Test
    fun scanTextContinuesIntoTheNextLineOfTheBlock() {
        val scan = result.scanText(CharPosition(0, 0, 1), 24)
        assertEquals("べさせられなかった", scan.text)
        assertEquals(
            listOf(CharPosition(0, 0, 1), CharPosition(0, 0, 2), CharPosition(0, 0, 3), CharPosition(0, 1, 0)),
            scan.positionsCovering(4),
        )
        assertEquals("べさ", result.scanText(CharPosition(0, 0, 1), 2).text)
    }

    @Test
    fun splitsElementsWithoutSymbolsAndSeparatesLatinWords() {
        val latin = result.blocks[1].lines[0]
        assertEquals("Hello world", latin.text)
        assertNull(latin.chars[5].box)
        val first = latin.chars[0].box!!
        assertEquals(0f, first.left, 0.01f)
        assertEquals(20f, first.right, 0.01f)
        assertFalse(latin.vertical)
    }

    @Test
    fun mergesHalfWidthKanaAndDetectsVerticalLines() {
        val chars = listOf("ｶ" to Box(0f, 0f, 10f, 20f), "ﾞ" to Box(10f, 0f, 15f, 20f), "ｰ" to Box(15f, 0f, 25f, 20f))
        val l = OcrResult.buildLine(listOf("ｶﾞｰ" to Box(0f, 0f, 25f, 20f)), listOf(chars))
        assertEquals("ガー", l.text)
        assertEquals(Box(0f, 0f, 15f, 20f), l.chars[0].box)

        val vertical = OcrResult.buildLine(listOf("縦書き" to Box(0f, 0f, 20f, 60f)), null)
        assertTrue(vertical.vertical)
        assertEquals(Box(0f, 20f, 20f, 40f), vertical.chars[1].box)
    }

    @Test
    fun spacesBetweenLatinWordsAndPunctuation() {
        fun words(vararg w: String) = OcrResult.buildLine(w.mapIndexed { i, t -> t to Box(i * 100f, 0f, i * 100f + 80f, 20f) }, null).text
        assertEquals("to see; to look", words("to", "see;", "to", "look"))
        assertEquals("page 10. [1]", words("page", "10.", "[1]"))
        assertEquals("見るABC", words("見る", "ABC"))
        assertEquals("来た!勇者", words("来た", "!", "勇者"))
    }

    /** A line of Korean text as the recognizer reports it: a piece for each word, 20px a syllable, 6px a space. */
    private fun korean(text: String, x: Float, y: Float): OcrLine {
        var left = x
        return OcrResult.buildLine(
            text.split(' ').map { word -> (word to Box(left, y, left + word.length * 20f, y + 20f)).also { left += word.length * 20f + 6f } },
            null,
        )
    }

    @Test
    fun spacesBetweenKoreanWords() {
        val line = korean("「한국의 역사」 제3권 YouTube 봤어요.", 0f, 0f)
        assertEquals("「한국의 역사」 제3권 YouTube 봤어요.", line.text)
        assertNull(line.chars[4].box)
    }

    @Test
    fun koreanIsScannedFromTheStartOfTheWord() {
        val result = OcrResult(listOf(OcrBlock(listOf(korean("나는 학교에서, 공부했다 어제", 0f, 0f)))), 400, 200)
        // 에: with what is before it in its word, and as many characters after it until a word ends.
        val scan = result.scanText(CharPosition(0, 0, 5), 6, words = true)
        assertEquals("학교에서, 공부했다", scan.text)
        assertEquals(2, scan.at)
        assertEquals(CharPosition(0, 0, 3), scan.positions[0])
        assertEquals(listOf(CharPosition(0, 0, 3), CharPosition(0, 0, 4)), scan.positionsCovering(2))
        assertEquals(listOf(CharPosition(0, 0, 9), CharPosition(0, 0, 10)), scan.positionsCovering(2, start = 6))
        // Punctuation isn't part of a word.
        assertEquals(", 공부했다 어제", result.scanText(CharPosition(0, 0, 7), 24, words = true).text)
        // Other languages are scanned from the character on.
        assertEquals("에서, 공", result.scanText(CharPosition(0, 0, 5), 5).text)
    }

    @Test
    fun englishIsScannedInWholeWords() {
        val lines = listOf(korean("The quick brown fox jumps", 0f, 0f), korean("over the lazy dog.", 0f, 30f))
        val scan = OcrResult(listOf(OcrBlock(lines)), 600, 200).scanText(CharPosition(0, 0, 6), 26, words = true)
        assertEquals("quick brown fox jumps\nover the", scan.text)
        assertEquals(2, scan.at)
    }

    @Test
    fun koreanWordsAtTheEndOfALine() {
        // Full lines may end in the middle of a word (고등학|교에서) ...
        val full = OcrResult(listOf(OcrBlock(listOf(korean("우리는 고등학", 0f, 0f), korean("교에서 만났다", 0f, 30f)))), 400, 200)
        val scan = full.scanText(CharPosition(0, 1, 1), 24, words = true)
        assertEquals("고등학\n교에서 만났다", scan.text)
        assertEquals(5, scan.at)
        assertEquals(CharPosition(0, 0, 4), scan.positions[0])
        assertEquals("고등학\n교에서 만났다", full.scanText(CharPosition(0, 0, 4), 24, words = true).text)
        // ... but not one with room for more: its next word didn't fit.
        val room = OcrResult(listOf(OcrBlock(listOf(korean("우리는 큰", 0f, 0f), korean("고등학교에서 만났다", 0f, 30f)))), 400, 200)
        assertEquals("큰 고등학교에서 만났다", room.scanText(CharPosition(0, 0, 4), 24, words = true).text)
        assertEquals("고등학교에서 만났다", room.scanText(CharPosition(0, 1, 0), 24, words = true).text)
    }

    @Test
    fun textAroundACharacter() {
        // 私は昨日末 | 来について考えた。: 来, with what is before it on the line that wraps.
        fun line(text: String, y: Float) = OcrResult.buildLine(listOf(text to Box(0f, y, text.length * 20f, y + 20f)), null)
        val result = OcrResult(listOf(OcrBlock(listOf(line("私は昨日末", 0f), line("来について考", 30f), line("えた。", 60f)))), 400, 200)
        val around = result.textAround(CharPosition(0, 1, 0), 3)
        assertEquals("昨日末来につい", around.text)
        assertEquals(3, around.at)
        // As far as there is text.
        assertEquals("私は昨日", result.textAround(CharPosition(0, 0, 1), 2).text)
        assertEquals(1, result.textAround(CharPosition(0, 0, 1), 2).at)
        assertEquals("考えた。", result.textAround(CharPosition(0, 2, 1), 2).text)
        // Korean goes by whole words.
        val korean = OcrResult(listOf(OcrBlock(listOf(korean("나는 학교에서 공부했다", 0f, 0f)))), 400, 200).textAround(CharPosition(0, 0, 4), 2, words = true)
        assertEquals("학교에서", korean.text)
        assertEquals(1, korean.at)
    }

    @Test
    fun punctuationInKoreanTextIsNarrow() {
        // As in Noto Sans: 40 px a syllable, 11 px a full stop, 21 px a question mark.
        val chars = OcrResult.buildLine(listOf("좋네요." to Box(0f, 0f, 131f, 40f)), null).chars
        assertEquals(120f, chars[3].box!!.left, 3f)
        assertEquals(40f, chars[1].box!!.left, 2f)
        assertEquals(120f, OcrResult.buildLine(listOf("샀어요?" to Box(0f, 0f, 141f, 40f)), null).chars[3].box!!.left, 4f)
        // 1.2만: the digits and the point are in proportion too.
        val number = OcrResult.buildLine(listOf("1.2만" to Box(0f, 0f, 101f, 40f)), null).chars
        assertEquals(24f, number[1].box!!.left, 4f)
        assertEquals(61f, number[3].box!!.left, 4f)
    }

    @Test
    fun implausibleSymbolBoxesAreReplaced() {
        val piece = "日本語" to Box(0f, 0f, 60f, 20f)
        // Out of order, and one far outside the piece.
        val bad = listOf("日" to Box(40f, 0f, 60f, 20f), "本" to Box(0f, 0f, 20f, 20f), "語" to Box(200f, 0f, 220f, 20f))
        val line = OcrResult.buildLine(listOf(piece), listOf(bad))
        assertEquals(Box(0f, 0f, 20f, 20f), line.chars[0].box)
        assertEquals(Box(40f, 0f, 60f, 20f), line.chars[2].box)
        // Plausible symbols that stick out a little are kept, limited to the piece's box.
        val word = "abc" to Box(0f, 0f, 30f, 20f)
        val good = listOf("a" to Box(-2f, -1f, 11f, 21f), "b" to Box(11f, 0f, 20f, 20f), "c" to Box(20f, 0f, 31f, 20f))
        val kept = OcrResult.buildLine(listOf(word), listOf(good))
        assertEquals(Box(0f, 0f, 11f, 20f), kept.chars[0].box)
        assertEquals(Box(11f, 0f, 20f, 20f), kept.chars[1].box)
    }

    @Test
    fun fitsCjkCharactersIntoTheirBox() {
        // ML Kit's boxes, measured on 「ここから先は危険だ。 in a 44 px font starting at x = 90: shifted to the right.
        val symbols = listOf(
            "「" to Box(119f, 0f, 152f, 40f), "こ" to Box(152f, 0f, 191f, 40f), "こ" to Box(191f, 0f, 238f, 40f),
            "か" to Box(238f, 0f, 277f, 40f), "ら" to Box(277f, 0f, 320f, 40f), "先" to Box(320f, 0f, 371f, 40f),
            "は" to Box(371f, 0f, 414f, 40f), "危" to Box(414f, 0f, 457f, 40f), "険" to Box(457f, 0f, 500f, 40f),
            "だ" to Box(500f, 0f, 527f, 40f), "。" to Box(527f, 0f, 544f, 40f),
        )
        val line = OcrResult.buildLine(listOf("「ここから先は危険だ。" to Box(119f, 0f, 544f, 40f)), listOf(symbols))
        // The real cells are 44 px wide: 先 is at 310..354.
        val cell = line.chars[5].box!!
        assertEquals(310f, cell.left, 3f)
        assertEquals(354f, cell.right, 3f)
        assertEquals(119f, line.chars[0].box!!.left, 0.01f)

        // Full-width digits (reported as ASCII, but as wide as the other characters) and half-width ones.
        fun digits(text: String, widths: List<Float>): List<Box> {
            var x = 0f
            val boxes = text.mapIndexed { i, c -> (c.toString() to Box(x, 0f, x + widths[i], 40f)).also { x += widths[i] } }
            return OcrResult.buildLine(listOf(text to Box(0f, 0f, x, 40f)), listOf(boxes)).chars.map { it.box!! }
        }
        val full = digits("10ページ", listOf(40f, 40f, 40f, 40f, 40f))
        assertEquals(40f, full[0].width, 0.5f)
        val half = digits("10ページ", listOf(20f, 20f, 40f, 40f, 40f))
        assertEquals(20f, half[0].width, 0.5f)
        assertEquals(40f, half[2].left, 0.5f)
    }

    @Test
    fun latinLettersInCjkTextKeepTheirWidths() {
        fun parse(s: String) = Regex("""(\S+?)\[(\d+),(\d+)\]\[(\d+),(\d+)\]""").findAll(s).map { m ->
            val (t, l, top, r, b) = m.destructured
            t to Box(l.toFloat(), top.toFloat(), r.toFloat(), b.toFloat())
        }.toList()
        // ML Kit's boxes, measured on メールはinfo@example.comまで送ってください。 in a 40 px font from
        // x = 40 (every Latin character 20 px): two pieces, split at the dot.
        val first = parse(
            "メ[34,633][95,670] ー[95,633][138,670] ル[138,633][175,670] は[175,633][203,670] i[203,633][228,670] " +
                "n[228,633][249,670] f[249,633][268,670] o[268,633][286,670] @[286,633][305,670] e[305,633][326,670] " +
                "x[326,633][348,670] a[348,633][369,670] m[369,633][391,670] p[391,633][409,670] l[409,633][428,670] " +
                "e[428,633][443,670] .[443,633][456,670]",
        )
        val second = parse(
            "c[471,633][486,670] o[486,633][508,670] m[508,633][539,670] ま[539,633][576,670] で[576,633][619,670] " +
                "送[619,633][659,670] っ[659,633][696,670] て[696,633][733,670] く[733,633][773,670] だ[773,633][816,670] " +
                "さ[816,633][853,670] い[853,633][881,670] 。[881,633][903,670]",
        )
        val line = OcrResult.buildLine(
            listOf("メールはinfo@example." to Box(34f, 633f, 456f, 670f), "comまで送ってください。" to Box(471f, 633f, 903f, 670f)),
            listOf(first, second),
        )
        // ML Kit's kana boxes are narrower than their cells; measured by them, the Latin letters
        // came out about 15% too wide (a letter over a word). "info@example" is 6 em wide.
        val chars = line.chars.filter { it.box != null }
        val run = chars.subList(chars.indexOfFirst { it.text == "i" }, chars.indexOfFirst { it.text == "." })
        val em = line.chars.first { it.text == "ル" }.box!!.width
        assertEquals(6f, (run.last().box!!.right - run.first().box!!.left) / em, 0.4f)
        val dot = line.chars.first { it.text == "." }.box!!
        assertTrue("the dot is half width at most: ${dot.width}", dot.width <= 22f)
    }

    @Test
    fun yenSignsAndEllipsesAreMeasuredNotTakenAsFullWidth() {
        // 価格は¥1,280です in a 44 px font: ¥ is as narrow as the digits.
        var x = 40f
        val widths = listOf(44f, 44f, 44f, 23f, 25f, 9f, 25f, 25f, 25f, 44f, 44f)
        val text = "価格は¥1,280です"
        val symbols = text.mapIndexed { i, c -> (c.toString() to Box(x, 0f, x + widths[i], 44f)).also { x += widths[i] } }
        val line = OcrResult.buildLine(listOf(text to Box(40f, 0f, x, 44f)), listOf(symbols))
        val yen = line.chars.first { it.text == "¥" }.box!!
        assertTrue("¥ is ${yen.width} wide", yen.width < 30f)
        assertEquals(172f, yen.left, 4f)
    }

    @Test
    fun framesTakenForBarsAreLeftOut() {
        fun chars(vararg c: Pair<String, Float>) = c.map { (t, conf) -> OcrChar(t, Box(0f, 0f, 1f, 1f), conf) }
        fun unframed(vararg c: Pair<String, Float>) = chars(*c).let { all -> all.slice(OcrResult.unframed(all)).joinToString("") { it.text } }
        // A dark band behind subtitles: its edges read as | at either end, unsure.
        assertEquals("字幕", unframed("|" to 0.1f, " " to 1f, "字" to 0.9f, "幕" to 0.9f, "|" to 0.15f))
        // One the recognizer is sure of, or in the middle, stays.
        assertEquals("|字", unframed("|" to 0.8f, "字" to 0.9f))
        assertEquals("a|b", unframed("a" to 0.9f, "|" to 0.1f, "b" to 0.9f))
        // Without a frame, blanks at the ends stay too.
        val spaced = chars("字" to 0.9f, " " to 1f)
        assertEquals(spaced.indices, OcrResult.unframed(spaced))
        // Nothing but a frame.
        assertTrue(OcrResult.unframed(chars("|" to 0.1f)).isEmpty())
    }

    @Test
    fun usesTheRecognizersLineBox() {
        val lineBox = Box(0f, -2f, 62f, 22f)
        val line = OcrResult.buildLine(listOf("日本語" to Box(0f, 0f, 60f, 20f)), listOf(line("日本語", 0f, 0f)), lineBox)
        assertEquals(lineBox, line.box)
        assertEquals(Box(0f, 0f, 60f, 20f), OcrResult.buildLine(listOf("日本語" to Box(0f, 0f, 60f, 20f)), null).box)
    }

    @Test
    fun fullTextAndEmptiness() {
        assertEquals("食べさせ\nられなかった\n\nHello world", result.fullText)
        assertFalse(result.isEmpty)
        assertTrue(OcrResult(emptyList(), 1, 1).isEmpty)
    }

    @Test
    fun correctingCharacters() {
        val corrected = result.withChar(CharPosition(0, 0, 1), "ベ")
        assertEquals("食ベさせ", corrected.blocks[0].lines[0].text)
        // The box stays; the rest of the result too.
        assertEquals(result.charAt(CharPosition(0, 0, 1))?.box, corrected.charAt(CharPosition(0, 0, 1))?.box)
        assertEquals(result.blocks[0].lines[1].text, corrected.blocks[0].lines[1].text)
        assertEquals("食ベさせられなかった", corrected.scanText(CharPosition(0, 0, 0), 24).text)
        // Deleting.
        val deleted = result.withChar(CharPosition(0, 1, 0), null)
        assertEquals("れなかった", deleted.blocks[0].lines[1].text)
        assertEquals("せれなかった", deleted.scanText(CharPosition(0, 0, 3), 24).text)
        // Positions that don't exist change nothing.
        assertEquals(result.fullText, result.withChar(CharPosition(5, 0, 0), "x").fullText)
        assertEquals(result.fullText, result.withChar(CharPosition(0, 0, 9), "x").fullText)
    }

    @Test
    fun correctedColumnsStayVertical() {
        // A column of two characters, corrected down to one (a single character's box doesn't tell).
        val column = OcrLine(listOf(OcrChar("今", Box(0f, 0f, 20f, 20f)), OcrChar("日", Box(0f, 20f, 20f, 40f))))
        assertTrue(column.vertical)
        val corrected = OcrResult(listOf(OcrBlock(listOf(column))), 100, 100).withChar(CharPosition(0, 0, 1), null)
        assertTrue(corrected.blocks[0].lines[0].vertical)
        assertEquals("今", corrected.blocks[0].lines[0].text)
    }

    @Test
    fun heIsHiraganaOrKatakanaByItsNeighbors() {
        fun fix(text: String) = OcrResult.fixHe(text.map { OcrChar(it.toString(), null) }).joinToString("") { it.text }
        assertEquals("べんきょう", fix("ベんきょう"))
        assertEquals("ヘリコプター", fix("へリコプター"))
        assertEquals("ベース", fix("べース"))
        // Next to kanji only, or to both kinds of kana: as read.
        assertEquals("東ヘ行く", fix("東ヘ行く"))
        assertEquals("東へ行く", fix("東へ行く"))
        assertEquals("あベン", fix("あベン"))
        assertEquals("ペン", fix("ぺン"))
    }

    @Test
    fun niReadWithLatinLettersIsPutTogether() {
        fun fix(text: String) = OcrResult.fixNi(text.map { OcrChar(it.toString(), null) }).joinToString("") { it.text }
        assertEquals("공부하고 있습니다.", fix("공부하고 있습니I다."))
        assertEquals("15,000원입니다.", fix("15,000원입LI다."))
        assertEquals("늦었습니다", fix("늦었습L다"))
        assertEquals("갔습니까?", fix("갔습L|까?"))
        assertEquals("이 책은 어디에서", fix("이 책은 어디I에서"))
        // Real Latin letters stay.
        for (text in listOf("USB를", "LG전자", "비타민I가", "사이즈 L입니다", "컵L사이즈", "니 I다", "I", "L", "있습니I")) assertEquals(text, fix(text))

        // The syllable takes the room of both.
        val line = OcrResult.buildLine(
            listOf("습니I다" to Box(0f, 0f, 150f, 40f)),
            listOf(listOf("습" to Box(0f, 0f, 40f, 40f), "니" to Box(40f, 0f, 72f, 40f), "I" to Box(72f, 0f, 84f, 40f), "다" to Box(110f, 0f, 150f, 40f))),
            confidences = listOf(listOf(0.9f, 0.7f, 0.1f, 0.9f)),
        )
        assertEquals("습니다", line.text)
        assertEquals(0.7f, line.chars[1].confidence)
        assertEquals(Box(40f, 0f, 84f, 40f), line.chars[1].read)
        assertTrue(line.chars[1].box!!.right > line.chars[1].box!!.left + 30f)
    }
}
