package ly.anoma.hex

import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ly.anoma.hex.keyboard.ClipboardHistory
import ly.anoma.hex.keyboard.CorrectionStrength
import ly.anoma.hex.keyboard.HardwareShortcut
import ly.anoma.hex.keyboard.HeightLearning
import ly.anoma.hex.keyboard.HoldDelay
import ly.anoma.hex.keyboard.HoldSpace
import ly.anoma.hex.keyboard.KeyboardFont
import ly.anoma.hex.keyboard.KeyColor
import ly.anoma.hex.keyboard.SwipeSensitivity
import ly.anoma.hex.keyboard.VoiceOnly
import ly.anoma.hex.speech.*
import ly.anoma.hex.typing.AdaptiveTouchModel
import ly.anoma.hex.typing.AdaptiveTouchStore
import ly.anoma.hex.typing.TypingPreferences
import ly.anoma.hex.words.ImportedWordsRows
import kotlin.math.roundToInt

/** One segmented choice row's chip: [label] shown, ticked while [chosen]. */
@Composable
internal fun ChipsRow(options: List<Pair<String, Boolean>>, pick: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEachIndexed { i, (label, chosen) ->
            Box(Modifier.clip(RoundedCornerShape(50))
                .background(colorResource(if (chosen) R.color.ink else R.color.sheet))
                .clickable(role = Role.Button) { pick(i) }
                .semantics { selected = chosen }
                .padding(horizontal = 14.dp, vertical = 9.dp), contentAlignment = Alignment.Center) {
                Label(label, size = 14, inverted = chosen, muted = !chosen)
            }
        }
    }
}

/** A titled segmented choice inside a card: its name over its chips. */
@Composable
private fun ChoiceRow(title: String, options: List<Pair<String, Boolean>>, pick: (Int) -> Unit) {
    Label(title, size = 14, mod = Modifier.padding(end = 16.dp, top = 10.dp))
    ChipsRow(options, pick)
}

/** A small drawn keyboard, for Appearance and Keyboard height: the letters' rows as key boxes, the rows'
 * height following [share] so a taller keyboard reads taller. No numbers anywhere. */
@Composable
internal fun KeyboardPreview(share: Float) {
    val key = colorResource(R.color.key)
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
        .background(colorResource(R.color.keyboard)).padding(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        for (row in listOf("qwertyuiop", "asdfghjkl", "zxcvbnm")) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                for (letter in row) {
                    Box(Modifier.weight(1f).height((30f * share).dp.coerceIn(18.dp, 44.dp))
                        .clip(RoundedCornerShape(5.dp)).background(key),
                        contentAlignment = Alignment.Center) { Label(letter.toString(), size = 12) }
                }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            Box(Modifier.weight(1.4f).height((30f * share).dp.coerceIn(18.dp, 44.dp))
                .clip(RoundedCornerShape(5.dp)).background(colorResource(R.color.modifier)),
                contentAlignment = Alignment.Center) { Label("123", size = 11) }
            Box(Modifier.weight(4f).height((30f * share).dp.coerceIn(18.dp, 44.dp))
                .clip(RoundedCornerShape(5.dp)).background(key), contentAlignment = Alignment.Center) {
                Label(stringResource(R.string.app_name), size = 11, muted = true)
            }
            Box(Modifier.weight(1.4f).height((30f * share).dp.coerceIn(18.dp, 44.dp))
                .clip(RoundedCornerShape(5.dp)).background(colorResource(R.color.modifier)),
                contentAlignment = Alignment.Center) { Label("↵", size = 12) }
        }
    }
}

/** The height row's state, in words only: Auto at the middle, otherwise how far the keys have moved. */
@Composable
private fun heightSummary(share: Float) = stringResource(when (HeightLearning.band(share)) {
    -3 -> R.string.height_auto_much_shorter
    -2 -> R.string.height_auto_slightly_short
    1 -> R.string.height_auto_slightly_tall
    2 -> R.string.height_auto_tall
    3 -> R.string.height_auto_much_taller
    else -> R.string.height_auto
})

private data class HubEntry(val page: Page, val title: Int, val aliases: List<Int> = emptyList())

private val hubSections: List<Pair<Int, List<HubEntry>>> = listOf(
    R.string.keyboard_section_type to listOf(
        HubEntry(Page.Typing, R.string.settings_typing,
            listOf(R.string.settings_autocorrect, R.string.settings_spatial, R.string.settings_correction,
                R.string.settings_punctuation_spacing, R.string.settings_delete_words, R.string.delete_words)),
        HubEntry(Page.Feedback, R.string.settings_feedback,
            listOf(R.string.settings_popups, R.string.settings_haptics, R.string.settings_sound_vibration)),
        HubEntry(Page.SwipeTyping, R.string.settings_swipe,
            listOf(R.string.swipe_sensitivity, R.string.swipe_legacy)),
        HubEntry(Page.Prediction, R.string.settings_prediction_dictionaries,
            listOf(R.string.next_word_suggestions, R.string.settings_swear_words, R.string.learn_words,
                R.string.imported_words, R.string.settings_personal_dictionary)),
        HubEntry(Page.Voice, R.string.settings_voice,
            listOf(R.string.voice_only_mode, R.string.voice_bar_from_menu,
                R.string.hardware_shortcut)),
    ),
    R.string.keyboard_section_look to listOf(
        HubEntry(Page.Appearance, R.string.settings_appearance,
            listOf(R.string.settings_theme, R.string.key_colors, R.string.settings_keyboard_height_title,
                R.string.settings_font_size)),
        HubEntry(Page.ToolbarActions, R.string.settings_toolbar_actions,
            listOf(R.string.keyboard_tools, R.string.hex_key_left, R.string.password_manager_suggestions)),
        HubEntry(Page.Emoji, R.string.settings_emoji,
            listOf(R.string.emoji_search, R.string.emoji_favourites, R.string.emoji_suggestions, R.string.pinned_emoji)),
        HubEntry(Page.Clipboard, R.string.settings_clipboard,
            listOf(R.string.clipboard_history, R.string.offer_copied, R.string.clipboard_keys)),
    ),
    R.string.keyboard_section_system to listOf(
        HubEntry(Page.Advanced, R.string.settings_advanced,
            listOf(R.string.settings_touch_accuracy, R.string.settings_keys_hold, R.string.settings_layouts,
                R.string.hardware_keyboard, R.string.test_keyboard_on_home)),
    ),
)

