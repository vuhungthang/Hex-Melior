# Third-Party Notices

Hex Melior is a fork of Hex by Anomaly. Hex's own source is covered by the root
`LICENSE`. The notices below cover the third-party components, models and data
in this Android repository and its APK, and the models the app downloads only
on request under their own licences. Each downloadable GGUF was converted by
the repository named beside it in the APK credits, which repackages the
upstream weights, renaming and re-laying-out tensors, and stores them at
reduced numeric precision (Q4_K_M, Q5_1 or Q8_0, as named in the APK credits); no model was
retrained or fine-tuned by Hex.

## Hex Android APK Components

The Android APK (`app.hexmelior`) bundles the components and data below. Their
full licence texts and per-file credits also ship inside the APK under
`android/app/src/main/assets/licenses/`
and are readable in the app at Settings › Privacy & licences › Open-source
licences; `credits.txt` is the bundled credit summary.

- Hex itself (this fork's own code, derived from Hex by Anomaly), Christopher
  Langton, MIT; full text `hex-license.txt`, the repository-root `LICENSE`.

### Android libraries and fonts

- Kotlin standard library and AndroidX (Activity Compose, Autofill, Compose
  BOM/Material3, Emoji2/EmojiPicker, Graphics Path), Apache-2.0; full text
  `apache-2.0.txt`.
- kotlinx-coroutines, JetBrains and contributors, Apache-2.0; same full text.
- Guava (used by AndroidX EmojiPicker), Google, Apache-2.0; same full text.
- LLVM libc++ (native C++ runtime), Apache-2.0 with LLVM exceptions; full text
  `libcxx.txt`.
- Inter (`InterVariable.ttf`, unmodified v4.1), Rasmus Andersson and the Inter
  Project Authors, SIL Open Font License 1.1; `inter-ofl.txt`,
  https://github.com/rsms/inter/releases/tag/v4.1.

### Speech runtime and bundled speech model

- whisper.cpp and ggml, Georgi Gerganov and contributors, MIT;
  `whisper.cpp.txt`.
- Bundled Whisper Tiny model weights (`whisper-tiny.bin`), OpenAI, MIT;
  `whisper-model.txt`.
- Whisper Small model weights (`ggml-small-q5_1.bin`, OpenAI, MIT; Q5_1
  conversion distributed by Georgi Gerganov) are not in the APK; the app
  downloads them only on request under the same notice (`whisper-model.txt`).
- transcribe.cpp with its vendored ggml, miniz and Silero VAD code,
  MIT; `transcribe.cpp.txt`.
- Cohere Transcribe 2 Nano and Parakeet TDT-CTC 110M are not in the APK; the app
  downloads them only on request under their own notices (`cohere-model.txt`,
  `parakeet-model.txt`).
- Telegram TinyASR runtime (built from dkaraush/tinyasr at pinned commit
  `c2e03f26442ab2e4b9e14c3919a85eede2f86d84`) and its INT4 packs, Silero VAD and
  tinylid are not in the APK; the app downloads the packs only on request from
  `TelegramMessenger/TinyASR` at pinned revision
  `0b8ad96c026b90e3d47e20fa2b3d7b0c87a68239`, verifying size and SHA-256.
  Apache-2.0 (`tinyasr-model.txt`, `apache-2.0.txt`); trained primarily on
  YODAS v3 (CC BY 3.0), VAD is Silero (MIT).

### Bundled keyboard data and diagnostics

- English, Spanish, German, French and Italian keyboard models (`.hextm`),
  capitalization lists (`.capitals`) and validity lists (`.valid`), derived from
  Google Books Ngram Viewer v3 (2020-02-17) by Google and the Google Books Ngram
  contributors, CC BY 3.0 Unported; `google-books-cc-by-3.0.txt`.
- English literal validity and proper names from SCOWL 2020.12.07, sizes through
  70, Kevin Atkinson and contributors; `scowl.txt`.
- English newer words and spellings, and Portuguese (Brazil) model, capitals and
  validity, from the Leipzig Corpora Collection and ParlaIbero v2, CC BY 4.0;
  `cc-by-4.0.txt`.
- Spanish spellings from RLA-ES Hunspell dictionaries (es_ES and es_MX) under
  MPL 1.1; `mpl-1.1.txt`, `rla-LICENSE.md`, `rla-README_hunspell_es.txt`.
- Norwegian Bokmål model from N-grammer fra Nasjonalbiblioteket 2026 (CC0 1.0;
  `cc0-1.0.txt`) and spelling filter from Norsk ordbank – bokmål 2005 (CC BY 4.0).
- Keyboard suggestion filter from LDNOOBW (© 2012–2020 Shutterstock, Inc. and
  contributors), CC BY 4.0; `cc-by-4.0.txt`.
- Emoji search and suggestions from Unicode emoji-test.txt 18.0 and CLDR 49
  names and keywords, Unicode License v3; `unicode.txt`.
- Debug builds bundle `speed-test.wav`, whisper.cpp's public-domain
  `samples/jfk.wav`, for Labs › Diagnostics.
- Dictation sounds (`assets/sounds/<set>/<sound>.wav`, packed at build time
  from this repository's `resources/audio/sounds`): Hex's own sounds, covered
  by the MIT licence (`hex-license.txt`). No separate licence file ships with
  the WAV files themselves.
- Language packs such as Polish are not bundled in the APK. Their data and
  `LICENSES.txt` stay inside each downloaded pack, and once installed the app
  shows that file from the installed language's Credits action. The Polish
  pack's data sources, as stated in that file: word and word-pair frequencies
  from the National Corpus of Polish n-grams (NKJP balanced subcorpus,
  Institute of Computer Science, Polish Academy of Sciences) under a Creative
  Commons Attribution licence (the source page names no version), checked
  against PoliMorf 2018-07-23 (2-clause BSD) and ParlaMint 5.0 Polish
  (CC BY 4.0), with additional spellings from Helium314/aosp-dictionaries'
  `main_pl__experimental.combined` list (CC BY 4.0); the portions derived
  from Hex are MIT (`hex-license.txt`).

