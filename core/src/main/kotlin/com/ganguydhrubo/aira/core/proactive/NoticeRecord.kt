package com.ganguydhrubo.aira.core.proactive

/**
 * The local record of one notification. All the text comes from the app that posted the notification (anyone can send a message to the user), and is treated only as data:
 * links are not parsed, it is not taken as instructions, formatting is not rendered. It is cleaned by [NoticeFilter.sanitize] before entering [NoticeInbox].
 *
 * [key] is the notification key given by the system (it carries the app's own tag and may contain any characters); [postedAtMs] is the post time recorded by the system,
 * not a display time filled in by the app. The following items are notification features used by filtering.
 */
data class NoticeRecord(
    val key: String,
    val packageName: String,
    val postedAtMs: Long,
    val title: String,
    val text: String,
    val messages: List<NoticeMessage> = emptyList(),
    /** A notification with messaging style (MessagingStyle). */
    val conversation: Boolean = false,
    val ongoing: Boolean = false,
    val groupSummary: Boolean = false,
    val foregroundService: Boolean = false,
    val clearable: Boolean = true,
    val category: String? = null,
    /**
     * Who said this line: only present when the notification itself writes "who" in the body and it is not the same as the conversation name (a person in a group).
     * Split out by [NoticeShapes] according to the app's pattern; null if it cannot be split, for a private chat, and for a notification that is not a chat. For a messaging-style notification: when there is a conversation name, it is the speaker the system wrote in the title
     * (of the latest message received); for the sender of each message look at [messages].
     */
    val sender: String? = null,
    /** Whether this is a group chat (true) or a private chat with one person (false); null if it cannot be told or it is not a chat. Also decided by [NoticeShapes]. */
    val group: Boolean? = null,
    /**
     * The conversation name (group name) the system gives separately in a messaging-style notification. When it is there, the system writes [title] as "conversation name: speaker" - the speaker changes with every message,
     * so it cannot be used to recognise the conversation. [NoticeShapes] uses it to replace [title]; null if there is no messaging style or for a private chat.
     */
    val conversationTitle: String? = null,
    /**
     * A messaging-style group chat where the system did not give a conversation name: then the system writes [title] as the speaker of the latest message, not the name of the conversation.
     * If it were used to recognise the conversation, everyone in the group would become a separate "conversation" and would also be mixed with a private chat of the same name; so such a notification does not record a contact (see [ContactPool.apply]).
     */
    val titleIsSpeaker: Boolean = false,
    /** The system says this notification makes no sound and does not pop up (importance below "default"); when unknown it is treated as making sound. See [LiveUpdates]. */
    val silent: Boolean = false,
) {
    /** The line shown to people and the model: in a group it carries who said it ("Alex: see you tomorrow"), otherwise it is the body. */
    val said: String get() = if (sender.isNullOrBlank()) text else "$sender: $text"
}

/** One message in the messaging style; [sender] may be missing (sent by oneself or the app did not give it). */
data class NoticeMessage(val sender: String?, val text: String, val atMs: Long)
