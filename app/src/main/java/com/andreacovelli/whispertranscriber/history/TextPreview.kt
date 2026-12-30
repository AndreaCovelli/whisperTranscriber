package com.andreacovelli.whispertranscriber.history

import com.andreacovelli.whispertranscriber.data.TranscriptionHistory

/** A short excerpt of a transcript or summary, with the positions of searched words in it. */
internal data class TextPreview(val text: String, val matches: List<IntRange> = emptyList())

/**
 * Returns the start of [text], or the part around its first match when the start does not show one. Line breaks
 * become spaces so the match is always within the first lines. Null when there is nothing to show.
 */
internal fun buildTextPreview(text: String, matcher: HistorySearchMatcher? = null): TextPreview? {
    val firstNonBlank = text.indexOfFirst { !it.isWhitespace() }
    if (firstNonBlank == -1) return null
    val match = matcher?.findFirst(text)
    val start = if (match == null || match.first - firstNonBlank <= VISIBLE_FROM_START) {
        firstNonBlank
    } else {
        val contextStart = match.first - CONTEXT_BEFORE_MATCH
        // Begins at a whole word when there is one before the match.
        (contextStart until match.first).firstOrNull { text[it].isWhitespace() }?.plus(1) ?: match.first
    }
    val excerpt = text.substring(start, minOf(text.length, start + PREVIEW_LENGTH)).trim().replace(WHITESPACE, " ")
    val preview = if (start == firstNonBlank) excerpt else "…$excerpt"
    return TextPreview(preview, matcher?.findAll(preview).orEmpty())
}

private val WHITESPACE = Regex("""\s+""")
private const val VISIBLE_FROM_START = 80
private const val CONTEXT_BEFORE_MATCH = 40
internal const val PREVIEW_LENGTH = 400

/** What the history list shows of a saved item; the full texts stay in the database. */
internal data class HistoryPreview(
    val id: Int,
    val timestamp: Long,
    val language: String,
    val durationMs: Long,
    val title: TextPreview,
    val transcript: TextPreview?,
    val summary: TextPreview?,
)

internal fun TranscriptionHistory.toPreview(matcher: HistorySearchMatcher?): HistoryPreview = HistoryPreview(
    id = id,
    timestamp = timestamp,
    language = language,
    durationMs = durationMs,
    title = TextPreview(displayName, matcher?.findAll(displayName).orEmpty()),
    transcript = buildTextPreview(text, matcher),
    summary = buildTextPreview(summary, matcher),
)
