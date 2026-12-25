package dev.ravindran.ythub.mobile

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters

/** One album or single on an artist's YouTube Music page. */
internal data class Release(val id: String, val title: String, val artist: String, val year: Int, val playlistId: String)

/** What is worth a notification. Pure decisions, so each one can be tested without a phone. */
internal object AlertRules {
    const val ARTISTS = 12
    private val separators = Regex("\\s*(?:,|;|/|&|\\bfeat\\.?|\\bft\\.?|\\bwith\\b)\\s*", RegexOption.IGNORE_CASE)
    private val remakes = Regex("slowed|reverb|sped up|bass boosted|\\b8d\\b|lo-?fi|karaoke|vocals only|vocal drop|instrumental|jukebox", RegexOption.IGNORE_CASE)
    private val milestones = listOf(100, 250, 500, 1_000, 2_500, 5_000, 10_000, 25_000, 50_000, 100_000)
    private const val DAY = 24L * 60 * 60 * 1000

    /** The artists heard most, counting everyone credited on a song. */
    fun favouriteArtists(state: MusicState, limit: Int = ARTISTS): List<String> {
        val weight = LinkedHashMap<String, Pair<String, Int>>()
        for (track in state.tracks) {
            if (track.id in state.hidden) continue
            val points = 1 + (state.history[track.id]?.count ?: 0) + if (track.id in state.favorites) 5 else 0
            track.artist.removeSuffix(" - Topic").split(separators).map(String::trim)
                .filter { it.length >= 2 && !it.equals("Unknown artist", true) && !it.startsWith("Various", true) }
                .distinctBy(String::lowercase).forEach { name ->
                    val old = weight[name.lowercase()]
                    weight[name.lowercase()] = (old?.first ?: name) to (old?.second ?: 0) + points
                }
        }
        return weight.values.sortedByDescending { it.second }.take(limit).map { it.first }
    }

    /**
     * Pages list the newest first, so only what stands above everything already [seen] is new.
     * Older entries that move into view later are not. A page never seen before is only remembered.
     */
    fun newReleases(shelf: List<Release>, seen: Set<String>?, year: Int): List<Release> {
        if (seen == null) return emptyList()
        val fresh = shelf.takeWhile { it.id !in seen }
        if (fresh.size > 4) return emptyList() // The page itself changed; nobody publishes five in a day.
        return fresh.filter { it.year >= year - 1 && !remakes.containsMatchIn(it.title) }
    }

    /** "Kolar (From "Mr. Bhaarath")" and "Kolar Lyrical | Cast" both start with the same song name. */
    fun inLibrary(title: String, tracks: List<LocalTrack>): Boolean {
        val name = songName(title)
        return name.isNotBlank() && tracks.any { songName(it.title) == name }
    }
    private fun songName(title: String) = title.substringBefore('(').substringBefore('|').substringBefore('[').lowercase().filter { it.isLetterOrDigit() || Character.getType(it).let { type -> type == Character.NON_SPACING_MARK.toInt() || type == Character.COMBINING_SPACING_MARK.toInt() } }

    /** The Sunday that closed the last full week. */
    fun lastSunday(today: LocalDate): LocalDate = today.with(TemporalAdjusters.previous(DayOfWeek.SUNDAY))

    fun milestone(plays: Long): Int = milestones.lastOrNull { it <= plays } ?: 0

    /** A favourite, or a song played at least five times, not heard for a month. */
    fun rediscover(state: MusicState, suggested: Set<String>, now: Long): LocalTrack? = state.tracks
        .filter { track ->
            val record = state.history[track.id]
            track.available && track.id !in state.hidden && track.id !in suggested && record != null &&
                record.lastPlayed in 1..(now - 30 * DAY) && (record.count >= 5 || track.id in state.favorites)
        }.maxByOrNull { state.history[it.id]?.count ?: 0 }
}
