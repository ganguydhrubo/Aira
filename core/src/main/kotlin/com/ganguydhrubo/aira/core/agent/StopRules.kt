package com.ganguydhrubo.aira.core.agent

import com.ganguydhrubo.aira.core.net.ProxyFailure
import com.ganguydhrubo.aira.core.safety.guard.GuardVerdict
import com.ganguydhrubo.aira.core.model.ModelError
import com.ganguydhrubo.aira.core.tool.Outcome
import kotlinx.serialization.json.JsonPrimitive

/**
 * Stop rules: when and with what outcome a task ends (gave up, stopped by a guard, model error, no answer given, steps used up). Finishing is not here:
 * a reply with no tool call is the answer, handed over by the loop after checking. Pure functions; the explanation in an outcome is shown to the user and not sent to the model.
 */
internal object StopRules {
    /** After an action runs: if it gave up, end by that; otherwise if a guard ([stop], the screen guard or the guard of tools that do not touch the screen) stopped it, stop. If neither, null and carry on. */
    fun afterAction(outcome: Outcome?, stop: GuardVerdict?): TaskState? = when (outcome) {
        is Outcome.Failure -> TaskState.Failed(outcome.message, FailKind.GaveUp)
        else -> stop?.let(::guard)
    }

    /** The last round after steps ran out called a tool (only end_not_done was offered): giving up ends by that, otherwise it counts as steps used up. */
    fun afterFinalTurn(outcome: Outcome?, maxSteps: Int): TaskState = when (outcome) {
        is Outcome.Failure -> TaskState.Failed(outcome.message, FailKind.GaveUp)
        else -> stepLimit(maxSteps)
    }

    fun stepLimit(maxSteps: Int) = TaskState.Failed("The task reached the limit of $maxSteps steps and was not completed.", FailKind.StepLimit)

    /** When the closing-out request itself fails or still hands over no result, the outcome follows the reason that triggered the closing-out, and does not falsely report steps used up. */
    fun closeoutFailed(reason: Closeout, maxSteps: Int): TaskState.Failed = when (reason) {
        Closeout.StepLimit -> stepLimit(maxSteps)
        Closeout.Completed -> TaskState.Failed("The task progress is complete, but the model did not give a result.", FailKind.Model)
        Closeout.NoNewData -> TaskState.Failed("No new data was read ${NewDataTracker.LIMIT} times in a row; the task was stopped.", FailKind.Guard)
    }

    /** Reminded once and the model still replied with empty words (or was cut off by the output limit again). */
    fun noAnswer() = TaskState.Failed("The model stopped working and did not give an answer.", FailKind.Model)

    /** Sent back once and the model's tool call came back as text again (see [LeakedToolCall]): the raw markup is not handed over as the answer. */
    fun toolCallAsText() = TaskState.Failed("The model's tool call was not recognised by the server and came back as plain text, so it could not be run.", FailKind.Model)

    /** A model call failed (still failing after retries, or retrying does not help). */
    fun modelFailed(e: Throwable): TaskState.Failed = when (e) {
        is ModelError.TaskBudgetExceeded -> TaskState.Failed(userReason(e), FailKind.TokenLimit)
        is ModelError.DailyBudgetExceeded -> TaskState.Failed(userReason(e), FailKind.TokenLimit)
        is ModelError.ProactiveBudgetExceeded -> TaskState.Failed(userReason(e), FailKind.TokenLimit)
        is ModelError.RateLimited -> TaskState.Failed(userReason(e), FailKind.Model, FailureCode.ModelRateLimited)
        is ModelError -> TaskState.Failed(userReason(e), FailKind.Model)
        else -> TaskState.Failed("Model call error: ${e.message ?: e::class.simpleName}", FailKind.Model)
    }

