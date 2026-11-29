package com.ganguydhrubo.aira.chat.ui

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.StartOffset
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import com.ganguydhrubo.aira.R
import com.ganguydhrubo.aira.ui.MarkdownText
import com.ganguydhrubo.aira.ui.theme.AiraShapes
import com.ganguydhrubo.aira.ui.theme.AiraTheme
import com.ganguydhrubo.aira.ui.theme.AiraType

/**
 * The lines of a foreground turn in the conversation (per the prototype): the user's words (a report turn has none), and the foreground's reply (a light gray block like other replies, with a small tool label on top).
 * Tasks sent out by the foreground draw no card in the conversation; see the progress bar above the input box; when you need to act, a question card appears at the end of the conversation. Row keys match [chatItemKeys].
 */
internal fun LazyListScope.deskExchange(
    index: Int, ex: Exchange, conversationId: String?, reduceMotion: Boolean, highlightKey: String?,
    joinedAbove: Boolean = false, joinedBelow: Boolean = false,
) {
    if (ex.goal.isNotEmpty()) item("u$index") {
        JumpHighlight(highlightKey == "u$index", reduceMotion) { UserBubble(ex.goal, conversationId, key = "u$index") }
    }
    item("r$index") {
        JumpHighlight(highlightKey == "r$index", reduceMotion) { DeskReply(ex, "r$index", reduceMotion, joinedAbove, joinedBelow) }
    }
}

/**
 * The foreground's reply: a light gray block, short ones hug the text width, long ones fill the width; while thinking the block shows three dots plus "Thinking", and grows as it speaks (with a cursor at the end);
 * a turn that ends without saying anything (it only dispatched tasks) draws no row at all.
 */
@Composable
private fun DeskReply(ex: Exchange, key: String, reduceMotion: Boolean, joinedAbove: Boolean, joinedBelow: Boolean) {
    if (!deskReplyShown(ex)) return
    val c = AiraTheme.colors
    val text = ex.deskReply.orEmpty()
    val working = ex.status == ExchangeStatus.Working
    Column(Modifier.fillMaxWidth().padding(bottom = if (joinedBelow) JoinedReplyGap else ReplyGap).testTag("desk-reply")) {
        ex.deskTool?.let { tool ->
            Text(
                tool, Modifier.padding(bottom = 4.dp).background(c.fill, AiraShapes.Chip).padding(horizontal = 8.dp, vertical = 1.dp),
                style = AiraType.Micro, color = c.ink3, maxLines = 1,
            )
        }
        when {
            text.isNotBlank() && working -> MarkdownText(text, AnswerText.copy(color = c.ink), Modifier.answerSurface(joinedAbove), streaming = true)
            text.isNotBlank() -> AnswerArea(key, text, Modifier.answerSurface(joinedAbove)) { MarkdownText(text, AnswerText.copy(color = c.ink)) }
            working -> Thinking(reduceMotion)
        }
        if (ex.status is ExchangeStatus.Failed) {
            Text(stringResource(R.string.desk_reply_failed), Modifier.padding(top = 2.dp), style = AiraType.Caption, color = c.ink3)
        }
    }
}

/** Before it starts speaking: three bobbing dots plus "Thinking" in a gray block. */
@Composable
private fun Thinking(reduceMotion: Boolean) {
    val c = AiraTheme.colors
    Row(Modifier.answerSurface(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ThinkingDots(reduceMotion)
        Text(stringResource(R.string.desk_thinking), style = AiraType.Caption, color = c.ink3, maxLines = 1)
    }
}

/** Foreground is thinking: three small dots bobbing in turn; still when animations are off. */
@Composable
private fun ThinkingDots(reduceMotion: Boolean) {
    val c = AiraTheme.colors
    Row(
        Modifier.padding(vertical = 6.dp, horizontal = 2.dp).clearAndSetSemantics {},
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        repeat(3) { i ->
            val phase = if (reduceMotion) 1f else rememberInfiniteTransition(label = "desk-think").animateFloat(
                0f, 1f,
                infiniteRepeatable(tween(600, easing = FastOutSlowInEasing), RepeatMode.Reverse, StartOffset(i * 150)),
                label = "desk-think-$i",
            ).value
            Box(
                Modifier.size(6.dp).graphicsLayer {
                    alpha = 0.25f + 0.75f * phase
                    translationY = -3.dp.toPx() * phase
                }.background(c.ink3, CircleShape),
            )
        }
    }
}
