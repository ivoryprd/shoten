#!/usr/bin/env python3
"""Makes the app's tables of common words, app/src/main/assets/frequency/{ja,zh}.txt.

Usage: word_frequency.py WORDFREQ_DATA JITENDEX_ZIP CEDICT_ZIP OUT_DIR

WORDFREQ_DATA is the wordfreq/data directory of the wordfreq package (https://pypi.org/project/wordfreq/,
data under CC BY-SA 4.0). It lists words by how often they are used in subtitles, books, the web,
news and Wikipedia; the tables keep those that are headwords in CC-CEDICT, or how entries of
Jitendex are mainly written. Words rarer than one in a million are only added if Jitendex marks them
as common (★). Each line has the words of one step in frequency, the commonest first (see
WordFrequencies.kt).

Needs msgpack.
"""
import gzip
import json
import math
import re
import sys
import unicodedata
import zipfile
from pathlib import Path

import msgpack

# What the tables begin with.
HEADER = """\
# Common words of {language}. Each line has those of one step in frequency, the commonest first.
# Made by tools/word_frequency.py from the data of wordfreq 3.1.1 by Robyn Speer
# (https://github.com/rspeer/wordfreq, https://doi.org/10.5281/zenodo.7199437), which is licensed
# under CC BY-SA 4.0 (https://creativecommons.org/licenses/by-sa/4.0/), and so is this table. It was
# changed: only headwords of {dictionary} (CC BY-SA 4.0) are here, and their frequencies are
# {how}.
# The frequencies of wordfreq come from Wikipedia (https://www.wikipedia.org), OpenSubtitles
# (http://www.opensubtitles.org) by way of OPUS (http://opus.nlpl.eu/OpenSubtitles.php),
{sources}
"""
JAPANESE = {
    'language': 'Japanese',
    'dictionary': 'Jitendex (https://jitendex.org)',
    'how': 'rounded, put together from the forms of a word, or estimated from its parts',
    'sources': '# web pages (OSCAR), Twitter and Reddit.',
}
CHINESE = {
    'language': 'Chinese',
    'dictionary': 'CC-CEDICT (https://cc-cedict.org)',
    'how': 'rounded',
    'sources': """\
# SUBTLEX-CH (Cai & Brysbaert 2010, https://doi.org/10.1371/journal.pone.0010729; the SUBTLEX lists
# are freely available at http://crr.ugent.be/programs-data/subtitle-frequencies), Google Books
# Ngrams (http://books.google.com/ngrams), news, web pages (OSCAR), Twitter and the word list of
# Jieba.""",
}

# Frequencies are in centibels: -300 is a word in every thousand.
TOP, STEP, STEPS = -250, 15, 37

# How much rarer a word is than its parts for each place where it is split, as wordfreq has it.
SPLIT = 10

# The endings that the tokenizer behind the Japanese list splits off verbs and adjectives: 行かない
# is counted as 行か and ない, so 行く has to be put together from its stems.
GODAN = {
    'う': 'わいっえお', 'く': 'かきいけこ', 'ぐ': 'がぎいげご', 'す': 'さしせそ', 'つ': 'たちってと',
    'ぬ': 'なにんねの', 'ぶ': 'ばびんべぼ', 'む': 'まみんめも', 'る': 'らりっれろ',
}


def word_list(path):
    data = msgpack.load(gzip.open(path), raw=False)
    assert data[0] == {'format': 'cB', 'version': 1}, data[0]
    return {word: 10 ** (-cb / 100) for cb, words in enumerate(data[1:]) for word in words}


def stems(word, rules):
    if len(word) > 1 and 'v1' in rules and word.endswith('る'):
        return [word[:-1] + end for end in ('', 'れ', 'ろ', 'よ')]
    if len(word) > 1 and 'v5' in rules and word[-1] in GODAN:
        irregular = [word[:-1] + 'っ'] if word in ('行く', 'いく', '逝く') else []
        return [word[:-1] + end for end in GODAN[word[-1]]] + irregular
    if len(word) > 1 and 'adj-i' in rules and word.endswith('い'):
        return [word[:-1] + end for end in ('く', 'かっ', 'けれ', 'かろ', 'き')]
    return []


def count(word, counts):
    """How often a word is used, which wordfreq has in lower case, half width and with zeros for larger numbers."""
    word = unicodedata.normalize('NFKC', word).lower()
    if len(word) > 1 and word.isdecimal():
        return counts.get('0' * len(word), 0) / 10 ** len(word)
    return counts.get(word, 0)


def estimate(word, counts):
    """How often a word is used that the tokenizer always splits: 洗濯機 is counted as 洗濯 and 機."""
    best = 0
    # Of each beginning of the word, the lowest sum of 1/frequency of the parts it can be split into.
    sums = {0: 0}
    for splits in range(len(word)):
        longer = {}
        for start, total in sums.items():
            for end in range(start + 1, len(word) + 1):
                if f := count(word[start:end], counts):
                    longer[end] = min(longer.get(end, math.inf), total + 1 / f)
        sums = longer
        if len(word) in sums:
            best = max(best, 1 / sums[len(word)] / SPLIT ** splits)
    return best


def japanese(counts, more, jitendex):
    words, common, entries = {}, set(), set()
    with zipfile.ZipFile(jitendex) as z:
        for number in range(1, sum('term_bank' in name for name in z.namelist()) + 1):
            for expression, reading, tags, rules, _, glossary, entry, _ in json.loads(z.read(f'term_bank_{number}.json')):
                # The first way to write it is the main one, unless it is usually written in kana.
                if entry in entries:
                    continue
                entries.add(entry)
                usually_kana = '"code": "uk"' in json.dumps(glossary)
                for word in [expression, reading] if usually_kana and reading else [expression]:
                    words.setdefault(word, set()).update(rules.split())
                if '★' in tags:
                    common.add(expression)

    def frequency(word, rules):
        forms = {word, *stems(word, rules)}
        f = sum(count(form, counts) for form in forms)
        if f or word not in common:
            return f
        return sum(count(form, more) for form in forms) or sum(estimate(form, more) for form in forms)
    return {word: frequency(word, ' '.join(rules)) for word, rules in words.items()}


def chinese(counts, cedict):
    with zipfile.ZipFile(cedict) as z:
        text = z.read(z.namelist()[0]).decode('utf-8')
    simplified = re.findall(r'^\S+ (\S+) \[', text, re.M)
    return {w: counts.get(w, 0) for w in simplified}


def write(path, header, frequencies):
    lines = [[] for _ in range(STEPS)]
    for word, f in frequencies.items():
        step = max(0, math.ceil((TOP - 100 * math.log10(f)) / STEP)) if f > 0 else STEPS
        if step < STEPS:
            lines[step].append(word)
    text = HEADER.format(**header) + ''.join(' '.join(sorted(line)) + '\n' for line in lines)
    path.write_text(text, encoding='utf-8')
    print(path, sum(map(len, lines)), 'words in', len(lines), 'steps,', len(text.encode()), 'bytes,', len(gzip.compress(text.encode(), 9)), 'compressed')


def main():
    data, jitendex, cedict, out = sys.argv[1:]
    out = Path(out)
    out.mkdir(parents=True, exist_ok=True)
    lists = {name: word_list(Path(data) / f'{name}.msgpack.gz') for name in ('small_ja', 'large_ja', 'small_zh')}
    write(out / 'ja.txt', JAPANESE, japanese(lists['small_ja'], lists['large_ja'], jitendex))
    write(out / 'zh.txt', CHINESE, chinese(lists['small_zh'], cedict))


if __name__ == '__main__':
    main()
