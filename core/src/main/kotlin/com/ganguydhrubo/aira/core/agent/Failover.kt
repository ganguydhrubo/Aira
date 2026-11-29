package com.ganguydhrubo.aira.core.agent

import com.ganguydhrubo.aira.core.model.ModelError

/**
 * The switching decision of the main model chain (project 3): after the main model fails at this step, whether to switch to the next one on the chain and which one. Pure functions, easy to unit test.
 * Principle: when the error is on this model or account (key, quota, model name, not enabled, tools unsupported, plan eligibility) retrying is useless, so switch at once;
 * transient faults (rate limit, 5xx, network, stream cut, proxy unreachable) are first retried on the same model by [RetryPolicy],
 * and after [ModelCaller.complete] gives up it comes here and likewise switches to the next. When this task's budget is used up switching to any is useless, so it does not switch;
 * a provider's daily budget blocks only that provider: only switching to a different provider helps, and same-provider ones are skipped. Content refused, reply unparseable and thinking effort refused do not switch
 * (another model is mostly the same; a too-long context has its own compaction handling), and are handed out as they are, with the failure wording the same as when there is no fallback.
 */
internal object Failover {
    /**
     * [e] is the error of the [fromIndex]-th model on the chain; [providerIds] runs parallel to the chain and may be an empty table.
     * The provider identity and the daily budget use the same ID. Returns the index to try next, null for no switch.
     */
    fun nextIndex(e: ModelError, fromIndex: Int, providerIds: List<String?>, chainSize: Int): Int? = when (e) {
        is ModelError.TaskBudgetExceeded -> null
        is ModelError.DailyBudgetExceeded -> e.providerId?.let { exhausted ->
            (fromIndex + 1 until chainSize).firstOrNull { index ->
                val candidate = providerIds.getOrNull(index)
                candidate != null && candidate != exhausted
            }
        }
        is ModelError.QuotaExceeded, is ModelError.Auth, is ModelError.IllegalHeader, is ModelError.ModelNotFound, is ModelError.ModelNotAvailable,
        is ModelError.ToolsUnsupported, is ModelError.SignInExpired, is ModelError.AccountPlanNotAllowed,
        is ModelError.ChatGptLimitReached, is ModelError.ChatGptNotEligible,
        is ModelError.RateLimited, is ModelError.Network, is ModelError.StreamCut,
        // The group has nobody available now / is used up: nothing more can be switched inside the group, so let the chain go to the next entry
        is ModelError.GroupUnavailable, is ModelError.GroupExhausted,
        is ModelError.Server, is ModelError.Proxy ->
            (fromIndex + 1).takeIf { it < chainSize }
        else -> null
    }
}
