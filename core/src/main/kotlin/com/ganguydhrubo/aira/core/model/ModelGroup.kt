package com.ganguydhrubo.aira.core.model

/**
 * One group's strategy. v1 implements [Failover]; [Weighted], [LeastLatency] and [CostFirst] only leave the interface for now,
 * selection and recording already run, and the UI opens them up gradually.
 */
enum class GroupStrategy(val wire: String) {
    /** In priority order; the next one is used only when the previous one fails. */
    Failover("failover"),

    /** A new conversation is assigned one member by weight and then sticks to it; this is not round-robin per request. */
    Weighted("weighted"),

    /** Chosen by recent success rate and latency; members with few samples keep a little exploration. */
    LeastLatency("least-latency"),

    /** Chosen by the cost tier the user filled in; members with no cost data are ranked after. */
    CostFirst("cost-first");

    companion object {
        fun of(wire: String?): GroupStrategy = entries.firstOrNull { it.wire == wire } ?: Failover
    }
}

/**
 * One member of a group. [configId] points to the id of [com.ganguydhrubo.aira.settings.ProviderConfig];
 * a group member keeps this config from being deleted by `ProviderStore.prune`.
 */
data class GroupMember(
    val configId: String,
    /** Smaller goes first; the same priority follows the member list order. */
    val priority: Int = 0,
    /** 1..100, used only by [GroupStrategy.Weighted]. */
    val weight: Int = 1,
    val enabled: Boolean = true,
    /** Overrides the thinking level chosen by the role; null follows the role. Ignored when the member does not support it. */
    val reasoningEffort: String? = null,
    /** Used only by [GroupStrategy.CostFirst]: smaller is cheaper; null means the user did not fill it in. */
    val costRank: Int? = null,
)

/** The limit; v1 does not read it, v2 will. */
data class GroupLimits(
    val requestsPerMinute: Int? = null,
    val maxConcurrent: Int? = null,
    val dailyTokens: Long? = null,
    val dailyCostMicros: Long? = null,
)

/**
 * A model group: a set of concrete models, one of which is chosen by [strategy] to answer. The order of [members] is the order in the UI;
 * the actual order depends on [GroupMember.priority]. A group cannot contain a group.
 */
data class ModelGroup(
    val id: String,
    val name: String,
    val strategy: GroupStrategy = GroupStrategy.Failover,
    val members: List<GroupMember> = emptyList(),
    /** Within one conversation, stay pinned to one member as far as possible, to protect the prefix cache; on by default. */
    val sticky: Boolean = true,
    /** v3: allows parallel racing with no tools and read-only; off by default. */
    val raceReadOnly: Boolean = false,
    val limits: GroupLimits = GroupLimits(),
) {
    val enabledMembers: List<GroupMember> get() = members.filter { it.enabled }

    /**
     * Whether this group can be chosen for a use. The main model requires every member to support tool calls; image reading requires at least one member that can see images;
     * the light use is not enforced (when tools are not supported lightSteps does not turn on by itself). When [capsOf] cannot get the config it counts as not satisfied.
     */
    fun usableFor(role: ModelRole, capsOf: (String) -> Capabilities?): Boolean {
        val caps = enabledMembers.mapNotNull { capsOf(it.configId) }
        if (caps.isEmpty()) return false
        return when (role) {
            ModelRole.Main -> caps.all { it.toolCalls }
            ModelRole.Vision -> caps.any { it.vision }
            ModelRole.Light -> true
        }
    }
}

/** The stable identity of a member: by provider + model name, not by config id (which changes when a config is deleted and rebuilt). */
data class MemberKey(val providerId: String, val model: String) {
    override fun toString(): String = if (providerId.isEmpty()) model else "$providerId/$model"
}

/** What this request requires of a member; computed by ModelCaller from the actual request. */
data class ModelNeed(
    val toolCalls: Boolean = false,
    val vision: Boolean = false,
    val images: Int = 0,
    /** The estimated token count of the whole request (messages + fixed overhead), used to filter out members whose window is too small. */
    val estimatedTokens: Int = 0,
)
