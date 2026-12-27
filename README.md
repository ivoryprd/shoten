<h1 align="center">Shoten 書店</h1>

<p align="center">
  <b>A lightweight pop-up dictionary for Japanese, Chinese and Korean that works on top of any Android app.</b><br>
  Hold the home button, tap a word, read the definition.
</p>

<p align="center">
  <a href="https://github.com/ivoryprd/shoten/releases/latest"><img alt="Latest release" src="https://img.shields.io/github/v/release/ivoryprd/shoten?label=download&color=1a62d6"></a>
  <a href="https://github.com/ivoryprd/shoten/actions/workflows/build.yml"><img alt="Build" src="https://img.shields.io/github/actions/workflow/status/ivoryprd/shoten/build.yml?label=build"></a>
  <img alt="Android 8.0+" src="https://img.shields.io/badge/Android-8.0%2B-3ddc84?logo=android&logoColor=white">
  <img alt="APK size" src="https://img.shields.io/badge/APK-1.8%20MB-555">
</p>

<p align="center">
  <img src="docs/images/word.png" width="360" align="top" alt="Looking up 勉強: Jitendex entry with furigana, senses and examples, and its kanji below">
  &nbsp;
  <img src="docs/images/korean.png" width="360" align="top" alt="Looking up 학교에서: the word 학교 with its hanja 學校 above it, the particle explained, and both hanja below">
</p>

Open Shoten with the assist gesture (holding the home button or the gesture handle, like Gemini or
Circle to Search on Pixel phones). The screen freezes, its text is recognized on-device, and tapping or
sliding over a word shows its dictionary entry.

## Features

- **Screen lookup (OCR)**: on-device text recognition with Google ML Kit (Japanese, Chinese and Korean models).
  Tap a character to look up the text from there, or slide your finger along a line to scan word by word.
  Words split by a line break are found across it, and vertical text (manga, vertical novels) is read
  column by column, which is far more reliable, even for small lettering and text on screentone. Misread characters can be corrected
  with a tap: Shoten suggests the characters that look like the one on the screen.
- **Yomitan-style lookups**: the longest matching word wins, Japanese conjugations are resolved
  (食べさせられなかった → 食べる, *causative › passive/potential › negative › past*), katakana and common
  OCR mistakes (コ一ヒ一 → コーヒー) are handled.
- **Korean words taken apart**: tap anywhere in a word, and its particles, endings and irregular stems are
  resolved (학교에서는 → 학교, *에서 at, from › 은/는 topic*; 도와주셨어요 → 도와주다, *honorific › past ›
  polite*; 추워서 → 춥다). The **hanja** are shown over the word like furigana: tap one for its meanings
  and Korean name (배울 학).
- **Reverse lookup**: turn on **⇄** in the search box, type English, and get the Japanese, Chinese or Korean
  words that mean it, the closest and commonest first (*gave up* → 諦める, 放弃, 포기하다).
- **Dictionaries**: one-tap download of [Jitendex](https://jitendex.org) (modern Japanese–English
  dictionary based on JMdict), [CC-CEDICT](https://cc-cedict.org) (Chinese–English, simplified and
  traditional headwords) and [KRDICT](https://krdict.korean.go.kr) (the Korean–English learners'
  dictionary of the National Institute of Korean Language). Any **Yomitan dictionary** (.zip) can be
  imported: term dictionaries, frequency lists, pitch accents and kanji dictionaries. Their rich
  formatting (part-of-speech tags, example sentences, cross references, spelling tables, images) is
  rendered natively.
- **Also works without the assistant**: select text in any app and choose *Look up in Shoten*, share a
  screenshot or image to Shoten, or use the search box in the app.
- **Lightweight**: no AndroidX, no WebView, no Compose. The standard APK is about 1.8 MB; lookups take a
  few milliseconds; OCR models are released from memory a few minutes after use.

## Installing

