package ly.anoma.hex.language

import java.net.URL
import java.net.URLDecoder
import java.util.Locale

/** The catalogue bundled with the app. Each entry pins the expected download's byte size and SHA-256.
 *
 * Polish `pl-1` is a release asset of the public repository `vuhungthang/hex-languages`. The first request
 * may only go to [GITHUB_HOST] under [RELEASE_PATH_PREFIX]; redirects may only go to the GitHub asset hosts
 * in [redirectHosts], over HTTPS on the default port with no user info. The zips themselves are not
 * committed; `android/scripts/build-language-pack-pl.py` reproduces `pl-1-rc2.zip` for the unchanged
 * `pl-1/pl-1.zip` address. */
internal object LanguagePackCatalogue {
    const val GITHUB_HOST = "github.com"
    const val RELEASE_PATH_PREFIX = "/vuhungthang/hex-languages/releases/download/"
    const val RELEASE_ASSETS_HOST = "release-assets.githubusercontent.com"
    const val OBJECTS_HOST = "objects.githubusercontent.com"
    const val MAX_REDIRECTS = 4

    val redirectHosts: Set<String> = setOf(RELEASE_ASSETS_HOST, OBJECTS_HOST)

    /** The exact hosts involved; [permitsPackUrl] is authoritative for stage and path limits. */
    val allowedHosts: Set<String> = redirectHosts + GITHUB_HOST

    val bundled: List<CatalogueEntry> = listOf(
        CatalogueEntry(
            id = "pl",
            languageTag = "pl",
            name = "Polish",
            nativeName = "Polski",
            version = 1,
            minAppVersionCode = 8,
            sizeBytes = 2_945_834L,
            unpackedBytes = 10_518_090L,
            sha256 = "e098547f88770a4a26442db0020aa8f0cd65cb0c25044c096237f2c74fbd3080",
            url = "https://$GITHUB_HOST${RELEASE_PATH_PREFIX}pl-1/pl-1.zip",
            // Autocorrect stays off by default until a native speaker reviews Polish autocorrect.
            capabilities = PackCapabilities(layout = true, longPress = true, suggestions = true,
                correction = true, autocorrect = false, capitals = true),
        )
    )

    fun entry(id: String): CatalogueEntry? = bundled.firstOrNull { it.id == id }
}

/** Whether [target] is an allowed pack download URL. The initial request (and only the initial request)
 * must be HTTPS on the default port with no user info, host `github.com`, and a release-download path under
 * [LanguagePackCatalogue.RELEASE_PATH_PREFIX] with no traversal. Redirect hops must be HTTPS on the default
 * port with no user info and exactly one of the two GitHub asset hosts; github.com is never allowed again. */
internal fun permitsPackUrl(target: URL, initial: Boolean = true): Boolean {
    if (target.protocol != "https" || target.userInfo != null || target.port !in listOf(-1, 443)) return false
    val host = target.host.lowercase(Locale.ROOT)
    if (!initial) return host in LanguagePackCatalogue.redirectHosts
    if (host != LanguagePackCatalogue.GITHUB_HOST) return false
    val path = target.path ?: return false
    val prefix = LanguagePackCatalogue.RELEASE_PATH_PREFIX
    if (!path.startsWith(prefix) || path.length == prefix.length) return false
    val decoded = try {
        URLDecoder.decode(path, Charsets.UTF_8.name())
    } catch (_: Exception) {
        return false
    }
    if (!decoded.startsWith(prefix) || decoded.length == prefix.length) return false
    if (decoded.any { it == '\u0000' || it == '\\' }) return false
    if (decoded.split('/').any { it == "." || it == ".." }) return false
    return true
}

/** Stage-aware compatibility wrapper restricted to an explicit host set; it never widens the policy. */
internal fun permitsPackUrl(target: URL, allowedHosts: Set<String>): Boolean {
    val host = target.host.lowercase(Locale.ROOT)
    if (host !in allowedHosts) return false
    return permitsPackUrl(target, initial = host == LanguagePackCatalogue.GITHUB_HOST)
}
