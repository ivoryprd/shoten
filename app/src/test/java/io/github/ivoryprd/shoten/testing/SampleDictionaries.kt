package io.github.ivoryprd.shoten.testing

import io.github.ivoryprd.shoten.dict.DictionaryInstaller
import io.github.ivoryprd.shoten.dict.DictionaryRepository
import io.github.ivoryprd.shoten.dict.InstalledDictionary
import io.github.ivoryprd.shoten.dict.importer.ImportProgress
import io.github.ivoryprd.shoten.util.Json
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Writes a Yomitan dictionary of [words] (each with its reading and meanings) to a file in [dir]. */
fun yomitanZip(dir: File, title: String, words: List<List<String>>, revision: String = "1", language: String = "ja"): File {
    val file = File(dir, "${System.nanoTime()}.zip")
    val terms = words.mapIndexed { i, word -> listOf(word[0], word[1], "", "", 0, word.drop(2), i + 1, "") }
    ZipOutputStream(file.outputStream()).use { out ->
        for ((name, content) in listOf(
            "index.json" to Json.write(mapOf("title" to title, "revision" to revision, "format" to 3, "sourceLanguage" to language)),
            "term_bank_1.json" to Json.write(terms),
        )) {
            out.putNextEntry(ZipEntry(name))
            out.write(content.toByteArray())
            out.closeEntry()
        }
    }
    return file
}

/** Installs such a dictionary. */
fun DictionaryRepository.installSample(dir: File, title: String, vararg words: List<String>, revision: String = "1", language: String = "ja"): InstalledDictionary =
    DictionaryInstaller(this).install(yomitanZip(dir, title, words.toList(), revision, language), ImportProgress.None)
