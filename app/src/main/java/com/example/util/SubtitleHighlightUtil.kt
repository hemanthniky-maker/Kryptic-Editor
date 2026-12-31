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

    /**
     * Maps AI-suggested emphasis words (case-insensitive, punctuation-trimmed)
     * to exact word indices in [text], capped at 2 words per cue for readability.
     */
    fun indicesForHighlightWords(text: String, highlightWords: List<String>): Set<Int> {
        if (text.isBlank() || highlightWords.isEmpty()) return emptySet()
        val targets = highlightWords
            .map { it.trim().trim(*PUNCTUATION_CHARS).lowercase() }
            .filter { it.length >= 2 }
            .toSet()
        if (targets.isEmpty()) return emptySet()
        val spans = extractWordSpans(text)
        val matched = linkedSetOf<Int>()
        for (ws in spans) {
            val norm = ws.word.trim(*PUNCTUATION_CHARS).lowercase()
            if (norm in targets) {
                matched.add(ws.index)
                if (matched.size >= 2) break
            }
        }
        return matched
    }

    private val PUNCTUATION_CHARS = charArrayOf('.', ',', '!', '?', ';', ':', '"', '\'', '(', ')', '[', ']', '—', '–', '-')
}
