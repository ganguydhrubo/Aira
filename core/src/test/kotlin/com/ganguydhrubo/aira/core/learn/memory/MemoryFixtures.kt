package com.ganguydhrubo.aira.core.learn.memory

private var fixtureSeq = 0

internal fun mem(
    content: String,
    kind: MemoryKind = MemoryKind.fact,
    keywords: List<String> = emptyList(),
    status: MemoryStatus = MemoryStatus.active,
    pinned: Boolean = false,
    id: String = "m${++fixtureSeq}",
) = MemoryItem(
    id = id, kind = kind, content = content, keywords = keywords,
    source = MemorySource(type = "manual", atMs = 0L), status = status, pinned = pinned,
    createdAt = 0L, updatedAt = 0L,
)

/** Unrelated filler entries, so the IDF in retrieval is close to real scale. */
internal fun distractors(n: Int) = (1..n).map { mem("unrelated fact number ${it}: the user goes to the gym on day ${it % 7}") }
