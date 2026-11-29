package com.ganguydhrubo.aira.core.model.chatgpt.check

import com.ganguydhrubo.aira.core.model.chatgpt.ChatGptAuth
import com.ganguydhrubo.aira.core.model.chatgpt.ChatGptSession
import com.ganguydhrubo.aira.core.model.chatgpt.ChatGptTokens
import com.ganguydhrubo.aira.core.model.chatgpt.SignInException
import com.ganguydhrubo.aira.core.model.chatgpt.SignInFailure
import com.ganguydhrubo.aira.core.model.chatgpt.signInWithChatGpt
import com.ganguydhrubo.aira.core.model.Author
import com.ganguydhrubo.aira.core.model.Capabilities
import com.ganguydhrubo.aira.core.model.ListedModel
import com.ganguydhrubo.aira.core.model.Message
import com.ganguydhrubo.aira.core.model.ModelCatalog
import com.ganguydhrubo.aira.core.model.ModelError
import com.ganguydhrubo.aira.core.model.ModelListResult
import com.ganguydhrubo.aira.core.model.ModelReply
import com.ganguydhrubo.aira.core.model.Part
import com.ganguydhrubo.aira.core.model.ResponsesModel
import com.ganguydhrubo.aira.core.model.Role
import com.ganguydhrubo.aira.core.model.ToolSpec
import com.ganguydhrubo.aira.core.model.Usage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import java.time.OffsetDateTime
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

/**
 * Walks the whole "Sign in with ChatGPT" path on the desktop: it uses the same sign-in, model listing and Responses code as the app, against the real OpenAI service,
 * so the server side can be confirmed fine before going to the phone. See docs/dev/chatgpt-signin-check.md for usage.
 *
 * The local identity and the registered client_id are stored in ~/.aira-dev/chatgpt-check/ (directory 0700) and reused across runs, as in the app.
 * Tokens, authorization codes and ID tokens are never printed; by default they stay in memory only, and `--keep` writes them to session.json (0600) in the same directory.
 *
 * Arguments: `--timeout=<seconds>` how long to wait for the callback (default 300); `--model=<slug>` picks the model; `--keep` saves the sign-in.
 */
fun main(args: Array<String>) {
    val opts = args.associate { a -> a.removePrefix("--").let { it.substringBefore('=') to it.substringAfter('=', "") } }
    val timeoutSec = opts["timeout"]?.toLongOrNull()?.takeIf { it > 0 } ?: 300L
    val ok = runBlocking { Check(timeoutSec, opts["model"]?.takeIf { it.isNotBlank() }, "keep" in opts).run() }
    exitProcess(if (ok) 0 else 1)
}

private class Check(private val timeoutSec: Long, private val modelArg: String?, private val keep: Boolean) {
    private val dir = File(System.getProperty("user.home"), ".aira-dev/chatgpt-check")
    private val hostFile = File(dir, "host.json")
    private val sessionFile = File(dir, "session.json")
    private val json = Json { ignoreUnknownKeys = true }
    private val http = OkHttpClient.Builder().readTimeout(120, TimeUnit.SECONDS).build()
    private val auth = ChatGptAuth(http)
    private val results = mutableListOf<Pair<String, Boolean>>()

    suspend fun run(): Boolean {
        println("== Aira: Sign in with ChatGPT - desktop check ==")
        println("Working directory: ${dir.absolutePath} (tokens are not printed; ${if (keep) "--keep: sign-in is saved at the end" else "tokens are not saved by default"})")
        prepareDir()
        val (hostId, savedClient) = registration()
        println("Local identity: ${if (savedClient == null) "first run, a new client will be registered" else "reusing the registered client"}")

        var session = signIn(hostId, savedClient) ?: return summary()
        val tokens = ChatGptTokens(auth, { session }, { session = it })

        val model = listModels(session.accessToken)
        if (model != null) {
            val caps = Capabilities(
                toolCalls = true, vision = model.vision ?: false,
                contextTokens = model.contextTokens ?: 128_000, reasoning = model.reasoning ?: false,
            )
            val responses = ResponsesModel(ChatGptAuth.API_BASE, tokens, model.id, caps, http, chatGptPlan = true)
            simpleCall(responses)
            toolRoundTrip(responses)
        }
        refresh(tokens) { session }
        if (keep) save(session)
        return summary()
    }

    // ---------- 1. Local identity ----------

    private fun prepareDir() {
        dir.mkdirs()
        runCatching { Files.setPosixFilePermissions(dir.toPath(), PosixFilePermissions.fromString("rwx------")) }
    }

