package io.github.ivoryprd.shoten.ocr

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LineSheetTest {
    private fun line(text: String, box: Box, confidence: Float): OcrLine {
        val step = box.width / text.length
        return OcrLine(text.mapIndexed { i, c -> OcrChar(c.toString(), Box(box.left + i * step, box.top, box.left + (i + 1) * step, box.bottom), confidence) }, box)
    }

    @Test
    fun whatIsReadOnTheSheetIsMappedBackToTheImage() {
        val image = Bitmap.createBitmap(800, 300, Bitmap.Config.ARGB_8888)
        // Two lines of 40 px characters; on the sheet they are 48 px, as rows from the top.
        val lines = listOf(line("今日は", Box(100f, 50f, 220f, 90f), 0.3f), line("明日", Box(300f, 200f, 380f, 240f), 0.3f))
        val sheet = LineSheet.create(image, lines)!!
        // The first line read on the sheet where it was drawn: cut out 0.4 em to the left and
        // 0.25 em above it, 1.2 times as large, from (30, 30).
        fun onSheet(x: Float, y: Float) = 30f + (x - 84f) * 1.2f to 30f + (y - 40f) * 1.2f
        val (l, t) = onSheet(100f, 50f)
        val (r, b) = onSheet(140f, 90f)
        val read = OcrResult(listOf(OcrBlock(listOf(OcrLine(listOf(OcrChar("今", Box(l, t, r, b), 0.9f)), Box(l, t, r, b))))), sheet.bitmap.width, sheet.bitmap.height)
        val back = sheet.mapBack(read)
        val box = back[0]!!.chars.single().box!!
        assertEquals(100f, box.left, 0.5f)
        assertEquals(50f, box.top, 0.5f)
        assertEquals(140f, box.right, 0.5f)
        assertEquals(90f, box.bottom, 0.5f)
        assertEquals(0.9f, back[0]!!.chars.single().confidence, 0f)
        // Nothing was read in the second row.
        assertNull(back[1])
    }

    @Test
    fun onlyWhatIsBesideTheLineIsReadWithIt() {
        val image = Bitmap.createBitmap(800, 300, Bitmap.Config.ARGB_8888)
        val sheet = LineSheet.create(image, listOf(line("今日は晴れ", Box(100f, 50f, 300f, 90f), 0.3f)))!!
        fun read(text: String, left: Float, top: Float, width: Float) = line(text, Box(left, top, left + width, top + 48f), 0.8f)
        // The line in two pieces, and the bottom of a sign above it, cut into the row with it.
        val pieces = listOf(read("今日は", 40f, 36f, 144f), read("晴れ", 196f, 38f, 96f), read("081", 120f, 4f, 60f))
        val back = sheet.mapBack(OcrResult(listOf(OcrBlock(pieces)), sheet.bitmap.width, sheet.bitmap.height))
        assertEquals("今日は 晴れ", back[0]!!.text)
    }

    @Test
    fun singleCharactersAreNotReadAsAColumn() = runBlocking {
        val image = Bitmap.createBitmap(800, 600, Bitmap.Config.ARGB_8888)
        // Ends of wrapped lines, a syllable each, and one too small to be cut out.
        val dot = line("·", Box(500f, 20f, 501f, 21f), 0.1f)
        val lines = listOf(line("려", Box(100f, 50f, 140f, 90f), 0.4f), dot, line("요", Box(100f, 200f, 140f, 240f), 0.4f), line("다", Box(100f, 400f, 140f, 440f), 0.4f))
        // They aren't below each other on the sheet.
        val sheet = LineSheet.create(image, lines)!!
        fun row(text: String, k: Int) = line(text, Box(30f + 19.2f + k % 3 * 144f, 42f + k * 96f, 30f + 67.2f + k % 3 * 144f, 90f + k * 96f), 0.8f)
        val back = sheet.mapBack(OcrResult(listOf(OcrBlock(listOf(row("려", 0), row("요", 1), row("다", 2)))), sheet.bitmap.width, sheet.bitmap.height))
        assertEquals(listOf("려", "요", "다"), back.map { it!!.text })
        back.forEachIndexed { i, l -> assertEquals(lines[if (i == 0) 0 else i + 1].box!!.left, l!!.box!!.left, 0.5f) }
        // A column down the rows is none of them; and each reading goes to its own line.
        val kept = LineSheet.reread(image, lines) {
            val column = OcrLine("려요다".mapIndexed { i, c -> OcrChar(c.toString(), Box(49f, 42f + i * 96f, 97f, 90f + i * 96f), 0.9f) }, Box(49f, 42f, 97f, 282f))
            OcrResult(listOf(OcrBlock(listOf(column, row("다", 2)))), it.width, it.height)
        }
        assertEquals(listOf("려", "·", "요", "다"), kept.map { it.text })
        assertSame(lines[0], kept[0])
        assertSame(dot, kept[1])
        assertSame(lines[2], kept[2])
        assertEquals(0.8f, kept[3].chars.single().confidence, 0f)
    }

    @Test
    fun theReadingTheRecognizerIsSurerOfIsKept() = runBlocking {
        val image = Bitmap.createBitmap(800, 300, Bitmap.Config.ARGB_8888)
        val unsure = line("今日け", Box(100f, 50f, 220f, 90f), 0.2f)
        val sure = line("明日", Box(300f, 200f, 380f, 240f), 0.5f)
        // The gray sheet reads both again: the first with more confidence, the second with less
        // (and the outlined one, which the second is read on as well, nothing).
        var sheets = 0
        val kept = LineSheet.reread(image, listOf(unsure, sure)) { sheet ->
            fun row(text: String, top: Float, confidence: Float) = line(text, Box(40f, top, 40f + 48f * text.length, top + 48f), confidence)
            if (sheets++ > 0) return@reread OcrResult(emptyList(), sheet.width, sheet.height)
            OcrResult(listOf(OcrBlock(listOf(row("今日は", 42f, 0.8f), row("明目", 138f, 0.3f)))), sheet.width, sheet.height)
        }
        assertEquals(2, sheets)
        assertEquals("今日は", kept[0].text)
        assertSame(sure, kept[1])

        // A reading with a character left out isn't taken for being a little surer.
        val shorter = LineSheet.reread(image, listOf(unsure)) { sheet ->
            OcrResult(listOf(OcrBlock(listOf(line("今日", Box(40f, 42f, 136f, 90f), 0.33f)))), sheet.width, sheet.height)
        }
        assertSame(unsure, shorter[0])
        // One with a character the first reading left out is.
        val dropped = line("今は", Box(100f, 50f, 220f, 90f), 0.2f)
        val longer = LineSheet.reread(image, listOf(dropped)) { sheet ->
            OcrResult(listOf(OcrBlock(listOf(line("今日は", Box(40f, 42f, 184f, 90f), 0.7f)))), sheet.width, sheet.height)
        }
        assertEquals("今日は", longer[0].text)
    }

    @Test
    fun aReadingWithFewerCharactersMustBeMuchSurer() {
        fun reading(text: String, confidence: Float) = OcrLine(text.map { OcrChar(it.toString(), null, if (it == ' ') 1f else confidence) })
        // Letters taken apart, or bits of the picture read as characters.
        assertTrue(LineSheet.isBetter(reading("이 책은 어디에서 샀어요?", 0.57f), reading("0리은 에CICI서 있아요?", 0.25f)))
        assertTrue(LineSheet.isBetter(reading("버스를 눔쳐서 늦었습니다.", 0.55f), reading("A를 농R서 늦았습니다}.o", 0.15f)))
        // A character left out.
        assertFalse(LineSheet.isBetter(reading("趣まはグームをしてこしました", 0.5f), reading("趣まはグームをして過こしました", 0.45f)))
        // As many, but not surer.
        assertFalse(LineSheet.isBetter(reading("今日は", 0.41f), reading("今目は", 0.4f)))
        assertTrue(LineSheet.isBetter(reading("今日は", 0.5f), reading("今目は", 0.4f)))
        // Without confidences, there is nothing to tell.
        assertFalse(LineSheet.isBetter(reading("今日は", 1f), reading("今目は", 0.4f)))
    }

    @Test
    fun outlinedLettersAreFilledIn() {
        // A letter on a gray photo: white, outlined in black, with a hole in it (outlined too).
        val width = 60
        val height = 40
        val gray = Color.rgb(150, 150, 150)
        val pixels = IntArray(width * height) { gray }
        fun fill(l: Int, t: Int, r: Int, b: Int, color: Int) {
            for (y in t until b) for (x in l until r) pixels[y * width + x] = color
        }
        fill(10, 8, 34, 32, Color.BLACK)
        fill(12, 10, 32, 30, Color.WHITE)
        fill(18, 16, 26, 24, Color.BLACK)
        fill(20, 18, 24, 22, gray)
        val letters = LineSheet.outlined(pixels, width, height, 8..32)
        fun at(x: Int, y: Int) = letters[y * width + x]
        // What the outline encloses is the letter, in solid black.
        assertEquals(Color.BLACK, at(14, 12))
        assertEquals(Color.BLACK, at(30, 28))
        // The photo around it, the outline itself and the hole are white.
        assertEquals(Color.WHITE, at(4, 4))
        assertEquals(Color.WHITE, at(50, 20))
        assertEquals(Color.WHITE, at(11, 20))
        assertEquals(Color.WHITE, at(22, 20))
    }

    @Test
    fun confidenceIsTheAverageOfTheCharacters() {
        assertEquals(0.4f, LineSheet.confidence(OcrLine(listOf(OcrChar("a", null, 0.2f), OcrChar(" ", null), OcrChar("b", null, 0.6f))))!!, 1e-6f)
        // None given: the recognizer's confidence isn't known.
        assertNull(LineSheet.confidence(OcrLine(listOf(OcrChar("a", null), OcrChar("b", null)))))
    }
}
