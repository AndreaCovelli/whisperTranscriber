package com.andreacovelli.whispertranscriber.history

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TextPreviewTest {
    private val filler = "word ".repeat(400)

    @Test
    fun blankText_hasNoPreview() {
        assertNull(buildTextPreview(" \n "))
    }

    @Test
    fun withoutASearch_showsTheStartOnOneLine() {
        assertEquals("First line second line", buildTextPreview("\n First line\n\n  second line\n")?.text)
        assertTrue(checkNotNull(buildTextPreview(filler)).text.length <= 400)
    }

    @Test
    fun matchNearTheStart_keepsTheStart() {
        val preview = checkNotNull(buildTextPreview("The budget meeting", HistorySearchMatcher.of("budget")))

        assertEquals("The budget meeting", preview.text)
        assertEquals(listOf("budget"), preview.matches.map(preview.text::substring))
    }

    @Test
    fun matchFarInTheText_startsThePreviewJustBeforeIt() {
        val preview = checkNotNull(buildTextPreview("$filler Perché no", HistorySearchMatcher.of("perche")))

        assertTrue(preview.text, preview.text.startsWith("…word"))
        assertEquals(listOf("Perché"), preview.matches.map(preview.text::substring))
        assertTrue(preview.matches.first().first <= 41)
    }

    @Test
    fun matchAfterALongWord_startsThePreviewAtTheMatch() {
        val preview = checkNotNull(buildTextPreview("x".repeat(500) + "-budget", HistorySearchMatcher.of("budget")))

        assertEquals("…budget", preview.text)
        assertEquals(listOf(1..6), preview.matches)
    }
}
