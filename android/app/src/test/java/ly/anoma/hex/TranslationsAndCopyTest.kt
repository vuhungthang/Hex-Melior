package ly.anoma.hex

import java.io.File
import ly.anoma.hex.speech.SpeechId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Findings 9, 11, 15 and the copy rules: all shipped languages carry every changed string, every
 * retired string is gone, the privacy document has seven expandable groups with short visible
 * summaries and all facts preserved indetails in every locale, and visible copy matches the words. */
class TranslationsAndCopyTest {
    private val res = File("src/main/res")
    private val fullLocales = listOf("de", "ru", "tr", "zh-rCN", "vi")
    private val modelLocales = listOf("es", "fr", "it", "nb", "vi")
    private val howTitles = listOf(
        "how_stays_on_phone_title", "how_online_dictation_title", "how_instructions_title",
        "how_stays_offline_title", "how_keys_connections_title", "how_tests_downloads_title",
        "how_saved_shared_title")
    private val howSummaries = howTitles.map { it.removeSuffix("_title") + "_summary" }
    private val howBodies = howTitles.map { it.removeSuffix("_title") + "_body" }
    private val howKeys = (howTitles + howSummaries + howBodies + "how_provider_note").toSet()
    private val oldHowKeys = setOf(
        "how_stays_on_phone", "how_online_receives", "how_stays_offline",
        "how_keys_connections", "how_tests_downloads", "how_saved_shared",
        "how_online_receives_title", "how_online_receives_body")

