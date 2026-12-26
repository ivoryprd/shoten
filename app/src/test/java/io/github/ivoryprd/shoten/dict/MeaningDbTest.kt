package io.github.ivoryprd.shoten.dict

import android.app.Application
import io.github.ivoryprd.shoten.dict.importer.ImportCancelledException
import io.github.ivoryprd.shoten.dict.importer.ImportProgress
import io.github.ivoryprd.shoten.lookup.Language
import io.github.ivoryprd.shoten.lookup.LookupEngine
import io.github.ivoryprd.shoten.testing.MemoryMeanings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** The indexes for reverse lookup, stored beside the dictionaries. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MeaningDbTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val dir get() = File(tmp.root, "dicts")
    private lateinit var repository: DictionaryRepository

    @Before
    fun setUp() {
        repository = DictionaryRepository(dir)
    }

    /** Installs a dictionary with a few words of its own among [count] others. */
    private fun install(revision: String = "1", count: Int = 1200): InstalledDictionary {
        val file = File(tmp.root, "sample-$revision.zip")
        val others = (1..count).joinToString("") { """["語$it","ご$it","","",0,["filler number$it"],${it + 10},""],""" }
        ZipOutputStream(file.outputStream()).use { out ->
            for ((name, content) in listOf(
                "index.json" to """{"title":"Sample","revision":"$revision","format":3,"sourceLanguage":"ja"}""",
                "term_bank_1.json" to """[["猫","ねこ","","",0,["cat"],1,""],$others["犬","いぬ","","",0,["dog","revision$revision"],2,""]]""",
            )) {
                out.putNextEntry(ZipEntry(name))
                out.write(content.toByteArray())
                out.closeEntry()
            }
        }
        return DictionaryInstaller(repository).install(file, ImportProgress.None)
    }

    private fun index(d: InstalledDictionary, isCancelled: () -> Boolean = { false }): List<Float> {
        val progress = ArrayList<Float>()
        repository.indexMeanings(d, MemoryMeanings.REAL, isCancelled) { progress.add(it) }
        return progress
    }

    private fun find(text: String, language: Language = Language.JAPANESE) =
        LookupEngine(repository.termSource, null, repository.meaningSource).lookupMeaning(text, language).groups.map { it.expression }

    private fun files() = dir.list().orEmpty().filter { "meanings" in it || it.endsWith(".tmp") || "journal" in it }

    @Test
    fun indexIsMadeOnceAndFound() {
        val d = install()
        assertEquals(listOf(d), repository.withoutMeanings())
        assertTrue(find("cat").isEmpty())
        val progress = index(d)
        assertEquals(progress, progress.sorted())
        assertTrue(progress.all { it in 0f..1f })
        assertTrue(repository.withoutMeanings().isEmpty())
        assertEquals(listOf("猫"), find("cat"))
        assertEquals(listOf("犬"), find("dogs"))
        assertEquals(listOf("語777"), find("number777"))
        // Words that begin like it, those that are in most entries first.
        assertEquals("猫", find("ca").first())
        assertEquals(1, files().size)
        // It is still there after a restart.
        repository.closeAll()
        assertEquals(listOf("猫"), find("cat"))
        repository = DictionaryRepository(dir)
        assertTrue(repository.withoutMeanings().isEmpty())
        assertEquals(listOf("猫"), find("cat"))
    }

    @Test
    fun onlyEnabledDictionariesOfTheLanguage() {
        val d = install()
        assertTrue(repository.withoutMeanings(Language.CHINESE).isEmpty())
        index(d)
        repository.setEnabled(d.id, false)
        assertTrue(find("cat").isEmpty())
        assertTrue(repository.withoutMeanings().isEmpty())
        repository.setEnabled(d.id, true)
        assertEquals(listOf("猫"), find("cat"))
        // How common words are depends on the language.
        repository.setLanguage(d.id, Language.CHINESE)
        val changed = repository.withoutMeanings().single()
        assertTrue(find("cat", Language.CHINESE).isEmpty())
        index(changed)
        assertEquals(listOf("猫"), find("cat", Language.CHINESE))
        assertEquals(1, files().size)
    }

    @Test
    fun updatesAndDeletionsRemoveIt() {
        val d = install()
        index(d)
        assertEquals(listOf("犬"), find("revision1"))
        val updated = install("2")
        assertTrue(files().isEmpty())
        assertEquals(listOf(updated), repository.withoutMeanings())
        index(updated)
        assertTrue(find("revision1").isEmpty())
        assertEquals(listOf("犬"), find("revision2"))
        repository.delete(updated.id)
        assertTrue(files().isEmpty())
        assertTrue(find("cat").isEmpty())
        // One that was deleted while it was being indexed.
        val last = install("3")
        repository.indexMeanings(last, MemoryMeanings.REAL, { false }) { if (repository.installed.isNotEmpty()) repository.delete(last.id) }
        assertTrue(files().isEmpty())
    }

    @Test
    fun cancelledOrFailedIndexingLeavesNothingBehind() {
        val d = install()
        var asked = 0
        assertThrows(ImportCancelledException::class.java) { index(d) { ++asked > 2 } }
        assertTrue(files().isEmpty())
        assertEquals(listOf(d), repository.withoutMeanings())

        val broken = File(dir, "${d.id}.db")
        repository.closeAll()
        broken.writeText("not a database")
        assertThrows(Exception::class.java) { index(d) }
        assertTrue(files().isEmpty())
        // It isn't tried again and again.
        assertTrue(repository.withoutMeanings().isEmpty())
    }

    @Test
    fun outdatedAndDamagedIndexesAreReplaced() {
        val d = install()
        index(d)
        repository.closeAll()
        val file = File(dir, files().single())
        val old = File(dir, "${d.id}.meanings0ja.db").apply { writeText("of an older version") }
        repository = DictionaryRepository(dir)
        assertFalse(old.exists())
        assertTrue(file.exists())
        file.writeText("damaged")
        assertTrue(find("cat").isEmpty())
        assertEquals(listOf(d), repository.withoutMeanings())
        index(d)
        assertEquals(listOf("猫"), find("cat"))
    }

    @Test
    fun lookupsGoOnWhileIndexing() {
        val d = install()
        var found = 0
        repository.indexMeanings(d, MemoryMeanings.REAL, { false }) { if (repository.termSource.findTerms(listOf("猫"), Language.JAPANESE, false).isNotEmpty()) found++ }
        assertTrue(found > 0)
    }
}