Download the APK from the [latest release](https://github.com/ivoryprd/shoten/releases/latest) and open
it on your phone (allow installing apps from your browser or file manager when asked). There are two
variants:

| Variant | Size | OCR models |
| --- | --- | --- |
| `shoten-<version>.apk` (recommended) | ~1.8 MB | Downloaded by Google Play services on first use (needs Play services, as on every Pixel). |
| `shoten-<version>-offline.apk` | ~46 MB | Bundled in the APK. Works on devices without Google Play services. |

Newer releases install over older ones and keep your dictionaries. Only the latest release is kept.

## Setup

1. Open Shoten and download the dictionaries for the languages you read: **Jitendex** (Japanese),
   **CC-CEDICT** (Chinese) or **KRDICT** (Korean). They are installed in the background (Jitendex takes a
   few minutes and uses about 110 MB).
2. Tap **Choose Shoten as digital assistant** and select Shoten under *Digital assistant app*
   (Settings › Apps › Default apps › Digital assistant app).
3. In the same settings screen keep **Use text from screen** and **Use screenshot** turned on. Android
   only gives the assistant a screenshot when both are enabled.
4. Use the assist gesture in any app:
   - **Pixel phones:** long-pressing the handle/home button opens *Circle to Search* while that feature is on.
     Turn off *Hold handle for Circle to Search* (or *Hold Home for Circle to Search*) in
     Settings › System › Navigation mode, and the long press opens your digital assistant — Shoten.
   - Other options, depending on the device: swipe up diagonally from a bottom corner, or hold the power
     button when it is set to open the digital assistant.

Android does not let third-party apps replace *Circle to Search* itself; Shoten uses the official digital
assistant API, which is what the gesture falls back to once Circle to Search is turned off.

### Using the screen lookup

- Tap a character: the text from there on is looked up and the matched word is highlighted. Korean has
  spaces between words, so there the word you tapped in is looked up as a whole.
- Slide your finger along the text to scan continuously (handy in games).
- The result card slides up from the bottom (in landscape, on the side you didn't touch); if it would
  cover the selected text, the screenshot slides out of its way.
- Text that wraps onto the next line (or the next column of vertical text) is read as one, so words
  split by a line break are found.
- Tap a cross-reference inside a definition to look it up; back returns to the previous result.
- If a character was read wrong, tap it in the text at the top of the card (or tap ✎): Shoten suggests
  what it may be, comparing the character on the screen with every common kana and kanji (or hanzi, or
  Hangul syllable). The ones that make a dictionary word with the text around them come first, common
  words before rare ones (末来 → 未来, 高佼生 → 高校生), and are highlighted. ⌫ deletes a stray character.
  The lookup, the highlight and *Copy all text* use the corrected text.
- The chip at the top shows the language the screen is read in; tap it to pick 日本語, 中文 or 한국어
  yourself. In automatic mode Shoten finds it out from the text, among the languages you have
  dictionaries for.
- Vertical text that ML Kit finds is read again column by column: the columns are found in the
  screenshot, cut into their characters' cells and read as horizontal lines, which ML Kit reads much
  more reliably than vertical text. Where the two readings differ, the character that looks more like
  the one on the screen is kept. The 縦 button (also in Settings) reads all text this way, for columns
  ML Kit doesn't recognize as vertical (small lettering, short columns in speech bubbles, screentone).
- Selection boxes are fitted to the characters in the screenshot: the boundaries between characters
  are placed in the gaps between them. Emoji are left out (ML Kit doesn't read them, or misreads
  them as characters), and English words keep their letters' own widths. On photos, gradients and
  patterned backgrounds the boxes follow whichever of the text's fill, outline or shadow lines up
  with what ML Kit read (or stay where ML Kit put them if none does), and the band behind subtitles
  isn't taken for text.
- Lines ML Kit is unsure of (unusual fonts, text on photos) are read again on their own: cut out, in
  gray and at the size ML Kit reads best, and, if it is still unsure, as outlined text with the
  letters filled in. The reading it is surest of is kept (one with fewer characters only if it is much
  surer). If it makes no sense of the screen at all, it reads it once more in gray, in which it finds
  the lines of bright, heavily outlined captions that it can miss in color.
- Tap outside the text, press back, or use the assist gesture again to close.

Apps that block screenshots (banking apps, DRM-protected video) can't be read.

### Reverse lookup

The **⇄** button in the search box (or the switch in Settings) turns it on and off. While it is on, English
is looked up by its meaning, in the language chosen beside the button:

<p align="center">
  <img src="docs/images/reverse.png" width="360" alt="Searching for give up: 諦める, 投げる, 思い切る and 譲る, each with the senses that match">
</p>

- Each word is listed with the senses that match. Tap it for its whole entry; back returns to the list.
- Phrases are found as well as words (*washing machine*, *look forward to*), and so are other forms of
  them (*went*, *children*, *colour*). The last word doesn't have to be finished.
- Words of the language itself are still looked up as usual, and so is all text while the button is off.
- It works for selected text and on the screen, too: in English text, tap a word to find its translations.

The dictionaries are prepared for it when it is first turned on, which takes a moment and about 10 MB
for Jitendex, CC-CEDICT and KRDICT together.

### Accuracy

Measured on rendered Japanese, Chinese (simplified and traditional) and Korean test lines, read as the
app reads a screenshot, tapping every character (the debug build's `BENCH` action):

| Lines | Taps that select the character tapped (ja / zh / ko) | Characters read right (ja / zh / ko) |
|---|---|---|
| System fonts, with emoji, English and colored words | 98% / 97% / 98% | 97% / 91% / 96% |
| Brush, display, pixel and handwriting-like fonts | 98% / 96% / 96% | 96% / 86% / 91% |
| On photos, gradients, paper and bands; outlined or shadowed | 98% / 91% / 99% | 97% / 93% / 92% |
| Those fonts on photos, outlined or shadowed | 92% / 92% / 89% | 85% / 89% / 81% |

Missed taps are mostly on characters ML Kit misreads, leaves out or adds.

## Dictionaries

The **Dictionaries** screen (the book at the top) lists the dictionaries you have and those to download. The
switches turn them on and off; the **⋮** menu moves a dictionary up or down (higher ones are shown first),
sets its language, shows its attribution or deletes it.

<p align="center">
  <img src="docs/images/dictionaries.png" width="360" alt="The Dictionaries screen: Jitendex and CC-CEDICT installed, KANJIDIC and KRDICT to download">
</p>

Jitendex (and other dictionaries that publish an update URL), CC-CEDICT and KRDICT are checked for updates
once a day when the screen is opened (the main screen checks weekly and says when there are updates);
**Update** or **Update all** installs them.

**KANJIDIC** is the [kanji dictionary](https://www.edrdg.org/wiki/index.php/KANJIDIC_Project) of the EDRDG
(over 10,000 kanji, from the [jmdict-yomitan](https://github.com/yomidevs/jmdict-yomitan) builds, which are
updated with it). With it, Japanese lookups also show the kanji of the word found: meanings, on and kun
readings (okurigana in gray), stroke count, school grade or jōyō/jinmeiyō, old JLPT level and frequency
rank. Tap a kanji in a headword to open just that kanji; back returns to the word.

<p align="center">
  <img src="docs/images/kanji.png" width="360" alt="The kanji 強 opened from the headword: meanings, readings, strokes, grade">
</p>

**KRDICT** is the learners' dictionary of the National Institute of Korean Language as
[made into a Yomitan dictionary by Lyroxide](https://github.com/Lyroxide/yomitan-ko-dic): about 55,000
entries with English definitions, levels (★), related words (tap to open) and example sentences, which
are folded away until you tap them. The hanja of the word found are listed below it as kanji are, with
their Korean names, meanings and stroke counts. They need no dictionary: a table of them is built in,
made from [libhangul](https://github.com/libhangul/libhangul) and
[Unihan](https://www.unicode.org/charts/unihan.html) data. (Hanja dictionaries can be imported as well.)

More Yomitan dictionaries — frequency lists (JPDB, BCCWJ), pitch accents (Kanjium), other kanji
dictionaries, other bilingual dictionaries — are listed at
[MarvNC/yomitan-dictionaries](https://github.com/MarvNC/yomitan-dictionaries) (**Find other dictionaries**).
Download the .zip and use **Import a file**. See [docs/yomitan.md](docs/yomitan.md) for what is supported and
what is planned.

Each dictionary keeps its own license; Shoten shows the attribution included with it. Jitendex and
CC-CEDICT are licensed under CC BY-SA 4.0, KANJIDIC under CC BY-SA 4.0 (EDRDG), KRDICT under CC BY-SA 2.0
KR. The built-in table of hanja contains data of libhangul (BSD license, © 2005, 2006 Choe Hwanjin) and
of the Unihan database (Unicode License v3); their notices are in
[the file](app/src/main/assets/hanja.txt).

Which words are common, by which the results of reverse lookup are sorted, is known from
[wordfreq](https://github.com/rspeer/wordfreq) by Robyn Speer. Its data (CC BY-SA 4.0) comes from Wikipedia,
[OpenSubtitles](http://www.opensubtitles.org/), the freely available
[SUBTLEX](http://crr.ugent.be/programs-data/subtitle-frequencies) lists of Marc Brysbaert et al.,
[Google Books Ngrams](http://books.google.com/ngrams), web pages and social media. The tables made from it for
[Japanese](app/src/main/assets/frequency/ja.txt) and [Chinese](app/src/main/assets/frequency/zh.txt) are
under the same license; for Korean, the levels of KRDICT are used.

## Privacy

Recognition and lookups happen entirely on the device; screenshots are never stored or uploaded. The
internet permission is only used to download dictionaries you choose (and, in the standard variant, Google
Play services downloads the OCR models).

## Building

Requirements: JDK 17 or newer and the Android SDK (Android Studio works out of the box).

```sh
./gradlew assembleStandardRelease   # app/build/outputs/apk/standard/release/
./gradlew assembleOfflineRelease    # bundled OCR models
./gradlew assembleDebug             # debug builds (installable next to release builds)
```

Release builds are minified with R8. To sign them with your own key, create `keystore.properties` in the
project root:

```properties
storeFile=/path/to/release.jks
storePassword=...
keyAlias=...
keyPassword=...
```

Without it, release builds are signed with the debug key. The offline variant can be limited to specific
ABIs to save space, e.g. `./gradlew assembleOfflineRelease -Pshoten.abiFilters=arm64-v8a`.

### Releases

Raising `versionName` in `app/build.gradle.kts` on the main branch publishes that version as a GitHub
release with signed APKs and deletes the older releases ([release.yml](.github/workflows/release.yml)).
It signs with the key in the repository secrets `SIGNING_KEYSTORE_BASE64`, `SIGNING_STORE_PASSWORD`,
`SIGNING_KEY_ALIAS` and `SIGNING_KEY_PASSWORD`; without them nothing is released.

### Tests

```sh
./gradlew testStandardDebugUnitTest lintStandardDebug
```

The unit tests cover the JSON parser, deinflection, the Korean parser, lookups, reverse lookups, importers,
glossary compression, CSS subset, OCR geometry, vertical text layout and character suggestions; Robolectric
tests cover the SQLite storage, rendering, the dictionaries screen and the correction panel. Tests against
the real dictionaries run when `SHOTEN_TEST_DATA` points to a directory containing `jitendex-yomitan.zip`,
`cedict.zip` and `krdict.zip` (they import all of Jitendex, check sentence lookups and searches by meaning,
and render every tenth entry).

## How it works

```
assist gesture ─► ShotenAssistService (VoiceInteractionService)
                  └─► ShotenSession: transparent full-screen window, receives the screenshot
                      └─► ScreenLookupView: frozen screenshot + ML Kit OCR (OcrEngine)
                          └─► tap ─► LookupEngine (deinflection, longest match)
                                     └─► DictionaryRepository (one SQLite file per dictionary)
                                         └─► ResultPresenter / GlossaryRenderer ─► ResultsView
```

- `lookup/` — scanning, Japanese deinflection rules, the Korean parser, furigana, hanja, pinyin. Pure
  Kotlin. The table of hanja (`app/src/main/assets/hanja.txt`) is generated by `tools/hanja_table.py`.
- `reverse/` — reverse lookup: an index of the words in the English glosses, the forms of English words, and
  how well a gloss matches what is searched for. Pure Kotlin. The tables of common words
  (`app/src/main/assets/frequency/`) are generated by `tools/word_frequency.py`.
- `dict/importer/` — streaming Yomitan and CC-CEDICT importers (Jitendex's 466 MB of JSON never has to
  fit in memory). Pure Kotlin.
- `dict/` — SQLite storage. Glossaries are deflated with a preset dictionary trained on each
  dictionary's own entries (Jitendex: 466 MB of JSON → 109 MB database including indexes).
- `render/` — structured content to Android spans: ruby (furigana), tag chips, lists, tables, images
  and a small CSS subset so dictionary styles (e.g. Jitendex's colored tags) apply.
- `ocr/`, `overlay/`, `assist/`, `ui/` — Android parts. The tables of similar-looking characters for
  corrections (`app/src/main/assets/similar/`) are generated by `tools/similar_chars.py` from Jitendex,
  CC-CEDICT and KRDICT (see the script for how to run it).
