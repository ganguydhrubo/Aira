package com.ganguydhrubo.aira.proactive

import com.ganguydhrubo.aira.core.proactive.ContactPool
import com.ganguydhrubo.aira.core.proactive.ContactRelation
import com.ganguydhrubo.aira.core.proactive.DigestPool
import com.ganguydhrubo.aira.core.proactive.SpanKind
import com.ganguydhrubo.aira.core.proactive.TopicPool
import kotlinx.coroutines.CancellationException
import com.ganguydhrubo.aira.proactive.LearnRunner.Companion.PURGE_SENSITIVE
import com.ganguydhrubo.aira.proactive.LearnRunner.Companion.MARK_ALL
import com.ganguydhrubo.aira.proactive.LearnRunner.Companion.MARK_TOPIC
import com.ganguydhrubo.aira.proactive.LearnRunner.Companion.MARK_CONTACT
import com.ganguydhrubo.aira.proactive.LearnRunner.Companion.MARK_MERGE
import com.ganguydhrubo.aira.proactive.LearnRunner.Companion.MERGE_INTO
import com.ganguydhrubo.aira.proactive.LearnRunner.Companion.MARK_NOTE
import com.ganguydhrubo.aira.proactive.LearnRunner.Companion.MARK_DAY
import com.ganguydhrubo.aira.proactive.LearnRunner.Companion.MARK_WEEK
import com.ganguydhrubo.aira.proactive.LearnRunner.Companion.MARK_MONTH

// Learning: deleting, editing and merging topics and contacts, clearing, and deletion records
internal fun LearnRunner.deleteTopic(id: String) {
    val p = loadedPool() ?: return
    if (p.delete(id)) {
        // Record first, then save: one that was not saved and the process died is redone when read next time (see [LearnPurges])
        val mark = MARK_TOPIC + id
        purges.topicPurges = purges.topicPurges - mark + mark
        topicPurgesApplied = topicPurgesApplied + mark
        topicsGone(setOf(id))
        save(p)
        dropBroken()
    }
}

/**
 * Merge topic [fromId] into [intoId] (done by the user on the topic page; rules in [TopicPool.merge]): on events and contacts, references to [fromId] now point to [intoId].
 * It does not take the delete path: the merged name does not go into "no longer recorded", and links are not lost.
 *
 * Like delete, record first and then save (see [LearnPurges]), cross off only once saved; one not saved with the process dying is redone in the recorded order when read next time:
 * - Topic side: if not redone, both topics are still in the file. If the user then deletes the merged one (deletes are remembered and redone),
 *   the file has no record of this merge at redo time, so the merged-away one would come back with its evidence, and its name would not be in "no longer recorded".
 * - Contact side: when unreadable now, or changed but not saved, the links in the file still point to the merged-away id; once the topic side is saved,
 *   the next tidy-up would treat those links as pointing at nothing and drop them.
 * The two sides are recorded in one step ([LearnPurges.addToTopicsAndContacts]): if only the topic half were recorded, the contact links would be lost on redo.
 *
 * The marker holds only two ids, and on redo both topics must be in the file. If one is not in the file yet (just digested, not saved), save once first, and if it still cannot be saved do not merge --
 * a merge could not be remembered: once the process dies and the target is not in the file, this merge cannot be redone and the merged-away one comes back. A merge cannot be split; when it cannot be saved, rather not do it.
 *
 * Save contacts first, then topics: if the process dies midway, the contacts are linked to the topic that still exists.
 */
internal fun LearnRunner.mergeTopic(fromId: String, intoId: String) {
    val p = loadedPool() ?: return
    if (p[fromId] == null || p[intoId] == null || fromId == intoId) return
    if ((fromId !in savedTopics || intoId !in savedTopics) && !save(p)) {
        log("learn merge not done: topic not saved")
        return
    }
    if (!p.merge(fromId, intoId)) return
    val mark = MARK_MERGE + fromId + MERGE_INTO + intoId
    purges.addToTopicsAndContacts(mark)
    topicPurgesApplied = topicPurgesApplied + mark
    buffer.remapTopic(fromId, intoId)
    val c = contactPool
    if (c == null) {
        // Contacts not read yet: the moment they are read, do what was remembered (including this one); if unreadable, keep it until readable
        loadedContacts()
    } else {
        c.remapTopic(fromId, intoId)
        contactPurgesApplied = contactPurgesApplied + mark
        saveContacts(c)
    }
    save(p)
}

