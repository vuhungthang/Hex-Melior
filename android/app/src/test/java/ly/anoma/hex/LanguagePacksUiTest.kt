package ly.anoma.hex

import android.content.SharedPreferences
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import ly.anoma.hex.language.LanguagePackCatalogue
import ly.anoma.hex.language.LanguagePackInfo
import ly.anoma.hex.language.LanguagePackOffer
import ly.anoma.hex.language.LanguagePacks
import ly.anoma.hex.language.PackCapabilities
import ly.anoma.hex.language.PackError
import ly.anoma.hex.language.PackState
import ly.anoma.hex.language.planPackRemoval
import ly.anoma.hex.speech.DictationLanguage
import ly.anoma.hex.speech.Spoken
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Settings › Languages › Add a language: search field, one row per pack, only what the download adds,
 * right-hand state/action that wraps below at large fonts, quiet Remove/Cancel below, error-only lines,
 * truthful privacy line at the bottom, removal that keeps language choices and returns typing to its
 * pre-pack stand-in, TalkBack labels and translated copy. */
class LanguagePacksUiTest {
    private fun appDir(): File =
        listOf(File("."), File("../app"), File("android/app"), File("../../android/app"))
            .first { File(it, "src/main/java").isDirectory }

    private fun source(path: String): String {
        val file = File(appDir(), path)
        assertTrue("missing source $path", file.isFile)
        return file.readText()
    }

    private fun caps(layout: Boolean = true, longPress: Boolean = true, suggestions: Boolean = true,
                     correction: Boolean = true, autocorrect: Boolean = false, capitals: Boolean = true) =
        PackCapabilities(layout, longPress, suggestions, correction, autocorrect, capitals)

    private fun info(id: String = "pl", languageTag: String = "pl", name: String = "Polish",
                     nativeName: String = "Polski", sizeBytes: Long = 2_945_834L,
                     capabilities: PackCapabilities = caps(), downloadable: Boolean = false,
                     state: PackState = PackState.Available, installedVersion: Int? = null) =
        LanguagePackInfo(id, languageTag, name, nativeName, 1, 8, sizeBytes,
            if (installedVersion != null) 10_518_090L else null, capabilities, downloadable, state, installedVersion)

