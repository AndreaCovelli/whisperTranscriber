package com.andreacovelli.whispertranscriber.ui.reader

import com.andreacovelli.whispertranscriber.history.HistorySearchMatcher

/** A piece of a long text that starts at [start]; laying out one piece at a time keeps hours of speech scrollable. */
internal data class TextBlock(val start: Int, val text: String)

/** One match of the find bar: [range] is relative to the block at [blockIndex]. */
internal data class TextMatch(val blockIndex: Int, val range: IntRange)

/**
 * Splits [text] at line breaks, else after sentences, else between words. Blocks are shown below each other, so
 * the one line break a block ends with is left out.
 */
internal fun splitIntoBlocks(text: String): List<TextBlock> = buildList {
    var start = 0
    while (start < text.length) {
        val end = blockEnd(text, start)
        add(TextBlock(start, text.substring(start, end).removeSuffix("\n")))
        start = end
    }
}

private fun blockEnd(text: String, start: Int): Int {
    if (text.length - start <= MAX_BLOCK_LENGTH) return text.length
    val candidates = start + MIN_BLOCK_LENGTH until start + MAX_BLOCK_LENGTH
    val cut = candidates.lastOrNull { text[it] == '\n' }
        ?: candidates.lastOrNull { text[it].isWhitespace() && text[it - 1] in SENTENCE_ENDS }
        ?: candidates.lastOrNull { text[it].isWhitespace() || text[it] in FULL_WIDTH_SENTENCE_ENDS }
    return when {
        cut != null -> cut + 1
        text[candidates.last].isHighSurrogate() -> candidates.last
        else -> candidates.last + 1
    }
}

internal fun findMatches(text: String, blocks: List<TextBlock>, matcher: HistorySearchMatcher): List<TextMatch> {
    var blockIndex = 0
    return matcher.findAll(text).map { range ->
        while (blockIndex < blocks.lastIndex && blocks[blockIndex + 1].start <= range.first) blockIndex++
        val block = blocks[blockIndex]
        TextMatch(blockIndex, range.first - block.start..minOf(range.last - block.start, block.text.lastIndex))
    }
}

private const val MIN_BLOCK_LENGTH = 500
private const val MAX_BLOCK_LENGTH = 1_500
private const val SENTENCE_ENDS = ".!?…"
private const val FULL_WIDTH_SENTENCE_ENDS = "。！？"