    private fun registration(): Pair<String, String?> {
        val saved = runCatching { json.parseToJsonElement(hostFile.readText()).jsonObject }.getOrNull()
        val host = saved?.get("hostId")?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }
        val client = saved?.get("clientId")?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }
        if (host != null) return host to client
        val fresh = ChatGptAuth.newHostId()
        writePrivate(hostFile, buildJsonObject { put("hostId", fresh) }.toString())
        return fresh to null
    }

    private fun rememberClient(hostId: String, clientId: String) {
        writePrivate(hostFile, buildJsonObject { put("hostId", hostId); put("clientId", clientId) }.toString())
        step("Register client (client_id saved to ${hostFile.name})", true)
    }

    // ---------- 2-3. Sign in ----------

    private suspend fun signIn(hostId: String, clientId: String?): ChatGptSession? {
        // Use only the last email as a sign-in hint; no ID token is sent, so the printed authorization address contains no token
        val previous = if (sessionFile.isFile) ChatGptSession.fromJson(sessionFile.readText())?.signedOut() else null
        return try {
            val s = signInWithChatGpt(
                auth, hostId, clientId, previous,
                openBrowser = { url -> openBrowser(url) },
                onRegistered = { rememberClient(hostId, it) },
                page = ::callbackPage,
                timeoutMs = timeoutSec * 1000,
            )
            step("Callback received (state check passed)", true)
            step("Exchange authorization code for tokens", true)
            step("Verify ID token (signature, issuer, audience, expiry, nonce)", true)
            step("Granted ${ChatGptAuth.PLAN_SCOPE}", true)
            println("    Granted scopes: ${s.scopes.joinToString(" ")}")
            println("    Account: ${s.email.ifEmpty { "(no email in the ID token)" }}")
            println("    Access token lifetime: about ${(s.expiresAtMs - System.currentTimeMillis()) / 1000} s; refresh token: ${if (s.refreshToken.isNotEmpty()) "yes" else "no"}")
            s
        } catch (e: CancellationException) {
            throw e
        } catch (e: SignInException) {
            step(signInStep(e.reason), false, explain(e))
            null
        } catch (e: Exception) {
            step("Sign in", false, "${e::class.simpleName}: ${e.message}")
            null
        }
    }

    private fun openBrowser(url: String) {
        println("Authorization address (without tokens):")
        println("    $url")
        val opened = runCatching {
            System.getProperty("os.name").lowercase().contains("mac") &&
                ProcessBuilder("open", url).inheritIO().start().waitFor(10, TimeUnit.SECONDS)
        }.getOrDefault(false)
        step(if (opened) "Authorization page opened in the default browser" else "Could not open the browser automatically; copy the address above and open it manually", opened, null, record = false)
        println("Waiting for the callback... (up to $timeoutSec s; Ctrl+C to give up)")
    }

    private fun callbackPage(failure: SignInException?): String {
        val text = if (failure != null) "Sign-in did not succeed (${failure.reason}); go back to the terminal for the reason." else "Sign-in complete. You can close this page and go back to the terminal for the result."
        return "<!doctype html><html><head><meta charset=\"utf-8\"><title>Aira</title></head>" +
            "<body style=\"font-family:system-ui;margin:3em\"><p>$text</p></body></html>"
    }

    private fun signInStep(r: SignInFailure): String = when (r) {
        SignInFailure.Denied, SignInFailure.StateMismatch, SignInFailure.ClientMismatch, SignInFailure.NoClientId -> "Check callback"
        SignInFailure.TimedOut -> "Wait for callback"
        SignInFailure.Exchange, SignInFailure.CodeExpired, SignInFailure.Region, SignInFailure.Blocked -> "Exchange authorization code for tokens"
        SignInFailure.IdToken -> "Verify ID token"
        SignInFailure.NoPlanScope -> "Grant ${ChatGptAuth.PLAN_SCOPE}"
        SignInFailure.Network -> "Connect to the OpenAI sign-in service"
    }

    // ---------- 4. List models ----------

    private suspend fun listModels(accessToken: String): ListedModel? {
        val listed = when (val r = ModelCatalog(http).openAiCompat(ChatGptAuth.API_BASE, accessToken)) {
            is ModelListResult.Ok -> r.models
            is ModelListResult.Failed -> {
                step("List models (GET /v1/models)", false, r.message)
                return null
            }
        }
        step("List models (GET /v1/models): ${listed.size}", listed.isNotEmpty(), if (listed.isEmpty()) "The list is empty" else null)
        listed.forEach { m ->
            val flags = listOfNotNull(
                m.contextTokens?.let { "context $it" }, m.vision?.let { if (it) "vision" else "no vision" },
                m.reasoning?.takeIf { it }?.let { "reasoning" }, m.toolCalls?.let { if (it) "tools" else "no tools" },
            )
            println("    ${m.id}${m.displayName.takeIf { it.isNotEmpty() && it != m.id }?.let { "  \"$it\"" }.orEmpty()}" +
                if (flags.isEmpty()) "" else "  (${flags.joinToString(",")})")
        }
        val chosen = if (modelArg != null) {
            listed.firstOrNull { it.id == modelArg } ?: ListedModel(modelArg).also { println("    Note: --model=$modelArg is not in the list, trying it anyway") }
        } else {
            // Prefer a reasoning model: the tool-call step also needs to verify replay of encrypted thinking
            listed.firstOrNull { it.usable && it.reasoning == true && it.toolCalls != false } ?: listed.firstOrNull { it.usable }
        }
        chosen?.let { println("    Using model: ${it.id}") }
        return chosen
    }

    // ---------- 5. One simple call ----------

    private suspend fun simpleCall(model: ResponsesModel) {
        val name = "Responses call"
        try {
            val reply = model.complete("", listOf(Message(Role.User, listOf(Part.Text("Reply with the single word: pong")), Author.User)), emptyList())
            val text = reply.text()
            step(name, text.isNotBlank(), if (text.isBlank()) "The answer is empty" else null)
            println("    Answer: ${text.trim().take(200)}")
            println("    ${usage(reply.usage)}")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            step(name, false, explain(e))
        }
    }

    // ---------- 6. Tool-call round trip ----------

    private suspend fun toolRoundTrip(model: ResponsesModel) {
        val tool = ToolSpec(
            "get_time", "Returns the current local time as an ISO-8601 string.",
            """{"type":"object","properties":{},"additionalProperties":false}""",
        )
        val system = "You can call tools. When asked for the time, call get_time, then answer with the time it returned."
        val history = mutableListOf(Message(Role.User, listOf(Part.Text("What time is it now? Use the get_time tool.")), Author.User))
        try {
            val first = model.complete(system, history, listOf(tool))
            val call = first.parts.filterIsInstance<Part.ToolCall>().firstOrNull()
            if (call == null) {
                step("Tool call: model calls get_time", false, "The model did not call the tool and answered directly: ${first.text().take(120)}")
                return
            }
            step("Tool call: model called ${call.name} (arguments ${call.argsJson.take(80)})", call.name == tool.name)
            println("    Encrypted thinking: ${if (call.opaque != null) "present, replayed unchanged in the next round (store:false)" else "none (the model gave none or is not a reasoning model)"}")
            println("    ${usage(first.usage)}")
            val now = OffsetDateTime.now().withNano(0).toString()
            history += Message(Role.Assistant, first.parts, Author.Aira)
            history += Message(Role.Tool, listOf(Part.ToolResult(call.id, """{"time":"$now"}""", isError = false)), Author.Aira)
            val second = model.complete(system, history, listOf(tool))
            val text = second.text()
            val more = second.parts.any { it is Part.ToolCall }
            step("Tool call: answer after receiving function_call_output", text.isNotBlank() && !more,
                when { more -> "The model called a tool again"; text.isBlank() -> "The answer is empty"; else -> null })
            println("    Answer: ${text.trim().take(300)}")
            println("    ${usage(second.usage)}")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            step("Tool call round trip", false, explain(e))
        }
    }

    // ---------- 7. Exchange for a new token ----------

    private suspend fun refresh(tokens: ChatGptTokens, current: () -> ChatGptSession) {
        val before = current()
        try {
            tokens.get(fresh = true)
            val after = current()
            step("Exchange the refresh token for a new token", true)
            println("    Access token ${if (after.accessToken != before.accessToken) "updated" else "unchanged"}; " +
                "refresh token ${if (after.refreshToken != before.refreshToken) "rotated" else "unchanged"}; " +
                "new lifetime about ${(after.expiresAtMs - System.currentTimeMillis()) / 1000} s")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            step("Exchange the refresh token for a new token", false, explain(e))
        }
    }

    private fun save(session: ChatGptSession) {
        writePrivate(sessionFile, session.toJson())
        println("Sign-in saved to ${sessionFile.absolutePath} (0600)")
    }

    // ---------- Output ----------

    private fun step(name: String, ok: Boolean, why: String? = null, record: Boolean = true) {
        println("${if (ok) "✓" else "✗"} $name")
        if (!ok && why != null) println("    Reason: $why")
        if (record) results += name to ok
    }

    private fun summary(): Boolean {
        val failed = results.filterNot { it.second }
        println()
        println("== Summary: ${results.size - failed.size}/${results.size} steps passed ==")
        failed.forEach { println("✗ ${it.first}") }
        return failed.isEmpty() && results.isNotEmpty()
    }

    private fun ModelReply.text() = parts.filterIsInstance<Part.Text>().joinToString("") { it.text }

    private fun usage(u: Usage?) = u?.let { "Usage: input ${it.inputTokens} (cached ${it.cachedInputTokens}), output ${it.outputTokens}" } ?: "Usage: not given by the server"

    private fun writePrivate(f: File, text: String) {
        val tmp = File(f.parentFile, f.name + ".tmp")
        tmp.writeText(text)
        runCatching { Files.setPosixFilePermissions(tmp.toPath(), PosixFilePermissions.fromString("rw-------")) }
        if (!tmp.renameTo(f)) {
            f.writeText(text)
            tmp.delete()
        }
    }
}

