package io.github.ivoryprd.shoten.lookup

import io.github.ivoryprd.shoten.ocr.CharSuggestions
import io.github.ivoryprd.shoten.reverse.WordFrequencies
import io.github.ivoryprd.shoten.testing.MemoryDictionary
import io.github.ivoryprd.shoten.testing.MemoryTermSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WordFitTest {
    private fun dictionary(language: Language, vararg terms: String) = MemoryDictionary(language.code).also { d ->
        d.language = language
        for (t in terms) {
            val f = t.split(' ')
            d.term(f[0], f.getOrElse(1) { "" }, null, if (language == Language.KOREAN) "★★★" else "", f.getOrElse(2) { "" }, 0, "[]", null, "")
        }
    }

    private val japanese = MemoryTermSource(
        listOf(
            dictionary(
                Language.JAPANESE, "未来 みらい", "末 まつ", "未 み", "来 らい", "高校生 こうこうせい", "生 せい", "食べる たべる v1", "私 わたし", "は は", "ほ ほ",
                "本 ほん", "猫 ねこ", "後 ご", "午後 ごご", "千 せん", "干 かん", "年 とし", "が が", "を を", "読む よむ v5", "千年 せんねん", "干年 ひねん",
            ),
        ),
    )

    /** The commonest words, and rarer ones on the lines below. */
    private val frequencies = WordFrequencies { path ->
        (if ("ja" in path) "は が を\n私 本 食べる 読む\n未来 高校生 午後 千年 猫\n来 年 生 千 後 ねこ" else "我 的 在\n公园 公司 未来 未來\n周末 公 园").byteInputStream()
    }

    /** What is suggested for the character of [text] in brackets, of [candidates] that look the less like it the further back they are. */
    private fun rank(source: TermSource, text: String, language: Language, vararg candidates: String): List<WordFit.Suggestion> {
        val at = text.indexOf('[')
        val list = candidates.mapIndexed { i, c -> CharSuggestions.Likeness(c, 0.9f - 0.01f * i) }
        return WordFit(source, frequencies).rank(list, text.replace("[", "").replace("]", ""), at, text.indexOf(']') - at - 1, language)
    }

    private fun assertFirst(expected: String, list: List<WordFit.Suggestion>, makesWord: Boolean = true) {
        assertEquals(expected, list.first().char)
        assertEquals(makesWord, list.first().makesWord)
    }

    @Test
    fun wordsWithTheCharacterComeFirst() {
        // At the start of the word, in the middle and at the end, whatever is around it.
        assertFirst("未", rank(japanese, "私は[末]来が", Language.JAPANESE, "木", "本", "未"))
        assertFirst("校", rank(japanese, "私は高[佼]生が", Language.JAPANESE, "絞", "狡", "校"))
        assertFirst("後", rank(japanese, "午[俊]", Language.JAPANESE, "役", "後"))
        // All candidates stay, those that make no word marked as such.
        val list = rank(japanese, "私は[末]来が", Language.JAPANESE, "木", "本", "未")
        assertEquals(setOf("木", "本", "未"), list.map { it.char }.toSet())
        assertEquals(listOf("未"), list.filter { it.makesWord }.map { it.char })
    }

    @Test
    fun wordsInOtherForms() {
        assertFirst("べ", rank(japanese, "私は食[ぺ]させられた", Language.JAPANESE, "へ", "ぺ", "べ"))
        assertFirst("ん", rank(japanese, "本を読[人]だ", Language.JAPANESE, "入", "ん"))
        // Written as it is read, also in katakana.
        assertFirst("ね", rank(japanese, "[れ]こが", Language.JAPANESE, "わ", "ね"))
        assertFirst("ネ", rank(japanese, "[ホ]コが", Language.JAPANESE, "木", "ネ"))
    }

    @Test
    fun theCommonerWordComesFirst() = assertFirst("千", rank(japanese, "[于]年", Language.JAPANESE, "干", "千"))

    @Test
    fun charactersThatAreWordsThemselves() {
        assertFirst("は", rank(japanese, "私[ば]食べる", Language.JAPANESE, "ほ", "は"), makesWord = false)
    }

    @Test
    fun wordsEndAtPunctuation() {
        val list = rank(japanese, "未。[米]", Language.JAPANESE, "木", "来")
        assertTrue(list.none { it.makesWord })
    }

    @Test
    fun oneSearchForAllCandidates() {
        val before = japanese.queriedKeyCounts.size
        rank(japanese, "私は高[佼]生が", Language.JAPANESE, "絞", "狡", "校", "木", "本", "未")
        // One for what can be read and one for what can't.
        assertEquals(2, japanese.queriedKeyCounts.size - before)
    }

    @Test
    fun withoutDictionariesTheMostAlikeComesFirst() {
        val list = rank(MemoryTermSource(emptyList()), "私は[末]来が", Language.JAPANESE, "木", "本", "未")
        assertEquals(listOf("木", "本", "未"), list.map { it.char })
        assertTrue(list.none { it.makesWord })
        assertTrue(rank(japanese, "[末]来", Language.JAPANESE).isEmpty())
    }

    @Test
    fun chinese() {
        val source = MemoryTermSource(listOf(dictionary(Language.CHINESE, "我 wo3", "在 zai4", "公园 gong1yuan2", "公司 gong1si1", "公 gong1", "因 yin1", "周末 zhou1mo4")))
        assertFirst("园", rank(source, "我在公[囚]", Language.CHINESE, "因", "国", "园"))
        assertFirst("末", rank(source, "周[未]我在", Language.CHINESE, "来", "末"))
    }

    @Test
    fun korean() {
        val source = MemoryTermSource(listOf(dictionary(Language.KOREAN, "날씨", "학교", "고등학교", "고", "등", "가다  v")))
        assertFirst("날", rank(source, "[달]씨가 좋네요", Language.KOREAN, "탈", "날"))
        assertFirst("교", rank(source, "학[고]에서", Language.KOREAN, "그", "교"))
        // Also in a word that wraps in the middle.
        assertFirst("학", rank(source, "고등[확]\n교에서", Language.KOREAN, "혁", "학"))
    }
}
