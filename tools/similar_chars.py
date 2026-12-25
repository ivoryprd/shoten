#!/usr/bin/env python3
"""Generates the tables of visually similar characters that the app offers when correcting
recognized text (app/src/main/assets/similar/ja.txt, zh.txt and ko.txt).

The characters are the kana and the most common kanji (by how many Jitendex headwords use them),
the most common hanzi (by CC-CEDICT headwords) and the Hangul syllables in use (those of
KS X 1001). Each one's neighbors are the characters whose glyphs look most alike: blurred shapes
and stroke directions compared, as rendered by a Japanese, a Chinese and a Korean font (of
syllables that look about as much alike, those that KRDICT uses more often). Hand-made groups come
first: small and full-size kana, voiced kana, kana and kanji twins (ロ and 口), punctuation.

Usage: similar_chars.py ja JITENDEX_DIR OUT_DIR [FONT]
       similar_chars.py zh CEDICT_FILE OUT_DIR [FONT]
       similar_chars.py ko KRDICT_DIR OUT_DIR [FONT]
  JITENDEX_DIR  the unzipped Jitendex (Yomitan format) dictionary, with term_bank_*.json
  CEDICT_FILE   cedict_1_0_ts_utf-8_mdbg.txt(.gz)
  KRDICT_DIR    the unzipped KRDICT EN (Yomitan format) dictionary, with term_bank_*.json
  FONT          default: IPAGothic (fonts-ipafont-gothic), WenQuanYi Zen Hei (fonts-wqy-zenhei)
                or NanumGothic (fonts-nanum)
Needs numpy and Pillow.
"""
import collections
import glob
import gzip
import json
import math
import re
import sys

import numpy as np
from PIL import Image, ImageDraw, ImageFilter, ImageFont

KANJI = 3000     # most common kanji
HANZI = 5000     # most common hanzi (simplified and traditional)
NEIGHBORS = 6    # visual neighbors per character
CAP = 10         # most characters in a list
# Of Hangul, more look alike: syllables that differ in a single letter.
KO_NEIGHBORS = 10
KO_CAP = 16
KO_COMMON = 0.02  # how much more alike a syllable counts for being ten times as common

SIZE_PAIRS = 'ぁあ ぃい ぅう ぇえ ぉお っつ ゃや ゅゆ ょよ ゎわ ゕか ゖけ ァア ィイ ゥウ ェエ ォオ ッツ ャヤ ュユ ョヨ ヮワ ヵカ ヶケ'
VOICED = ('かが きぎ くぐ けげ こご さざ しじ すず せぜ そぞ ただ ちぢ つづ てで とど はばぱ ひびぴ ふぶぷ へべぺ ほぼぽ うゔ '
          'カガ キギ クグ ケゲ コゴ サザ シジ スズ セゼ ソゾ タダ チヂ ツヅ テデ トド ハバパ ヒビピ フブプ ヘベペ ホボポ ウヴ')
TWINS = 'へヘ べベ ぺペ りリ かカ がガ せセ もモ やヤ 口ロ 力カ 工エ 夕タ 卜ト 二ニ 八ハ 才オ 千チ 匕ヒ 三ミ 一ー'
JA_GROUPS = SIZE_PAIRS.split() + VOICED.split() + TWINS.split() + [
    '。.○o゜', '、,`', 'ー一-―〜', '・.', '「｢J', '」｣L', '！!', '？?', '（(', '）)', '：:',
]
KO_GROUPS = ['。.○o', ',、', '-ー―ㅡ一', '~〜', '!！', '?？', '(（', ')）', ':：', ';；']
ZH_GROUPS = ['。.○o', '，,、', '、,', '一-―', '！!', '？?', '（(', '）)', '：:', '；;', '「｢', '」｣', '已己巳', '日曰', '未末', '土士', '人入八']

SIZE = 64


def is_han(c):
    cp = ord(c)
    return 0x4E00 <= cp <= 0x9FFF or 0x3400 <= cp <= 0x4DBF


def kanji_by_frequency(jitendex):
    ja = collections.Counter()
    for path in glob.glob(jitendex + '/term_bank_*.json'):
        with open(path, encoding='utf-8') as f:
            for entry in json.load(f):
                ja.update(c for c in set(entry[0]) if is_han(c))
    return [c for c, _ in ja.most_common()]


def hanzi_by_frequency(cedict):
    zh = collections.Counter()
    opener = gzip.open if cedict.endswith('.gz') else open
    with opener(cedict, 'rt', encoding='utf-8') as f:
        for line in f:
            parts = line.split(' ', 2)
            if line.startswith('#') or len(parts) < 3:
                continue
            zh.update(c for c in set(parts[0] + parts[1]) if is_han(c))
    return [c for c, _ in zh.most_common()]


