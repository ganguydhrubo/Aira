package com.ganguydhrubo.aira.settings.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import com.ganguydhrubo.aira.ui.components.AiraTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.ganguydhrubo.aira.R
import com.ganguydhrubo.aira.core.search.WebSearchProvider
import com.ganguydhrubo.aira.i18n.tr
import com.ganguydhrubo.aira.settings.GroundingStatus
import com.ganguydhrubo.aira.settings.WebSearchConfig
import com.ganguydhrubo.aira.settings.WebSearchEntry
import com.ganguydhrubo.aira.ui.components.GroupLabel
import com.ganguydhrubo.aira.ui.components.AiraDialog
import com.ganguydhrubo.aira.ui.components.AiraSwitch
import com.ganguydhrubo.aira.ui.components.SelectChip
import com.ganguydhrubo.aira.ui.theme.AiraTheme
import com.ganguydhrubo.aira.ui.theme.AiraType

/** Text needed by the web search settings; does not touch the UI, unit tests test it directly. */
internal object WebSearchCopy {
    /** Name of the provider in the UI: a brand name, not translated. */
    fun name(p: WebSearchProvider): String = when (p) {
        WebSearchProvider.Google -> "Google Search"
        WebSearchProvider.You -> "You.com"
        WebSearchProvider.Jina -> "Jina"
        WebSearchProvider.Exa -> "Exa"
        WebSearchProvider.DeepSeek -> "DeepSeek"
        WebSearchProvider.SearXNG -> "SearXNG"
    }

    /** The line under the provider when this one is selected: how to use it, what to fill in. */
    fun note(p: WebSearchProvider): String = tr(
        when (p) {
            WebSearchProvider.Google -> R.string.web_search_note_google
            WebSearchProvider.You -> R.string.web_search_note_you
            WebSearchProvider.Jina -> R.string.web_search_note_jina
            WebSearchProvider.Exa -> R.string.web_search_note_exa
            WebSearchProvider.DeepSeek -> R.string.web_search_note_deepseek
            WebSearchProvider.SearXNG -> R.string.web_search_note_searxng
        },
    )

    fun groundingUnavailableMessage(grounding: GroundingStatus): String =
        if (grounding.providerName.isNullOrBlank()) {
            tr(R.string.web_search_google_unavailable_none)
        } else {
            tr(R.string.web_search_google_unavailable_provider, grounding.providerName)
        }

    fun keyLabel(p: WebSearchProvider): String = tr(if (p.keyRequired) R.string.web_search_api_key_required else R.string.web_search_api_key)

    /** Only SearXNG needs an address: its instance address. */
    fun endpointLabel(): String = tr(R.string.web_search_searxng_url)

    const val ENDPOINT_PLACEHOLDER = "https://searx.example.org"

    fun problem(
        p: WebSearchProvider,
        why: WebSearchProvider.Problem,
        grounding: GroundingStatus = GroundingStatus(),
    ): String = when (why) {
        WebSearchProvider.Problem.Endpoint -> tr(R.string.web_search_invalid_endpoint)
        WebSearchProvider.Problem.Key -> tr(R.string.web_search_missing_key, name(p))
        WebSearchProvider.Problem.UnsupportedProvider -> groundingUnavailableMessage(grounding)
    }

    /** Where the providers with a key box get their key (the official key page); You.com works without one, filling it in gives a higher quota. */
    fun keyPage(p: WebSearchProvider): String? = when (p) {
        WebSearchProvider.You -> "https://you.com/platform/api-keys"
        WebSearchProvider.Jina -> "https://jina.ai/?sui=apikey"
        WebSearchProvider.Exa -> "https://dashboard.exa.ai/api-keys"
        WebSearchProvider.DeepSeek -> "https://platform.deepseek.com/api_keys"
        else -> null
    }

