package io.github.ivoryprd.shoten.ocr

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import io.github.ivoryprd.shoten.lookup.Language
import java.nio.ByteBuffer
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * Suggests what a recognized character really is, for correcting it by hand: the characters it
 * looks like ([SimilarChars]), and, when its image is known, the characters that look most like
 * that image. Misreads can be far from the character that was read (れ read as 花, say), so the
 * image is compared with every common character: first roughly, by their shapes, then closely
 * for the likeliest ones.
 */
class CharSuggestions(
    private val similar: SimilarChars,
    /** The image of a character as [GlyphFeatures] takes it, in its vertical form if [vertical] (see [GlyphRenderer]). */
    private val render: (text: String, language: Language, vertical: Boolean) -> FloatArray,
) {
    /** A character, and how much it looks like the one on the screen (at most a little over 1). */
    class Likeness(val char: String, val likeness: Float)

    private class Shapes(val chars: List<String>, val values: ByteArray, val size: Int)

    private val shapes = HashMap<Language, Shapes>()
    private val features = object : LinkedHashMap<String, FloatArray>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, FloatArray>) = size > CACHE
    }

    /**
     * The characters that [char] may really be (some fifty of them), the likeliest first: if its image [cell] is known
     * (see [GlyphFeatures.cellInk]), by how much they look like it, else by how much they look
     * like [char] (which is quick). The first time for a language with an image takes a while:
     * every character is drawn. In [vertical] text, characters are compared in their vertical
     * forms (small kana and punctuation in the upper right, the long vowel mark turned).
     */
    fun suggest(char: String, cell: FloatArray?, language: Language, vertical: Boolean = false): List<Likeness> {
        val near = similar.of(char, language)
        if (cell == null) return near.mapIndexed { i, c -> Likeness(c, 1f - i * 0.01f) }
        return synchronized(this) { byImage(char, near, cell, language, vertical) }
    }

    private fun byImage(char: String, near: List<String>, cell: FloatArray, language: Language, vertical: Boolean): List<Likeness> {
        val shape = GlyphFeatures.shape(cell)
        val all = shapesOf(language)
        val rough = FloatArray(all.chars.size) { i ->
            val base = i * all.size
            var dot = 0f
            for (k in 0 until all.size) dot += shape[k] * all.values[base + k]
            dot
        }
        val candidates = LinkedHashSet(near)
        all.chars.indices.sortedByDescending { rough[it] }.take(SHORTLIST).mapTo(candidates) { all.chars[it] }
        candidates -= char
        val image = GlyphFeatures.of(cell)
        // The look-alikes of what was read are likelier than other characters that look as much like the image.
        return candidates
            .map { c -> Likeness(c, GlyphFeatures.similarity(image, featuresOf(c, language, vertical)) + if (c in near) NEAR else 0f) }
            .sortedByDescending { it.likeness }
    }

    private fun featuresOf(char: String, language: Language, vertical: Boolean): FloatArray =
        features.getOrPut("${language.code}:${if (vertical) "v" else "h"}:$char") { GlyphFeatures.of(render(char, language, vertical)) }

    /**
     * The shapes of all the characters of [SimilarChars.characters], kept small (a byte a value).
     * Only to pick the likeliest ones, so in their usual forms for vertical text too: few differ.
     */
    private fun shapesOf(language: Language): Shapes = shapes.getOrPut(language) {
        val chars = similar.characters(language)
        val size = GlyphFeatures.SHAPE_SIZE
        val values = ByteArray(chars.size * size)
        chars.forEachIndexed { i, c ->
            GlyphFeatures.shape(render(c, language, false)).forEachIndexed { k, v ->
                values[i * size + k] = (v * QUANTUM).roundToInt().coerceIn(-127, 127).toByte()
            }
        }
        Shapes(chars, values, size)
    }

    companion object {
        private const val NEAR = 0.05f
        private const val SHORTLIST = 40
        private const val CACHE = 512
        private const val QUANTUM = 300f

        /**
         * The image of the character in [box] (its cell) of [image] as [suggest] takes it, or null
         * if the box is too small. [image] can't be a hardware bitmap: their pixels can't be read.
         */
        fun cellOf(image: Bitmap, box: Box): FloatArray? {
            val left = floor(box.left).toInt().coerceIn(0, image.width)
            val top = floor(box.top).toInt().coerceIn(0, image.height)
            val width = ceil(box.right).toInt().coerceIn(0, image.width) - left
            val height = ceil(box.bottom).toInt().coerceIn(0, image.height) - top
            if (width < 4 || height < 4) return null
            val pixels = IntArray(width * height)
            image.getPixels(pixels, 0, width, left, top, width, height)
            return GlyphFeatures.cellInk(pixels, width, height)
        }
    }
}

/** Draws characters as [GlyphFeatures] takes them, in the font the system uses for the language. */
class GlyphRenderer {
    private val size = GlyphFeatures.SIZE
    private val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ALPHA_8)
    private val canvas = Canvas(bitmap)
    private val buffer = ByteBuffer.allocate(bitmap.rowBytes * size)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = GlyphFeatures.EM.toFloat()
        textAlign = Paint.Align.CENTER
        color = Color.BLACK
    }

    @Synchronized
    fun ink(text: String, language: Language, vertical: Boolean): FloatArray {
        bitmap.eraseColor(Color.TRANSPARENT)
        // Kanji and hanzi differ in their details; the locale picks the forms.
        paint.textLocale = when (language) {
            Language.CHINESE -> Locale.CHINESE
            Language.KOREAN -> Locale.KOREAN
            else -> Locale.JAPANESE
        }
        paint.fontFeatureSettings = if (vertical) "'vert'" else null
        // CJK fonts put the em box from 0.88 em above the baseline to 0.12 em below: centered. The
        // recognizer's boxes of Korean text are around its ink instead, which is a little lower.
        val baseline = if (language == Language.KOREAN) 0.35f else 0.38f
        canvas.drawText(text, size / 2f, size / 2f + baseline * GlyphFeatures.EM, paint)
        buffer.rewind()
        bitmap.copyPixelsToBuffer(buffer)
        val rowBytes = bitmap.rowBytes
        return FloatArray(size * size) { i -> (buffer.get((i / size) * rowBytes + i % size).toInt() and 0xFF) / 255f }
    }
}
