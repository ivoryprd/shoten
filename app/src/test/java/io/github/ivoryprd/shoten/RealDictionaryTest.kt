package io.github.ivoryprd.shoten

import io.github.ivoryprd.shoten.dict.importer.CedictImporter
import io.github.ivoryprd.shoten.dict.importer.YomitanImporter
import io.github.ivoryprd.shoten.lookup.HanjaTable
import io.github.ivoryprd.shoten.lookup.Language
import io.github.ivoryprd.shoten.lookup.LookupEngine
import io.github.ivoryprd.shoten.lookup.LookupResult
import io.github.ivoryprd.shoten.lookup.WordFit
import io.github.ivoryprd.shoten.ocr.CharSuggestions
import io.github.ivoryprd.shoten.reverse.WordFrequencies
import io.github.ivoryprd.shoten.testing.MemoryDictionary
import io.github.ivoryprd.shoten.testing.MemoryMeanings
import io.github.ivoryprd.shoten.testing.MemoryTermSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.BeforeClass
import org.junit.Test
import java.io.File

/**
 * Lookups against the real Jitendex, CC-CEDICT and KRDICT downloads. Skipped unless the environment
 * variable SHOTEN_TEST_DATA points to a directory containing jitendex-yomitan.zip, cedict.zip
 * and/or krdict.zip.
 */
class RealDictionaryTest {
    companion object {
        private var jitendex: MemoryDictionary? = null
        private var cedict: MemoryDictionary? = null
        private var krdict: MemoryDictionary? = null
        private val hanja by lazy { HanjaTable { File("src/main/assets/hanja.txt").inputStream() } }

        @BeforeClass
        @JvmStatic
        fun load() {
            val dir = System.getenv("SHOTEN_TEST_DATA")?.let(::File) ?: return
            File(dir, "jitendex-yomitan.zip").takeIf { it.exists() }?.let { file ->
                jitendex = MemoryDictionary("jitendex", 0).also { YomitanImporter.import(file, it) }
            }
            File(dir, "cedict.zip").takeIf { it.exists() }?.let { file ->
                cedict = MemoryDictionary("cedict", 1).also { CedictImporter.import(file, it) }
            }
            File(dir, "krdict.zip").takeIf { it.exists() }?.let { file ->
                krdict = MemoryDictionary("krdict", 2).also { YomitanImporter.import(file, it) }
            }
        }
    }

    private fun ja(text: String): LookupResult {
        val dict = jitendex
        assumeTrue("Jitendex not available", dict != null)
        return LookupEngine(MemoryTermSource(listOf(dict!!))).lookup(text, Language.JAPANESE)
    }

    private fun zh(text: String): LookupResult {
        val dict = cedict
        assumeTrue("CC-CEDICT not available", dict != null)
        return LookupEngine(MemoryTermSource(listOf(dict!!))).lookup(text, Language.CHINESE)
    }

    /** Looks up the text at the character after the | in it. */
    private fun ko(text: String): LookupResult {
        val dict = krdict
        assumeTrue("KRDICT not available", dict != null)
        val at = text.indexOf('|')
        return LookupEngine(MemoryTermSource(listOf(dict!!)), hanja).lookup(text.replace("|", ""), Language.KOREAN, at = at.coerceAtLeast(0))
    }

    /** Asserts what is found first for each English text. */
    private fun assertMeanings(dict: MemoryDictionary?, vararg expected: Pair<String, String>) {
        assumeTrue("Dictionary not available", dict != null)
        val engine = LookupEngine(MemoryTermSource(listOf(dict!!)), null, MemoryMeanings.source(MemoryMeanings(dict)))
        val found = expected.map { (english, _) -> english to engine.lookupMeaning(english, dict.language).groups.map { it.expression } }
        assertEquals(expected.toList(), found.map { (english, words) -> english to words.firstOrNull() })
    }

    private fun assertTop(result: LookupResult, expression: String, reading: String? = null, length: Int? = null) {
        val top = result.groups.firstOrNull()
        val summary = result.groups.take(5).map { "${it.expression}[${it.reading}] ${it.sourceLength} ${it.reasons}" }
        assertTrue("expected $expression for '${result.text}', got $summary", top != null && top.expression == expression)
        if (reading != null) assertEquals("reading for ${result.text}: $summary", reading, top!!.reading)
        if (length != null) assertEquals("length for ${result.text}: $summary", length, top!!.sourceLength)
    }

