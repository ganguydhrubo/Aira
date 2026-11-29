package com.ganguydhrubo.aira.core.model.usage

import com.ganguydhrubo.aira.core.model.HttpSupport
import com.ganguydhrubo.aira.core.model.ModelError
import com.ganguydhrubo.aira.core.model.Usage
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.math.BigDecimal
import java.time.Duration
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.util.concurrent.TimeUnit

/** Amounts keep their original precision in CNY. When there is no call to estimate, the amounts are empty. */
@Serializable
data class DeepSeekCost(val minCny: String? = null, val maxCny: String? = null, val partial: Boolean = false)

internal data class DeepSeekRates(val hit: BigDecimal, val miss: BigDecimal, val output: BigDecimal) {
    fun cost(hitTokens: Long, missTokens: Long, outputTokens: Long): BigDecimal =
        (hit * hitTokens.toBigDecimal() + miss * missTokens.toBigDecimal() + output * outputTokens.toBigDecimal()).movePointLeft(6)
}

class DeepSeekPriceTable private constructor(private val models: Map<String, Pair<DeepSeekRates, DeepSeekRates>>) {
    internal fun rates(model: String) = models[model]

    companion object {
        private val directUrls = setOf("https://api.deepseek.com", "https://api.deepseek.com/v1", "https://api.deepseek.com/anthropic")
        private val modelId = Regex("(deepseek-[a-z0-9-]+)(?:\\([0-9]+\\))?")
        private val yuan = Regex("([0-9]{1,7}(?:\\.[0-9]{1,8})?)\u5143")
        private val peakPolicy = Regex("\u5317\u4EAC\u65F6\u95F4\u5468\u4E00\u81F3\u5468\u4E94[\uFF08(]\u4E0D\u542B\u4E2D\u56FD\u6CD5\u5B9A\u8282\u5047\u65E5[\uFF09)]9:00[-–]12:00\u300114:00[-–]18:00\u4E3A\u9AD8\u5CF0\u65F6\u6BB5")

        fun isOfficialEndpoint(baseUrl: String): Boolean = baseUrl.trim().toHttpUrlOrNull()?.toString()?.trimEnd('/') in directUrls

        internal fun parse(markdown: String): DeepSeekPriceTable? {
            val compact = markdown.filterNot(Char::isWhitespace)
            if (!peakPolicy.containsMatchIn(compact)) return null
            val rows = markdown.lineSequence().filter { it.trimStart().startsWith('|') }.map { row ->
                row.trim().removePrefix("|").removeSuffix("|").split('|').map { it.trim().trim('`') }
            }.toList()
            val header = rows.firstOrNull { it.size >= 4 && it.take(3).all { cell -> cell == "\u6A21\u578B" } } ?: return null
            val ids = header.drop(3).map { modelId.matchEntire(it)?.groupValues?.get(1) ?: return null }
            if (ids.distinct().size != ids.size) return null
            val prices = mutableMapOf<Pair<Boolean, Int>, List<BigDecimal>>()
            for (row in rows.filter { it.firstOrNull()?.startsWith("\u4EF7\u683C") == true }) {
                if (row.size != header.size) return null
                val category = row[1].filterNot(Char::isWhitespace)
                val meter = when {
                    category.startsWith("\u767E\u4E07tokens\u8F93\u5165") && "\u7F13\u5B58\u672A\u547D\u4E2D" in category -> 1
                    category.startsWith("\u767E\u4E07tokens\u8F93\u5165") && "\u7F13\u5B58\u547D\u4E2D" in category -> 0
                    category == "\u767E\u4E07tokens\u8F93\u51FA" -> 2
                    else -> return null
                }
                val peak = when (row[2]) {
                    "\u9AD8\u5CF0\u65F6\u6BB5" -> true
                    "\u7A7A\u95F2\u65F6\u6BB5" -> false
                    else -> return null
                }
                val amounts = row.drop(3).map { yuan.matchEntire(it)?.groupValues?.get(1)?.toBigDecimalOrNull() ?: return null }
                if (prices.put(peak to meter, amounts) != null) return null
            }
            if (prices.size != 6) return null
            val rates = ids.mapIndexed { i, id ->
                fun at(peak: Boolean) = DeepSeekRates(
                    prices.getValue(peak to 0)[i], prices.getValue(peak to 1)[i], prices.getValue(peak to 2)[i],
                )
                id to (at(false) to at(true))
            }.toMap().toMutableMap()
            rates["deepseek-flash"]?.let { flash ->
                if ("\u6309Flash\u4EF7\u683C\u8BA1\u8D39" in compact) {
                    for (alias in listOf("deepseek-v4-flash", "deepseek-v4-flash-vision-exp")) {
                        if ("`$alias`" in markdown) rates.putIfAbsent(alias, flash)
                    }
                }
            }
            return DeepSeekPriceTable(rates)
        }
    }
}