    private fun keysIn(dir: File): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        for (file in dir.listFiles().orEmpty().filter { it.isFile && it.name.endsWith(".xml") }.sortedBy { it.name }) {
            val text = file.readText()
            val regex = Regex("""<string\s+name="([^"]+)"[^>]*>(.*?)</string>""", RegexOption.DOT_MATCHES_ALL)
            for (match in regex.findAll(text)) out[match.groupValues[1]] = match.groupValues[2]
        }
        return out
    }

    private fun source(name: String): String {
        val roots = listOf("src/main/java", "../app/src/main/java", "android/app/src/main/java",
            "../../android/app/src/main/java").map(::File).filter { it.isDirectory }
        assertTrue("main sources not found from ${File("").absolutePath}", roots.isNotEmpty())
        return roots.first().walkTopDown().first { it.name == name }.readText()
    }

    private fun decodedParagraphs(raw: String): List<String> =
        raw.replace("\\n", "\n").split("\n").map { it.trim() }.filter { it.isNotEmpty() }

    private fun sentenceCount(paragraph: String): Int =
        Regex("[。！？]|[.!?]+(?=\\s|$)").findAll(paragraph).count()

    @Test fun providerServerUrlLabelAndTalkBackUseTheSameTranslation() {
        assertEquals("Server URL", keysIn(res.resolve("values"))["ai_cleanup_base_url"])
        for (locale in fullLocales) {
            val label = keysIn(res.resolve("values-$locale")).getValue("ai_cleanup_base_url")
            assertTrue("$locale: $label", "URL" in label)
        }
        val provider = source("ProviderSetupPage.kt")
        assertTrue(provider.contains("Label(stringResource(R.string.ai_cleanup_base_url)"))
        assertTrue(provider.contains("contentDescription = context.getString(R.string.ai_cleanup_base_url)"))
        assertTrue(provider.contains("keyboardType = KeyboardType.Uri"))
    }

    @Test fun providerRoutesExcludeVirtualAndHostAutofillBeforeFields() {
        val settings = source("HexSettings.kt")
        val guard = settings.substringAfter("val page = Page.valueOf(pageName)").substringBefore("when (page)")
        for (route in listOf("ProviderOnline", "ProviderInstructions", "AiCleanup"))
            assertTrue(route, "page == Page.$route" in guard)
        assertTrue("ExcludeProviderAutofill()" in guard)
        val effect = settings.substringAfter("private fun ExcludeProviderAutofill()")
        assertTrue("ComposeUiFlags.isSemanticAutofillEnabled = false" in effect.substringBefore("onDispose"))
        assertTrue("IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS" in effect.substringBefore("onDispose"))
        assertTrue("ComposeUiFlags.isSemanticAutofillEnabled = semanticAutofill" in effect.substringAfter("onDispose"))
    }

    @Test fun policyHasSevenGroupsHeadingSummaryAndDetailsInEveryLocale() {
        val base = keysIn(File(res, "values"))
        assertEquals(howKeys, base.filterKeys { it.startsWith("how_") }.keys)
        val headings = mapOf(
            "how_stays_on_phone_title" to "On this phone",
            "how_online_dictation_title" to "Online dictation",
            "how_instructions_title" to "Instructions",
            "how_stays_offline_title" to "When Hex stays offline",
            "how_keys_connections_title" to "API keys",
            "how_tests_downloads_title" to "Tests and downloads",
            "how_saved_shared_title" to "Saved words")
        val summaries = mapOf(
            "how_stays_on_phone_summary" to "Dictation works offline by default. Hex keeps no recording or transcript history.",
            "how_online_dictation_summary" to "When enabled, your provider turns your recording into text.",
            "how_instructions_summary" to "When enabled, your provider receives dictated text and your instructions.",
            "how_stays_offline_summary" to "Hex skips online services in private fields. The keyboard blocks dictation in recognised password fields.",
            "how_keys_connections_summary" to "Hex encrypts saved keys on this phone.",
            "how_tests_downloads_summary" to "Tests contact your provider, even when the service is off.",
            "how_saved_shared_summary" to "Hex stores your saved words on this phone.")
        for ((key, heading) in headings) assertEquals(heading, base.getValue(key))
        for ((key, summary) in summaries) assertEquals(summary, base.getValue(key))
        assertEquals("Hex can\\'t control what the provider keeps.", base.getValue("how_provider_note"))

        for (dirName in listOf("values") + fullLocales.map { "values-$it" }) {
            val keys = keysIn(File(res, dirName))
            assertEquals("how keys in $dirName", howKeys, keys.filterKeys { it.startsWith("how_") }.keys)
            for ((titleKey, summaryKey, bodyKey) in howTitles.zip(howSummaries).zip(howBodies).map { Triple(it.first.first, it.first.second, it.second) }) {
                val title = keys.getValue(titleKey).trim()
                val rawSummary = keys.getValue(summaryKey)
                val rawBody = keys.getValue(bodyKey)
                assertTrue("blank title $titleKey in $dirName", title.isNotEmpty())
                assertTrue("blank summary $summaryKey in $dirName", rawSummary.replace("\\n", "").isNotBlank())
                assertFalse("summary has a line break $summaryKey in $dirName", rawSummary.contains("\\n"))
                assertTrue("summary too long $summaryKey in $dirName: $rawSummary",
                    sentenceCount(rawSummary) in 1..2)
                assertTrue("body has no paragraph break in $dirName/$bodyKey", rawBody.contains("\\n"))
                val paragraphs = decodedParagraphs(rawBody)
                assertTrue("too few paragraphs in $dirName/$bodyKey: ${paragraphs.size}", paragraphs.size >= 2)
                if (bodyKey == "how_stays_offline_body") {
                    assertTrue("offline exclusions not split into short paragraphs in $dirName: ${paragraphs.size}",
                        paragraphs.size >= 6)
                }
                if (bodyKey == "how_saved_shared_body") {
                    assertTrue("saved words details missing new paragraph in $dirName: ${paragraphs.size}",
                        paragraphs.size >= 4)
                }
                assertTrue("body starts with or equals title in $dirName/$bodyKey",
                    paragraphs.first() != title && !paragraphs.first().startsWith(title))
                for (paragraph in paragraphs) {
                    val count = sentenceCount(paragraph)
                    assertTrue("paragraph not 1-2 sentences in $dirName/$bodyKey ($count): $paragraph",
                        count in 1..2)
                }
                assertFalse("old combined key still present in $dirName", titleKey.removeSuffix("_title") in keys)
            }
            assertFalse("old online key still present in $dirName", "how_online_receives_title" in keys)
            assertFalse("old online key still present in $dirName", "how_online_receives_body" in keys)
            assertFalse("old language fallback key still present in $dirName", "languages_model_missing" in keys)
        }

        val policy = howBodies.joinToString("\n") { decodedParagraphs(base.getValue(it)).joinToString(" ") }
        val facts = listOf(
            "off by default", "recording or transcript history", "practice history", "saved-word rules",
            "downloaded speech models", "typed text to the app", "keystrokes to online services",
            "decides how to use and store it", "turns it into text", "language code",
            "your instructions and the model name", "send a recording for editing", "runs first",
            "different service", "own privacy policy", "what the provider keeps", "fewer than three words",
            "no speech", "password fields", "private typing", "email, web address and non-text fields",
            "settings fields", "no recording or transcript is sent online", "same recording on this phone",
            "original dictated text", "encrypted HTTPS connections", "redirects to other addresses",
            "encrypted on this phone", "only to its configured service", "delete its saved key",
            "turn the service off", "generated tone, even when online dictation is off", "microphone",
            "fixed sample and your instructions", "selected model name and API key", "download server",
            "IP address", "word pairs, counts and when you corrected them", "export or share them",
            "words and corrections you choose to include", "saved spellings and corrections")
        for (fact in facts) assertTrue("missing privacy fact: $fact", policy.contains(fact))

        val sections = policySections()
        assertEquals(listOf("phone", "online", "instructions", "offline", "keys", "tests", "words"),
            sections.map { it.id })
        assertEquals(listOf("online", "instructions"), sections.filter { it.online }.map { it.id })
        assertEquals(listOf(R.string.how_stays_on_phone_title, R.string.how_online_dictation_title,
            R.string.how_instructions_title, R.string.how_stays_offline_title,
            R.string.how_keys_connections_title, R.string.how_tests_downloads_title,
            R.string.how_saved_shared_title), sections.map { it.title })
        assertEquals(listOf(R.string.how_stays_on_phone_summary, R.string.how_online_dictation_summary,
            R.string.how_instructions_summary, R.string.how_stays_offline_summary,
            R.string.how_keys_connections_summary, R.string.how_tests_downloads_summary,
            R.string.how_saved_shared_summary), sections.map { it.summary })
        assertEquals(listOf(R.string.how_stays_on_phone_body, R.string.how_online_dictation_body,
            R.string.how_instructions_body, R.string.how_stays_offline_body,
            R.string.how_keys_connections_body, R.string.how_tests_downloads_body,
            R.string.how_saved_shared_body), sections.map { it.details })

        val policyPage = source("PrivacyPolicyPage.kt")
        for (key in howKeys) assertTrue("PolicyPage missing $key", policyPage.contains("R.string.$key"))
        assertTrue(policyPage.contains("rememberSaveable"))
        assertTrue(policyPage.contains("heightIn(min = 48.dp)"))
        assertTrue(policyPage.contains("Role.Button"))
        assertTrue(policyPage.contains("stateDescription = state"))
        assertTrue(policyPage.contains("R.string.privacy_expanded"))
        assertTrue(policyPage.contains("R.string.privacy_collapsed"))
        assertTrue(policyPage.contains("if (section.online)"))
        assertTrue(policyPage.contains("R.string.how_provider_note"))
        assertTrue(policyPage.contains("Arrangement.spacedBy(UiSpacing.groupGap)"))
        assertTrue(policyPage.contains("Arrangement.spacedBy(UiSpacing.paragraphGap)"))
        assertTrue(policyPage.contains("UiSpacing.titleToDescription"))
        assertTrue(policyPage.contains("stringResource(section.details)"))
        assertTrue(policyPage.contains(".split(\"\\n\")"))

        val settings = source("HexSettings.kt")
        assertTrue(settings.contains("PrivacyPolicyPage()"))
        assertFalse(settings.contains("R.string.how_online_receives"))
        assertFalse(settings.contains("R.string.languages_model_missing"))
        assertTrue(settings.contains("internal const val PAGE_TITLE_MAX_LINES = Int.MAX_VALUE"))
        assertTrue(settings.contains("lines = PAGE_TITLE_MAX_LINES"))
        assertEquals("Your data", base.getValue("settings_privacy_policy"))
        for (locale in fullLocales) {
            assertTrue("blank settings_privacy_policy in $locale",
                keysIn(File(res, "values-$locale")).getValue("settings_privacy_policy").isNotBlank())
        }
    }

    @Test fun everyShippedLanguageHasEveryChangedStringAndRetiredOnesAreGone() {
        val requiredFull = setOf(
            "provider_off_key_unavailable", "provider_key_unreadable", "provider_need_model",
            "provider_need_key", "provider_settings_changed", "provider_key_save_failed",
            "provider_key_delete_failed", "provider_key_delete_retry", "provider_key_delete_saved",
            "provider_paused_key_unavailable", "provider_key_will_retry", "provider_key_legacy_reconfirm",
            "keyboard_route_recording", "keyboard_route_text", "keyboard_route_both_sent", "privacy_sent_to",
            "keyboard_release_insert", "keyboard_tap_insert",
            "instructions_default", "languages_choose_hint_one", "languages_max_three",
            "settings_keyboard", "settings_keyboard_summary",
            "languages_all", "setup_try_done", "models_selected", "models_summary_nano",
            "models_summary_small", "models_summary_english", "models_summary_tiny",
            "settings_privacy_policy", "practice_placeholder_choose", "languages_using_whisper",
            "privacy_expanded", "privacy_collapsed") + howKeys
        for (locale in fullLocales) {
            val keys = keysIn(File(res, "values-$locale"))
            for (key in requiredFull) {
                assertTrue("missing $key in $locale", key in keys)
                assertTrue("blank $key in $locale", keys.getValue(key).replace("\\n", "").isNotBlank())
            }
            for (key in listOf("provider_text_to_provider", "provider_text_to_host", "provider_voice_to_provider",
                "provider_voice_to_host", "provider_not_set_up", "provider_url_error_https",
                "provider_url_error_userinfo", "provider_url_error_query",
                "provider_confirm_instructions_text", "ai_cleanup_host_changed")) {
                assertTrue("missing $key in $locale", key in keys)
            }
        }
        val requiredModels = setOf("models_selected", "models_summary_nano", "models_summary_small",
            "models_summary_english", "models_summary_tiny")
        for (locale in modelLocales) {
            val keys = keysIn(File(res, "values-$locale"))
            for (key in requiredModels) assertTrue("missing $key in $locale", key in keys)
        }
        val removed = setOf("models_no_languages", "models_needs_memory", "models_all", "models_built_in",
            "keyboard_route_online", "models_use", "languages_model_missing", "keyboard_listening",
            "keyboard_route_both", "keyboard_route_two_services", "settings_keyboard_setup") + oldHowKeys
        val allDirs = listOf("values") + fullLocales.map { "values-$it" } + modelLocales.map { "values-$it" }
        for (dirName in allDirs.distinct()) {
            val keys = keysIn(File(res, dirName)).keys
            for (key in removed) assertFalse("retired $key still in $dirName", key in keys)
        }
    }

    @Test fun policyCopyOfflineSplitAndSavedWordsHints() {
        val base = keysIn(File(res, "values"))
        assertEquals("When enabled, your provider turns your recording into text.",
            base.getValue("how_online_dictation_summary"))
        assertEquals("When enabled, your provider receives dictated text and your instructions.",
            base.getValue("how_instructions_summary"))
        assertEquals("Hex skips online services in private fields. The keyboard blocks dictation in recognised password fields.",
            base.getValue("how_stays_offline_summary"))
        assertEquals("Hex stores your saved words on this phone.",
            base.getValue("how_saved_shared_summary"))
        assertTrue(base.getValue("how_saved_shared_body").contains(
            "With Instructions on, saved spellings and corrections may appear in text sent to your provider."))
        assertTrue(decodedParagraphs(base.getValue("how_stays_offline_body")).size >= 6)
        assertTrue(base.containsKey("provider_key_save_failed"))
        assertEquals("Couldn\\'t save the API key. Try again.", base.getValue("provider_key_save_failed"))
        // Online dictation does not send vocabulary hints or saved spellings; the policy says so only under Saved words.
        val transcription = source("OnlineTranscription.kt")
        assertTrue(transcription.contains("MultipartBody.build(wavBytes, config.model, language, boundary)"))
        assertFalse(transcription.contains("vocabulary"))
        assertFalse(transcription.contains("hints"))
        assertFalse(base.getValue("how_online_dictation_body").contains("saved spellings"))
    }

    @Test fun updatedProviderAndPanelCopyMatchesEveryLocale() {
        val expected = mapOf(
            "values" to mapOf(
                "provider_key_delete_failed" to "Couldn\\'t delete the API key.",
                "provider_key_legacy_reconfirm" to "Enter your API key again to confirm this provider.",
                "provider_key_delete_saved" to "Delete saved key",
                "keyboard_route_recording" to "Voice sent to %1\$s",
                "keyboard_route_text" to "Text sent to %1\$s",
                "keyboard_route_both_sent" to "Voice and text sent to %1\$s"),
            "values-de" to mapOf(
                "provider_key_delete_failed" to "Der API-Schlüssel konnte nicht gelöscht werden.",
                "provider_key_legacy_reconfirm" to "Gib deinen API-Schlüssel erneut ein, um diesen Anbieter zu bestätigen.",
                "provider_key_delete_saved" to "Gespeicherten Schlüssel löschen",
                "keyboard_route_recording" to "Sprache gesendet an %1\$s",
                "keyboard_route_text" to "Text gesendet an %1\$s",
                "keyboard_route_both_sent" to "Sprache und Text gesendet an %1\$s"),
            "values-ru" to mapOf(
                "provider_key_delete_failed" to "Не удалось удалить ключ API.",
                "provider_key_legacy_reconfirm" to "Введите ключ API снова, чтобы подтвердить этого провайдера.",
                "provider_key_delete_saved" to "Удалить сохранённый ключ",
                "keyboard_route_recording" to "Голос отправлен на %1\$s",
                "keyboard_route_text" to "Текст отправлен на %1\$s",
                "keyboard_route_both_sent" to "Голос и текст отправлены на %1\$s"),
            "values-tr" to mapOf(
                "provider_key_delete_failed" to "API anahtarı silinemedi.",
                "provider_key_legacy_reconfirm" to "Bu sağlayıcıyı onaylamak için API anahtarınızı yeniden girin.",
                "provider_key_delete_saved" to "Kayıtlı anahtarı sil",
                "keyboard_route_recording" to "Ses %1\$s adresine gönderildi",
                "keyboard_route_text" to "Metin %1\$s adresine gönderildi",
                "keyboard_route_both_sent" to "Ses ve metin %1\$s adresine gönderildi"),
            "values-zh-rCN" to mapOf(
                "provider_key_delete_failed" to "无法删除 API 密钥。",
                "provider_key_legacy_reconfirm" to "请重新输入你的 API 密钥以确认此提供商。",
                "provider_key_delete_saved" to "删除已保存的密钥",
                "keyboard_route_recording" to "语音已发送到 %1\$s",
                "keyboard_route_text" to "文本已发送到 %1\$s",
                "keyboard_route_both_sent" to "语音和文本已发送到 %1\$s"),
            "values-vi" to mapOf(
                "provider_key_delete_failed" to "Không xóa được khóa API.",
                "provider_key_legacy_reconfirm" to "Hãy nhập lại khóa API của bạn để xác nhận nhà cung cấp này.",
                "provider_key_delete_saved" to "Xóa khóa đã lưu",
                "keyboard_route_recording" to "Giọng nói đã gửi tới %1\$s",
                "keyboard_route_text" to "Văn bản đã gửi tới %1\$s",
                "keyboard_route_both_sent" to "Giọng nói và văn bản đã gửi tới %1\$s"))
        for ((dir, wanted) in expected) {
            val keys = keysIn(File(res, dir))
            for ((key, value) in wanted) {
                assertEquals("$dir/$key", value, keys[key])
            }
        }
    }

    @Test fun passwordFieldPolicySentenceUsesHexKeyboardInEveryLocale() {
        val expected = mapOf(
            "values" to "The Hex keyboard blocks dictation in recognised password fields.",
            "values-de" to "Die Hex-Tastatur blockiert Diktat in erkannten Passwortfeldern.",
            "values-ru" to "Клавиатура Hex блокирует диктовку в распознанных полях пароля.",
            "values-tr" to "Hex klavyesi tanınan parola alanlarında dikteyi engeller.",
            "values-zh-rCN" to "Hex 键盘会在识别到的密码字段中阻止听写。",
            "values-vi" to "Bàn phím Hex chặn đọc chính tả trong trường mật khẩu được nhận diện.")
        for ((dir, sentence) in expected) {
            val body = keysIn(File(res, dir)).getValue("how_stays_offline_body")
            assertTrue("$dir offline body must say the Hex keyboard blocks password dictation: $body",
                body.contains(sentence))
        }
        assertFalse(keysIn(File(res, "values")).getValue("how_stays_offline_body")
            .contains("It disables dictation in recognised password fields."))
    }

    @Test fun approvedVisibleCopyMatchesTheBaseResources() {
        val base = keysIn(File(res, "values"))
        assertEquals("Sends dictated text when on", base["provider_text_to_provider"])
        assertEquals("Dictated text goes to %1\$s", base["provider_text_to_host"])
        assertEquals("Sends voice when on", base["provider_voice_to_provider"])
        assertEquals("Voice goes to %1\$s", base["provider_voice_to_host"])
        assertEquals("Set up provider", base["provider_not_set_up"])
        assertEquals("Fix mistakes and repetitions. Keep my meaning and language.", base["instructions_default"])
        assertEquals("Fix mistakes and repetitions. Keep my meaning and language.", ly.anoma.hex.cleanup.CleanupClient.DEFAULT_INSTRUCTIONS)
        assertEquals("Three languages selected. Remove one first.", base["languages_max_three"])
        assertEquals("Other languages", base["languages_all"])
        assertEquals("Choose up to three.", base["languages_choose_hint_one"])
        assertEquals("Selected", base["models_selected"])
        assertEquals("Needs more memory", base["models_summary_nano"])
        assertEquals("All supported languages", base["models_summary_small"])
        assertEquals("Light, English only", base["models_summary_english"])
        assertEquals("Built in, less accurate", base["models_summary_tiny"])
        assertEquals("Dictation worked.", base["setup_try_done"])
        assertEquals("Your data", base["settings_privacy_policy"])
        assertEquals("Choose Hex to start", base["practice_placeholder_choose"])
        assertEquals("Using Whisper for these languages.", base["languages_using_whisper"])
        assertEquals("Expanded", base["privacy_expanded"])
        assertEquals("Collapsed", base["privacy_collapsed"])
        assertEquals("On this phone", base["how_stays_on_phone_title"])
        assertEquals("Dictation works offline by default. Hex keeps no recording or transcript history.", base["how_stays_on_phone_summary"])
        assertEquals("Online dictation", base["how_online_dictation_title"])
        assertEquals("When enabled, your provider turns your recording into text.", base["how_online_dictation_summary"])
        assertEquals("Instructions", base["how_instructions_title"])
        assertEquals("When enabled, your provider receives dictated text and your instructions.", base["how_instructions_summary"])
        assertEquals("When Hex stays offline", base["how_stays_offline_title"])
        assertEquals("Hex skips online services in private fields. The keyboard blocks dictation in recognised password fields.", base["how_stays_offline_summary"])
        assertEquals("API keys", base["how_keys_connections_title"])
        assertEquals("Hex encrypts saved keys on this phone.", base["how_keys_connections_summary"])
        assertEquals("Tests and downloads", base["how_tests_downloads_title"])
        assertEquals("Tests contact your provider, even when the service is off.", base["how_tests_downloads_summary"])
        assertEquals("Saved words", base["how_saved_shared_title"])
        assertEquals("Hex stores your saved words on this phone.", base["how_saved_shared_summary"])
        assertEquals("Hex can\\'t control what the provider keeps.", base["how_provider_note"])
        assertEquals("Off · API key unavailable", base["provider_off_key_unavailable"])
        assertEquals("API key unavailable. Save a new key, then turn this on.", base["provider_key_unreadable"])
        assertEquals("Couldn\\'t save the API key. Try again.", base["provider_key_save_failed"])
        assertEquals("Couldn\\'t delete the API key.", base["provider_key_delete_failed"])
        assertEquals("Retry", base["provider_key_delete_retry"])
        assertEquals("Delete saved key", base["provider_key_delete_saved"])
        assertEquals("Paused · API key unavailable", base["provider_paused_key_unavailable"])
        assertEquals("Hex will try again when the key is available.", base["provider_key_will_retry"])
        assertEquals("Enter your API key again to confirm this provider.", base["provider_key_legacy_reconfirm"])
        assertEquals("Sent to %1\$s", base["privacy_sent_to"])
        assertEquals("Voice sent to %1\$s", base["keyboard_route_recording"])
        assertEquals("Text sent to %1\$s", base["keyboard_route_text"])
        assertEquals("Voice and text sent to %1\$s", base["keyboard_route_both_sent"])
        assertFalse(base.containsKey("keyboard_route_both"))
        assertFalse(base.containsKey("keyboard_route_two_services"))
        for (locale in fullLocales) {
            val keys = keysIn(File(res, "values-$locale"))
            for (key in listOf("provider_key_delete_failed", "provider_key_delete_retry",
                "provider_key_delete_saved", "provider_paused_key_unavailable", "provider_key_will_retry",
                "provider_key_legacy_reconfirm", "keyboard_route_both_sent", "keyboard_route_recording",
                "keyboard_route_text", "privacy_sent_to")) {
                assertTrue("missing $key in $locale", key in keys)
                assertTrue("blank $key in $locale", keys.getValue(key).replace("\\n", "").isNotBlank())
            }
        }
        val page = source("ProviderSetupPage.kt")
        val retryBlock = page.substringAfter("fun retryDelete()").substringBefore("fun copyFromCleanup()")
        assertTrue("Retry reports the clear result", retryBlock.contains("val cleared = clearKey()"))
        assertTrue("Retry shows the failure message", retryBlock.contains("providerDeleteMessage(cleared)"))
        val pendingBlock = page.substringAfter("if (deletePending)").substringBefore("} else if (showSavedKey")
        assertTrue("Pending delete keeps the failure copy", pendingBlock.contains("R.string.provider_key_delete_failed"))
        assertTrue("Pending delete offers Retry", pendingBlock.contains("R.string.provider_key_delete_retry"))
        assertEquals(null, providerDeleteMessage(cleared = true))
        assertEquals(R.string.provider_key_delete_failed, providerDeleteMessage(cleared = false))
        assertEquals("Voice sent to %1\$s", base["keyboard_route_recording"])
        assertEquals("Text sent to %1\$s", base["keyboard_route_text"])
        assertEquals("Voice and text sent to %1\$s", base["keyboard_route_both_sent"])
        assertEquals("Server URL changed. Enter a key for this service.", base["ai_cleanup_host_changed"])
        assertEquals("Your text and instructions go to %1\$s. The provider\\'s privacy policy applies.",
            base["provider_confirm_instructions_text"])
        // "Every language" is true for every dictation language Hex offers.
        assertTrue(SpeechId.Small.supportsEveryDictationLanguage())
        assertTrue(SpeechId.Tiny.supportsEveryDictationLanguage())
    }
}
