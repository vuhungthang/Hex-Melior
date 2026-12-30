package ly.anoma.hex.language

import java.io.File
import java.net.URL
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.w3c.dom.Element

/** Debug inbox install and the merged debug manifest's reachability: no exported component exists for
 * language packs, local import lives only in debug sources, and the tester's run-as inbox goes through the
 * same pinned size, SHA-256 and archive limits as a download. */
class DebugPackTest {
    private fun appDir(): File =
        listOf(File("."), File("../app"), File("android/app"), File("../../android/app"))
            .first { File(it, "src/main/java").isDirectory }

    private fun mergedDebugManifest(): File {
        val base = File(appDir(), "build/intermediates/merged_manifests/debug")
        val primary = File(base, "processDebugManifest/AndroidManifest.xml")
        if (primary.isFile) return primary
        val found = base.walkTopDown().firstOrNull { it.isFile && it.name == "AndroidManifest.xml" }
        assertNotNull("merged debug manifest not found under $base", found)
        return found!!
    }

    private fun await(store: LanguagePackStore, timeoutMs: Long = 15_000, what: (PackState) -> Boolean): PackState {
        val end = System.currentTimeMillis() + timeoutMs
        while (true) {
            val state = store.state("pl")
            if (what(state)) return state
            if (System.currentTimeMillis() > end) fail("state never matched, last $state")
            Thread.sleep(15)
        }
    }

    private fun store(root: File, entry: CatalogueEntry, debug: Boolean = true,
                      limits: PackLimits = PackLimits()): LanguagePackStore =
        LanguagePackStore(root = root, appVersionCode = 8, catalogue = listOf(entry), debug = debug,
            limits = limits)

    private val ns = "http://schemas.android.com/apk/res/android"
    private fun Element.attr(name: String): String? = getAttributeNS(ns, name).ifEmpty { null }

    @Test fun debugLoopbackInstallerOnlyAcceptsClearLoopbackHttp() {
        assertTrue(DebugPackInstall.permitsLoopback(URL("http://127.0.0.1:8080/pl.zip")))
        assertTrue(DebugPackInstall.permitsLoopback(URL("http://localhost:1234/pl.zip")))
        assertFalse(DebugPackInstall.permitsLoopback(URL("https://127.0.0.1:8080/pl.zip")))
        assertFalse(DebugPackInstall.permitsLoopback(URL("http://example.com:8080/pl.zip")))
        assertFalse(DebugPackInstall.permitsLoopback(URL("http://user@127.0.0.1:8080/pl.zip")))
        assertFalse(DebugPackInstall.permitsLoopback(URL("http://127.0.0.1/pl.zip")))
    }

