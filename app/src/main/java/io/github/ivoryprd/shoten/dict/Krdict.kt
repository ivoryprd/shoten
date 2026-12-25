package io.github.ivoryprd.shoten.dict

import io.github.ivoryprd.shoten.util.Json

/**
 * The Korean learners' dictionary of the National Institute of Korean Language (KRDICT), made into
 * a Yomitan dictionary by Lyroxide (https://github.com/Lyroxide/yomitan-ko-dic). It doesn't name an
 * index to update from, and its files have their date in the name, so the newest one is looked up
 * in GitHub's description of the latest release.
 */
object Krdict {
    const val TITLE = "KRDICT EN"
    const val LATEST_URL = "https://api.github.com/repos/Lyroxide/yomitan-ko-dic/releases/latest"

    /** The file to download if the newest can't be looked up. */
    const val KNOWN_URL = "https://github.com/Lyroxide/yomitan-ko-dic/releases/download/2.0.0/KO-EN.KRDICT.261203.zip"

    private const val FILE = "KO-EN.KRDICT"

    /** A version of the dictionary: its [date] (as yymmdd) and where it is. */
    data class Version(val date: String, val url: String)

    /** The Korean-English dictionary with example sentences in [release] (GitHub's JSON), or null if it isn't there. */
    fun find(release: String): Version? {
        val assets = (Json.parse(release) as? Map<*, *>)?.get("assets") as? List<*> ?: return null
        return assets.filterIsInstance<Map<*, *>>().firstNotNullOfOrNull { asset ->
            val name = asset["name"] as? String ?: return@firstNotNullOfOrNull null
            if (!name.startsWith(FILE) || name.contains("examples", ignoreCase = true) || !name.endsWith(".zip")) return@firstNotNullOfOrNull null
            val url = asset["browser_download_url"] as? String ?: return@firstNotNullOfOrNull null
            // By its name, or else when the file was last replaced (2026-12-03T14:56:00Z).
            val date = dateOf(name) ?: (asset["updated_at"] as? String)?.take(10)?.replace("-", "")?.drop(2) ?: return@firstNotNullOfOrNull null
            Version(date, url)
        }
    }

    /** Where to download the newest version from. */
    fun newestUrl(fetchText: (url: String) -> String): String =
        runCatching { find(fetchText(LATEST_URL)) }.getOrNull()?.url ?: KNOWN_URL

    /** The date (yymmdd) in a file name or revision (krdict_ko-en_261203). */
    fun dateOf(s: String): String? = Regex("(?<!\\d)\\d{6}(?!\\d)").find(s)?.value
}
