package com.ganguydhrubo.aira.voicecall.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.ganguydhrubo.aira.R
import com.ganguydhrubo.aira.chat.ui.ChatCopy
import com.ganguydhrubo.aira.ui.theme.AiraIcons
import com.ganguydhrubo.aira.ui.theme.AiraTheme
import com.ganguydhrubo.aira.ui.theme.AiraType
import com.ganguydhrubo.aira.voicecall.VoiceCallState

/** The call that has not ended yet (in the call, connecting, retrying after an error and so on); null when there is none or it has already hung up. Follows the session state. */
@Composable
fun VoiceCallController.liveCall(): VoiceCallHolder? {
    val call = (stage as? VoiceCallStage.InCall)?.call ?: return null
    val state by call.session.state.collectAsState()
    return call.takeIf { state !is VoiceCallState.Ended }
}

/**
 * A green bar at the top of all pages when the call page is not on top: "In a call · Back to call" and the timer, and tapping it goes back to the call page.
 * It takes up the status bar area, and the pages below start from under it.
 */
@Composable
fun VoiceCallBar(call: VoiceCallHolder, onClick: () -> Unit) {
    val c = AiraTheme.colors
    val state by call.session.state.collectAsState()
    val startedAt = (state as? VoiceCallState.Active)?.startedAt
    val clock by produceState("", startedAt) {
        if (startedAt == null) return@produceState
        while (true) {
            value = ChatCopy.clock(System.currentTimeMillis() - startedAt)
            kotlinx.coroutines.delay(500)
        }
    }
    Row(
        Modifier.fillMaxWidth().background(c.ok).clickable(role = Role.Button, onClick = onClick)
            .statusBarsPadding().height(36.dp).padding(horizontal = 16.dp).testTag("voicecall-bar"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        Icon(AiraIcons.Handset, null, Modifier.size(15.dp), tint = Color.White)
        Spacer(Modifier.width(8.dp))
        Text(stringResource(R.string.voicecall_bar), style = AiraType.Label, color = Color.White, maxLines = 1)
        if (clock.isNotEmpty()) {
            Spacer(Modifier.width(8.dp))
            Text(clock, style = AiraType.Label, color = Color.White.copy(alpha = 0.85f), maxLines = 1)
        }
    }
}