/** Settings › Keyboard: the hub. One calm column of the three sections, with a search field over it that
 * finds a page by its title or by the controls on it. */
@Composable
internal fun KeyboardHubPage(open: (Page) -> Unit) {
    val context = LocalContext.current
    var query by remember { mutableStateOf("") }
    val ink = colorResource(R.color.ink)
    androidx.compose.foundation.text.BasicTextField(value = query, onValueChange = { query = it },
        singleLine = true,
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
            .background(colorResource(R.color.sheet)).padding(horizontal = 14.dp, vertical = 12.dp)
            .semantics { contentDescription = context.getString(R.string.settings_search_keyboard) },
        textStyle = androidx.compose.ui.text.TextStyle(color = ink, fontFamily = inter, fontSize = 15.sp),
        cursorBrush = androidx.compose.ui.graphics.SolidColor(ink),
        decorationBox = { field ->
            Box {
                if (query.isEmpty()) Label(stringResource(R.string.settings_search_keyboard), muted = true, size = 15)
                field()
            }
        })
    val needle = query.trim().lowercase()
    if (needle.isEmpty()) {
        for ((section, entries) in hubSections) {
            Label(stringResource(section), muted = true, size = 14,
                mod = Modifier.padding(top = 8.dp))
            Card {
                entries.forEachIndexed { i, entry ->
                    if (i != 0) Rule()
                    Entry(stringResource(entry.title), action = { open(entry.page) })
                }
            }
        }
    } else {
        val all = hubSections.flatMap { it.second }
        val results = all.filter { entry ->
            context.getString(entry.title).lowercase().contains(needle) ||
                entry.aliases.any { context.getString(it).lowercase().contains(needle) }
        }
        Card {
            results.forEachIndexed { i, entry ->
                if (i != 0) Rule()
                Entry(stringResource(entry.title), action = { open(entry.page) })
            }
        }
    }
}

/** Keyboard › Typing: the two switches and the three sub-pages, each entry row naming its state. */
@Composable
internal fun TypingPage(typing: TypingPreferences, revision: Int, open: (Page) -> Unit) {
    val autoCapitalize = remember(revision) { typing.autoCapitalize }
    val autocorrect = remember(revision) { typing.autocorrect }
    val strength = remember(revision) { typing.correctionStrength }
    val punctuationOn = remember(revision) {
        listOf(typing.smartQuotes, typing.autoSpaceAfterPunctuation, typing.marksTakeFixSpace,
            typing.marksKeepSpace, typing.closingQuoteTakesSpace).count { it }
    }
    val deleteWords = remember(revision) { typing.deleteWords }
    val deleteDelay = remember(revision) { typing.deleteWordsDelay }
    Card {
        Toggle(stringResource(R.string.settings_auto_capitalisation),
            stringResource(R.string.settings_auto_capitalisation_detail), autoCapitalize) { typing.autoCapitalize = it }
        Rule(); Toggle(stringResource(R.string.settings_autocorrect),
            stringResource(R.string.settings_autocorrect_detail), autocorrect) { typing.autocorrect = it }
        Rule(); Entry(stringResource(R.string.settings_correction),
            value = stringResource(when (strength) {
                CorrectionStrength.Light -> R.string.correction_strength_light
                CorrectionStrength.Standard -> R.string.correction_strength_standard
                CorrectionStrength.Strong -> R.string.correction_strength_strong
            }), action = { open(Page.Correction) })
        Rule(); Entry(stringResource(R.string.settings_punctuation_spacing),
            value = stringResource(R.string.settings_count_on, punctuationOn), action = { open(Page.PunctuationSpacing) })
        Rule(); Entry(stringResource(R.string.settings_delete_words),
            value = if (deleteWords) stringResource(R.string.settings_on) + " · " +
                stringResource(R.string.hold_delay_millis, deleteDelay) else stringResource(R.string.settings_off),
            action = { open(Page.DeleteWords) })
    }
}