    fun guard(v: GuardVerdict): TaskState.Failed {
        val treeBlind = v.evidence["treeBlind"] == JsonPrimitive(true)
        val why = when (v.code) {
            "repeating_action" -> "The same action was repeated with no effect"
            "no_progress" -> if (treeBlind) "The controls of this screen cannot be read, and taps and swipes get no response; the app may not respond to Aira's automation"
                else "The screen did not change after several actions"
            "read_loop" -> "The page did not change and repeated reads could not find what was needed"
            "too_many_failures" -> "Actions kept failing"
            "sandbox_loop" -> "The same command was repeated unchanged and kept failing"
            else -> "An action safeguard was triggered"
        }
        return TaskState.Failed("Stopped safely (${v.code}): $why.", FailKind.Guard)
    }
}

internal fun userReason(e: ModelError): String = when (e) {
    is ModelError.Auth -> "The model service rejected the request: the API key is invalid or lacks permission. Check in Settings that the API key is entered correctly and is allowed to use this model."
    is ModelError.IllegalHeader -> "The API key contains characters that cannot be used. In Settings > Model paste only the key itself, without descriptive text, line breaks or emoji."
    is ModelError.QuotaExceeded -> "The model account's quota has been used up. Check the balance or plan of the provider account."
    is ModelError.TaskBudgetExceeded -> "This task reached its budget of ${e.limit} tokens and was not completed."
    is ModelError.DailyBudgetExceeded ->
        "Provider \"${e.providerName}\" reached today's budget of ${e.limit} tokens, and the task was not completed. It recovers automatically after the local date changes."
    // Calls of proactive features are not made inside a task and normally do not get here; if they do, only state the facts and do not tell the user to change anything
    is ModelError.ProactiveBudgetExceeded -> "Proactive features reached today's budget limit. It recovers automatically after the local date changes."
    is ModelError.ModelNotFound -> {
        // A 404 does not necessarily mean the model name is wrong (the address may be wrong, or a gateway or relay says something else): when there are the server's words, say them as they are and do not conclude the model does not exist
        val check = if (e.model.isEmpty()) "Check in Settings > Model that the model name and Base URL are correct."
            else "Go to Settings > Model and check the model name (enter the full model ID; for example a Gemini model name looks like gemini-flash-latest) or switch to the matching preset."
        when {
            e.detail.isNotEmpty() ->
                (if (e.model.isEmpty()) "The server replied: " else "When calling model \"${e.model}\", the server replied: ") +
                    "${quoted(e.detail)}. The model name may be wrong, or the service may be temporarily unavailable. $check"
            e.model.isEmpty() -> "The model was not found. $check"
            else -> "Model \"${e.model}\" does not exist at this provider. $check"
        }
    }
    is ModelError.ModelNotAvailable ->
        "Model \"${e.model.ifEmpty { "the current model" }}\" is not enabled for this account or you lack permission to use it. Go to Settings > Model to pick another model, or enable it in the provider console."
    is ModelError.ToolsUnsupported ->
        "Model \"${e.model.ifEmpty { "the current model" }}\" does not support tool calls, and Aira works through tools. Go to Settings > Model and pick a model that supports tool calls."
    is ModelError.ContextTooLong -> "The conversation is longer than the model's context length. Use a model with a longer context, or split the task into smaller ones."
    is ModelError.ContentRefused -> "The model refused to process this content. Adjust the task description or switch to another model."
    is ModelError.ReasoningEffortRejected ->
        "The model does not accept the chosen thinking effort. The server replied: ${quoted(e.detail)}. Go to Settings > Model and set the thinking effort to default or a level the server supports."
    is ModelError.ServiceTierRejected ->
        "OpenAI does not accept the chosen response speed. " +
            (if (e.detail.isBlank()) "" else "The server replied: ${quoted(e.detail)}. ") +
            "Go to Settings > Model > Provider, open this model, and set the response speed to default or another available level."
    is ModelError.RateLimited -> "The model service rate-limited the request, and requests were still too frequent after retrying. Try again later, or check the account's request rate limits."
    is ModelError.Network -> "Connecting to the model service failed, and it still could not be reached after retrying. Check the network and the Base URL."
    is ModelError.Proxy -> when (e.failure) {
        ProxyFailure.Unreachable ->
            "Could not reach the network proxy, or the proxy did not forward this request, and it still failed after retrying. Check that the proxy is on and that the address and port in Settings > Network proxy are correct; clear it when no proxy is needed."
        ProxyFailure.AuthFailed -> "The network proxy rejected the username or password (HTTP 407). Check the username and password in the proxy address in Settings > Network proxy."
    }
    is ModelError.Server -> {
        val detail = safeServerDetail(e.detail)
        if (detail != null) "The model service returned an error (HTTP ${e.status}: $detail). Try again later."
        else "The model service returned an error (HTTP ${e.status}). Try again later."
    }
    is ModelError.StreamCut ->
        "The model's reply was not fully received before the connection was cut upstream, and this happened again after retrying. Common causes are an unstable network, or an idle timeout on a relay or gateway that is too short (easy to hit when the model thinks for a long time). Try again later."
    is ModelError.BadResponse -> "${e.message}. Check that the Base URL and the API type match."
    is ModelError.ChatGptLimitReached ->
        "The ChatGPT quota has been used up; try again later. Usage can be seen in ChatGPT settings > Usage (chatgpt.com/settings/usage); the Plus 5-hour quota is shared with other apps signed in with ChatGPT. You can also switch to another model first."
    is ModelError.ChatGptNotEligible ->
        "This account cannot use ChatGPT quota in other apps (Plus or Pro is required, and your region and account settings must allow it). ${if (e.detail.isEmpty()) "" else "Server explanation: ${quoted(e.detail)}. "}You can switch to another model."
    is ModelError.SignInExpired -> "${e.account} sign-in has expired. Sign in with ${e.account} again in Settings > Model."
    is ModelError.AccountPlanNotAllowed ->
        "Your ${e.account} subscription tier cannot use this endpoint (HTTP 403). ${if (e.detail.isEmpty()) "" else "Server explanation: ${quoted(e.detail)}. "}You can use the ${e.account} API key instead, or pick another model in Settings > Model."
    is ModelError.ChainFailed -> {
        // The main message is the primary model's original error (generated above by its type), followed by each model's status code and a one-line summary for the whole chain (MK-1 batch 2)
        val trail = e.entries.joinToString("; ") { (name, err) ->
            "\"$name\"${chainErrorTag(err)}: ${err.message.orEmpty().lineSequence().firstOrNull().orEmpty().take(80)}"
        }
        userReason(e.primary) + " The whole fallback chain was tried for this task and all of it failed: $trail."
    }
    is ModelError.GroupUnavailable ->
        "Model group \"${e.group}\" has no usable model${if (e.detail.isEmpty()) "" else " (${e.detail})"}. Go to Settings > Model and check that group members are enabled and have the right capabilities, or try again later."
    is ModelError.GroupExhausted ->
        "All models in group \"${e.group}\" have reached their limits${if (e.detail.isEmpty()) "" else " (${e.detail})"}. Try again later or adjust the group settings."
}

