package com.ganguydhrubo.aira.core.model

import okhttp3.Request

/**
 * How a pasted API key is accepted.
 *
 * `Headers.checkValue` in OkHttp 4.12 accepts only tab and U+0020..U+007E. `\n`, `\r`, other control characters below 0x20,
 * and any character above 0x7E (non-Latin text, emoji, full-width symbols) throw [IllegalArgumentException] when the Request is built,
 * and that happens before the request is sent, so the caller's network try/catch cannot cover it.
 *
 * Invisible characters such as zero-width / BOM are simply removed, and what remains can still be used as an ordinary key. Line breaks (`\n`, `\r`) and other characters that cannot go into a request header
 * are left as they are, marked as [Notice.IllegalCharacters] by [Accepted.notice], and the caller must not send or save them.
 */
object ApiKeyText {
    enum class Notice {
        /** Nothing was removed, and all characters fit in a request header. */
        None,
        /** Only invisible characters such as zero-width and BOM were removed; what remains is a usable key. */
        InvisibleRemoved,
        /** Still contains characters that cannot go into a request header (including line breaks). These characters were not changed. */
        IllegalCharacters,
    }

    data class Accepted(val text: String, val notice: Notice)

    /**
     * Accepts a key per input (paste or edit character by character): removes invisible zero-width / BOM characters and changes nothing else.
     * `\n` and `\r` stay in the text and, like non-Latin text and emoji, count as not fitting in a request header.
     * Leading and trailing whitespace is kept, to be handled by `trim()` at save time; ordinary spaces in the middle are also kept and still sent to ask the provider.
     */
    fun accept(raw: String): Accepted {
        var removedInvisible = false
        val kept = StringBuilder(raw.length)
        for (c in raw) {
            if (isInvisible(c)) removedInvisible = true else kept.append(c)
        }
        val text = kept.toString()
        val notice = when {
            !isHeaderLegal(text) -> Notice.IllegalCharacters
            removedInvisible -> Notice.InvisibleRemoved
            else -> Notice.None
        }
        return Accepted(text, notice)
    }

    /**
     * The whole [value] can go into an OkHttp header value. An empty string is fine; tab and U+0020..U+007E are fine;
     * other control characters and non-ASCII are not. What is checked is the whole text about to go into the header (including the `Bearer ` prefix).
     */
    fun isHeaderLegal(value: String): Boolean = value.all { c -> c == '\t' || c.code in 0x20..0x7E }

    /** Zero-width characters, BOM, and format characters that rewrite the text direction. These often come along when pasting and are not part of the key itself. */
    private fun isInvisible(c: Char): Boolean = when (c) {
        '\u061C', // ARABIC LETTER MARK
        '\u180E', // MONGOLIAN VOWEL SEPARATOR
        '\uFEFF', // BOM / ZERO WIDTH NO-BREAK SPACE
        -> true
        in '\u200B'..'\u200F', // ZWSP, ZWNJ, ZWJ, LRM, RLM
        in '\u202A'..'\u202E', // bidirectional embedding / override
        in '\u2060'..'\u2069', // word joiner, invisible operators, bidirectional isolates
        -> true
        else -> false
    }
}

/**
 * Puts [value] into the header named [name]. When it is not valid, throws [ModelError.IllegalHeader] and does not call OkHttp
 * (the message of the [IllegalArgumentException] it throws carries the header's original text, which would put the key into the log).
 */
fun Request.Builder.headerOrReject(name: String, value: String): Request.Builder {
    if (!ApiKeyText.isHeaderLegal(value)) throw ModelError.IllegalHeader(name)
    return header(name, value)
}
