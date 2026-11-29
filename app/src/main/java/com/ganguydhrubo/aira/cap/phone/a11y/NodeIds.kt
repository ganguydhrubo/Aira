package com.ganguydhrubo.aira.cap.phone.a11y

import android.view.accessibility.AccessibilityNodeInfo
import com.ganguydhrubo.aira.core.cap.phone.PHONE_SNAPSHOT_PREFIX
import com.ganguydhrubo.aira.core.screen.uistate.ElementLocator
import com.ganguydhrubo.aira.core.screen.uistate.UiElement
import java.util.UUID

/** The snapshotId of a phone screen read: the phone prefix plus a random string (the index tells it is the phone's, and it can be told apart from the web's). */
internal fun snapshotId(): String = PHONE_SNAPSHOT_PREFIX + UUID.randomUUID()

/** An element in a snapshot: the [element] handed to the model, the [locator] used to recognise the element, and the directly operable [node]. */
internal class NodeEntry(val element: UiElement, val locator: ElementLocator, val node: AccessibilityNodeInfo)

internal class NodeSnapshot(val id: String, val entries: List<NodeEntry>) {
    val locators: List<ElementLocator> get() = entries.map { it.locator }
}

/**
 * The index registry: every snapshot is renumbered (from @e1), and only the indexes of the most recent few snapshots are recognised.
 * The index of the latest snapshot can be used directly; earlier snapshots are only used to re-locate by the original element's features.
 */
internal class NodeIds(private val keep: Int = 4) {
    sealed interface Lookup {
        class Current(val entry: NodeEntry, val snapshot: NodeSnapshot) : Lookup
        class Old(val entry: NodeEntry, val snapshot: NodeSnapshot) : Lookup
        data object Unknown : Lookup
    }

    private val history = ArrayDeque<NodeSnapshot>()

    @Synchronized
    fun put(snapshot: NodeSnapshot) {
        history.addFirst(snapshot)
        while (history.size > keep) history.removeLast()
    }

    @Synchronized
    fun clear() { history.clear() }

    @Synchronized
    fun current(): NodeSnapshot? = history.firstOrNull()

    @Synchronized
    fun lookup(ref: String, snapshotId: String): Lookup {
        val index = ref.removePrefix("@e").toIntOrNull()?.minus(1) ?: return Lookup.Unknown
        val i = history.indexOfFirst { it.id == snapshotId }
        if (i < 0) return Lookup.Unknown
        val snap = history[i]
        val entry = snap.entries.getOrNull(index) ?: return Lookup.Unknown
        return if (i == 0) Lookup.Current(entry, snap) else Lookup.Old(entry, snap)
    }
}
