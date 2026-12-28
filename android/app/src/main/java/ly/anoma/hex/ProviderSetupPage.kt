package ly.anoma.hex

import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.password
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.concurrent.Executors
import ly.anoma.hex.cleanup.AiCleanupPageState
import ly.anoma.hex.cleanup.AiCleanupSettings
import ly.anoma.hex.cleanup.CleanupClient
import ly.anoma.hex.cleanup.CleanupCall
import ly.anoma.hex.cleanup.CleanupConfig
import ly.anoma.hex.cleanup.CleanupOutcome
import ly.anoma.hex.cleanup.CleanupUrls
import ly.anoma.hex.cleanup.HttpCleanupTransport
import ly.anoma.hex.cleanup.PendingKey
import ly.anoma.hex.cleanup.ProviderConsent
import ly.anoma.hex.cleanup.ProviderEffective
import ly.anoma.hex.cleanup.ProviderDraft
import ly.anoma.hex.cleanup.ProviderStateCache
import ly.anoma.hex.cleanup.ProviderTestRuns
import ly.anoma.hex.onlinedictation.HttpOnlineTransport
import ly.anoma.hex.onlinedictation.OnlineConfig
import ly.anoma.hex.onlinedictation.OnlineDictationPageState
import ly.anoma.hex.onlinedictation.OnlineDictationSettings
import ly.anoma.hex.onlinedictation.OnlineOutcome
import ly.anoma.hex.onlinedictation.OnlineTranscriptionClient
import ly.anoma.hex.onlinedictation.WavWriter

/** Which provider's settings this page edits: Instructions (AI clean-up) or Online dictation.
 * Each keeps its own stored settings, key and Test, exactly as its old single page did. */
internal enum class ProviderKind { Instructions, Online }

/** The one fixed sentence the Instructions Test sends, and nothing else. */
private const val PROVIDER_TEST_SAMPLE = "ừm tôi muốn họp lúc chín giờ sáng mai, đúng không"

/** The provider form's in-memory state, owned by HexSettings for as long as the settings screen is
 * open, so Back from Privacy returns to the page it came from with its non-sensitive fields and an
 * unsaved key draft intact. Never written to saved instance state, preferences or logs. */
internal class ProviderForm(initialBaseUrl: String, initialModel: String, initialSavedKey: Boolean,
                            initialRevision: Int) {
    var baseUrl by mutableStateOf(initialBaseUrl)
    var model by mutableStateOf(initialModel)
    var pendingKey by mutableStateOf(PendingKey())
    var savedKey by mutableStateOf(initialSavedKey)
    var message by mutableStateOf<String?>(null)
    var messageNotice by mutableStateOf<Int?>(null)
    var messageFromTest by mutableStateOf(false)
    var testing by mutableStateOf(false)
    var urlEdited by mutableStateOf(false)
    var urlFocused by mutableStateOf(false)
    var lastBinding by mutableStateOf(CleanupUrls.bindingOf(initialBaseUrl))
    var seenRevision: Int = initialRevision
    var lastSnapshot: ProviderTestRuns.Snapshot? = null
    val runs = ProviderTestRuns()

    val keyDraft: String get() = pendingKey.text
    fun snapshot(instructions: String = "", savedKeyRevision: Long = 0L) =
        ProviderTestRuns.Snapshot(baseUrl.trim(), model.trim(), keyDraft.trim(), instructions, savedKeyRevision)
}

/** What the key row says after Delete: nothing on success, the translated failure on a failed clear. Pure. */
internal fun providerDeleteMessage(cleared: Boolean): Int? =
    if (cleared) null else R.string.provider_key_delete_failed

/** Settings › … › Provider: server URL, model and API key for one service, and its Test. No help
 * text stays on screen: the web-address error appears only after the field loses focus with invalid
 * content, and Test's note only while Test can run. A saved key is one row of dots with Delete at
 * its right end, usable only for its own host and port. Test (the only request allowed while the
 * feature is off) runs only on its tap, and never reports a result for settings that changed since. */
