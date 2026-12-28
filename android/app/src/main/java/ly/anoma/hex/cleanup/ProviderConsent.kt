package ly.anoma.hex.cleanup

import java.util.Locale
import ly.anoma.hex.R

/** What a provider does now, from its stored switch and whether its saved key can be used for the
 * current destination. Fail closed: anything unclear reads as not sending. [Unresolved] means the
 * cached state has not been resolved for this revision/key-file state yet (or is stale), which is
 * distinct from a resolved off state. */
internal enum class ProviderRun { On, Off, KeyUnavailable, Paused, ReconfirmKey, Unresolved }

internal data class ProviderEffective(val run: ProviderRun, val destination: String?, val binding: String?,
                                      val keyUsable: Boolean) {
    val on get() = run == ProviderRun.On
    val keyUnavailable get() = run == ProviderRun.KeyUnavailable || run == ProviderRun.ReconfirmKey
    val paused get() = run == ProviderRun.Paused
    val reconfirmKey get() = run == ProviderRun.ReconfirmKey
}

/** The one effective state every page, Test, Copy, Privacy and the keyboard read. A switch that is on
 * with an incomplete setup, no stored consent matching the current host and port, or a saved key that
 * cannot be read or belongs to another host or port is never on: no plain Off vs On guess by whoever
 * asks. Pure, for the tests. */
internal fun providerRun(enabled: Boolean, validUrl: Boolean, model: String?, keyUsable: Boolean,
                         consentMatches: Boolean = true): ProviderRun = when {
    !enabled -> ProviderRun.Off
    !validUrl || model.isNullOrBlank() -> ProviderRun.Off
    !keyUsable -> ProviderRun.KeyUnavailable
    !consentMatches -> ProviderRun.Off
    else -> ProviderRun.On
}

/** The normalized host-and-port identity of a stored consent (or destination): a value with no port
 * is the default HTTPS port 443, so a legacy consent naming only a host counts only for that port. */
internal fun consentIdentity(value: String?): String? {
    val text = value?.trim()?.lowercase(Locale.ROOT).orEmpty()
    if (text.isEmpty()) return null
    val colon = text.lastIndexOf(':')
    val port = if (colon >= 0) text.substring(colon + 1) else ""
    return if (port.isNotEmpty() && port.all { it in '0'..'9' }) text else "$text:443"
}

/** Whether turning a provider on needs the plain-words confirmation first: it does when the
 * destination it would send to has not been acknowledged for that same host and port. Automatic
 * sends also require that stored consent; a working key with matching consent stays on, and a
 * legacy stored host counts for the default HTTPS port only. Pure, for the tests. */
internal object ProviderConsent {
    fun needsConfirm(acknowledged: String?, destination: String?): Boolean {
        val current = consentIdentity(destination) ?: return false
        return consentIdentity(acknowledged) != current
    }

    /** Whether stored consent matches the current destination: automatic sends require this. */
    fun matches(acknowledged: String?, destination: String?): Boolean =
        destination != null && consentIdentity(destination) != null && !needsConfirm(acknowledged, destination)

    /** What the confirmation dialog names: always the real destination, however long (the dialog
     * text wraps); never a stand-in. Only a complete provider reaches the dialog, so a null host
     * here is unreachable and names nothing. Pure, for the tests. */
    fun confirmHost(host: String?): String = host.orEmpty()

    /** The destination captured when the dialog opened, confirmed only if the provider still targets
     * that exact host and port and can send. Pure, for the tests. */
    data class ConsentTarget(val binding: String, val destination: String)

    fun confirmAllowed(targetBinding: String?, currentBinding: String?, ready: Boolean): Boolean =
        ready && !targetBinding.isNullOrBlank() && targetBinding == currentBinding

    /** The message an edit leaves in place of a Test result or in-flight Test: the edit's own notice if
     * it has one, else "Settings changed. Test again."; an edit with no Test leaves nothing. Pure. */
    fun editNotice(hadTest: Boolean, notice: Int? = null): Int? = when {
        notice != null -> notice
        hadTest -> R.string.provider_settings_changed
        else -> null
    }

    /** Notice after an address-field edit: a cleared draft, a changed host or port, or a saved key
     * deleted by clearing/invalidating the address shows the host-changed notice, and once shown it stays
     * through further address typing until a key is typed or the page is left. Pure, for the tests. */
    fun addressEditNotice(hadTest: Boolean, current: Int?, cleared: Boolean, destinationChanged: Boolean,
                          savedKeyLost: Boolean = false): Int? = when {
        cleared || destinationChanged || savedKeyLost -> R.string.ai_cleanup_host_changed
        current == R.string.ai_cleanup_host_changed -> R.string.ai_cleanup_host_changed
        else -> editNotice(hadTest)
    }

