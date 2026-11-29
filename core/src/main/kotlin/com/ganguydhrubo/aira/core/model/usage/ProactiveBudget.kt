package com.ganguydhrubo.aira.core.model.usage

import com.ganguydhrubo.aira.core.model.ModelError

/**
 * The daily token budget of proactive features (cheap calls the background makes by itself, such as sorting notifications): all providers together, by local calendar day,
 * and unrelated to the provider's daily budget - the usage of proactive features is not counted towards the provider's, and the provider's does not block proactive features.
 * There is no "unlimited": unset or set wrongly both use [DEFAULT_DAILY_LIMIT]. When it is used up, the caller should stop quietly and not disturb the user.
 *
 * There is also a cap counted by number of requests ([callLimit], following the token limit): some providers do not report usage, and failed requests have no usage either,
 * so the token count stays 0, and counting only by tokens would mean no limit at all; a background call that nobody is watching cannot be without a limit.
 *
 * The triage (sorting notifications) uses only [TRIAGE_SHARE_PERCENT]% of each limit and stops by itself first ([triageExhausted]), leaving the rest for other low-frequency uses
 * among the proactive features; the hard cap that no use may exceed is [check] (the whole).
 */
object ProactiveBudget {
    // On a real device (a local model without thinking) one triage batch, prompt included, measured 470-700 tokens; a model with thinking uses several times more.
    // At 20 thousand it would last only thirty or forty batches.
    const val DEFAULT_DAILY_LIMIT = 200_000L

    /** The floor of the daily request cap: however small the token limit is set, at least this many requests. */
    const val CALL_LIMIT_FLOOR = 200L

    /**
     * The daily request cap = token limit / this number. Measured, one triage is about 500 tokens, so 250 leaves a margin of two times:
     * a provider that reports usage always reaches the token limit first; this cap only covers the case of not reporting usage (the token count stays 0).
     */
    const val TOKENS_PER_CALL_ALLOWANCE = 250L

    /** The share (percentage) triage may use, with tokens and number of requests each calculated by this ratio; the rest is left to the other uses of proactive features. */
    const val TRIAGE_SHARE_PERCENT = 80L

    /** Which limit was used up. */
    enum class Limit { Tokens, Calls }

    /** The most requests actually sent per day (retries included), all providers together: follows the token limit [tokenLimit], and not below [CALL_LIMIT_FLOOR]. */
    fun callLimit(tokenLimit: Long): Long = maxOf(CALL_LIMIT_FLOOR, tokenLimit / TOKENS_PER_CALL_ALLOWANCE)

    /** The share of a limit [limit] that triage may use. */
    fun triageShare(limit: Long): Long = limit * TRIAGE_SHARE_PERCENT / 100

    /**
     * With [tokensToday] tokens used and [callsToday] requests sent today, which limit is used up, calculated over the whole of the token limit [tokenLimit]; null if none is used up.
     * Other uses take it as the whole; triage uses [triageExhausted].
     */
    fun exhausted(tokensToday: Long, callsToday: Long, tokenLimit: Long): Limit? = when {
        !allowed(tokensToday, tokenLimit) -> Limit.Tokens
        !allowed(callsToday, callLimit(tokenLimit)) -> Limit.Calls
        else -> null
    }

    /** Same as [exhausted], but counting only the triage share ([TRIAGE_SHARE_PERCENT]%): triage stops by itself when it gets here. */
    fun triageExhausted(tokensToday: Long, callsToday: Long, tokenLimit: Long): Limit? = when {
        !allowed(tokensToday, triageShare(tokenLimit)) -> Limit.Tokens
        !allowed(callsToday, triageShare(callLimit(tokenLimit))) -> Limit.Calls
        else -> null
    }

    /** The value stored in settings; one outside the [TokenBudgetLimits] range (including unset) uses the default. */
    fun limitOf(stored: Long?): Long = stored?.takeIf(TokenBudgetLimits::valid) ?: DEFAULT_DAILY_LIMIT

    /** Whether one more may be sent with [usedToday] used today; it stops once the limit is reached, on the same basis as the provider's daily budget. */
    fun allowed(usedToday: Long, limit: Long): Boolean = usedToday < limit

    /**
     * Throws [ModelError.ProactiveBudgetExceeded] when no more can be sent; called before every actual request - once at the start of a call, and also before the adapter sends another request
     * within the same call (compatible retry, resend after a token refresh) (see beforeRetry of [metered]).
     * [callsToday] is the number of requests already sent today (together with those already sent in this call and not yet recorded in the ledger), and reaching [callLimit] also stops it (then [ModelError.ProactiveBudgetExceeded.byCalls] in the error is true).
     * This is the whole hard cap, shared by all uses.
     */
    fun check(usedToday: Long, limit: Long, callsToday: Long = 0) {
        if (!allowed(usedToday, limit)) throw ModelError.ProactiveBudgetExceeded(limit, usedToday)
        val calls = callLimit(limit)
        if (!allowed(callsToday, calls)) throw ModelError.ProactiveBudgetExceeded(calls, callsToday, byCalls = true)
    }
}
