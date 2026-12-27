package io.github.ivoryprd.shoten.ocr

import io.github.ivoryprd.shoten.util.Cjk
import io.github.ivoryprd.shoten.util.Hangul
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** An axis-aligned box in image coordinates. */
data class Box(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width get() = right - left
    val height get() = bottom - top
    val centerX get() = (left + right) / 2
    val centerY get() = (top + bottom) / 2

    fun contains(x: Float, y: Float, slop: Float = 0f) =
        x >= left - slop && x <= right + slop && y >= top - slop && y <= bottom + slop

    fun union(other: Box) = Box(min(left, other.left), min(top, other.top), max(right, other.right), max(bottom, other.bottom))

    /** This box limited to [other], or this box if they don't overlap. */
    fun clampTo(other: Box): Box {
        val clamped = Box(max(left, other.left), max(top, other.top), min(right, other.right), min(bottom, other.bottom))
        return if (clamped.width > 0f && clamped.height > 0f) clamped else this
    }

    fun distanceTo(x: Float, y: Float): Float {
        val dx = max(0f, max(left - x, x - right))
        val dy = max(0f, max(top - y, y - bottom))
        return hypot(dx, dy)
    }
}

/**
 * One recognized character (usually one code point). [box] is null for inserted spaces;
 * [confidence] is the recognizer's (0..1; 1 where it gives none), [read] the recognizer's own box
 * of it (which [box] corrects), where known.
 */
class OcrChar(val text: String, val box: Box?, val confidence: Float = 1f, val read: Box? = null)

/**
 * A line of text. [box] is the recognizer's box of the line, or else the union of its characters.
 * [forceVertical] makes it a column even if its shape doesn't tell (a single character).
 */
class OcrLine(val chars: List<OcrChar>, lineBox: Box? = null, forceVertical: Boolean = false) {
    val text: String = chars.joinToString("") { it.text }
    val box: Box? = lineBox ?: chars.mapNotNull { it.box }.reduceOrNull { a, b -> a.union(b) }

    /** Whether the characters run top to bottom (vertical Japanese/Chinese text). */
    val vertical: Boolean = forceVertical || run {
        val boxes = chars.mapNotNull { it.box }
        if (boxes.size < 2) {
            val b = boxes.firstOrNull()
            b != null && b.height > b.width * 1.8f && Cjk.codePointCount(text) > 1
        } else {
            abs(boxes.last().centerY - boxes.first().centerY) > abs(boxes.last().centerX - boxes.first().centerX)
        }
    }
}

class OcrBlock(val lines: List<OcrLine>)

data class CharPosition(val block: Int, val line: Int, val char: Int)

/**
 * Text to scan from a tapped character, with the [positions] of its characters in the result
 * and their [offsets] in the text (they can differ: Latin words on separate lines get a space).
 * The tapped character is at [at] in the text: what is before it is the start of its word, in
 * languages with spaces between words.
 */
class ScanText(val text: String, val positions: List<CharPosition>, val offsets: IntArray, val at: Int = 0) {
    /** Positions of the characters in the [length] UTF-16 units of [text] from [start] on. */
    fun positionsCovering(length: Int, start: Int = 0): List<CharPosition> =
        positions.filterIndexed { i, _ -> offsets[i] in start until start + length }
}

class OcrResult(val blocks: List<OcrBlock>, val width: Int, val height: Int) {
    val isEmpty: Boolean get() = blocks.all { b -> b.lines.all { it.text.isBlank() } }

    val fullText: String get() = blocks.joinToString("\n\n") { b -> b.lines.joinToString("\n") { it.text } }

    fun charAt(p: CharPosition): OcrChar? = blocks.getOrNull(p.block)?.lines?.getOrNull(p.line)?.chars?.getOrNull(p.char)

    fun lineAt(p: CharPosition): OcrLine? = blocks.getOrNull(p.block)?.lines?.getOrNull(p.line)