    /** Notice after editing another field: typing a key clears a host-changed notice; keeping it for a
     * model edit still turns a stale Test result into the settings-changed notice. Pure. */
    fun otherEditNotice(hadTest: Boolean, current: Int?, keepHostChanged: Boolean, notice: Int? = null): Int? = when {
        notice != null -> notice
        keepHostChanged && current == R.string.ai_cleanup_host_changed -> R.string.ai_cleanup_host_changed
        else -> editNotice(hadTest)
    }

    /** Why Test cannot run yet, once the address itself is valid: the first required field still
     * missing. Blank while the address is missing or invalid (the address field owns that feedback)
     * or while a Test runs, so the initial empty page stays quiet. Pure, for the tests. */
    fun testMissingHint(baseUrl: String?, model: String?, hasKey: Boolean, testing: Boolean): Int? = when {
        testing -> null
        CleanupUrls.validate(baseUrl) != null -> null
        model.isNullOrBlank() -> R.string.provider_need_model
        !hasKey -> R.string.provider_need_key
        else -> null
    }

    /** What tapping a provider's switch does: off turns off; on with an incomplete provider opens
     * the Provider page and stays off; on complete asks for confirmation first when [needsConfirm]
     * says so (first use, or the host changed since it was last acknowledged), else turns on. */
    enum class ToggleAction { TurnOff, OpenProvider, Confirm, TurnOn }

    fun toggleAction(turningOn: Boolean, canEnable: Boolean, needsConfirm: Boolean): ToggleAction = when {
        !turningOn -> ToggleAction.TurnOff
        !canEnable -> ToggleAction.OpenProvider
        needsConfirm -> ToggleAction.Confirm
        else -> ToggleAction.TurnOn
    }

    /** The switch note's string for each state: [voice] selects the recording wording. On with a
     * complete provider ([host] non-null) names the host; off, ready or not, names none. Pure. */
    fun goingNote(voice: Boolean, on: Boolean, host: String?): Int = when {
        on && host != null -> if (voice) R.string.provider_voice_to_host else R.string.provider_text_to_host
        voice -> R.string.provider_voice_to_provider
        else -> R.string.provider_text_to_provider
    }

    /** The one short line under the web-address field for a [problem]: user info and a query or
     * fragment name their own fix; everything else asks for a valid HTTPS address. Pure. */
    fun urlErrorText(problem: UrlProblem): Int = when (problem) {
        UrlProblem.UserInfo -> R.string.provider_url_error_userinfo
        UrlProblem.QueryOrFragment -> R.string.provider_url_error_query
        else -> R.string.provider_url_error_https
    }
}

/** An unsaved API-key draft in memory and the destination it was entered for (the host-and-port
 * binding, or null before a valid address was known). Never saved anywhere. Pure, for the tests. */
internal data class PendingKey(val text: String = "", val binding: String? = null)

internal object ProviderDraft {
    /** A change to the key draft: a new non-blank draft starts bound to the current valid destination. */
    fun typed(previous: PendingKey, text: String, baseUrl: String?): PendingKey = when {
        text.isBlank() -> PendingKey()
        previous.text.isBlank() -> PendingKey(text, CleanupUrls.bindingOf(baseUrl))
        else -> previous.copy(text = text)
    }

    /** Before the draft is used for [baseUrl] (or an address is replaced with it): keep a pending
     * key only when the host and port are the same valid destination; any other destination, or an
     * invalid/empty one, clears the draft (fail closed). Returns the pending key and whether it was
     * cleared. Pure, for the tests. */
    fun readyForDestination(pending: PendingKey, baseUrl: String?): Pair<PendingKey, Boolean> {
        if (pending.text.isBlank()) return pending to false
        val binding = CleanupUrls.bindingOf(baseUrl)
        if (pending.binding != null && binding != null && pending.binding.equals(binding, ignoreCase = true)) {
            return pending to false
        }
        return PendingKey() to true
    }

    /** After the address text changes: keep a pending key only when the host and port are the same
     * valid destination before and after. Any other change — empty, invalid, partial or a different
     * destination — clears the draft (fail closed) so it is never offered, tested or saved for another
     * address. Returns the pending key and whether it was cleared. Pure. */
    fun addressChanged(pending: PendingKey, newUrl: String?): Pair<PendingKey, Boolean> =
        readyForDestination(pending, newUrl)
}
