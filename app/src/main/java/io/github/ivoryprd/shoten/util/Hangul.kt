package io.github.ivoryprd.shoten.util

import java.text.Normalizer

/**
 * Taking Hangul syllables apart into letters and putting them together. A syllable is a leading
 * consonant (a silent ㅇ if it starts with a vowel), a vowel and maybe a tail (받침).
 */
object Hangul {
    private const val LEADS = "ㄱㄲㄴㄷㄸㄹㅁㅂㅃㅅㅆㅇㅈㅉㅊㅋㅌㅍㅎ"
    private const val VOWELS = "ㅏㅐㅑㅒㅓㅔㅕㅖㅗㅘㅙㅚㅛㅜㅝㅞㅟㅠㅡㅢㅣ"

    /** The tails, with a space for none at 0. */
    private const val TAILS = " ㄱㄲㄳㄴㄵㄶㄷㄹㄺㄻㄼㄽㄾㄿㅀㅁㅂㅄㅅㅆㅇㅈㅊㅋㅌㅍㅎ"

    private const val FIRST = 0xAC00
    private const val LAST = 0xD7A3

    fun isSyllable(c: Char): Boolean = c.code in FIRST..LAST

    fun isSyllable(cp: Int): Boolean = cp in FIRST..LAST

    /** Syllables and single letters (ㅋㅋ, ㅠㅠ). */
    fun isHangul(cp: Int): Boolean =
        isSyllable(cp) || cp in 0x3131..0x318E || cp in 0x1100..0x11FF || cp in 0xA960..0xA97C || cp in 0xD7B0..0xD7FB

    fun contains(s: CharSequence): Boolean = s.any { isSyllable(it) }

    fun isVowel(letter: Char): Boolean = letter in 'ㅏ'..'ㅣ'

    fun isConsonant(letter: Char): Boolean = letter in 'ㄱ'..'ㅎ'

    fun hasTail(c: Char): Boolean = (c.code - FIRST) % 28 != 0

    /** [s] with every syllable as its letters: 먹다 becomes ㅁㅓㄱㄷㅏ. Other characters stay as they are. */
    fun letters(s: String): String = buildString(s.length * 3) {
        for (c in s) {
            if (!isSyllable(c)) {
                append(c)
                continue
            }
            val i = c.code - FIRST
            append(LEADS[i / (21 * 28)]).append(VOWELS[i / 28 % 21])
            if (i % 28 != 0) append(TAILS[i % 28])
        }
    }

    /**
     * The opposite of [letters]. A consonant starts a syllable if a vowel follows, and is a tail
     * otherwise, so there is only one way to put the letters together.
     */
    fun syllables(letters: String): String = buildString(letters.length) {
        var i = 0
        while (i < letters.length) {
            val lead = LEADS.indexOf(letters[i])
            val vowel = if (i + 1 < letters.length) VOWELS.indexOf(letters[i + 1]) else -1
            if (lead < 0 || vowel < 0) {
                append(letters[i++])
                continue
            }
            i += 2
            var tail = 0
            if (i < letters.length && !(i + 1 < letters.length && isVowel(letters[i + 1]))) {
                tail = TAILS.indexOf(letters[i], 1).coerceAtLeast(0)
                if (tail > 0) i++
            }
            append((FIRST + (lead * 21 + vowel) * 28 + tail).toChar())
        }
    }

    /** [s] with letters stored one by one (as in file names from a Mac) put together as syllables. */
    fun normalize(s: String): String =
        if (s.any { it.code in 0x1100..0x11FF }) Normalizer.normalize(s, Normalizer.Form.NFC) else s
}
