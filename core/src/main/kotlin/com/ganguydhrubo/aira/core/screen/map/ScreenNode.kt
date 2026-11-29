package com.ganguydhrubo.aira.core.screen.map

import java.security.MessageDigest
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Where an action took the graph: changed screen / same screen with changed state / no change / jumped to another app / unknown. */
enum class TransitionEffect { NAVIGATED, STATE_CHANGED, NONE, LEFT_APP, UNKNOWN }

/**
 * One tap-navigation edge: on a screen tap [action] (target element [target]) -> reach screen [to].
 * [count] how many times it went through, [offTrack] how many times the tap did not reach the expected one. The same edge is deduplicated by [key].
 */
@Serializable
data class Transition(
    val action: String,
    val target: String?,
    val effect: TransitionEffect,
    val to: String?,
    val count: Int = 0,
    val offTrack: Int = 0,
) {
    /** Dedup key: the same (action, target, effect, destination screen) is one edge, with the count / off-track counted separately. */
    fun key(): String = "$action\u0000${target ?: ""}\u0000${effect.name}\u0000${to ?: ""}"
}

/**
 * One structural page (screen). Its identity is self-described by the skeleton anchors [anchors]; the name/level fields are left empty in this version, for labelling later.
 * The key of [transitions] is [Transition.key], and the value is that edge.
 */
@Serializable
data class ScreenNode(
    val id: String,
    val app: String,
    val name: String = "",
    val anchors: Map<String, Int> = emptyMap(),
    val levels: Map<String, Int> = emptyMap(),
    val transitions: Map<String, Transition> = emptyMap(),
    val visits: Int = 0,
    val status: String = "provisional",
)

/** Deterministic screen id: the same (app, skeleton signature) always gives the same id, and the whole graph can be rebuilt byte-identically. */
object ScreenId {
    fun of(app: String, signature: String): String {
        val bytes = MessageDigest.getInstance("SHA-256")
            .digest((app + "\u0000" + signature).toByteArray(Charsets.UTF_8))
        return bytes.take(8).joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    /** Skeleton anchor signature: the stable skeleton texts deduplicated, sorted and joined. Graph building and the self-check use the same rule. */
    fun signature(texts: List<String>): String = texts.distinct().sorted().joinToString("\u0000")
}

object ScreenNodeCodec {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    fun encode(n: ScreenNode): String = json.encodeToString(ScreenNode.serializer(), n)
    fun decode(s: String): ScreenNode = json.decodeFromString(ScreenNode.serializer(), s)
}