def hangul_in_use(krdict):
    """The 2,350 syllables of KS X 1001, which Korean text hardly ever goes beyond, and how common they are."""
    def is_in_use(c):
        try:
            return len(c.encode('euc_kr')) == 2
        except UnicodeEncodeError:
            return False
    ko = collections.Counter()
    for path in glob.glob(krdict + '/term_bank_*.json'):
        with open(path, encoding='utf-8') as f:
            ko.update(re.findall('[가-힣]', f.read()))
    return {c: ko[c] for c in map(chr, range(0xAC00, 0xD7A4)) if is_in_use(c)}


def render(ch, font):
    img = Image.new('L', (SIZE, SIZE), 0)
    # Placed by the font's em box (not the ink), so small kana stay small.
    ImageDraw.Draw(img).text((SIZE / 2, SIZE / 2), ch, font=font, fill=255, anchor='mm')
    return np.asarray(img, dtype=np.float32) / 255.0


def blur(a, r):
    return np.asarray(Image.fromarray((a * 255).astype(np.uint8)).filter(ImageFilter.GaussianBlur(r)), dtype=np.float32) / 255.0


def shape(a):
    small = blur(a, 3).reshape(16, 4, 16, 4).mean(axis=(1, 3)).ravel()
    small = small - small.mean()
    n = np.linalg.norm(small)
    return small / n if n > 0 else small


def strokes(a):
    gy, gx = np.gradient(blur(a, 1))
    mag = np.hypot(gx, gy)
    ang = (np.arctan2(gy, gx) % np.pi) / np.pi * 6  # 6 directions
    planes = []
    for k in range(6):
        w = np.clip(1 - np.abs(((ang - k + 3) % 6) - 3), 0, 1) * mag
        top = w.max() + 1e-6
        planes.append((blur(w / top, 2) * top).reshape(8, 8, 8, 8).mean(axis=(1, 3)).ravel())
    f = np.sqrt(np.concatenate(planes))
    n = np.linalg.norm(f)
    return f / n if n > 0 else f


def table(chars, font, groups, near=NEIGHBORS, cap=CAP, bonus=None):
    tofu = render('\U0010FFFD', font)
    glyphs = {}
    for c in dict.fromkeys(chars):
        a = render(c, font)
        if a.sum() > 0 and not np.array_equal(a, tofu):
            glyphs[c] = a
    chars = list(glyphs)
    index = {c: i for i, c in enumerate(chars)}
    features = np.stack([np.concatenate([shape(a) * 0.6, strokes(a) * 0.8]) for a in glyphs.values()]).astype(np.float32)
    similarity = features @ features.T
    if bonus:
        similarity += np.array([bonus[c] for c in chars], dtype=np.float32)
    np.fill_diagonal(similarity, -1)
    neighbors = {c: [chars[j] for j in np.argsort(-similarity[i])[:near]] for i, c in enumerate(chars)}
    # If b looks like a, a looks like b.
    for c in chars:
        for n in list(neighbors[c]):
            if c not in neighbors[n]:
                neighbors[n].append(c)
    result = {}
    for c in set(neighbors) | {ch for g in groups for ch in g}:
        grouped = [ch for g in groups if c in g for ch in g if ch != c]
        visual = sorted(neighbors.get(c, []), key=lambda n: -similarity[index[c], index[n]])
        merged = list(dict.fromkeys(grouped + visual))[:cap]
        if merged:
            result[c] = merged
    return result


def write(path, t):
    with open(path, 'w', encoding='utf-8') as f:
        f.write('# Visually similar characters: a character, a tab, and the characters it may be mistaken for.\n')
        f.write('# Generated by tools/similar_chars.py; do not edit by hand.\n')
        for c in sorted(t):
            f.write(c + '\t' + ''.join(t[c]) + '\n')


def main():
    language, *args = sys.argv[1:]

    def font(default):
        return ImageFont.truetype(args.pop() if len(args) > 2 else default, 56)

    if language == 'ja':
        f = font('/usr/share/fonts/opentype/ipafont-gothic/ipag.ttf')
        jitendex, out = args
        kana = [chr(c) for c in list(range(0x3041, 0x3097)) + list(range(0x30A1, 0x30FB)) + [0x30FC, 0x309D, 0x309E, 0x30FD, 0x30FE]]
        write(out + '/ja.txt', table(kana + kanji_by_frequency(jitendex)[:KANJI], f, JA_GROUPS))
    elif language == 'zh':
        f = font('/usr/share/fonts/truetype/wqy/wqy-zenhei.ttc')
        cedict, out = args
        write(out + '/zh.txt', table(hanzi_by_frequency(cedict)[:HANZI], f, ZH_GROUPS))
    elif language == 'ko':
        f = font('/usr/share/fonts/truetype/nanum/NanumGothic.ttf')
        krdict, out = args
        hangul = hangul_in_use(krdict)
        common = {c: KO_COMMON * math.log10(1 + n) for c, n in hangul.items()}
        write(out + '/ko.txt', table(hangul, f, KO_GROUPS, KO_NEIGHBORS, KO_CAP, common))
    else:
        sys.exit(__doc__)


if __name__ == '__main__':
    main()
