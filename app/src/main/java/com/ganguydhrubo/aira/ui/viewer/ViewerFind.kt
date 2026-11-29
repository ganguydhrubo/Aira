package com.ganguydhrubo.aira.ui.viewer

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.ganguydhrubo.aira.ui.FIND_LIMIT
import com.ganguydhrubo.aira.ui.MdBlock
import com.ganguydhrubo.aira.ui.findRanges

/**
 * The find state of the viewer page: whether it is open, what is searched, how many hits, and which one is current.
 * The hits are worked out by the view being shown and then reported through [report]; the input box and the count bar only read from here.
 */
internal class FindState {
    var active by mutableStateOf(false)
        private set
    var query by mutableStateOf("")
        private set
    var count by mutableStateOf(0)
        private set
    var index by mutableStateOf(0)
        private set

    /** Too many hits, so only the first [FIND_LIMIT] were counted. */
    var more by mutableStateOf(false)
        private set

    fun open() { active = true }

    fun close() {
        active = false
        query = ""
        count = 0
        index = 0
        more = false
    }

    /** When the search term changes, start from the first hit; the count is filled in through [report] once the view has worked it out. */
    fun updateQuery(value: String) {
        if (value == query) return
        query = value
        index = 0
    }

    fun next() { if (count > 0) index = (index + 1) % count }

    fun prev() { if (count > 0) index = (index + count - 1) % count }

    /** The view reports after it finishes working out this round of hits. */
    fun report(hits: Int, more: Boolean) {
        count = hits
        this.more = more
        if (index >= count) index = 0
    }
}

/** One hit in a text file: [chunk] is which segment, and range is the position within that segment. */
internal data class TextHit(val chunk: Int, val range: IntRange)

/** All hits in a text file; it also records whether they were cut off because there were too many. */
internal class TextFinds(val hits: List<TextHit>, val more: Boolean) {
    /** The positions to mark within each segment, grouped by segment, and the list gives only the few segments that are visible. */
    val byChunk: Map<Int, List<IntRange>> = hits.groupBy({ it.chunk }, { it.range })
}

/** Finds [query] in text shown in segments; positions are counted per segment, so a jump can go straight to that segment. */
internal fun findInChunks(chunks: List<String>, query: String): TextFinds {
    if (query.isEmpty()) return TextFinds(emptyList(), more = false)
    val hits = ArrayList<TextHit>()
    chunks.forEachIndexed { index, chunk ->
        findRanges(chunk, query, FIND_LIMIT + 1 - hits.size).forEach { hits += TextHit(index, it) }
        if (hits.size > FIND_LIMIT) return TextFinds(hits.take(FIND_LIMIT), more = true)
    }
    return TextFinds(hits, more = false)
}

/**
 * One hit in Markdown: [block] is which top-level block, [text] is the hit paragraph of text itself,
 * and [occurrence] is which occurrence it is within that paragraph -- when displaying, these two are used to recognize "the current one".
 */
internal data class BlockHit(val block: Int, val text: CharSequence, val occurrence: Int)

/** All hits in Markdown; it also records whether they were cut off because there were too many. */
internal class BlockFinds(val hits: List<BlockHit>, val more: Boolean)

/** Finds [query] in the paragraphs of text in Markdown; hits are recorded on the top-level block, and a jump scrolls to that block. */
internal fun findInBlocks(blocks: List<MdBlock>, query: String): BlockFinds {
    if (query.isEmpty()) return BlockFinds(emptyList(), more = false)
    val hits = ArrayList<BlockHit>()
    val pieces = ArrayList<CharSequence>()
    blocks.forEachIndexed { index, block ->
        pieces.clear()
        block.textPieces(pieces)
        for (piece in pieces) {
            findRanges(piece, query, FIND_LIMIT + 1 - hits.size).forEachIndexed { occurrence, _ ->
                hits += BlockHit(index, piece, occurrence)
            }
            if (hits.size > FIND_LIMIT) return BlockFinds(hits.take(FIND_LIMIT), more = true)
        }
    }
    return BlockFinds(hits, more = false)
}

/** The paragraphs of text in Markdown laid out in display order: paragraphs, headings, code, blocks within quotes and lists, and table cells. */
internal fun MdBlock.textPieces(out: MutableList<CharSequence>) {
    when (this) {
        is MdBlock.Para -> out += text
        is MdBlock.Heading -> out += text
        is MdBlock.Code -> out += code
        is MdBlock.Quote -> blocks.forEach { it.textPieces(out) }
        is MdBlock.ListBlock -> items.forEach { item -> item.forEach { it.textPieces(out) } }
        is MdBlock.Table -> {
            out += header
            rows.forEach { row -> out += row }
        }
        MdBlock.Rule -> Unit
    }
}
