#!/usr/bin/env python3
"""Builds the trial Polish language pack (pl-1-rc2.zip) for Android Hex.

The pack is not committed. This script is the reproducible build: it reads the
already-committed iOS Polish typing model sidecars, decodes the packed validity
list into Android's line format, optionally merges the high-frequency words of
the approved CC BY 4.0 Polish list from Helium314/aosp-dictionaries, and writes
a deterministic zip with pinned per-file hashes in manifest.json.

    python3 android/scripts/build-language-pack-pl.py \
        --output /path/to/pl-1-rc2.zip

Data sources:
  * ios/HEXKeyboard/TypingModel/pl.hextm, pl.validb and pl.capitals (in-repo)
  * wordlists/main_pl__experimental.combined, Helium314/aosp-dictionaries at
    commit ff0cd52be8d9530200fefe8b296c53d4f662091e (CC BY 4.0, pinned SHA-256
    and fetched only when the cache does not already hold those exact bytes)
"""
import argparse
import hashlib
import json
import os
import re
import runpy
import struct
import sys
import unicodedata
import urllib.request
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
IOS_MODELS = ROOT / "ios" / "HEXKeyboard" / "TypingModel"
PACK_VERSION = 1
MIN_APP_VERSION_CODE = 8
LANG = "pl"
NAME = "Polish"
NATIVE_NAME = "Polski"
ID = LANG
FIXED_TIME = (1980, 1, 1, 0, 0, 0)

PINNED = {
    "pl.hextm": "10da84eebfd5fb838161e9b723899972f5116b3dc84658b2895899de5dca9c68",
    "pl.validb": "388b881da5de33cf9e1db80a52841ae8c8cb462cfe6fa7dd0c47d5bd6f85108b",
    "pl.capitals": "34bfa18b33e0b7fb58bbbf2a85095a7f1ee00e343a3807081d2b28fe470baf1a",
}
HELIUM_COMMIT = "ff0cd52be8d9530200fefe8b296c53d4f662091e"
HELIUM_REPO = "https://codeberg.org/Helium314/aosp-dictionaries"
HELIUM_FILES = {
    "main_pl__experimental.combined": (
        f"{HELIUM_REPO}/raw/commit/{HELIUM_COMMIT}/wordlists/main_pl__experimental.combined",
        "001e472839633f93380cac656149b5d395c68b0d6c45313caef2ce7019124499",
    ),
    "main_pl__experimental.source": (
        f"{HELIUM_REPO}/raw/commit/{HELIUM_COMMIT}/wordlists/main_pl__experimental.source",
        "32a87998f062a839c278ace0fbe5398a8c5cfbe1d519e3f77d05ce95216561de",
    ),
}
POLISH_ALPHABET = "abcdefghijklmnopqrstuvwxyząćęłńóśźż"
POLISH_MARKS = "ąćęłńóśźż"
MARK_TO_BASE = str.maketrans("ąćęłńóśźż", "acelnoszz")
WORD_RE = re.compile(f"[{POLISH_ALPHABET}]{{3,32}}$")

# The expected deterministic rc2 zip, checked after a build fixes it (see --print).
PINNED_ZIP_SIZE = 2_945_834
PINNED_ZIP_SHA256 = "e098547f88770a4a26442db0020aa8f0cd65cb0c25044c096237f2c74fbd3080"

LAYOUT = {
    "schema": 1,
    "languageTag": LANG,
    "rows": ["qwertyuiop", "asdfghjkl", "zxcvbnm"],
    "holds": {
        "a": ["a", "ą"],
        "c": ["c", "ć"],
        "e": ["e", "ę"],
        "l": ["l", "ł"],
        "n": ["n", "ń"],
        "o": ["o", "ó"],
        "s": ["s", "ś"],
        "z": ["z", "ż", "ź"],
    },
}

CAPABILITIES = {
    "layout": True,
    "longPress": True,
    "suggestions": True,
    "correction": True,
    # Off until a native speaker reviews Polish autocorrect.
    "autocorrect": False,
    "capitals": True,
}