    @Test
    fun jitendexMetadata() {
        val meta = jitendex.also { assumeTrue(it != null) }!!.metadata!!
        assertEquals(Language.JAPANESE, meta.sourceLanguage)
        assertTrue(meta.isUpdatable)
        assertTrue(meta.title.startsWith("Jitendex"))
        assertTrue(jitendex!!.terms.size > 300_000)
        assertTrue(jitendex!!.styles!!.contains("data-sc-content"))
        assertTrue(jitendex!!.media.isNotEmpty())
    }

    @Test
    fun japaneseSentences() {
        assertTop(ja("食べさせられなかった"), "食べる", "たべる", 10)
        val ikanakereba = ja("行かなければならない")
        assertTop(ikanakereba, "行く", "いく", 6)
        assertEquals(listOf("negative", "-ba"), ikanakereba.groups[0].reasons)
        assertTop(ja("なければならない"), "なければならない")
        assertTop(ja("読んでいます"), "読む", "よむ", 6)
        // Jitendex has its own entry for 見られる, which needs fewer transformations than 見る.
        val mirareteiru = ja("見られている")
        assertTop(mirareteiru, "見られる", length = 6)
        assertEquals("見る", mirareteiru.groups[1].expression)
        assertEquals(listOf("passive/potential", "progressive"), mirareteiru.groups[1].reasons)
        assertTop(ja("美味しかった"), "美味しい", length = 6)
        assertTop(ja("コーヒーを飲みたい"), "コーヒー", length = 4)
        assertTop(ja("飲みたい"), "飲む", length = 4)
        assertTop(ja("してしまった"), "する", length = 6)
        assertTop(ja("わからない"), "分かる", "わかる", 5)
        assertTop(ja("勉強しています"), "勉強")
        assertTop(ja("いらっしゃいませ"), "いらっしゃいませ")
        assertTop(ja("喰べた"), "食べる", "たべる", 3)
        assertTop(ja("きれいな花"), "綺麗", "きれい")
        assertTop(ja("東京都に住んでいる"), "東京都")
        assertTop(ja("住んでいる"), "住む", length = 5)
        assertTop(ja("来なかった"), "来る", length = 5)
        // Kana-only text matches the kanji headword through its reading.
        val arigatou = ja("ありがとうございました")
        assertEquals("ありがとうございました", arigatou.groups[0].reading)
        assertEquals(11, arigatou.groups[0].sourceLength)
    }

    @Test
    fun japaneseByMeaning() = assertMeanings(
        jitendex,
        "cat" to "猫", "to eat" to "食べる", "went" to "行く", "children" to "子供", "bought" to "買う", "beautiful" to "美しい", "expensive" to "高い",
        "give up" to "諦める", "look for" to "探す", "post office" to "郵便局", "washing machine" to "洗濯機", "weather" to "天気", "colour" to "色",
        "library" to "図書館", "newspaper" to "新聞", "tomorrow" to "明日", "umbrella" to "傘",
    )

    @Test
    fun chineseByMeaning() = assertMeanings(
        cedict,
        "cat" to "猫", "to eat" to "吃", "went" to "去", "to drink" to "喝", "bought" to "买", "expensive" to "贵", "give up" to "放弃", "post office" to "邮局",
        "washing machine" to "洗衣机", "weather" to "天气", "traffic lights" to "红绿灯", "library" to "图书馆", "happy" to "快乐", "tomorrow" to "明天", "umbrella" to "伞",
    )

    @Test
    fun koreanByMeaning() = assertMeanings(
        krdict,
        "cat" to "고양이", "water" to "물", "to eat" to "먹다", "went" to "가다", "bought" to "사다", "beautiful" to "아름답다", "expensive" to "비싸다", "look for" to "찾다",
        "post office" to "우체국", "washing machine" to "세탁기", "weather" to "날씨", "library" to "도서관", "to be hungry" to "고프다", "quickly" to "빨리", "umbrella" to "우산",
    )

    @Test
    fun ocrQuirks() {
        assertTop(ja("コ一ヒ一"), "コーヒー", length = 4)
        assertTop(ja("ﾃﾞｰﾀ"), "データ", length = 3)
    }

