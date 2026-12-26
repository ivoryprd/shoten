package io.github.ivoryprd.shoten.lookup

import io.github.ivoryprd.shoten.reverse.MeaningQuery
import io.github.ivoryprd.shoten.reverse.MeaningSource
import io.github.ivoryprd.shoten.reverse.ReverseLookup
import io.github.ivoryprd.shoten.util.Cjk
import io.github.ivoryprd.shoten.util.Hangul
import kotlin.math.abs

/**
 * Finds dictionary entries for the text starting at the scan position, Yomitan style: every
 * prefix of the text is tried (longest first), Japanese prefixes are also deinflected, and the
 * longest matches are shown first. Korean goes by whole words instead (see [KoreanLookup]).
 */
class LookupEngine(private val source: TermSource, private val hanja: HanjaTable? = null, meanings: MeaningSource? = null) {
    private val korean = KoreanLookup(source)
    private val reverse = meanings?.let { ReverseLookup(it) }

    private class Candidate(val sourceLength: Int, val conditions: Int, val reasons: List<String>, val variant: Int)

    /**
     * Looks up the text at [at] in [context]. For Korean, that should include the start of the
     * word; other languages are read from [at] on.
     */
    fun lookup(context: String, language: Language, maxGroups: Int = MAX_GROUPS, at: Int = 0): LookupResult {
        if (language == Language.KOREAN) return lookupKorean(context, at, maxGroups)
        val rawText = if (at == 0) context else context.substring(at.coerceIn(0, context.length))
        val text = prepareScanText(rawText, if (language == Language.CHINESE) MAX_SCAN_CHINESE else MAX_SCAN)
        if (text.isEmpty()) return LookupResult.empty(text, language)

        val ends = codePointEnds(text)
        val candidates = HashMap<String, MutableList<Candidate>>()
        val japanese = language == Language.JAPANESE
        if (japanese) {
            val fixed = Cjk.fixKatakanaLookalikes(text)
            val variants = listOf(text, Cjk.katakanaToHiragana(text), fixed, Cjk.katakanaToHiragana(fixed), Cjk.toFullWidth(text)).distinct()
            variants.forEachIndexed { variantIndex, variant ->
                for (end in ends.asReversed()) {
                    for (d in Deinflector.deinflect(variant.substring(0, end))) {
                        candidates.getOrPut(d.text) { ArrayList(2) }
                            .add(Candidate(end, d.conditions, d.reasons, variantIndex))
                    }
                }
            }
        } else {
            for (end in ends) {
                candidates.getOrPut(text.substring(0, end)) { ArrayList(1) }.add(Candidate(end, 0, emptyList(), 0))
            }
        }

        val rows = source.findTerms(candidates.keys, language, includeReadings = japanese)
        val best = LinkedHashMap<String, TermMatch>()
        for (row in rows) {
            val rowConditions = Deinflector.conditionsFromRules(row.rules)
            var match: TermMatch? = null
            for (byReading in booleanArrayOf(false, true)) {
                if (byReading && (!japanese || row.reading == row.expression)) continue
                val key = if (byReading) row.reading else row.expression
                for (c in candidates[key] ?: continue) {
                    if (c.conditions != 0 && rowConditions and c.conditions == 0) continue
                    val m = TermMatch(row, c.sourceLength, c.reasons, c.variant, byReading)
                    if (match == null || MATCH_ORDER.compare(m, match) < 0) match = m
                }
            }
            if (match != null) put(best, match, MATCH_ORDER)
        }

        resolveRedirects(best, MATCH_ORDER)

        val sorted = best.values.sortedWith(MATCH_ORDER)
        val groups = group(sorted, maxGroups)
        val withMeta = attachMeta(groups, language)
        // The kanji of the word found (or of the first character, if none is), in order.
        val kanji = if (japanese) {
            val word = text.take(groups.maxOfOrNull { it.sourceLength }?.takeIf { it > 0 } ?: Character.charCount(text.codePointAt(0)))
            val characters = Cjk.codePoints(word).filter { Cjk.isHan(it) }.map { String(Character.toChars(it)) }.distinct().toList()
            if (characters.isEmpty()) emptyList() else source.findKanji(characters, language).sortedBy { characters.indexOf(it.character) }
        } else {
            emptyList()
        }
        return LookupResult(text, language, withMeta, kanji)
    }

