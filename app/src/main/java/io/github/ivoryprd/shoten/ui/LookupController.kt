package io.github.ivoryprd.shoten.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.view.ViewTreeObserver
import android.widget.ScrollView
import android.widget.Toast
import io.github.ivoryprd.shoten.R
import io.github.ivoryprd.shoten.ShotenApp
import io.github.ivoryprd.shoten.dict.ImportService
import io.github.ivoryprd.shoten.lookup.Language
import io.github.ivoryprd.shoten.lookup.LookupEngine
import io.github.ivoryprd.shoten.lookup.LookupResult
import io.github.ivoryprd.shoten.lookup.TermGroup
import io.github.ivoryprd.shoten.render.GlossBlock
import io.github.ivoryprd.shoten.render.LinkHandler
import io.github.ivoryprd.shoten.render.RenderedResult
import io.github.ivoryprd.shoten.render.ResultPresenter
import io.github.ivoryprd.shoten.render.ResultsView
import io.github.ivoryprd.shoten.reverse.English
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Runs lookups in the background and shows them in a [ResultsView]. Links inside definitions
 * start nested lookups, which [back] returns from.
 */
class LookupController(
    private val context: Context,
    private val scope: CoroutineScope,
    private val view: ResultsView,
    private val listener: Listener,
) : LinkHandler {
    interface Listener {
        /** Called on the main thread after results are shown. [nested] is true for link lookups. */
        fun onResult(result: LookupResult, nested: Boolean)

        /** Called before opening an external link (e.g. to close an overlay). */
        fun onLeaving() {}

        /** Called when reverse lookup was switched on because the text is English: it is to be looked up again. */
        fun onReverseLookup() {}
    }

    private val app = ShotenApp.get(context)
    private var presenter: ResultPresenter? = null
    private var presenterScale = 0f
    private var job: Job? = null

    /** A lookup: of the text at a position, or as one of the kinds below. */
    private data class Query(
        val text: String,
        val language: Language,
        val at: Int = 0,
        /** Of a single kanji (or hanja) in the kanji dictionaries. */
        val kanji: Boolean = false,
        /** Of the words that mean this part of the text. */
        val meaning: IntRange? = null,
        /** Of one of the words found by their meaning. */
        val word: TermGroup? = null,
    )

    /** A lookup to go back to, and how its results were left: which folded sections were open, whether all were shown, and where they were scrolled to. */
    private class Visit(val query: Query, val open: List<Boolean>, val all: Boolean, val scroll: Int)

    private val history = ArrayList<Visit>()
    private var current: Query? = null

    /** The results of [current], once they are shown. */
    private var shown: RenderedResult? = null

    val canGoBack: Boolean get() = history.isNotEmpty()

    /** The presenter for the current text size setting (which can change while a screen is open). */
    private fun presenter(): ResultPresenter {
        val scale = app.prefs.textScale
        val current = presenter
        if (current != null && scale == presenterScale) return current
        view.textScale = scale
        presenterScale = scale
        return ResultPresenter(ResultsView.theme(context, scale), app.prefs, this).also { presenter = it }
    }

    /** Looks up [text] at [at] (see [LookupEngine.lookup]). A new top-level lookup clears the link history. */
    fun lookup(text: String, language: Language, at: Int = 0) {
        history.clear()
        run(Query(text, language, at), nested = false)
    }

    /** Finds the words of [language] that mean the English [text], or its [part]. */
    fun lookupMeaning(text: String, language: Language, part: IntRange = text.indices) {
        history.clear()
        run(Query(text, language, meaning = part), nested = false)
    }

    fun back(): Boolean {
        val previous = history.removeLastOrNull() ?: return false
        run(previous.query, nested = history.isNotEmpty(), ResultsView.Transition.BACK, previous)
        return true
    }

    /** Follows a link in the results of [from] to [query]. */
    private fun follow(from: Query, query: Query) {
        history.add(Visit(from, shown?.let { r -> folds(r).map { it.isOpen } }.orEmpty(), view.showsAll, scroller?.scrollY ?: 0))
        run(query, nested = true, ResultsView.Transition.FORWARD)
    }

    /** What the results scroll in. */
    private val scroller: ScrollView? get() = generateSequence(view.parent) { it.parent }.firstOrNull { it is ScrollView } as ScrollView?

    private fun folds(rendered: RenderedResult): List<GlossBlock.Fold> =
        rendered.groups.flatMap { g -> g.entries.flatMap { it.blocks } }.filterIsInstance<GlossBlock.Fold>()

    fun cancel() {
        job?.cancel()
        job = null
    }

    /** Shows the results of [query], which were seen before if there is a [visit]. */
    private fun run(query: Query, nested: Boolean, transition: ResultsView.Transition = ResultsView.Transition.NONE, visit: Visit? = null) {
        current = query
        shown = null
        job?.cancel()
        val presenter = presenter()
        job = scope.launch {
            val rendered: RenderedResult = try {
                val found = find(query, presenter)
                if (query.meaning != null && found.result.isEmpty && indexing(query, found.result, nested)) find(query, presenter) else found
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                view.showMessage(context.getString(R.string.lookup_failed, e.message ?: e.javaClass.simpleName))
                return@launch
            }
            if (rendered.result.isEmpty) {
                showNothing(query, rendered.result, nested)
            } else {
                folds(rendered).zip(visit?.open.orEmpty()) { fold, isOpen -> fold.isOpen = isOpen }
                view.bind(rendered, visit?.all == true, transition)
            }
            shown = rendered
            listener.onResult(rendered.result, nested)
            if (transition != ResultsView.Transition.NONE) scrollTo(visit?.scroll ?: 0)
        }
    }

    /** Scrolls to [y] as soon as the results have their size, before they are drawn. */
    private fun scrollTo(y: Int) {
        val scroller = scroller ?: return
        scroller.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                scroller.viewTreeObserver.removeOnPreDrawListener(this)
                scroller.scrollTo(0, y)
                return true
            }
        })
    }

    private suspend fun find(query: Query, presenter: ResultPresenter): RenderedResult = withContext(app.lookupDispatcher) {
        val engine = app.lookupEngine
        presenter.present(
            when {
                query.kanji -> engine.lookupKanji(query.text, query.language)
                query.meaning != null -> engine.lookupMeaning(query.text, query.language, query.meaning.first, query.meaning.last + 1)
                else -> engine.lookup(query.text, query.language, at = query.at).let { if (query.word != null) it.startingWith(query.word) else it }
            },
        )
    }

    /** Waits while dictionaries that may have what wasn't found are still being prepared for reverse lookup. Returns whether that was so. */
    private suspend fun indexing(query: Query, result: LookupResult, nested: Boolean): Boolean {
        var waited = false
        var told: String? = null
        while (app.prefs.reverseLookup && app.dictionaries.withoutMeanings(query.language).isNotEmpty()) {
            if (!ImportService.prepareReverseLookup(context)) break
            val status = app.imports.status
            val progress = if (status.isRunning(ImportService.INDEX) && status.fraction >= 0) " ${(status.fraction * 100).toInt()}%" else ""
            val message = context.getString(R.string.reverse_preparing) + progress
            if (message != told) view.showMessage(message)
            told = message
            if (!waited) listener.onResult(result, nested)
            waited = true
            delay(250)
        }
        return waited
    }

    /** Tells that nothing was found. English text may be meant to be looked up by its meaning. */
    private fun showNothing(query: Query, result: LookupResult, nested: Boolean) {
        val message = context.getString(R.string.no_results, notFound(query, result)) +
            if (app.dictionaries.hasDictionaries(query.language)) "" else "\n" + context.getString(R.string.no_dictionary, context.getString(query.language.englishName))
        if (nested || app.prefs.reverseLookup || English.wordAt(query.text, query.at) == null) return view.showMessage(message)
        view.showMessage(message, context.getString(R.string.reverse_offer)) {
            app.prefs.reverseLookup = true
            listener.onReverseLookup()
        }
    }

    /** What to say wasn't found: the text looked up; of English and Korean, only the word that was asked for. */
    private fun notFound(query: Query, result: LookupResult): String {
        if (query.meaning != null) return query.text.substring(query.meaning)
        // A short English text is looked up as a whole.
        if (query.at == 0 && query.text.length <= MAX_ENGLISH && English.isMeaning(query.text)) return query.text.trim()
        English.wordAt(query.text, query.at)?.let { return query.text.substring(it) }
        if (query.language != Language.KOREAN || query.kanji) return result.text.ifEmpty { query.text }
        val text = result.text
        var from = query.at.coerceIn(0, text.length)
        var to = from
        while (from > 0 && !text[from - 1].isWhitespace()) from--
        while (to < text.length && !text[to].isWhitespace()) to++
        return text.substring(from, to).ifEmpty { text.trim() }
    }

    override fun onLookup(query: String) {
        val cur = current ?: return
        follow(cur, Query(query, cur.language))
    }

    override fun onLookupKanji(character: String) {
        val cur = current ?: return
        if (cur.kanji && cur.text == character) return
        follow(cur, Query(character, if (cur.language == Language.KOREAN) Language.KOREAN else Language.JAPANESE, kanji = true))
    }

    override fun onOpenWord(word: TermGroup) {
        val cur = current ?: return
        follow(cur, Query(word.expression, cur.language, word = word))
    }

    override fun onOpenUrl(url: String) {
        listener.onLeaving()
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(context, url, Toast.LENGTH_SHORT).show()
        }
    }

    override fun onShowNote(text: String) {
        Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
    }

    private companion object {
        /** English texts up to this length are named in full if nothing is found. */
        const val MAX_ENGLISH = 40
    }
}
