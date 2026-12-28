package com.andreacovelli.whispertranscriber.history

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HistorySearchMatcherTest {
    @Test
    fun matchesOnlyTheStartOfWords() {
        assertEquals(listOf("alpha", "beta"), matches("alpha beta", "xalpha alphabet xbeta beta"))
    }

    @Test
    fun ignoresCaseAndAccentsInBothTheQueryAndTheText() {
        assertEquals(listOf("Perché", "PERCHE"), matches("perche", "Perché no? PERCHE sì."))
        assertEquals(listOf("citta"), matches("CITTÀ", "La citta"))
    }

    @Test
    fun includesAccentsStoredAsCombiningMarks() {
        val decomposed = "perche\u0301"

        assertEquals(listOf(decomposed), matches("perché", "Dimmi $decomposed."))
        assertEquals(listOf("e\u0301"), matches("e", "e\u0301 vero"))
    }

    @Test
    fun separatesWordsAndFoldsLettersAsTheSearchIndexDoes() {
        assertEquals(listOf("φως"), matches("ΦΩΣ", "Το φως"))
        assertEquals(listOf("سم"), matches("سم", "ب\u0650سم"))
    }

    @Test
    fun prefersTheLongestTermAtTheSamePosition() {
        assertEquals(listOf("meeting"), matches("meet meeting", "meeting"))
    }

    @Test
    fun treatsPunctuationInTheQueryAsASeparator() {
        assertEquals(listOf("a", "b"), matches("a.b", "a b"))
        assertNull(HistorySearchMatcher.of("*\"()-:"))
        assertNull(HistorySearchMatcher.of("  "))
    }

    @Test
    fun foldingKeepsEveryPosition() {
        val text = "İstanbul ẞ 한국 👋 é"

        assertEquals(text.length, foldForSearch(text).length)
        assertEquals(listOf("é"), matches("e", text))
    }

    private fun matches(query: String, text: String): List<String> =
        checkNotNull(HistorySearchMatcher.of(query)).findAll(text).map(text::substring)
}