    private fun lookupKorean(context: String, at: Int, maxGroups: Int): LookupResult {
        val found = korean.find(if (at == 0) Hangul.normalize(context) else context, at)
        val best = LinkedHashMap<String, TermMatch>()
        for (match in found.matches) put(best, match, KoreanLookup.ORDER)
        resolveRedirects(best, KoreanLookup.ORDER)
        // A headword by itself, typed or linked to, is meant as such: 간 is the liver before it is a form of 가다.
        val sorted = best.values.sortedWith(compareBy<TermMatch> { it.row.expression != found.text }.then(KoreanLookup.ORDER))
        val groups = attachMeta(group(sorted, maxGroups), Language.KOREAN)
        // The hanja of the word found or, if none is, the one looked up.
        val word = groups.firstOrNull()
        val characters = hanjaOf(
            when {
                word == null -> Cjk.takeCodePoints(found.text.drop(at), 1)
                Cjk.containsHan(word.expression) -> word.expression
                else -> word.alt.orEmpty()
            },
        )
        val start = sorted.firstOrNull()?.start ?: at
        return LookupResult(found.text, Language.KOREAN, groups, hanjaRows(characters), start, characters.mapNotNull { hanja?.get(it) })
    }

    /**
     * Reverse lookup: the words of [language] that mean the English part of [context] from [start]
     * to [end]. Words that are written like it themselves (ＣＤ) come first.
     */
    fun lookupMeaning(context: String, language: Language, start: Int = 0, end: Int = context.length, maxGroups: Int = MAX_GROUPS): LookupResult {
        val text = context.substring(start, end).trim()
        val query = MeaningQuery(text)
        val found = LinkedHashMap<String, TermMatch>()
        val written = if (language == Language.JAPANESE) setOf(text, Cjk.toFullWidth(text)) else setOf(text)
        for (row in source.findTerms(written, language, includeReadings = false)) put(found, TermMatch(row, end - start, emptyList(), 0, false), MATCH_ORDER)
        resolveRedirects(found, MATCH_ORDER)
        for (match in reverse?.find(query, language, end - start).orEmpty()) found.putIfAbsent(keyOf(match), match)
        return LookupResult(context, language, group(found.values, maxGroups), emptyList(), start, meaning = query)
    }

    /** The entries for the [character] in kanji dictionaries or, for Korean, also in the app's own table of hanja. */
    fun lookupKanji(character: String, language: Language): LookupResult {
        if (language != Language.KOREAN) return LookupResult(character, language, emptyList(), source.findKanji(listOf(character), language))
        val characters = hanjaOf(character)
        return LookupResult(character, language, emptyList(), hanjaRows(characters), 0, characters.mapNotNull { hanja?.get(it) })
    }

    /** The hanja in [text]; of several spellings (沙果/砂果) those of the first. */
    private fun hanjaOf(text: String): List<String> =
        Cjk.codePoints(Hanja.firstSpelling(text)).filter { Cjk.isHan(it) }.map { String(Character.toChars(it)) }.distinct().toList()

    private fun hanjaRows(characters: List<String>): List<KanjiRow> =
        if (characters.isEmpty()) emptyList() else source.findKanji(characters, Language.KOREAN).sortedBy { characters.indexOf(it.character) }

    private fun keyOf(match: TermMatch): String = match.row.dictionary.id + ':' + match.row.rowId

    private fun put(best: MutableMap<String, TermMatch>, match: TermMatch, order: Comparator<TermMatch>) {
        val key = keyOf(match)
        val existing = best[key]
        if (existing == null || order.compare(match, existing) < 0) best[key] = match
    }

    /**
     * Some dictionaries (e.g. Jitendex) have entries for rare spellings whose glossary is just a
     * pointer to the main entry, encoded as a [term, [reasons]] item. Replace those entries with
     * the entries they point to.
     */
    private fun resolveRedirects(best: MutableMap<String, TermMatch>, order: Comparator<TermMatch>) {
        val redirects = best.entries.mapNotNull { (key, match) ->
            val targets = match.row.glossary.mapNotNull { item ->
                val list = item as? List<*> ?: return@mapNotNull null
                val term = list.firstOrNull() as? String ?: return@mapNotNull null
                val reasons = (list.getOrNull(1) as? List<*>)?.filterIsInstance<String>().orEmpty()
                term to reasons
            }
            if (targets.isEmpty()) null else Triple(key, match, targets)
        }
        if (redirects.isEmpty()) return
        for (items in redirects.groupBy { it.second.row.dictionary.id }.values) {
            val dict = items.first().second.row.dictionary
            val terms = items.flatMap { item -> item.third.map { it.first } }.toSet()
            val rows = source.findTermsByExpression(dict, terms).groupBy { it.expression }
            for ((key, match, targets) in items) {
                val resolved = ArrayList<TermMatch>()
                for ((term, extraReasons) in targets) {
                    val candidates = rows[term].orEmpty().filter { it.rowId != match.row.rowId }
                    if (candidates.isEmpty()) continue
                    // Jitendex marks redirect entries with the negated sequence number of their target.
                    val seq = match.row.sequence
                    val preferred = if (seq != null && seq != 0L) candidates.filter { it.sequence == abs(seq) } else emptyList()
                    for (target in preferred.ifEmpty { candidates }) {
                        // The cost is for the word, so that of the entry it was found by goes.
                        val cost = if (match.cost == 0) 0 else match.cost - KoreanLookup.costOf(match.row) + KoreanLookup.costOf(target)
                        val reasons = match.reasons + extraReasons.map { KoreanLookup.REDIRECTS[it] ?: it }
                        resolved.add(TermMatch(target, match.sourceLength, reasons, match.variant, match.byReading, match.start, cost))
                    }
                }
                if (resolved.isNotEmpty()) {
                    best.remove(key)
                    for (m in resolved) put(best, m, order)
                }
            }
        }
    }