/** One remembered merge: the merged-away topic id and the id merged into; null if it is not a merge marker or is malformed. */
internal fun LearnRunner.mergeIn(mark: String): Pair<String, String>? {
    if (!mark.startsWith(MARK_MERGE)) return null
    val ids = mark.removePrefix(MARK_MERGE).split(MERGE_INTO)
    return if (ids.size == 2 && ids[0].isNotEmpty() && ids[1].isNotEmpty()) ids[0] to ids[1] else null
}

/**
 * Clear everything: topics and contacts (contacts are not recorded into "no longer recorded"; it is a fresh start). Whichever side cannot be read, delete its whole file:
 * clearing must not do nothing just because it cannot be read (deleting the contact side this way also loses the "no longer recorded" list: cannot be read, so cannot be kept).
 * Readable ones are cleared and saved as usual, and renamed-aside old files are deleted too.
 */
internal fun LearnRunner.clearAll() {
    // Cancel the batch in flight and also clear what is unsent in the buffer: otherwise when the reply comes back it adds back what was just cleared, and the remaining notification text would later be sent to the model
    stopRequest()
    buffer.clear()
    val p = loadedPool()
    val topicsCleared: Boolean
    if (p != null) {
        topicsGone(p.all().map { it.id }.toSet())
        p.clear()
        // Cleared but not saved: the file still has the old data and the next start would read it back. So delete the file
        topicsCleared = save(p) || wipe("topics") { store.wipe() }
    } else {
        topicsCleared = wipe("topics") { store.wipe() }
        pool = TopicPool()
        topicsFlow.value = emptyList()
        topicsBlockedFlow.value = 0
    }
    val c = loadedContacts()
    val contactsCleared: Boolean
    if (c != null) {
        // Save even if memory was already empty: it may be that an earlier delete was not saved and the file still has the old data -- skipping the save here,
        // the remembered pending deletes are crossed off below, and the old contacts would come back at the next start
        c.clear()
        contactsCleared = saveContacts(c) || wipe("contacts") { contactStore.wipe() }
    } else {
        contactsCleared = wipe("contacts") { contactStore.wipe() }
        contactPool = ContactPool()
        contactsFlow.value = ContactsView()
    }
    dropBroken()
    // Cleared and written to disk: no deletion left to redo. One neither saved nor deleted (the file still has the old data): record a "clear all",
    // memory is already empty, crossed off at the next successful save; if the process dies before that, clear accordingly when read next time (see purgeTopics, purgeContacts)
    purges.topicPurges = if (topicsCleared) emptySet() else setOf(MARK_ALL)
    topicPurgesApplied = purges.topicPurges
    purges.contactPurges = if (contactsCleared) emptySet() else setOf(MARK_ALL)
    contactPurgesApplied = purges.contactPurges
    // Also clear raw notification text and the daily message digest (ones that cannot be deleted remember it themselves, see dropJournal, dropDigest)
    dropJournal()
    dropDigest()
    if (host != null) evaluate()
}

/** "Sensitive inference" turned off and deletion chosen: delete topics marked sensitive, and remove the "partner" vote from contacts. A side that could not be read then is remembered and redone once readable. */
internal fun LearnRunner.deleteSensitive() = purge(PURGE_SENSITIVE)

/** Clear what came from one app: its evidence on topics, and its contacts (also not recorded into "no longer recorded"). A side that could not be read then is remembered and redone once readable. */
internal fun LearnRunner.clearApp(packageName: String) = purge(packageName)