    /**
     * The result with the character at [position] corrected to [text], or removed if [text] is
     * null. The other characters keep their positions, but those after a removed one in its line.
     */
    fun withChar(position: CharPosition, text: String?): OcrResult {
        val line = lineAt(position) ?: return this
        val old = line.chars.getOrNull(position.char) ?: return this
        val chars = line.chars.toMutableList()
        if (text == null) chars.removeAt(position.char) else chars[position.char] = OcrChar(text, old.box)
        val corrected = OcrLine(chars, line.box, forceVertical = line.vertical)
        return OcrResult(
            blocks.mapIndexed { b, block ->
                if (b != position.block) block else OcrBlock(block.lines.mapIndexed { l, it -> if (l == position.line) corrected else it })
            },
            width,
            height,
        )
    }

    private fun lineAt(ref: LineRef): OcrLine? = blocks.getOrNull(ref.block)?.lines?.getOrNull(ref.line)

    /** For every line, the line its text continues on when it wraps (see [TextFlow]). */
    private val successors: Map<LineRef, LineRef> by lazy { TextFlow.successors(blocks) }

    /** The opposite of [successors]. */
    private val predecessors: Map<LineRef, LineRef> by lazy { successors.entries.associate { (line, next) -> next to line } }

    /** The line whose text continues [line]'s text (the next line of a wrapped paragraph), or null. */
    fun nextLine(line: LineRef): LineRef? = successors[line]

    /**
     * Finds the character at (x, y) in image coordinates. Characters within [slop] count as hits;
     * inside a line's box the nearest character is returned.
     */
    fun hitTest(x: Float, y: Float, slop: Float): CharPosition? {
        var best: CharPosition? = null
        var bestDistance = Float.MAX_VALUE
        blocks.forEachIndexed { bi, block ->
            block.lines.forEachIndexed { li, line ->
                val lineBox = line.box ?: return@forEachIndexed
                if (!lineBox.contains(x, y, slop)) return@forEachIndexed
                line.chars.forEachIndexed { ci, ch ->
                    val box = ch.box
                    if (box != null && ch.text.isNotBlank()) {
                        val d = box.distanceTo(x, y)
                        if (d < bestDistance) {
                            bestDistance = d
                            best = CharPosition(bi, li, ci)
                        }
                    }
                }
            }
        }
        return if (bestDistance <= slop) best else null
    }

    /**
     * The text from [start] on, continuing on the next lines where the text wraps (see [nextLine]),
     * limited to [maxChars] characters. Lines are joined without a separator, which suits Chinese
     * and Japanese; Latin words get a space between them.
     *
     * With [words], for languages with spaces between words (Korean), the text is from the start of
     * the word at [start] on and to the end of the last one, and what is before [start] or left of
     * the last word doesn't count towards [maxChars]. Lines are joined with a space, or with a line
     * break if they may wrap in the middle of a word.
     */
    fun scanText(start: CharPosition, maxChars: Int, words: Boolean = false): ScanText {
        val from = if (words) wordStart(start) else start
        var ref = LineRef(from.block, from.line)
        var line = lineAt(ref) ?: return ScanText("", emptyList(), IntArray(0))
        val sb = StringBuilder()
        val positions = ArrayList<CharPosition>()
        val offsets = ArrayList<Int>()
        val visited = hashSetOf(ref)
        var ci = from.char
        var at = if (from == start) 0 else -1
        var count = 0
        fun isInWord() = isWord(line.chars.getOrNull(ci - 1)) && isWord(line.chars.getOrNull(ci))
        while (count < maxChars || words && count < maxChars + MAX_WORD && isInWord()) {
            if (ci >= line.chars.size) {
                val next = successors[ref]?.takeIf { visited.add(it) } ?: break
                val nextLine = lineAt(next) ?: break
                val last = sb.lastOrNull()
                val first = nextLine.text.firstOrNull()
                if (last != null && first != null) {
                    if (words) sb.append(if (hasRoom(ref, next)) ' ' else '\n') else if (isSpaced(last) && isSpaced(first)) sb.append(' ')
                }
                line = nextLine
                ref = next
                ci = 0
                continue
            }
            val ch = line.chars[ci]
            val position = CharPosition(ref.block, ref.line, ci)
            if (position == start) at = sb.length
            offsets.add(sb.length)
            positions.add(position)
            sb.append(ch.text)
            ci++
            if (at >= 0) count++
        }
        return ScanText(sb.toString(), positions, offsets.toIntArray(), at.coerceAtLeast(0))
    }

