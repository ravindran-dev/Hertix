package dev.ravindran.ythub.mobile

import kotlin.math.abs

/** Pure duplicate and cleanup detection. Nothing here deletes or changes anything. */
internal object DuplicateFinder {
    const val LOW_BITRATE = 96_000L
    private const val SAME_DURATION_MS = 2_000L
    /** Upload noise that does not make it a different recording. Remix, live, etc. are deliberately kept. */
    private val noise = setOf("official", "video", "audio", "lyric", "lyrics", "lyrical", "hd", "4k", "mp3", "full", "song")

    fun key(value: String): String = value.lowercase().split(Regex("[^\\p{L}\\p{M}\\p{N}]+"))
        .filter { it.isNotBlank() && it !in noise }.joinToString(" ")

    /** Same title, artist and length: probably the same recording, for the user to judge. */
    fun likely(tracks: List<LocalTrack>): List<List<LocalTrack>> = tracks
        .filter { it.available && key(it.title).isNotBlank() && it.durationMs > 0 }
        .groupBy { key(it.title) to key(it.artist) }.values
        .flatMap { same ->
            val clusters = mutableListOf<MutableList<LocalTrack>>()
            same.sortedBy { it.durationMs }.forEach { track ->
                val cluster = clusters.lastOrNull()
                if (cluster != null && abs(cluster.first().durationMs - track.durationMs) <= SAME_DURATION_MS) cluster.add(track)
                else clusters.add(mutableListOf(track))
            }
            clusters.filter { it.size > 1 }
        }

    /** [checksum] is only called for files whose size collides with another file. */
    fun exact(tracks: List<LocalTrack>, checksum: (LocalTrack) -> String?): List<List<LocalTrack>> = tracks
        .filter { it.available && it.bytes > 0 }.groupBy { it.bytes }.values.filter { it.size > 1 }
        .flatMap { sameSize -> sameSize.mapNotNull { t -> checksum(t)?.let { it to t } }.groupBy({ it.first }, { it.second }).values.filter { it.size > 1 } }

    fun issues(track: LocalTrack): List<String> = listOfNotNull(
        "File missing".takeIf { !track.available },
        "No artwork".takeIf { track.artwork.isBlank() },
        "No artist".takeIf { track.artist.isBlank() || track.artist == "Unknown artist" },
        "No album".takeIf { track.album.isBlank() || track.album == "Unknown album" },
        "Low bitrate".takeIf { track.bitrate in 1 until LOW_BITRATE },
    )

    /** Keeping one copy must not empty playlists or lose favorites that pointed at the others. */
    fun replaceReferences(state: MusicState, keep: String, drop: Set<String>): MusicState = state.copy(
        playlists = state.playlists.map { p -> if (p.tracks.none { it in drop }) p else p.copy(tracks = p.tracks.map { if (it in drop) keep else it }.distinct()) },
        favorites = if (state.favorites.any { it in drop }) state.favorites - drop + keep else state.favorites,
    )
}
