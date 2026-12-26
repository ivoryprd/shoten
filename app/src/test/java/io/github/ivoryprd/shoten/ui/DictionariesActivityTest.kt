package io.github.ivoryprd.shoten.ui

import android.app.AlertDialog
import android.content.Intent
import android.view.MenuItem
import android.view.View
import android.widget.Switch
import io.github.ivoryprd.shoten.R
import io.github.ivoryprd.shoten.ShotenApp
import io.github.ivoryprd.shoten.dict.DictionaryUpdates
import io.github.ivoryprd.shoten.dict.ImportService
import io.github.ivoryprd.shoten.dict.ImportState
import io.github.ivoryprd.shoten.dict.InstalledDictionary
import io.github.ivoryprd.shoten.dict.UpdateState
import io.github.ivoryprd.shoten.lookup.Language
import io.github.ivoryprd.shoten.testing.idle
import io.github.ivoryprd.shoten.testing.installSample
import io.github.ivoryprd.shoten.testing.shownIn
import io.github.ivoryprd.shoten.testing.visibleTexts
import io.github.ivoryprd.shoten.testing.visibleViews
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlertDialog
import org.robolectric.shadows.ShadowPopupMenu

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DictionariesActivityTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val app get() = RuntimeEnvironment.getApplication() as ShotenApp
    private val activity by lazy { Robolectric.buildActivity(DictionariesActivity::class.java).setup().get().also { idle() } }
    private val screen: View get() = activity.window.decorView

    private fun rows() = visibleViews(screen).filterIsInstance<ListRow>()
    private fun names() = rows().map { it.name.toString() }
    private fun row(name: String) = rows().single { it.name.toString() == name }

    /** What the row [name] says about it. */
    private fun line(name: String) = visibleTexts(row(name))[1]
    private fun button(name: String, description: String) = visibleViews(row(name)).single { it.contentDescription == description }
    private fun started(): Intent? = shadowOf(app).nextStartedService

    private fun install(title: String, vararg words: List<String> = arrayOf(listOf("猫", "ねこ", "cat"))) =
        app.dictionaries.installSample(tmp.root, title, *words)

    private fun status(change: (ImportState.Status) -> ImportState.Status) {
        app.imports.update(change)
        idle()
    }

    private fun menu(name: String): List<MenuItem> {
        button(name, "More").performClick()
        val menu = ShadowPopupMenu.getLatestPopupMenu().menu
        return (0 until menu.size()).map { menu.getItem(it) }
    }

    /** As if it were tapped. */
    private fun MenuItem.choose() {
        javaClass.getMethod("invoke").invoke(this)
        idle()
    }

    private val downloads = listOf("Jitendex", "KANJIDIC", "CC-CEDICT", "KRDICT")
    private val imports = listOf("Import a file", "Find other dictionaries")

    @Test
    fun offersWhatIsNotInstalled() {
        assertEquals(downloads + imports, names())
        assertFalse("Installed" in shownIn(screen))
        assertFalse("Check for updates" in shownIn(screen))
        assertEquals("Japanese → English · 40 MB", line("Jitendex").text.toString())

        row("Jitendex").performClick()
        val url = KnownDictionary.JITENDEX.url
        assertTrue(started()!!.extras!!.let { b -> b.keySet().any { b.getString(it) == url } })
        status { it.copy(running = true, job = url, step = ImportState.Step.DOWNLOADING, fraction = 0.426f, waiting = listOf(KnownDictionary.CEDICT.url)) }
        assertEquals("Downloading… 42%", line("Jitendex").text.toString())
        assertEquals("Waiting…", line("CC-CEDICT").text.toString())
        assertFalse(row("Jitendex").isClickable)
        button("CC-CEDICT", "Cancel").performClick()
        assertTrue(started()!!.extras!!.let { b -> b.keySet().any { b.getString(it) == KnownDictionary.CEDICT.url } })

        status { it.copy(step = ImportState.Step.INSTALLING, fraction = -1f, waiting = emptyList()) }
        assertEquals("Installing…", line("Jitendex").text.toString())
        assertEquals("Chinese → English · 4 MB", line("CC-CEDICT").text.toString())
        status { ImportState.Status(failures = mapOf(url to "It failed.")) }
        assertEquals("It failed.", line("Jitendex").text.toString())
        assertEquals(activity.getColor(R.color.error), line("Jitendex").currentTextColor)
        assertTrue(row("Jitendex").isClickable)
        // It is told no more once it is tried again.
        status { ImportState.Status(waiting = listOf(url)) }
        assertEquals("Waiting…", line("Jitendex").text.toString())
        assertEquals(activity.getColor(R.color.text_secondary), line("Jitendex").currentTextColor)
    }

    @Test
    fun installedOnesAreNoLongerOffered() {
        install("Jitendex.org [2026-10-03]")
        assertEquals(listOf("Jitendex.org") + (downloads - "Jitendex") + imports, names())
        assertEquals("Japanese · 1 entries", line("Jitendex.org").text.toString())
        // Another one while the screen is open.
        app.dictionaries.installSample(tmp.root, "KRDICT EN", listOf("고양이", "고양이", "cat"), language = "ko")
        idle()
        assertEquals(listOf("Jitendex.org", "KRDICT EN", "KANJIDIC", "CC-CEDICT") + imports, names())
        assertFalse("Download" !in shownIn(screen))
    }

    @Test
    fun knownDictionariesAreRecognized() {
        fun dictionary(title: String, language: Language, kanji: Int = 0) = InstalledDictionary(
            id = title, title = title, revision = "1", language = language, enabled = true, source = "", terms = 1, termMeta = 0, kanji = kanji,
            isUpdatable = false, indexUrl = null, downloadUrl = null, url = null, attribution = null, description = null, installedAt = 0,
        )
        fun known(d: InstalledDictionary) = KnownDictionary.entries.filter { it.isIn(listOf(d)) }
        assertEquals(listOf(KnownDictionary.JITENDEX), known(dictionary("Jitendex.org [2026-10-03]", Language.JAPANESE)))
        assertEquals(listOf(KnownDictionary.KANJIDIC), known(dictionary("KANJIDIC [2026-10-03]", Language.JAPANESE, kanji = 13_000)))
        assertEquals(listOf(KnownDictionary.CEDICT), known(dictionary("CC-CEDICT", Language.CHINESE)))
        assertEquals(listOf(KnownDictionary.KRDICT), known(dictionary("KRDICT EN", Language.KOREAN)))
        assertEquals(emptyList<KnownDictionary>(), known(dictionary("Hanja", Language.KOREAN, kanji = 5000)))
    }

    @Test
    fun installedOnesCanBeSwitchedMovedAndDeleted() {
        for (title in listOf("A", "B", "C")) install(title)
        val toggle = visibleViews(row("A")).filterIsInstance<Switch>().single()
        assertTrue(toggle.isChecked)
        toggle.performClick()
        idle()
        assertEquals(listOf(false, true, true), app.dictionaries.installed.map { it.enabled })
        assertTrue(row("A").isDimmed)
        assertFalse(row("B").isDimmed)

        assertEquals(listOf("About this dictionary", "Move down", "Language: Japanese", "Delete"), menu("A").map { it.title })
        menu("A")[1].choose()
        assertEquals(listOf("B", "A", "C"), names().take(3))
        assertEquals(listOf("About this dictionary", "Move up", "Move down", "Language: Japanese", "Delete"), menu("A").map { it.title })
        menu("C")[1].choose()
        assertEquals(listOf("B", "C", "A"), names().take(3))
        assertEquals(listOf("B", "C", "A"), app.dictionaries.installed.map { it.title })

        menu("B").single { it.hasSubMenu() }.subMenu!!.getItem(1).choose()
        assertEquals("Chinese · 1 entries", line("B").text.toString())

        menu("C").last().choose()
        val dialog = ShadowAlertDialog.getLatestAlertDialog()
        assertEquals("Delete “C”?", shadowOf(dialog).message.toString())
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        idle()
        assertEquals(listOf("B", "A"), names().take(2))
        // A tap tells about it.
        row("A").performClick()
        assertEquals("A", shadowOf(ShadowAlertDialog.getLatestAlertDialog()).title.toString())
    }

    /** As if a check for updates had just found [updates]. */
    private fun found(vararg updates: DictionaryUpdates.Update) {
        for ((field, value) in listOf("available" to updates.toList(), "lastCheck" to System.currentTimeMillis())) {
            UpdateState::class.java.getDeclaredField(field).apply { isAccessible = true }.set(app.updates, value)
        }
        status { it }
    }

    @Test
    fun updatesAreOffered() {
        val (a, b) = listOf("A", "CC-CEDICT").map { install(it) }
        found()
        assertEquals(listOf("A", "Japanese · 1 entries"), shownIn(row("A")))
        assertTrue("Up to date" in shownIn(screen))
        found(DictionaryUpdates.Update(b, "2026-12-01", "https://example.invalid/b.zip"))
        assertEquals(listOf("CC-CEDICT", "Japanese · 1 entries", "Update"), shownIn(row("CC-CEDICT")))
        assertFalse("Update all" in shownIn(screen))
        visibleTexts(row("CC-CEDICT")).single { it.text.toString() == "Update" }.performClick()
        assertTrue(started()!!.extras!!.let { e -> e.keySet().any { e.getString(it) == b.id } })
        // While it is being updated, that is what the row is about.
        status { it.copy(running = true, job = b.id, step = ImportState.Step.DOWNLOADING, fraction = 0.1f) }
        assertEquals(listOf("CC-CEDICT", "Downloading… 10%"), shownIn(row("CC-CEDICT")))
        assertTrue("Updating…" in shownIn(screen))
        assertFalse("Up to date" in shownIn(screen))
        status { ImportState.Status() }
        found(DictionaryUpdates.Update(a, "2", "https://example.invalid/a.zip"), DictionaryUpdates.Update(b, "2", "https://example.invalid/b.zip"))
        visibleTexts(screen).single { it.text.toString() == "Update all" }.performClick()
        assertTrue(started() != null && started() != null)
        assertNull(started())

        // Its row stays the same when it is another dictionary after the update.
        val row = row("A")
        app.dictionaries.delete(a.id)
        install("A 2")
        app.dictionaries.move(app.dictionaries.installed.last().id, -1)
        idle()
        assertEquals(listOf("A 2", "CC-CEDICT"), names().take(2))
        assertTrue(row === row("A 2"))
    }

    @Test
    fun preparationOfReverseLookupIsShown() {
        install("A")
        assertEquals(1 + downloads.size + imports.size, rows().size)
        app.prefs.reverseLookup = true
        status { it.copy(running = true, job = ImportService.INDEX, step = ImportState.Step.INDEXING, fraction = 0.5f) }
        assertEquals("Preparing… 50%", line("Reverse lookup").text.toString())
        button("Reverse lookup", "Cancel").performClick()
        assertTrue(started() != null)
        status { ImportState.Status(failures = mapOf(ImportService.INDEX to "A can’t be used.")) }
        assertEquals("A can’t be used.", line("Reverse lookup").text.toString())
        button("Reverse lookup", "Dismiss").performClick()
        idle()
        assertFalse("Reverse lookup" in names())
    }
}