    /** What is suggested first for the characters in brackets, of look-alikes of theirs (the likest first), and if it makes a word. */
    private fun assertCorrected(dict: MemoryDictionary?, vararg expected: Triple<String, String, Pair<String, Boolean>>) {
        assumeTrue("Dictionary not available", dict != null)
        val fit = WordFit(MemoryTermSource(listOf(dict!!)), WordFrequencies { File("src/main/assets/$it").inputStream() })
        val found = expected.map { (text, alike, _) ->
            val at = text.indexOf('[')
            val candidates = alike.mapIndexed { i, c -> CharSuggestions.Likeness(c.toString(), 0.95f - 0.01f * i) }
            fit.rank(candidates, text.filter { it !in "[]" }, at, text.indexOf(']') - at - 1, dict.language).first().let { it.char to it.makesWord }
        }
        assertEquals(expected.map { it.first to it.third }, expected.map { it.first }.zip(found))
    }

    @Test
    fun correctedJapanese() = assertCorrected(
        jitendex,
        Triple("私は[末]来が見える", "木未米本", "未" to true),
        Triple("あの高[佼]生は", "絞狡交校", "校" to true),
        Triple("食[ぺ]られなかった", "へベべ", "べ" to true),
        Triple("東京[ダ]ワーの夜", "ヌクケタ", "タ" to true),
        Triple("本[ほ]読まない", "ぼはばま", "は" to false),
        Triple("カフェでコーヒ[一]を飲んだ", "―二ー", "ー" to true),
    )

    @Test
    fun correctedChinese() = assertCorrected(
        cedict,
        Triple("我们需要一个洋细的计[刘]。", "刻则划", "划" to true),
        Triple("周[未]我在家玩", "来木末", "末" to true),
        Triple("我們去公[圍]吧", "圓國園", "園" to true),
    )

    @Test
    fun correctedKorean() = assertCorrected(
        krdict,
        Triple("오늘 [달]씨가 정말 좋네요", "탈남날", "날" to true),
        Triple("친구를 만[냤]어요", "낫냈났", "났" to true),
        Triple("학[고]에서", "그코교", "교" to true),
        Triple("밥을 [멱]었다", "먁덕먹", "먹" to true),
        // Words by themselves, and rare forms by chance, aren't highlighted.
        Triple("[고]에서", "꼬코", "코" to false),
        Triple("[걺]에서", "겲깖", "깖" to false),
    )

    @Test
    fun koreanSentences() {
        val school = ko("학교|에서 친구를 만났어요")
        assertTop(school, "학교", length = 4)
        assertEquals("學校", school.groups[0].alt)
        assertEquals(listOf("學", "校"), school.hanja.map { it.character })
        val met = ko("학교에서 친구를 만|났어요")
        assertTop(met, "만나다", length = 4)
        assertEquals(9, met.matchStart)
        assertTop(ko("날씨가 추|워서"), "춥다", length = 3)
        assertTop(ko("음악을 들|으면서"), "듣다", length = 4)
        assertTop(ko("이름을 몰|랐는데요"), "모르다", length = 5)
        assertTop(ko("집을 지|었습니다"), "짓다", length = 5)
        assertTop(ko("밥을 먹|이셨겠지만"), "먹이다", length = 6)
        val pretty = ko("예|뻐졌네")
        assertTop(pretty, "예쁘다", length = 4)
        assertEquals(listOf("become", "past", "-네 exclamation"), pretty.groups[0].reasons)
        assertEquals("passive", ko("글자가 만들|어졌다").groups[0].reasons.first())
        assertTop(ko("공부|했습니다"), "공부하다")
        assertTop(ko("이|것은"), "이것")
        // A word split by a line break.
        val library = ko("국립 도서\n|관에서")
        assertTop(library, "도서관")
        assertEquals(3, library.matchStart)
        // Hanja words are found by their hanja too.
        assertTop(ko("|學校에서"), "學校", "학교")
    }

    @Test
    fun koreanMetadata() {
        val dict = krdict.also { assumeTrue(it != null) }!!
        assertEquals(Language.KOREAN, dict.metadata!!.sourceLanguage)
        assertEquals("KRDICT EN", dict.metadata!!.title)
        assertTrue(dict.terms.size > 80_000)
        assertTrue(dict.terms.count { it.alt != null } > 25_000)
    }

    @Test
    fun chineseSimplifiedAndTraditional() {
        val simplified = zh("中国人很好")
        assertTop(simplified, "中国人", length = 3)
        assertEquals("中國人", simplified.groups[0].alt)
        val traditional = zh("傳統文化")
        assertTop(traditional, "傳統", length = 2)
        assertEquals("传统", traditional.groups[0].alt)
        val r = zh("图书馆在哪里")
        assertTop(r, "图书馆", length = 3)
        assertEquals("圖書館", r.groups[0].alt)
        assertTrue(zh("了").groups.size >= 2)
    }
}
