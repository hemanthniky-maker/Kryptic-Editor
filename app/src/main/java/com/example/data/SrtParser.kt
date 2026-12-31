package com.example.data

import com.example.model.EditorTextOverlay
import java.util.Locale

data class SrtCue(
    val startMs: Long,
    val endMs: Long,
    val text: String,
    val speakerId: Int = 1
)

object SrtParser {
    private val timestampLineRegex = Regex(
        """(\d{1,2}:)?(\d{2}):(\d{2})[,.](\d{1,3})\s*-->\s*(\d{1,2}:)?(\d{2}):(\d{2})[,.](\d{1,3})"""
    )
    private val vttVoiceTagRegex = Regex("""^\s*<v\s+(?:Speaker\s+)?(\d+)[^>]*>\s*""", RegexOption.IGNORE_CASE)
    private val bracketSpeakerRegex = Regex("""^\s*\[(?:S|Speaker\s*)(\d+)]\s*:?\s*""", RegexOption.IGNORE_CASE)
    private val colonSpeakerRegex = Regex("""^\s*Speaker\s+(\d+)\s*:\s*""", RegexOption.IGNORE_CASE)
    private val htmlTagRegex = Regex("""<[^>]+>""")

    fun speakerColorFor(speakerId: Int): Long = when (speakerId.coerceIn(1, 6)) {
        1 -> 0xFFFFFFFFL // Crisp White (Speaker 1)
        2 -> 0xFFFFD54FL // Warm Gold (Speaker 2)
        3 -> 0xFF56D4C2L // Teal (Speaker 3)
        4 -> 0xFFFF8A65L // Coral (Speaker 4)
        5 -> 0xFFB39DDBL // Lavender (Speaker 5)
        else -> 0xFF81C784L // Mint (Speaker 6)
    }

    fun extractSpeakerAndCleanText(rawBody: String): Pair<Int, String> {
        var working = rawBody
        var speaker = 1
        vttVoiceTagRegex.find(working)?.let { m ->
            speaker = (m.groupValues[1].toIntOrNull() ?: 1).coerceIn(1, 6)
            working = working.removeRange(m.range)
        }
        val cleanedHtml = htmlTagRegex.replace(working, "").trim()
        bracketSpeakerRegex.find(cleanedHtml)?.let { m ->
            speaker = (m.groupValues[1].toIntOrNull() ?: speaker).coerceIn(1, 6)
            return speaker to cleanedHtml.removeRange(m.range).trim()
        }
        colonSpeakerRegex.find(cleanedHtml)?.let { m ->
            speaker = (m.groupValues[1].toIntOrNull() ?: speaker).coerceIn(1, 6)
            return speaker to cleanedHtml.removeRange(m.range).trim()
        }
        return speaker to cleanedHtml
    }

    fun parse(rawContent: String): List<SrtCue> {
        val normalized = rawContent
            .replace("\uFEFF", "")
            .replace("\r\n", "\n")
            .replace('\r', '\n')
        if (normalized.isBlank()) return emptyList()

        val blocks = normalized.split(Regex("""\n{2,}"""))
        val cues = mutableListOf<SrtCue>()
        for (block in blocks) {
            val lines = block.lines().map { it.trimEnd() }.filter { it.isNotBlank() }
            if (lines.isEmpty()) continue
            val firstUpper = lines.first().trim().uppercase()
            if (firstUpper.startsWith("WEBVTT") || firstUpper.startsWith("NOTE")) continue

            val arrowIdx = lines.indexOfFirst { timestampLineRegex.containsMatchIn(it) }
            if (arrowIdx < 0) continue

            val match = timestampLineRegex.find(lines[arrowIdx]) ?: continue
            val startMs = parseTimestampParts(
                hoursGroup = match.groupValues[1],
                minutesGroup = match.groupValues[2],
                secondsGroup = match.groupValues[3],
                millisGroup = match.groupValues[4]
            )
            val endMsRaw = parseTimestampParts(
                hoursGroup = match.groupValues[5],
                minutesGroup = match.groupValues[6],
                secondsGroup = match.groupValues[7],
                millisGroup = match.groupValues[8]
            )
            val endMs = endMsRaw.coerceAtLeast(startMs + 120L)

            val rawBody = lines.drop(arrowIdx + 1).joinToString("\n")
            val (speakerId, cleanBody) = extractSpeakerAndCleanText(rawBody)
            if (cleanBody.isBlank()) continue

            cues += SrtCue(startMs = startMs, endMs = endMs, text = cleanBody, speakerId = speakerId)
        }

        // Sort chronologically and ensure non-overlapping bounds without dropping fast consecutive cues
        val sorted = cues.sortedBy { it.startMs }
        val resolved = mutableListOf<SrtCue>()
        for (cue in sorted) {
            val prevEnd = resolved.lastOrNull()?.endMs ?: 0L
            val safeStart = cue.startMs.coerceAtLeast(prevEnd)
            val safeEnd = cue.endMs.coerceAtLeast(safeStart + 120L)
            resolved += cue.copy(startMs = safeStart, endMs = safeEnd)
        }
        return resolved
    }

