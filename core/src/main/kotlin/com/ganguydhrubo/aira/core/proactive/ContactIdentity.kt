package com.ganguydhrubo.aira.core.proactive

import com.ganguydhrubo.aira.core.learn.memory.SensitiveFilter

/**
 * How a contact's identity is computed. [Title] is the one in use; the other two are kept to recognise ids computed with them earlier (stored contacts, the "stop recording" list).
 *
 * Why not the notification key: the key is chosen by the app that posts the notification and is not guaranteed to be one per conversation. Both kinds were seen on real devices: some apps use one fixed key per conversation;
 * in other apps the notification id keeps counting up, so the same group gets a different key after a while. Which kind an untested app is cannot be known, so the key is not used to identify a conversation.
 */
enum class ContactIdStrategy(val prefix: String) {
    /** Notification key only (no longer used): requires one key per conversation, which does not hold. */
    Key("k"),
    /**
     * Conversation name only (in use now): the same name within the same app is the same contact. The name is the one the notification gives, with the unread count removed
     * (group chats with conversation style use the conversation name the system gives separately, see [NoticeShapes]).
     * Cost: two conversations with exactly the same name in one app are merged into one; a stranger who changes their nickname to match a contact is merged in too.
     * Contacts carry only a name and a relation into tasks, never message content, so this cost is acceptable. If the user renames the other person, it is counted as a new contact from scratch.
     */
    Title("t"),
    /** Both key and conversation name (used earlier): when the key changes it becomes a different contact, see above. */
    KeyAndTitle("b"),
}

/**
 * A contact's identity is computed by us, not named by the model: only (package name, notification key, title) are used, as a pure function.
 * The id is the first few hex digits of SHA-256 (the same way as [NoticeDedup.idOf]), prefixed with the strategy letter: the id contains no name and the key cannot be recovered from it,
 * and when the strategy changes, old ids (including those in "stop recording") never collide with new ones.
 *
 * Known limit: individual members of a group chat are not recorded separately, a group is one contact of type "group". An app that does not use system conversation style and puts a changing thing in the title
 * (other than the unread-count forms recognised here) still splits one conversation: handle each form as it is found ([withoutUnreadCount]).
 */
object ContactIdentity {
    /** The computed identity; [name] is the display name this notification can give (cleaned, passed the sensitive-info check), null when it cannot give one. */
    data class Identity(val id: String, val name: String?)

    // Seen on real devices: some apps use a title like "Group name (2 new messages)", so the title changes whenever the count changes. Large counts may be written as "99+".
    private val UNREAD_COUNT = Regex("\\s*[(\uff08]\\s*[0-9]+\\+?\\s*new messages?\\s*[)\uff09]$")
    // The form recognised earlier (no "99+"): only used to recompute earlier ids, must not change
    private val LEGACY_UNREAD_COUNT = Regex("\\s*[(\uff08]\\s*[0-9]+\\s*new messages?\\s*[)\uff09]$")

    /**
     * Removes the unread count at the end of a title (forms like "(2 new messages)"): it is not part of the name. Otherwise the same conversation would become a different contact with each extra unread message,
     * never accumulating enough days, and a contact the user deleted would come back with a different count. Only an ending carrying "new messages" is recognised; brackets and digits elsewhere in the name are left alone.
     */
    internal fun withoutUnreadCount(cleanTitle: String): String = UNREAD_COUNT.replace(cleanTitle, "")

    /**
     * Conversation name: cleaned, trailing unread count removed, cut to [LearnTuning.CONTACT_NAME_MAX]. Both the display name and the identity come from this one string:
     * a stored contact has only a display name, and it must give the same identity as a new notification (this is what merging earlier entries relies on, see [ContactPool.adoptIdentities]).
     */
    internal fun conversationName(title: String): String =
        NoticeFilter.cap(withoutUnreadCount(NoticeFilter.clean(title, 1_000)), LearnTuning.CONTACT_NAME_MAX).trim()

    // Seen on real devices: some apps end the conversation name with a number in brackets ("Group name (1,234)"), and the number changes after a while for the same group
    private val TRAILING_COUNT = Regex("\\s*[(\uff08]\\s*[0-9][0-9,\uff0c.]*\\+?\\s*[)\uff09]$")

    /**
     * The name used to identify a conversation: cleaned like [conversationName], unread count removed, then the trailing bracketed number removed, and only then cut; compared ignoring case, full/half width and whitespace.
     * That number stays in the display name (it may be part of the name, "Project group (2)"), it is just not used to tell conversations apart: if it were used, the same group would become another contact whenever the number changed.
     * Cost: "Project group (2)" and "Project group (3)" are merged into one.
     * Remove the number first, cut afterwards: the other way round, when the name plus the number just exceeds the limit, the bracket is cut in half and not recognised, and a changed number would again be another contact.
     * The stored display name was cut with the number still in: when the name with its number is within the limit, the identity computed from it equals the one from the notification; the same holds when the name alone exceeds the limit
     * (the cut is the same beginning). Only the in-between case (name within the limit, name plus number over it) differs: the bracket in the display name is cut in half. Entries stored earlier like this
     * do not land on the new notification's entry when identities are swapped; they are left to fade.
     */
    internal fun identityName(title: String): String {
        val full = withoutUnreadCount(NoticeFilter.clean(title, 1_000))
        return TopicPool.normalize(NoticeFilter.cap(TRAILING_COUNT.replace(full, ""), LearnTuning.CONTACT_NAME_MAX).trim())
    }

    /** Null when no identity can be computed (the strategy needs a conversation name and it is empty). */
    fun of(packageName: String, key: String, title: String, strategy: ContactIdStrategy = LearnTuning.CONTACT_ID): Identity? {
        val name = displayName(title)
        val material = when (strategy) {
            ContactIdStrategy.Key -> key
            ContactIdStrategy.Title -> identityName(title).ifEmpty { return null }
            // The earlier algorithm is kept as it was: ids computed with it still sit in the "stop recording" list
            ContactIdStrategy.KeyAndTitle -> key + "\n" +
                TopicPool.normalize(LEGACY_UNREAD_COUNT.replace(NoticeFilter.clean(title, LearnTuning.TITLE_MAX), "")).ifEmpty { return null }
        }
        return Identity(strategy.prefix + NoticeDedup.idOf("contact\u0000$packageName\u0000$material"), name)
    }

    /** Which id a stored contact should have under [strategy]: only the display name is available, so this can be computed only for the conversation-name-only strategy. */
    internal fun ofStored(packageName: String, name: String, strategy: ContactIdStrategy = LearnTuning.CONTACT_ID): String? =
        if (strategy == ContactIdStrategy.Title) of(packageName, "", name, strategy)?.id else null

    /**
     * Display name: cleaned like notification text, cut to [LearnTuning.CONTACT_NAME_MAX]. Null when empty; like a new topic name, one that looks like a link, has a long digit run,
     * or fails [SensitiveFilter] is also null (checked on the whole uncut text): a sender whose title is a phone number, or a push with an order number, is not stored as a name.
     * So a sender shown only as a number does not become a contact (one that gives no name on first sight is not recorded).
     */
    fun displayName(title: String): String? {
        val full = withoutUnreadCount(NoticeFilter.clean(title, 1_000))
        if (full.isEmpty()) return null
        val normalized = LearnText.nfkc(full)
        if (LearnText.urlLike(normalized) || LearnText.longDigits(normalized) || LearnText.sensitive(full)) return null
        return conversationName(title).ifEmpty { null }
    }
}
