package com.ganguydhrubo.aira.files.ui

import com.ganguydhrubo.aira.chat.FileSource
import com.ganguydhrubo.aira.chat.SharedFile

/** File library multi-select: the key is decided only by the source identity, so it still matches after the index is refreshed. */
internal object LibrarySelection {
    fun inputKey(conversationId: String, path: String): String = "in:$conversationId:$path"

    /** An output with a URI is merged by URI; one with no URI can only be told apart by its source position. */
    fun outputKey(file: SharedFile, source: FileSource): String =
        if (file.uri.isNotBlank()) "out:uri:${file.uri}"
        else "out:src:${source.conversationId}:${source.turnIndex}:${source.runId}:${source.steerIndex}:${file.savedAs}:${file.size}"

    fun toggle(selected: Set<String>, key: String): Set<String> =
        if (key in selected) selected - key else selected + key

    /** Select all acts only on the rows currently filtered out; when all those rows are selected it deselects them. */
    fun toggleAll(selected: Set<String>, visible: List<String>): Set<String> {
        val keys = visible.toSet()
        return if (keys.isNotEmpty() && keys.all { it in selected }) selected - keys else selected + keys
    }

    /** After a refresh, drop rows that no longer exist. */
    fun prune(selected: Collection<String>, valid: Collection<String>): Set<String> {
        val keys = valid.toSet()
        return selected.filterTo(mutableSetOf()) { it in keys }
    }
}