/** Keyboard › Typing › Correction. */
@Composable
internal fun CorrectionPage(typing: TypingPreferences, revision: Int) {
    val spatial = remember(revision) { typing.spatial }
    val strength = remember(revision) { typing.correctionStrength }
    val doubleSpace = remember(revision) { typing.doubleSpacePeriod }
    Card {
        // Always switchable, even with Autocorrect off: it is a saved preference, and a row that eats taps while
        // still drawing an on switch reads as broken.
        Toggle(stringResource(R.string.settings_spatial), stringResource(R.string.settings_spatial_detail),
            spatial) { typing.spatial = it }
        Rule()
        ChoiceRow(stringResource(R.string.correction_strength), listOf(
            stringResource(R.string.correction_strength_light) to (strength == CorrectionStrength.Light),
            stringResource(R.string.correction_strength_standard) to (strength == CorrectionStrength.Standard),
            stringResource(R.string.correction_strength_strong) to (strength == CorrectionStrength.Strong))) { i ->
            typing.correctionStrength = CorrectionStrength.entries[i]
        }
        Rule(); Toggle(stringResource(R.string.double_space_period),
            stringResource(R.string.double_space_period_detail), doubleSpace) { typing.doubleSpacePeriod = it }
    }
}

/** Keyboard › Typing › Punctuation & spacing. */
@Composable
internal fun PunctuationSpacingPage(typing: TypingPreferences, revision: Int) {
    val smartQuotes = remember(revision) { typing.smartQuotes }
    val autoSpace = remember(revision) { typing.autoSpaceAfterPunctuation }
    val marksTakeFixSpace = remember(revision) { typing.marksTakeFixSpace }
    val marksKeepSpace = remember(revision) { typing.marksKeepSpace }
    val closingQuote = remember(revision) { typing.closingQuoteTakesSpace }
    Card {
        Toggle(stringResource(R.string.smart_quotes), stringResource(R.string.smart_quotes_detail), smartQuotes) { typing.smartQuotes = it }
        Rule(); Toggle(stringResource(R.string.auto_space_after_punctuation),
            stringResource(R.string.auto_space_after_punctuation_detail), autoSpace) { typing.autoSpaceAfterPunctuation = it }
        Rule(); Toggle(stringResource(R.string.marks_take_fix_space),
            stringResource(R.string.marks_take_fix_space_detail), marksTakeFixSpace) { typing.marksTakeFixSpace = it }
        Rule(); Toggle(stringResource(R.string.marks_keep_space),
            stringResource(R.string.marks_keep_space_detail), marksKeepSpace) { typing.marksKeepSpace = it }
        Rule(); Toggle(stringResource(R.string.closing_quote_takes_space),
            stringResource(R.string.closing_quote_takes_space_detail), closingQuote) { typing.closingQuoteTakesSpace = it }
    }
}

/** Keyboard › Typing › Delete words. */
@Composable
internal fun DeleteWordsPage(typing: TypingPreferences, revision: Int) {
    Card { DeleteWordsRows(typing, revision) }
}

/** Keyboard › Feedback. */
@Composable
internal fun FeedbackPage(typing: TypingPreferences, revision: Int, open: (Page) -> Unit) {
    val popups = remember(revision) { typing.popups }
    val haptics = remember(revision) { typing.haptics }
    val holdClick = remember(revision) { typing.holdClick }
    val slideTicks = remember(revision) { typing.slideTicks }
    val silent = remember(revision) { typing.silentKeys }
    val clickVolume = remember(revision) { typing.keyClickVolume }
    val clickPercent = remember(revision) { typing.keyClickPercent }
    val vibration = remember(revision) { typing.keyVibration }
    val vibrationPercent = remember(revision) { typing.keyVibrationPercent }
    val soundSummary = when {
        silent -> stringResource(R.string.settings_off)
        clickVolume -> stringResource(R.string.settings_on) + " · " +
            stringResource(R.string.key_click_volume_percent, clickPercent)
        vibration -> stringResource(R.string.settings_on) + " · " +
            stringResource(R.string.key_vibration_percent, vibrationPercent)
        else -> stringResource(R.string.settings_off)
    }
    Card {
        Toggle(stringResource(R.string.settings_popups), stringResource(R.string.settings_popups_detail), popups) { typing.popups = it }
        Rule(); Toggle(stringResource(R.string.settings_haptics), stringResource(R.string.settings_haptics_detail), haptics) { typing.haptics = it }
        if (haptics) {
            Rule(); Toggle(stringResource(R.string.hold_click), stringResource(R.string.hold_click_detail), holdClick) { typing.holdClick = it }
            Rule(); Toggle(stringResource(R.string.slide_ticks), stringResource(R.string.slide_ticks_detail), slideTicks) { typing.slideTicks = it }
        }
        Rule(); Entry(stringResource(R.string.settings_sound_vibration), value = soundSummary,
            action = { open(Page.SoundVibration) })
    }
}

/** Keyboard › Feedback › Sound & vibration. */
@Composable
internal fun SoundVibrationPage(typing: TypingPreferences, revision: Int) {
    Card {
        KeyClickRows(typing, revision)
        Rule()
        KeyVibrationRows(typing, revision)
    }
}

