#!/usr/bin/env python3
"""Generates the table of hanja that the app shows with Korean words (app/src/main/assets/hanja.txt).

For each hanja: its Korean names (meaning and reading: 배울 학), its meaning in English, the number
of strokes, and whether it is one of the 1,800 taught in schools. The names are from libhangul's
hanja.txt (© 2005, 2006 Choe Hwanjin, BSD license); the readings, meanings and strokes are from the
Unihan database (© Unicode, Inc., Unicode License v3). Both notices are written to the table.

Usage: hanja_table.py HANJA_TXT UNIHAN_ZIP KRDICT_ZIP OUT_FILE
  HANJA_TXT   data/hanja/hanja.txt of https://github.com/libhangul/libhangul
  UNIHAN_ZIP  https://www.unicode.org/Public/UCD/latest/ucd/Unihan.zip
  KRDICT_ZIP  the KRDICT dictionary for Yomitan that the app downloads; only used to tell the names
              that are common words from the odd ones (libhangul lists up to nine for a reading)
"""
import collections
import json
import re
import sys
import unicodedata
import zipfile

NAMES = 3      # most names for a reading (one less if there are several readings)
READINGS = 4   # most readings
MEANING = 90   # most characters of the English meaning
LINKS = {'絕': '絶', '豐': '豊', '姊': '姉', '晚': '晩', '兔': '兎', '教': '敎'}  # variants that Unihan doesn't link
VARIANTS = ['kZVariant', 'kSemanticVariant', 'kSpecializedSemanticVariant', 'kTraditionalVariant', 'kSimplifiedVariant']

UNICODE_NOTICE = """\
UNICODE LICENSE V3

COPYRIGHT AND PERMISSION NOTICE

Copyright © 1991-2026 Unicode, Inc.

NOTICE TO USER: Carefully read the following legal agreement. BY
DOWNLOADING, INSTALLING, COPYING OR OTHERWISE USING DATA FILES, AND/OR
SOFTWARE, YOU UNEQUIVOCALLY ACCEPT, AND AGREE TO BE BOUND BY, ALL OF THE
TERMS AND CONDITIONS OF THIS AGREEMENT. IF YOU DO NOT AGREE, DO NOT
DOWNLOAD, INSTALL, COPY, DISTRIBUTE OR USE THE DATA FILES OR SOFTWARE.

Permission is hereby granted, free of charge, to any person obtaining a
copy of data files and any associated documentation (the "Data Files") or
software and any associated documentation (the "Software") to deal in the
Data Files or Software without restriction, including without limitation
the rights to use, copy, modify, merge, publish, distribute, and/or sell
copies of the Data Files or Software, and to permit persons to whom the
Data Files or Software are furnished to do so, provided that either (a)
this copyright and permission notice appear with all copies of the Data
Files or Software, or (b) this copyright and permission notice appear in
associated Documentation.

THE DATA FILES AND SOFTWARE ARE PROVIDED "AS IS", WITHOUT WARRANTY OF ANY
KIND, EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF
MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT OF
THIRD PARTY RIGHTS.

IN NO EVENT SHALL THE COPYRIGHT HOLDER OR HOLDERS INCLUDED IN THIS NOTICE
BE LIABLE FOR ANY CLAIM, OR ANY SPECIAL INDIRECT OR CONSEQUENTIAL DAMAGES,
OR ANY DAMAGES WHATSOEVER RESULTING FROM LOSS OF USE, DATA OR PROFITS,
WHETHER IN AN ACTION OF CONTRACT, NEGLIGENCE OR OTHER TORTIOUS ACTION,
ARISING OUT OF OR IN CONNECTION WITH THE USE OR PERFORMANCE OF THE DATA
FILES OR SOFTWARE.

Except as contained in this notice, the name of a copyright holder shall
not be used in advertising or otherwise to promote the sale, use or other
dealings in these Data Files or Software without prior written
authorization of the copyright holder."""


