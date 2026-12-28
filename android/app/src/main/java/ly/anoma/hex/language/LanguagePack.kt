package ly.anoma.hex.language

import java.io.File
import java.util.Locale

/** What an installed or catalogued language pack can do. Capabilities come from the signed manifest and the
 * bundled catalogue; the keyboard only enables a capability when both are true. */
internal data class PackCapabilities(
    val layout: Boolean,
    val longPress: Boolean,
    val suggestions: Boolean,
    val correction: Boolean,
    /** Off for Polish (`pl-1`) until a native speaker reviews autocorrect. */
    val autocorrect: Boolean,
    val capitals: Boolean,
) {
    val names: List<String>
        get() = buildList {
            if (layout) add("layout")
            if (longPress) add("longPress")
            if (suggestions) add("suggestions")
            if (correction) add("correction")
            if (autocorrect) add("autocorrect")
            if (capitals) add("capitals")
        }
}

/** Why a pack operation failed or a download state is [PackState.Failed]. [message] is a short English
 * reason for logs/tests; the later page can map the enum to its own localized copy. */
internal enum class PackError(val message: String) {
    Unknown("This pack is not in the catalogue."),
    NoDownloadAddress("No download address is configured for this pack yet."),
    UnsupportedHost("The pack download address is not an allowed GitHub release address."),
    Unavailable("This pack is not available right now."),
    AppTooOld("This pack needs a newer version of Hex."),
    Network("The download was interrupted. Try again to resume."),
    Server("The download server returned an invalid response."),
    Space("There is not enough free storage for this pack."),
    Checksum("The pack did not match its pinned SHA-256."),
    Archive("The pack archive is damaged or has invalid entries."),
    Manifest("The pack manifest does not match its pinned contents."),
    Layout("The pack layout description is invalid."),
    Model("The pack typing model is invalid."),
    Storage("The pack could not be saved on this phone."),
    NotInstalled("This pack is not installed."),
    Disabled("Local pack installation is only available in debug builds."),
}

/** The state shown for one pack in the later language-pack page. */
internal sealed interface PackState {
    /** In the catalogue, not installed. */
    data object Available : PackState
    /** Downloading with progress 0–100. */
    data class Downloading(val percent: Int) : PackState
    /** Bytes are complete and the archive is being verified, unpacked, validated and activated. */
    data object Installing : PackState
    /** On a network that charges for data: starts on Wi-Fi, or with [LanguagePackStore.useMobileData]. */
    data object WaitingForWifi : PackState
    /** A verified version is active on disk. */
    data object Installed : PackState
    /** The last operation failed; [reason] says why. An old installed version may still be usable. */
    data class Failed(val reason: PackError) : PackState
}

/** Result of an explicit page action ([LanguagePackStore.install], [cancel], [remove]). */
internal sealed interface PackResult {
    data object Done : PackResult
    data class Refused(val reason: PackError) : PackResult
}

/** The installed pack's layout: its letter rows and long-press options (each list starts with the key's own
 * letter). Built from `layout.json` after validation; the keyboard reads both from here, never hardcoded. */
internal data class PackedLayout(
    val languageTag: String,
    val rows: List<String>,
    val holds: Map<Char, List<String>>,
) {
    /** Long-press options for [c], including the key's own letter, cased as [c] is. */
    fun options(c: Char): List<String> {
        val options = holds[c.lowercaseChar()] ?: return emptyList()
        return if (c.isUpperCase()) options.map { it.uppercase(Locale.ROOT) } else options
    }
}

/** One entry of the bundled catalogue, pinned by download size and SHA-256. [url] is the GitHub release
 * address when hosting is configured; [capabilities] is the expected capability set for [version]. */
internal data class CatalogueEntry(
    val id: String,
    val languageTag: String,
    val name: String,
    val nativeName: String,
    val version: Int,
    val minAppVersionCode: Int,
    val sizeBytes: Long,
    /** Pinned unpacked size of the manifest's files (the extraction space needed before download + margin). */
    val unpackedBytes: Long,
    val sha256: String,
    val url: String?,
    val capabilities: PackCapabilities,
)

/** What a pack offers a person, in the page's short offer line: only what the download adds. Dictation
 * already works for built-in languages and is never a pack offer. */
internal enum class LanguagePackOffer { Typing, Suggestions }

/** A verified pack active on disk. The keyboard reads [layout] and the model/sidecar files from [directory]. */
internal data class InstalledPack(
    val id: String,
    val languageTag: String,
    val name: String,
    val nativeName: String,
    val version: Int,
    val minAppVersionCode: Int,
    val capabilities: PackCapabilities,
    val directory: File,
    val layout: PackedLayout,
    val installedBytes: Long,
) {
    val modelFile: File get() = File(directory, "$languageTag.hextm")
    val validFile: File get() = File(directory, "$languageTag.valid")
    val capitalsFile: File? get() = File(directory, "$languageTag.capitals").takeIf { it.isFile }
    val licensesFile: File get() = File(directory, "LICENSES.txt")
}

/** What the later language-pack page lists for one pack: pinned download size, installed size when present,
 * capabilities, current [state] and the installed version (which may be older than [version] during a failed
 * update). */
internal data class LanguagePackInfo(
    val id: String,
    val languageTag: String,
    val name: String,
    val nativeName: String,
    val version: Int,
    val minAppVersionCode: Int,
    val sizeBytes: Long,
    val installedBytes: Long?,
    val capabilities: PackCapabilities,
    /** True only when the catalogue address passes the narrow initial GitHub release policy. */
    val downloadable: Boolean,
    val state: PackState,
    val installedVersion: Int?,
) {
    val installed get() = installedVersion != null
}

/** Case- and accent-insensitive search key ("Polski" -> "polski", "PÓLSKI" -> "polski", "ł" -> "l"). */
internal fun searchFold(text: String): String = buildString {
    for (c in text.lowercase(Locale.ROOT)) {
        when (c) {
            'ł' -> append('l')
            else -> append(c)
        }
    }
}.let { java.text.Normalizer.normalize(it, java.text.Normalizer.Form.NFD) }
    .filter { Character.getType(it) != Character.NON_SPACING_MARK.toInt() }

/** Whether [query] matches the entry's localized, English or native name ignoring case and accents. An
 * empty query matches every pack. */
internal fun LanguagePackInfo.matches(query: String, localizedName: String = ""): Boolean {
    val needle = searchFold(query.trim())
    if (needle.isEmpty()) return true
    return searchFold(name).contains(needle) || searchFold(nativeName).contains(needle) ||
        (localizedName.isNotBlank() && searchFold(localizedName).contains(needle))
}