/** Keyboard › Swipe typing. */
@Composable
internal fun SwipeTypingPage(typing: TypingPreferences, revision: Int) {
    val swipe = remember(revision) { typing.swipe }
    val sensitivity = remember(revision) { typing.swipeSensitivity }
    val count = remember(revision) { typing.swipeSuggestionCount }
    val deleteLetters = remember(revision) { typing.swipeDeleteLetters }
    val legacy = remember(revision) { typing.swipeLegacy }
    Card {
        Toggle(stringResource(R.string.settings_swipe), stringResource(R.string.settings_swipe_detail), swipe) { typing.swipe = it }
        if (swipe) {
            Rule()
            ChoiceRow(stringResource(R.string.swipe_sensitivity), listOf(
                stringResource(R.string.swipe_sensitivity_gentle) to (sensitivity == SwipeSensitivity.Gentle),
                stringResource(R.string.swipe_sensitivity_standard) to (sensitivity == SwipeSensitivity.Standard),
                stringResource(R.string.swipe_sensitivity_responsive) to (sensitivity == SwipeSensitivity.Responsive))) { i ->
                typing.swipeSensitivity = SwipeSensitivity.entries[i]
            }
            Rule()
            ChoiceRow(stringResource(R.string.swipe_words_in_strip), listOf(
                "3" to (count == 3), "4" to (count == 4))) { i ->
                typing.swipeSuggestionCount = listOf(3, 4)[i]
            }
        }
        Rule(); Toggle(stringResource(R.string.swipe_delete_letters),
            stringResource(R.string.swipe_delete_letters_detail), deleteLetters) { typing.swipeDeleteLetters = it }
        Rule(); Toggle(stringResource(R.string.swipe_legacy), stringResource(R.string.swipe_legacy_detail), legacy) { typing.swipeLegacy = it }
    }
}

/** Keyboard › Prediction & dictionaries. */
@Composable
internal fun PredictionPage(typing: TypingPreferences, revision: Int) {
    val context = LocalContext.current
    val nextWord = remember(revision) { typing.nextWordSuggestions }
    val swear = remember(revision) { typing.suggestSwearWords }
    val learn = remember(revision) { typing.learnWords }
    Card {
        Toggle(stringResource(R.string.next_word_suggestions),
            stringResource(R.string.next_word_suggestions_detail), nextWord) { typing.nextWordSuggestions = it }
        Rule(); Toggle(stringResource(R.string.settings_swear_words),
            stringResource(R.string.settings_swear_words_detail), swear) { typing.suggestSwearWords = it }
        Rule(); Toggle(stringResource(R.string.learn_words), stringResource(R.string.learn_words_detail), learn) { typing.learnWords = it }
        Rule(); ImportedWordsRows(typing, revision)
    }
    Card {
        Entry(stringResource(R.string.settings_personal_dictionary),
            stringResource(R.string.settings_personal_dictionary_detail), "↗",
            { try { context.startActivity(Intent(Settings.ACTION_USER_DICTIONARY_SETTINGS)) } catch (_: android.content.ActivityNotFoundException) {} })
    }
}

/** Keyboard › Voice: Hex as a voice input, and nothing else anywhere. */
@Composable
internal fun VoicePage(typing: TypingPreferences, revision: Int, open: (Page) -> Unit) {
    val context = LocalContext.current
    val voiceOnly = remember(revision) { typing.voiceOnly }
    val fromMenu = remember(revision) { typing.voiceBarFromMenu }
    val first = remember(revision) { typing.voiceBarFirst }
    val shortcut = remember(revision) { typing.hardwareShortcut }
    // The speech model row names the model that will really write the next dictation, as
    // Settings home does, instead of a hard-coded "On-device" (HEX040-VIS-007).
    val speech = remember(context) { SpeechPreferences(context) }
    val speechReady = speechModelReadiness()
    val speechSelected = selectedSpeechModel(speech, revision)
    val speechInUse = speechModelPlan(speechSelected, speech.chosenLanguages,
        speech.translation && speech.translatable, speechReady).inUse
    val hold = remember(revision) { typing.hardwareShortcutHold }
    // The voice bar, as it sits in a field: the mic pill and its level bars.
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(50))
        .background(colorResource(R.color.sheet)).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        androidx.compose.foundation.Image(painterResource(R.drawable.ic_mic), null, Modifier.size(20.dp),
            colorFilter = androidx.compose.ui.graphics.ColorFilter.tint(colorResource(R.color.ink)))
        Label(stringResource(R.string.voice_bar_preview), mod = Modifier.weight(1f))
        Row(horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically) {
            for (h in listOf(8, 14, 10, 16, 7)) {
                Box(Modifier.width(3.dp).height(h.dp).clip(RoundedCornerShape(2.dp))
                    .background(colorResource(R.color.ink)))
            }
        }
    }
    Card {
        Toggle(stringResource(R.string.voice_only_mode), stringResource(R.string.voice_only_detail),
            voiceOnly, noteLines = Int.MAX_VALUE) {
            typing.voiceOnly = it; VoiceOnly.setEnabledFromSettings(context, it)
        }
        Rule(); Toggle(stringResource(R.string.voice_bar_from_menu),
            stringResource(R.string.voice_bar_from_menu_detail), fromMenu) { typing.voiceBarFromMenu = it }
        if (fromMenu) {
            Rule(); Toggle(stringResource(R.string.voice_bar_first),
                stringResource(R.string.voice_bar_first_detail), first,
                noteLines = Int.MAX_VALUE) { typing.voiceBarFirst = it }
        }
        // No Volume-in-the-Hex-menu toggle here: this line has no Hex menu for it to add a row
        // to (the menu is gone, see KeyboardView.openMenu), so the switch only pretended to
        // act (HEX040-VIS-002). The stored preference stays, harmless, for a future menu.
        Rule(); Entry(stringResource(R.string.model_title), speechInUse.title,
            action = { open(Page.Models) })
    }
    Card {
        Entry(stringResource(R.string.hardware_shortcut), stringResource(R.string.hardware_shortcut_detail),
            value = stringResource(shortcut.label), action = { open(Page.HardwareShortcuts) },
            noteLines = Int.MAX_VALUE)
        if (shortcut != HardwareShortcut.Off) {
            Rule(); Toggle(stringResource(R.string.hardware_shortcut_hold),
                stringResource(R.string.hardware_shortcut_hold_detail), hold,
                noteLines = Int.MAX_VALUE) { typing.hardwareShortcutHold = it }
        }
    }
}