/** The price table is published on the official site. When a single read fails, the verified price table is kept for a short time. */
class DeepSeekPriceCache(http: OkHttpClient, private val now: () -> Instant = Instant::now) {
    private val http = http.newBuilder().followRedirects(false).callTimeout(1500, TimeUnit.MILLISECONDS).build()
    private val mutex = Mutex()
    private var attemptedAt: Instant? = null
    private var snapshot: Pair<Instant, DeepSeekPriceTable>? = null

    suspend fun prices(): DeepSeekPriceTable? = mutex.withLock {
        val time = now()
        fun recent(at: Instant, maxAge: Duration): Boolean = !time.isBefore(at) && time.isBefore(at.plus(maxAge))
        snapshot?.takeIf { recent(it.first, Duration.ofHours(1)) }?.let { return@withLock it.second }
        if (attemptedAt?.let { recent(it, Duration.ofMinutes(1)) } != true) {
            attemptedAt = time
            val response = try {
                HttpSupport.execute(http, Request.Builder().url(PRICE_URL).build())
            } catch (_: ModelError) {
                null
            }
            if (response?.status == 200) {
                DeepSeekPriceTable.parse(response.body)?.let { snapshot = time to it }
            }
        }
        snapshot?.takeIf { recent(it.first, Duration.ofHours(24)) }?.second
    }

    companion object {
        private const val PRICE_URL = "https://api-docs.deepseek.com/zh-cn/quick_start/pricing.md"
    }
}

/** Numbers are accumulated only by model and period, to avoid keeping per-call data for long tasks. */
class DeepSeekRunCost {
    private data class Tokens(var hit: Long = 0, var miss: Long = 0, var output: Long = 0)
    private val calls = mutableMapOf<Pair<String, Boolean>, Tokens>()
    private var deepSeekUsed = false
    private var partial = false

    @Synchronized
    internal fun add(model: String?, time: Instant, usage: Usage?, httpAttempts: Int) {
        if (httpAttempts <= 0) return
        if (model == null) {
            partial = true
            return
        }
        deepSeekUsed = true
        if (httpAttempts > 1) partial = true
        if (usage == null || usage.outputTokens < 0 || usage.cachedInputTokens !in 0..usage.inputTokens) {
            partial = true
            return
        }
        val tokens = calls.getOrPut(model to potentiallyPeak(time)) { Tokens() }
        tokens.hit += usage.cachedInputTokens.toLong()
        tokens.miss += (usage.inputTokens - usage.cachedInputTokens).toLong()
        tokens.output += usage.outputTokens.toLong()
    }

    @Synchronized
    fun hasUsage(): Boolean = calls.isNotEmpty()

    @Synchronized
    fun estimate(table: DeepSeekPriceTable?): DeepSeekCost? {
        if (!deepSeekUsed) return null
        var low: BigDecimal? = null
        var high: BigDecimal? = null
        var incomplete = partial
        for ((key, tokens) in calls) {
            val rates = table?.rates(key.first)
            if (rates == null) {
                incomplete = true
                continue
            }
            val offPeak = rates.first.cost(tokens.hit, tokens.miss, tokens.output)
            val possiblePeak = if (key.second) rates.second.cost(tokens.hit, tokens.miss, tokens.output) else offPeak
            low = (low ?: BigDecimal.ZERO) + minOf(offPeak, possiblePeak)
            high = (high ?: BigDecimal.ZERO) + maxOf(offPeak, possiblePeak)
        }
        return DeepSeekCost(low?.stripTrailingZeros()?.toPlainString(), high?.stripTrailingZeros()?.toPlainString(), incomplete)
    }

    companion object {
        private val pricingZone = ZoneId.of("Asia/Shanghai")
        private val peakWindows = listOf(LocalTime.of(9, 0) to LocalTime.of(12, 0), LocalTime.of(14, 0) to LocalTime.of(18, 0))

        private fun potentiallyPeak(time: Instant): Boolean {
            val local = time.atZone(pricingZone)
            // A nominal peak on a weekday may also be a statutory holiday, so the range is calculated separately at the two prices.
            return local.dayOfWeek.value <= 5 && peakWindows.any { (from, to) -> local.toLocalTime() >= from && local.toLocalTime() < to }
        }
    }
}
