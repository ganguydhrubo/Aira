package com.ganguydhrubo.aira.settings.ui

import android.util.Log
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.ganguydhrubo.aira.R
import com.ganguydhrubo.aira.core.model.ModelError
import com.ganguydhrubo.aira.core.model.usage.AllowanceMoney
import com.ganguydhrubo.aira.core.model.usage.AllowanceSource
import com.ganguydhrubo.aira.core.model.usage.ProviderAllowance
import com.ganguydhrubo.aira.core.model.usage.ProviderAllowanceClient
import com.ganguydhrubo.aira.core.model.usage.ResetPeriod
import com.ganguydhrubo.aira.i18n.tr
import com.ganguydhrubo.aira.i18n.uiLocale
import com.ganguydhrubo.aira.settings.AllowanceRoute
import com.ganguydhrubo.aira.settings.Provider
import com.ganguydhrubo.aira.settings.ProviderStore
import com.ganguydhrubo.aira.settings.allowanceKey
import com.ganguydhrubo.aira.settings.matchesAllowanceConnection
import com.ganguydhrubo.aira.ui.components.GroupCard
import com.ganguydhrubo.aira.ui.components.ListRow
import com.ganguydhrubo.aira.ui.components.RowChevron
import com.ganguydhrubo.aira.ui.theme.AiraTheme
import com.ganguydhrubo.aira.ui.theme.AiraType
import java.text.NumberFormat
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.ganguydhrubo.aira.settings.ui.models.refresh

private val allowanceClient by lazy { ProviderAllowanceClient(ProviderStore.modelHttp) }

/**
 * State of one balance query of one provider: from loading to having a value (or null when it cannot be found).
 * [updated] is the time of the last successful query, kept across manual refreshes (while refreshing or when a refresh failed the last time is still shown), cleared only when the Key is changed.
 */
internal class AllowanceQuery internal constructor(source: AllowanceSource?, lastUpdated: MutableState<Instant?>) {
    var value: ProviderAllowance? by mutableStateOf(null)
    var updated: Instant? by lastUpdated
    var loading: Boolean by mutableStateOf(source != null)
}

/**
 * Hooked onto the composition to query this provider's allowance once: only runs when the screen it is on is open, and is voided and redone when the Key version ([revision]) or a manual [refresh]
 * changes; when the list and Key may already be updated but the UI has not recomposed yet, the result only lands after [ProviderStore.matchesAllowanceConnection]
 * checks it. With no query source ([source] null) it does not run and loading stays false.
 */
@Composable
internal fun rememberAllowanceQuery(
    provider: Provider, source: AllowanceSource?, store: ProviderStore, revision: Long, refresh: Int = 0,
): AllowanceQuery {
    val lastUpdated = remember(provider.baseUrl, source, revision) { mutableStateOf<Instant?>(null) }
    val query = remember(provider.baseUrl, source, revision, refresh) { AllowanceQuery(source, lastUpdated) }
    if (source != null) {
        LaunchedEffect(provider.baseUrl, source, revision, refresh) {
            val result = try {
                withContext(Dispatchers.IO) {
                    store.allowanceKey(provider, revision)?.takeIf { it.isNotBlank() }?.let { allowanceClient.query(source, it) }
                }
            } catch (error: ModelError) {
                Log.w("AiraAllowance", "Querying provider allowance failed (${source.name}, ${error.javaClass.simpleName})")
                null
            } catch (_: IllegalArgumentException) {
                Log.w("AiraAllowance", "Provider allowance request invalid (${source.name})")
                null
            }
            // The list and Key version may already be updated, but the UI has not recomposed yet.
            if (store.matchesAllowanceConnection(provider, revision)) {
                query.value = result
                if (result != null) query.updated = Instant.now()
                query.loading = false
            }
        }
    }
    return query
}

@Composable
internal fun UsageAllowanceCard(providers: List<Provider>, store: ProviderStore, onOpenUrl: (String) -> Unit) {
    if (providers.isEmpty()) return
    val routes = remember(providers) { providers.map { it to AllowanceRoute.forProvider(it) } }
    val revisions by store.providerKeyRevisions.collectAsState()
    var refresh by remember { mutableIntStateOf(0) }
    GroupCard {
        Row(Modifier.padding(start = 16.dp, end = 8.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(tr(R.string.usage_allowance_title), Modifier.weight(1f).padding(vertical = 12.dp),
                style = AiraType.Body, color = AiraTheme.colors.ink)
            if (routes.any { (_, route) -> route.source != null }) {
                TextButton(onClick = { refresh++ }) { Text(tr(R.string.refresh)) }
            }
        }
        routes.forEachIndexed { index, (provider, route) ->
            key(provider.id) {
                AllowanceRow(provider, route, store, revisions[provider.id] ?: 0L, refresh, index == 0, onOpenUrl)
            }
        }
    }
}

@Composable
private fun AllowanceRow(
    provider: Provider, route: AllowanceRoute, store: ProviderStore, revision: Long,
    refresh: Int, first: Boolean, onOpenUrl: (String) -> Unit,
) {
    val source = route.source
    val query = rememberAllowanceQuery(provider, source, store, revision, refresh)
    val link = route.dashboard?.let {
        val label = if (source == AllowanceSource.OpenRouter) R.string.usage_allowance_view_balance else R.string.chatgpt_manage_usage
        tr(label)
    }
    val current = query.value
    val subtitle = when {
        query.loading -> tr(R.string.usage_allowance_loading)
        current != null -> allowanceText(current)
        source != null -> tr(R.string.usage_allowance_unavailable)
        route.selfHosted -> tr(R.string.usage_allowance_self_hosted)
        link != null -> link
        else -> tr(R.string.usage_allowance_unsupported)
    }
    val lastUpdated = query.updated?.let {
        val formatter = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT).withLocale(uiLocale()).withZone(ZoneId.systemDefault())
        tr(R.string.usage_allowance_updated, formatter.format(it))
    }
    val detail = listOfNotNull(lastUpdated, link?.takeIf { source != null }).joinToString("\n")
    ListRow(icon = null, title = provider.name, subtitle = subtitle, detail = detail, first = first,
        onClick = route.dashboard?.let { url -> { onOpenUrl(url) } }) {
        if (route.dashboard != null) RowChevron()
    }
}

internal fun allowanceText(value: ProviderAllowance): String = when (value) {
    is ProviderAllowance.Balance -> tr(R.string.usage_allowance_balance, value.amounts.joinToString(" · ", transform = ::formatAmount))
    is ProviderAllowance.KeyLimit -> {
        val remaining = value.remaining
        if (remaining == null) tr(R.string.usage_allowance_no_key_limit) else {
            val reset = when (value.reset) {
                ResetPeriod.Daily -> tr(R.string.usage_allowance_reset_daily)
                ResetPeriod.Weekly -> tr(R.string.usage_allowance_reset_weekly)
                ResetPeriod.Monthly -> tr(R.string.usage_allowance_reset_monthly)
                null -> null
            }
            listOfNotNull(tr(R.string.usage_allowance_key_limit, formatAmount(remaining)), reset).joinToString(" · ")
        }
    }
}

private fun formatAmount(money: AllowanceMoney): String {
    val number = NumberFormat.getNumberInstance(uiLocale()).apply {
        maximumFractionDigits = money.amount.stripTrailingZeros().scale().coerceIn(2, 12)
        minimumFractionDigits = 2
    }
    return "${number.format(money.amount)} ${money.currency}"
}
