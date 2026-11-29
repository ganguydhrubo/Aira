package com.ganguydhrubo.aira.core.agent

import com.ganguydhrubo.aira.core.model.Message
import com.ganguydhrubo.aira.core.model.Part

/** Strip the runtime state appended to the end of each step from one request, to look at tool results and hints by the old position. */
internal fun List<Message>.withoutRuntime(): List<Message> = map(ContextBuilder::withoutRuntimeState).filter { it.parts.isNotEmpty() }

/** The text of a message (without the runtime state): context has its shell removed leaving only the body, and the rest as it is. */
internal fun Message.plainText(): String = ContextBuilder.withoutRuntimeState(this).let { m ->
    ContextBuilder.bodyOf(m) ?: m.parts.filterIsInstance<Part.Text>().joinToString("") { it.text }
}

/** The body of a kind of context, in order of appearance. */
internal fun List<Message>.contextBodies(vararg kinds: ContextKind): List<String> =
    withoutRuntime().filter { ContextBuilder.kindOf(it) in kinds }.mapNotNull { ContextBuilder.bodyOf(it) }

/** The runtime state body in the request, in order of appearance. */
internal fun List<Message>.runtimeStates(): List<String> = flatMap { it.parts }.filterIsInstance<Part.Text>()
    .filter { ContextBuilder.kindOf(it.text) == ContextKind.RuntimeState }
    .map { ContextBuilder.bodyOf(com.ganguydhrubo.aira.core.model.Message(com.ganguydhrubo.aira.core.model.Role.User, listOf(it), com.ganguydhrubo.aira.core.model.Author.Aira))!! }