    /** The value on the right of the Advanced and other row: when on it says which provider is used, when off it says "Off". */
    fun value(config: WebSearchConfig): String = when {
        !config.enabled -> tr(R.string.state_off)
        config.provider == WebSearchProvider.Google && !config.grounding.available ->
            tr(R.string.web_search_google_unavailable_value)
        else -> name(config.provider)
    }
}

/**
 * Web search settings in Advanced and other; still a dialog within the existing settings hierarchy, adding no new page.
 * A row of providers on top (capsules like the recognition language), below only what the selected provider needs filled in: the hosted ones only need a key (Jina and Exa required),
 * SearXNG only needs the instance address.
 * What each provider filled in is remembered separately, so switching back and forth loses nothing and nothing leaks to another provider.
 * When not filled in properly "Save" can still be tapped: tapping does not save, marks the field to fill in red, says what is missing and puts the cursor there;
 * nothing is red when first opened, it is only marked after Save was tapped, or after the field was filled and then cleared. The providers that must have a key are marked "Required"; every one with a key box gives a link to get the key.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun WebSearchDialog(initial: WebSearchConfig, onDismiss: () -> Unit, onSave: (WebSearchConfig) -> Unit) {
    var enabled by remember(initial) { mutableStateOf(initial.enabled) }
    var provider by remember(initial) { mutableStateOf(initial.provider) }
    val entries = remember(initial) { mutableStateMapOf<WebSearchProvider, WebSearchEntry>().apply { putAll(initial.entries) } }
    val grounding = initial.grounding
    val entry = entries[provider] ?: WebSearchEntry()
    val config = WebSearchConfig(enabled, provider, entries.toMap(), grounding)
    val problem = config.problem
    // Tapped Save (starts counting again when switching provider), the fields that were filled: only then are missing ones marked red
    var tried by remember(initial) { mutableStateOf(false) }
    val touched = remember(initial) { mutableStateMapOf<Pair<WebSearchProvider, WebSearchProvider.Problem>, Boolean>() }
    fun shows(why: WebSearchProvider.Problem) = problem == why && (tried || touched[provider to why] == true)
    val endpointFocus = remember { FocusRequester() }
    val keyFocus = remember { FocusRequester() }
    val context = androidx.compose.ui.platform.LocalContext.current
    AiraDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.web_search_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.web_search_enabled), Modifier.weight(1f))
                    AiraSwitch(
                        enabled,
                        { next ->
                            if (!enabled && next && grounding.available &&
                                (provider == WebSearchProvider.Google ||
                                    (provider == WebSearchProvider.You && entries[WebSearchProvider.You]?.apiKey.isNullOrBlank()))
                            ) {
                                provider = WebSearchProvider.Google
                                tried = false
                            }
                            enabled = next
                        },
                        Modifier.testTag("web-search-enabled"),
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                ) {
                    Column(Modifier.weight(1f).padding(end = 8.dp)) {
                        Text(stringResource(R.string.web_search_google_grounding_toggle))
                        if (grounding.available) {
                            if (provider != WebSearchProvider.Google) {
                                Text(
                                    stringResource(R.string.web_search_note_google),
                                    modifier = Modifier.padding(top = 2.dp),
                                    style = AiraType.Hint,
                                    color = AiraTheme.colors.ink3,
                                )
                            }
                        } else {
                            Text(
                                WebSearchCopy.groundingUnavailableMessage(grounding),
                                modifier = Modifier.padding(top = 2.dp).testTag("web-search-grounding-unavailable"),
                                style = AiraType.Hint,
                                color = AiraTheme.colors.ink3,
                            )
                        }
                    }
                    AiraSwitch(
                        checked = enabled && provider == WebSearchProvider.Google,
                        onCheckedChange = { next ->
                            if (next && grounding.available) {
                                enabled = true
                                provider = WebSearchProvider.Google
                                tried = false
                            } else if (!next && provider == WebSearchProvider.Google) {
                                enabled = false
                            }
                        },
                        modifier = Modifier.testTag("web-search-grounding-toggle"),
                        enabled = grounding.available,
                    )
                }
                GroupLabel(stringResource(R.string.web_search_provider), Modifier.padding(top = 8.dp))
                FlowRow(
                    Modifier.fillMaxWidth().testTag("web-search-provider"),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    WebSearchProvider.entries.forEach { p ->
                        val chipEnabled = p != WebSearchProvider.Google || grounding.available
                        SelectChip(
                            WebSearchCopy.name(p),
                            p == provider,
                            { if (chipEnabled) { provider = p; tried = false } },
                            Modifier.testTag("web-search-provider-${p.wire}"),
                            enabled = chipEnabled,
                        )
                    }
                }
                Text(
                    WebSearchCopy.note(provider), Modifier.padding(top = 8.dp).testTag("web-search-note"),
                    style = AiraType.Hint, color = AiraTheme.colors.ink3,
                )
                if (shows(WebSearchProvider.Problem.UnsupportedProvider)) {
                    Text(
                        WebSearchCopy.problem(provider, WebSearchProvider.Problem.UnsupportedProvider, grounding),
                        modifier = Modifier.padding(top = 4.dp).testTag("web-search-error"),
                        style = AiraType.Hint,
                        color = AiraTheme.colors.bad,
                    )
                }
                if (provider.needsEndpoint) {
                    val error = shows(WebSearchProvider.Problem.Endpoint)
                    AiraTextField(
                        entry.endpoint, { entries[provider] = entry.copy(endpoint = it); touched[provider to WebSearchProvider.Problem.Endpoint] = true },
                        Modifier.fillMaxWidth().padding(top = 8.dp).focusRequester(endpointFocus).testTag("web-search-endpoint"),
                        singleLine = true, isError = error,
                        label = { Text(WebSearchCopy.endpointLabel()) }, placeholder = { Text(WebSearchCopy.ENDPOINT_PLACEHOLDER) },
                        supportingText = if (error) ({ Text(WebSearchCopy.problem(provider, WebSearchProvider.Problem.Endpoint, grounding)) }) else null,
                    )
                }
                if (provider.takesKey) {
                    val error = shows(WebSearchProvider.Problem.Key)
                    AiraTextField(
                        entry.apiKey, { entries[provider] = entry.copy(apiKey = it); touched[provider to WebSearchProvider.Problem.Key] = true },
                        Modifier.fillMaxWidth().padding(top = 8.dp).focusRequester(keyFocus).testTag("web-search-key"),
                        singleLine = true, visualTransformation = PasswordVisualTransformation(),
                        isError = error,
                        label = { Text(WebSearchCopy.keyLabel(provider)) },
                        supportingText = if (error) ({ Text(WebSearchCopy.problem(provider, WebSearchProvider.Problem.Key, grounding)) }) else null,
                    )
                    WebSearchCopy.keyPage(provider)?.let { page ->
                        // When there is no app that can open web pages openUri throws: do nothing then
                        TextButton({ runCatching { com.ganguydhrubo.aira.ui.openInBrowser(context, page) } }, Modifier.testTag("web-search-get-key")) { Text(stringResource(R.string.web_search_get_key)) }
                    }
                }
                // The two important points of the original description: the key is stored encrypted on this device, and results are treated as untrusted content
                Text(
                    stringResource(R.string.web_search_privacy), Modifier.padding(top = 8.dp).testTag("web-search-privacy"),
                    style = AiraType.Hint, color = AiraTheme.colors.ink3,
                )
            }
        },
        confirmButton = {
            TextButton({
                when (problem) {
                    null -> onSave(config)
                    else -> {
                        tried = true
                        runCatching {
                            when (problem) {
                                WebSearchProvider.Problem.Key -> keyFocus.requestFocus()
                                WebSearchProvider.Problem.Endpoint -> endpointFocus.requestFocus()
                                WebSearchProvider.Problem.UnsupportedProvider -> Unit
                            }
                        }
                    }
                }
            }, Modifier.testTag("web-search-save")) { Text(stringResource(R.string.save)) }
        },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
