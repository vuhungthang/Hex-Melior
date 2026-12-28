package ly.anoma.hex.language

import android.content.SharedPreferences
import android.text.InputType
import android.view.inputmethod.EditorInfo
import java.io.File
import kotlin.io.path.createTempDirectory
import ly.anoma.hex.speech.DictationLanguage
import ly.anoma.hex.speech.Spoken
import ly.anoma.hex.speech.typingLayout
import ly.anoma.hex.typing.KeyGrid
import ly.anoma.hex.typing.KeyPoint
import ly.anoma.hex.typing.KeyRect
import ly.anoma.hex.typing.SpatialDecoder
import ly.anoma.hex.typing.Suggestion
import ly.anoma.hex.typing.TypingModel
import ly.anoma.hex.typing.TypingPreferences
import ly.anoma.hex.keyboard.EnterKey
import ly.anoma.hex.keyboard.FieldKind
import ly.anoma.hex.keyboard.KeyboardEngine
import ly.anoma.hex.keyboard.KeyboardLetters
import ly.anoma.hex.keyboard.KeyboardPage
import ly.anoma.hex.keyboard.KeyboardSurface
import ly.anoma.hex.keyboard.KeyboardTextTarget
import ly.anoma.hex.keyboard.LetterFeedback
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PolishPackKeyboardTest {
    private val dirs = ArrayList<File>()

    @After fun cleanUp() { dirs.forEach { it.deleteRecursively() } }

    private fun temp(): File = createTempDirectory("hex-pack-kbd").toFile().also { dirs += it }

    private fun installedLayout(dir: File): PackedLayout {
        val fixture = PackTestFixtures.fixture(dir.resolve("fixture"))
        val store = LanguagePackStore(root = dir.resolve("store"), appVersionCode = 8,
            catalogue = listOf(fixture.entry), debug = true)
        assertEquals(PackResult.Done, DebugPackInstall.fromFile(store, "pl", fixture.zip))
        val end = System.currentTimeMillis() + 15_000
        while (store.state("pl") !is PackState.Installed && System.currentTimeMillis() < end) Thread.sleep(15)
        assertEquals(PackState.Installed, store.state("pl"))
        return store.installedForLanguage("pl")!!.layout
    }

    private fun modelDir(dir: File): File {
        val out = dir.resolve("model").apply { mkdirs() }
        File(out, "pl.hextm").writeBytes(PackTestFixtures.model)
        File(out, "pl.valid").writeBytes("ala\nżółw\n".toByteArray(Charsets.UTF_8))
        File(out, "pl.capitals").writeBytes(PackTestFixtures.capitals)
        PackTestFixtures.neverSuggest.copyTo(File(out, "never-suggest.tsv"), overwrite = true)
        return out
    }

    private fun plDecoder(dir: File): (String) -> SpatialDecoder {
        val model = TypingModel.file(File(modelDir(dir), "pl.hextm"), "pl")
        return { language -> SpatialDecoder(if (language == "pl") model else error("unexpected $language")) }
    }

    private fun enDecoder(): SpatialDecoder = SpatialDecoder(TypingModel.file(File("src/main/assets/typing/en.hextm"), "en"))

    @Test fun packLayoutRowsAndLongPressesComeFromTheInstalledPack() {
        val dir = temp()
        val layout = installedLayout(dir)
        val h = Harness(layout, plDecoder(dir), packAutocorrect = false)
        val page = h.surface.page!!
        assertEquals("pl", page.letterLayout)
        assertEquals(listOf("qwertyuiop", "asdfghjkl", "zxcvbnm"), page.lines)
        assertEquals(layout, page.pack)
        assertEquals(listOf("a", "ą"), LetterFeedback.holds('a', page.letterLayout, null, pack = page.pack))
        assertEquals(listOf("E", "Ę"), LetterFeedback.holds('E', page.letterLayout, null, pack = page.pack))
        assertEquals(listOf("z", "ż", "ź"), LetterFeedback.holds('z', page.letterLayout, null, pack = page.pack))
        assertEquals(listOf("Z", "Ż", "Ź"), LetterFeedback.holds('Z', page.letterLayout, null, pack = page.pack))
        assertEquals(emptyList<String>(), LetterFeedback.holds('q', page.letterLayout, null, pack = page.pack))
        // All nine Polish letters are reachable through the installed layout's holds.
        val held = page.lines.flatMap { row -> row.map { c -> LetterFeedback.holds(c, page.letterLayout, null, pack = page.pack) } }
            .flatten().joinToString("")
        for (letter in listOf("ą", "ć", "ę", "ł", "ń", "ó", "ś", "ź", "ż")) assertTrue(letter in held)
    }

    @Test fun polishSuggestionsRestoreDiacriticsWhileAutocorrectStaysOffByDefault() {
        val dir = temp()
        val layout = installedLayout(dir)
        val h = Harness(layout, plDecoder(dir), packAutocorrect = false)
        h.type("zolw")
        val offered = h.surface.slots.mapNotNull { it?.text }
        assertTrue("expected żółw suggestion, got $offered", offered.contains("żółw"))
        assertTrue(h.surface.slots.none { it?.kind == Suggestion.Kind.Fix })
        h.engine.space()
        assertEquals("space must not autocorrect by default", "zolw ", h.editor.text.toString())

        h.type("zolw")
        h.engine.pickSuggestion("żółw")
        assertEquals("zolw żółw ", h.editor.text.toString())
    }

    @Test fun packCapabilityCanEnableAutocorrectAfterReview() {
        val dir = temp()
        val layout = installedLayout(dir)
        val h = Harness(layout, plDecoder(dir), packAutocorrect = true)
        h.type("zolw")
        h.engine.space()
        assertEquals("żółw ", h.editor.text.toString())
    }

    @Test fun polishCapitalsComeFromThePackCapitalsList() {
        val dir = temp()
        val layout = installedLayout(dir)
        val h = Harness(layout, plDecoder(dir), packAutocorrect = true)
        h.type("adam")
        h.engine.space()
        assertEquals("Adam ", h.editor.text.toString())
    }

    @Test fun polishCapitalsAreOfferedInSuggestionsWithAutocorrectOff() {
        val dir = temp()
        val layout = installedLayout(dir)
        val h = Harness(layout, plDecoder(dir), packAutocorrect = false)
        h.type("krakow")
        val offered = h.surface.slots.mapNotNull { it?.text }
        assertTrue("expected Kraków suggestion, got $offered", offered.contains("Kraków"))
        h.engine.pickSuggestion("Kraków")
        assertEquals("Kraków ", h.editor.text.toString())
    }

    @Test fun polishWithoutAPackStaysOnTheEnglishStandInLayoutWithNoSuggestions() {
        val h = Harness(layout = null, loadDecoder = { enDecoder() }, packAutocorrect = true,
            typingLanguage = null)
        val page = h.surface.page!!
        assertEquals("en", page.letterLayout)
        assertNull(page.pack)
        assertEquals(listOf("qwertyuiop", "asdfghjkl", "zxcvbnm"), page.lines)
        // The English stand-in holds no Polish letters without the pack.
        assertFalse(LetterFeedback.holds('a', page.letterLayout, null).contains("ą"))
        h.type("zolw")
        val offered = h.surface.slots.mapNotNull { it?.text }
        assertFalse(offered.contains("żółw"))
        h.engine.space()
        assertEquals("zolw ", h.editor.text.toString())
    }

    @Test fun polishSuggestionCountsFollowTheWordListNotAnArtificialLimit() {
        val dir = temp()
        val layout = installedLayout(dir)
        fun offered(type: (Harness) -> Unit): List<String> {
            val h = Harness(layout, plDecoder(dir), packAutocorrect = false)
            type(h)
            return h.surface.slots.filterNotNull().map { it.text }
        }
        // The Polish model has only the exact word "jestem": no longer form, no reading, no second word.
        assertEquals(listOf("jestem"), offered { it.type("jestem") })
        // ASCII base words have no completions in the accented Polish model, only the near word.
        val zolw = offered { it.type("zolw") }
        assertEquals(zolw.toString(), 2, zolw.size)
        assertTrue(zolw.contains("żółw"))
        val dziekuje = offered { it.type("dziekuje") }
        assertEquals(dziekuje.toString(), 2, dziekuje.size)
        assertTrue(dziekuje.contains("dziękuję"))
        val zdzblo = offered { it.type("zdzblo") }
        assertEquals(zdzblo.toString(), 2, zdzblo.size)
        assertTrue(zdzblo.contains("źdźbło"))
        // "prosze" gets a third slot from the model's ASCII completion "proszek".
        val prosze = offered { it.type("prosze") }
        assertEquals(prosze.toString(), 3, prosze.size)
        assertTrue(prosze.contains("proszę"))
        assertTrue(prosze.contains("proszek"))
        // "wiem" after "nie " has only "wiemy" as a longer completion, giving typed + one = two.
        val nieWiem = offered { h -> h.type("nie"); h.engine.space(); h.type("wiem") }
        assertEquals(listOf("wiem", "wiemy"), nieWiem)

        val model = TypingModel.file(File(modelDir(dir), "pl.hextm"), "pl")
        fun completions(prefix: String) = model.completions(prefix, false, -1).map { model.text(it) }
        assertEquals(listOf("jestem"), completions("jestem"))
        assertTrue(completions("zolw").isEmpty())
        assertTrue("proszek" in completions("prosze"))
        assertTrue("wiemy" in completions("wiem"))
    }

    @Test fun removingThePackWhilePolishIsActiveReturnsToPrePackBehaviourWithNoStaleSuggestions() {
        val dir = temp()
        val layout = installedLayout(dir)
        var installed = true
        val plModel = TypingModel.file(File(modelDir(dir), "pl.hextm"), "pl")
        val enModel = TypingModel.file(File("src/main/assets/typing/en.hextm"), "en")
        val h = Harness(
            layout = layout,
            loadDecoder = { language ->
                SpatialDecoder(when {
                    installed && language == "pl" -> plModel
                    language == "en" -> enModel
                    else -> error("unexpected decoder $language")
                })
            },
            packAutocorrect = false,
            layoutNow = { if (installed) layout else null },
            typingLanguageNow = { if (installed) "pl" else null },
        )
        h.type("zolw")
        assertTrue(h.surface.slots.filterNotNull().any { it.text == "żółw" })
        assertEquals("pl", h.surface.page!!.letterLayout)

        // Remove the download while Polish stays the active typing language; the keyboard revision fires.
        // The ongoing word is not interrupted; once that word ends, the next word uses the fallback.
        installed = false
        h.engine.languagePacksChanged()
        assertTrue("ongoing word survives removal", h.surface.slots.filterNotNull().any { it.text == "żółw" })
        h.engine.space()
        h.engine.configureTyping()
        assertEquals("en", h.surface.page!!.letterLayout)
        assertNull(h.surface.page!!.pack)
        assertTrue("no stale Polish suggestion after removal",
            h.surface.slots.filterNotNull().none { it.text == "żółw" })
        h.editor.clear()
        h.type("zolw")
        val offered = h.surface.slots.filterNotNull().map { it.text }
        assertFalse("no Polish model after removal: $offered",
            offered.any { it.contains('ż') || it.contains('ó') || it.contains('ł') })
        h.engine.space()
        assertEquals("zolw ", h.editor.text.toString())
        assertEquals(DictationLanguage.Polish, DictationLanguage.chosenLimited(listOf(DictationLanguage.Polish)).single())
    }

    @Test fun everyBuiltInLanguageKeepsItsOwnLayoutAndTypingChoice() {
        val pages = Spoken.entries.map { language ->
            KeyboardPage(language, symbols = false, more = false, shifted = false, locked = false,
                enter = EnterKey(null, 0), kind = FieldKind.Text)
        }
        for (page in pages) {
            assertNull(page.pack)
            assertEquals(KeyboardLetters.rows(page.letterLayout), page.lines)
        }
        for (spoken in Spoken.entries) {
            val dictation = DictationLanguage.entries.firstOrNull { it.layout == spoken } ?: continue
            if (spoken.hasModel) {
                assertNull("chosen typing for built-in $spoken must ignore packs",
                    packTargetFor(dictation, null, dictation))
                assertNull("pinned built-in $spoken must ignore packs",
                    packTargetFor(null, spoken, DictationLanguage.Polish))
                assertEquals(spoken, typingLayout(null, dictation))
            }
        }
        for (dictation in DictationLanguage.entries.filter { it.layout != null }) {
            assertNull("built-in dictation ${dictation.code} must ignore packs",
                packTargetFor(null, null, dictation))
        }
        assertNull("pinned English keeps English even when Polish is spoken",
            packTargetFor(null, Spoken.English, DictationLanguage.Polish))
        assertNull("Polish is not a built-in typing model", typingLayout(null, DictationLanguage.Polish))
        // Polish activates only when the stand-in identity is Polish.
        assertEquals("pl", packTargetFor(DictationLanguage.Polish, Spoken.English, DictationLanguage.Polish))
        assertEquals("pl", packTargetFor(DictationLanguage.Polish, null, DictationLanguage.Polish))
        assertEquals("pl", packTargetFor(null, null, DictationLanguage.Polish))
        assertNull(packTargetFor(DictationLanguage.Polish, Spoken.German, DictationLanguage.Polish))
        assertNull(packTargetFor(DictationLanguage.English, null, DictationLanguage.English))
    }

    @Test fun packModelReadFailureFallsBackToPlainTypingWithoutCrashing() {
        val h = Harness(
            layout = null,
            loadDecoder = { throw IllegalArgumentException("unreadable or damaged pack model") },
            packAutocorrect = false,
            typingLanguage = "pl",
        )
        h.type("zolw")
        assertEquals("plain typing must keep working when the pack model cannot be read",
            "zolw", h.editor.text.toString())
        assertTrue("no pack suggestions after read failure", h.surface.slots.filterNotNull().isEmpty())
    }

    @Test fun languagePackInvalidationDoesNotInterruptWordOrAutocorrectionUndo() {
        val dir = temp()
        val layout = installedLayout(dir)
        val undo = Harness(layout, plDecoder(dir), packAutocorrect = true)
        undo.type("zolw")
        undo.engine.space()
        assertEquals("żółw ", undo.editor.text.toString())
        assertTrue(undo.engine.canUndoAutocorrection)
        undo.engine.languagePacksChanged()
        assertEquals("undo must survive pack invalidation", "żółw ", undo.editor.text.toString())
        assertTrue("autocorrection undo was dropped", undo.engine.canUndoAutocorrection)

        val word = Harness(layout, plDecoder(dir), packAutocorrect = false)
        word.type("zolw")
        val before = word.surface.slots.filterNotNull().map { it.text }
        assertTrue(before.contains("żółw"))
        word.engine.languagePacksChanged()
        val after = word.surface.slots.filterNotNull().map { it.text }
        assertTrue("ongoing word must keep its suggestions after invalidation: $after", after.contains("żółw"))
    }

    @Test fun configureTypingKeepingAWordDoesNotDropAPendingPackChange() {
        val dir = temp()
        val layout = installedLayout(dir)
        var loads = 0
        val h = Harness(
            layout = layout,
            loadDecoder = { language ->
                loads++
                SpatialDecoder(TypingModel.file(File(modelDir(dir), "pl.hextm"), if (language == "pl") "pl" else error("unexpected $language")))
            },
            packAutocorrect = false,
        )
        assertEquals(1, loads)
        h.type("zolw")
        assertTrue(h.surface.slots.filterNotNull().any { it.text == "żółw" })
        h.engine.languagePackChanged("pl") // pending while the word is ongoing
        h.engine.configureTyping(keepWord = true) // rotation, theme or accent menu
        assertTrue("ongoing word must survive a keep-word reconfiguration",
            h.surface.slots.filterNotNull().any { it.text == "żółw" })
        h.engine.space()
        h.type("a")
        assertEquals("configureTyping(keepWord = true) must not drop a pending pack change", 2, loads)
    }

    @Test fun keepWordReconfigureDuringPendingPackRemovalKeepsTheWordAndTheChange() {
        val dir = temp()
        val layout = installedLayout(dir)
        var installed = true
        val plModel = TypingModel.file(File(modelDir(dir), "pl.hextm"), "pl")
        val enModel = TypingModel.file(File("src/main/assets/typing/en.hextm"), "en")
        val h = Harness(
            layout = layout,
            loadDecoder = { language ->
                SpatialDecoder(when {
                    installed && language == "pl" -> plModel
                    language == "en" -> enModel
                    else -> error("unexpected decoder $language")
                })
            },
            packAutocorrect = false,
            layoutNow = { if (installed) layout else null },
            typingLanguageNow = { if (installed) "pl" else null },
        )
        h.type("zolw")
        installed = false
        h.engine.languagePacksChanged()
        h.engine.configureTyping(keepWord = true)
        assertTrue("rotation/theme during a pending removal must keep the ongoing word",
            h.surface.slots.filterNotNull().any { it.text == "żółw" })
        h.engine.space()
        h.type("a")
        assertEquals("en", h.surface.page!!.letterLayout)
        assertNull(h.surface.page!!.pack)
    }

    @Test fun staleWordAfterFieldClearDoesNotKeepPendingPackChangeDeferred() {
        val dir = temp()
        val layout = installedLayout(dir)
        val plModel = TypingModel.file(File(modelDir(dir), "pl.hextm"), "pl")
        val enModel = TypingModel.file(File("src/main/assets/typing/en.hextm"), "en")
        var installed = false
        var loads = 0
        val h = Harness(
            layout = null,
            loadDecoder = { language ->
                loads++
                SpatialDecoder(when {
                    installed && language == "pl" -> plModel
                    language == "en" -> enModel
                    else -> error("unexpected decoder $language")
                })
            },
            packAutocorrect = false,
            layoutNow = { if (installed) layout else null },
            typingLanguageNow = { if (installed) "pl" else null },
        )
        assertEquals(1, loads)
        h.type("zolw")
        assertFalse(h.surface.slots.filterNotNull().any { it.text == "żółw" })
        installed = true
        h.engine.languagePackChanged("pl")
        assertFalse("ongoing stand-in word must stay unchanged", h.surface.slots.filterNotNull().any { it.text == "żółw" })
        h.editor.clear()
        h.type("zolw")
        assertTrue("pending pack must apply after the field was cleared and retyped: ${h.surface.slots}",
            h.surface.slots.filterNotNull().any { it.text == "żółw" })
        assertEquals("the verified pack decoder should load once", 2, loads)
    }

    @Test fun pendingKeyPressReadsBeforeCursorOnceAndPartialOrNullNeverResetsTheWord() {
        val dir = temp()
        val layout = installedLayout(dir)
        val plModel = TypingModel.file(File(modelDir(dir), "pl.hextm"), "pl")
        val enModel = TypingModel.file(File("src/main/assets/typing/en.hextm"), "en")
        fun make(): Pair<Harness, () -> Int> {
            var installed = false
            var loads = 0
            val h = Harness(
                layout = null,
                loadDecoder = { language ->
                    loads++
                    SpatialDecoder(when {
                        installed && language == "pl" -> plModel
                        language == "en" -> enModel
                        else -> error("unexpected decoder $language")
                    })
                },
                packAutocorrect = false,
                layoutNow = { if (installed) layout else null },
                typingLanguageNow = { if (installed) "pl" else null },
            )
            h.type("zolw")
            installed = true
            h.engine.languagePackChanged("pl")
            return h to { loads }
        }
        val behaviors: List<Pair<String, (String, Int) -> String?>> = listOf(
            "normal" to { actual, _ -> actual },
            "partial" to { _, _ -> "zo" },
            "null" to { _, _ -> null },
        )
        for ((name, behavior) in behaviors) {
            val (h, loads) = make()
            h.editor.beforeOverride = behavior
            h.editor.reads = 0
            h.type("w")
            assertEquals("$name ongoing word: one field read per key", 1, h.editor.reads)
            assertEquals("$name ongoing word: pending stays deferred", 1, loads())
            assertEquals("$name ongoing word kept: field", "zolww", h.editor.text.toString())
            assertEquals("$name ongoing word kept: layout", "en", h.surface.page!!.letterLayout)
            assertNull("$name ongoing word kept: no pack applied", h.surface.page!!.pack)
        }
    }

    @Test fun pendingKeyPressOnClearedEmptyFieldAndFullMismatchAppliesWithOneRead() {
        val dir = temp()
        val layout = installedLayout(dir)
        val plModel = TypingModel.file(File(modelDir(dir), "pl.hextm"), "pl")
        val enModel = TypingModel.file(File("src/main/assets/typing/en.hextm"), "en")
        fun make(): Pair<Harness, () -> Int> {
            var installed = false
            var loads = 0
            val h = Harness(
                layout = null,
                loadDecoder = { language ->
                    loads++
                    SpatialDecoder(when {
                        installed && language == "pl" -> plModel
                        language == "en" -> enModel
                        else -> error("unexpected decoder $language")
                    })
                },
                packAutocorrect = false,
                layoutNow = { if (installed) layout else null },
                typingLanguageNow = { if (installed) "pl" else null },
            )
            h.type("zolw")
            installed = true
            h.engine.languagePackChanged("pl")
            return h to { loads }
        }
        val (cleared, clearedLoads) = make()
        cleared.editor.clear()
        cleared.editor.reads = 0
        cleared.type("z")
        assertEquals("cleared empty field: one read per key", 1, cleared.editor.reads)
        assertEquals("cleared empty field: verified pack applied", 2, clearedLoads())
        assertNotNull("cleared empty field: pack page", cleared.surface.page!!.pack)
        assertEquals("cleared empty field: typed letter kept", "z", cleared.editor.text.toString())

        val (mismatch, mismatchLoads) = make()
        mismatch.editor.beforeOverride = { _, length -> "x".repeat(length) }
        mismatch.editor.reads = 0
        mismatch.type("z")
        assertEquals("full clear read: one read per key", 1, mismatch.editor.reads)
        assertEquals("full clear read: verified pack applied", 2, mismatchLoads())
        assertNotNull("full clear read: pack page", mismatch.surface.page!!.pack)
    }

    @Test fun shortReadsKeepTheWordOnlyForAPrefixAtAWordStart() {
        val dir = temp()
        val layout = installedLayout(dir)
        val plModel = TypingModel.file(File(modelDir(dir), "pl.hextm"), "pl")
        val enModel = TypingModel.file(File("src/main/assets/typing/en.hextm"), "en")
        fun make(word: String = "prosze"): Pair<Harness, () -> Int> {
            var installed = false
            var loads = 0
            val h = Harness(
                layout = null,
                loadDecoder = { language ->
                    loads++
                    SpatialDecoder(when {
                        installed && language == "pl" -> plModel
                        language == "en" -> enModel
                        else -> error("unexpected decoder $language")
                    })
                },
                packAutocorrect = false,
                layoutNow = { if (installed) layout else null },
                typingLanguageNow = { if (installed) "pl" else null },
            )
            h.type(word)
            installed = true
            h.engine.languagePackChanged("pl")
            return h to { loads }
        }
        fun setField(h: Harness, value: String) {
            h.editor.text.clear(); h.editor.text.append(value); h.editor.cursor = value.length
        }
        data class Case(val name: String, val word: String, val field: String, val read: String?, val keep: Boolean)
        val cases = listOf(
            Case("dom space", "prosze", "dom ", "dom ", false),
            Case("dom different word", "prosze", "dom", "dom", false),
            Case("dom pro prefix at word start", "prosze", "dom pro", "dom pro", true),
            Case("zo is a different word for prosze", "prosze", "zo", "zo", false),
            Case("zo is a real prefix for zolw", "zolw", "zo", "zo", true),
            Case("null", "prosze", "prosze", null, true),
            Case("empty", "prosze", "", "", false),
        )
        for (case in cases) {
            val (h, loads) = make(case.word)
            setField(h, case.field)
            h.editor.beforeOverride = { _, _ -> case.read }
            h.editor.reads = 0
            h.type("x")
            assertEquals("${case.name}: one field read", 1, h.editor.reads)
            if (case.keep) {
                assertEquals("${case.name}: pending stays deferred", 1, loads())
                assertNull("${case.name}: no pack applied", h.surface.page!!.pack)
                assertEquals("${case.name}: layout stays", "en", h.surface.page!!.letterLayout)
            } else {
                assertEquals("${case.name}: verified pack applied", 2, loads())
                assertNotNull("${case.name}: pack page", h.surface.page!!.pack)
            }
            assertTrue("${case.name}: key typed into the field", h.editor.text.endsWith("x"))
        }
    }

    @Test fun chromiumLikeLaggingReadsKeepTheRememberedWord() {
        val dir = temp()
        val layout = installedLayout(dir)
        val plModel = TypingModel.file(File(modelDir(dir), "pl.hextm"), "pl")
        val enModel = TypingModel.file(File("src/main/assets/typing/en.hextm"), "en")
        fun make(): Pair<Harness, () -> Int> {
            var installed = false
            var loads = 0
            val h = Harness(
                layout = null,
                loadDecoder = { language ->
                    loads++
                    SpatialDecoder(when {
                        installed && language == "pl" -> plModel
                        language == "en" -> enModel
                        else -> error("unexpected decoder $language")
                    })
                },
                packAutocorrect = false,
                layoutNow = { if (installed) layout else null },
                typingLanguageNow = { if (installed) "pl" else null },
            )
            h.type("prosze")
            installed = true
            h.engine.languagePackChanged("pl")
            return h to { loads }
        }
        val cases = listOf(
            Triple("prosze", "pro", "proszex"),
            Triple("prosze", "prosz", "proszex"),
            Triple("dom prosze", "dom pro", "dom proszex"),
        )
        for ((field, lagging, expected) in cases) {
            val (h, loads) = make()
            h.editor.text.clear(); h.editor.text.append(field); h.editor.cursor = field.length
            h.editor.beforeOverride = { _, _ -> lagging }
            h.editor.reads = 0
            h.type("x")
            assertEquals("lagging $lagging: one field read", 1, h.editor.reads)
            assertEquals("lagging $lagging: word kept, pack deferred", 1, loads())
            assertNull("lagging $lagging: no pack applied", h.surface.page!!.pack)
            assertEquals("lagging $lagging: field", expected, h.editor.text.toString())
        }
    }

    @Test fun keptWordAfterPackRemovalKeepsAutocorrectOffUntilItEnds() {
        val dir = temp()
        val layout = installedLayout(dir)
        val plModel = TypingModel.file(File(modelDir(dir), "pl.hextm"), "pl")
        val enModel = TypingModel.file(File("src/main/assets/typing/en.hextm"), "en")
        var installed = true
        val h = Harness(
            layout = layout,
            loadDecoder = { language ->
                SpatialDecoder(when {
                    installed && language == "pl" -> plModel
                    language == "en" -> enModel
                    else -> error("unexpected decoder $language")
                })
            },
            packAutocorrect = false,
            layoutNow = { if (installed) layout else null },
            typingLanguageNow = { if (installed) "pl" else null },
        )
        h.type("zolw")
        assertTrue(h.surface.slots.filterNotNull().any { it.text == "żółw" })
        installed = false
        h.engine.languagePacksChanged()
        h.engine.configureTyping(keepWord = true)
        assertTrue("ongoing word must survive removal", h.surface.slots.filterNotNull().any { it.text == "żółw" })
        h.engine.space()
        assertEquals("a removed pack's kept word must not autocorrect on space", "zolw ", h.editor.text.toString())
        h.type("zolw")
        h.engine.space()
        assertEquals("stand-in words stay as typed", "zolw zolw ", h.editor.text.toString())
    }

    @Test fun languagePackChangedInvalidatesOnlyTheNamedLanguage() {
        val loaded = HashMap<String, Int>()
        val models = mapOf("en" to "en", "de" to "de", "fr" to "fr")
        var current = "en"
        val h = Harness(
            layout = null,
            loadDecoder = {
                loaded[it] = (loaded[it] ?: 0) + 1
                SpatialDecoder(TypingModel.file(File("src/main/assets/typing/${models.getValue(it)}.hextm"), it))
            },
            packAutocorrect = true,
            typingLanguage = null,
            typingLanguageNow = { current },
        )
        current = "de"; h.engine.configureTyping()
        current = "fr"; h.engine.configureTyping()
        assertEquals(1, loaded["en"]); assertEquals(1, loaded["de"]); assertEquals(1, loaded["fr"])
        // Invalidating an inactive language drops only that language's cached decoder.
        h.engine.languagePackChanged("de")
        current = "en"; h.engine.configureTyping()
        assertEquals("en stays cached", 1, loaded["en"])
        current = "fr"; h.engine.configureTyping()
        assertEquals("fr stays cached", 1, loaded["fr"])
        current = "de"; h.engine.configureTyping()
        assertEquals("de was invalidated and reloads", 2, loaded["de"])
    }

    @Test fun decoderCacheIsBoundedToTheActiveLanguagePlusTwo() {
        val dir = temp()
        val loaded = HashMap<String, Int>()
        val models = mapOf("en" to "en", "de" to "de", "fr" to "fr", "es" to "es")
        fun decoder(language: String): SpatialDecoder {
            val file = File("src/main/assets/typing/${models.getValue(language)}.hextm")
            return SpatialDecoder(TypingModel.file(file, language))
        }
        var current = "en"
        val h = Harness(
            layout = null,
            loadDecoder = { language -> loaded[language] = (loaded[language] ?: 0) + 1; decoder(language) },
            packAutocorrect = true,
            typingLanguage = null,
            typingLanguageNow = { current },
        )
        // Harness init already configured "en".
        assertEquals(1, loaded["en"])
        current = "de"; h.engine.configureTyping()
        current = "fr"; h.engine.configureTyping()
        assertEquals(1, loaded["de"]); assertEquals(1, loaded["fr"])
        // Active fr plus two older languages are kept; the fourth language evicts the least recently used.
        current = "es"; h.engine.configureTyping()
        assertEquals(1, loaded["es"])
        current = "en"; h.engine.configureTyping()
        assertEquals("oldest decoder should have been evicted and reloaded", 2, loaded["en"])
        current = "fr"; h.engine.configureTyping()
        assertEquals("recent active-plus-one decoder should still be cached", 1, loaded["fr"])
    }

    private inner class Harness(
        layout: PackedLayout?,
        loadDecoder: (String) -> SpatialDecoder,
        packAutocorrect: Boolean,
        typingLanguage: String? = if (layout != null) "pl" else null,
        layoutNow: (() -> PackedLayout?)? = null,
        typingLanguageNow: (() -> String?)? = null,
    ) {
        val editor = Editor()
        val surface = Surface()
        val engine = KeyboardEngine(
            target = editor,
            feedback = TypingPreferences(MemoryPrefs()),
            layoutLanguage = { Spoken.English },
            typingLanguage = { if (typingLanguageNow != null) typingLanguageNow() else typingLanguage },
            loadDecoder = loadDecoder,
            main = null,
            clock = { 1_000L },
            packLayout = { if (layoutNow != null) layoutNow() else layout },
            allowsAutocorrect = { language -> if (language == "pl") packAutocorrect else true },
        )
        private val centres = HashMap<Char, KeyPoint>()
        val grid: KeyGrid

        init {
            val rows = listOf("qwertyuiop", "asdfghjkl", "zxcvbnm")
            rows.forEachIndexed { r, row ->
                row.forEachIndexed { i, c -> centres[c] = KeyPoint(40.0 + i * 40.0, 100.0 + r * 60.0) }
            }
            grid = KeyGrid(centres, 40.0, 60.0, KeyRect(60.0, 280.0, 380.0, 330.0))
            engine.surface = surface
            engine.startInput(EditorInfo().apply {
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
                initialSelStart = 0
                initialSelEnd = 0
            })
            engine.configureTyping()
        }

        fun type(text: String) {
            for (c in text) {
                val p = grid.centres.getValue(c)
                engine.letter(c.toString(), p.x, p.y, grid)
            }
        }
    }

    private class Surface : KeyboardSurface {
        var page: KeyboardPage? = null
        var slots: List<Suggestion?> = emptyList()
        override fun showPage(page: KeyboardPage) { this.page = page }
        override fun shown(slots: List<Suggestion?>) { this.slots = slots }
        override fun undoDictation(shown: Boolean) {}
    }

    private class Editor : KeyboardTextTarget {
        val text = StringBuilder()
        var cursor = 0
        var reads = 0
        var beforeOverride: ((String, Int) -> String?)? = null
        fun clear() { text.clear(); cursor = 0 }
        override val connected = true
        override fun before(length: Int): String? {
            reads++
            val actual = text.substring(0, cursor).takeLast(length)
            return beforeOverride?.invoke(actual, length) ?: actual
        }
        override fun after(length: Int) = text.substring(cursor, minOf(text.length, cursor + length))
        override fun selected() = ""
        override fun capsMode(mask: Int) = 0
        override fun commit(value: String): Boolean {
            text.replace(cursor, cursor, value); cursor += value.length; return true
        }
        override fun deleteBefore(length: Int): Boolean {
            val from = (cursor - length).coerceAtLeast(0)
            text.delete(from, cursor); cursor = from; return true
        }
        override fun deleteCodePointsBefore(count: Int): Boolean {
            var at = cursor
            repeat(count) { if (at > 0) at = Character.offsetByCodePoints(text, at, -1) }
            return deleteBefore(cursor - at)
        }
        override fun beginBatch() {}
        override fun endBatch() {}
        override fun setSelection(start: Int, end: Int): Boolean { cursor = start; return true }
        override fun performEditorAction(id: Int) = true
        override fun defaultEditorAction() = true
        override fun sendKey(code: Int) {}
    }

    private class MemoryPrefs : SharedPreferences {
        private val map = HashMap<String, Any?>()
        override fun getAll(): MutableMap<String, *> = HashMap(map)
        override fun getString(key: String?, defValue: String?): String? = map[key] as? String ?: defValue
        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            (map[key] as? Set<String>)?.toMutableSet() ?: defValues
        override fun getInt(key: String?, defValue: Int): Int = map[key] as? Int ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = map[key] as? Long ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = map[key] as? Float ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = map[key] as? Boolean ?: defValue
        override fun contains(key: String?): Boolean = map.containsKey(key)
        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val edits = HashMap<String, Any?>()
            override fun putString(key: String?, value: String?) = apply { if (key != null) edits[key] = value }
            override fun putStringSet(key: String?, values: MutableSet<String>?) = apply { if (key != null) edits[key] = values?.toSet() }
            override fun putInt(key: String?, value: Int) = apply { if (key != null) edits[key] = value }
            override fun putLong(key: String?, value: Long) = apply { if (key != null) edits[key] = value }
            override fun putFloat(key: String?, value: Float) = apply { if (key != null) edits[key] = value }
            override fun putBoolean(key: String?, value: Boolean) = apply { if (key != null) edits[key] = value }
            override fun remove(key: String?) = apply { if (key != null) edits.remove(key) }
            override fun clear() = apply { edits.clear() }
            override fun commit(): Boolean { apply(); return true }
            override fun apply() { map.putAll(edits) }
        }
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
    }
}