    fun formatSrt(cues: List<SrtCue>, includeSpeakerTags: Boolean = true): String {
        val valid = cues.filter { it.text.isNotBlank() && it.endMs > it.startMs }
        if (valid.isEmpty()) return ""
        val hasMultiSpeakers = valid.any { it.speakerId > 1 }
        return buildString {
            valid.forEachIndexed { idx, cue ->
                append(idx + 1).append('\n')
                append(formatTimestampMs(cue.startMs))
                append(" --> ")
                append(formatTimestampMs(cue.endMs))
                append('\n')
                val clean = cue.text.replace('\r', ' ').replace('\n', ' ').replace("-->", "->").trim()
                if (includeSpeakerTags && hasMultiSpeakers) {
                    append("[S").append(cue.speakerId.coerceIn(1, 6)).append("] ").append(clean)
                } else {
                    append(clean)
                }
                append("\n\n")
            }
        }
    }

    fun formatTimestampMs(totalMs: Long): String {
        val safeMs = totalMs.coerceAtLeast(0L)
        val hrs = safeMs / 3_600_000L
        val mins = (safeMs % 3_600_000L) / 60_000L
        val secs = (safeMs % 60_000L) / 1000L
        val ms = safeMs % 1000L
        return String.format(Locale.US, "%02d:%02d:%02d,%03d", hrs, mins, secs, ms)
    }

    fun toOverlays(cues: List<SrtCue>, trackId: String): List<EditorTextOverlay> {
        val hasMultiSpeaker = cues.any { it.speakerId > 1 }
        return cues.map { cue ->
            EditorTextOverlay(
                trackId = trackId,
                text = cue.text,
                startMs = cue.startMs,
                endMs = cue.endMs,
                normalizedX = 0.50f,
                normalizedY = 0.78f,
                fontSizeSp = 18f,
                colorHex = if (hasMultiSpeaker) speakerColorFor(cue.speakerId) else 0xFFFFFFFFL,
                hasBackgroundPill = true,
                pillColorHex = 0xFF08080AL,
                pillOpacity = 0.78f,
                pillCornerRadiusFactor = 0.30f,
                pillPaddingHFactor = 0.55f,
                pillPaddingVFactor = 0.25f,
                isSubtitle = true,
                speakerId = cue.speakerId
            )
        }
    }

    private fun parseTimestampParts(
        hoursGroup: String,
        minutesGroup: String,
        secondsGroup: String,
        millisGroup: String
    ): Long {
        val hours = hoursGroup.trimEnd(':').toLongOrNull() ?: 0L
        val mins = minutesGroup.toLongOrNull() ?: 0L
        val secs = secondsGroup.toLongOrNull() ?: 0L
        val paddedMillis = millisGroup.padEnd(3, '0').take(3).toLongOrNull() ?: 0L
        return ((hours * 3600L + mins * 60L + secs) * 1000L) + paddedMillis
    }
}
