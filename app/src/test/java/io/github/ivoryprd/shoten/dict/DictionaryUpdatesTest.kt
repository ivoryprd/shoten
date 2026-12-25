package io.github.ivoryprd.shoten.dict

import io.github.ivoryprd.shoten.lookup.Language
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

class DictionaryUpdatesTest {
    private fun dictionary(title: String, revision: String, indexUrl: String? = null) = InstalledDictionary(
        id = title, title = title, revision = revision, language = Language.JAPANESE, enabled = true, source = "",
        terms = 1, termMeta = 0, kanji = 0, isUpdatable = indexUrl != null, indexUrl = indexUrl,
        downloadUrl = "https://example.org/old.zip", url = null, attribution = null, description = null, installedAt = 0,
    )

    private fun date(s: String) = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.parse(s)!!.time

    private val jitendex = dictionary("Jitendex.org [2026-10-03]", "2026.10.03.0", "https://jitendex.org/static/yomitan.json")
    private val cedict = dictionary("CC-CEDICT", "2026-10-30")

    private fun updates(revision: String, modified: Long?) = DictionaryUpdates(
        fetchText = { """{"title":"Jitendex.org","revision":"$revision","downloadUrl":"https://example.org/new.zip"}""" },
        lastModified = { modified },
    )

    @Test
    fun jitendexByItsIndex() {
        val update = updates("2026.11.01.0", null).check(jitendex)!!
        assertEquals("2026.11.01.0", update.revision)
        assertEquals("https://example.org/new.zip", update.downloadUrl)
        assertNull(updates("2026.10.03.0", null).check(jitendex))
        // Never back to an older one.
        assertNull(updates("2026.09.01.0", null).check(jitendex))
    }

    @Test
    fun cedictByTheDateOfTheExport() {
        assertEquals("2026-11-02", updates("", date("2026-11-02 09:16")).check(cedict)!!.revision)
        // Exported the day after its date: the same version.
        assertNull(updates("", date("2026-10-31 09:16")).check(cedict))
        assertNull(updates("", null).check(cedict))
    }

    /** GitHub's description of a release, as far as it matters. */
    private fun release(vararg files: String) = files.joinToString(",", """{"tag_name":"2.0.0","assets":[""", "]}") {
        """{"name":"$it","updated_at":"2027-02-05T10:00:00Z","browser_download_url":"https://github.com/dict/$it"}"""
    }

    @Test
    fun krdictByItsLatestRelease() {
        val krdict = dictionary("KRDICT EN", "krdict_ko-en_261203")
        fun check(d: InstalledDictionary, release: String) = DictionaryUpdates({ if (it == Krdict.LATEST_URL) release else "" }, { null }).let { u -> if (u.canUpdate(d)) u.check(d) else null }
        val newer = release("IPA.Korean.Pronunciation.270110.zip", "KO-EN.KRDICT.-.no.examples.270110.zip", "KO-EN.KRDICT.270110.zip", "KO-ES.KRDICT.270110.zip")
        val update = check(krdict, newer)!!
        assertEquals("https://github.com/dict/KO-EN.KRDICT.270110.zip", update.downloadUrl)
        assertEquals("krdict_ko-en_270110", update.revision)
        assertNull(check(krdict, release("KO-EN.KRDICT.261203.zip")))
        assertNull(check(krdict, release("KO-JA.KRDICT.270110.zip")))
        // Without a date in the name (as it was once), by when the file was put there.
        assertEquals("krdict_ko-en_270205", check(krdict, release("KO-EN.KRDICT.No.Examples.zip", "KO-EN.KRDICT.zip"))!!.revision)
        // The one without examples isn't replaced by the one with them.
        assertNull(check(dictionary("KRDICT EN", "krdict_ko-en_261203_no-examples"), newer))
    }

    @Test
    fun krdictIsDownloadedEvenIfTheNewestIsNotKnown() {
        assertEquals("https://github.com/dict/KO-EN.KRDICT.270110.zip", Krdict.newestUrl { release("KO-EN.KRDICT.270110.zip") })
        assertEquals(Krdict.KNOWN_URL, Krdict.newestUrl { throw java.io.IOException("HTTP 403") })
        assertEquals(Krdict.KNOWN_URL, Krdict.newestUrl { """{"message":"Not Found"}""" })
    }

    @Test
    fun onlyDictionariesThatCanBeUpdated() {
        val other = dictionary("Some dictionary", "1")
        val checker = updates("2026.11.01.0", date("2026-11-02 09:16"))
        assertFalse(checker.canUpdate(other))
        assertTrue(checker.canUpdate(jitendex) && checker.canUpdate(cedict))
        assertEquals(listOf(jitendex.title, cedict.title), checker.check(listOf(jitendex, other, cedict)).map { it.dictionary.title })
        // A failed check leaves the dictionary out.
        val offline = DictionaryUpdates({ throw java.io.IOException("offline") }, { throw java.io.IOException("offline") })
        assertTrue(offline.check(listOf(jitendex, cedict)).isEmpty())
    }

    @Test
    fun revisions() {
        assertTrue(DictionaryUpdates.isNewer("2026.11.01.0", "2026.10.03.0"))
        assertTrue(DictionaryUpdates.isNewer("2026.10.03.1", "2026.10.03"))
        assertFalse(DictionaryUpdates.isNewer("2026.10.03", "2026.10.03.0"))
        assertTrue(DictionaryUpdates.isNewer("v2", "v1"))
        assertFalse(DictionaryUpdates.isNewer("v1", "v1"))
    }
}
