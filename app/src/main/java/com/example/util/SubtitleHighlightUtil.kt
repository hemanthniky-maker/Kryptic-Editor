package com.example.util

/**
 * Computes consistent word tokens and character spans so live preview highlighting
 * and exported video rendering match word-for-word.
 */
object SubtitleHighlightUtil {
    private val wordRegex = Regex("""\S+""")

    data class WordSpan(
        val index: Int,
        val word: String,
        val start: Int,
        val end: Int
    )

    fun extractWordSpans(text: String): List<WordSpan> {
        if (text.isEmpty()) return emptyList()
        return wordRegex.findAll(text).mapIndexed { idx, match ->
            WordSpan(
                index = idx,
                word = match.value,
                start = match.range.first,
                end = match.range.last + 1
            )
        }.toList()
    }

    fun toggleWordIndex(current: Set<Int>, index: Int): Set<Int> {
        if (index < 0) return current
        return if (index in current) current - index else current + index
    }
}