    /**
     * The text around the character at [position], which is at [ScanText.at] in it: up to [chars]
     * characters before and after it, also on the lines it wraps from and to. With [words], it
     * starts and ends with a word (see [scanText]).
     */
    fun textAround(position: CharPosition, chars: Int, words: Boolean = false): ScanText {
        if (words) return scanText(position, chars, words = true)
        var start = position
        var before = 0
        while (before < chars) {
            start = if (start.char > 0) {
                start.copy(char = start.char - 1)
            } else {
                val previous = predecessors[LineRef(start.block, start.line)] ?: break
                CharPosition(previous.block, previous.line, lineAt(previous)?.chars?.lastIndex?.takeIf { it >= 0 } ?: break)
            }
            before++
        }
        val text = scanText(start, before + 1 + chars)
        val index = text.positions.indexOf(position)
        return if (index < 0) scanText(position, chars) else ScanText(text.text, text.positions, text.offsets, text.offsets[index])
    }

    /** The start of the word that the character at [position] is in, which can be on the line before. */
    private fun wordStart(position: CharPosition): CharPosition {
        if (!isWord(charAt(position))) return position
        var start = position
        repeat(MAX_WORD) {
            val before = if (start.char > 0) {
                start.copy(char = start.char - 1)
            } else {
                val line = LineRef(start.block, start.line)
                val previous = predecessors[line]?.takeIf { !hasRoom(it, line) } ?: return start
                CharPosition(previous.block, previous.line, (lineAt(previous)?.chars?.lastIndex ?: return start))
            }
            if (!isWord(charAt(before))) return start
            start = before
        }
        return start
    }

    /**
     * Whether another syllable would have fitted on [line], whose text continues on the [next] one:
     * then it doesn't wrap in the middle of a word.
     */
    private fun hasRoom(line: LineRef, next: LineRef): Boolean {
        fun end(ref: LineRef) = lineAt(ref)?.let { l -> l.box?.let { if (l.vertical) it.bottom else it.right } }
        val first = lineAt(next)?.chars?.firstOrNull { it.text.isNotBlank() } ?: return false
        // Latin words and numbers don't wrap at any character.
        if (!Hangul.isHangul(first.text.codePointAt(0))) return false
        val size = first.box?.let { if (lineAt(next)?.vertical == true) it.height else it.width } ?: return false
        // The lines of the paragraph reach as far as the longest one.
        val paragraph = generateSequence(line) { predecessors[it] }.take(MAX_LINES) + generateSequence(next) { successors[it] }.take(MAX_LINES)
        return paragraph.mapNotNull(::end).max() - (end(line) ?: return false) > ROOM * size
    }

