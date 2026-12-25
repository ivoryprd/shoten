package io.github.ivoryprd.shoten.ocr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CharFitTest {
    private val white = 0xFFFFFFFF.toInt()
    private val black = 0xFF000000.toInt()

    /** A line of characters of the given [widths] (their cells; ink 10% in from each side), height 40, from x = 20. */
    private fun line(widths: List<Int>, w: Int, h: Int, vertical: Boolean): Pair<IntArray, List<Pair<Float, Float>>> {
        val pixels = IntArray(w * h) { white }
        val cells = ArrayList<Pair<Float, Float>>()
        var x = 20
        for (cw in widths) {
            val m = cw / 10
            for (a in x + m until x + cw - m) for (b in 10 until 50) {
                // Two strokes, so characters have gaps inside too, like ハ or 川.
                if ((a - x - m) < cw / 4 || (a - x) > cw * 3 / 5) {
                    if (vertical) pixels[a * w + b] = black else pixels[b * w + a] = black
                }
            }
            cells += x.toFloat() to (x + cw).toFloat()
            x += cw
        }
        return pixels to cells
    }

    private fun check(
        vertical: Boolean,
        shift: Float,
        scale: Float,
        // Full-width characters and half-width ones (Latin, digits), with gaps inside like ハ.
        widths: List<Int> = listOf(40, 40, 20, 40, 20, 20, 40, 40),
    ) {
        val length = 20 + widths.sum() + 20
        val w = if (vertical) 60 else length
        val h = if (vertical) length else 60
        val (pixels, cells) = line(widths, w, h, vertical)
        // The recognizer's boxes: its box of the whole piece of text a little off (shifted, too
        // wide or too narrow), the characters fitted into it.
        fun off(p: Float) = 20 + (p - 20) * scale + shift
        val chars = cells.map { (a0, z0) ->
            val a = off(a0)
            val z = off(z0)
            OcrChar(if (z0 - a0 < 36) "a" else "字", if (vertical) Box(10f, a, 50f, z) else Box(a, 10f, z, 50f))
        }
        val lineBox = chars.mapNotNull { it.box }.reduce { a, b -> a.union(b) }
        val fitted = CharFit.fit(OcrLine(chars, lineBox, forceVertical = vertical), pixels, w, h, 0, 0)
        fitted.chars.zip(cells).forEachIndexed { i, (c, cell) ->
            val b = c.box!!
            val (a, z) = if (vertical) b.top to b.bottom else b.left to b.right
            // Each box within a few pixels of its character's cell (gaps split in the middle).
            assertEquals("start of $i", cell.first, a, 5f)
            assertEquals("end of $i", cell.second, z, 5f)
        }
    }

    @Test
    fun horizontalBoxesFitTheInk() {
        check(vertical = false, shift = 9f, scale = 1f)
        check(vertical = false, shift = -8f, scale = 1.04f)
        check(vertical = false, shift = 4f, scale = 0.96f)
    }

    @Test
    fun proportionalLatinInCjkText() {
        // 私はiMacとWindowsです: Latin letters from a third to three quarters of an em wide. Taken
        // all as half an em, the boxes after a long word were a character off.
        val widths = listOf(40, 40, 12, 32, 22, 20, 40, 34, 12, 22, 22, 22, 30, 18, 40, 40)
        check(vertical = false, shift = 6f, scale = 1f, widths = widths)
        check(vertical = false, shift = -5f, scale = 1.03f, widths = widths)
    }

    @Test
    fun verticalBoxesFitTheInk() = check(vertical = true, shift = -9f, scale = 1.03f)

    @Test
    fun koreanLinesEndWhereTheirTextDoes() {
        // The first word of a wrapped line, whose box reaches half a syllable past it.
        val w = 200
        val (pixels, _) = line(listOf(40, 40), w, 60, vertical = false)
        fun read(text: String, vararg boxes: Pair<Float, Float>): OcrLine {
            val chars = text.mapIndexed { i, c -> OcrChar(c.toString(), Box(boxes[i].first, 10f, boxes[i].second, 50f)) }
            return OcrLine(chars, chars.map { it.box!! }.reduce { a, b -> a.union(b) })
        }
        val fitted = CharFit.fit(read("글자", 4f to 62f, 62f to 118f), pixels, w, 60, 0, 0)
        assertEquals(24f, fitted.box!!.left, 5f)
        assertEquals(96f, fitted.box!!.right, 5f)
        assertEquals(10f, fitted.box!!.top, 0f)
        // Other languages' lines keep the recognizer's box.
        assertEquals(4f, CharFit.fit(read("文字", 4f to 62f, 62f to 118f), pixels, w, 60, 0, 0).box!!.left, 0f)
        // A syllable by itself.
        val (single, cell) = line(listOf(40), w, 60, vertical = false)
        val trimmed = CharFit.fit(read("려", 4f to 78f), single, w, 60, 0, 0)
        assertEquals(cell[0].first, trimmed.chars.single().box!!.left, 5f)
        assertEquals(cell[0].second, trimmed.chars.single().box!!.right, 5f)
        assertEquals(trimmed.chars.single().box!!.left, trimmed.box!!.left, 0f)
        // With dots after it that the recognizer didn't read.
        for (x in listOf(66, 78, 90)) for (dx in 0 until 5) for (y in 28 until 33) single[y * w + x + dx] = black
        val beforeDots = CharFit.fit(read("요", 24f to 96f), single, w, 60, 0, 0)
        assertEquals(cell[0].second, beforeDots.chars.single().box!!.right, 5f)
        assertEquals(cell[0].second, beforeDots.box!!.right, 5f)
    }

    @Test
    fun blankImagesChangeNothing() {
        val chars = listOf(OcrChar("あ", Box(0f, 0f, 20f, 20f)), OcrChar("い", Box(20f, 0f, 40f, 20f)))
        val line = OcrLine(chars, Box(0f, 0f, 40f, 20f))
        val fitted = CharFit.fit(line, IntArray(40 * 20) { white }, 40, 20, 0, 0)
        assertEquals(chars.map { it.box }, fitted.chars.map { it.box })
    }

    /**
     * A line of 40 px characters drawn as two strokes each in [colors] (null: an emoji there, a
     * solid yellow and orange disk 48 px wide; HEAVY: a thick yellow letter with a black outline;
     * TOUCHING: one whose outline runs into those next to it), from x = 20; the cells of the characters.
     */
    private fun picture(colors: List<Int?>): Triple<IntArray, Int, List<Pair<Float, Float>>> {
        val w = 20 + colors.sumOf { if (it == null) 48 else if (it == PHONE) 56 else 40 } + 20
        val h = 60
        val pixels = IntArray(w * h) { white }
        val cells = ArrayList<Pair<Float, Float>>()
        var x = 20
        for (color in colors) {
            if (color == PHONE) {
                // Like 📱: narrow (24 px of a 56 px cell), dark gray around a blue screen.
                for (a in x + 16 until x + 40) for (b in 8 until 52) {
                    pixels[b * w + a] = if (a in x + 19 until x + 37 && b in 13 until 46) 0xFF1E88E5.toInt() else 0xFF424242.toInt()
                }
                x += 56
                continue
            }
            if (color == null) {
                for (a in x + 2 until x + 46) for (b in 10 until 50) {
                    val dx = a - (x + 24)
                    val dy = b - 30
                    if (dx * dx + dy * dy <= 400) pixels[b * w + a] = if (dy > 8) 0xFFE65100.toInt() else 0xFFFFC107.toInt()
                }
                x += 48
                continue
            }
            val margin = if (color == TOUCHING) 0 else 4
            for (a in x + margin until x + 40 - margin) for (b in 10 until 50) {
                if (color == HEAVY || color == TOUCHING) {
                    val edge = a < x + margin + 3 || a >= x + 37 - margin || b < 13 || b >= 47
                    pixels[b * w + a] = if (edge) black else 0xFFFFEB3B.toInt()
                } else if ((a - x - 4) < 3 || (a - x) in 24..26 || b in 28..30) {
                    pixels[b * w + a] = color
                }
            }
            cells += x.toFloat() to (x + 40).toFloat()
            x += 40
        }
        return Triple(pixels, w, cells)
    }

    /** The recognizer's boxes for [cells]: its box of the whole text spread evenly over the characters, as without the emoji. */
    private fun read(texts: String, from: Float, to: Float): OcrLine {
        val step = (to - from) / texts.length
        val chars = texts.mapIndexed { i, c -> OcrChar(c.toString(), Box(from + i * step, 10f, from + (i + 1) * step, 50f)) }
        return OcrLine(chars, Box(from, 10f, to, 50f))
    }

    @Test
    fun emojiAreCutOutOfTheLine() {
        // 今日は😀いい天気: the emoji is ink, but not read.
        val (pixels, w, cells) = picture(listOf(black, black, black, null, black, black, black, black))
        val fitted = CharFit.fit(read("今日はいい天気", 20f, w - 20f), pixels, w, 60, 0, 0)
        fitted.chars.zip(cells).forEachIndexed { i, (c, cell) ->
            assertEquals("start of $i", cell.first, c.box!!.left, 5f)
            assertEquals("end of $i", cell.second, c.box!!.right, 5f)
        }
    }

    @Test
    fun whatTheRecognizerMadeOfAnEmojiIsLeftOut() {
        // 安い💰 read as 安い。: the 。 is the emoji.
        val (pixels, w, cells) = picture(listOf(black, black, black, null))
        val line = read("価安い", 20f, 140f).let { OcrLine(it.chars + OcrChar("。", Box(140f, 10f, w - 20f, 50f)), Box(20f, 10f, w - 20f, 50f)) }
        val fitted = CharFit.fit(line, pixels, w, 60, 0, 0)
        assertEquals("価安い", fitted.text)
        fitted.chars.zip(cells).forEachIndexed { i, (c, cell) -> assertEquals("end of $i", cell.second, c.box!!.right, 5f) }
    }

    @Test
    fun coloredTextIsNotTakenForEmoji() {
        // Black text with a blue word (a link) and a red one in it.
        val blue = 0xFF1A73E8.toInt()
        val red = 0xFFD32F2F.toInt()
        val (pixels, w, cells) = picture(listOf(black, blue, blue, black, red, black))
        val fitted = CharFit.fit(read("詳公式を赤字", 20f, w - 20f), pixels, w, 60, 0, 0)
        assertEquals(6, fitted.chars.size)
        fitted.chars.zip(cells).forEachIndexed { i, (c, cell) ->
            assertEquals("start of $i", cell.first, c.box!!.left, 5f)
            assertEquals("end of $i", cell.second, c.box!!.right, 5f)
        }
    }

    @Test
    fun anEmojiReadAsACharacterIsLeftOutIfTheRecognizerWasUnsure() {
        // 😂笑い read as の笑い, the の with a low confidence; a sure one is kept.
        val (pixels, w, cells) = picture(listOf(null, black, black, black))
        fun line(confidence: Float): OcrLine {
            val step = (w - 40f) / 4
            val chars = "の笑いす".mapIndexed { i, c -> OcrChar(c.toString(), Box(20f + i * step, 10f, 20f + (i + 1) * step, 50f), if (i == 0) confidence else 0.9f) }
            return OcrLine(chars, Box(20f, 10f, w - 20f, 50f))
        }
        val fitted = CharFit.fit(line(0.03f), pixels, w, 60, 0, 0)
        assertEquals("笑いす", fitted.text)
        fitted.chars.zip(cells).forEachIndexed { i, (c, cell) ->
            assertEquals("start of $i", cell.first, c.box!!.left, 5f)
            assertEquals("end of $i", cell.second, c.box!!.right, 5f)
        }
        assertEquals("の笑いす", CharFit.fit(line(0.9f), pixels, w, 60, 0, 0).text)
    }

    @Test
    fun heavyLettersOfAnotherColorAreNotTakenForEmoji() {
        // A caption with a word in thick yellow letters: as solid as emoji, but the recognizer read them.
        val (pixels, w, cells) = picture(listOf(black, black, HEAVY, HEAVY, HEAVY, black))
        val chars = "오늘주인공은".mapIndexed { i, c ->
            val b = Box(cells[i].first + 3f, 10f, cells[i].second + 4f, 50f)
            OcrChar(c.toString(), b, 0.4f, b)
        }
        val fitted = CharFit.fit(OcrLine(chars, Box(20f, 10f, w - 20f, 50f)), pixels, w, 60, 0, 0)
        assertEquals("오늘주인공은", fitted.text)
        fitted.chars.zip(cells).forEachIndexed { i, (c, cell) ->
            assertEquals("start of $i", cell.first, c.box!!.left, 5f)
            assertEquals("end of $i", cell.second, c.box!!.right, 5f)
        }
    }

    @Test
    fun heavyLettersThatRunIntoOneAnotherKeepTheirBoxes() {
        // There are no gaps to tell where one ends: the recognizer knows better.
        val (pixels, w, cells) = picture(List(6) { TOUCHING })
        val chars = "春になると桜".mapIndexed { i, c ->
            val b = Box(cells[i].first + 2f, 10f, cells[i].second + 2f, 50f)
            OcrChar(c.toString(), b, 0.4f, b)
        }
        val fitted = CharFit.fit(OcrLine(chars, Box(22f, 10f, w - 18f, 50f)), pixels, w, 60, 0, 0)
        assertEquals(chars.map { it.box }, fitted.chars.map { it.box })
    }

    @Test
    fun aBoxStretchedOverAnEmojiDoesNotMakeItText() {
        // 라면🍜먹자: the recognizer doesn't read the emoji, but its box of 면 reaches over it.
        val (pixels, w, cells) = picture(listOf(black, black, null, black, black))
        val chars = "라면먹자".mapIndexed { i, c ->
            val b = Box(cells[i].first + if (i == 1) 10f else 0f, 10f, cells[i].second + if (i == 1) 46f else 0f, 50f)
            OcrChar(c.toString(), b, 0.9f, b)
        }
        val fitted = CharFit.fit(OcrLine(chars, Box(20f, 10f, w - 20f, 50f)), pixels, w, 60, 0, 0)
        fitted.chars.zip(cells).forEachIndexed { i, (c, cell) ->
            assertEquals("start of $i", cell.first, c.box!!.left, 5f)
            assertEquals("end of $i", cell.second, c.box!!.right, 5f)
        }
    }

    @Test
    fun coloredTextNextToAnEmojiIsKept() {
        // 今多云☀ with 多云 in blue: the blue word and the emoji are told apart by their colors.
        val blue = 0xFF1A73E8.toInt()
        val (pixels, w, cells) = picture(listOf(black, blue, blue, null, black))
        val fitted = CharFit.fit(read("今多云谢", 20f, w - 20f), pixels, w, 60, 0, 0)
        assertEquals("今多云谢", fitted.text)
        fitted.chars.zip(cells).forEachIndexed { i, (c, cell) ->
            assertEquals("start of $i", cell.first, c.box!!.left, 5f)
            assertEquals("end of $i", cell.second, c.box!!.right, 5f)
        }
    }

    @Test
    fun narrowEmojiAreCutOutWithTheirMargins() {
        // 新的📱很好: the phone's blank margins are no characters' either.
        val (pixels, w, cells) = picture(listOf(black, black, PHONE, black, black))
        val fitted = CharFit.fit(read("新的很好", 20f, w - 20f), pixels, w, 60, 0, 0)
        fitted.chars.zip(cells).forEachIndexed { i, (c, cell) ->
            // Each character's ink (4 px in from its cell) within its box, and the phone in neither.
            assertTrue("start of $i: ${c.box}", c.box!!.left <= cell.first + 4 && c.box!!.left >= cell.first - 12)
            assertTrue("end of $i: ${c.box}", c.box!!.right >= cell.second - 4 && c.box!!.right <= cell.second + 12)
        }
    }

    /**
     * Characters of [widths] (two strokes each, like those of [line]) over a busy background: random
     * patches of mid-tone colors, as a photo. [outlined]: white letters with a black outline.
     */
    private fun onPhoto(widths: List<Int>, outlined: Boolean): Triple<IntArray, Int, List<Pair<Float, Float>>> {
        val w = 20 + widths.sum() + 20
        val h = 60
        val pixels = photo(w, h)
        val cells = ArrayList<Pair<Float, Float>>()
        var x = 20
        val stroke = { a: Int, b: Int, cw: Int, left: Int -> (a - left - cw / 10) in 0 until cw / 4 || (a - left) in (cw * 3 / 5) until (cw - cw / 10) }
        for (cw in widths) {
            val left = x
            if (outlined) {
                // The outline: 3 pixels around the strokes.
                for (a in left until left + cw) for (b in 7 until 53) {
                    val near = (-3..3).any { d -> stroke(a + d, b, cw, left) } && b in 7 until 53
                    if (near) pixels[b * w + a] = black
                }
            }
            for (a in left until left + cw) for (b in 10 until 50) if (stroke(a, b, cw, left)) pixels[b * w + a] = if (outlined) white else black
            cells += left.toFloat() to (left + cw).toFloat()
            x += cw
        }
        return Triple(pixels, w, cells)
    }

    /** [w] × [h] pixels of a busy background: patches of 6 to 30 pixels, of lightness 90..200 and some color, as a photo. */
    private fun photo(w: Int, h: Int): IntArray {
        val random = java.util.Random(3)
        val pixels = IntArray(w * h)
        var y = 0
        while (y < h) {
            val ph = 6 + random.nextInt(24)
            var x = 0
            while (x < w) {
                val pw = 6 + random.nextInt(24)
                val l = 90 + random.nextInt(110)
                val c = (0xFF shl 24) or ((l + random.nextInt(40) - 20).coerceIn(0, 255) shl 16) or (l shl 8) or (l + random.nextInt(40) - 20).coerceIn(0, 255)
                for (a in x until minOf(w, x + pw)) for (b in y until minOf(h, y + ph)) pixels[b * w + a] = c
                x += pw
            }
            y += ph
        }
        return pixels
    }

    @Test
    fun aBandBehindTheTextIsNotTakenForIt() {
        // White text on a black band across a photo, the band 20 pixels longer than the text at
        // either end; the recognizer's boxes a little too wide, so that the photo beyond the band
        // is within reach of the line's ends.
        val widths = listOf(40, 40, 40, 40, 40)
        val w = 40 + widths.sum() + 40
        val h = 70
        val pixels = photo(w, h)
        for (a in 20 until w - 20) for (b in 2 until 68) pixels[b * w + a] = black
        val cells = ArrayList<Pair<Float, Float>>()
        var x = 40
        for (cw in widths) {
            for (a in x until x + cw) for (b in 15 until 55) {
                if ((a - x - cw / 10) in 0 until cw / 4 || (a - x) in (cw * 3 / 5) until (cw - cw / 10)) pixels[b * w + a] = white
            }
            cells += x.toFloat() to (x + cw).toFloat()
            x += cw
        }
        val left = 26f
        val right = x + 14f
        val step = (right - left) / widths.size
        val chars = widths.indices.map { OcrChar("字", Box(left + it * step, 15f, left + (it + 1) * step, 55f)) }
        val fitted = CharFit.fit(OcrLine(chars, Box(left, 15f, right, 55f)), pixels, w, h, 0, 0)
        fitted.chars.zip(cells).forEachIndexed { i, (c, cell) ->
            assertEquals("start of $i", cell.first, c.box!!.left, 6f)
            assertEquals("end of $i", cell.second, c.box!!.right, 6f)
        }
    }

    @Test
    fun boxesFitTextOnAPhoto() {
        for (outlined in listOf(false, true)) {
            val widths = listOf(40, 40, 40, 40, 40, 40)
            val (pixels, w, cells) = onPhoto(widths, outlined)
            // The recognizer's boxes a little off, as usual.
            val chars = cells.map { (a, z) -> OcrChar("字", Box(a + 9f, 10f, z + 9f, 50f)) }
            val fitted = CharFit.fit(OcrLine(chars, Box(29f, 10f, cells.last().second + 9f, 50f)), pixels, w, 60, 0, 0)
            fitted.chars.zip(cells).forEachIndexed { i, (c, cell) ->
                assertEquals("start of $i (outlined: $outlined)", cell.first, c.box!!.left, 6f)
                assertEquals("end of $i (outlined: $outlined)", cell.second, c.box!!.right, 6f)
            }
        }
    }

    private companion object {
        /** A narrow emoji and thick outlined letters, for [picture]. */
        const val PHONE = 1
        const val HEAVY = 2
        const val TOUCHING = 3
    }
}
