package io.github.ivoryprd.shoten.dict

import android.content.Intent
import android.net.Uri
import android.os.Looper
import io.github.ivoryprd.shoten.R
import io.github.ivoryprd.shoten.ShotenApp
import io.github.ivoryprd.shoten.lookup.Language
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Downloads, imports and the preparation of reverse lookup, one after the other in the background. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ImportServiceTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val app get() = RuntimeEnvironment.getApplication() as ShotenApp
    private lateinit var service: ServiceController<ImportService>
    private val status get() = app.imports.status
    private var starts = 0

    /** What the screens were told. */
    private val seen = ArrayList<ImportState.Status>()

    @Before
    fun setUp() {
        service = Robolectric.buildService(ImportService::class.java).create()
        app.imports.addListener { seen.add(it) }
    }

    @After
    fun tearDown() {
        service.destroy()
    }

    /** Hands the service the commands that the app has sent it. */
    private fun deliver() {
        while (true) {
            val intent: Intent = shadowOf(app).nextStartedService ?: return
            service.get().onStartCommand(intent, 0, ++starts)
        }
    }

    private fun finish() {
        val end = System.currentTimeMillis() + 20_000
        while (status.isBusy() && System.currentTimeMillis() < end) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(status.isBusy())
    }

    private fun ImportState.Status.isBusy() = running || waiting.isNotEmpty()

    private fun dictionary(title: String, words: Int = 50): File = File(tmp.root, "$title.zip").also { file ->
        ZipOutputStream(file.outputStream()).use { out ->
            for ((name, content) in listOf(
                "index.json" to """{"title":"$title","revision":"1","format":3,"sourceLanguage":"ja"}""",
                "term_bank_1.json" to (1..words).joinToString(",", "[", "]") { """["$title$it","","","",0,["meaning$it of $title"],$it,""]""" },
            )) {
                out.putNextEntry(ZipEntry(name))
                out.write(content.toByteArray())
                out.closeEntry()
            }
        }
    }

    private fun titles() = app.dictionaries.installed.map { it.title }

    private fun find(text: String) = app.lookupEngine.lookupMeaning(text, Language.JAPANESE).groups.map { it.expression }

    @Test
    fun filesAreImportedOneAfterTheOther() {
        for (title in listOf("A", "B")) ImportService.import(app, Uri.fromFile(dictionary(title)))
        deliver()
        assertTrue(status.isPending(ImportService.FILE))
        finish()
        assertEquals(listOf("A", "B"), titles())
        assertTrue(status.failures.isEmpty())
        assertEquals(ImportState.Status(job = ImportService.FILE), seen.last().copy(step = ImportState.Step.STARTING, fraction = -1f))
        // Not without being asked for.
        assertEquals(2, app.dictionaries.withoutMeanings().size)
        assertTrue(shadowOf(service.get()).isStoppedBySelf)
    }

    @Test
    fun failuresAreToldUntilTheNextTry() {
        val file = File(tmp.root, "broken.zip").apply { writeText("not a dictionary") }
        ImportService.import(app, Uri.fromFile(file))
        deliver()
        finish()
        assertTrue(status.failures.getValue(ImportService.FILE).contains("Unrecognized"))
        ImportService.import(app, Uri.fromFile(dictionary("A")))
        deliver()
        assertNull(status.failures[ImportService.FILE])
        finish()
        assertTrue(status.failures.isEmpty())
    }

    @Test
    fun waitingJobsCanBeCancelledAndAreNotDoneTwice() {
        ImportService.import(app, Uri.fromFile(dictionary("A", 20_000)))
        val urls = listOf("http://127.0.0.1:1/1.zip", "http://127.0.0.1:1/2.zip")
        for (url in urls + urls[0]) ImportService.download(app, url, "Example")
        deliver()
        assertEquals(1, status.waiting.count { it == urls[0] })
        ImportService.cancel(app, urls[1])
        deliver()
        assertFalse(status.isPending(urls[1]))
        finish()
        assertEquals(listOf("A"), titles())
        // (There is no such server.)
        assertEquals(mapOf(urls[0] to app.getString(R.string.import_offline)), status.failures)
    }

    @Test
    fun runningJobsCanBeCancelled() {
        ImportService.import(app, Uri.fromFile(dictionary("A", 60_000)))
        deliver()
        while (!status.isRunning(ImportService.FILE)) Thread.sleep(1)
        ImportService.cancel(app, ImportService.FILE)
        deliver()
        finish()
        assertTrue(titles().isEmpty())
        assertTrue(status.failures.isEmpty())
    }

    @Test
    fun dictionariesAreIndexedIfReverseLookupIsOn() {
        ImportService.import(app, Uri.fromFile(dictionary("A")))
        deliver()
        finish()
        assertFalse(ImportService.prepareReverseLookup(app))
        app.prefs.reverseLookup = true
        assertTrue(ImportService.prepareReverseLookup(app))
        deliver()
        finish()
        assertEquals(listOf("A7"), find("meaning7"))
        assertFalse(ImportService.prepareReverseLookup(app))
        // Those installed later are too.
        ImportService.import(app, Uri.fromFile(dictionary("B")))
        deliver()
        finish()
        assertTrue(app.dictionaries.withoutMeanings().isEmpty())
        assertEquals(setOf("A7", "B7"), find("meaning7").toSet())
    }

    @Test
    fun cancellingThePreparationSwitchesReverseLookupOff() {
        ImportService.import(app, Uri.fromFile(dictionary("A", 60_000)))
        deliver()
        finish()
        app.prefs.reverseLookup = true
        ImportService.prepareReverseLookup(app)
        deliver()
        while (!status.isRunning(ImportService.INDEX)) Thread.sleep(1)
        ImportService.cancel(app, ImportService.INDEX)
        deliver()
        finish()
        assertFalse(app.prefs.reverseLookup)
        assertEquals(1, app.dictionaries.withoutMeanings().size)
        assertTrue(status.failures.isEmpty())
        // Switching it off stops the preparation.
        app.prefs.reverseLookup = true
        ImportService.prepareReverseLookup(app)
        deliver()
        app.prefs.reverseLookup = false
        finish()
        assertEquals(1, app.dictionaries.withoutMeanings().size)
        // Unless it is only for a moment.
        app.prefs.reverseLookup = true
        ImportService.prepareReverseLookup(app)
        deliver()
        while (status.step != ImportState.Step.INDEXING) Thread.sleep(1)
        app.prefs.reverseLookup = false
        app.prefs.reverseLookup = true
        assertTrue(ImportService.prepareReverseLookup(app))
        deliver()
        finish()
        assertTrue(app.prefs.reverseLookup)
        assertTrue(app.dictionaries.withoutMeanings().isEmpty())
    }

    @Test
    fun cancellingADownloadLeavesReverseLookupOn() {
        app.prefs.reverseLookup = true
        ImportService.import(app, Uri.fromFile(dictionary("A")))
        deliver()
        finish()
        ImportService.import(app, Uri.fromFile(dictionary("B", 60_000)))
        deliver()
        while (!status.isRunning(ImportService.FILE)) Thread.sleep(1)
        ImportService.cancel(app, ImportService.FILE)
        deliver()
        finish()
        assertEquals(listOf("A"), titles())
        assertTrue(app.prefs.reverseLookup)
        assertEquals(listOf("A7"), find("meaning7"))
    }
}
