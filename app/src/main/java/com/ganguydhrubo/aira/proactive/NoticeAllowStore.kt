package com.ganguydhrubo.aira.proactive

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.*

/**
 * Which apps' notifications the proactive feature reads: a package-name allow list, its own JSON file, replaced atomically as a whole. Default empty: none are read.
 *
 * A file that cannot be read (corrupt, or written by a newer version) counts as empty -- better to read less; but that does not mean the user chose none: [readable] is false then,
 * and elsewhere an empty list must not be used to delete what was already collected (see LearnRunner.poke). When the user next edits the list it is written as usual, and after that it reads fine.
 *
 * When writing fails (storage full and the like) lean toward reading less: removing an app still takes effect in memory (it is not read for the rest of this run), adding an app does not take effect;
 * both honestly report that it was not saved ([setAllowed] returns false), without throwing. A "remove" that was not saved must be redone after restart, see [AllowEdits].
 */
class NoticeAllowStore(private val file: File) {
    /** Whether the list was really read (no file counts as read: it is just empty). */
    @Volatile var readable: Boolean = true
        private set

    private val mutable = MutableStateFlow(load())
    val state: StateFlow<Set<String>> = mutable.asStateFlow()

    fun current(): Set<String> = mutable.value

    /**
     * The in-memory list has fewer than the file (a "remove" was not saved): write again at the next list edit whether or not anything changed.
     * The page uses this to ask the user to choose again -- it keeps prompting as long as it has not been written, regardless of whether the latest change succeeded.
     */
    @Volatile var dirty = false
        private set

    /**
     * Whether to read this app's notifications. Returns whether it is saved now (a list that is already so and matches the file needs no write and counts as saved).
     * When not saved: removals still take effect in memory, additions are not added (an app already in the list is unaffected and still counts as done).
     */
    @Synchronized fun setAllowed(pkg: String, allowed: Boolean): Boolean {
        val now = current()
        val next = if (allowed) now + pkg else now - pkg
        if (next == now && !dirty) return true
        if (persist(next)) return true
        if (!allowed) {
            mutable.value = next
            dirty = true
            return false
        }
        // What was not written is only the pending "remove" of other apps: this app is already in the list, and also in the file
        return next == now
    }

    @Synchronized fun clear(): Boolean {
        if (persist(emptySet())) return true
        mutable.value = emptySet()
        dirty = true
        return false
    }

    /** Write it all; only on success swap the in-memory one. Returns false when it cannot be written (storage full, directory not writable); memory is left untouched. */
    private fun persist(next: Set<String>): Boolean {
        try {
            file.parentFile?.mkdirs()
            val json = buildJsonObject {
                put("version", 1)
                put("allowed", JsonArray(next.sorted().map(::JsonPrimitive)))
            }
            val tmp = File(file.parentFile, file.name + ".tmp")
            // Write to disk first, then swap: after a power cut no empty file is left in place of the original list
            java.io.FileOutputStream(tmp).use { out ->
                out.write(json.toString().toByteArray(Charsets.UTF_8))
                out.fd.sync()
            }
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (e: java.io.IOException) {
            return false
        } catch (e: SecurityException) {
            return false
        }
        readable = true
        dirty = false
        mutable.value = next
        return true
    }

    private fun load(): Set<String> {
        if (!file.exists()) return emptySet()
        return runCatching {
            val o = Json.parseToJsonElement(file.readText()).jsonObject
            require(o["version"]?.jsonPrimitive?.int == 1)
            o.getValue("allowed").jsonArray.map { it.jsonPrimitive.content }.toSet()
        }.getOrElse {
            readable = false
            emptySet()
        }
    }
}

/** Apps the user chose "do not read" but whose list file could not be written (package names only): kept in preferences and honoured first after restart. */
interface AllowRevokes {
    var allowRevoked: Set<String>
}

/**
 * Two steps to edit the list: write the list file; when "do not read" could not be written, record this app in [AllowRevokes].
 * Without recording, it is not read in this run, but the file still holds it, and when the process restarts it is read again, which the user does not know.
 *
 * This record is only best effort: a failed list write mostly means storage is full, and then preferences likely cannot be written either (whether it was written is not known here).
 * The real safety net is the page's "Not saved, please choose again" line -- it stays as long as the list has not been written ([NoticeAllowStore.dirty]).
 */
internal object AllowEdits {
    /** Read this app or not: returns whether the list file was saved (see [NoticeAllowStore.setAllowed]). */
    fun set(store: NoticeAllowStore, revokes: AllowRevokes, pkg: String, allowed: Boolean): Boolean {
        val saved = store.setAllowed(pkg, allowed)
        val pending = revokes.allowRevoked
        val next = when {
            !allowed && !saved -> pending + pkg
            saved -> pending - pkg
            else -> pending
        }
        if (next != pending) revokes.allowRevoked = next
        return saved
    }

    /** At start: "do not read" entries not saved last time are first removed from the in-memory list, then written again; once written they are no longer remembered. Must be called before reading any notification. */
    fun replay(store: NoticeAllowStore, revokes: AllowRevokes) {
        val pending = revokes.allowRevoked
        if (pending.isEmpty()) return
        val left = pending.filterNot { store.setAllowed(it, false) }.toSet()
        if (left != pending) revokes.allowRevoked = left
    }
}
