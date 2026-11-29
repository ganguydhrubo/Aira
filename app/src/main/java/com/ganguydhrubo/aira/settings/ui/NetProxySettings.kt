package com.ganguydhrubo.aira.settings.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import com.ganguydhrubo.aira.ui.components.DetailNote
import com.ganguydhrubo.aira.ui.components.AiraDialog
import com.ganguydhrubo.aira.ui.components.AiraTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.ganguydhrubo.aira.R
import com.ganguydhrubo.aira.cap.web.WebProxy
import com.ganguydhrubo.aira.core.net.ProxyAddress
import com.ganguydhrubo.aira.i18n.tr
import com.ganguydhrubo.aira.settings.NetProxyStore
import com.ganguydhrubo.aira.ui.theme.AiraTheme
import com.ganguydhrubo.aira.ui.theme.AiraType

/**
 * Settings > Network proxy copy (pure functions, easy to test). The address only has protocol, host and port, no account or password (this line is always visible).
 * It is only changed in this one place on the Settings home; the row on the Files and compute environment page just refers to it.
 */
object NetProxyCopy {
    val TITLE: String get() = tr(R.string.net_proxy)
    val SUMMARY: String get() = tr(R.string.net_proxy_summary)
    val HINT: String get() = tr(R.string.net_proxy_hint)
    val INVALID: String get() = tr(R.string.net_proxy_invalid)

    /** The value on the right of the Settings home row: "Not set" when unset, the address when set. */
    fun value(proxy: String): String = NetProxyStore.display(proxy).ifEmpty { tr(R.string.settings_not_set) }

    /**
     * The note under that row: normally says which connections it covers; says honestly when the form is only for containers and the browser cannot use it.
     * [browser] being empty means the situation on the browser side is not known yet.
     */
    fun subtitle(proxy: String, browser: WebProxy.Mode?): String {
        val address = ProxyAddress.parse(proxy)
        return when {
            address != null && !address.forApp -> tr(R.string.net_proxy_container_only)
            browser == WebProxy.Mode.Unsupported -> tr(R.string.net_proxy_browser_unsupported)
            browser == WebProxy.Mode.SocksWithCredentials -> tr(R.string.net_proxy_browser_socks_auth)
            else -> tr(R.string.net_proxy_row_sub)
        }
    }
}

/** Change the network proxy: one input box, empty means not used; when wrong it says on the spot how to write it and does not save. */
@Composable
fun NetProxyDialog(initial: String, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var text by remember { mutableStateOf(initial) }
    val ok = NetProxyStore.valid(text)
    AiraDialog(
        onDismissRequest = onDismiss,
        title = { Text(NetProxyCopy.TITLE) },
        text = {
            Column {
                DetailNote(NetProxyCopy.SUMMARY, NetProxyCopy.HINT, Modifier.padding(bottom = 4.dp))
                AiraTextField(
                    text, { text = it }, Modifier.fillMaxWidth().padding(top = 8.dp).testTag("net-proxy-input"),
                    singleLine = true, isError = !ok, placeholder = { Text("http://127.0.0.1:7890") },
                )
                if (!ok) Text(NetProxyCopy.INVALID, Modifier.padding(top = 4.dp), style = AiraType.Hint, color = AiraTheme.colors.bad)
            }
        },
        confirmButton = { TextButton({ onSave(text) }, enabled = ok) { Text(stringResource(R.string.save)) } },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
