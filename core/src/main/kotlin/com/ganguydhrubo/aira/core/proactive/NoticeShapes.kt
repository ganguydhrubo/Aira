package com.ganguydhrubo.aira.core.proactive

/**
 * Puts a chat notification into the shape everything downstream understands: [NoticeRecord.title] is the conversation name
 * (a person or a group), [NoticeRecord.sender] is the speaker in a group, [NoticeRecord.text] is only the line that was said,
 * and [NoticeRecord.group] says whether it is a group. The unread count is not content, so it is dropped. A pure function, run
 * once after sanitising ([NoticeFilter.sanitize]) and before the inbox; later judging, reminders, summaries and contacts all use the shaped record.
 *
 * Notifications with messaging style (any app): the conversation name and whether it is a group come from the system ([styled]),
 * whatever the app is.
 *
 * Without the system messaging style, a few chat apps squeeze "which conversation, who spoke, how many" into the title and body.
 * This splits them by each app's writing pattern. Only the apps whose pattern was seen on a real phone are split;
 * other apps are not guessed - a wrong guess would invent a "speaker" for a notification that is not a chat.
 *
 * Each app's pattern (structure only, not content):
 * - QQ group: seen on a real phone, the title is "group name (13 new messages)", the body is "someone: that line".
 * - QQ private chat: **not seen on a real phone**, guessed as "the title is the other person, the body has no 'someone: '".
 * - com.tencent.mm private chat: seen on a real phone, the title is the other person, the body is "[3 messages]someone: that line", and "someone" is the title.
 * - com.tencent.mm group: **not seen on a real phone**, guessed as "the title is the group name, the 'someone' in the body is not the title".
 * The two guesses must be checked on a real phone; until then, a wrong split only means the speaker and the group/private flag of that one notification are wrong.
 * Messaging-style notifications and notifications from other apps are left as they are. If an app changes its pattern, or shows one not seen before,
 * and it cannot be split, it is left as it is, not guessed.
 *
 * Known misreading: in a private chat, when what the other person sends itself looks like "Time: tomorrow" (a QQ private chat body has no prefix),
 * it is taken as said by a person called "Time" in a group. This only affects who the line is shown as said by, not which conversation it is counted under.
 */
object NoticeShapes {
    private val QQ = setOf("com.tencent.mobileqq", "com.tencent.tim", "com.tencent.qqlite", "com.tencent.mobileqqi")
    private const val MM_CHAT = "com.tencent.mm"

    /** The "[3 messages]" at the start of a com.tencent.mm body. */
    private val UNREAD_PREFIX = Regex("^\\[[0-9]+ messages?\\]\\s*")
    /** "someone: that line": the name is not long and has no colon inside. */
    private val SAID = Regex("^([^:]{1,40}): (.+)$")

    fun apply(r: NoticeRecord): NoticeRecord = when {
        // messaging style already tells who said what; the conversation name must be replaced with the one the system gives
        r.conversation || r.messages.isNotEmpty() -> styled(r)
        r.packageName in QQ -> chat(r, ContactIdentity.withoutUnreadCount(r.title), r.text, privateWithoutPrefix = true)
        r.packageName == MM_CHAT -> chat(r, r.title, UNREAD_PREFIX.replace(r.text, ""), privateWithoutPrefix = false)
        else -> r
    }

    /**
     * Messaging-style group chat: the system writes the notification title as "conversation name: speaker" (the speaker of the latest message),
     * and puts the conversation name in a separate field. If the title were used as the conversation name, everyone speaking in the same group
     * would become a different "conversation". When there is a conversation name, it is used as the title, and the speaker from the title goes to [NoticeRecord.sender]
     * (so the line in reminders and judging carries who said it).
     *
     * Whether it is a group: if the system says so, it is. If the system does not say, a conversation name means a group (in the old pattern the conversation name was only set for group chats).
     * If the system says it is not a group but there is a conversation name, we cannot tell - the old pattern only set the conversation name without saying it is a group,
     * and the new pattern can also give a private chat a conversation name - so it is left to the model, and not forced to be a private chat.
     *
     * Without a conversation name: the title of a private chat is the other person already, so it is not touched. For a group chat (the system says it is a group)
     * the title is the speaker of the latest message, the conversation cannot be recognised, so a note is made.
     */
    private fun styled(r: NoticeRecord): NoticeRecord {
        val name = r.conversationTitle?.trim().orEmpty()
        if (name.isEmpty()) return if (r.group == true) r.copy(titleIsSpeaker = true) else r
        val rest = r.title.trim().removePrefix(name).trimStart()
        val speaker = if (rest.startsWith(":")) rest.drop(1).trim() else ""
        // when the speaker is the conversation name itself (a private chat named after the other person), it is not recorded separately, same as in [chat]
        return r.copy(title = name, sender = speaker.takeIf { it.isNotEmpty() && it != name }, group = if (r.group == false) null else true)
    }

    /**
     * [title] and [text] already have the unread count removed. When the body is "someone: that line": if "someone" is the title it is a private chat,
     * otherwise it is someone in a group.
     * When the body does not look like that: for an app with [privateWithoutPrefix] (QQ) it is a private chat; for others we cannot tell.
     */
    private fun chat(r: NoticeRecord, title: String, text: String, privateWithoutPrefix: Boolean): NoticeRecord {
        val m = if (title.isBlank()) null else SAID.matchEntire(text)
        val name = m?.groupValues?.get(1)?.trim().orEmpty()
        return when {
            m == null || name.isEmpty() -> r.copy(title = title, text = text, sender = null, group = if (privateWithoutPrefix && title.isNotBlank()) false else null)
            name == title.trim() -> r.copy(title = title, text = m.groupValues[2].trim(), sender = null, group = false)
            else -> r.copy(title = title, text = m.groupValues[2].trim(), sender = name, group = true)
        }
    }
}