/** The app theme chosen in Appearance, in the setup store: null is the system, "light" and "dark" force it.
 * The app screens and the keyboard follow it ([HexTheme], [ThemeChoice]); on this line the keyboard
 * already rebuilds in the chosen colours, so no separate IME forcing is needed here. */
internal fun appTheme(context: Context): Boolean? = ThemeChoice.stored(context)


internal fun setAppTheme(context: Context, dark: Boolean?) {
    val edit = context.getSharedPreferences("setup", Context.MODE_PRIVATE).edit()
    if (dark == null) edit.remove("theme") else edit.putString("theme", if (dark) "dark" else "light")
    edit.commit()
    // Carry the choice into the platform night mode at once, so every activity and the IME follow it.
    ThemeChoice.apply(context)
}

/** Keyboard › Appearance: theme, key colours, and the way to height and font size. */
@Composable
internal fun AppearancePage(typing: TypingPreferences, revision: Int, open: (Page) -> Unit) {
    val context = LocalContext.current
    var theme by remember(revision) { mutableStateOf(appTheme(context)) }
    val keyColors = remember(revision) { typing.keyColors }
    val keyColor = remember(revision) { typing.keyColor }
    val share = remember(revision) { typing.heightShare }
    val fontPercent = remember(revision) { typing.keyboardFontPercent }
    // No split-keyboard toggle here: this line has no split layout (SplitKeys) to switch.
    KeyboardPreview(share)
    Card {
        ChoiceRow(stringResource(R.string.settings_theme), listOf(
            stringResource(R.string.theme_system) to (theme == null),
            stringResource(R.string.theme_light) to (theme == false),
            stringResource(R.string.theme_dark) to (theme == true))) { i ->
            val pick = listOf(null, false, true)[i]
            setAppTheme(context, pick); theme = pick
        }
        Rule(); Toggle(stringResource(R.string.key_colors), null, keyColors) { typing.keyColors = it }
        if (keyColors) {
            Rule(); Entry(stringResource(R.string.key_color), value = stringResource(keyColor.label),
                action = { open(Page.KeyColors) })
        }
        Rule(); Entry(stringResource(R.string.settings_keyboard_height_title), value = heightSummary(share),
            action = { open(Page.KeyboardHeight) })
        Rule(); Entry(stringResource(R.string.settings_font_size),
            value = stringResource(R.string.keyboard_font_percent, fontPercent),
            action = { open(Page.FontSize) })
    }
}

/** Keyboard › Appearance › Keyboard height: a live keyboard preview with a drag handle at its top edge.
 * No number is shown anywhere: dragging resizes the preview, letting go keeps it (in the height's own
 * percent, 75–125 internally). Learn from typing may then move it slowly; a fresh drag wins until new
 * signals accumulate. */
@Composable
internal fun KeyboardHeightPage(typing: TypingPreferences, revision: Int) {
    val density = LocalDensity.current.density
    var percent by remember(revision) { mutableFloatStateOf(typing.heightShare * 100f) }
    var dragging by remember { mutableStateOf(false) }
    val learn = remember(revision) { typing.adaptiveKeyboardHeight }
    val baseHeight = 190f
    val dragDescription = stringResource(R.string.height_drag_to_resize)
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Label(stringResource(if (dragging) R.string.height_release_when_right else R.string.height_drag_to_resize),
            muted = true, size = 14)
    }
    Column(Modifier.fillMaxWidth()) {
        // The drag handle: a pill above the preview, wide enough to find. It sits in the flow
        // instead of over the preview's top edge, where it covered the t/y keys beneath it
        // (HEX040-VIS-004).
        Box(Modifier.align(Alignment.CenterHorizontally).width(84.dp).height(26.dp)
            .semantics { contentDescription = dragDescription }
            .pointerInput(Unit) {
                detectVerticalDragGestures(
                    onDragStart = { dragging = true },
                    onDragEnd = {
                        dragging = false
                        typing.setDraggedHeightPercent(percent.roundToInt())
                    },
                    onDragCancel = { dragging = false },
                    onVerticalDrag = { change, amount ->
                        change.consume()
                        percent = (percent - amount / density / baseHeight * 100f)
                            .coerceIn(ly.anoma.hex.keyboard.CustomHeight.MIN.toFloat(),
                                ly.anoma.hex.keyboard.CustomHeight.MAX.toFloat())
                    })
            }, contentAlignment = Alignment.Center) {
            Box(Modifier.size(44.dp, 5.dp).clip(RoundedCornerShape(50))
                .background(colorResource(R.color.ink)))
        }
        Box(Modifier.height((baseHeight * percent / 100f).dp.coerceIn(110.dp, 280.dp))) {
            KeyboardPreview(percent / 100f)
        }
    }
    Card {
        Toggle(stringResource(R.string.learn_from_typing),
            stringResource(R.string.learn_from_typing_detail), learn) { typing.adaptiveKeyboardHeight = it }
        Rule(); Entry(stringResource(R.string.height_reset_default), value = "",
            action = { typing.resetHeightToDefault(); percent = 100f })
    }
}