    private fun keysIn(dirName: String): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        for (file in File(appDir(), "src/main/res/$dirName").listFiles().orEmpty()
            .filter { it.isFile && it.name.endsWith(".xml") }.sortedBy { it.name }) {
            val regex = Regex("""<string\s+name="([^"]+)"[^>]*>(.*?)</string>""", RegexOption.DOT_MATCHES_ALL)
            for (match in regex.findAll(file.readText())) out[match.groupValues[1]] = match.groupValues[2]
        }
        return out
    }

    private fun plain(xml: String): String = xml.replace("\\'", "'")

    private val newStrings = listOf(
        "languages_add", "language_packs_search", "language_packs_offer_typing",
        "language_packs_offer_suggestions", "language_packs_not_available", "language_packs_try_later",
        "language_packs_installed", "language_packs_installing", "language_packs_installing_for",
        "language_packs_remove", "language_packs_credits", "language_packs_credits_for",
        "language_packs_credits_title", "language_packs_privacy", "language_packs_damaged",
        "language_packs_needs_newer", "language_packs_couldnt_save", "language_packs_couldnt_remove",
        "language_packs_no_match", "language_packs_more", "language_packs_download_for", "language_packs_mobile_data_for",
        "language_packs_cancel_for", "language_packs_remove_for", "language_packs_progress_for",
    )

    /** Real SharedPreferences listener semantics: apply() fires only for keys whose value actually changed. */
    private class RealPrefs : SharedPreferences {
        private val map = HashMap<String, Any?>()
        private val listeners = CopyOnWriteArrayList<SharedPreferences.OnSharedPreferenceChangeListener>()
        fun seed(values: Map<String, Any?>) { map.putAll(values) }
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
            private val removals = HashSet<String>()
            private var clearAll = false
            override fun putString(key: String?, value: String?) = apply { if (key != null) edits[key] = value }
            override fun putStringSet(key: String?, values: MutableSet<String>?) = apply { if (key != null) edits[key] = values?.toSet() }
            override fun putInt(key: String?, value: Int) = apply { if (key != null) edits[key] = value }
            override fun putLong(key: String?, value: Long) = apply { if (key != null) edits[key] = value }
            override fun putFloat(key: String?, value: Float) = apply { if (key != null) edits[key] = value }
            override fun putBoolean(key: String?, value: Boolean) = apply { if (key != null) edits[key] = value }
            override fun remove(key: String?) = apply { if (key != null) removals += key }
            override fun clear() = apply { clearAll = true }
            override fun commit(): Boolean { apply(); return true }
            override fun apply() {
                val changed = LinkedHashSet<String>()
                if (clearAll) {
                    changed += map.keys
                    map.clear()
                }
                for (key in removals) {
                    if (map.remove(key) != null || map.containsKey(key)) changed += key
                }
                for ((key, value) in edits) {
                    val old = map[key]
                    if (old != value || !map.containsKey(key)) changed += key
                    map[key] = value
                }
                // Android notifies listeners only for keys that actually changed.
                for (key in changed) for (listener in listeners) listener.onSharedPreferenceChanged(this@RealPrefs, key)
            }
        }
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {
            if (listener != null) listeners += listener
        }
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {
            listeners -= listener
        }
    }

    @Test fun repeatedSameLanguagePackChangesNotifyWithRealPreferenceSemantics() {
        val prefs = RealPrefs()
        // Across a restart the persisted language is already "pl", and the next verification/removal/
        // reinstall concerns the same language again.
        prefs.seed(mapOf(LanguagePacks.CHANGED_LANGUAGE to "pl"))
        var notifications = 0
        var seen: String? = null
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { p, key ->
            val language = LanguagePacks.packChangedLanguage(p, key) ?: return@OnSharedPreferenceChangeListener
            notifications++
            seen = language
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        LanguagePacks.putPackChanged(prefs, "pl")
        LanguagePacks.putPackChanged(prefs, "pl")
        LanguagePacks.putPackChanged(prefs, "de")
        LanguagePacks.putPackChanged(prefs, "de")
        assertEquals("same-language verification/remove/reinstall must notify every time", 4, notifications)
        assertEquals("de", seen)
    }

    @Test fun releaseVersionFitsThePolishCatalogueEntry() {
        val pl = LanguagePackCatalogue.bundled.single { it.id == "pl" }
        assertEquals("Polish pl-1 requires app versionCode 8", 8, pl.minAppVersionCode)
        assertTrue("release versionCode ${BuildConfig.VERSION_CODE} must fit Polish pl-1",
            BuildConfig.VERSION_CODE >= pl.minAppVersionCode)
        assertEquals("release versionCode must be 15", 15, BuildConfig.VERSION_CODE)
        assertEquals("0.5.2", BuildConfig.VERSION_NAME)
    }

    @Test fun languagesRowOpensAddLanguageAndBackReturnsToLanguages() {
        assertEquals(Page.Languages, backPage(Page.AddLanguage, Page.Privacy))
        assertEquals("Languages", settingsBackPageName("AddLanguage", "Privacy"))
        val settings = source("src/main/java/ly/anoma/hex/HexSettings.kt")
        assertEquals(1, Regex("""Entry\(stringResource\(R\.string\.languages_add\), action = \{ open\(Page\.AddLanguage\) \}\)""")
            .findAll(settings).count())
        assertTrue(settings.contains("Page.AddLanguage -> Box(Modifier.weight(1f)) {"))
        assertTrue(settings.contains("LanguagePacksPage(revision) {"))
        assertTrue(settings.contains("LanguagePacks.PACK_PREFS"))
        assertTrue(settings.contains("var pageName by rememberSaveable"))
        val page = source("src/main/java/ly/anoma/hex/LanguagePacksPage.kt")
        assertTrue(page.contains("var query by rememberSaveable { mutableStateOf(\"\") }"))
        assertTrue(page.contains("LaunchedEffect(Unit) { PackDebug.installInbox(context) }"))
        assertTrue(page.contains("store.install(info.id)"))
        assertTrue(page.contains("store.useMobileData(info.id)"))
        assertFalse("no automatic download in the page", page.contains("LaunchedEffect(Unit) { store.install"))
        assertFalse("no automatic download in the page", page.contains("LaunchedEffect(Unit) { store.useMobileData"))
        val packs = source("src/main/java/ly/anoma/hex/language/LanguagePacks.kt")
        assertTrue(packs.contains("unmetered = { unmeteredNetwork(app) }"))
        assertTrue(packs.contains("mobileDataChosen ="))
        assertTrue(packs.contains("rememberMobileData ="))
        assertTrue("waiting packs use the speech model network trigger", packs.contains("registerDefaultNetworkCallback"))
        assertTrue("waiting packs use the speech model foreground trigger",
            packs.contains("registerActivityLifecycleCallbacks"))
        assertTrue(packs.contains("OfflineScreen"))
        assertTrue(packs.contains("NET_CAPABILITY_NOT_METERED"))
        assertTrue("built-ins must not initialise the pack store at startup",
            !source("src/main/java/ly/anoma/hex/MainActivity.kt").contains("LanguagePacks.of("))
        assertTrue("language pack page title is missing", source("src/main/res/values/strings.xml")
            .contains("<string name=\"languages_add\">Add a language</string>"))
    }

    @Test fun pageListsOnlyRealOffersWithSizeAndNeverBuiltInLanguages() {
        val pl = info()
        val en = info(id = "en", languageTag = "en", name = "English", nativeName = "English")
        val packs = listOf(pl, en)
        assertEquals(pl, languagePacksForPage(packs, "").single())
        assertEquals(pl, languagePacksForPage(packs, "Polish").single())
        assertEquals(pl, languagePacksForPage(packs, "POLISH").single())
        assertEquals(pl, languagePacksForPage(packs, "polski").single())
        assertEquals(pl, languagePacksForPage(packs, "PÓLSKI").single())
        assertTrue(languagePacksForPage(packs, "zzz").isEmpty())

        for (spoken in Spoken.entries) assertTrue("built-in $spoken must not be a download pack",
            isBuiltInLanguage(spoken.layoutCode))
        assertTrue(isBuiltInLanguage("en"))
        assertFalse(isBuiltInLanguage("pl"))

        // Only what the download adds: dictation is already built in and never listed.
        assertEquals(listOf(LanguagePackOffer.Typing, LanguagePackOffer.Suggestions), packOffers(caps()))
        assertEquals(listOf(LanguagePackOffer.Typing), packOffers(caps(suggestions = false, correction = false)))
        assertEquals(listOf(LanguagePackOffer.Typing),
            packOffers(caps(layout = true, longPress = false, suggestions = false, correction = false, capitals = false)))
        assertEquals(emptyList<LanguagePackOffer>(), packOffers(caps(false, false, false, false, false, false)))
        assertEquals("Suggestions implies Typing in the offer line",
            listOf(LanguagePackOffer.Typing, LanguagePackOffer.Suggestions),
            packOffers(caps(layout = false, longPress = false, suggestions = true, correction = false, capitals = false)))
        assertEquals(3, languagePackMegabytes(2_945_834L))
        assertEquals(1, languagePackMegabytes(500_000L))

        val page = source("src/main/java/ly/anoma/hex/LanguagePacksPage.kt")
        assertTrue(page.contains("parts.add(languagePackSizeLabel(info.sizeBytes))"))
        assertTrue(page.contains("val detailsLine = parts.joinToString(\" · \")"))
        assertFalse("Dictation must not be an offer", page.contains("language_packs_offer_dictation"))
        assertFalse("Dictation must not be a pack offer enum", source("src/main/java/ly/anoma/hex/language/LanguagePack.kt")
            .contains("LanguagePackOffer { Typing, Suggestions, Dictation }"))
        assertFalse(source("src/main/java/ly/anoma/hex/language/LanguagePack.kt").contains("Typing, Suggestions, Dictation"))
    }

    @Test fun noHostMeansNotAvailableYetAndNoDeadDownloadButton() {
        val availableNoSource = info(downloadable = false, state = PackState.Available)
        val controls = languagePackControls(availableNoSource.state, availableNoSource.downloadable, availableNoSource.installed)
        assertFalse(controls.showDownload)
        assertTrue(controls.showNotAvailable)
        assertFalse(controls.showCancel)
        assertFalse(controls.showRemove)
        assertEquals(LanguagePackTrailing.State(R.string.language_packs_not_available, quiet = true),
            languagePackTrailing(availableNoSource.state, availableNoSource.downloadable, availableNoSource.installed))

        val downloadable = info(downloadable = true, state = PackState.Available)
        val downloadControls = languagePackControls(downloadable.state, downloadable.downloadable, downloadable.installed)
        assertTrue(downloadControls.showDownload)
        assertFalse(downloadControls.showNotAvailable)
        assertEquals(LanguagePackTrailing.Download,
            languagePackTrailing(downloadable.state, downloadable.downloadable, downloadable.installed))

        val installed = info(state = PackState.Installed, installedVersion = 1)
        val installedControls = languagePackControls(installed.state, installed.downloadable, installed.installed)
        assertTrue(installedControls.showRemove)
        assertFalse(installedControls.showDownload)
        assertFalse(installedControls.showNotAvailable)
        assertEquals(LanguagePackTrailing.State(R.string.language_packs_installed),
            languagePackTrailing(installed.state, installed.downloadable, installed.installed))

        val downloading = info(state = PackState.Downloading(42))
        val downloadingControls = languagePackControls(downloading.state, downloading.downloadable, downloading.installed)
        assertTrue(downloadingControls.showProgress)
        assertTrue(downloadingControls.showCancel)
        assertFalse(downloadingControls.showDownload)
        assertEquals(LanguagePackTrailing.State(R.string.model_loading, 42),
            languagePackTrailing(downloading.state, downloading.downloadable, downloading.installed))

        val installing = info(state = PackState.Installing)
        val installingControls = languagePackControls(installing.state, installing.downloadable, installing.installed)
        assertTrue(installingControls.showProgress)
        assertTrue(installingControls.showCancel)
        assertFalse(installingControls.showNotAvailable)
        assertEquals(LanguagePackTrailing.State(R.string.language_packs_installing),
            languagePackTrailing(installing.state, installing.downloadable, installing.installed))

        val waiting = info(downloadable = true, state = PackState.WaitingForWifi)
        val waitingControls = languagePackControls(waiting.state, waiting.downloadable, waiting.installed)
        assertTrue(waitingControls.showUseMobileData)
        assertTrue(waitingControls.showCancel)
        assertFalse(waitingControls.showProgress)
        assertFalse(waitingControls.showDownload)
        assertFalse(waitingControls.showRemove)
        assertFalse(waitingControls.showNotAvailable)
        assertEquals(LanguagePackTrailing.UseMobileData,
            languagePackTrailing(waiting.state, waiting.downloadable, waiting.installed))

        val failedOffline = info(downloadable = true, state = PackState.Failed(PackError.Network))
        assertTrue(languagePackControls(failedOffline.state, failedOffline.downloadable, failedOffline.installed).showDownload)
        assertEquals(LanguagePackTrailing.Download,
            languagePackTrailing(failedOffline.state, failedOffline.downloadable, failedOffline.installed))
        val failedUnavailable = info(downloadable = true, state = PackState.Failed(PackError.Unavailable))
        val unavailableControls = languagePackControls(failedUnavailable.state,
            failedUnavailable.downloadable, failedUnavailable.installed)
        assertTrue("404 keeps Download usable", unavailableControls.showDownload)
        assertFalse(unavailableControls.showNotAvailable)
        assertEquals(LanguagePackTrailing.Download,
            languagePackTrailing(failedUnavailable.state, failedUnavailable.downloadable, failedUnavailable.installed))
        assertEquals("404 is never the damaged-file message", R.string.language_packs_try_later,
            languagePackErrorRes(PackError.Unavailable))
        assertFalse(languagePackErrorRes(PackError.Unavailable) == R.string.language_packs_damaged)
        val failedNoSource = info(downloadable = false, state = PackState.Failed(PackError.Checksum))
        val failedControls = languagePackControls(failedNoSource.state, failedNoSource.downloadable, failedNoSource.installed)
        assertFalse(failedControls.showDownload)
        assertFalse("an error replaces Not available yet", failedControls.showNotAvailable)
        assertEquals("an error row shows only the error line",
            LanguagePackTrailing.None,
            languagePackTrailing(failedNoSource.state, failedNoSource.downloadable, failedNoSource.installed))
        val oldInstalled = info(downloadable = false, state = PackState.Failed(PackError.Layout), installedVersion = 1)
        val oldControls = languagePackControls(oldInstalled.state, oldInstalled.downloadable, oldInstalled.installed)
        assertTrue(oldControls.showRemove)
        assertFalse(oldControls.showDownload)
        assertFalse(oldControls.showNotAvailable)
        assertEquals(LanguagePackTrailing.State(R.string.language_packs_installed),
            languagePackTrailing(oldInstalled.state, oldInstalled.downloadable, oldInstalled.installed))

        val page = source("src/main/java/ly/anoma/hex/LanguagePacksPage.kt")
        assertTrue(page.contains("languagePackControls(info.state, info.downloadable, info.installed)"))
        assertTrue(page.contains("languagePackTrailing(info.state, info.downloadable, info.installed)"))
        assertTrue(page.contains("LanguagePackTrailing.Download -> if (controls.showDownload)"))
        assertTrue(page.contains("LanguagePackTrailing.UseMobileData -> if (controls.showUseMobileData)"))
        assertTrue(page.contains("store.useMobileData(info.id)"))
        assertTrue(page.contains("R.string.language_packs_mobile_data_for"))
        assertFalse("there is no standalone bottom Download action", page.contains("if (controls.showDownload) {\n            PackAction"))
        assertTrue("Waiting/installing copy is shown as Installing…", page.contains("R.string.language_packs_installing"))
        assertTrue("Waiting for Wi-Fi status follows the speech model", page.contains("R.string.model_waiting_wifi"))
        assertTrue(page.contains("R.string.model_use_mobile_data"))
        assertTrue(page.contains("LinearProgressIndicator("))
        assertTrue(page.contains("contentDescription = installingDescription"))
        assertTrue(page.contains("liveRegion = LiveRegionMode.Polite"))
        assertTrue(page.contains("languagePacksForPage(store.list(), query, localizedNames)"))
    }

    @Test fun failureReasonsAndPrivacyCopyAreShortAndTrueInEveryState() {
        assertEquals(R.string.model_no_connection, languagePackErrorRes(PackError.Network))
        assertEquals(R.string.model_no_space, languagePackErrorRes(PackError.Space))
        assertEquals(R.string.model_stopped, languagePackErrorRes(PackError.Server))
        assertEquals(R.string.language_packs_try_later, languagePackErrorRes(PackError.Unavailable))
        for (error in listOf(PackError.Checksum, PackError.Archive, PackError.Manifest, PackError.Layout, PackError.Model))
            assertEquals(R.string.language_packs_damaged, languagePackErrorRes(error))
        assertEquals(R.string.language_packs_needs_newer, languagePackErrorRes(PackError.AppTooOld))
        assertEquals(R.string.language_packs_couldnt_save, languagePackErrorRes(PackError.Storage))
        for (error in listOf(PackError.NoDownloadAddress, PackError.UnsupportedHost, PackError.Disabled,
            PackError.NotInstalled, PackError.Unknown))
            assertEquals(R.string.language_packs_not_available, languagePackErrorRes(error))

        val base = keysIn("values")
        assertEquals("Downloads come from GitHub. Hex doesn't send GitHub what you type.",
            plain(base.getValue("language_packs_privacy")))
        assertEquals("Not available right now. Try again later.", base.getValue("language_packs_try_later"))
        assertEquals("Use mobile data for %1\$s", base.getValue("language_packs_mobile_data_for"))
        assertEquals("Not available yet", base.getValue("language_packs_not_available"))
        assertEquals("Installed", base.getValue("language_packs_installed"))
        assertEquals("Installing…", base.getValue("language_packs_installing"))
        assertEquals("Installing %1\$s", base.getValue("language_packs_installing_for"))
        assertEquals("Add a language", base.getValue("languages_add"))
        assertEquals("Search languages", base.getValue("language_packs_search"))
        assertEquals("Remove", base.getValue("language_packs_remove"))
        assertEquals("Credits", base.getValue("language_packs_credits"))
        assertEquals("Credits for %1\$s", base.getValue("language_packs_credits_for"))
        assertEquals("%1\$s credits", base.getValue("language_packs_credits_title"))
        assertEquals("Typing", base.getValue("language_packs_offer_typing"))
        assertEquals("Suggestions", base.getValue("language_packs_offer_suggestions"))
        assertFalse(base.containsKey("language_packs_offer_dictation"))
        val body = plain(base.getValue("how_tests_downloads_body"))
        assertTrue("Your data must mention GitHub language downloads: $body",
            body.contains("GitHub sees the phone's internet address when a language is downloaded."))
        for (locale in listOf("values-de", "values-ru", "values-tr", "values-zh-rCN", "values-vi")) {
            val keys = keysIn(locale)
            assertFalse("removed string still in $locale", keys.containsKey("language_packs_offer_dictation"))
            assertTrue("privacy in $locale must name GitHub", plain(keys.getValue("language_packs_privacy")).contains("GitHub"))
            assertTrue("Your data in $locale must name GitHub",
                plain(keys.getValue("how_tests_downloads_body")).contains("GitHub"))
            assertTrue("missing try later in $locale", keys.containsKey("language_packs_try_later"))
            assertTrue("missing mobile data copy in $locale", keys.containsKey("language_packs_mobile_data_for"))
        }
    }

    @Test fun removingAnInUsePackKeepsChosenLanguagesAndPrePackTypingBehaviour() {
        val english = DictationLanguage.English
        val polish = DictationLanguage.Polish
        val spanish = DictationLanguage.Spanish

        val plan = planPackRemoval(listOf(english, polish), polish)
        assertEquals(listOf(english, polish), plan.chosenLanguages)
        assertEquals(polish, plan.typingLanguage)

        val onlyPolish = planPackRemoval(listOf(polish), polish)
        assertEquals(listOf(polish), onlyPolish.chosenLanguages)
        assertEquals(polish, onlyPolish.typingLanguage)
        assertFalse(onlyPolish.chosenLanguages.isEmpty())

        val otherActive = planPackRemoval(listOf(english, polish), english)
        assertEquals(listOf(english, polish), otherActive.chosenLanguages)
        assertEquals(english, otherActive.typingLanguage)

        val standalone = planPackRemoval(listOf(polish), english)
        assertEquals(listOf(polish), standalone.chosenLanguages)
        assertEquals(english, standalone.typingLanguage)

        val several = planPackRemoval(listOf(spanish, polish), spanish)
        assertEquals(listOf(spanish, polish), several.chosenLanguages)
        assertEquals(spanish, several.typingLanguage)

        val removal = source("src/main/java/ly/anoma/hex/language/PackRemoval.kt")
        assertTrue(removal.contains("planPackRemoval"))
        assertTrue(removal.contains("removePack"))
        for (forbidden in listOf("SpeechPreferences", "TypingPreferences", "chooseTyping",
            "chosenLanguages =", "typingChanged", "PackError.InUse"))
            assertFalse("removing a pack must not touch language choices: $forbidden", removal.contains(forbidden))
        assertTrue(source("src/main/java/ly/anoma/hex/LanguagePacksPage.kt")
            .contains("removePack(store, info.id)"))
        assertFalse(source("src/main/java/ly/anoma/hex/LanguagePacksPage.kt")
            .contains("removePackWithFallback"))
        assertTrue(source("src/main/java/ly/anoma/hex/language/LanguagePackStore.kt")
            .contains("Removal is never refused because the language is in use"))
        assertFalse(source("src/main/java/ly/anoma/hex/language/LanguagePackStore.kt").contains("inUse("))
        assertFalse("InUse error is gone", source("src/main/java/ly/anoma/hex/language/LanguagePack.kt").contains("InUse"))
        assertTrue(source("src/main/java/ly/anoma/hex/language/LanguagePacks.kt")
            .contains("onChanged = {"))
        assertFalse(source("src/main/java/ly/anoma/hex/language/LanguagePacks.kt")
            .contains("inUse = {"))
    }

    @Test fun everyNewStringIsTranslatedAndEveryOldNewStringIsUsed() {
        val base = keysIn("values")
        val places = Regex("%%|%\\d+\\$[sd]")
        for (key in newStrings) {
            assertTrue("missing $key in base", key in base)
            assertTrue("blank $key in base", base.getValue(key).replace("\\n", "").isNotBlank())
        }
        val basePlaceholders = newStrings.associateWith { places.findAll(base.getValue(it)).map { m -> m.value }.toSet() }
        for (locale in listOf("de", "ru", "tr", "zh-rCN", "vi")) {
            val keys = keysIn("values-$locale")
            for (key in newStrings) {
                assertTrue("missing $key in $locale", key in keys)
                assertTrue("blank $key in $locale", keys.getValue(key).replace("\\n", "").isNotBlank())
                assertEquals("placeholders differ for $key in $locale",
                    basePlaceholders.getValue(key), places.findAll(keys.getValue(key)).map { it.value }.toSet())
            }
        }
        val page = source("src/main/java/ly/anoma/hex/LanguagePacksPage.kt")
        val settings = source("src/main/java/ly/anoma/hex/HexSettings.kt")
        for (key in base.keys.filter { it.startsWith("language_packs_") })
            assertTrue("unused language pack string $key should be deleted",
                page.contains("R.string.$key") || (key == "language_packs_credits_title" && settings.contains("R.string.$key")))
        assertEquals("no LanguagePackOffer.Dictation remains",
            0, source("src/main/java/ly/anoma/hex/LanguagePacksPage.kt").split("LanguagePackOffer.Dictation").size - 1)
    }

    @Test fun builtInLanguagesNeverInitialisePackStoreOnMainThreadAndPackModelOpensOnlyWhenSelected() {
        val main = source("src/main/java/ly/anoma/hex/MainActivity.kt")
        assertFalse("startup must not initialise the pack store", main.contains("LanguagePacks.of("))
        val keyboard = source("src/main/java/ly/anoma/hex/keyboard/HexKeyboard.kt")
        assertFalse("decoder must not initialise the pack store for a built-in language",
            keyboard.contains("LanguagePacks.of(this).installedForLanguage(language)"))
        assertFalse("autocorrect must not query the pack store unconditionally",
            keyboard.contains("LanguagePacks.allowsAutocorrect(this, language)"))
        assertTrue("only the selected pack supplies the decoder",
            keyboard.contains("val pack = installedPack()?.takeIf { it.languageTag == language }"))
        assertTrue("only the selected pack decides autocorrect",
            keyboard.contains("installedPack()?.takeIf { it.languageTag == language }?.capabilities?.autocorrect ?: true"))
        val packs = source("src/main/java/ly/anoma/hex/language/LanguagePacks.kt")
        val active = packs.substringAfter("fun activePack").substringBefore("fun allowsAutocorrect")
        val targetCheck = active.indexOf("packTargetFor")
        val storeInit = active.indexOf("of(context)")
        assertTrue("activePack must reject built-ins before initialising the store",
            targetCheck >= 0 && storeInit > targetCheck)
    }

    @Test fun searchMatchesLocalizedDisplayedNameToo() {
        val pl = info()
        val localized = mapOf("pl" to "Polnisch")
        assertEquals(listOf(pl), languagePacksForPage(listOf(pl), "polnisch", localized))
        assertEquals(listOf(pl), languagePacksForPage(listOf(pl), "POLNISCH", localized))
        assertEquals(listOf(pl), languagePacksForPage(listOf(pl), "Polski", localized))
        assertEquals(listOf(pl), languagePacksForPage(listOf(pl), "Polish", localized))
        assertTrue(languagePacksForPage(listOf(pl), "polnisch").isEmpty())
    }

    @Test fun searchMatchesLocalizedNameAndTalkBackActionsUseDisplayedName() {
        val page = source("src/main/java/ly/anoma/hex/LanguagePacksPage.kt")
        assertTrue("search must include the localized language name",
            page.contains("localizedNames"))
        assertTrue("search filter must receive localized names",
            page.contains("languagePacksForPage(store.list(), query, localizedNames)"))
        val pack = source("src/main/java/ly/anoma/hex/language/LanguagePack.kt")
        assertTrue("searcher must match localizedName as well as English and native names",
            pack.contains("localizedNames") || pack.contains("localizedName"))
        for (key in listOf(
            "language_packs_download_for", "language_packs_mobile_data_for", "language_packs_cancel_for",
            "language_packs_remove_for", "language_packs_installing_for", "language_packs_progress_for",
            "language_packs_credits_for",
        )) {
            assertTrue("$key must name the displayed local language",
                page.contains("stringResource(R.string.$key, local"))
        }
        assertFalse("TalkBack must not use the English catalogue name where a displayed name exists",
            page.contains("stringResource(R.string.language_packs_download_for, info.name)"))
    }

    @Test fun languageListIsLazyStableKeyedWithRowLocalProgressAndVisibleSearch() {
        val page = source("src/main/java/ly/anoma/hex/LanguagePacksPage.kt")
        assertTrue("list must be lazy", page.contains("LazyColumn("))
        assertTrue("rows need stable language IDs as keys",
            page.contains("itemsIndexed(packs, key = { _, info -> info.id })"))
        assertTrue("each row collects only its own state", page.contains("stateFlow(info.id)"))
        assertFalse("the page must not rebuild all rows from the whole state map",
            page.contains("val states by store.states.collectAsState()"))
        assertFalse("packs must not be remembered on the whole state map",
            page.contains("remember(states"))
        val search = page.indexOf("BasicTextField(")
        val list = page.indexOf("LazyColumn(")
        assertTrue("search stays above and outside the scrolling list", search >= 0 && list > search)
    }

    @Test fun languagePackInvalidationNamesOnlyTheChangedLanguage() {
        val keyboard = source("src/main/java/ly/anoma/hex/keyboard/HexKeyboard.kt")
        assertTrue(keyboard.contains("LanguagePacks.packChangedLanguage(prefs, key)"))
        assertTrue(keyboard.contains("engine.languagePackChanged("))
        assertFalse("a pack change must not clear every language's decoder",
            keyboard.contains("engine.languagePacksChanged()"))
        val packs = source("src/main/java/ly/anoma/hex/language/LanguagePacks.kt")
        assertTrue(packs.contains("CHANGED_LANGUAGE"))
        assertTrue(packs.contains("onPackChanged ="))
        assertTrue(packs.contains("putPackChanged(prefs, language)"))
        val engine = source("src/main/java/ly/anoma/hex/keyboard/KeyboardEngine.kt")
        assertTrue(engine.contains("fun languagePackChanged(language: String)"))
    }

    @Test fun pageMatchesLanguagesAndSpeechModelLayoutAndHandlesLargeFontsAndTalkBack() {
        val page = source("src/main/java/ly/anoma/hex/LanguagePacksPage.kt")
        // Outlined search field like the Instructions box, with a clear gap below before the list.
        assertTrue(page.contains(".border(1.dp, colorResource(R.color.rule), RoundedCornerShape(8.dp))"))
        assertTrue(page.contains("BasicTextField("))
        assertTrue(page.contains("KeyboardOptions(imeAction = ImeAction.Search)"))
        val searchEnd = page.indexOf("Spacer(Modifier.height(UiSpacing.rowVertical))")
        val listStart = page.indexOf("if (packs.isEmpty())")
        assertTrue("search needs a clear gap before the rows", searchEnd in 1 until listStart)
        // One row per language with names in the Languages-page form and a quiet offer+size line.
        assertTrue(page.contains("localizedLanguageName(context, info.languageTag).ifBlank { info.name }"))
        assertTrue(page.contains("val names = languageNameLines(local, native"))
        assertEquals(listOf("Polish (Polski)"), languageNameLines("Polish", "Polski", true))
        assertTrue(page.contains("Label(details, muted = true, size = 13, lines = Int.MAX_VALUE)"))
        // State/action at the right when measured to fit; moves below instead of squeezing.
        assertTrue(page.contains("BoxWithConstraints(Modifier.fillMaxWidth())"))
        assertTrue(page.contains("fitsOnOneLine(available, gapPx, inlineWidth, trailingWidth)"))
        assertTrue(page.contains("if (sideBySide) {"))
        assertTrue(page.contains("Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top"))
        assertTrue(page.contains("if (trailingText != null) TrailingView(trailingText, trailingQuiet"))
        assertTrue(page.contains("TrailingView("))
        assertTrue(page.contains("heightIn(min = 48.dp)"))
        // Installed row has quiet Credits and Remove actions; Credits opens its own page.
        assertTrue(page.contains("QuietPackAction(stringResource(R.string.language_packs_credits)"))
        assertTrue(page.contains("onOpenCredits(info)"))
        assertFalse("Credits must not expand inside the language list", page.contains("creditsText"))
        assertFalse("Credits must not expand inside the language list", page.contains("SelectionContainer"))
        assertFalse(page.contains("store.installed(info.id)?.licensesFile"))
        assertTrue(page.contains("Label(text, muted = true, size = 13, lines = Int.MAX_VALUE)"))
        // Error line only in Failed rows, never alongside Not available yet; WaitingForWifi follows speech.
        assertTrue(page.contains("is PackState.Failed -> Label(stringResource(languagePackErrorRes(state.reason))"))
        assertFalse(page.contains("if (controls.showNotAvailable) {"))
        assertTrue(page.contains("PackState.WaitingForWifi -> Label(stringResource(R.string.model_waiting_wifi)"))
        assertTrue(page.contains("store.useMobileData(info.id)"))
        // Privacy at the bottom, quiet, after rows and any removal error.
        val privacy = page.indexOf("R.string.language_packs_privacy")
        assertTrue(privacy > page.indexOf("removalError?.let"))
        assertTrue(privacy > page.indexOf("Card {"))
        // TalkBack labels, live regions, rotation-safe search and process-wide store.
        assertTrue(page.contains("lines = Int.MAX_VALUE"))
        assertTrue(page.contains("Role.Button"))
        assertTrue(page.contains("contentDescription = searchLabel"))
        assertTrue(page.contains("contentDescription = description"))
        assertTrue(page.contains("contentDescription = progressDescription"))
        assertTrue(page.contains("liveRegion = LiveRegionMode.Polite"))
        assertTrue(page.contains("liveRegion = LiveRegionMode.Assertive"))
        assertTrue(page.contains("collectAsState()"))
        assertTrue(page.contains("LanguagePacks.of(context)"))
    }

    @Test fun packCreditsOpenOwnPageStyledLikeLicencesAndBackReturnsToAddLanguage() {
        assertEquals(Page.AddLanguage, backPage(Page.PackCredits, Page.Privacy))
        assertEquals("AddLanguage", settingsBackPageName("PackCredits", "Privacy"))
        val settings = source("src/main/java/ly/anoma/hex/HexSettings.kt")
        assertTrue(settings.contains("Page.PackCredits ->"))
        assertTrue(settings.contains("stringResource(R.string.language_packs_credits_title,"))
        assertTrue(settings.contains("localizedLanguageName(context, packCreditsLanguage)"))
        assertTrue(settings.contains("LanguagePacks.of(context).installed(packCreditsId)"))
        assertTrue(settings.contains("?.licensesFile"))
        assertTrue(settings.contains("?.readText(Charsets.UTF_8)"))
        assertTrue("credits page uses the shared licences document presentation",
            Regex("""LicenceDocument\(text\)""").findAll(settings).count() >= 2)
        assertTrue(settings.contains("Document(text)"))
        assertTrue("hard-wrapped source lines are joined into normal paragraphs",
            settings.contains("internal fun reflow(lines: List<String>)"))
        assertEquals("Source: first wrapped line continues here.",
            reflow(listOf("Source: first wrapped line", "continues here.")))
        assertEquals("First sentence.\nSecond sentence.", reflow(listOf("First sentence.", "Second sentence.")))
        val page = source("src/main/java/ly/anoma/hex/LanguagePacksPage.kt")
        assertFalse(page.contains("SelectionContainer"))
        assertTrue(page.contains("onOpenCredits: (LanguagePackInfo) -> Unit"))
    }

    @Test fun moreLanguagesLineScrollsUnderListHidesForSearchAndKeepsQuietSpacingInEveryLocale() {
        val page = source("src/main/java/ly/anoma/hex/LanguagePacksPage.kt")
        val list = page.indexOf("LazyColumn(")
        val items = page.indexOf("itemsIndexed(packs")
        val more = page.indexOf("R.string.language_packs_more")
        val privacy = page.indexOf("R.string.language_packs_privacy")
        assertTrue("footer line is inside the lazy list", list >= 0 && items > list && more > items)
        assertTrue("footer line stays above the GitHub privacy line", privacy > more)
        val footerStart = page.lastIndexOf("if (query.isEmpty())")
        assertTrue("footer visibility guard exists inside the list", footerStart > items)
        val footer = page.substring(footerStart, more)
        assertTrue("footer line is a lazy list item with a stable key", footer.contains("item(key = \"language_packs_more\")"))
        assertTrue("footer line is hidden whenever search has text", page.contains("if (query.isEmpty())"))
        val moreBlock = page.substring(more).substringBefore("}")
        assertTrue("footer line is quiet", moreBlock.contains("muted = true"))
        assertTrue("footer line has normal small text size", moreBlock.contains("size = 13"))
        assertTrue("footer line wraps at every font without clipping", moreBlock.contains("lines = Int.MAX_VALUE"))
        assertTrue("footer spacing uses normal row tokens",
            moreBlock.contains("padding(top = UiSpacing.rowTop, bottom = UiSpacing.rowVertical)"))
        val emptyBranch = page.substringAfter("if (packs.isEmpty())").substringBefore("} else {")
        assertTrue("nothing found shows only the no-result line",
            emptyBranch.contains("R.string.language_packs_no_match") &&
                !emptyBranch.contains("language_packs_more"))

        val expected = mapOf(
            "values" to "More languages are on the way.",
            "values-de" to "Weitere Sprachen sind unterwegs.",
            "values-ru" to "Новые языки уже в пути.",
            "values-tr" to "Daha fazla dil yolda.",
            "values-zh-rCN" to "更多语言即将推出。",
            "values-vi" to "Sắp có thêm nhiều ngôn ngữ.")
        for ((dir, text) in expected) {
            val value = keysIn(dir).getValue("language_packs_more")
            assertEquals(dir, text, value)
            assertFalse("$dir copy has no exclamation mark", value.contains('!') || value.contains('！'))
            assertFalse("$dir copy has no date or digits", value.any { it.isDigit() })
        }
    }

    @Test fun installedQuietActionsShareOneLineAndWrapOnlyWhenTheyDoNotFit() {
        val page = source("src/main/java/ly/anoma/hex/LanguagePacksPage.kt")
        val actions = page.substringAfter("private fun PackQuietActions(").substringBefore("private fun PackQuietAction(")
        assertTrue(actions.contains("Row(Modifier.fillMaxWidth()"))
        assertTrue(actions.contains("horizontalArrangement = Arrangement.spacedBy(24.dp)"))
        assertTrue(actions.contains("val fits = widths.sum() + gapPx * (actions.size - 1) <= available"))
        assertTrue(actions.contains("if (fits) {"))
        assertTrue(actions.contains("else {"))
        assertTrue(page.contains("Modifier.widthIn(min = 48.dp)"))
        assertTrue(page.contains(".heightIn(min = 48.dp)"))
        val row = page.substringAfter("private fun LanguagePackRow(").substringBefore("private fun AdaptivePackHeader(")
        assertTrue("Credits is added before Remove",
            row.indexOf("QuietPackAction(stringResource(R.string.language_packs_credits)") in 1 until
                row.indexOf("QuietPackAction(stringResource(R.string.language_packs_remove)"))
        assertTrue(row.contains("PackQuietActions(quietActions)"))
    }

    @Test fun sizeLabelUsesNonBreakingSpaceAndLargeFontMovesActionBelowForThreeLineOffer() {
        assertEquals("3\u00A0MB", languagePackSizeLabel(2_945_834L))
        assertFalse("number and unit must not be separated by a breakable space",
            languagePackSizeLabel(2_945_834L).contains(' '))
        val page = source("src/main/java/ly/anoma/hex/LanguagePacksPage.kt")
        assertTrue(page.contains("languagePackSizeLabel(info.sizeBytes)"))
        assertTrue(page.contains("softWrap = true"))
        assertTrue(page.contains("constraints = Constraints(maxWidth = sideWidth)"))
        assertTrue(page.contains(".lineCount"))
        assertTrue(page.contains("val sideBySide = candidateSideBySide && detailsLines <= 2"))
    }
}