    @Test fun mergedDebugManifestHasNoComponentOtherAppsCanUseToReachPackInstall() {
        val doc = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
            .newDocumentBuilder().parse(mergedDebugManifest())
        val application = doc.getElementsByTagName("application").item(0) as Element
        assertEquals("debug APK is debuggable for run-as", "true", application.attr("debuggable"))

        val components = ArrayList<Element>()
        for (tag in listOf("activity", "activity-alias", "service", "receiver", "provider")) {
            val list = doc.getElementsByTagName(tag)
            for (i in 0 until list.length) components.add(list.item(i) as Element)
        }
        val byName = components.associateBy { it.attr("name").orEmpty() }
        for (component in components) {
            val name = component.attr("name").orEmpty()
            val authority = component.attr("authorities").orEmpty()
            assertFalse("debug manifest exposes a language-pack component: $name",
                name.contains("languagepack", ignoreCase = true) || name.contains("DebugPackInstall") ||
                    name.contains("PackDebug") || name.contains("LanguagePacks", ignoreCase = true))
            assertFalse("debug manifest exposes a language-pack provider authority: $authority",
                authority.contains("language", ignoreCase = true) || authority.contains("pack", ignoreCase = true))
        }

        val exported = components.filter { it.attr("exported") == "true" }
            .map { it.attr("name").orEmpty() }.toSet()
        val expected = setOf(
            "ly.anoma.hex.MainActivity",
            "ly.anoma.hex.words.WordsActivity",
            "ly.anoma.hex.SpeechRequestActivity",
            "ly.anoma.hex.keyboard.HexKeyboard",
            "ly.anoma.hex.QuickDictationTile",
            "ly.anoma.hex.HexRecognitionService",
            "androidx.profileinstaller.ProfileInstallReceiver",
        )
        assertEquals("only pre-existing exported components may exist", expected, exported)
        assertEquals("android.permission.BIND_INPUT_METHOD",
            byName.getValue("ly.anoma.hex.keyboard.HexKeyboard").attr("permission"))
        assertEquals("false", byName.getValue("ly.anoma.hex.QuickDictationTile").attr("enabled"))
        assertEquals("android.permission.BIND_QUICK_SETTINGS_TILE",
            byName.getValue("ly.anoma.hex.QuickDictationTile").attr("permission"))
        assertEquals("false", byName.getValue("ly.anoma.hex.SpeechRequestActivity").attr("enabled"))
        assertEquals("false", byName.getValue("ly.anoma.hex.HexRecognitionService").attr("enabled"))
        assertEquals("android.permission.DUMP",
            byName.getValue("androidx.profileinstaller.ProfileInstallReceiver").attr("permission"))
        assertEquals("false", byName.getValue("ly.anoma.hex.QuickDictationActivity").attr("exported"))
        assertEquals("false", byName.getValue("androidx.core.content.FileProvider").attr("exported"))

        // No exported component is used for local pack installation; only the variant-gated page reads the
        // app-private inbox, and no main source references DebugPackInstall.
        val main = File(appDir(), "src/main/java")
        val mainText = main.walkTopDown().filter { it.isFile && it.name.endsWith(".kt") }
            .joinToString("\n") { it.readText() }
        assertFalse(mainText.contains("DebugPackInstall"))
        assertTrue(mainText.contains("PackDebug.installInbox(context)"))
        assertEquals("only the Add a language page may request the debug inbox scan",
            1, Regex("PackDebug\\.installInbox\\(").findAll(mainText).count())
        assertFalse(File(appDir(), "src/main/java/ly/anoma/hex/MainActivity.kt").readText().contains("installInbox"))
        assertFalse(File(appDir(), "src/main/java/ly/anoma/hex/words/WordsActivity.kt").readText().contains("DebugPackInstall"))
        assertFalse(File(appDir(), "src/main/java/ly/anoma/hex/language/PackDebug.kt").exists())
    }

    @Test fun releasePackDebugIsANoOpAndDebugInboxIsDebugOnly() {
        val release = File(appDir(), "src/release/java/ly/anoma/hex/language/PackDebug.kt")
        assertTrue(release.isFile)
        val releaseText = release.readText()
        assertTrue(releaseText.contains("fun installInbox(context: Context) = Unit"))
        for (forbidden in listOf("java.io.File", "DebugPackInstall", "debugInstall", "filesDir", "fromInbox", "inboxZip"))
            assertFalse("release PackDebug must not contain $forbidden", releaseText.contains(forbidden))

        val debug = File(appDir(), "src/debug/java/ly/anoma/hex/language/PackDebug.kt")
        assertTrue(debug.isFile)
        val debugText = debug.readText()
        for (required in listOf("DebugPackInstall.INBOX_DIR", "DebugPackInstall.inboxZip", "DebugPackInstall.fromInbox",
            "context.filesDir", "LanguagePacks.of(context)"))
            assertTrue("debug PackDebug missing $required", debugText.contains(required))
        assertFalse("no Android component is declared for the debug inbox",
            File(appDir(), "src/debug/AndroidManifest.xml").exists())
    }