/** Keyboard › Appearance › Font size: one slider. */
@Composable
internal fun FontSizePage(typing: TypingPreferences, revision: Int) {
    var percent by remember(revision) { mutableIntStateOf(typing.keyboardFontPercent) }
    Card {
        StepSlider(stringResource(R.string.settings_font_size),
            stringResource(R.string.keyboard_font_percent, percent), percent,
            KeyboardFont.MIN, KeyboardFont.MAX, KeyboardFont.STEP,
            change = { percent = it }, done = { typing.keyboardFontPercent = percent })
    }
    Label(stringResource(R.string.font_size_detail), muted = true, size = 14, lines = Int.MAX_VALUE)
}

/** Keyboard › Toolbar & actions. */
@Composable
internal fun ToolbarActionsPage(typing: TypingPreferences, revision: Int) {
    val tools = remember(revision) { typing.keyboardTools }
    val between = remember(revision) { typing.toolsBetweenWords }
    val hexLeft = remember(revision) { typing.hexKeyLeft }
    val password = remember(revision) { typing.passwordManagerSuggestions }
    Card {
        Toggle(stringResource(R.string.keyboard_tools), stringResource(R.string.keyboard_tools_detail), tools) { typing.keyboardTools = it }
        if (tools) {
            Rule(); Toggle(stringResource(R.string.tools_between_words),
                stringResource(R.string.tools_between_words_detail), between,
                noteLines = Int.MAX_VALUE) { typing.toolsBetweenWords = it }
        }
        Rule(); Toggle(stringResource(R.string.hex_key_left),
            stringResource(R.string.hex_key_left_detail), hexLeft) { typing.hexKeyLeft = it }
        Rule(); Toggle(stringResource(R.string.password_manager_suggestions),
            stringResource(R.string.password_manager_suggestions_detail), password) { typing.passwordManagerSuggestions = it }
    }
}

/** Keyboard › Emoji. */
@Composable
internal fun EmojiPage(typing: TypingPreferences, revision: Int) {
    val search = remember(revision) { typing.emojiSearch }
    val favourites = remember(revision) { typing.emojiFavourites }
    val pinned = remember(revision) { typing.pinnedEmoji }
    val suggestions = remember(revision) { typing.emojiSuggestions }
    Card {
        Toggle(stringResource(R.string.emoji_search), stringResource(R.string.emoji_search_detail), search) { typing.emojiSearch = it }
        Rule(); Toggle(stringResource(R.string.emoji_favourites),
            stringResource(R.string.emoji_favourites_detail), favourites,
            noteLines = Int.MAX_VALUE) { typing.emojiFavourites = it }
        if (favourites) {
            Rule(); Entry(stringResource(R.string.pinned_emoji),
                value = if (pinned.isEmpty()) stringResource(R.string.pinned_emoji_none)
                else stringResource(R.string.pinned_emoji_count, pinned.size))
        }
        Rule(); Toggle(stringResource(R.string.emoji_suggestions),
            stringResource(R.string.emoji_suggestions_detail), suggestions) { typing.emojiSuggestions = it }
    }
}

/** Keyboard › Clipboard. */
@Composable
internal fun ClipboardPage(typing: TypingPreferences, revision: Int) {
    val context = LocalContext.current
    val history = remember(revision) { typing.clipboardHistory }
    val offer = remember(revision) { typing.offerCopied }
    val keys = remember(revision) { typing.clipboardKeys }
    var confirming by remember { mutableStateOf(false) }
    val clearCount = remember(revision, confirming) {
        if (confirming) ClipboardHistory.items(context).count { !it.pinned } else 0
    }
    Card {
        Toggle(stringResource(R.string.clipboard_history), stringResource(R.string.clipboard_history_detail),
            history, noteLines = Int.MAX_VALUE) {
            typing.clipboardHistory = it
            if (it) ClipboardHistory.begin(context) else ClipboardHistory.deleteAll(context)
        }
        if (history) {
            Rule(); Toggle(stringResource(R.string.offer_copied),
                stringResource(R.string.offer_copied_detail), offer,
                noteLines = Int.MAX_VALUE) { typing.offerCopied = it }
        }
        Rule(); Toggle(stringResource(R.string.clipboard_keys), stringResource(R.string.clipboard_keys_detail),
            keys, noteLines = Int.MAX_VALUE) { typing.clipboardKeys = it }
        Rule()
        if (confirming) {
            Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(end = 4.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Label(pluralStringResource(R.plurals.keyboard_clipboard_clear_confirm, clearCount, clearCount),
                    size = 14, lines = Int.MAX_VALUE, mod = Modifier.weight(1f))
                Action(stringResource(R.string.keyboard_clipboard_cancel)) { confirming = false }
                Action(stringResource(R.string.keyboard_clipboard_clear)) {
                    ClipboardHistory.clearUnpinned(context); confirming = false
                }
            }
        } else {
            Entry(stringResource(R.string.clipboard_clear_copied),
                stringResource(R.string.clipboard_clear_copied_detail),
                action = { confirming = true })
        }
    }
}

