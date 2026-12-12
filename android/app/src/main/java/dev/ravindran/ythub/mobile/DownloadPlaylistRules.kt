package dev.ravindran.ythub.mobile

/** A null choice preserves the global behavior of older download-history records. */
internal fun DownloadItem.createsLibraryPlaylist(default: Boolean): Boolean =
    audio && media.playlist && (createLibraryPlaylist ?: default)

internal fun DownloadItem.exportsIndividualFiles(default: Boolean): Boolean =
    !media.playlist || options.keepFolder || !options.autoZip || createsLibraryPlaylist(default)

internal fun DownloadItem.hasImportableAudio(): Boolean = audio &&
    (state == "Completed" || (state == "Failed" && createLibraryPlaylist == true && uris.isNotEmpty()))

internal fun DownloadItem.orderedAudioUris(): List<String> {
    val order = playlistFileOrder.orEmpty()
    if (order.isEmpty()) return uris
    val byName = exportedNames.zip(uris).toMap()
    return order.mapNotNull { byName[it] }
}

/** Resolve the source video from yt-dlp's stable video ID embedded in the exported filename. */
internal fun DownloadItem.sourceVideoUrl(uri: String): String {
    if (!media.playlist) return media.url
    val index = uris.indexOf(uri)
    val filename = exportedNames.getOrNull(index).orEmpty()
    val videoId = Regex("\\[([A-Za-z0-9_-]{11})]\\.").find(filename)?.groupValues?.getOrNull(1)
    return media.entries.firstOrNull { playlistEntryKey(it) == videoId }?.url.orEmpty()
}

/** Stable download identity makes rescans/retries idempotent and preserves user renames. */
internal fun MusicState.withDownloadPlaylist(job: DownloadItem, orderedIds: List<String>): MusicState {
    if (!job.createsLibraryPlaylist(settings.downloadPlaylists) || orderedIds.isEmpty()) return this
    val id = "download-${job.id}"
    val existing = playlists.find { it.id == id }
    if (existing != null && (existing.sourceTracks == null || existing.sourceTracks == orderedIds)) {
        return copy(playlists = playlists.map { if (it.id == id) it.copy(sourceTracks = orderedIds) else it })
    }
    val previousSource = existing?.sourceTracks.orEmpty().toSet()
    val manuallyRemoved = previousSource - existing?.tracks.orEmpty().toSet()
    val current = existing?.tracks.orEmpty()
    val reordered = current.filter { it in previousSource } != existing?.sourceTracks.orEmpty().filter { it in current }
    val tracks = if (reordered) {
        // The user arranged this playlist: keep that order and add new arrivals at the end.
        val kept = current.filter { it in orderedIds || it !in previousSource }
        kept + orderedIds.filterNot { it in kept || it in manuallyRemoved }
    } else orderedIds.filterNot { it in manuallyRemoved } + current.filterNot { it in previousSource }
    val playlist = LocalPlaylist(id, existing?.name ?: job.libraryPlaylistName?.trim()?.takeIf { it.isNotEmpty() } ?: job.media.title,
        tracks, job.id, orderedIds)
    return copy(playlists = if (existing == null) playlists + playlist else playlists.map { if (it.id == id) playlist else it })
}