    @Test fun runAsInboxInstallsThroughTheSamePinnedChecksAndConsumesTheFile() {
        val dir = kotlin.io.path.createTempDirectory("hex-inbox-test").toFile()
        try {
            val fixture = PackTestFixtures.fixture(dir.resolve("fixtures"))
            val s = store(dir.resolve("store"), fixture.entry)
            val inbox = dir.resolve("inbox").apply { mkdirs() }
            val placed = File(inbox, "pl-1.zip")
            fixture.zip.copyTo(placed, overwrite = true)
            assertEquals(placed, DebugPackInstall.inboxZip(inbox, fixture.entry))
            assertEquals(PackResult.Done, PackDebug.installInbox(s, inbox, listOf(fixture.entry)))
            assertEquals(PackState.Installed, await(s) { it is PackState.Installed })
            assertEquals(1, s.installedForLanguage("pl")!!.version)
            assertFalse("the inbox file is consumed once read", placed.exists())
            assertNull(DebugPackInstall.inboxZip(inbox, fixture.entry))

            // `<id>.zip` is also accepted; another name is ignored and left alone.
            val legacy = File(inbox, "pl.zip")
            fixture.zip.copyTo(legacy, overwrite = true)
            assertEquals(legacy, DebugPackInstall.inboxZip(inbox, fixture.entry))
            val ignored = File(inbox, "other.zip").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            val otherStore = store(dir.resolve("store-other"), fixture.entry)
            assertNull(PackDebug.installInbox(otherStore, dir.resolve("empty").apply { mkdirs() }, listOf(fixture.entry)))
            assertTrue(ignored.isFile)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun inboxRejectsWrongHashAndOversizedArchivesLikeADownloadAndConsumesThem() {
        val dir = kotlin.io.path.createTempDirectory("hex-inbox-bad").toFile()
        try {
            val fixture = PackTestFixtures.fixture(dir.resolve("fixtures"))
            val wrongHash = fixture.entry.copy(sha256 = "0".repeat(64))
            val s1 = store(dir.resolve("store-hash"), wrongHash)
            val inbox1 = dir.resolve("inbox-hash").apply { mkdirs() }
            val file1 = File(inbox1, "pl-1.zip")
            fixture.zip.copyTo(file1, overwrite = true)
            assertEquals(PackResult.Done, PackDebug.installInbox(s1, inbox1, listOf(wrongHash)))
            assertEquals(PackState.Failed(PackError.Checksum), await(s1) { it is PackState.Failed })
            assertNull(s1.installedForLanguage("pl"))
            assertFalse(file1.exists())

            val files = PackTestFixtures.defaultFiles()
            files["pl.valid"] = ByteArray(300_000) { 'a'.code.toByte() }
            val big = PackTestFixtures.fixture(dir.resolve("big"), files = files)
            val s2 = store(dir.resolve("store-big"), big.entry, limits = PackLimits(maxTotalBytes = 3_700_000L))
            val inbox2 = dir.resolve("inbox-big").apply { mkdirs() }
            val file2 = File(inbox2, "pl-1.zip")
            big.zip.copyTo(file2, overwrite = true)
            assertEquals(PackResult.Done, PackDebug.installInbox(s2, inbox2, listOf(big.entry)))
            assertEquals(PackState.Failed(PackError.Archive), await(s2) { it is PackState.Failed })
            assertNull(s2.installedForLanguage("pl"))
            assertFalse(file2.exists())

            // The store's debug gate still refuses local import if a release-style store is used.
            val s3 = store(dir.resolve("store-release"), fixture.entry, debug = false)
            val inbox3 = dir.resolve("inbox-release").apply { mkdirs() }
            val file3 = File(inbox3, "pl-1.zip")
            fixture.zip.copyTo(file3, overwrite = true)
            assertEquals(PackResult.Refused(PackError.Disabled), PackDebug.installInbox(s3, inbox3, listOf(fixture.entry)))
            assertTrue("a refused release-style store does not consume the file", file3.isFile)
            assertNull(s3.installedForLanguage("pl"))
        } finally {
            dir.deleteRecursively()
        }
    }
}
