package com.ganguydhrubo.aira.core.learn.memory

import kotlinx.serialization.Serializable

@Suppress("EnumEntryName")
enum class MemoryKind { fact, preference, procedure }

/** Only procedures can be pending (awaiting user approval). */
@Suppress("EnumEntryName")
enum class MemoryStatus { active, pending }

/**
 * [type]: `user_said` (carries the user's exact words [quote]), `manual` (typed by the user in settings), or `inferred` - the user asked Aira to remember, but the content was
 * summarised by Aira itself (it contains specific values the user never said); here [quote] is the sentence in which the user made the request, not the source of the content. This only exists when the user turned on
 * "let Aira summarise things to remember" (see [MemoryStore.inferenceAllowed]); it is marked as not said by the user when handed to tasks and the UI.
 */
@Serializable
data class MemorySource(
    val type: String,
    val quote: String? = null,
    val conversationId: String? = null,
    val atMs: Long,
    val channel: String? = null,
)

/** [replaces]: the old content replaced by this update, only one version kept (shown in the UI as "Previously: ..."). */
@Serializable
data class MemoryItem(
    val id: String,
    val kind: MemoryKind,
    val content: String,
    val keywords: List<String>,
    val source: MemorySource,
    val status: MemoryStatus,
    val pinned: Boolean = false,
    val createdAt: Long,
    val updatedAt: Long,
    val lastUsedAt: Long? = null,
    val useCount: Int = 0,
    val replaces: String? = null,
)