/** Keyboard › Advanced: four way down, and the test field's home. */
@Composable
internal fun AdvancedPage(typing: TypingPreferences, revision: Int, open: (Page) -> Unit) {
    val touchOn = remember(revision) {
        listOf(typing.adaptiveTouch, typing.fastTaps, typing.letterSpaces, typing.shiftedWords).count { it }
    }
    val holdDelay = remember(revision) { typing.holdDelay }
    val layout = remember(revision) { typing.pinnedLayout }
    val hardware = remember(revision) { typing.hardwareKeyboard }
    val testOnHome = remember(revision) { typing.testKeyboardOnHome }
    Card {
        Entry(stringResource(R.string.settings_touch_accuracy),
            value = stringResource(R.string.settings_count_on, touchOn) + " ›", action = { open(Page.TouchAccuracy) })
        Rule(); Entry(stringResource(R.string.settings_keys_hold),
            value = stringResource(when (holdDelay) {
                HoldDelay.VeryShort -> R.string.hold_delay_very_short
                HoldDelay.Short -> R.string.hold_delay_short
                HoldDelay.Default -> R.string.hold_delay_default
                HoldDelay.Long -> R.string.hold_delay_long
                HoldDelay.Custom -> R.string.hold_delay_custom
            }), action = { open(Page.KeysHold) })
        Rule(); Entry(stringResource(R.string.settings_layouts),
            value = layout?.label ?: stringResource(R.string.settings_automatic), action = { open(Page.Layouts) })
        Rule(); Entry(stringResource(R.string.hardware_keyboard),
            value = if (hardware) stringResource(R.string.settings_on) else stringResource(R.string.settings_off),
            action = { open(Page.HardwareKeyboard) })
        Rule(); Toggle(stringResource(R.string.test_keyboard_on_home),
            stringResource(R.string.test_keyboard_on_home_detail), testOnHome) { typing.testKeyboardOnHome = it }
    }
}

/** Keyboard › Advanced › Touch & accuracy. */
@Composable
internal fun TouchAccuracyPage(typing: TypingPreferences, revision: Int) {
    val context = LocalContext.current
    val adaptive = remember(revision) { typing.adaptiveTouch }
    val fastTaps = remember(revision) { typing.fastTaps }
    val letterSpaces = remember(revision) { typing.letterSpaces }
    val shifted = remember(revision) { typing.shiftedWords }
    val touchStatus = remember(revision, adaptive) {
        if (adaptive) AdaptiveTouchStore.get(context).let { it.taps to it.anyActive } else null
    }
    val touchStored = remember(revision) { AdaptiveTouchStore.stored(context) }
    var resettingTouch by remember { mutableStateOf(false) }
    var resettingFast by remember { mutableStateOf(false) }
    Card {
        Toggle(stringResource(R.string.adaptive_touch), stringResource(R.string.adaptive_touch_detail),
            adaptive, noteLines = Int.MAX_VALUE) { typing.adaptiveTouch = it }
        touchStatus?.let { (taps, active) ->
            Label(if (active) stringResource(R.string.adaptive_touch_active) else stringResource(
                R.string.adaptive_touch_learning, minOf(taps, AdaptiveTouchModel.ACTIVE_TAPS), AdaptiveTouchModel.ACTIVE_TAPS),
                muted = true, size = 13, mod = Modifier.padding(end = 16.dp, bottom = 12.dp))
        }
        if (adaptive || touchStored) {
            Rule()
            if (resettingTouch) {
                Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Label(stringResource(R.string.adaptive_touch_reset_confirm), size = 14, lines = Int.MAX_VALUE,
                        mod = Modifier.weight(1f))
                    Action(stringResource(R.string.learn_fixes_cancel)) { resettingTouch = false }
                    Action(stringResource(R.string.adaptive_touch_reset_action)) {
                        AdaptiveTouchStore.clear(context); resettingTouch = false
                    }
                }
            } else {
                Entry(stringResource(R.string.adaptive_touch_reset), action = { resettingTouch = true })
            }
        }
        Rule(); Toggle(stringResource(R.string.fast_taps), stringResource(R.string.fast_taps_detail),
            fastTaps, noteLines = Int.MAX_VALUE) { typing.fastTaps = it; if (!it) typing.forgetFastTapsGain() }
        if (fastTaps) {
            Rule()
            if (resettingFast) {
                Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Label(stringResource(R.string.fast_taps_reset_confirm), size = 14, lines = Int.MAX_VALUE,
                        mod = Modifier.weight(1f))
                    Action(stringResource(R.string.learn_fixes_cancel)) { resettingFast = false }
                    Action(stringResource(R.string.adaptive_touch_reset_action)) {
                        typing.forgetFastTapsGain(); resettingFast = false
                    }
                }
            } else {
                Entry(stringResource(R.string.fast_taps_reset), action = { resettingFast = true })
            }
        }
        Rule(); Toggle(stringResource(R.string.letter_spaces), stringResource(R.string.letter_spaces_detail),
            letterSpaces) { typing.letterSpaces = it }
        Rule(); Toggle(stringResource(R.string.shifted_words), stringResource(R.string.shifted_words_detail),
            shifted) { typing.shiftedWords = it }
    }
}

