package io.github.ivoryprd.shoten.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import io.github.ivoryprd.shoten.R
import io.github.ivoryprd.shoten.ShotenApp
import io.github.ivoryprd.shoten.lookup.Language
import io.github.ivoryprd.shoten.lookup.LookupEngine
import io.github.ivoryprd.shoten.lookup.LookupResult
import io.github.ivoryprd.shoten.render.GlossBlock
import io.github.ivoryprd.shoten.render.LinkHandler
import io.github.ivoryprd.shoten.render.RenderedResult
import io.github.ivoryprd.shoten.render.ResultPresenter
import io.github.ivoryprd.shoten.render.ResultsView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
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
    }

    private val app = ShotenApp.get(context)
    private var presenter: ResultPresenter? = null
    private var presenterScale = 0f
    private var job: Job? = null

    /** A lookup: of the text at a position, or of a single kanji (or hanja) in the kanji dictionaries. */
    private data class Query(val text: String, val language: Language, val at: Int = 0, val kanji: Boolean = false)

    /** A lookup to go back to, and which of the folded sections in its results were open. */
    private class Visit(val query: Query, val open: List<Boolean>)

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
        run(Query(text, language, at), nested = false, ResultsView.Transition.NONE)
    }

    fun back(): Boolean {
        val previous = history.removeLastOrNull() ?: return false
        run(previous.query, nested = history.isNotEmpty(), ResultsView.Transition.BACK, previous.open)
        return true
    }

    /** Follows a link in the results of [from] to [query]. */
    private fun follow(from: Query, query: Query) {
        history.add(Visit(from, shown?.let { r -> folds(r).map { it.isOpen } }.orEmpty()))
        run(query, nested = true)
    }

    private fun folds(rendered: RenderedResult): List<GlossBlock.Fold> =
        rendered.groups.flatMap { g -> g.entries.flatMap { it.blocks } }.filterIsInstance<GlossBlock.Fold>()

    fun cancel() {
        job?.cancel()
        job = null
    }

    private fun run(
        query: Query,
        nested: Boolean,
        transition: ResultsView.Transition = ResultsView.Transition.FORWARD,
        open: List<Boolean> = emptyList(),
    ) {
        val (text, language) = query
        current = query
        shown = null
        job?.cancel()
        val presenter = presenter()
        job = scope.launch {
            val rendered: RenderedResult = try {
                withContext(app.lookupDispatcher) {
                    val result = if (query.kanji) app.lookupEngine.lookupKanji(text, language) else app.lookupEngine.lookup(text, language, at = query.at)
                    presenter.present(result)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                view.showMessage(context.getString(R.string.lookup_failed, e.message ?: e.javaClass.simpleName))
                return@launch
            }
            if (rendered.result.isEmpty) {
                view.showMessage(
                    context.getString(R.string.no_results, notFound(query, rendered.result)) +
                        if (app.dictionaries.hasDictionaries(language)) "" else "\n" + context.getString(R.string.no_dictionary, context.getString(language.englishName)),
                )
            } else {
                folds(rendered).zip(open) { fold, isOpen -> fold.isOpen = isOpen }
                view.bind(rendered, transition = transition)
            }
            shown = rendered
            listener.onResult(rendered.result, nested)
        }
    }

    /** What to say wasn't found: the text looked up; in Korean, only the word of it that was asked for. */
    private fun notFound(query: Query, result: LookupResult): String {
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
}
