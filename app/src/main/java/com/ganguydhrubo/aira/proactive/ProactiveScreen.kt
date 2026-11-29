package com.ganguydhrubo.aira.proactive

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.ganguydhrubo.aira.AiraApp
import com.ganguydhrubo.aira.R
import com.ganguydhrubo.aira.cap.phone.PhoneServices
import com.ganguydhrubo.aira.cap.phone.a11y.launchableApps
import com.ganguydhrubo.aira.core.proactive.GrantResult
import com.ganguydhrubo.aira.core.proactive.LearnLevel
import com.ganguydhrubo.aira.core.proactive.NoticeFilter
import com.ganguydhrubo.aira.core.proactive.SourceTier
import com.ganguydhrubo.aira.core.proactive.NoticeRecord
import com.ganguydhrubo.aira.core.proactive.TriageDecision
import com.ganguydhrubo.aira.core.proactive.TriageGate
import com.ganguydhrubo.aira.core.proactive.TriageMark
import com.ganguydhrubo.aira.core.proactive.TriageNote
import com.ganguydhrubo.aira.core.proactive.TriageTarget
import com.ganguydhrubo.aira.core.proactive.TriageVerdict
import com.ganguydhrubo.aira.core.model.usage.ProactiveBudget
import com.ganguydhrubo.aira.core.device.shell.BuiltinShellStatus
import com.ganguydhrubo.aira.settings.ui.TokenBudgetDialog
import com.ganguydhrubo.aira.settings.ui.tokenBudgetNumber
import com.ganguydhrubo.aira.ui.components.EmptyNote
import com.ganguydhrubo.aira.ui.components.FooterNote
import com.ganguydhrubo.aira.ui.components.DetailNote
import com.ganguydhrubo.aira.ui.components.GroupCard
import com.ganguydhrubo.aira.ui.components.GroupLabel
import com.ganguydhrubo.aira.ui.components.ListRow
import com.ganguydhrubo.aira.ui.components.AiraDialog
import com.ganguydhrubo.aira.ui.components.AiraSwitch
import com.ganguydhrubo.aira.ui.components.PageScaffold
import com.ganguydhrubo.aira.ui.components.RowValue
import com.ganguydhrubo.aira.ui.components.RowChevron
import com.ganguydhrubo.aira.ui.components.RadioRow
import com.ganguydhrubo.aira.core.proactive.ObservedContact
import com.ganguydhrubo.aira.core.proactive.NoticeInbox
import com.ganguydhrubo.aira.ui.components.SearchField
import com.ganguydhrubo.aira.ui.theme.AiraTheme
import com.ganguydhrubo.aira.ui.theme.AiraType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Settings > Proactive. Holds only what needs a user decision:
 * status card (master switch, one line of current status, a button when something needs handling) -> entry to "What Aira knows"
 * -> settings (aggressiveness, sensitive inference, daily message digest, daily limit) -> which apps to read (each app: do not read / low / medium / high; the list may be long, so it sits after the settings)
 * -> diagnostics (folded by default: listener state, counts, retry of failures, recent notifications) -> footer notes
 * (what is sent, what is stored, how long it is kept). The digested content and its deletion are on the next page ([ProactiveLearnScreen]).
 * Notification content and the triage reasons written by the model both come from elsewhere and are all shown as plain text: no links recognised, no formatting rendered.
 */
