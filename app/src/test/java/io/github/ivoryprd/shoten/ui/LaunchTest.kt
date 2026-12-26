package io.github.ivoryprd.shoten.ui

import android.content.Intent
import android.graphics.Bitmap
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import io.github.ivoryprd.shoten.R
import io.github.ivoryprd.shoten.ShotenApp
import io.github.ivoryprd.shoten.dict.ImportService
import io.github.ivoryprd.shoten.dict.ImportState
import io.github.ivoryprd.shoten.lookup.Language
import io.github.ivoryprd.shoten.overlay.ScreenLookupView
import io.github.ivoryprd.shoten.overlay.ScreenshotView
import io.github.ivoryprd.shoten.reverse.WordFrequencies
import io.github.ivoryprd.shoten.testing.idle
import io.github.ivoryprd.shoten.testing.installSample
import io.github.ivoryprd.shoten.testing.shownIn
import io.github.ivoryprd.shoten.testing.visibleTexts
import io.github.ivoryprd.shoten.testing.visibleViews
import com.google.mlkit.common.sdkinternal.MlKitContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.robolectric.RuntimeEnvironment
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowPopupMenu

/** Launches every screen with the real application class to catch startup crashes. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LaunchTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Before
    fun initMlKit() {
        // On devices ML Kit's MlKitInitProvider does this before the app starts; Robolectric
        // doesn't run content providers.
        MlKitContext.initializeIfNeeded(RuntimeEnvironment.getApplication())
    }

    @Test
    fun mainActivity() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        idle()
        controller.pause().stop().start().resume()
        idle()
        controller.pause().stop().destroy()
    }

    @Test
    fun searchLanguageIsThatOfTheText() {
        val activity = Robolectric.buildActivity(MainActivity::class.java, Intent().putExtra(MainActivity.EXTRA_QUERY, "학교에서")).setup().get()
        val input = activity.findViewById<EditText>(R.id.search_input)
        val chip = activity.findViewById<TextView>(R.id.search_language)
        assertEquals("한국어", chip.text.toString())
        input.setText("食べた")
        assertEquals("日本語", chip.text.toString())
        // Another one can be picked for it, which is also the one for Chinese characters alone.
        chip.performClick()
        shadowOf(ShadowPopupMenu.getLatestPopupMenu()).onMenuItemClickListener.onMenuItemClick(ShadowPopupMenu.getLatestPopupMenu().menu.getItem(1))
        assertEquals("中文", chip.text.toString())
        input.setText("中国")
        assertEquals("中文", chip.text.toString())
        input.setText("학교")
        assertEquals("한국어", chip.text.toString())
        idle()
    }

    private val app get() = RuntimeEnvironment.getApplication() as ShotenApp

    /** Installs a dictionary of a few Japanese words, ready for reverse lookup. */
    private fun installWords() {
        val d = app.dictionaries.installSample(
            tmp.root, "Words [2026-10-03]",
            listOf("猫", "ねこ", "cat"), listOf("上手", "じょうず", "skillful; good at"), listOf("上手", "かみて", "upper part; stage left"), listOf("雄猫", "おねこ", "male cat; tomcat"),
        )
        app.dictionaries.indexMeanings(d, WordFrequencies { app.assets.open(it) }, { false }) {}
    }

    /** Waits until [seen] shows something [expected]: lookups run on a thread of their own. */
    private fun waitFor(seen: View, expected: (List<String>) -> Boolean): List<String> {
        repeat(500) {
            idle(100)
            shownIn(seen).let { if (expected(it)) return it }
            Thread.sleep(10)
        }
        throw AssertionError("Shown: ${shownIn(seen)}")
    }

    @Test
    fun reverseLookupFromTheSearchBox() {
        installWords()
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val input = activity.findViewById<EditText>(R.id.search_input)
        val toggle = activity.findViewById<View>(R.id.search_reverse)
        val results = activity.findViewById<ViewGroup>(R.id.results_container)
        assertFalse(toggle.isSelected)
        assertEquals("Type a word", input.hint.toString())
        // It is off until it is asked for, and offered where it may be what is wanted.
        input.setText("cat")
        waitFor(results) { it == listOf("No results for “cat”.", "Search by English meaning") }
        visibleTexts(results).last().performClick()
        assertEquals(listOf("猫", "cat", "雄猫", "male cat; tomcat"), waitFor(results) { "猫" in it })
        assertTrue(app.prefs.reverseLookup)
        assertTrue(toggle.isSelected)
        assertEquals("Type English", input.hint.toString())
        // Words in Japanese are still looked up as such.
        input.setText("猫")
        waitFor(results) { "Words" in it }
        toggle.performClick()
        assertFalse(app.prefs.reverseLookup)
        assertFalse(toggle.isSelected)
        // All of a short text is meant, not just its first word.
        input.setText("a little dog")
        waitFor(results) { "No results for “a little dog”." in it }
        input.setText("dog")
        waitFor(results) { "No results for “dog”." in it }
        toggle.performClick()
        assertEquals(listOf("No results for “dog”."), waitFor(results) { it.size == 1 })
        input.setText("")
        waitFor(results) { it.single().startsWith("Type English to find Japanese words") }
    }

    @Test
    fun wordsFoundByMeaningOpenAndCloseAgain() {
        installWords()
        app.prefs.reverseLookup = true
        val activity = Robolectric.buildActivity(MainActivity::class.java, Intent().putExtra(MainActivity.EXTRA_QUERY, "stage left")).setup().get()
        val results = activity.findViewById<ViewGroup>(R.id.results_container)
        val list = waitFor(results) { "上手" in it }
        visibleViews(results).first { it.hasOnClickListeners() }.performClick()
        // The word that was tapped comes first, not the other one written like it.
        val entry = waitFor(results) { "Words" in it }
        assertEquals(listOf("upper part; stage left", "skillful; good at"), entry.filter { ";" in it })
        @Suppress("DEPRECATION")
        activity.onBackPressed()
        assertEquals(list, waitFor(results) { "Words" !in it && "上手" in it })
    }

    @Test
    fun selectedEnglishIsLookedUpByItsMeaning() {
        installWords()
        app.prefs.reverseLookup = true
        app.prefs.searchLanguage = Language.JAPANESE
        val intent = Intent(Intent.ACTION_PROCESS_TEXT).putExtra(Intent.EXTRA_PROCESS_TEXT, "The cat is good")
        val activity = Robolectric.buildActivity(TextLookupActivity::class.java, intent).setup().get()
        waitFor(activity.window.decorView) { "猫" in it }
    }

    @Test
    fun mainScreenShowsWhatIsBeingDone() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val card = activity.findViewById<View>(R.id.dictionary_rows)
        fun names() = visibleViews(card).filterIsInstance<ListRow>().map { it.name.toString() }
        idle()
        assertEquals(listOf("Jitendex", "CC-CEDICT", "KRDICT"), names())
        app.imports.update { it.copy(running = true, job = KnownDictionary.KANJIDIC.url, step = ImportState.Step.DOWNLOADING, fraction = 0.5f) }
        idle()
        assertEquals(listOf("Jitendex", "CC-CEDICT", "KRDICT", "KANJIDIC"), names())
        assertTrue("Downloading… 50%" in shownIn(card))
        app.imports.update { ImportState.Status() }
        installWords()
        idle()
        assertTrue(names().isEmpty())
        assertEquals("Words", activity.findViewById<TextView>(R.id.dictionary_status).text.toString())
        app.imports.update { it.copy(failures = mapOf(ImportService.FILE to "It failed.")) }
        idle()
        assertEquals(listOf("Import a file", "It failed."), shownIn(card))
        visibleViews(card).single { it.contentDescription == "Dismiss" }.performClick()
        idle()
        assertTrue(names().isEmpty())
    }

    @Test
    fun dictionariesActivity() {
        Robolectric.buildActivity(DictionariesActivity::class.java).setup().also { idle() }.pause().stop().destroy()
    }

    @Test
    fun settingsActivity() {
        Robolectric.buildActivity(SettingsActivity::class.java).setup().also { idle() }.pause().stop().destroy()
    }

    @Test
    fun textLookupActivity() {
        val intent = Intent(Intent.ACTION_PROCESS_TEXT).putExtra(Intent.EXTRA_PROCESS_TEXT, "食べた")
        Robolectric.buildActivity(TextLookupActivity::class.java, intent).setup().also { idle() }.pause().stop().destroy()
    }

    @Test
    fun imageLookupActivityWithoutImage() {
        Robolectric.buildActivity(ImageLookupActivity::class.java, Intent(Intent.ACTION_SEND)).setup().also { idle() }
    }

    @Test
    fun screenLookupView() {
        val activity = Robolectric.buildActivity(SettingsActivity::class.java).setup().get()
        var dismissed = 0
        val view = ScreenLookupView(activity, object : ScreenLookupView.Host {
            override fun dismiss() {
                dismissed++
            }
            override fun openApp() = Unit
            override fun openAssistSettings() = Unit
        })
        activity.setContentView(view)
        idle()
        view.showError("error", "action") {}
        view.showImage(Bitmap.createBitmap(200, 400, Bitmap.Config.ARGB_8888), ScreenshotView.Mode.FIT)
        // Tapping where no text is closes it, but not before the text is read.
        view.onEmptyTap()
        assertEquals(0, dismissed)
        idle()
        view.onBackPressed()
        view.release()
    }
}
