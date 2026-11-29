package com.ganguydhrubo.aira.core.agent

import com.ganguydhrubo.aira.core.model.Message
import com.ganguydhrubo.aira.core.model.Part
import kotlin.math.ceil

/**
 * A rough estimate without calling a tokenizer: non-Han characters / 4 + Han characters x 0.75; an image whose size is known counts as width x height / [PIXELS_PER_TOKEN], and as 1000 when the size is not known.
 * It is used only to judge whether to compact, and to truncate by tokens in the context budget.
 * CJK punctuation, full-width characters, kana, hangul and Han characters all count as 0.75.
 */
object TokenEstimate {
    private const val IMAGE_TOKENS = 1000
    /** The convention of common providers (about 28x28 pixels per token, slightly different between providers). */
    const val PIXELS_PER_TOKEN = 750.0

    /** About how many tokens an image of [width]x[height] is; 1000 when the size is not known. */
    fun image(width: Int, height: Int): Int = if (width > 0 && height > 0) ceil(width.toLong() * height / PIXELS_PER_TOKEN).toInt() else IMAGE_TOKENS

    fun of(messages: List<Message>): Int {
        var images = 0
        var text = 0.0
        for (m in messages) for (p in m.parts) when (p) {
            is Part.Image -> images += image(p.width, p.height)
            is Part.Text -> text += chars(p.text)
            is Part.Thinking -> text += chars(p.text)
            is Part.ToolCall -> text += chars(p.name) + chars(p.argsJson)
            is Part.ToolResult -> text += chars(p.content)
        }
        return images + ceil(text).toInt()
    }

    /**
     * Calibrate the rough estimate with real usage: returns the new "real / rough" ratio. When [previous] is null the ratio of this time is taken directly,
     * otherwise it is merged smoothly with the earlier one; the result is limited to [MIN_SCALE]..[MAX_SCALE], so one abnormal usage does not throw the estimate off too much.
     */
    fun calibrated(previous: Double?, estimated: Int, actual: Int): Double {
        if (estimated <= 0 || actual <= 0) return previous ?: 1.0
        val ratio = actual.toDouble() / estimated
        val next = if (previous == null) ratio else previous * (1 - SMOOTHING) + ratio * SMOOTHING
        return next.coerceIn(MIN_SCALE, MAX_SCALE)
    }

    const val MIN_SCALE = 0.5
    const val MAX_SCALE = 3.0
    private const val SMOOTHING = 0.3

    /** Estimate a piece of text on the same basis, for fixed overhead that is not in messages (base prompt, tool definitions). */
    fun of(text: String): Int = ceil(chars(text)).toInt()

    /** The longest prefix not exceeding [maxTokens] tokens, followed by [hint]; used only at the context budget. */
    fun clip(text: String, maxTokens: Int, hint: String = "…"): String {
        if (maxTokens <= 0 || text.isEmpty()) return ""
        if (of(text) <= maxTokens) return text
        val room = maxTokens - of(hint)
        if (room <= 0) return hint
        var lo = 0
        var hi = text.length
        while (lo < hi) {
            val mid = (lo + hi + 1) / 2
            if (of(text.substring(0, mid)) <= room) lo = mid else hi = mid - 1
        }
        // Do not split a surrogate pair in half
        if (lo in 1 until text.length && text[lo - 1].isHighSurrogate() && text[lo].isLowSurrogate()) lo--
        return text.substring(0, lo) + hint
    }

    private val WIDE_SCRIPTS = setOf(
        Character.UnicodeScript.HAN, Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA, Character.UnicodeScript.HANGUL,
    )
    private val WIDE_BLOCKS = setOf(
        Character.UnicodeBlock.CJK_SYMBOLS_AND_PUNCTUATION, Character.UnicodeBlock.HALFWIDTH_AND_FULLWIDTH_FORMS,
    )

    private fun wide(cp: Int) = Character.UnicodeScript.of(cp) in WIDE_SCRIPTS || Character.UnicodeBlock.of(cp) in WIDE_BLOCKS

    private fun chars(s: String): Double {
        var han = 0
        var other = 0
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            if (wide(cp)) han++ else other++
            i += Character.charCount(cp)
        }
        return han * 0.75 + other / 4.0
    }
}
