package dev.ravindran.ythub.mobile

/** Lists derived from persisted listening data. They never modify user playlists. */
internal object SmartPlaylists {
    const val MOST_PLAYED = "Most Played"
    const val NEVER_PLAYED = "Never Played"
    const val FORGOTTEN = "Forgotten Favorites"
    const val NEW_DOWNLOADS = "Recently Downloaded"
    const val MOST_SKIPPED = "Most Skipped"
    val names = listOf(MOST_PLAYED, NEVER_PLAYED, FORGOTTEN, NEW_DOWNLOADS, MOST_SKIPPED)
    const val FORGOTTEN_AFTER_MS = 30L * 86_400_000L
    const val LIMIT = 100
    private const val MIN_SKIPS = 2

    /** Deterministically ordered: ties fall back to title, then id. */
    fun tracks(name: String, state: MusicState, now: Long = System.currentTimeMillis()): List<LocalTrack> {
        val tie = compareBy<LocalTrack> { it.title.lowercase() }.thenBy { it.id }
        fun record(t: LocalTrack) = state.history[t.id] ?: PlayRecord()
        return when (name) {
            MOST_PLAYED -> state.tracks.filter { record(it).count > 0 }
                .sortedWith(compareByDescending<LocalTrack> { record(it).count }.then(tie)).take(LIMIT)
            NEVER_PLAYED -> state.tracks.filter { record(it).count == 0 }
                .sortedWith(compareByDescending<LocalTrack> { it.added }.then(tie))
            FORGOTTEN -> state.tracks.filter { it.id in state.favorites && now - record(it).lastPlayed >= FORGOTTEN_AFTER_MS }
                .sortedWith(compareBy<LocalTrack> { record(it).lastPlayed }.then(tie))
            NEW_DOWNLOADS -> state.tracks.filter { it.downloadId != null }
                .sortedWith(compareByDescending<LocalTrack> { it.added }.then(tie)).take(LIMIT)
            MOST_SKIPPED -> state.tracks.filter { record(it).skips >= MIN_SKIPS }
                .sortedWith(compareByDescending<LocalTrack> { record(it).skips }.then(tie)).take(LIMIT)
            else -> emptyList()
        }
    }
}
