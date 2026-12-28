package ly.anoma.hex.cleanup

import java.net.URI
import java.util.Locale

/** Why a base URL cannot be used for AI clean-up, in the order a settings field reports them. */
internal enum class UrlProblem { Blank, NotHttps, UserInfo, QueryOrFragment, NoHost, Malformed }

/** Base-URL rules for an OpenAI-compatible provider: HTTPS only, no user info, query or fragment.
 * The endpoint is the base as entered (trailing slashes trimmed), with `/chat/completions` added
 * unless it already ends in it; `/v1` is never invented. Pure, so the rules test on the JVM. */
internal object CleanupUrls {
    fun validate(base: String?): UrlProblem? {
        val trimmed = base?.trim().orEmpty()
        if (trimmed.isEmpty()) return UrlProblem.Blank
        if (trimmed.any { it.isWhitespace() || it.isISOControl() }) return UrlProblem.Malformed
        val uri = try { URI(trimmed) } catch (_: Exception) { return UrlProblem.Malformed }
        if (!uri.scheme.equals("https", ignoreCase = true)) return UrlProblem.NotHttps
        if (uri.userInfo != null) return UrlProblem.UserInfo
        if (uri.query != null || uri.fragment != null) return UrlProblem.QueryOrFragment
        val host = uri.host
        if (host.isNullOrBlank()) return UrlProblem.NoHost
        return null
    }

    /** The POST endpoint for a valid [base], or null when [validate] objects. */
    fun endpoint(base: String?): String? {
        if (validate(base) != null) return null
        val trimmed = base!!.trim().trimEnd('/')
        return if (trimmed.endsWith("/chat/completions")) trimmed else "$trimmed/chat/completions"
    }

    /** The POST endpoint for online dictation: the base as entered (trailing slashes trimmed), with
     * `/audio/transcriptions` added unless it already ends in it; `/v1` is never invented. */
    fun transcriptionEndpoint(base: String?): String? {
        if (validate(base) != null) return null
        val trimmed = base!!.trim().trimEnd('/')
        return if (trimmed.endsWith("/audio/transcriptions")) trimmed else "$trimmed/audio/transcriptions"
    }

    /** [base]'s host, lowercased, when it is valid; else null. The saved key is bound to this. */
    fun hostOf(base: String?): String? {
        if (validate(base) != null) return null
        return URI(base!!.trim()).host?.lowercase(Locale.ROOT)
    }

    /** [base]'s host for people, with a non-default port included: "api.example.com" or
     * "api.example.com:8443", when it is valid; else null. Every visible destination uses this. */
    fun destinationOf(base: String?): String? {
        if (validate(base) != null) return null
        val uri = URI(base!!.trim())
        val host = uri.host?.lowercase(Locale.ROOT) ?: return null
        val port = if (uri.port < 0) 443 else uri.port
        return if (port == 443) host else "$host:$port"
    }

    /** Whether a saved key bound to [oldHost] must go when the base URL's host becomes [newHost]. */
    fun hostClearsKey(oldHost: String?, newHost: String?, hasKey: Boolean): Boolean =
        hasKey && oldHost != null && newHost != null && !oldHost.equals(newHost, ignoreCase = true)

    /** The binding a saved key belongs to: host plus effective port (443 when none is written),
     * so `:443` is the same binding as no port and `:8443` is a different one. */
    fun bindingOf(base: String?): String? {
        if (validate(base) != null) return null
        val uri = URI(base!!.trim())
        val host = uri.host?.lowercase(Locale.ROOT) ?: return null
        val port = if (uri.port < 0) 443 else uri.port
        return "$host:$port"
    }

    /** Whether a saved key bound to [oldBinding] must go when the binding becomes [newBinding]. */
    fun bindingClearsKey(oldBinding: String?, newBinding: String?, hasKey: Boolean): Boolean =
        hasKey && oldBinding != null && newBinding != null && !oldBinding.equals(newBinding, ignoreCase = true)

    /** Whether AI clean-up may be switched on: a valid URL, a model name and a saved key. */
    fun canEnable(baseUrl: String?, model: String?, hasKey: Boolean): Boolean =
        validate(baseUrl) == null && !model.isNullOrBlank() && hasKey

    /** Whether a host-and-port binding named at recording start still applies when sending: the start
     * named a valid binding and the provider's current destination is that same host and port. Pure. */
    fun bindingStillHolds(startBinding: String?, currentBinding: String?): Boolean =
        !startBinding.isNullOrBlank() && !currentBinding.isNullOrBlank() &&
            startBinding.equals(currentBinding, ignoreCase = true)

    /** The URL problem to show under the field, if any: only once the person has edited the field and
     * it has lost focus, so typing is never interrupted by an error and an untouched saved address
     * is never flagged. An empty field shows no error at all (even just cleared): the placeholder is
     * hint enough. Pure, for the tests. */
    fun visibleUrlProblem(problem: UrlProblem?, edited: Boolean, focused: Boolean): UrlProblem? =
        if (edited && !focused && problem != null && problem != UrlProblem.Blank) problem else null

    /** Whether Test may run: a valid URL, a model name and a key (saved or just typed), not already
     * testing. Pure, for the tests. */
    fun canTestProvider(baseUrl: String?, model: String?, hasKey: Boolean, testing: Boolean): Boolean =
        !testing && validate(baseUrl) == null && !model.isNullOrBlank() && hasKey
}
