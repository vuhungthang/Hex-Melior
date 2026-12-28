package ly.anoma.hex

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/** Release licence check: the repo-root notices and the APK's bundled credits cover what the APK contains,
 * and every bundled licence text is named by the in-app credits. Language-pack credits stay in the pack. */
class NoticesTest {
    private fun repoFile(relative: String): File {
        val roots = listOf(".", "..", "../..", "../../..", "android", "../android")
            .map(::File).filter { it.isDirectory }
        roots.firstOrNull { File(it, relative).isFile }?.let { return File(it, relative) }
        return File(relative)
    }

    @Test fun noticesAndInAppCreditsCoverTheAndroidApkAndEveryBundledLicenceText() {
        val notices = repoFile("THIRD_PARTY_NOTICES.md")
        assertTrue("THIRD_PARTY_NOTICES.md not found", notices.isFile)
        val text = notices.readText()
        for (required in listOf(
            "Hex Android APK Components",
            "Christopher",
            "Langton",
            "hex-license.txt",
            "Kotlin standard library and AndroidX",
            "kotlinx-coroutines",
            "Guava",
            "LLVM libc++",
            "Inter",
            "whisper.cpp and ggml",
            "Whisper Tiny",
            "Whisper Small",
            "ggml-small-q5_1.bin",
            "Dictation sounds",
            "resources/audio/sounds",
            "PoliMorf",
            "ParlaMint",
            "NKJP",
            "Helium314",
            "transcribe.cpp",
            "Google Books Ngram Viewer",
            "SCOWL",
            "Leipzig Corpora Collection",
            "RLA-ES Hunspell",
            "Norsk ordbank",
            "LDNOOBW",
            "Unicode License v3",
            "Debug builds bundle",
            "not bundled in the APK",
            "LICENSES.txt",
            "Credits action",
        )) assertTrue("THIRD_PARTY_NOTICES.md is missing $required", text.contains(required))

        // This Android-only repository's notices must not carry the upstream desktop
        // sections (Rust crates, Wayland, desktop-only models) back in.
        for (absent in listOf("Cargo.lock", "PP-OCRv6", "Orukeet", "models.dev", "Wayland",
            "input-method-unstable", "Parakeet Ultra", "Fluid Speech"))
            assertTrue("THIRD_PARTY_NOTICES.md must not mention $absent", !text.contains(absent))

        val credits = repoFile("src/main/assets/licenses/credits.txt")
        assertTrue("bundled credits not found at ${credits.path}", credits.isFile)
        val creditText = credits.readText()
        for (required in listOf(
            "hex-license.txt",
            "Bundled Whisper Tiny",
            "Whisper Small",
            "ggml-small-q5_1.bin",
            "kotlinx-coroutines",
            "Dictation sounds",
            "Polish",
            "whisper.cpp.txt",
            "transcribe.cpp.txt",
            "Full licence: apache-2.0.txt",
            "Full licence: libcxx.txt",
            "Full licence: inter-ofl.txt",
            "Full licence: google-books-cc-by-3.0.txt",
            "Full licence: cc-by-4.0.txt",
            "Full licence: cc0-1.0.txt",
            "Debug builds",
            "Debug builds include",
        )) assertTrue("bundled credits are missing $required", creditText.contains(required))

        val licenseDir = repoFile("src/main/assets/licenses")
        val bundledTexts = licenseDir.listFiles().orEmpty()
            .filter { it.isFile && it.name != "credits.txt" }.map { it.name }.sorted()
        assertTrue("no bundled licence texts found", bundledTexts.isNotEmpty())
        for (name in bundledTexts) {
            assertTrue("in-app credits do not name bundled licence file $name", creditText.contains(name))
        }
    }
}