def read_names(path):
    """libhangul's names by hanja and reading, and the notice at the start of the file."""
    names = collections.defaultdict(dict)
    notice = []
    with open(path, encoding='utf-8') as f:
        for line in f:
            line = line.rstrip('\n')
            if line.startswith('#'):
                notice.append(line[1:].strip(' '))
                continue
            parts = line.split(':')
            if len(parts) < 3 or len(parts[1]) != 1 or not parts[2].strip():
                continue
            reading = parts[0]
            list_ = names[parts[1]].setdefault(reading, [])
            for name in parts[2].split(','):
                name = ' '.join(name.split())
                # Skips "the same as 絕" and the like.
                if not name or re.search('[\u3400-\u9fff\uf900-\ufaff]', name):
                    continue
                # A few leave out the reading at the end.
                if name[-1] != reading and not (name[-1] in (word_start(reading), ) or word_start(name[-1]) == reading):
                    name += ' ' + reading
                if name not in list_:
                    list_.append(name)
    return names, notice


def read_unihan(path):
    data = collections.defaultdict(dict)
    with zipfile.ZipFile(path) as z:
        for name in z.namelist():
            for line in z.read(name).decode('utf-8').split('\n'):
                if line.startswith('U+'):
                    code, key, value = line.split('\t', 2)
                    data[chr(int(code[2:], 16))][key] = value
    return data