/** Delete a contact: the same conversation is not recorded again later. */
internal fun LearnRunner.deleteContact(id: String) {
    loadedContacts()?.let {
        if (it.delete(id)) {
            val mark = MARK_CONTACT + id
            purges.contactPurges = purges.contactPurges + mark
            contactPurgesApplied = contactPurgesApplied + mark
            saveContacts(it)
            dropBroken()
        }
    }
}

/** The user sets the relation; null hands it back to Aira to judge. */
internal fun LearnRunner.setContactRelation(id: String, relation: ContactRelation?) {
    loadedContacts()?.let { if (it.setRelation(id, relation)) saveContacts(it) }
}

/** Allow topics that were deleted to be learned again (all at once). */
internal fun LearnRunner.allowDeletedTopics() {
    loadedPool()?.let { if (it.allowAgain()) save(it) }
}

/** Allow contacts that were deleted to be learned again (all at once). */
internal fun LearnRunner.allowDeletedContacts() {
    loadedContacts()?.let { if (it.allowAgain()) saveContacts(it) }
}

/**
 * [what] is [PURGE_SENSITIVE] or a package name: delete from both sides. Record into [purges] first and then do it, crossing off a side only once it is saved:
 * so ones that could not be read then, or deleted but not saved before the process died, are redone when read next time ([loadedPool], [loadedContacts]).
 * After saving it is no longer remembered, so it is not redone later and does not also delete what was collected after it.
 */
internal fun LearnRunner.purge(what: String) {
    if (what != PURGE_SENSITIVE) {
        // The batch in flight for this app (topic learning, segment digest) is cancelled, and its unsent items in the buffer are removed:
        // otherwise when the reply comes back it adds back the topics and contacts just cleared, and the remaining notification text would later be sent to the model
        if (notesApp == what || buffer.sending().firstOrNull()?.packageName == what) stopRequest()
        buffer.purge { it != what }
        // "Clear what came from this app" also clears its segments in the raw notification text; if the journal cannot be read now, delete the whole thing (do not keep raw text waiting for a later delete).
        // When the switch is off the journal was deleted anyway
        if (on() && digest()) {
            if (loadedJournal() == null) {
                // Delete the whole thing; if it cannot be deleted dropJournal remembers it and redoes it once readable
                dropJournal()
            } else {
                journalRemove(setOf(what))
            }
        }
        // Sentences and digests of every level: still kept when the switch is off, so clear them as well. If unreadable now (keystore briefly unavailable), do not delete the whole thing --
        // it holds monthly digests kept for two years; remember it and redo once readable (see loadedDigest)
        digestRemove(setOf(what), stopRequests = true)
    }
    purges.addToTopicsAndContacts(what)
    // Read only this time: at the moment of reading, what was remembered (including this one) was already done
    val hadTopics = pool != null
    val p = loadedPool()
    if (p != null && hadTopics) purgeTopics(p, setOf(what))
    val hadContacts = contactPool != null
    val c = loadedContacts()
    if (c != null && hadContacts) purgeContacts(c, setOf(what))
    dropBroken()
}

internal fun LearnRunner.purgeTopics(p: TopicPool, what: Set<String>) {
    if (what.isEmpty()) return
    val gone = HashSet<String>()
    // Do in the recorded order (see [LearnPurges]): for one deleted after merging, what is deleted is the merged result, and the names merged into it must go into "no longer recorded" too;
    // if one name was deleted first and later another with the same name was merged into something else, this name counts as merged away. Doing again what was already saved changes nothing:
    // the merged-away or deleted id no longer exists, and the id is never given to another topic
    for (w in what) when {
        w == MARK_ALL -> { gone += p.all().map { it.id }; p.clear() }
        w == PURGE_SENSITIVE -> gone += p.deleteSensitive()
        w.startsWith(MARK_MERGE) -> mergeIn(w)?.let { (from, into) -> p.merge(from, into) }
        w.startsWith(MARK_TOPIC) -> w.removePrefix(MARK_TOPIC).let { if (p.delete(it)) gone += it }
        // Other markers are not the topic pool's business (and must not be cleared as package names)
        w.startsWith(":") -> {}
        else -> gone += p.clearApp(w)
    }
    topicPurgesApplied = topicPurgesApplied + what
    topicsGone(gone)
    save(p)
}

