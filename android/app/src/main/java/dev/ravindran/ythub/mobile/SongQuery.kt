package dev.ravindran.ythub.mobile

/**
 * Finds the song name inside an upload-style title such as
 * "Full_Video_KANIMAA_-_RETRO_Suriya_..._128k" or "Veezha Veera Lyrical (Tamil) | OM | Dhanush".
 * A plain title comes back unchanged.
 */
internal object SongQuery {
    private val bitrate = Regex("\\b\\d{2,3}\\s?k(bps)?\\b", RegexOption.IGNORE_CASE)
    private val channel = Regex("^\\s*@\\S+\\s+-\\s+")
    private val leading = Regex("^\\s*(full\\s+video(\\s+song)?|video\\s+song|official\\s+(music\\s+)?video|lyrical|full\\s+song)\\s*[:\\-]?\\s+", RegexOption.IGNORE_CASE)
    /** Everything from one of these words on is description, not the song's name. */
    private val marker = Regex("[(\\[]?\\s*\\b(lyrical|lyric\\s+video|video\\s+song|music\\s+video|full\\s+video|official\\s+(music\\s+)?video|video|lyric)\\b", RegexOption.IGNORE_CASE)
    private val brackets = Regex("\\([^()]*\\)|\\[[^\\[\\]]*]")

    /** [exact] candidates are the title itself; the others are guesses that need a matching length. */
    data class Candidate(val title: String, val exact: Boolean)

    private val instrumental = Regex("\\b(instrumental|bgm|karaoke)\\b", RegexOption.IGNORE_CASE)
    fun isInstrumental(raw: String) = instrumental.containsMatchIn(raw.replace('_', ' '))

    /** Real timing moves forward: most lines have a time of their own. */
    fun progresses(times: List<Long>) = times.isNotEmpty() && times.distinct().size * 2 > times.size

    const val SAME_LENGTH_SECONDS = 3.0

    /** Index of the median start time, so one badly timed upload is not picked. */
    fun typical(firstLineMs: List<Long>): Int = firstLineMs.indices.sortedBy { firstLineMs[it] }.let { it[it.size / 2] }

    fun candidates(raw: String): List<Candidate> {
        var text = raw.replace('_', ' ').replace(bitrate, " ").replace(channel, "").replace(leading, "")
        text = text.split('|').map { it.trim() }.firstOrNull { it.isNotEmpty() }.orEmpty()
        marker.find(text)?.let { found ->
            val before = text.substring(0, found.range.first).trim()
            if (before.length >= 2) text = before
        }
        var previous: String
        do { previous = text; text = text.replace(brackets, " ") } while (text != previous)
        text = text.replace(Regex("\\s+"), " ").trim().trim('-', '(', '[', ':', ' ')
        if (text.isEmpty()) return listOf(Candidate(raw.trim(), true))

        val parts = text.split(Regex("\\s+-\\s+")).map { it.trim() }.filter { it.length >= 2 }
        if (parts.size >= 2) {
            // "Film - Song" puts the song last; "Song - Film and cast" puts it first.
            val last = parts.last(); val first = parts.first()
            val ordered = if (last.split(' ').size <= 4) listOf(last, first) else listOf(first, last)
            return listOf(Candidate(ordered[0], true), Candidate(ordered[1], false))
        }
        val words = text.split(' ')
        // A long run with no separator is usually the song name followed by credits.
        val prefixes = if (words.size > 5) listOf(2, 3).map { Candidate(words.take(it).joinToString(" "), false) } else emptyList()
        return listOf(Candidate(text, true)) + prefixes
    }
}