/** Explains known errors in plain words. */
private fun explain(e: Throwable): String = when (e) {
    is SignInException -> when (e.reason) {
        SignInFailure.Denied -> "The authorization page returned an error (${e.message?.substringAfter(": ", "")}): " +
            "access_denied means Cancel was clicked on the authorization page; if the page says \"the required permission is not available\", the account is not Plus or Pro and cannot share its plan quota with other apps"
        SignInFailure.StateMismatch -> "The state in the callback does not match this request (not the callback of this sign-in)"
        SignInFailure.ClientMismatch -> "The client_id in the callback does not match the saved one: delete clientId from ~/.aira-dev/chatgpt-check/host.json and start over"
        SignInFailure.NoClientId -> "First registration, but the callback gave no client_id"
        SignInFailure.TimedOut -> "Timed out waiting for the callback: sign-in was not completed in the browser, or the callback did not reach 127.0.0.1"
        SignInFailure.Exchange -> "Token exchange was rejected (${e.message?.substringAfter(": ", "")}): redirect_uri or PKCE mismatch, or another reason"
        SignInFailure.CodeExpired -> "Token exchange was rejected (${e.message?.substringAfter(": ", "")}): the authorization code expired, was already used, or does not match this one"
        SignInFailure.Region -> "Token exchange was rejected (${e.message?.substringAfter(": ", "")}): the region of the current network is not supported"
        SignInFailure.Blocked -> "Token exchange was rejected (${e.message?.substringAfter(": ", "")}): a web page was returned instead of JSON, the request was blocked by protection"
        SignInFailure.IdToken -> "The ID token failed validation (${e.message?.substringAfter(": ", "")})"
        SignInFailure.NoPlanScope -> "${ChatGptAuth.PLAN_SCOPE} was not granted: this account's plan cannot use its quota in other apps (Plus or Pro is needed), or it was not ticked during authorization"
        SignInFailure.Network -> "Cannot reach the OpenAI sign-in service (${e.message?.substringAfter(": ", "")})"
    }
    is ModelError.ChatGptNotEligible -> "subscription_sharing_user_not_eligible: this account cannot use ChatGPT quota in other apps (plan, region or account policy does not allow it)" +
        e.detail.takeIf { it.isNotEmpty() }?.let { "; the server said: $it" }.orEmpty()
    is ModelError.ChatGptLimitReached -> "usage_limit_exceeded: the ChatGPT plan's quota for other apps has reached its limit, try again after it recovers (usage at ${ChatGptAuth.USAGE_URL})"
    is ModelError.SignInExpired -> "The refresh token can no longer be used (revoked, expired or reused), sign in again"
    is ModelError.Auth -> "The token was rejected or the client configuration is wrong (401/403, client_id not recognised)"
    is ModelError.ModelNotFound -> "model_not_found: this account cannot use this model, pick another (--model=...)"
    is ModelError.ContextTooLong -> "context_length_exceeded"
    is ModelError.Network -> "Network connection failed: ${e.cause?.message.orEmpty()}"
    is ModelError.Server -> "Server error (HTTP ${e.status}), try again later"
    is ModelError.BadResponse -> if (e.message.orEmpty().contains("does not support this request item")) {
        "unsupported_capability: ${e.message?.substringAfter("does not support this request item: ")?.let { "request item `$it` is not supported" }}"
    } else e.message.orEmpty()
    else -> "${e::class.simpleName}: ${e.message}"
}