internal fun LearnRunner.purgeContacts(c: ContactPool, what: Set<String>) {
    if (what.isEmpty()) return
    // Do in the recorded order. Remembered merge: links to the merged-away topic are re-pointed to the one merged into
    for (w in what) when {
        w == MARK_ALL -> c.clear()
        w == PURGE_SENSITIVE -> c.deleteSensitive()
        w.startsWith(MARK_MERGE) -> mergeIn(w)?.let { (from, into) -> c.remapTopic(from, into) }
        // Even if it no longer exists, record it into "no longer recorded" (see [ContactPool.forget])
        w.startsWith(MARK_CONTACT) -> c.forget(w.removePrefix(MARK_CONTACT))
        w.startsWith(":") -> {}
        else -> c.clearApp(w)
    }
    contactPurgesApplied = contactPurgesApplied + what
    saveContacts(c)
}

/**
 * On the digest data, delete according to [marks] (package name: remove this app's; marker: that single sentence, that day, that week, that month).
 * Returns how many of them actually deleted something.
 */
internal fun LearnRunner.applyDigestPurges(d: DigestPool, marks: Set<String>): Set<String> = marks.filterTo(HashSet()) { w ->
    when {
        w == MARK_ALL -> d.clear()
        w.startsWith(MARK_NOTE) -> d.delete(w.removePrefix(MARK_NOTE))
        w.startsWith(MARK_DAY) -> w.removePrefix(MARK_DAY).toLongOrNull()?.let(d::deleteDay) ?: false
        w.startsWith(MARK_WEEK) -> w.removePrefix(MARK_WEEK).toLongOrNull()?.let { d.deleteSpan(SpanKind.Week, it) } ?: false
        w.startsWith(MARK_MONTH) -> w.removePrefix(MARK_MONTH).toLongOrNull()?.let { d.deleteSpan(SpanKind.Month, it) } ?: false
        w.startsWith(":") -> false
        else -> d.removePackages { it != w }
    }
}

/**
 * Delete from the digest data (the format of [marks] is in [applyDigestPurges]). What was deleted is recorded into [purges] first and then saved, crossed off only once saved (see [saveDigest]):
 * one not saved with the process dying is redone when read next time ([loadedDigest]). If it cannot be read now, remember the whole thing and redo once readable.
 * Nothing deleted, but some earlier one was not saved: save again. [stopRequests]: if something was deleted, cancel the daily (weekly, monthly) digest in progress.
 */
internal fun LearnRunner.digestRemove(marks: Set<String>, stopRequests: Boolean = false) {
    if (marks.isEmpty()) return
    val pending = purges.digestPurges
    val d = loadedDigest()
    if (d == null) {
        if (!pending.containsAll(marks)) purges.digestPurges = pending + marks
        return
    }
    val done = applyDigestPurges(d, marks)
    if (done.isNotEmpty()) {
        if (stopRequests && (dayInFlight != null || spanInFlight != null)) stopRequest()
        if (!purges.digestPurges.containsAll(done)) purges.digestPurges = purges.digestPurges + done
        digestPurgesApplied = digestPurgesApplied + done
        saveDigest(d)
    } else if (marks.any { it in purges.digestPurges }) {
        saveDigest(d)
    }
}

/** The user deleted something: delete both renamed-aside old files (an unreadable copy may still hold what was just deleted). If it cannot be deleted, only note it. */
internal fun LearnRunner.dropBroken() {
    wipe("topics copies") { store.dropBroken() }
    wipe("contacts copies") { contactStore.dropBroken() }
}

/** Returns true when deleted; if it cannot be deleted, only note it and return false. */
internal inline fun LearnRunner.wipe(what: String, block: () -> Unit): Boolean =
    try {
        block()
        true
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        log("learn could not delete $what: ${e.javaClass.simpleName}")
        false
    }
