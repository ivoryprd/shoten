package io.github.ivoryprd.shoten

import android.app.Application
import android.content.ComponentCallbacks2
import android.content.Context
import io.github.ivoryprd.shoten.dict.DictionaryInstaller
import io.github.ivoryprd.shoten.dict.DictionaryRepository
import io.github.ivoryprd.shoten.dict.DictionaryUpdates
import io.github.ivoryprd.shoten.dict.UpdateState
import io.github.ivoryprd.shoten.dict.ImportState
import io.github.ivoryprd.shoten.lookup.HanjaTable
import io.github.ivoryprd.shoten.lookup.Language
import io.github.ivoryprd.shoten.lookup.LookupEngine
import io.github.ivoryprd.shoten.lookup.WordFit
import io.github.ivoryprd.shoten.ocr.CharSuggestions
import io.github.ivoryprd.shoten.ocr.GlyphRenderer
import io.github.ivoryprd.shoten.ocr.OcrEngine
import io.github.ivoryprd.shoten.ocr.SimilarChars
import io.github.ivoryprd.shoten.reverse.WordFrequencies
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import java.io.File
import java.util.concurrent.Executors

class ShotenApp : Application() {
    lateinit var prefs: Prefs
        private set
    lateinit var dictionaries: DictionaryRepository
        private set
    lateinit var lookupEngine: LookupEngine
        private set
    lateinit var ocr: OcrEngine
        private set
    val imports = ImportState()

    /** Checks for newer versions of the installed dictionaries. */
    val updates: UpdateState by lazy {
        UpdateState(DictionaryUpdates({ DictionaryInstaller.fetchText(it) }, DictionaryInstaller::lastModified), dictionaries)
    }

    /** Suggestions for correcting recognized characters, loaded when first used. */
    val charSuggestions: CharSuggestions by lazy { CharSuggestions(SimilarChars { assets.open(it) }, GlyphRenderer()::ink) }

    /** Which of those make words with the text around them; only to be used on the [lookupDispatcher]. */
    val wordFit: WordFit by lazy { WordFit(dictionaries.termSource, WordFrequencies { assets.open(it) }) }

    /** Lookups run one at a time on this thread. */
    val lookupDispatcher: CoroutineDispatcher = Executors.newSingleThreadExecutor { r ->
        Thread(r, "lookup").apply { isDaemon = true }
    }.asCoroutineDispatcher()

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        dictionaries = DictionaryRepository(File(filesDir, "dictionaries"))
        lookupEngine = LookupEngine(dictionaries.termSource, HanjaTable { assets.open("hanja.txt") }, dictionaries.meaningSource)
        ocr = OcrEngine(prefs)
    }

    /** The languages there are dictionaries for. */
    val installedLanguages: List<Language> get() = Languages.ALL.filter { dictionaries.hasDictionaries(it) }

    /** The languages text on the screen may be in, the likeliest first. */
    val screenLanguages: List<Language> get() = Languages.ofScreen(prefs.ocrMode, installedLanguages, prefs.lastScreenLanguage)

    /** The language of the search box: the one chosen, or else the first there is a dictionary for. */
    val searchLanguage: Language get() = prefs.searchLanguage ?: installedLanguages.firstOrNull() ?: Language.JAPANESE

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // Free the OCR models and database caches once Shoten is in the background; they are
        // loaded again on the next lookup.
        if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) {
            ocr.release()
            dictionaries.closeAll()
        }
    }

    companion object {
        fun get(context: Context): ShotenApp = context.applicationContext as ShotenApp
    }
}
