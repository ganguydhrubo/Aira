package com.ganguydhrubo.aira.core.frontdesk

/** A front-desk progress line is at most this many characters, longer is cut; it should be understood at a glance or by ear, and details do not belong here. */
const val DESK_LINE_MAX_CHARS = 40

/** Upper limit of the task result text handed to the front desk: when sent back to the live model, the protocol frame has a total length limit on tool results, leaving room for the outer wrapping. */
const val DESK_RESULT_MAX_CHARS = 1_800

/**
 * When padding history, the latest Aira message (mostly the full result just written into the conversation) carries at most this many characters: when the user follows up looking at the full text ("what is item 8"),
 * the model that replies must see it too, or it seems Aira forgot what it just said. Earlier ones are cut by [DESK_RESULT_MAX_CHARS].
 */
const val DESK_SEED_LATEST_MAX_CHARS = 12_000

/** Coordinate forms: [x,y] and (x,y) as commonly seen in UI trees and tap positions; bounds are two adjacent pairs, stripped pair by pair. */
private val COORDINATE_PATTERN = Regex("""[\[\(]\s*\d+\s*,\s*\d+\s*[\]\)]""")

/**
 * A quoted stretch: details such as a calendar title, a contact name or message content are usually quoted, and the whole stretch is stripped.
 * A half-width single quote is also an apostrophe in English (don't, it's): only one with no letter or digit next to it before or after counts as a quote; those inside words are left alone.
 */
private val QUOTED_PATTERN = Regex(
    """"[^"]*"|“[^”]*”|‘[^’]*’|(?<![\p{L}\p{N}])'[^']*'(?![\p{L}\p{N}])""",
)

private val WHITESPACE_RUN = Regex("""\s+""")

/** Strips details such as coordinates and quoted titles, and tidies the whitespace left. */
fun stripDetails(text: String): String =
    WHITESPACE_RUN.replace(COORDINATE_PATTERN.replace(QUOTED_PATTERN.replace(text, ""), ""), " ").trim()

/** One progress note becomes one front-desk line: strip details, cut to [DESK_LINE_MAX_CHARS] characters; null if nothing is left after stripping. */
fun deskLine(narration: String?): String? =
    narration?.let { stripDetails(it).take(DESK_LINE_MAX_CHARS) }?.ifBlank { null }
