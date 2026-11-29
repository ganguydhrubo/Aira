package com.ganguydhrubo.aira.voice

import java.net.URI
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * The protocol of a self-hosted Fun-ASR real-time service (`serve_realtime_ws.py` in the Fun-ASR repository):
 * the text `START` begins one recognition (replying `{"event":"started"}`), after which 16 kHz mono PCM16 binary frames are sent;
 * about every half second the server replies with the full text up to now `{"sentences":[{"text",...}],"partial":"...","is_final":false}`,
 * each one is a whole replacement (`sentences` are the settled sentences, `partial` is the sentence still changing);
 * the text `STOP` finishes: first a final result with `is_final` true, then `{"event":"stopped"}`.
 * When a recognition language is specified, `LANGUAGE:<language name>` is sent first (the server replies `language_set`), then `START`, and the reply confirming the language comes before "started".
 * When one utterance is long (no pause in between, and VAD has not cut the sentence yet) the server decodes `partial` from only the latest 15 seconds (`--partial-window-sec`),
 * so the earlier words fall out of `partial` and are put into `sentences` as a whole only after the utterance is finished. So when the window moves on
 * (`partial_start_ms` grows while `sentences` does not change), the successive `partial` pieces are joined here into the full text up to now ([PartialStitch]):
 * the words kept are treated as settled and attached after the sentences; when the server puts this utterance into `sentences` (or gives the final result) they are dropped. Only the server's final result is used.
 * Each hold-to-talk uses a new connection, and it is not reused.
 *
 * This set of messages is not limited to Fun-ASR models: for other models (such as Qwen3-ASR) put a service that speaks this set of messages in front and fill it into the same field to use it; no distinction is made here.
 */
internal class FunAsrProtocol(private val language: AsrLanguage = AsrLanguage.Auto) : LiveAsrProtocol {
    private var final: String? = null
    private var lockedCount = 0
    /** The words of the current utterance (not yet put into `sentences`) up to now. */
    private val stitch = PartialStitch()

    override fun opening() = listOfNotNull(language.takeIf { it != AsrLanguage.Auto }?.let { "LANGUAGE:${it.funAsrName}" }, "START")
    override fun closing() = listOf("STOP")

    override fun read(message: String): LiveAsrUpdate {
        val root = Json.parseToJsonElement(message).jsonObject
        when (root["event"]?.jsonPrimitive?.contentOrNull) {
            "started" -> return LiveAsrUpdate.Started
            // When no audio was sent the server gives no final result and replies stopped directly: treated as not understood
            "stopped" -> return LiveAsrUpdate.Ended(final ?: "")
            null -> Unit
            else -> return LiveAsrUpdate.None // confirmations such as hotwords_set and language_set
        }
        val sentences = (root["sentences"] as? JsonArray).orEmpty()
            .mapNotNull { (it as? JsonObject)?.get("text")?.jsonPrimitive?.contentOrNull?.trim() }
        val stable = joinAsr(sentences)
        if (root["is_final"]?.jsonPrimitive?.booleanOrNull == true) {
            final = stable
            return LiveAsrUpdate.Text(stable, "")
        }
        val partial = root["partial"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (sentences.size != lockedCount) {
            // This utterance has been put into sentences as a whole: the words kept are carried by it; the next partial is a new utterance and is not aligned with this one
            lockedCount = sentences.size
            stitch.reset()
        }
        stitch.feed(
            partial,
            root["partial_start_ms"]?.jsonPrimitive?.contentOrNull?.toLongOrNull(),
            root["duration_ms"]?.jsonPrimitive?.contentOrNull?.toLongOrNull(),
        )
        return LiveAsrUpdate.Text(joinAsr(listOf(stable, stitch.carried)), if (partial.isEmpty()) "" else stitch.tail)
    }

    companion object {
        /** How to deploy a self-hosted service (the Fun-ASR-Nano real-time service, Qwen3-ASR + vLLM) is written in this document; the "Deployment guide" on the settings page opens it. */
        const val DEPLOY_GUIDE = "https://github.com/ganguydhrubo/Aira/blob/main/docs/features.md"

        /** The server's default port. */
        const val DEFAULT_PORT = 10095

        /** Cards and diagnostics show only the host and port, not the path and parameters. */
        fun hostOf(url: String): String = runCatching { URI(url).let { u -> u.host + if (u.port > 0) ":${u.port}" else "" } }.getOrDefault(url)

        /**
         * Normalises the service address the user filled in into a ws(s) address: with no protocol it counts as ws, http(s) becomes ws(s), and when no port is written [DEFAULT_PORT] is added;
         * an invalid address (no host, wrong protocol, carrying a username and password) returns null.
         */
        fun normalize(input: String): String? {
            val raw = input.trim()
            if (raw.isEmpty() || raw.any(Char::isWhitespace)) return null
            val withScheme = if ("://" in raw) raw else "ws://$raw"
            val uri = runCatching { URI(withScheme) }.getOrNull() ?: return null
            val scheme = when (uri.scheme?.lowercase()) {
                "ws", "http" -> "ws"
                "wss", "https" -> "wss"
                else -> return null
            }
            val host = uri.host ?: return null
            if (uri.userInfo != null) return null
            val port = if (uri.port > 0) uri.port else if (scheme == "ws" && "://" !in raw) DEFAULT_PORT else -1
            val hostPart = if (':' in host && !host.startsWith("[")) "[$host]" else host
            val path = uri.rawPath.orEmpty().trimEnd('/')
            val query = uri.rawQuery?.let { "?$it" }.orEmpty()
            return "$scheme://$hostPart${if (port > 0) ":$port" else ""}$path$query"
        }
    }
}
