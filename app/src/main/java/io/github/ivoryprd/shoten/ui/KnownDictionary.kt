package io.github.ivoryprd.shoten.ui

import android.content.Context
import io.github.ivoryprd.shoten.R
import io.github.ivoryprd.shoten.ShotenApp
import io.github.ivoryprd.shoten.dict.DictionaryUpdates
import io.github.ivoryprd.shoten.dict.ImportService
import io.github.ivoryprd.shoten.dict.ImportState
import io.github.ivoryprd.shoten.dict.InstalledDictionary
import io.github.ivoryprd.shoten.dict.Krdict
import io.github.ivoryprd.shoten.lookup.Language
import io.github.ivoryprd.shoten.render.ResultPresenter

/** The dictionaries that the app offers to download, from [url]. */
enum class KnownDictionary(val title: String, val summary: Int, val url: String) {
    JITENDEX(
        "Jitendex",
        R.string.jitendex_summary,
        "https://github.com/stephenmk/stephenmk.github.io/releases/latest/download/jitendex-yomitan.zip",
    ),
    KANJIDIC(
        "KANJIDIC",
        R.string.kanjidic_summary,
        "https://github.com/yomidevs/jmdict-yomitan/releases/latest/download/KANJIDIC_english.zip",
    ),
    CEDICT(DictionaryUpdates.CEDICT_TITLE, R.string.cedict_summary, DictionaryUpdates.CEDICT_URL),
    KRDICT("KRDICT", R.string.krdict_summary, Krdict.LATEST_URL);

    /** Whether it is among the [installed] ones, or one like it. */
    fun isIn(installed: List<InstalledDictionary>): Boolean = installed.any { d ->
        when (this) {
            JITENDEX, KRDICT -> d.title.startsWith(title)
            CEDICT -> d.title == title
            // (Hanja dictionaries have kanji too.)
            KANJIDIC -> d.kanji > 0 && d.language != Language.KOREAN
        }
    }

    fun download(context: Context) = ImportService.download(context, url, title)

    companion object {
        /** Where to find more to import. */
        const val OTHERS_URL = "https://github.com/MarvNC/yomitan-dictionaries"
    }
}

/** Its title without the revision. */
val InstalledDictionary.name: String get() = ResultPresenter.displayTitle(title)

/** Downloads and installs the update in place of the dictionary it is for. */
fun DictionaryUpdates.Update.install(context: Context) {
    if (DictionaryUpdates.updatesByIndex(dictionary)) {
        ImportService.update(context, dictionary.id)
    } else {
        ImportService.download(context, downloadUrl, dictionary.title, replaceId = dictionary.id)
    }
}

/** What the [job] of the [ImportService] is about. */
fun Context.nameOf(job: String): String = when (job) {
    ImportService.FILE -> getString(R.string.import_file)
    ImportService.INDEX -> getString(R.string.reverse_lookup)
    else -> KnownDictionary.entries.firstOrNull { it.url == job }?.title
        ?: ShotenApp.get(this).dictionaries.installed.firstOrNull { it.id == job }?.name
        ?: getString(R.string.import_dictionary)
}

/** What the [job], which runs or waits for its turn, is at. */
fun ImportState.Status.describe(context: Context, job: String): String {
    val step = when {
        !isRunning(job) -> R.string.import_waiting
        step == ImportState.Step.DOWNLOADING -> R.string.import_step_downloading
        step == ImportState.Step.INSTALLING -> R.string.import_step_installing
        step == ImportState.Step.CANCELLING -> R.string.import_step_cancelling
        else -> R.string.import_preparing
    }
    return context.getString(step) + if (isRunning(job) && fraction >= 0) " ${(fraction * 100).toInt()}%" else ""
}