/** A short label for each error in the chain failure record: ones it recognises get the HTTP status code, the rest get the failure name. */
private fun chainErrorTag(e: ModelError): String = when (e) {
    is ModelError.Server -> " HTTP ${e.status}"
    is ModelError.RateLimited -> " HTTP 429"
    is ModelError.Auth -> " " + RetryPolicy.label(e)
    else -> " ${RetryPolicy.label(e)}"
}

private fun safeServerDetail(raw: String?): String? {
    val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    if (trimmed.startsWith("<!", ignoreCase = true) ||
        trimmed.startsWith("<html", ignoreCase = true) ||
        trimmed.startsWith("<head", ignoreCase = true) ||
        trimmed.startsWith("<body", ignoreCase = true)
    ) return null
    val normalized = trimmed.replace(Regex("""\s+"""), " ")
    val masked = com.ganguydhrubo.aira.core.run.record.Redactor.text(normalized).trim()
    return masked.takeIf { it.isNotEmpty() }?.let(::quoted)
}

/** A server's original words quoted in a sentence: the one trailing period (the words' own) is removed, and the sentence quoting it adds its own "."; an ellipsis (a truncated "…" or "...") is left alone. */
private fun quoted(detail: String): String =
    when {
        detail.endsWith("..") -> detail
        detail.endsWith(".") -> detail.dropLast(1)
        else -> detail
    }