/** Keyboard › Advanced › Keys & hold. */
@Composable
internal fun KeysHoldPage(typing: TypingPreferences, revision: Int) {
    val holdDelay = remember(revision) { typing.holdDelay }
    var custom by remember(revision) { mutableIntStateOf(typing.holdDelayCustom) }
    val holdSpace = remember(revision) { typing.holdSpace }
    val numberRow = remember(revision) { typing.numberRow }
    val letterSymbols = remember(revision) { typing.letterSymbols }
    val localCurrency = remember(revision) { typing.localCurrency }
    Card {
        HoldDelay.entries.forEachIndexed { i, it ->
            if (i != 0) Rule()
            Entry(stringResource(it.label), stringResource(R.string.hold_delay_millis, it.keys(custom)),
                value = if (it == holdDelay) "✓" else "", action = { typing.holdDelay = it })
        }
        if (holdDelay == HoldDelay.Custom) {
            StepSlider(stringResource(R.string.hold_delay_custom),
                stringResource(R.string.hold_delay_millis, custom), custom,
                HoldDelay.CUSTOM_MIN, HoldDelay.CUSTOM_MAX, HoldDelay.CUSTOM_STEP,
                change = { custom = it }, done = { typing.holdDelayCustom = custom })
        }
    }
    Card {
        listOf(HoldSpace.Languages, HoldSpace.Cursor).forEachIndexed { i, it ->
            if (i != 0) Rule()
            Entry(stringResource(it.label), stringResource(it.detail),
                value = if (it == holdSpace) "✓" else "", action = { typing.holdSpace = it })
        }
    }
    Card {
        Toggle(stringResource(R.string.number_row), stringResource(R.string.number_row_detail), numberRow) { typing.numberRow = it }
        Rule(); Toggle(stringResource(R.string.letter_symbols), stringResource(R.string.letter_symbols_detail), letterSymbols) { typing.letterSymbols = it }
        Rule(); Toggle(stringResource(R.string.local_currency), stringResource(R.string.local_currency_detail), localCurrency) { typing.localCurrency = it }
    }
}

/** Keyboard › Advanced › Layouts. */
@Composable
internal fun LayoutsPage(typing: TypingPreferences, revision: Int, open: (Page) -> Unit) {
    val layout = remember(revision) { typing.pinnedLayout }
    val recent = remember(revision) { typing.recentLanguagesFirst }
    val variantsOn = remember(revision) {
        listOf(typing.swiftKeyLayout, typing.compactGerman, typing.hungarianQwerty,
            typing.arabicLayout, typing.koreanLayout).count { it }
    }
    Card {
        Entry(stringResource(R.string.settings_keyboard_layout),
            if (layout == null) stringResource(R.string.settings_layout_automatic_detail) else null,
            layout?.label ?: stringResource(R.string.settings_automatic), { open(Page.Layout) })
        Rule(); Toggle(stringResource(R.string.recent_languages_first),
            stringResource(R.string.recent_languages_first_detail), recent) { typing.recentLanguagesFirst = it }
        Rule(); Entry(stringResource(R.string.settings_layout_variants),
            value = stringResource(R.string.settings_count_on, variantsOn), action = { open(Page.LayoutVariants) })
    }
}

/** Keyboard › Advanced › Layouts › Layout variants. */
@Composable
internal fun LayoutVariantsPage(typing: TypingPreferences, revision: Int) {
    val swiftKey = remember(revision) { typing.swiftKeyLayout }
    val german = remember(revision) { typing.compactGerman }
    val hungarian = remember(revision) { typing.hungarianQwerty }
    val arabic = remember(revision) { typing.arabicLayout }
    val korean = remember(revision) { typing.koreanLayout }
    Card {
        Toggle(stringResource(R.string.swiftkey_layout), stringResource(R.string.swiftkey_layout_detail), swiftKey) { typing.swiftKeyLayout = it }
        Rule(); Toggle(stringResource(R.string.compact_german), stringResource(R.string.compact_german_detail), german) { typing.compactGerman = it }
        Rule(); Toggle(stringResource(R.string.hungarian_qwerty), stringResource(R.string.hungarian_qwerty_detail), hungarian, noteLines = Int.MAX_VALUE) { typing.hungarianQwerty = it }
        Rule(); Toggle(stringResource(R.string.arabic_layout), stringResource(R.string.arabic_layout_detail), arabic, noteLines = Int.MAX_VALUE) { typing.arabicLayout = it }
        Rule(); Toggle(stringResource(R.string.korean_layout), stringResource(R.string.korean_layout_detail), korean, noteLines = Int.MAX_VALUE) { typing.koreanLayout = it }
    }
}

/** Keyboard › Advanced › Hardware keyboard. */
@Composable
internal fun HardwareKeyboardPage(typing: TypingPreferences, revision: Int) {
    val on = remember(revision) { typing.hardwareKeyboard }
    Card {
        Toggle(stringResource(R.string.hardware_keyboard), stringResource(R.string.hardware_keyboard_detail),
            on, noteLines = Int.MAX_VALUE) { typing.hardwareKeyboard = it }
    }
}