    private fun group(sorted: Collection<TermMatch>, maxGroups: Int): List<TermGroup> {
        val groups = LinkedHashMap<String, MutableList<TermMatch>>()
        for (m in sorted) {
            // Korean words that only their hanja tell apart (사과 沙果 and 謝過) are separate, as kanji words are.
            val hanja = if (m.row.dictionary.language == Language.KOREAN) m.row.alt.orEmpty() else ""
            val key = m.row.expression + '\u0000' + m.row.reading + '\u0000' + hanja
            val list = groups[key]
            if (list == null) {
                if (groups.size >= maxGroups) continue
                groups[key] = mutableListOf(m)
            } else {
                list.add(m)
            }
        }
        return groups.values.map { matches ->
            val first = matches.first()
            val entries = matches.sortedWith(compareBy({ it.row.dictionary.priority }, { it.cost }, { -it.row.score }, { it.row.rowId }))
            TermGroup(
                expression = first.row.expression,
                reading = first.row.reading,
                alt = matches.firstNotNullOfOrNull { it.row.alt },
                sourceLength = first.sourceLength,
                reasons = first.reasons,
                entries = entries,
                meta = emptyList(),
            )
        }
    }

    private fun attachMeta(groups: List<TermGroup>, language: Language): List<TermGroup> {
        if (groups.isEmpty()) return groups
        val metaRows = source.findTermMeta(groups.map { it.expression }.toSet(), language)
        if (metaRows.isEmpty()) return groups
        val byExpression = metaRows.groupBy { it.expression }
        return groups.map { g ->
            val rows = byExpression[g.expression].orEmpty().filter { metaMatchesReading(it, g) }
            if (rows.isEmpty()) g else TermGroup(g.expression, g.reading, g.alt, g.sourceLength, g.reasons, g.entries, rows)
        }
    }

    private fun metaMatchesReading(row: TermMetaRow, group: TermGroup): Boolean {
        val data = row.data as? Map<*, *> ?: return true
        val reading = data["reading"] as? String ?: return true
        return Cjk.katakanaToHiragana(reading) == Cjk.katakanaToHiragana(group.reading)
    }

    companion object {
        const val MAX_SCAN = 24
        const val MAX_SCAN_CHINESE = 16
        const val MAX_GROUPS = 32

        private val MATCH_ORDER: Comparator<TermMatch> = compareBy(
            { -it.sourceLength },
            { it.reasons.size },
            { it.variant },
            { if (it.byReading) 1 else 0 },
            { it.row.dictionary.priority },
            { -it.row.score },
            { it.row.rowId },
        )

        /**
         * Normalizes the text for scanning: half-width katakana become full width, and the text is
         * cut at the first whitespace or sentence punctuation and after [maxCodePoints].
         */
        fun prepareScanText(raw: String, maxCodePoints: Int = MAX_SCAN): String {
            val normalized = Cjk.normalizeHalfWidthKana(raw)
            val out = StringBuilder()
            var count = 0
            var i = 0
            while (i < normalized.length && count < maxCodePoints) {
                val cp = normalized.codePointAt(i)
                if (Cjk.isScanTerminator(cp) || Character.isISOControl(cp)) break
                out.appendCodePoint(cp)
                count++
                i += Character.charCount(cp)
            }
            return out.toString()
        }

        /** Where words from the start of [text] on may end: not within Latin ones (the N of NHK) or numbers. */
        private fun codePointEnds(text: String): List<Int> {
            val ends = ArrayList<Int>()
            var i = 0
            while (i < text.length) {
                i += Character.charCount(text.codePointAt(i))
                if (i == text.length || !Cjk.isLatin(text[i - 1]) || !Cjk.isLatin(text[i])) ends.add(i)
            }
            return ends
        }
    }
}