@Composable
fun ProactiveScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext as AiraApp
    val runtime = app.proactive
    val enabled by runtime.enabled.collectAsState()
    val connected by runtime.isConnected.collectAsState()
    val allowed by runtime.allowed.state.collectAsState()
    val inbox by runtime.inbox.state.collectAsState()
    val consent by runtime.consent.collectAsState()
    val triage by runtime.triageState.collectAsState()
    val learnState by runtime.learnState.collectAsState()
    val level by runtime.learnLevel.collectAsState()
    val sensitiveOn by runtime.learnSensitive.collectAsState()
    val digestOn by runtime.learnDigest.collectAsState()
    val optOut by runtime.learnOptOut.collectAsState()
    val high by runtime.learnHigh.collectAsState()
    val topics by runtime.learnTopics.collectAsState()
    val contactsView by runtime.learnContactsView.collectAsState()
    val limit by runtime.triageLimit.collectAsState()
    val accessKnown by runtime.accessKnown.collectAsState(runtime.accessKnownNow())
    // The provider and model that triage and digest will actually use: fetched only when the feature is on (the model config is not touched while off; fetched separately at the moment of turning on); re-read when coming back to this page
    var target by remember { mutableStateOf<TriageTarget?>(null) }
    var targetRead by remember { mutableStateOf(0) }
    LaunchedEffect(enabled, consent, targetRead) { target = if (enabled) runtime.triageTarget() else null }
    // The provider and model shown to the user in the confirmation dialog; [confirmEnables] true means turning on from off (it turns on only after consent), otherwise it is (re)confirming while on
    var confirmModel by remember { mutableStateOf<TriageTarget?>(null) }
    var confirmEnables by remember { mutableStateOf(false) }
    // Turning on the master switch: if a model is configured, show the confirmation dialog first (turns on only after consent); if none is configured, turn it on and collect without sending anything. Turning off happens directly
    val toggle: (Boolean) -> Unit = { on ->
        if (!on) runtime.setEnabled(false)
        else {
            val t = runtime.triageTarget()
            if (t == null) runtime.setEnabled(true) else { confirmEnables = true; confirmModel = t }
        }
    }
    var editingBudget by remember { mutableStateOf(false) }
    var customBudget by remember { mutableStateOf("") }
    var authorized by remember { mutableStateOf(runtime.authorized()) }
    var apps by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    var search by remember { mutableStateOf("") }
    var addingApps by rememberSaveable { mutableStateOf(false) }
    var pickApp by remember { mutableStateOf<String?>(null) }
    // A change of "read or not, which tier" was not saved (storage full and the like): prompt to choose again. It keeps prompting as long as the list has a "do not read" not yet written
    // (one left from the last run counts too), not only looking at the latest one -- a tier change on another app in between succeeds, and must not clear the prompt
    var unsaved by remember { mutableStateOf(runtime.allowed.dirty) }
    var pickLevel by remember { mutableStateOf(false) }
    var confirmDigestOn by remember { mutableStateOf(false) }
    var confirmSensitiveOn by remember { mutableStateOf(false) }
    var confirmSensitiveOff by remember { mutableStateOf(false) }
    var diagOpen by rememberSaveable { mutableStateOf(false) }
    // "Authorize via Aira assistant": needs the assistant or a paired connection (the same condition the restore switch looks at); the button cannot be tapped again while it runs
    val phone = remember { PhoneServices.of(context) }
    val shellStatus by phone.shellControl.status.collectAsState()
    val helperShell by phone.hub.shell.collectAsState()
    val helperUsable = helperShell != null || shellStatus != BuiltinShellStatus.NotPaired
    var confirmGrant by remember { mutableStateOf(false) }
    var granting by remember { mutableStateOf(false) }
    var grantMessage by remember { mutableStateOf<Int?>(null) }
    val uiScope = rememberCoroutineScope()
    // The command may still take effect after a timeout: re-read the authorization when the listener connects too
    LaunchedEffect(connected) { authorized = runtime.authorized() }
    // Re-read the authorization when coming back from system settings; the counts of topics and contacts need the pool to be read (which also tidies it)
    LifecycleResumeEffect(Unit) {
        authorized = runtime.authorized()
        targetRead++
        runtime.onLearn { open() }
        onPauseOrDispose {}
    }
    LaunchedEffect(Unit) {
        // Aira's own installs (release, .dev and so on) are not offered for selection
        apps = withContext(Dispatchers.IO) {
            runCatching { launchableApps(app.packageManager, app.packageName) }.getOrDefault(emptyList())
                .filterNot { NoticeFilter.isSelf(it.first) }
        }
    }
    val labels = apps.toMap()
    fun label(pkg: String) = labels[pkg] ?: pkg
    fun tierOf(pkg: String): SourceTier = when (pkg) { in optOut -> SourceTier.Low; in high -> SourceTier.High; else -> SourceTier.Mid }
    // The model config and usage ledger are touched only while the proactive feature is on
    var usageTick by remember { mutableStateOf(0) }
    if (enabled) {
        val version by remember { runtime.usageVersion() }.collectAsState()
        LaunchedEffect(version) { usageTick++ }
    }
    val (tokens, calls) = remember(enabled, usageTick, triage, learnState) { if (enabled) runtime.triageUsage() else 0L to 0L }
    val budgetOut = enabled && ProactiveBudget.exhausted(tokens, calls, limit) != null
    val timeFormat = remember { android.text.format.DateFormat.getTimeFormat(context) }
    val dateFormat = remember { android.text.format.DateFormat.getMediumDateFormat(context) }
    // "What Aira knows" is a page below this one; placed after all the remember calls so this page's state is still there on coming back
    var knownOpen by rememberSaveable { mutableStateOf(false) }
    if (knownOpen) return ProactiveLearnScreen(onBack = { knownOpen = false })
    val gate = TriageGate.of(true, consent, target)

    PageScaffold(stringResource(R.string.proactive_title), onBack) {
        // ---- Status card: the switch, and one line of current status; a button when the user has to act ----
        GroupCard {
            ListRow(null, stringResource(R.string.proactive_switch), first = true, onClick = { toggle(!enabled) }) {
                AiraSwitch(enabled, toggle, Modifier.testTag("proactive-switch"))
            }
            if (enabled) when {
                // "App access" cannot be read: everything is paused, and no other status counts then
                !accessKnown -> ListRow(null, stringResource(R.string.proactive_status_access))
                !authorized -> {
                    ListRow(null, stringResource(R.string.proactive_listener, stringResource(R.string.proactive_state_unauthorized))) {
                        TextButton({
                            runCatching {
                                context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                            }
                        }) { Text(stringResource(R.string.proactive_open_access)) }
                    }
                    // Second route: do not go to the system page; the phone assistant opens it as the shell identity; confirm first, show a spinner while it runs and do not allow another tap
                    ListRow(
                        null, stringResource(R.string.proactive_helper_grant),
                        (grantMessage ?: R.string.proactive_helper_unavailable.takeIf { !helperUsable })?.let { stringResource(it) },
                        onClick = if (helperUsable && !granting) ({ confirmGrant = true }) else null,
                    ) {
                        if (granting) CircularProgressIndicator(Modifier.size(20.dp).testTag("proactive-helper-grant-busy"), strokeWidth = 2.dp)
                    }
                }
                gate == TriageGate.NoModel -> ListRow(null, stringResource(R.string.proactive_triage_no_model))
                gate == TriageGate.NeedsConsent -> {
                    // Not consented yet (turned on when no model was configured), or consented but the provider or model changed
                    val ask = { target?.let { confirmEnables = false; confirmModel = it } }
                    ListRow(
                        null, stringResource(if (consent == null) R.string.proactive_status_consent else R.string.proactive_triage_reconfirm),
                        onClick = { ask() },
                    ) {
                        TextButton({ ask() }, Modifier.testTag("proactive-reconfirm")) { Text(stringResource(R.string.proactive_triage_reconfirm_action)) }
                    }
                }
                budgetOut -> ListRow(null, stringResource(R.string.proactive_learn_state_budget))
                // Cannot reach the model used for triage and is paused: do not write "working"
                triage.status == TriageStatus.Unreachable -> ListRow(null, stringResource(R.string.proactive_triage_state_unreachable))
                !connected -> ListRow(null, stringResource(R.string.proactive_listener, stringResource(R.string.proactive_state_unbound)))
                else -> ListRow(null, stringResource(R.string.proactive_status_working, inbox.received))
            }
        }
        // Entry for "worth a reminder" (reached from here when the capsule cannot show it) and two feedback counts
        if (enabled) NoticeHintEntry(runtime.hints.collectAsState().value)

        // ---- Digested content is on the next page ----
        GroupCard {
            ListRow(
                null, stringResource(R.string.proactive_learn_title),
                stringResource(R.string.proactive_known_sub, topics.size, contactsView.contacts.size),
                first = true, onClick = { knownOpen = true },
            ) { RowChevron() }
        }

        // ---- Settings ----
        GroupLabel(stringResource(R.string.settings_title))
        GroupCard {
            // Aggressiveness: adjusts a group of thresholds at once (how many days make a topic count, how many reminders a day, whether digested things are brought into tasks)
            ListRow(null, stringResource(R.string.proactive_learn_level), note = stringResource(levelDesc(level)), first = true, onClick = { pickLevel = true }) {
                RowValue(stringResource(levelName(level)))
            }
            // Sensitive inference: default off; turning on is confirmed first, and turning off asks whether to delete the stored sensitive topics
            val toggleSensitive: (Boolean) -> Unit = { on -> if (on) confirmSensitiveOn = true else confirmSensitiveOff = true }
            ListRow(
                null, stringResource(R.string.proactive_learn_sensitive), note = stringResource(R.string.proactive_learn_sensitive_sub),
                onClick = { toggleSensitive(!sensitiveOn) },
            ) {
                AiraSwitch(sensitiveOn, toggleSensitive, Modifier.testTag("proactive-learn-sensitive"))
            }
            // Daily message digest: stores raw notification text on this device, so it has its own explanation and confirmation before turning on; turning off deletes the stored raw text
            val toggleDigest: (Boolean) -> Unit = { on -> if (on) confirmDigestOn = true else runtime.setLearnDigest(false) }
            ListRow(
                null, stringResource(R.string.proactive_learn_digest_switch),
                if (digestOn) stringResource(R.string.proactive_learn_digest_on, learnState.journal) else stringResource(R.string.proactive_learn_digest_sub),
                onClick = { toggleDigest(!digestOn) },
            ) {
                AiraSwitch(digestOn, toggleDigest, Modifier.testTag("proactive-learn-digest"))
            }
            ListRow(
                null,
                stringResource(
                    R.string.proactive_triage_budget, tokenBudgetNumber(tokens), tokenBudgetNumber(limit),
                    calls.toInt(), ProactiveBudget.callLimit(limit).toInt(),
                ),
                onClick = {
                    customBudget = ""
                    editingBudget = true
                },
            )
        }
        // When it is not the most conservative tier, keep the line "what bringing into tasks means, and who it is sent to" permanently here (it is in the dialog too)
        if (level != LearnLevel.Conservative) DetailNote(
            stringResource(R.string.proactive_learn_level_summary),
            stringResource(R.string.proactive_learn_level_note),
            Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
        )

        // ---- Which apps to read: the chosen ones are listed here, each Low / Medium / High; "Choose more" expands all apps ----
        GroupLabel(stringResource(R.string.proactive_apps, allowed.size))
        // When the list cannot be read, show it as empty and say so clearly, so the user does not think they never chose any
        if (!runtime.allowed.readable) FooterNote(stringResource(R.string.proactive_apps_unreadable))
        if (unsaved) FooterNote(stringResource(R.string.proactive_apps_unsaved))
        GroupCard {
            val chosen = allowed.filterNot(NoticeFilter::isSelf).sortedBy { label(it).lowercase() }
            chosen.forEachIndexed { i, pkg ->
                ListRow(null, label(pkg), pkg.takeIf { it != label(pkg) }, first = i == 0, onClick = { pickApp = pkg }) {
                    RowValue(stringResource(tierName(tierOf(pkg))))
                }
            }
            ListRow(null, stringResource(R.string.proactive_apps_more), first = chosen.isEmpty(), onClick = { addingApps = !addingApps }) { RowChevron() }
        }
        if (addingApps) {
            SearchField(search, { search = it }, stringResource(R.string.appaccess_search), Modifier.testTag("proactive-search"))
            GroupCard(Modifier.padding(top = 8.dp)) {
                apps.filter { (pkg, name) -> pkg !in allowed && (pkg.contains(search, true) || name.contains(search, true)) }
                    .forEachIndexed { i, (pkg, name) -> ListRow(null, name, pkg, first = i == 0, onClick = { pickApp = pkg }) }
            }
        }
        FooterNote(stringResource(R.string.proactive_apps_sub))

        // ---- Diagnostics: for troubleshooting, folded by default ----
        GroupCard {
            ListRow(null, stringResource(R.string.proactive_diag), first = true, onClick = { diagOpen = !diagOpen }) { RowChevron() }
        }
        if (diagOpen) Diagnostics(
            runtime, enabled, connected, authorized, gate, inbox, triage, learnState, budgetOut, allowed, contactsView.contacts,
            ::label, timeFormat, dateFormat,
        )

        // ---- Footer: what is sent, what is stored, how long it is kept; what happens when the switch is turned off ----
        FooterNote(stringResource(R.string.proactive_footer_send))
        FooterNote(stringResource(R.string.proactive_footer_store))
        FooterNote(stringResource(if (digestOn) R.string.proactive_footer_digest else R.string.proactive_footer_no_text))
        FooterNote(stringResource(R.string.proactive_off_note))
    }

    confirmModel?.let { t ->
        AiraDialog(
            onDismissRequest = { confirmModel = null },
            title = { Text(stringResource(R.string.proactive_triage_consent_title)) },
            text = { Text(consentText(t, digestOn, level)) },
            confirmButton = {
                // What is recorded is the provider and model shown to the user in the dialog
                TextButton({
                    if (confirmEnables) runtime.setEnabled(true, t) else runtime.confirmModel(t)
                    confirmModel = null
                }, Modifier.testTag("proactive-consent")) { Text(stringResource(R.string.proactive_triage_reconfirm_action)) }
            },
            dismissButton = { TextButton({ confirmModel = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    if (editingBudget) TokenBudgetDialog(
        title = stringResource(R.string.proactive_triage_budget_title),
        description = stringResource(
            R.string.proactive_triage_budget_sub,
            ProactiveBudget.callLimit(limit).toInt(), ProactiveBudget.TRIAGE_SHARE_PERCENT.toInt(),
        ),
        current = limit,
        custom = customBudget,
        onCustom = { customBudget = it.filter(Char::isDigit).take(9) },
        onPick = { picked ->
            picked?.let(runtime::setTriageBudget)
            editingBudget = false
        },
        onDismiss = { editingBudget = false },
        presets = BUDGET_PRESETS,
        unlimited = false,
    )
    if (confirmGrant) {
        AiraDialog(
            onDismissRequest = { confirmGrant = false },
            title = { Text(stringResource(R.string.proactive_helper_grant)) },
            text = { Text(stringResource(R.string.proactive_helper_grant_body)) },
            confirmButton = {
                TextButton({
                    confirmGrant = false
                    granting = true
                    grantMessage = null
                    uiScope.launch {
                        val r = runtime.grantViaHelper()
                        authorized = runtime.authorized()
                        grantMessage = when (r) {
                            GrantResult.Granted -> null
                            GrantResult.HelperUnavailable -> R.string.proactive_helper_unavailable
                            is GrantResult.Refused, GrantResult.TimedOut -> R.string.proactive_helper_failed
                        }
                        granting = false
                    }
                }) { Text(stringResource(R.string.proactive_helper_grant_confirm)) }
            },
            dismissButton = { TextButton({ confirmGrant = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    // Whether to read one app and at which tier. Tapping an item sets it and closes, so there is only a "Cancel" button (placed on confirmButton:
    // AiraDialog always draws that slot). "Do not read" and "Low" delete its stored raw text and sentences, as the note under each item says
    pickApp?.let { pkg ->
        val current = if (pkg in allowed) tierOf(pkg) else null
        AiraDialog(
            onDismissRequest = { pickApp = null },
            title = { Text(stringResource(R.string.proactive_learn_tier_title, label(pkg))) },
            text = {
                Column {
                    RadioRow(
                        stringResource(R.string.proactive_app_off), selected = current == null,
                        onClick = { unsaved = !runtime.setAppReading(pkg, null) || runtime.allowed.dirty; pickApp = null },
                        note = stringResource(R.string.proactive_app_off_sub), first = true,
                    )
                    SourceTier.entries.forEach { t ->
                        RadioRow(
                            stringResource(tierName(t)), selected = t == current,
                            onClick = { unsaved = !runtime.setAppReading(pkg, t) || runtime.allowed.dirty; pickApp = null },
                            note = stringResource(tierDesc(t)),
                        )
                    }
                }
            },
            confirmButton = { TextButton({ pickApp = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    if (pickLevel) {
        AiraDialog(
            onDismissRequest = { pickLevel = false },
            title = { Text(stringResource(R.string.proactive_learn_level)) },
            text = {
                Column {
                    LearnLevel.entries.forEach { l ->
                        RadioRow(
                            stringResource(levelName(l)), selected = l == level,
                            onClick = { runtime.setLearnLevel(l); pickLevel = false },
                            note = stringResource(levelDesc(l)), first = l == LearnLevel.entries.first(),
                        )
                    }
                    Text(stringResource(R.string.proactive_learn_level_note), Modifier.padding(top = 10.dp))
                }
            },
            confirmButton = { TextButton({ pickLevel = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    if (confirmDigestOn) {
        AiraDialog(
            onDismissRequest = { confirmDigestOn = false },
            title = { Text(stringResource(R.string.proactive_learn_digest_switch)) },
            text = { Text(stringResource(R.string.proactive_learn_digest_body)) },
            confirmButton = {
                TextButton({
                    runtime.setLearnDigest(true)
                    confirmDigestOn = false
                }, Modifier.testTag("proactive-learn-digest-confirm")) { Text(stringResource(R.string.proactive_learn_sensitive_on_confirm)) }
            },
            dismissButton = { TextButton({ confirmDigestOn = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    if (confirmSensitiveOn) {
        AiraDialog(
            onDismissRequest = { confirmSensitiveOn = false },
            title = { Text(stringResource(R.string.proactive_learn_sensitive)) },
            text = { Text(stringResource(R.string.proactive_learn_sensitive_on_body)) },
            confirmButton = {
                TextButton({
                    runtime.setLearnSensitive(true)
                    confirmSensitiveOn = false
                }, Modifier.testTag("proactive-learn-sensitive-confirm")) { Text(stringResource(R.string.proactive_learn_sensitive_on_confirm)) }
            },
            dismissButton = { TextButton({ confirmSensitiveOn = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    if (confirmSensitiveOff) {
        // The default (primary button) is delete; the other is keep but add no more. Tapping outside does not turn the switch off
        AiraDialog(
            onDismissRequest = { confirmSensitiveOff = false },
            title = { Text(stringResource(R.string.proactive_learn_sensitive_off_title)) },
            text = { Text(stringResource(R.string.proactive_learn_sensitive_off_body)) },
            confirmButton = {
                TextButton({
                    runtime.setLearnSensitive(false, deleteExisting = true)
                    confirmSensitiveOff = false
                }, Modifier.testTag("proactive-learn-sensitive-delete")) { Text(stringResource(R.string.proactive_learn_delete)) }
            },
            dismissButton = {
                TextButton({
                    runtime.setLearnSensitive(false, deleteExisting = false)
                    confirmSensitiveOff = false
                }) { Text(stringResource(R.string.proactive_learn_sensitive_keep)) }
            },
        )
    }
}

/**
 * The wording in the confirmation dialog: who it is sent to, what is digested, where it is stored; then added according to the current settings -- raw text is also stored when "Daily message digest" is on,
 * and when aggressiveness is not the most conservative tier, digested things are also sent to the model that runs tasks. These settings remain even when the master switch is off, so every confirmation says what is true at that moment.
 */
@Composable
internal fun consentText(target: TriageTarget, digestOn: Boolean, level: LearnLevel): String = listOfNotNull(
    stringResource(R.string.proactive_consent_body, target.providerName, target.model),
    stringResource(R.string.proactive_footer_digest).takeIf { digestOn },
    stringResource(R.string.proactive_learn_level_note).takeIf { level != LearnLevel.Conservative },
).joinToString("\n\n")

internal fun levelName(l: LearnLevel): Int = when (l) {
    LearnLevel.Conservative -> R.string.proactive_learn_level_conservative
    LearnLevel.Balanced -> R.string.proactive_learn_level_balanced
    LearnLevel.Aggressive -> R.string.proactive_learn_level_aggressive
}

private fun levelDesc(l: LearnLevel): Int = when (l) {
    LearnLevel.Conservative -> R.string.proactive_learn_level_conservative_sub
    LearnLevel.Balanced -> R.string.proactive_learn_level_balanced_sub
    LearnLevel.Aggressive -> R.string.proactive_learn_level_aggressive_sub
}

private fun tierName(t: SourceTier): Int = when (t) {
    SourceTier.Low -> R.string.proactive_learn_tier_low
    SourceTier.Mid -> R.string.proactive_learn_tier_mid
    SourceTier.High -> R.string.proactive_learn_tier_high
}

private fun tierDesc(t: SourceTier): Int = when (t) {
    SourceTier.Low -> R.string.proactive_learn_tier_low_sub
    SourceTier.Mid -> R.string.proactive_learn_tier_mid_sub
    SourceTier.High -> R.string.proactive_learn_tier_high_sub
}

/** At most how many earlier segments of text to show under each notification in the inbox preview. */
private const val HISTORY_SHOWN = 5

/** A few presets for the proactive daily budget; the range follows TokenBudgetLimits. */
private val BUDGET_PRESETS = listOf(100_000L, 200_000L, 500_000L, 1_000_000L, 2_000_000L)

/**
 * Diagnostics (folded by default): listener state, today's counts, the state of triage and digest, retry of failures, each app's digest counts, the notifications received recently and the triage results.
 * For troubleshooting, not needed normally. The counts show no notification text; "Recent notifications" shows the ones still in memory.
 */
@Composable
private fun Diagnostics(
    runtime: ProactiveRuntime,
    enabled: Boolean,
    connected: Boolean,
    authorized: Boolean,
    gate: TriageGate,
    inbox: NoticeInbox.Snapshot,
    triage: TriageState,
    learn: LearnState,
    budgetOut: Boolean,
    allowed: Set<String>,
    contacts: List<ObservedContact>,
    label: (String) -> String,
    timeFormat: java.text.DateFormat,
    dateFormat: java.text.DateFormat,
) {
    GroupCard {
        val state = when {
            connected -> R.string.proactive_state_connected
            !authorized -> R.string.proactive_state_unauthorized
            else -> R.string.proactive_state_unbound
        }
        ListRow(null, stringResource(R.string.proactive_listener, stringResource(state)), first = true)
        ListRow(null, stringResource(R.string.proactive_counts, inbox.received, inbox.kept))
        if (enabled && gate == TriageGate.Ready) {
            val c = triage.counts
            val counts = stringResource(R.string.proactive_triage_counts, c.pending + c.sending, c.judged, c.failed, c.cooling)
            val line = when {
                triage.status == TriageStatus.TokensUsedUp -> stringResource(R.string.proactive_triage_state_tokens)
                triage.status == TriageStatus.CallsUsedUp -> stringResource(R.string.proactive_triage_state_calls)
                triage.status == TriageStatus.Busy -> stringResource(R.string.proactive_triage_state_busy)
                triage.status == TriageStatus.Unreachable -> stringResource(R.string.proactive_triage_state_unreachable)
                triage.status == TriageStatus.Sending -> counts + " · " + stringResource(R.string.proactive_triage_sending)
                else -> counts
            }
            ListRow(null, line, counts.takeIf { it != line && triage.status != TriageStatus.Sending })
            // Also give this entry when paused because it cannot connect: that batch was not recorded as failed (the failure count is 0), and without it the user could only wait
            if (c.failed > 0 || triage.status == TriageStatus.Unreachable) {
                ListRow(null, stringResource(R.string.proactive_triage_retry), onClick = { runtime.retryTriage() })
            }
            val learnCounts = stringResource(R.string.proactive_learn_state, learn.pending, learn.buffered)
            val learnLine = when {
                budgetOut || learn.status == LearnStatus.BudgetUsedUp -> stringResource(R.string.proactive_learn_state_budget)
                learn.status == LearnStatus.Busy -> stringResource(R.string.proactive_triage_state_busy)
                learn.status == LearnStatus.StoreUnavailable -> stringResource(R.string.proactive_learn_state_store)
                learn.status == LearnStatus.Sending -> learnCounts + " · " + stringResource(R.string.proactive_learn_state_sending)
                else -> learnCounts
            }
            val last = learn.lastDistilledAtMs?.let {
                stringResource(R.string.proactive_learn_last, dateFormat.format(java.util.Date(it)) + " " + timeFormat.format(java.util.Date(it)))
            } ?: stringResource(R.string.proactive_learn_never)
            ListRow(null, learnLine, if (learnLine == learnCounts) last else "$learnCounts · $last")
        }
    }

    // How much each app has digested (names not shown): far more contacts than names means the notification key is not one per conversation
    val counted = allowed.filterNot(NoticeFilter::isSelf).sortedBy { label(it).lowercase() }
    if (counted.isNotEmpty()) {
        GroupLabel(stringResource(R.string.proactive_learn_apps))
        GroupCard {
            counted.forEachIndexed { i, pkg ->
                val f = learn.feed[pkg] ?: LearnFeed()
                val mine = contacts.filter { it.packageName == pkg }
                val reasons = f.contactDropped.entries.sortedBy { it.key.ordinal }.joinToString(", ") { "${it.key.name} ${it.value}" }
                ListRow(
                    null, label(pkg),
                    stringResource(R.string.proactive_learn_feed, f.captured, f.distilled, f.batches, f.failed, f.accepted, f.droppedTotal),
                    first = i == 0,
                    detail = stringResource(
                        R.string.proactive_learn_contacts_feed, mine.size, mine.map { it.name }.distinct().size, f.contactsAccepted, f.contactDroppedTotal,
                    ) + if (reasons.isEmpty()) "" else " ($reasons)",
                )
            }
        }
    }

    GroupLabel(stringResource(R.string.proactive_inbox))
    GroupCard {
        val latest = inbox.records.asReversed().take(20)
        if (latest.isEmpty()) EmptyNote(stringResource(R.string.proactive_inbox_empty))
        latest.forEach { r ->
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
                Text(
                    "${label(r.packageName)} · ${timeFormat.format(java.util.Date(r.postedAtMs))}",
                    style = AiraType.Hint, color = AiraTheme.colors.ink3,
                )
                if (r.title.isNotBlank()) Text(r.title, style = AiraType.Body, maxLines = 2, overflow = TextOverflow.Ellipsis)
                // If it was shown before the same notification was resent (the last segment is the body below, not repeated); only the latest HISTORY_SHOWN segments are shown, with a count for earlier ones
                val earlier = inbox.history[r.key].orEmpty().dropLast(1)
                if (earlier.size > HISTORY_SHOWN) {
                    Text(stringResource(R.string.proactive_history_more, earlier.size - HISTORY_SHOWN), style = AiraType.Hint, color = AiraTheme.colors.ink3)
                }
                earlier.takeLast(HISTORY_SHOWN).forEach { line ->
                    Text(line.text, style = AiraType.Hint, color = AiraTheme.colors.ink3, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                if (r.said.isNotBlank()) Text(r.said, style = AiraType.Body, color = AiraTheme.colors.ink2, maxLines = 6, overflow = TextOverflow.Ellipsis)
                if (enabled) triageLabel(triage.marks, r)?.let { tag ->
                    Text(tag, style = AiraType.Hint, color = AiraTheme.colors.ink3, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("proactive-triage-label"))
                }
            }
        }
    }
}

/**
 * The triage label of one notification: triage - reason (or built-in note); a failed one says it failed; one not yet judged has no label. The reason is shown as plain text.
 * One that got new content after being judged (or failed) (in cooldown, or past cooldown and waiting to be judged again) still shows the last result, followed at once by "New content, will judge later"
 * (placed before the reason, so that it is not the part cut off when the reason is long).
 */
@Composable
private fun triageLabel(marks: Map<String, TriageMark>, r: NoticeRecord): String? {
    val any = marks[r.key] ?: return null
    if (any.postedAtMs != r.postedAtMs) {
        val newer = stringResource(R.string.proactive_triage_newer)
        return when (any) {
            is TriageMark.Done -> verdictLabel(any.verdict, newer)
            is TriageMark.Failed -> stringResource(R.string.proactive_triage_failed) + " · " + newer
        }
    }
    if (any is TriageMark.Failed) return stringResource(R.string.proactive_triage_failed)
    return verdictLabel((any as TriageMark.Done).verdict, null)
}

/** Triage - [hint] (if any) - reason (or built-in note). */
@Composable
private fun verdictLabel(v: TriageVerdict, hint: String?): String {
    val decision = stringResource(when (v.decision) {
        TriageDecision.Ignore -> R.string.proactive_triage_ignore
        TriageDecision.Remember -> R.string.proactive_triage_remember
        TriageDecision.Surface -> R.string.proactive_triage_surface
    })
    val why = when (v.note) {
        TriageNote.NoVerdict -> stringResource(R.string.proactive_triage_no_verdict)
        TriageNote.SurfaceCapped -> stringResource(R.string.proactive_triage_capped)
        null -> v.reason
    }
    return listOfNotNull(decision, hint, why.takeIf { it.isNotBlank() }).joinToString(" · ")
}
