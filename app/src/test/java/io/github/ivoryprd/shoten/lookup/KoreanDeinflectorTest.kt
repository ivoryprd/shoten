package io.github.ivoryprd.shoten.lookup

import io.github.ivoryprd.shoten.lookup.KoreanDeinflector.ADJECTIVE
import io.github.ivoryprd.shoten.lookup.KoreanDeinflector.COPULA
import io.github.ivoryprd.shoten.lookup.KoreanDeinflector.NOUN
import io.github.ivoryprd.shoten.lookup.KoreanDeinflector.VERB
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KoreanDeinflectorTest {
    private fun find(text: String, base: String, cls: Int): Deinflection? =
        KoreanDeinflector.deinflect(text).filter { it.text == base && it.conditions and cls != 0 }.minByOrNull { it.cost }

    /** Checks pairs like "먹었어요 먹다", separated by commas. */
    private fun assertAll(cls: Int, pairs: String) {
        val wrong = pairs.split(',').map { it.trim().split(' ') }.filter { (text, base) -> find(text.replace('_', ' '), base, cls) == null }
        assertTrue("not found: ${wrong.map { (text, base) -> "$text → $base (got ${KoreanDeinflector.deinflect(text).map { it.text }})" }}", wrong.isEmpty())
    }

    private fun assertReasons(text: String, base: String, cls: Int, vararg reasons: String) =
        assertEquals("reasons for $text", reasons.toList(), find(text, base, cls)?.reasons)

    @Test
    fun originalTextComesFirst() {
        assertEquals(Deinflection("학교", 0, emptyList()), KoreanDeinflector.deinflect("학교").first())
        assertEquals(emptyList<Deinflection>(), KoreanDeinflector.deinflect(""))
        assertEquals(1, KoreanDeinflector.deinflect("ㅋㅋㅋ").size)
        assertEquals(1, KoreanDeinflector.deinflect("OK").size)
    }

    @Test
    fun takesParticlesOff() {
        assertAll(NOUN, "학교에서는 학교, 사람들이 사람, 친구한테 친구, 집으로 집, 서울로 서울, 책을 책, 물과 물, 의사와 의사, 저희에게는 저희, 선생님께서 선생")
        assertAll(NOUN, "난 나, 뭘 뭐, 그게 그것, 누구세요 누구, 학생이에요 학생, 의사예요 의사, 학생입니다 학생, 의사였어요 의사")
        assertReasons("학교에서는", "학교", NOUN, "에서 at, from", "은/는 topic")
        // The particle has to fit: 이 follows a consonant and 가 a vowel.
        assertNull(find("학교이", "학교", NOUN))
        assertNull(find("책가", "책", NOUN))
        assertNull(find("책로", "책", NOUN))
    }

    @Test
    fun takesEndingsOff() {
        assertAll(VERB, "먹어요 먹다, 먹었습니다 먹다, 가요 가다, 갑니다 가다, 갔어요 가다, 마셔요 마시다, 배워서 배우다, 봐요 보다, 돼요 되다, 하여 하다, 했다 하다")
        assertAll(VERB, "먹는 먹다, 먹은 먹다, 먹을 먹다, 가던 가다, 가면 가다, 먹으면 먹다, 먹고 먹다, 먹지만 먹다, 먹으려고 먹다, 가자 가다, 먹어라 먹다, 먹기 먹다")
        assertAll(ADJECTIVE, "예쁜 예쁘다, 예뻐요 예쁘다, 작은 작다, 작아서 작다, 크게 크다, 커요 크다, 좋네요 좋다, 있는 있다, 없어서 없다")
        assertReasons("먹었어요", "먹다", VERB, "past", "polite")
        assertReasons("드리겠습니다", "드리다", VERB, "-겠- will, would", "formal")
        assertReasons("가셨어요", "가다", VERB, "honorific", "past", "polite")
    }

    @Test
    fun restoresIrregularStems() {
        // ㄷ, ㅂ, ㅅ, ㅎ, ㄹ, 르, 러, 으 and 우.
        assertAll(VERB, "들어요 듣다, 걸었어요 걷다, 물으면 묻다, 도와주세요 돕다, 구웠어요 굽다, 지었어요 짓다, 나으면 낫다")
        assertAll(ADJECTIVE, "더워요 덥다, 추운 춥다, 아름다운 아름답다, 빨개요 빨갛다, 그런 그렇다, 하얀 하얗다, 어때요 어떻다, 푸르러 푸르다, 바빠서 바쁘다")
        assertAll(VERB, "사는 살다, 압니다 알다, 만드세요 만들다, 몰라요 모르다, 불렀어요 부르다, 써요 쓰다, 모아서 모으다, 퍼 푸다")
        // And the regular ones that look the same.
        assertAll(VERB, "들어요 들다, 입어요 입다, 웃어요 웃다, 닫아요 닫다, 따라서 따르다")
        assertAll(ADJECTIVE, "좋아요 좋다")
    }

    @Test
    fun takesHelperVerbsOff() {
        assertAll(VERB, "먹고_있어요 먹다, 먹고있어요 먹다, 할_수_있어요 하다, 할수있어요 하다, 가고_싶었어요 가다, 해_주세요 하다, 먹어_봤어요 먹다, 가야_해요 가다")
        assertAll(VERB, "하지_않았어요 하다, 먹지_마세요 먹다, 못했어요 못하다, 가_버렸다 가다, 할_것_같아요 하다, 먹을_거예요 먹다")
        assertReasons("할 수 있어요", "하다", VERB, "can", "polite")
        assertReasons("하지 않았어요", "하다", VERB, "negative", "past", "polite")
        assertReasons("먹고 있었는데", "먹다", VERB, "progressive", "past", "-는데 but, and")
        assertAll(ADJECTIVE, "예쁘지_않아요 예쁘다, 좋아_보여요 좋다, 추워졌어요 춥다")
    }

    @Test
    fun understandsQuotes() {
        assertAll(VERB, "간다고 가다, 먹는다고 먹다, 먹는대요 먹다, 가라고 가다, 가재요 가다, 먹냐고 먹다, 간다는 가다, 간단다 가다")
        assertAll(ADJECTIVE, "좋다고 좋다, 예쁘대요 예쁘다")
        assertAll(NOUN, "학생이라고 학생, 의사래요 의사")
        assertAll(COPULA, "이라고 이다, 이라는 이다")
    }

    @Test
    fun likelyFormsCostLess() {
        fun cost(text: String, base: String, cls: Int) = find(text, base, cls)!!.cost
        // 나는 is "I" (나) rather than "flying" (날다) or "coming out" (나다).
        assertTrue(cost("나는", "나", NOUN) < cost("나는", "날다", VERB))
        assertTrue(cost("가는", "가다", VERB) < cost("가는", "갈다", VERB))
        // Standard spelling before the one that leaves the space out.
        assertTrue(cost("할 수 있어요", "하다", VERB) < cost("할수있어요", "하다", VERB))
        // Readings come out in this order, after the text itself.
        val costs = KoreanDeinflector.deinflect("들어요").drop(1).map { it.cost }
        assertEquals(costs.sorted(), costs)
    }

    @Test
    fun readsTheRulesOfDictionaries() {
        assertEquals(VERB, KoreanDeinflector.conditionsFromRules("v", "먹다"))
        assertEquals(ADJECTIVE, KoreanDeinflector.conditionsFromRules("adj", "작다"))
        assertEquals(VERB or ADJECTIVE, KoreanDeinflector.conditionsFromRules("v adj", "하다"))
        assertEquals(COPULA, KoreanDeinflector.conditionsFromRules("ida", "이다"))
        assertEquals(NOUN, KoreanDeinflector.conditionsFromRules("n", "학교"))
        assertEquals(NOUN, KoreanDeinflector.conditionsFromRules("pn", "수"))
        // Without rules, only what ends in 다 can be a verb.
        assertEquals(NOUN, KoreanDeinflector.conditionsFromRules("", "학교"))
        assertEquals(NOUN or VERB or ADJECTIVE, KoreanDeinflector.conditionsFromRules(null, "먹다"))
    }

    @Test
    fun longTextStaysFast() {
        val start = System.nanoTime()
        KoreanDeinflector.deinflect("가나다라마바사아자차카타파하가나다라마바사아자차카타파하")
        KoreanDeinflector.deinflect("먹고싶어하지않으셨겠습니까라고말씀하시더라고요")
        assertTrue((System.nanoTime() - start) / 1_000_000 < 2000)
    }
}