def sha256(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def fetch_pinned(url: str, expected: str, dest: Path, cache: Path) -> bytes:
    """Returns bytes for url, using cache only when they match the pinned hash."""
    cached = cache / dest.name
    if cached.is_file():
        data = cached.read_bytes()
        if sha256(data) == expected:
            return data
        raise SystemExit(f"{cached} does not match its pinned SHA-256; remove it and retry")
    cache.mkdir(parents=True, exist_ok=True)
    req = urllib.request.Request(url, headers={"User-Agent": "HexLanguagePackBuilder/1"})
    with urllib.request.urlopen(req, timeout=180) as response:
        data = response.read()
    if sha256(data) != expected:
        raise SystemExit(f"downloaded {url} SHA-256 mismatch: {sha256(data)} != {expected}")
    cached.write_bytes(data)
    return data


def hextm_words(data: bytes) -> set[str]:
    """Decodes the lowercase vocabulary of an HXTM v3 model."""
    magic, version, count, pairs, blob_bytes, alphabet = struct.unpack_from("<IIIIII", data, 0)
    if magic != 0x4D545848 or version != 3:
        raise ValueError("not an HXTM v3 model")
    chars = {}
    for i in range(alphabet):
        scalar, code, base, _ = struct.unpack_from("<IBBH", data, 28 + i * 8)
        chars[code] = chr(scalar)
    starts = 28 + 8 * alphabet
    blob = ((starts + 4 * (count + 1) + count + 3) & -4) + 4 * (count + 1) + 4 * pairs + pairs
    if blob + blob_bytes != len(data):
        raise ValueError("HXTM length mismatch")
    offsets = struct.unpack_from(f"<{count + 1}I", data, starts)
    return {"".join(chars[c] for c in data[blob + offsets[i]:blob + offsets[i + 1]]) for i in range(count)}


def fold(word: str) -> str:
    return word.translate(MARK_TO_BASE)


def marks(word: str) -> int:
    return sum(c in POLISH_MARKS for c in word)


def helium_additions(data: bytes, existing: set[str], model: set[str]) -> set[str]:
    """Higher-frequency lowercase entries (f > 15) absent from the model and validity list."""
    candidates = {}
    for line in data.decode("utf-8").splitlines():
        if not line.startswith(" word="):
            continue
        rest = line[len(" word="):].strip()
        word = rest.split(",", 1)[0]
        if "possibly_offensive=true" in rest:
            continue
        match = re.search(r"(?:^|,)f=(\d+)", rest)
        frequency = int(match.group(1)) if match else 0
        if frequency <= 15 or not WORD_RE.fullmatch(word) or word in existing or word in model:
            continue
        if len(set(word)) == 1 or re.search(r"(.)\1\1", word) or not re.search(r"[aąeęiouóy]", word):
            continue
        candidates[word] = frequency
    # The model and validity list use PoliMorf's vetted vocabulary. Do not add plain
    # spellings whose accented twin is already listed (typing "lubie" for "lubię" stays
    # unknown instead of becoming a real word).
    twin = {}
    for word in existing | model:
        key = fold(word)
        twin[key] = max(twin.get(key, 0), marks(word))
    return {word for word in candidates if twin.get(fold(word), 0) <= marks(word)}


def licenses_text(helium_used: int) -> str:
    cc = (ROOT / "android" / "app" / "src" / "main" / "assets" / "licenses" / "cc-by-4.0.txt").read_text(encoding="utf-8")
    mit = (ROOT / "LICENSE").read_text(encoding="utf-8").strip()
    header = f"""Polish language pack {LANG}-{PACK_VERSION} — data sources and licences

This unofficial pack includes data derived from Hex. The original data sources and their licences are listed below.

Pack-specific work
  manifest.json, the deterministic zip packaging and the assembly of this
  LICENSES.txt are this unofficial pack's own work. The files in this pack are
  derived from the sources below. This pack is not an official Hex release and
  includes data from the iOS Hex keyboard's Polish model.

Upstream work derived from Hex
  The Polish typing model sources and layout description are derived from Hex:
  pl.hextm (Polish word and word-pair frequencies), pl.validb (packed validity
  list) and pl.capitals come from the iOS Hex keyboard's Polish model, and
  layout.json (Polish QWERTY layout and long-press letters) matches iOS
  KeyboardLanguage's Polish held letters:
    ą ć ę ł ń ó ś ź ż held on a c e l n o s z (ż then ź on z).
  The portions derived from Hex are covered by the MIT License, reproduced in
  full below:

{mit}

Third-party work and notices
pl.hextm (Polish word and word-pair frequencies)
  Source: National Corpus of Polish n-grams, balanced subcorpus (NKJP), Institute of
    Computer Science, Polish Academy of Sciences, http://zil.ipipan.waw.pl/NKJPNGrams.
    Licensed under a Creative Commons Attribution licence
    (https://creativecommons.org/licenses/by/; the page names no version).
  Checked against PoliMorf 2018-07-23 (Woliński, Miłkowski, Ogrodniczuk,
    Przepiórkowski, Szałkiewicz; https://hdl.handle.net/11321/577), 2-clause BSD:
    Portions copyright © 2011 Marek Futrega, Piotr Gackiewicz, Mirosław Prywata,
    Włodzimierz Macewicz, Marcin Miłkowski.
    Portions copyright © 2007–2018 Zygmunt Saloni, Włodzimierz Gruszczyński,
    Marcin Woliński, Robert Wołosz, Danuta Skowrońska.
    Portions copyright © 2011–2018 Institute of Computer Science, Polish Academy of Sciences.
    All rights reserved. Redistribution and use in source and binary forms, with or
    without modification, are permitted provided that the following conditions are met:
    Redistributions of source code must retain the above copyright notice, this list
    of conditions and the following disclaimer. Redistributions in binary form must
    reproduce the above copyright notice, this list of conditions and the following
    disclaimer in the documentation and/or other materials provided with the distribution.
    THIS SOFTWARE IS PROVIDED BY COPYRIGHT HOLDERS “AS IS” AND ANY EXPRESS OR IMPLIED
    WARRANTIES, INCLUDING, BUT NOT LIMITED TO, THE IMPLIED WARRANTIES OF MERCHANTABILITY
    AND FITNESS FOR A PARTICULAR PURPOSE ARE DISCLAIMED. IN NO EVENT SHALL COPYRIGHT
    HOLDERS OR CONTRIBUTORS BE LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL,
    EXEMPLARY, OR CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT LIMITED TO, PROCUREMENT OF
    SUBSTITUTE GOODS OR SERVICES; LOSS OF USE, DATA, OR PROFITS; OR BUSINESS INTERRUPTION)
    HOWEVER CAUSED AND ON ANY THEORY OF LIABILITY, WHETHER IN CONTRACT, STRICT LIABILITY,
    OR TORT (INCLUDING NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE OF THIS
    SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.
  Which spellings are missing their marks, and which words are names, is checked
    against ParlaMint 5.0, Polish part (Sejm and Senate transcripts 2015–2022;
    Erjavec et al., CLARIN.SI, https://hdl.handle.net/11356/2004), licensed under
    Creative Commons Attribution 4.0 International:
    https://creativecommons.org/licenses/by/4.0/.
  Changes: kept PoliMorf words NKJP uses, left out plain spellings much rarer than
    their marked twins in NKJP and ParlaMint, selected informative pairs, quantized
    probabilities into HXTM v3. The model and its hashes are those of iOS Hex.

pl.valid (valid words outside the model, in Android's sorted line format)
  Decoded from pl.validb (iOS's packed membership list) produced by the same
    Polish model run: PoliMorf words NKJP uses at least twice and outside
    the model, plus Hex's everyday additions ("postować", "postuje", "postuję",
    "postujesz", "postują").
"""
    helium = ""
    if helium_used:
        helium = f"""
  Additionally merged {helium_used:,} high-frequency spellings from:
    Helium314/aosp-dictionaries, wordlists/main_pl__experimental.combined at commit
    {HELIUM_COMMIT} ({HELIUM_REPO}), SHA-256
    001e472839633f93380cac656149b5d395c68b0d6c45313caef2ce7019124499.
    Its source metadata wordlists/main_pl__experimental.source states: source lists
    generated with wordlist.py/wordlist_combined.py from word lists available at
    https://wortschatz.uni-leipzig.de/en/download/; licensed under CC BY 4.0.
    Only entries with f > 15, lowercase Polish-alphabet words of 3–32 letters, absent
    from the model and validity list, without repeated-letter noise, and without a
    plain spelling contradicted by an already listed accented twin, were kept.
"""
    tail = f"""
pl.capitals (capitalisation shares of names)
  From ParlaMint 5.0 Polish (CC BY 4.0, above) case counts.

Third-party licence texts
  Full CC BY 4.0 licence:
{cc}
"""
    return header + helium + tail


def deterministic_zip(entries: list[tuple[str, bytes]]) -> bytes:
    import io
    raw = io.BytesIO()
    with zipfile.ZipFile(raw, "w", compression=zipfile.ZIP_DEFLATED, compresslevel=9) as z:
        for name, data in entries:
            info = zipfile.ZipInfo(name, date_time=FIXED_TIME)
            info.compress_type = zipfile.ZIP_DEFLATED
            info.create_system = 3
            info.external_attr = (0o100644 << 16)
            z.writestr(info, data, compress_type=zipfile.ZIP_DEFLATED, compresslevel=9)
    return raw.getvalue()


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", type=Path,
                        default=ROOT / "android" / "build" / "language-packs" / "pl-1-rc2.zip")
    parser.add_argument("--cache", type=Path, default=ROOT / "android" / "build" / "language-pack-cache")
    parser.add_argument("--without-helium", action="store_true", help="omit Helium's valid-word additions")
    parser.add_argument("--print", action="store_true", help="print the zip's size and SHA-256 only")
    args = parser.parse_args()

    for name, expected in PINNED.items():
        data = (IOS_MODELS / name).read_bytes()
        if sha256(data) != expected:
            raise SystemExit(f"{name} does not match its pinned SHA-256; refusing to build")
    model_bytes = (IOS_MODELS / "pl.hextm").read_bytes()
    capitals_bytes = (IOS_MODELS / "pl.capitals").read_bytes()
    validb_bytes = (IOS_MODELS / "pl.validb").read_bytes()

    packer = runpy.run_path(str(ROOT / "ios" / "scripts" / "pack-valid-words.py"))
    existing = {word.decode("utf-8") for word in packer["unpack"](validb_bytes)}
    model = hextm_words(model_bytes)

    helium_words = 0
    additions: set[str] = set()
    if not args.without_helium:
        combined_url, combined_sha = HELIUM_FILES["main_pl__experimental.combined"]
        source_url, source_sha = HELIUM_FILES["main_pl__experimental.source"]
        combined = fetch_pinned(combined_url, combined_sha, Path("main_pl__experimental.combined"), args.cache)
        source = fetch_pinned(source_url, source_sha, Path("main_pl__experimental.source"), args.cache)
        if b"CC BY 4.0" not in source:
            raise SystemExit("Helium source metadata no longer states CC BY 4.0")
        additions = helium_additions(combined, existing, model)
        helium_words = len(existing | additions) - len(existing)
        print(f"Helium experimental list: {len(additions):,} new valid spellings merged "
              f"({sum(len(w.encode()) + 1 for w in additions):,} bytes)")
    valid_words = sorted(existing | additions, key=lambda w: w.encode("utf-8"))
    valid_bytes = "".join(w + "\n" for w in valid_words).encode("utf-8")

    layout_bytes = (json.dumps(LAYOUT, ensure_ascii=False, indent=2, sort_keys=True) + "\n").encode("utf-8")
    licenses_bytes = licenses_text(helium_words).encode("utf-8")
    files = {
        "LICENSES.txt": licenses_bytes,
        "layout.json": layout_bytes,
        f"{LANG}.capitals": capitals_bytes,
        f"{LANG}.hextm": model_bytes,
        f"{LANG}.valid": valid_bytes,
    }
    manifest = {
        "schema": 1,
        "id": ID,
        "languageTag": LANG,
        "name": NAME,
        "nativeName": NATIVE_NAME,
        "version": PACK_VERSION,
        "minAppVersionCode": MIN_APP_VERSION_CODE,
        "capabilities": CAPABILITIES,
        "files": {
            name: {"size": len(data), "sha256": sha256(data)}
            for name, data in sorted(files.items())
        },
        "totalBytes": sum(len(data) for data in files.values()),
    }
    manifest_bytes = (json.dumps(manifest, ensure_ascii=False, indent=2, sort_keys=True) + "\n").encode("utf-8")
    entries = [
        ("manifest.json", manifest_bytes),
        ("LICENSES.txt", licenses_bytes),
        ("layout.json", layout_bytes),
        (f"{LANG}.capitals", capitals_bytes),
        (f"{LANG}.hextm", model_bytes),
        (f"{LANG}.valid", valid_bytes),
    ]
    archive = deterministic_zip(entries)
    digest = sha256(archive)
    if args.print:
        print(f"{len(archive)} {digest}")
        return 0
    if PINNED_ZIP_SIZE is not None and (len(archive) != PINNED_ZIP_SIZE or digest != PINNED_ZIP_SHA256):
        raise SystemExit(f"non-reproducible zip: {len(archive)} {digest} "
                         f"(expected {PINNED_ZIP_SIZE} {PINNED_ZIP_SHA256})")
    args.output.parent.mkdir(parents=True, exist_ok=True)
    tmp = args.output.with_suffix(args.output.suffix + ".part")
    tmp.write_bytes(archive)
    os.replace(tmp, args.output)
    args.output.with_name(args.output.name + ".sha256").write_text(f"{digest}  {args.output.name}\n", encoding="utf-8")
    print(f"{args.output}: {len(archive):,} bytes, SHA-256 {digest}")
    print(f"  files: pl.hextm {len(model_bytes):,}, pl.valid {len(valid_bytes):,} "
          f"({len(valid_words):,} words), pl.capitals {len(capitals_bytes):,}, "
          f"layout.json {len(layout_bytes):,}, LICENSES.txt {len(licenses_bytes):,}, "
          f"manifest.json {len(manifest_bytes):,}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