def read_stars(path):
    """How common each word is, by the stars KRDICT gives it (0 to 3)."""
    stars = {}
    with zipfile.ZipFile(path) as z:
        for name in z.namelist():
            if re.fullmatch(r'term_bank_\d+\.json', name):
                for row in json.loads(z.read(name)):
                    stars[row[0]] = max(stars.get(row[0], 0), row[4] // 100)
    return stars


def letters(syllable):
    i = ord(syllable) - 0xAC00
    return i // 588, i // 28 % 21, i % 28


def dictionary_forms(word):
    """What [word], the last word of a name, can be a form of: 다닐 is from 다니다, 즐거울 from 즐겁다."""
    last = word[-1]
    code = ord(last)
    tail = letters(last)[2]
    forms = [word]
    if tail == 8:  # ㄹ
        forms += [word + '다', word[:-1] + chr(code - 8) + '다']
        if last == '을' and len(word) > 1:
            before = ord(word[-2])
            forms.append(word[:-1] + '다')
            if letters(word[-2])[2] == 0:
                forms.append(word[:-2] + chr(before + 19) + '다')  # 지을: 짓다
            if letters(word[-2])[2] == 8:
                forms.append(word[:-2] + chr(before - 1) + '다')  # 들을: 듣다
        if last == '울' and len(word) > 1 and letters(word[-2])[2] == 0:
            forms.append(word[:-2] + chr(ord(word[-2]) + 17) + '다')  # 즐거울: 즐겁다
    if tail == 4:  # ㄴ
        forms += [word[:-1] + chr(code - 4) + '다', word[:-1] + '다']
    return forms


def ranked(list_, reading, stars):
    """[list_] with the first name, then those with the reading itself in them (전할 전), then other common words."""
    def common(name):
        word = name.rsplit(' ', 1)[0].split(' ')[-1]
        return max(stars.get(f, -1) for f in dictionary_forms(word))
    rest = [n for n in list_[1:] if common(n) >= 1 and n.count(' ') == 1]
    same = [n for n in rest if reading in n[:-1] or word_start(reading) in n[:-1]]
    same.sort(key=lambda n: -common(n))
    return list_[:1] + same + [n for n in rest if n not in same]


def word_start(syllable):
    """How [syllable] sounds at the start of a word in South Korea: 녀 becomes 여, 락 becomes 낙."""
    lead, vowel, tail = letters(syllable)
    fronted = vowel in (2, 3, 6, 7, 12, 17, 20)  # ㅑ ㅒ ㅕ ㅖ ㅛ ㅠ ㅣ
    if lead == 5:  # ㄹ
        lead = 11 if fronted else 2
    elif lead == 2 and fronted:  # ㄴ
        lead = 11
    return chr(0xAC00 + (lead * 21 + vowel) * 28 + tail)


def readings_of(char, names, unihan, stars):
    """The readings of [char], the ones taught in schools first, each with the names it has."""
    found = {}
    for item in unihan[char].get('kHangul', '').split():
        reading, _, source = item.partition(':')
        reading = unicodedata.normalize('NFC', reading)
        if len(reading) == 1:
            found[reading] = 0 if 'E' in source else 1 if 'N' in source else 2
    for reading in names.get(char, {}):
        found.setdefault(reading, 3)
    order = sorted(found, key=lambda r: found[r])
    out = []
    for reading in order:
        # 여 is only how 녀 is read at the start of a word.
        if any(other != reading and word_start(other) == reading for other in order):
            continue
        list_ = names.get(char, {}).get(reading) or names.get(char, {}).get(word_start(reading)) or []
        # The names can still be written with the other reading.
        list_ = [n[:-1] + reading for n in list_]
        out.append((reading, ranked(list(dict.fromkeys(list_)), reading, stars)))
    named = [r for r in out if r[1]]
    return named or out


def variants_of(char, unihan):
    out = [LINKS[char]] if char in LINKS else []
    for key in VARIANTS:
        for item in unihan[char].get(key, '').split():
            other = chr(int(item.split('<')[0][2:], 16))
            if other != char and other not in out:
                out.append(other)
    return out


def meaning_of(char, unihan):
    text = unihan[char].get('kDefinition', '')
    text = re.sub(r'\((?:same|interchangeable|a variant|variant|non-classical|corrupted|simplified|ancient|standard|an ancient)[^)]*\)\s*', '', text)
    text = re.sub(r'\s*U\+[0-9A-F]{4,5}\s*', ' ', text)
    parts = [p.strip(' ,') for p in text.split(';')]
    parts = [p for p in parts if p and not re.search(r'\bCant\.|surname$|KangXi|radical|lunar mansion|determinative star|hexagram|trigram|^same as', p)] or [p for p in parts if p]
    out = ''
    for p in parts:
        if out and len(out) + len(p) + 2 > MEANING:
            break
        out += ('; ' if out else '') + p
    if len(out) > MEANING:
        out = out[:MEANING].rsplit(',', 1)[0].rsplit(' ', 1)[0].rstrip(' ,;') if ',' not in out[:MEANING] else out[:MEANING].rsplit(',', 1)[0]
    return out


def main():
    if len(sys.argv) != 5:
        sys.exit(__doc__)
    names, notice = read_names(sys.argv[1])
    unihan = read_unihan(sys.argv[2])
    stars = read_stars(sys.argv[3])

    lines = []
    for char in sorted(set(names) | {c for c, v in unihan.items() if 'kHangul' in v}):
        # Compatibility characters are looked up as the ones they stand for.
        if unicodedata.normalize('NFC', char) != char or char not in unihan:
            continue
        readings = readings_of(char, names, unihan, stars)
        meaning = meaning_of(char, unihan)
        for other in variants_of(char, unihan):
            theirs = readings_of(other, names, unihan, stars)
            ours = {r for r, _ in readings}
            if not any(n for _, n in readings) and any(n and r in ours for r, n in theirs):
                readings = [(r, n) for r, n in theirs if r in ours]
            meaning = meaning or meaning_of(other, unihan)
        if not readings or not (meaning or any(n for _, n in readings)):
            continue
        shown = []
        most = NAMES if len(readings) == 1 else NAMES - 1
        for reading, list_ in readings[:READINGS]:
            start = word_start(reading)
            suffix = f'({start})' if start != reading else ''
            shown.append(', '.join(n + suffix for n in list_[:most]) or reading + suffix)
        strokes = unihan[char].get('kTotalStrokes', '0').split()[0]
        basic = 'B' if 'kKoreanEducationHanja' in unihan[char] else ''
        lines.append('\t'.join([char, ' · '.join(shown), meaning, strokes, basic]).rstrip('\t'))

    with open(sys.argv[4], 'w', encoding='utf-8') as f:
        f.write('# Hanja, their Korean names, meanings, strokes, and B for those taught in schools.\n')
        f.write('# Generated by tools/hanja_table.py.\n#\n')
        f.write('# The Korean names are from hanja.txt of libhangul (https://github.com/libhangul/libhangul):\n#\n')
        f.writelines(f'# {line}'.rstrip() + '\n' for line in notice)
        f.write('#\n# The readings, meanings and strokes are from the Unihan database (https://www.unicode.org/charts/unihan.html):\n#\n')
        f.writelines(f'# {line}'.rstrip() + '\n' for line in UNICODE_NOTICE.split('\n'))
        f.write('\n'.join(lines) + '\n')
    print(len(lines), 'hanja')


main()
