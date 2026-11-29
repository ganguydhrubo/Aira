package com.ganguydhrubo.aira.core.model

import com.ganguydhrubo.aira.core.net.ProxyFailure

sealed class ModelError(message: String, cause: Throwable? = null) : Exception(message, cause) {
    class Auth : ModelError("The API key is invalid or has no permission")
    /**
     * The request header value contains characters OkHttp rejects (line breaks, other control characters, non-ASCII). Thrown before calling `header()`,
     * so that [IllegalArgumentException] when building the Request cannot bring the process down. The message does not carry the header's original text, so the key is not written to logs.
     * [header] is only the header's name.
     */
    class IllegalHeader(val header: String) : ModelError("The request header contains characters that cannot be used")
    class QuotaExceeded : ModelError("Quota used up")
    /** The reported usage of this task has reached its budget; no wrap-up or retry request is made any more. */
    class TaskBudgetExceeded(val limit: Long, val used: Long) : ModelError("This task's token budget is used up")
    /** The usage reported locally for this provider today has reached its budget; [providerName] is only used to tell the user which provider. */
    class DailyBudgetExceeded(
        val providerName: String, val limit: Long, val used: Long, val providerId: String? = null,
    ) : ModelError("The provider's token budget for today is used up")
    /**
     * The reported usage of the proactive features today (local calendar day, all providers together) has reached their own budget; no request is made.
     * When [byCalls] is true the limit reached is the number of requests, and [limit] and [used] are counts; otherwise they are tokens.
     * Only appears in background calls of proactive features; the caller should stop quietly and not report it as a failure of a user task. See [com.ganguydhrubo.aira.core.model.usage.ProactiveBudget].
     */
    class ProactiveBudgetExceeded(val limit: Long, val used: Long, val byCalls: Boolean = false) : ModelError("The proactive features' budget for today is used up")
    class RateLimited(val retryAfterMs: Long?) : ModelError("Too many requests, please try again later")
    class ContextTooLong : ModelError("The conversation exceeds the model's context length")
    /**
     * The provider does not have this model (or the address is wrong and the requested endpoint does not exist); [model] is the requested model name, empty when unknown.
     * [detail] is the server's own words from its JSON error (shortened), empty if none: gateways and relay services also use 404 for other cases (for example all of their upstream models being unavailable at the moment),
     * and only the original words tell which case it is.
     */
    class ModelNotFound(val model: String = "", val detail: String = "") :
        ModelError(if (model.isEmpty()) "Model not found" else "Model \"$model\" not found")
    /**
     * The provider has this model but this account cannot use it (not activated, no permission, not purchased); [detail] is the server's own words (shortened), empty if none.
     * Only switching to another model or activating it in the provider's console helps; retrying does not. See [ModelAccessErrors].
     */
    class ModelNotAvailable(val model: String = "", val detail: String = "") :
        ModelError(if (model.isEmpty()) "This account cannot use the model (not activated or no permission)" else "This account cannot use model \"$model\" (not activated or no permission)")
    /** The server says plainly that this model does not support tool calls (a request with tools was rejected). Aira works through tools, so it cannot be the main model. */
    class ToolsUnsupported(val model: String = "") :
        ModelError(if (model.isEmpty()) "The model does not support tool calls" else "Model \"$model\" does not support tool calls")
    class Network(cause: Throwable? = null) : ModelError("Network connection failed", cause)
    /**
     * An error in the proxy part when going through a network proxy (cannot reach the proxy, or the proxy rejected the username and password), not a problem of the provider. See [com.ganguydhrubo.aira.core.net.NetProxy].
     */
    class Proxy(val failure: ProxyFailure, cause: Throwable? = null) : ModelError(
        when (failure) {
            ProxyFailure.Unreachable -> "Cannot reach the network proxy"
            ProxyFailure.AuthFailed -> "The network proxy rejected the username or password"
        },
        cause,
    )
    /**
     * The connection closed before the streamed reply was finished (no end marker and no finish reason): most likely a gateway or proxy on the way timed out while idle, or the network switched and cut the connection.
     * The reply is incomplete and unusable; resending the same request usually fixes it, and it has nothing to do with the endpoint configuration.
     */
    class StreamCut : ModelError("The reply was cut off before it finished and the connection was dropped")
    /** [detail] keeps the provider's error words: classification puts it under Server and switches, while the words are shown in diagnostic cases such as connection probes (MK-1 batch 2). */
    class Server(val status: Int, val detail: String? = null) : ModelError(
        "Model service error (HTTP $status)" + (detail?.takeIf { it.isNotBlank() }?.let { ": " + it.take(200) } ?: ""),
    )
    class ContentRefused : ModelError("The model refused to process this content")
    /** The server explicitly rejects the thinking-effort parameter: keep the server's own words and guide the user to change the level; it must not be misreported as an address or endpoint error. */
    class ReasoningEffortRejected(val detail: String) : ModelError("The model does not accept the chosen thinking effort")
    class ServiceTierRejected(val detail: String) : ModelError("OpenAI does not accept the chosen response speed")
    /** The quota the ChatGPT plan gives to other apps has reached its limit: do not retry, wait for the quota to recover or change the model. */
    class ChatGptLimitReached : ModelError("ChatGPT quota used up")
    /** This ChatGPT account cannot use its plan quota in other apps (plan mismatch, region or account policy does not allow it): do not retry. */
    class ChatGptNotEligible(val detail: String = "") :
        ModelError(if (detail.isEmpty()) "This account cannot use ChatGPT quota in other apps" else "This account cannot use ChatGPT quota in other apps: $detail")
    /** The sign-in is no longer valid (the exchange for a new token was rejected, or the user disconnected this app in their account); sign in again is needed. [account] is whose sign-in it is (the name shown in the UI). */
    class SignInExpired(val account: String = "ChatGPT") : ModelError("Sign-in has expired, please sign in again")
    /**
     * The account-signed-in interface (such as xAI) returned HTTP 403: the sign-in succeeded, but this subscription tier cannot call this interface. Do not retry;
     * using this provider's API key is the way. [account] is which provider, [detail] is the server's own words (shortened), empty if none.
     */
    class AccountPlanNotAllowed(val account: String, val detail: String = "") :
        ModelError("Your ${account} subscription tier cannot use this interface")
    class BadResponse(detail: String = "", cause: Throwable? = null) :
        ModelError(if (detail.isEmpty()) "The model returned content that cannot be parsed" else "The model returned content that cannot be parsed: $detail", cause)
    /**
     * The whole main-model chain was tried and every model failed (MK-1 batch 2): [primary] is the main model's original error, and the failure wording follows it;
     * [entries] records each model (name, the error it hit) in the order tried, with the main model itself first. Task / daily budget errors are not wrapped in this layer and are handed out unchanged.
     */
    class ChainFailed(val primary: ModelError, val entries: List<Pair<String, ModelError>>) :
        ModelError(primary.message.orEmpty())

    /** The model group has no usable member: all disabled, capability mismatch, cooling down or at the limit. [detail] says which kind, without content. */
    class GroupUnavailable(val group: String = "", val detail: String = "") :
        ModelError(if (detail.isEmpty()) "Model group \"$group\" has no usable model" else "Model group \"$group\" has no usable model: $detail")

    /** All members of the model group have reached their limits. */
    class GroupExhausted(val group: String = "", val detail: String = "") :
        ModelError(if (detail.isEmpty()) "All models in model group \"$group\" have reached their limits" else "All models in model group \"$group\" have reached their limits: $detail")
}

/** Shared judgement for error classification: which errors are temporary, so the same request may work if sent again a little later. */
object ModelErrors {
    fun transient(e: Throwable): Boolean = when (e) {
        is ModelError.RateLimited, is ModelError.Network, is ModelError.StreamCut -> true
        is ModelError.Server -> e.status in 500..599
        is ModelError.Proxy -> e.failure == ProxyFailure.Unreachable
        else -> false
    }
}
