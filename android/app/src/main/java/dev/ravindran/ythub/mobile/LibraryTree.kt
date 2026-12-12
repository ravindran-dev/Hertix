package dev.ravindran.ythub.mobile

/** The browse hierarchy shown to Android Auto, Bluetooth and other media browsers. */
internal object LibraryTree {
    const val ROOT = "root"
    private const val PLAYLIST = "playlist:"
    private const val SEPARATOR = "|"

    data class Folder(val id: String, val title: String)

    val folders = listOf(
        Folder("songs", "Songs"), Folder("playlists", "Playlists"), Folder("favorites", "Favorites"),
        Folder("recent", "Recently Played"), Folder("added", "Recently Added"), Folder("most", "Most Played"),
    )

    fun playlistFolders(state: MusicState) = state.playlists.map { Folder(PLAYLIST + it.id, it.name) }

    fun folder(id: String, state: MusicState): Folder? =
        if (id == ROOT) Folder(ROOT, "HERTIX") else (folders + playlistFolders(state)).firstOrNull { it.id == id }

    /** Playable tracks of one folder; metadata whose file is unavailable is never offered. */
    fun tracks(folder: String, state: MusicState): List<LocalTrack> {
        val available = state.tracks.filter { it.available && !it.uri.startsWith("cloud://") }
        val byId = available.associateBy { it.id }
        return when {
            folder == "songs" -> available.sortedWith(compareBy<LocalTrack> { it.title.lowercase() }.thenBy { it.id })
            folder == "favorites" -> available.filter { it.id in state.favorites }.sortedBy { it.title.lowercase() }
            folder == "recent" -> available.filter { (state.history[it.id]?.lastPlayed ?: 0) > 0 }
                .sortedByDescending { state.history[it.id]?.lastPlayed }.take(50)
            folder == "added" -> available.sortedByDescending { it.added }.take(50)
            folder == "most" -> SmartPlaylists.tracks(SmartPlaylists.MOST_PLAYED, state).filter { it.id in byId }
            folder.startsWith(PLAYLIST) -> state.playlists.firstOrNull { it.id == folder.removePrefix(PLAYLIST) }
                ?.tracks?.mapNotNull { byId[it] }.orEmpty()
            else -> emptyList()
        }
    }

    /** Voice or typed search. A blank query means "play something": the whole library. */
    fun search(query: String, state: MusicState): List<LocalTrack> {
        val songs = tracks("songs", state)
        val words = query.lowercase().split(Regex("\\s+")).filter { it.isNotBlank() }
        if (words.isEmpty()) return songs
        return songs.filter { t -> "${t.title} ${t.artist} ${t.album}".lowercase().let { text -> words.all { it in text } } }
    }

    fun childId(folder: String, trackId: String) = folder + SEPARATOR + trackId
    fun trackId(mediaId: String) = mediaId.substringAfterLast(SEPARATOR)

    /** Choosing one browsed track queues its whole folder, starting there. */
    fun expand(mediaId: String, state: MusicState): Pair<List<LocalTrack>, Int>? {
        if (SEPARATOR !in mediaId) return null
        val list = tracks(mediaId.substringBeforeLast(SEPARATOR), state)
        val index = list.indexOfFirst { it.id == trackId(mediaId) }
        return if (index < 0) null else list to index
    }
}
