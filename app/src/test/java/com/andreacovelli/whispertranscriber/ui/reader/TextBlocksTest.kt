package com.andreacovelli.whispertranscriber.ui.reader

import com.andreacovelli.whispertranscriber.history.HistorySearchMatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TextBlocksTest {
    @Test
    fun shortText_isOneBlock() {
        assertEquals(listOf(TextBlock(0, "One\nTwo")), splitIntoBlocks("One\nTwo"))
        assertEquals(emptyList<TextBlock>(), splitIntoBlocks(""))
    }

    @Test
    fun blocks_areBoundedAndKeepEveryCharacterButTheirClosingLineBreak() {
        val texts = listOf(
            "Speaker A: Something was said here.\n".repeat(300),
            "A sentence that ends. ".repeat(500),
            "nowhitespace".repeat(500),
            "这是一个句子。".repeat(800),
            "👋".repeat(3_001),
            "\n".repeat(4_000),
        )

        texts.forEach { text ->
            val blocks = splitIntoBlocks(text)
            assertTrue(blocks.size > 1)
            blocks.forEachIndexed { index, block ->
                val end = blocks.getOrNull(index + 1)?.start ?: text.length
                val source = text.substring(block.start, end)
                assertTrue(source.length <= 1_500)
                assertEquals(source.removeSuffix("\n"), block.text)
                assertTrue(!source.last().isHighSurrogate())
            }
        }
    }

    @Test
    fun longParagraph_isCutAfterASentence() {
        val first = splitIntoBlocks("A sentence that ends. ".repeat(500)).first()

        assertTrue(first.text.endsWith("ends. "))
    }

    @Test
    fun matches_pointIntoTheirBlock() {
        val text = "Filler sentence here. ".repeat(100) + "Budget. " + "Filler sentence here. ".repeat(100) + "budget"
        val blocks = splitIntoBlocks(text)

        val matches = findMatches(text, blocks, checkNotNull(HistorySearchMatcher.of("budget")))

        assertEquals(
            listOf("Budget", "budget"),
            matches.map { blocks[it.blockIndex].text.substring(it.range) },
        )
        assertTrue(matches[0].blockIndex < matches[1].blockIndex)
    }
}
