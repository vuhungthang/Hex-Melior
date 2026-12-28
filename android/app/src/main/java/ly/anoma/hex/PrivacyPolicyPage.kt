package ly.anoma.hex

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/** One privacy section on "Your data": a heading, one short always-visible summary (and the
 * provider-control note beside the online sections), and details shown on tap. */
internal data class PolicySection(
    val id: String,
    val title: Int,
    val summary: Int,
    val details: Int,
    val online: Boolean = false,
)

/** The sections in reading order. Every existing privacy fact lives in the details; the short
 * summaries are the visible text. Pure, for the tests. */
internal fun policySections(): List<PolicySection> = listOf(
    PolicySection("phone", R.string.how_stays_on_phone_title, R.string.how_stays_on_phone_summary,
        R.string.how_stays_on_phone_body),
    PolicySection("online", R.string.how_online_dictation_title, R.string.how_online_dictation_summary,
        R.string.how_online_dictation_body, online = true),
    PolicySection("instructions", R.string.how_instructions_title, R.string.how_instructions_summary,
        R.string.how_instructions_body, online = true),
    PolicySection("offline", R.string.how_stays_offline_title, R.string.how_stays_offline_summary,
        R.string.how_stays_offline_body),
    PolicySection("keys", R.string.how_keys_connections_title, R.string.how_keys_connections_summary,
        R.string.how_keys_connections_body),
    PolicySection("tests", R.string.how_tests_downloads_title, R.string.how_tests_downloads_summary,
        R.string.how_tests_downloads_body),
    PolicySection("words", R.string.how_saved_shared_title, R.string.how_saved_shared_summary,
        R.string.how_saved_shared_body),
)

/** The open sections in their reading order, as one saved string of ids. Pure, for the tests and
 * for saved instance state across rotation and activity recreation. */
internal fun policyOpenSave(open: Set<String>): String =
    policySections().map { it.id }.filter { it in open }.joinToString(",")

/** The saved string back to open section ids; unknown or retired ids are ignored. Pure. */
internal fun policyOpenFrom(saved: String): Set<String> {
    val known = policySections().map { it.id }.toSet()
    return saved.split(',').map { it.trim() }.filter { it in known }.toSet()
}

@Composable
internal fun PrivacyPolicyPage() {
    var open by rememberSaveable { mutableStateOf("") }
    val openIds = remember(open) { policyOpenFrom(open) }
    Column(Modifier.padding(top = 14.dp), verticalArrangement = Arrangement.spacedBy(UiSpacing.groupGap)) {
        for (section in policySections()) {
            key(section.id) {
                PolicySectionRow(section, expanded = section.id in openIds) {
                    val next = if (section.id in openIds) openIds - section.id else openIds + section.id
                    open = policyOpenSave(next)
                }
            }
        }
    }
}

@Composable
private fun PolicySectionRow(section: PolicySection, expanded: Boolean, onToggle: () -> Unit) {
    val state = stringResource(if (expanded) R.string.privacy_expanded else R.string.privacy_collapsed)
    val paragraphs = stringResource(section.details).replace("\\n", "\n").split("\n")
        .map { it.trim() }.filter { it.isNotEmpty() }
    Column {
        Row(
            Modifier.fillMaxWidth()
                .heightIn(min = 48.dp)
                .clickable(role = Role.Button, onClick = onToggle)
                .semantics { stateDescription = state }
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Column(
                Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(UiSpacing.titleToDescription),
            ) {
                Label(stringResource(section.title), weight = FontWeight.SemiBold, size = 16)
                Label(stringResource(section.summary), muted = true, size = 14, lines = Int.MAX_VALUE)
                if (section.online) {
                    Label(stringResource(R.string.how_provider_note), muted = true, size = 14, lines = Int.MAX_VALUE)
                }
            }
            Label(if (expanded) "\u2212" else "+", muted = true, size = 22,
                mod = Modifier.padding(start = UiSpacing.titleToDescription))
        }
        if (expanded) {
            Column(
                Modifier.fillMaxWidth().padding(top = UiSpacing.paragraphGap),
                verticalArrangement = Arrangement.spacedBy(UiSpacing.paragraphGap),
            ) {
                for (paragraph in paragraphs) {
                    Label(paragraph, muted = true, size = 14, lines = Int.MAX_VALUE)
                }
            }
        }
    }
}