    companion object {
        private fun isWord(c: OcrChar?) = c != null && c.text.isNotEmpty() && Character.isLetterOrDigit(c.text.codePointAt(0))

        /** How many characters a word can have before the one tapped or after the last one scanned, and a paragraph lines around one. */
        private const val MAX_WORD = 16
        private const val MAX_LINES = 40

        /** How much room, in syllables, a line must have at its end for one more. */
        private const val ROOM = 1.2f

        /**
         * Builds a line from recognized pieces (words/elements), using per-character boxes
         * ([symbols]) where they are plausible and else splitting a piece's box evenly, merging
         * half-width voicing marks, and inserting spaces between Latin or Korean words. [lineBox] is
         * the recognizer's box of the whole line, if known; [confidences], the recognizer's of the
         * characters of [symbols].
         */
        fun buildLine(
            pieces: List<Pair<String, Box?>>,
            symbols: List<List<Pair<String, Box?>>>?,
            lineBox: Box? = null,
            confidences: List<List<Float>>? = null,
        ): OcrLine {
            val chars = ArrayList<OcrChar>()
            pieces.forEachIndexed { index, (text, box) ->
                val pieceSymbols = symbols?.getOrNull(index)?.takeIf { it.isNotEmpty() && it.joinToString("") { s -> s.first } == text }
                val built = box?.takeIf { Cjk.codePoints(text).any(::isFullWidthCjk) }?.let { fitCjkCells(text, it, pieceSymbols) }
                    ?: pieceSymbols?.takeIf { plausible(it, box) }
                        ?.map { (symbol, symbolBox) -> OcrChar(symbol, if (box != null) symbolBox?.clampTo(box) else symbolBox) }
                    ?: splitEvenly(text, box)
                // The recognizer's confidences and boxes of the characters, where they match them.
                val confidence = confidences?.getOrNull(index)?.takeIf { pieceSymbols != null && it.size == built.size }
                val read = pieceSymbols?.takeIf { it.size == built.size }
                val pieceChars = if (confidence == null && read == null) {
                    built
                } else {
                    built.mapIndexed { i, c -> OcrChar(c.text, c.box, confidence?.get(i) ?: c.confidence, read?.get(i)?.second) }
                }
                if (chars.isNotEmpty() && pieceChars.isNotEmpty()) {
                    val prev = chars.last().text.lastOrNull()
                    val next = pieceChars.first().text.firstOrNull()
                    // (Pieces of Korean text are words, with a space between them whatever is next to it.)
                    if (prev != null && next != null && (isSpaced(prev) && isSpaced(next) || Hangul.isHangul(prev.code) || Hangul.isHangul(next.code))) {
                        chars.add(OcrChar(" ", null))
                    }
                }
                chars.addAll(pieceChars)
            }
            return OcrLine(normalize(chars), lineBox)
        }

        /**
         * The indices of [chars] but the edges of a box around the text that the recognizer took
         * for "|" at either end of the line (the dark band behind subtitles, say), and the blanks
         * next to them: it is unsure of those. All of them if there are none.
         */
        internal fun unframed(chars: List<OcrChar>): IntRange {
            fun frame(c: OcrChar) = c.text == "|" && c.confidence < FRAME
            var from = 0
            var to = chars.size
            while (from < to && (chars[from].text.isBlank() || frame(chars[from]))) from++
            while (to > from && (chars[to - 1].text.isBlank() || frame(chars[to - 1]))) to--
            // Only blanks at the ends: the line as it is.
            if ((0 until from).none { frame(chars[it]) } && (to until chars.size).none { frame(chars[it]) }) return chars.indices
            return from until to
        }

        /** The recognizer's confidence below which a "|" at either end of a line is taken for a frame. */
        private const val FRAME = 0.3f

        private fun isFullWidthCjk(cp: Int) = Cjk.isHan(cp) || cp in 0x3000..0x30FF || cp in 0x31F0..0x31FF || cp in 0xFF01..0xFF60 ||
            cp in 0xAC00..0xD7A3

        /**
         * Character boxes for a piece of Chinese or Japanese text. ML Kit's boxes of CJK characters
         * are shifted along the line by up to half a character (while the piece's box is accurate),
         * so the characters are fitted into the piece's box instead: full-width characters take one
         * em and half-width ones half an em, and punctuation with its ink at one side of its cell
         * (「。) reaches past the box. ML Kit's widths tell full-width Latin characters from
         * half-width ones (it reports both as ASCII). Korean words are fitted the same way, a syllable
         * taking one em, but have the proportional punctuation of Latin text. Returns null if the
         * text doesn't fit.
         */
        private fun fitCjkCells(text: String, box: Box, symbols: List<Pair<String, Box?>>?): List<OcrChar>? {
            val cps = Cjk.codePoints(text).map { String(Character.toChars(it)) }.toList()
            if (cps.size < 2) return null
            val vertical = box.height > box.width * 1.5f
            val korean = cps.any { Hangul.isHangul(it.codePointAt(0)) }
            val sized = symbols?.takeIf { it.size == cps.size }
            val widths = sized?.map { (_, b) -> b?.let { if (vertical) it.height else it.width } }
            // How far each character is from the next: the width of proportional Latin letters
            // (ML Kit's boxes are shifted, but by about as much as their neighbors).
            fun start(b: Box) = if (vertical) b.top else b.left
            val pitches = sized?.mapIndexed { i, (_, b) ->
                val next = sized.getOrNull(i + 1)?.second
                if (b == null) null else if (next != null && start(next) > start(b)) start(next) - start(b) else widths?.get(i)
            }
            // ML Kit's first and last boxes are the least accurate; take the typical width from the others.
            // Leaving out boxes stretched over something not read (an emoji next to the character).
            val middle = widths?.let { w ->
                w.indices.filter { it != 0 && it != w.lastIndex && isFullWidthCjk(cps[it].codePointAt(0)) }.mapNotNull { w[it] }.sorted()
            }.orEmpty()
            val low = middle.getOrNull(middle.size * 3 / 10)
            val typical = low?.let { l -> middle.filter { it <= STRETCHED * l }.let { it[it.size / 2] } }
            // (ML Kit's first and last boxes are often too wide anyway.)
            val stretched = typical != null && widths.orEmpty().withIndex().any { (i, w) ->
                w != null && w > typical * if (i == 0 || i == cps.lastIndex) 1.8f else STRETCHED
            }
            val judged = BooleanArray(cps.size)
            // The widths in pixels of the half-width characters measured by ML Kit (NaN for others).
            val measured = FloatArray(cps.size) { Float.NaN }
            val weights = FloatArray(cps.size) { i ->
                val cp = cps[i].codePointAt(0)
                val w = widths?.getOrNull(i)
                when {
                    cp in 0xFF61..0xFF9F -> 0.5f
                    // Not ¥, …, “ and the like: in CJK text they can be as wide as Latin letters.
                    isFullWidthCjk(cp) -> 1f
                    typical != null && w != null && i != 0 && i != cps.lastIndex -> {
                        judged[i] = true
                        if (w >= typical * 0.75f) {
                            1f
                        } else {
                            pitches?.get(i)?.let { measured[i] = it }
                            latinWidth(pitches?.get(i), typical)
                        }
                    }
                    korean -> koreanWidth(cps[i])
                    Character.isLetterOrDigit(cp) -> 0.5f
                    else -> 1f // Punctuation in CJK text is usually full width.
                }
            }
            // A Latin letter or digit at either end is as wide as its neighbor in the same run, and
            // Latin punctuation there (the . of a URL split at it) half width at most.
            for ((end, neighbor) in listOf(0 to 1, cps.lastIndex to cps.lastIndex - 1)) {
                if (isAsciiAlphanumeric(cps[end]) && isAsciiAlphanumeric(cps[neighbor]) && judged[neighbor]) {
                    weights[end] = weights[neighbor]
                    measured[end] = measured[neighbor]
                }
                if (!korean && isAsciiPunctuation(cps[end]) && isAsciiAlphanumeric(cps[neighbor])) {
                    weights[end] = if (typical != null) latinWidth(widths?.getOrNull(end), typical) else 0.5f
                    widths?.getOrNull(end)?.let { if (typical != null) measured[end] = it }
                }
            }
            // ML Kit's boxes of kana are narrower than their cells, so the typical width can
            // underestimate the em, and Latin letters measured by it come out too wide (by a
            // letter over a long word). The em is rather what the piece leaves to its full-width
            // characters after its Latin letters' widths in pixels.
            if (typical != null) {
                val latin = measured.filter { !it.isNaN() }.sum()
                val blank = (if (measured.first().isNaN()) weights.first() * leadingBlank(cps.first(), korean) else 0f) +
                    (if (measured.last().isNaN()) weights.last() * trailingBlank(cps.last(), korean) else 0f)
                val full = weights.indices.filter { measured[it].isNaN() }.sumOf { weights[it].toDouble() }.toFloat() - blank
                val em = ((if (vertical) box.height else box.width) - latin) / full
                // Only wider: where a Latin word meets CJK text, its last letter's width takes up
                // ML Kit's shift and comes out too wide.
                // Not if the piece takes up room that isn't its characters' (an emoji in it).
                if (!stretched && latin > 0f && full >= 1.5f && em in typical..typical * 1.5f) {
                    for (i in weights.indices) if (!measured[i].isNaN()) weights[i] = latinWidth(measured[i], em)
                }
            }
            val lead = weights.first() * leadingBlank(cps.first(), korean)
            val trail = weights.last() * trailingBlank(cps.last(), korean)
            val units = weights.sum() - lead - trail
            if (units <= 0f) return null
            val em = (if (vertical) box.height else box.width) / units
            var position = (if (vertical) box.top else box.left) - lead * em
            return cps.mapIndexed { i, s ->
                val start = position
                position += weights[i] * em
                val cell = if (vertical) Box(box.left, start, box.right, position) else Box(start, box.top, position, box.bottom)
                OcrChar(s, cell.clampTo(box))
            }
        }

        /** The width of a half-width character [pitch] from the next, in [typical] widths of full-width ones. */
        private fun latinWidth(pitch: Float?, typical: Float): Float =
            if (pitch == null) 0.5f else (pitch / typical).coerceIn(0.2f, 0.75f)

        private fun isAsciiAlphanumeric(s: String) = s.length == 1 && s[0].code < 0x80 && s[0].isLetterOrDigit()

        private fun isAsciiPunctuation(s: String) = s.length == 1 && s[0].code in 0x21..0x7E && !s[0].isLetterOrDigit()

        /** The width of a character in Korean text that isn't Hangul, in widths of a syllable. */
        private fun koreanWidth(s: String): Float = when (s.codePointAt(0)) {
            '.'.code, ','.code, ':'.code, ';'.code, '\''.code, '!'.code, '|'.code, '·'.code, '‘'.code, '’'.code -> 0.32f
            '('.code, ')'.code, '['.code, ']'.code, '-'.code, '/'.code, '*'.code, 'i'.code, 'l'.code, 'I'.code -> 0.38f
            '"'.code, '“'.code, '”'.code, '?'.code -> 0.5f
            '…'.code, '%'.code, '@'.code -> 1f
            else -> if (s.codePointAt(0) < 0x2E80) 0.6f else 1f
        }

        /** The empty part of a character's cell before its ink, in em. */
        private fun leadingBlank(s: String, korean: Boolean): Float = if (s in OPENING && !(korean && s[0].code < 0x2E80)) 0.6f else 0f

        /** The empty part of a character's cell after its ink, in em. */
        private fun trailingBlank(s: String, korean: Boolean): Float = when {
            korean && s[0].code < 0x2E80 -> 0f
            s in CLOSING -> 0.65f
            s in CENTERED -> 0.3f
            else -> 0f
        }

        /** How much wider than the typical one a character's box is when it stretches over something not read. */
        private const val STRETCHED = 1.4f

        private val OPENING = "「『（【〈《〔［｛〘〖([{".map { it.toString() }.toSet()
        private val CLOSING = "。、，．」』）】〉》〕］｝〙〗.,)]}".map { it.toString() }.toSet()
        private val CENTERED = "？！：；?!:;".map { it.toString() }.toSet()

        /** Latin letters, digits and punctuation, which have spaces between words (unlike CJK text). */
        private fun isSpaced(c: Char) = !c.isWhitespace() && !Cjk.isJapanese(c.code) && c.code < 0x2E80

        /**
         * Whether per-character boxes look right: all present and non-empty, centered inside the
         * piece's box and in reading order. Otherwise splitting the piece's box evenly is better.
         */
        private fun plausible(symbols: List<Pair<String, Box?>>, piece: Box?): Boolean {
            val boxes = symbols.map { it.second ?: return false }
            if (boxes.any { it.width <= 0f || it.height <= 0f }) return false
            if (piece == null) return true
            val tolerance = min(piece.width, piece.height) * 0.25f
            if (boxes.any { !piece.contains(it.centerX, it.centerY, tolerance) }) return false
            val vertical = piece.height > piece.width * 1.5f
            return boxes.zipWithNext().all { (a, b) ->
                if (vertical) b.centerY >= a.centerY - tolerance else b.centerX >= a.centerX - tolerance
            }
        }

        private fun splitEvenly(text: String, box: Box?): List<OcrChar> {
            val cps = Cjk.codePoints(text).map { String(Character.toChars(it)) }.toList()
            if (box == null || cps.size <= 1) return cps.map { OcrChar(it, box) }
            val vertical = box.height > box.width * 1.5f
            return cps.mapIndexed { i, s ->
                val f0 = i.toFloat() / cps.size
                val f1 = (i + 1).toFloat() / cps.size
                val b = if (vertical) {
                    Box(box.left, box.top + box.height * f0, box.right, box.top + box.height * f1)
                } else {
                    Box(box.left + box.width * f0, box.top, box.left + box.width * f1, box.bottom)
                }
                OcrChar(s, b)
            }
        }

        /** Converts half-width katakana to full width, merges separate voicing marks and corrects typical misreadings. */
        private fun normalize(chars: List<OcrChar>): List<OcrChar> {
            val out = ArrayList<OcrChar>(chars.size)
            for (ch in chars) {
                val text = ch.text
                if (text.length == 1 && Cjk.isVoicingMark(text[0]) && out.isNotEmpty()) {
                    val prev = out.last()
                    val combined = prev.text.singleOrNull()?.let { Cjk.combineVoicing(it, text[0]) }
                    if (combined != null) {
                        val box = if (prev.box != null && ch.box != null) prev.box.union(ch.box) else prev.box ?: ch.box
                        val read = if (prev.read != null && ch.read != null) prev.read.union(ch.read) else prev.read ?: ch.read
                        out[out.size - 1] = OcrChar(combined.toString(), box, min(prev.confidence, ch.confidence), read)
                        continue
                    }
                }
                out.add(if (text.length == 1) OcrChar(Cjk.halfWidthKanaToFull(text[0]).toString(), ch.box, ch.confidence, ch.read) else ch)
            }
            return fixNi(fixHe(out))
        }

        /**
         * へ, べ and ぺ look the same in hiragana and katakana, so the recognizer's choice is a
         * guess: they are made hiragana between hiragana (べんきょう, not ベんきょう) and katakana
         * between katakana. Next to anything else, they stay as read.
         */
        internal fun fixHe(chars: List<OcrChar>): List<OcrChar> = chars.mapIndexed { i, c ->
            val other = HE[c.text] ?: return@mapIndexed c
            val neighbors = listOfNotNull(chars.getOrNull(i - 1), chars.getOrNull(i + 1)).mapNotNull { it.text.singleOrNull() }
            val hiragana = neighbors.count { Cjk.isHiragana(it.code) }
            val katakana = neighbors.count { Cjk.isKatakana(it.code) || it == 'ー' }
            val toHiragana = Cjk.isKatakana(c.text[0].code)
            if ((toHiragana && hiragana > 0 && katakana == 0) || (!toHiragana && katakana > 0 && hiragana == 0)) OcrChar(other, c.box, c.confidence, c.read) else c
        }

        /**
         * In heavy fonts, the Korean recognizer can read the last stroke of 니 and other syllables that
         * end in ㅣ once more as a Latin letter (있습니I다), or 니 itself as L or LI (입LI다).
         */
        internal fun fixNi(chars: List<OcrChar>): List<OcrChar> {
            if (chars.none { it.text == "L" || it.text in STROKES }) return chars
            val out = ArrayList<OcrChar>(chars.size)
            chars.forEachIndexed { i, c ->
                // The syllable before, and the last of its letters.
                val prev = out.lastOrNull()?.takeIf { Hangul.contains(it.text) }
                val last = prev?.let { Hangul.letters(it.text).last() }
                val after = chars.getOrNull(i + 1)?.text
                val rest = if (after in STROKES) chars.getOrNull(i + 2)?.text else after
                if (prev != null && c.text in STROKES && last == 'ㅣ' && after != null && Hangul.contains(after)) {
                    val box = if (prev.box != null && c.box != null) prev.box.union(c.box) else prev.box ?: c.box
                    val read = if (prev.read != null && c.read != null) prev.read.union(c.read) else prev.read ?: c.read
                    out[out.size - 1] = OcrChar(prev.text, box, prev.confidence, read)
                } else if (c.text == "L" && last == 'ㅂ' && (rest == "다" || rest == "까")) {
                    out += OcrChar("니", c.box, c.confidence, c.read)
                } else {
                    out += c
                }
            }
            return out
        }

        private val STROKES = setOf("I", "l", "|")

        private val HE = mapOf("へ" to "ヘ", "べ" to "ベ", "ぺ" to "ペ", "ヘ" to "へ", "ベ" to "べ", "ペ" to "ぺ")
    }
}
