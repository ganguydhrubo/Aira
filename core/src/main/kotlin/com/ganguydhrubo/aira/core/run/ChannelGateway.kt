package com.ganguydhrubo.aira.core.run

import com.ganguydhrubo.aira.core.action.ConfirmChoice

/**
 * Inbound channel messages are checked here for owner, question number and confirm permission; a normal new message always starts a new task.
 * When the user paused Aira ([paused]) a new message starts no task and is not kept for later: first acknowledge it, then try to reply "paused" ([Route.paused]);
 * a failed reply does not affect the acknowledgement, the channel will not resend it, and it will not run after resume; send the request again after resume.
 */
class ChannelGateway(
    private val owners: OwnerIdentity,
    private val activeAsk: (String) -> Delivery.Ask?,
    private val route: Route,
    private val paused: PauseFlag = PauseFlag.Never,
) {
    interface Route {
        suspend fun newTask(peer: ChannelPeer, messageId: String, text: String)
        /** A new message received while paused (already acknowledged): try to tell the sender Aira is paused and this was not started. If it cannot be sent, give up without retrying. */
        suspend fun paused(peer: ChannelPeer, messageId: String)
        suspend fun answer(threadId: String, askId: String, text: String): Boolean
        suspend fun confirm(threadId: String, askId: String, choice: ConfirmChoice): Boolean
        suspend fun stop(runId: RunId)
        suspend fun cancelAsk(threadId: String)
    }

    fun start(channel: Channel): AutoCloseable = channel.start(ChannelInputSink { input ->
        if (input.peer.channelId != channel.id || !owners.isOwner(input.peer)) return@ChannelInputSink
        when (input) {
            is ChannelInput.Stop -> route.stop(input.runId)
            is ChannelInput.Text -> {
                if (paused.paused()) {
                    channel.acknowledge(input.messageId)
                    try { route.paused(input.peer, input.messageId) }
                    catch (e: kotlinx.coroutines.CancellationException) { throw e }
                    catch (_: Exception) { }
                    return@ChannelInputSink
                }
                val ask = activeAsk(input.peer.threadId)
                if (input.replyToAskId != null && ask?.askId == input.replyToAskId && ask.kind == Delivery.Ask.Kind.Input) {
                    if (route.answer(input.peer.threadId, ask.askId, input.text)) channel.acknowledge(input.messageId)
                } else if (input.replyToAskId != null && input.requireMatchingAsk) {
                    channel.acknowledge(input.messageId)
                } else {
                    if (ask != null) route.cancelAsk(input.peer.threadId)
                    route.newTask(input.peer, input.messageId, input.text)
                }
            }
            is ChannelInput.Confirm -> {
                if (paused.paused()) return@ChannelInputSink
                val ask = activeAsk(input.peer.threadId)
                if (ask?.askId == input.askId && ask.kind == Delivery.Ask.Kind.Confirm && channel.confirms) {
                    route.confirm(input.peer.threadId, ask.askId, input.choice)
                }
            }
        }
    })
}