@Composable
internal fun ProviderSetupPage(kind: ProviderKind, revision: Int, form: ProviderForm,
                               openPrivacy: () -> Unit = {}) {
    val context = LocalContext.current
    val cleanupSettings = remember(context) { AiCleanupSettings(context) }
    val onlineSettings = remember(context) { OnlineDictationSettings(context) }
    val instructions = kind == ProviderKind.Instructions
    val testExecutor = remember(kind) {
        Executors.newSingleThreadExecutor { r -> Thread(r, "Hex provider test").apply { isDaemon = true } }
    }
    DisposableEffect(testExecutor) { onDispose { testExecutor.shutdownNow() } }
    // This page's own fields never send while it is actually in the foreground (see the callers).
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(windowFocused, kind) {
        if (instructions) AiCleanupPageState.showing = windowFocused
        else OnlineDictationPageState.showing = windowFocused
    }
    DisposableEffect(kind) {
        onDispose {
            form.runs.cancel()
            if (form.testing) {
                form.testing = false; form.message = null; form.messageNotice = null
                form.messageFromTest = false; form.lastSnapshot = null
            }
            if (form.messageNotice == R.string.ai_cleanup_host_changed) {
                form.message = null; form.messageNotice = null
            }
            if (instructions) AiCleanupPageState.showing = false
            else OnlineDictationPageState.showing = false
        }
    }
    val main = remember { Handler(Looper.getMainLooper()) }
    val providerCacheVersion by ProviderStateCache.changes.collectAsState()

    fun writeModel(value: String) { if (instructions) cleanupSettings.model = value else onlineSettings.model = value }
    fun editBaseUrl(value: String): Boolean = if (instructions) cleanupSettings.onBaseUrlEdited(value)
        else onlineSettings.onBaseUrlEdited(value)
    fun saveKey(value: String, binding: String?): Boolean {
        return if (instructions) cleanupSettings.saveKey(value, binding) else onlineSettings.saveKey(value, binding)
    }
    fun clearKey(): Boolean = if (instructions) cleanupSettings.clearKey() else onlineSettings.clearKey()
    fun keyDeletePending(): Boolean = if (instructions) cleanupSettings.keyDeletePending else onlineSettings.keyDeletePending
    fun hasKeyFileOnDisk(): Boolean = if (instructions) cleanupSettings.hasKeyFileOnDisk() else onlineSettings.hasKeyFileOnDisk()
    fun hasSavedKey(): Boolean = if (instructions) cleanupSettings.hasSavedKey() else onlineSettings.hasSavedKey()
    fun savedKeyFor(url: String?): String? = if (instructions) cleanupSettings.savedKeyFor(url)
        else onlineSettings.savedKeyFor(url)
    // One snapshot covers every input of the Test that just ran, including stored Instructions and
    // the saved-key revision, so a change made on another page cannot keep an old success standing.
    fun snapshotNow(): ProviderTestRuns.Snapshot {
        val currentInstructions = cleanupSettings.instructions.ifBlank { CleanupClient.DEFAULT_INSTRUCTIONS }
        val keyRevision = if (instructions) cleanupSettings.keyRevision() else onlineSettings.keyRevision()
        return form.snapshot(currentInstructions, keyRevision)
    }

    val effective: ProviderEffective = remember(revision, providerCacheVersion) {
        if (instructions) cleanupSettings.effectiveState() else onlineSettings.effectiveState()
    }
    val deletePending = remember(revision, providerCacheVersion) { keyDeletePending() }
    val unusableFileOnDisk = remember(revision, providerCacheVersion) {
        effective.keyUnavailable && hasKeyFileOnDisk()
    }

    // Follow changes made elsewhere while the form state stays in memory.
    LaunchedEffect(kind, revision, providerCacheVersion) {
        if (form.seenRevision != revision) {
            val storedUrl = if (instructions) cleanupSettings.baseUrl else onlineSettings.baseUrl
            val storedModel = if (instructions) cleanupSettings.model else onlineSettings.model
            val changedUrl = storedUrl != form.baseUrl
            if (changedUrl) {
                val (nextPending, cleared) = ProviderDraft.readyForDestination(form.pendingKey, storedUrl)
                form.pendingKey = nextPending
                if (cleared) {
                    form.runs.cancel(); form.testing = false; form.messageFromTest = false
                    form.message = context.getString(R.string.ai_cleanup_host_changed)
                    form.messageNotice = R.string.ai_cleanup_host_changed
                }
            }
            form.baseUrl = storedUrl
            CleanupUrls.bindingOf(storedUrl)?.let { form.lastBinding = it }
            form.model = storedModel
            form.seenRevision = revision
        }
        // Availability can change without a preference revision (temporary Keystore failure/recovery).
        if (form.savedKey != effective.keyUsable) form.savedKey = effective.keyUsable
        val last = form.lastSnapshot
        if (last != null && last != snapshotNow() && (form.testing || form.messageFromTest)) {
            form.runs.cancel()
            form.testing = false
            form.message = context.getString(R.string.provider_settings_changed)
            form.messageNotice = R.string.provider_settings_changed
            form.messageFromTest = true
            form.lastSnapshot = null
        }
    }

    val urlProblem = CleanupUrls.validate(form.baseUrl)
    val shownProblem = CleanupUrls.visibleUrlProblem(urlProblem, form.urlEdited, form.urlFocused)
    val hasTestKey = form.keyDraft.isNotBlank() || form.savedKey
    val canTest = CleanupUrls.canTestProvider(form.baseUrl, form.model, hasTestKey, form.testing)
    val missingHint = ProviderConsent.testMissingHint(form.baseUrl, form.model,
        hasTestKey || effective.paused, form.testing)
    val canCopyFromCleanup = remember(revision, providerCacheVersion, kind) {
        !instructions && cleanupSettings.addressAndKeyForCopy() != null
    }
    val ink = colorResource(R.color.ink)
    val fieldStyle = TextStyle(color = ink, fontFamily = inter, fontSize = 16.sp)

    fun edit(notice: Int? = null, keepHostNotice: Boolean = false) {
        val hadTest = form.testing || form.messageFromTest
        form.runs.cancel()
        form.testing = false
        form.messageFromTest = false
        form.lastSnapshot = null
        val next = ProviderConsent.otherEditNotice(hadTest, form.messageNotice, keepHostNotice, notice)
        form.messageNotice = next
        form.message = next?.let(context::getString)
    }

    fun runTest() {
        val (readyDraft, draftCleared) = ProviderDraft.readyForDestination(form.pendingKey, form.baseUrl)
        if (draftCleared) {
            form.pendingKey = readyDraft
            form.runs.cancel()
            form.testing = false
            form.messageFromTest = false
            form.lastSnapshot = null
            form.message = context.getString(R.string.ai_cleanup_host_changed)
            form.messageNotice = R.string.ai_cleanup_host_changed
            return
        }
        if (!canTest) return
        val base = form.baseUrl.trim()
        val modelName = form.model.trim()
        val key = form.keyDraft.trim().ifEmpty { savedKeyFor(base) ?: run { form.savedKey = false; return } }
        val snapshot = snapshotNow()
        val (generation, call) = form.runs.begin(snapshot)
        form.lastSnapshot = snapshot
        form.testing = true
        form.message = null
        form.messageNotice = null
        form.messageFromTest = false
        fun finish(reply: String) {
            val current = snapshotNow()
            when {
                form.runs.accept(generation, snapshot, current) -> {
                    form.runs.finish(generation)
                    form.testing = false
                    form.message = reply
                    form.messageNotice = null
                    form.messageFromTest = true
                    form.lastSnapshot = snapshot
                }
                // Same Test, but stored settings moved on since it started (possibly on another page).
                form.runs.changed(generation, snapshot, current) -> {
                    form.runs.cancel()
                    form.testing = false
                    form.message = context.getString(R.string.provider_settings_changed)
                    form.messageNotice = R.string.provider_settings_changed
                    form.messageFromTest = true
                    form.lastSnapshot = null
                }
                // Cancelled or superseded by an edit: the late reply is ignored.
                else -> Unit
            }
        }
        if (instructions) {
            val config = CleanupConfig(enabled = false, baseUrl = base, model = modelName, apiKey = key,
                instructions = cleanupSettings.instructions.ifBlank { CleanupClient.DEFAULT_INSTRUCTIONS })
            testExecutor.execute {
                val outcome = CleanupClient.clean(config, PROVIDER_TEST_SAMPLE, HttpCleanupTransport, call)
                val reply = when (outcome) {
                    is CleanupOutcome.Success -> context.getString(R.string.ai_cleanup_test_ok)
                    is CleanupOutcome.Failure ->
                        providerFailureText(context, outcome.reason, outcome.httpStatus, editing = true)
                }
                main.post { finish(reply) }
            }
        } else {
            val config = OnlineConfig(enabled = false, baseUrl = base, model = modelName, apiKey = key)
            val sample = WavWriter.sampleTonePcm()
            testExecutor.execute {
                val outcome = OnlineTranscriptionClient.transcribe(config, sample, sample.size,
                    emptyList(), HttpOnlineTransport, call)
                val reply = when (outcome) {
                    is OnlineOutcome.Success -> context.getString(R.string.online_dictation_test_ok)
                    is OnlineOutcome.Failure ->
                        providerFailureText(context, outcome.reason, outcome.httpStatus, editing = false)
                }
                main.post { finish(reply) }
            }
        }
    }

    fun retryDelete() {
        form.runs.cancel(); form.testing = false; form.messageFromTest = false
        form.lastSnapshot = null
        val cleared = clearKey()
        form.savedKey = hasSavedKey()
        form.pendingKey = PendingKey()
        form.message = providerDeleteMessage(cleared)?.let(context::getString)
        form.messageNotice = null
    }

    fun copyFromCleanup() {
        // Only on this tap: take AI clean-up's one consistent address+key snapshot (bound to that
        // address's own host and port), set the address, then save the key here bound to the new host.
        val copied = cleanupSettings.addressAndKeyForCopy() ?: return
        val (url, key) = copied
        form.runs.cancel(); form.testing = false; form.messageFromTest = false; form.lastSnapshot = null
        val (nextPending, _) = ProviderDraft.readyForDestination(form.pendingKey, url)
        form.pendingKey = nextPending
        form.baseUrl = url
        form.lastBinding = CleanupUrls.bindingOf(url)
        form.urlEdited = true
        onlineSettings.onBaseUrlEdited(url)
        val saved = onlineSettings.saveKey(key, CleanupUrls.bindingOf(url))
        form.savedKey = saved
        if (saved) {
            form.pendingKey = PendingKey()
            form.message = context.getString(R.string.online_dictation_copied)
            form.messageNotice = R.string.online_dictation_copied
        } else {
            // An incompatible draft was already cleared above; a compatible one stays. The service is
            // off and no binding was set.
            form.message = context.getString(R.string.provider_key_save_failed)
            form.messageNotice = R.string.provider_key_save_failed
        }
    }

    Column {
        Card {
            Column(Modifier.fillMaxWidth().padding(top = UiSpacing.rowTop, bottom = UiSpacing.rowVertical)) {
                Label(stringResource(R.string.ai_cleanup_base_url), weight = FontWeight.Medium)
                BasicTextField(value = form.baseUrl, onValueChange = { changed ->
                    val (nextPending, cleared) = ProviderDraft.readyForDestination(form.pendingKey, changed)
                    form.pendingKey = nextPending
                    form.baseUrl = changed
                    form.urlEdited = true
                    val oldBinding = form.lastBinding
                    val newBinding = CleanupUrls.bindingOf(changed)
                    val destinationChanged = oldBinding != null && newBinding != null &&
                        !oldBinding.equals(newBinding, ignoreCase = true)
                    if (newBinding != null) form.lastBinding = newBinding
                    val hadSavedKey = form.savedKey || hasSavedKey() || hasKeyFileOnDisk()
                    val bindingChanged = editBaseUrl(changed)
                    form.savedKey = hasSavedKey()
                    val keyLost = hadSavedKey && !form.savedKey
                    val notice = ProviderConsent.addressEditNotice(form.testing || form.messageFromTest,
                        form.messageNotice, cleared, bindingChanged || destinationChanged,
                        savedKeyLost = keyLost)
                    edit(notice, keepHostNotice = true)
                }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp)
                        .onFocusChanged { form.urlFocused = it.isFocused }
                        .semantics { contentDescription = context.getString(R.string.ai_cleanup_base_url) },
                    textStyle = fieldStyle, cursorBrush = SolidColor(ink),
                    decorationBox = { field ->
                        Box {
                            if (form.baseUrl.isEmpty()) Label(stringResource(R.string.ai_cleanup_base_url_hint), muted = true)
                            field()
                        }
                    })
                if (shownProblem != null) {
                    Label(stringResource(ProviderConsent.urlErrorText(shownProblem)), muted = true, size = 13,
                        mod = Modifier.padding(top = UiSpacing.titleToDescription))
                }
                if (!instructions && canCopyFromCleanup) {
                    Row(Modifier.fillMaxWidth().padding(top = 4.dp)) {
                        Action(stringResource(R.string.online_dictation_copy_cleanup)) { copyFromCleanup() }
                    }
                }
            }
            Rule()
            Column(Modifier.fillMaxWidth().padding(top = UiSpacing.rowTop, bottom = UiSpacing.rowVertical)) {
                Label(stringResource(R.string.ai_cleanup_model), weight = FontWeight.Medium)
                BasicTextField(value = form.model, onValueChange = { changed ->
                    form.model = changed
                    writeModel(changed)
                    edit(keepHostNotice = true)
                }, singleLine = true, modifier = Modifier.fillMaxWidth().padding(top = 6.dp)
                    .semantics { contentDescription = context.getString(R.string.ai_cleanup_model) },
                    textStyle = fieldStyle, cursorBrush = SolidColor(ink),
                    decorationBox = { field ->
                        Box {
                            if (form.model.isEmpty()) Label(stringResource(R.string.ai_cleanup_model_hint), muted = true)
                            field()
                        }
                    })
            }
            Rule()
            // Bottom padding is 6 dp only when a 48 dp action (Delete, or Save key) is this section's
            // last line: those centre their text with about 13 dp to spare below, so 6 + that spare
            // reads as the same space to the rule below as every other section's 16 dp. With the plain
            // key field last (nothing typed or saved), the normal 16 dp stands, matching Server URL
            // and Model above. The touch target stays 48 dp either way.
            val showSavedKey = (form.savedKey || effective.paused) && form.keyDraft.isEmpty()
            val hostChangedNotice = form.message != null && !deletePending &&
                form.messageNotice == R.string.ai_cleanup_host_changed
            val keyStatusShown = effective.paused || effective.reconfirmKey || effective.keyUnavailable
            val keyActionLast = (deletePending || showSavedKey || form.keyDraft.isNotBlank() || unusableFileOnDisk) &&
                !keyStatusShown && !hostChangedNotice
            Column(Modifier.fillMaxWidth().padding(top = UiSpacing.rowTop,
                bottom = if (keyActionLast) 6.dp else UiSpacing.rowVertical)) {
                Label(stringResource(R.string.ai_cleanup_key), weight = FontWeight.Medium)
                if (deletePending) {
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Label(stringResource(R.string.provider_key_delete_failed), muted = true, size = 13,
                            lines = Int.MAX_VALUE, mod = Modifier.weight(1f))
                        Action(stringResource(R.string.provider_key_delete_retry)) { retryDelete() }
                    }
                } else if (showSavedKey) {
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                        val saved = stringResource(R.string.provider_key_saved_a11y)
                        Label("••••••••", muted = true,
                            mod = Modifier.weight(1f).semantics { contentDescription = saved })
                        Action(stringResource(R.string.ai_cleanup_key_clear)) { retryDelete() }
                    }
                } else {
                    // Masked, password semantics for accessibility, autofill excluded at the hosting
                    // view above, and held in plain memory (never saved state), so the draft cannot
                    // be restored or offered to autofill.
                    BasicTextField(value = form.keyDraft, onValueChange = { changed ->
                        form.pendingKey = ProviderDraft.typed(form.pendingKey, changed, form.baseUrl)
                        edit()
                    }, singleLine = true,
                        modifier = Modifier.fillMaxWidth().padding(top = 6.dp).semantics { password() },
                        textStyle = fieldStyle, cursorBrush = SolidColor(ink),
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                        decorationBox = { field ->
                            Box {
                                if (form.keyDraft.isEmpty()) Label(stringResource(R.string.ai_cleanup_key_hint), muted = true)
                                field()
                            }
                        })
                    if (form.keyDraft.isNotBlank()) {
                        Row(Modifier.fillMaxWidth().padding(top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                            Action(stringResource(R.string.ai_cleanup_key_save)) {
                                val problem = CleanupUrls.validate(form.baseUrl)
                                if (problem == null) {
                                    form.runs.cancel(); form.testing = false; form.messageFromTest = false
                                    form.lastSnapshot = null
                                    val (readyDraft, draftCleared) = ProviderDraft.readyForDestination(form.pendingKey, form.baseUrl)
                                    form.pendingKey = readyDraft
                                    if (draftCleared) {
                                        form.message = context.getString(R.string.ai_cleanup_host_changed)
                                        form.messageNotice = R.string.ai_cleanup_host_changed
                                    } else {
                                        val binding = CleanupUrls.bindingOf(form.baseUrl)
                                        val saved = saveKey(form.keyDraft, binding)
                                        if (saved) {
                                            form.savedKey = true
                                            form.pendingKey = PendingKey()
                                            form.message = null
                                            form.messageNotice = null
                                        } else {
                                            // Keep the draft; the service is off and no binding was set.
                                            form.savedKey = false
                                            form.message = context.getString(R.string.provider_key_save_failed)
                                            form.messageNotice = R.string.provider_key_save_failed
                                        }
                                    }
                                } else {
                                    val (readyDraft, _) = ProviderDraft.readyForDestination(form.pendingKey, form.baseUrl)
                                    form.pendingKey = readyDraft
                                    form.runs.cancel(); form.testing = false; form.messageFromTest = false
                                    form.lastSnapshot = null
                                    form.message = context.getString(ProviderConsent.urlErrorText(problem))
                                    form.messageNotice = null
                                }
                            }
                        }
                    }
                    if (unusableFileOnDisk) {
                        Row(Modifier.fillMaxWidth().padding(top = 2.dp),
                            horizontalArrangement = Arrangement.End,
                            verticalAlignment = Alignment.CenterVertically) {
                            Action(stringResource(R.string.provider_key_delete_saved)) { retryDelete() }
                        }
                    }
                }
                if (hostChangedNotice) {
                    Label(form.message!!, muted = true, size = 13, lines = Int.MAX_VALUE,
                        mod = Modifier.padding(top = UiSpacing.titleToDescription))
                }
                when {
                    effective.paused -> Label(
                        stringResource(R.string.provider_paused_key_unavailable) + "\n" +
                            stringResource(R.string.provider_key_will_retry),
                        muted = true, size = 13, lines = Int.MAX_VALUE,
                        mod = Modifier.padding(top = UiSpacing.titleToDescription))
                    effective.reconfirmKey -> Label(stringResource(R.string.provider_key_legacy_reconfirm), muted = true,
                        size = 13, lines = Int.MAX_VALUE,
                        mod = Modifier.padding(top = UiSpacing.titleToDescription))
                    effective.keyUnavailable -> Label(stringResource(R.string.provider_key_unreadable), muted = true,
                        size = 13, lines = Int.MAX_VALUE,
                        mod = Modifier.padding(top = UiSpacing.titleToDescription))
                }
            }
            Rule()
            // Title and its note in one spaced column, like every other row's title and description.
            // The note (what Test sends, and where) shows only while Test can actually run; otherwise
            // a missing field is named once the address itself is valid, and the empty page stays quiet.
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                .clickable(enabled = canTest, role = Role.Button) { runTest() }
                .padding(top = UiSpacing.rowTop, bottom = UiSpacing.rowVertical)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(UiSpacing.titleToDescription)) {
                    Label(stringResource(if (form.testing) R.string.ai_cleanup_testing else R.string.ai_cleanup_test),
                        weight = FontWeight.Medium, muted = !canTest)
                    if (canTest) {
                        val destination = CleanupUrls.destinationOf(form.baseUrl)
                        if (destination != null) {
                            Label(stringResource(
                                if (instructions) R.string.test_instructions_note else R.string.test_online_note,
                                destination),
                                muted = true, size = 13, lines = Int.MAX_VALUE)
                        }
                    } else if (missingHint != null) {
                        Label(stringResource(missingHint), muted = true, size = 13, lines = Int.MAX_VALUE)
                    }
                }
            }
            if (form.message != null && !deletePending && !hostChangedNotice) {
                Label(form.message!!, muted = true, size = 13, lines = Int.MAX_VALUE,
                    mod = Modifier.padding(bottom = UiSpacing.rowVertical))
            }
        }
        Rule()
        Entry(stringResource(R.string.provider_privacy), action = openPrivacy)
    }
}
