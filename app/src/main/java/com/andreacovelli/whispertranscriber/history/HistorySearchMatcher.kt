package com.andreacovelli.whispertranscriber.history

import java.text.Normalizer

/**
 * Finds what the history search matched: words starting with a searched term, ignoring case and accents as the
 * search index does.
 */
internal class HistorySearchMatcher private constructor(private val regex: Regex) {
    fun findFirst(text: String): IntRange? = regex.find(foldForSearch(text))?.range

    // Regex.findAll creates a matcher per match, and on Android each one copies the whole text.
    fun findAll(text: String): List<IntRange> = buildList {
        val matcher = regex.toPattern().matcher(foldForSearch(text))
        while (matcher.find()) add(matcher.start()..<matcher.end())
    }

    companion object {
        /** Null when [rawQuery] has no searchable term. */
        fun of(rawQuery: String): HistorySearchMatcher? {
            val terms = extractHistorySearchTokens(rawQuery).map(::foldForSearch).distinct()
            if (terms.isEmpty()) return null
            // Text may store an accent as a separate combining mark, which the index also ignores. Other marks, such
            // as Arabic vowels, separate words there.
            val pattern = terms.sortedByDescending(String::length).joinToString("|") { term ->
                term.map { char -> Regex.escape(char.toString()) + "[$ACCENTS]*" }.joinToString("")
            }
            return HistorySearchMatcher(Regex("(?<![\\p{L}\\p{N}$ACCENTS])(?:$pattern)"))
        }
    }
}

/** Lowercases and removes accents one character at a time, so positions in the result also apply to [text]. */
internal fun foldForSearch(text: String): String {
    val folded = CharArray(text.length) { index ->
        val char = text[index]
        if (char.code < FIRST_NON_ASCII) char.lowercaseChar() else foldCharacter(char)
    }
    return String(folded)
}

private fun foldCharacter(char: Char): Char {
    if (char.isSurrogate()) return char
    val decomposed = Normalizer.normalize(char.toString(), Normalizer.Form.NFD)
    // Characters that decompose into more letters, such as Hangul syllables, stay whole.
    val base = if (decomposed.drop(1).all(Char::isCombiningMark)) decomposed.first() else char
    // Through upper case, so that variants such as a final sigma become the same letter.
    return base.uppercaseChar().lowercaseChar()
}

private fun Char.isCombiningMark(): Boolean = category == CharCategory.NON_SPACING_MARK ||
    category == CharCategory.COMBINING_SPACING_MARK ||
    category == CharCategory.ENCLOSING_MARK

private const val FIRST_NON_ASCII = 0x80
private const val ACCENTS = "\\u0300-\\u0331"
