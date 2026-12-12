package dev.ravindran.ythub.mobile

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService.LibraryParams
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionError
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.io.File

/** Browsing, search, queue resolution and resume-from-headset for the single playback session. */
@androidx.annotation.OptIn(UnstableApi::class)
internal class LibraryCallback(private val context: Context) : MediaLibrarySession.Callback {
    private val scope = CoroutineScope(Dispatchers.Main.immediate)
    private val cars = setOf(
        "com.google.android.projection.gearhead", "com.google.android.carassistant",
        "com.google.android.googlequicksearchbox", "com.android.bluetooth",
    )

    /** Library titles are private: only this app, the system and car surfaces may list them. */
    private fun mayBrowse(controller: MediaSession.ControllerInfo) =
        controller.isTrusted || controller.packageName == context.packageName || controller.packageName in cars

    private fun <T> whenReady(block: (MusicState) -> T): ListenableFuture<T> {
        val result = SettableFuture.create<T>()
        scope.launch {
            MusicRepository.ready.first { it }
            runCatching { block(MusicRepository.state.value) }.onSuccess { result.set(it) }.onFailure { result.setException(it) }
        }
        return result
    }

    private fun folderItem(folder: LibraryTree.Folder) = MediaItem.Builder().setMediaId(folder.id)
        .setMediaMetadata(MediaMetadata.Builder().setTitle(folder.title).setIsBrowsable(true).setIsPlayable(false)
            .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_MIXED).build())
        .build()

    /** Browsers live in other processes, so artwork needs a readable content URI. */
    private fun browseItem(track: LocalTrack, mediaId: String, browser: String): MediaItem {
        val item = track.asMediaItem()
        val art = File(track.artwork).takeIf { track.artwork.isNotEmpty() && it.isFile }?.let { file ->
            runCatching {
                FileProvider.getUriForFile(context, "${context.packageName}.files", file)
                    .also { context.grantUriPermission(browser, it, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            }.getOrNull()
        }
        return MediaItem.Builder().setMediaId(mediaId)
            .setMediaMetadata(item.mediaMetadata.buildUpon().setArtworkUri(art).setIsBrowsable(false).build()).build()
    }

    override fun onGetLibraryRoot(session: MediaLibrarySession, browser: MediaSession.ControllerInfo, params: LibraryParams?): ListenableFuture<LibraryResult<MediaItem>> =
        Futures.immediateFuture(
            if (mayBrowse(browser)) LibraryResult.ofItem(folderItem(LibraryTree.Folder(LibraryTree.ROOT, "HERTIX")), params)
            else LibraryResult.ofError(SessionError.ERROR_PERMISSION_DENIED)
        )

    override fun onGetChildren(session: MediaLibrarySession, browser: MediaSession.ControllerInfo, parentId: String, page: Int, pageSize: Int, params: LibraryParams?): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> =
        whenReady { state ->
            if (!mayBrowse(browser)) return@whenReady LibraryResult.ofError<ImmutableList<MediaItem>>(SessionError.ERROR_PERMISSION_DENIED)
            val items = when (parentId) {
                LibraryTree.ROOT -> page(LibraryTree.folders, page, pageSize, ::folderItem)
                "playlists" -> page(LibraryTree.playlistFolders(state), page, pageSize, ::folderItem)
                else -> page(LibraryTree.tracks(parentId, state), page, pageSize) { browseItem(it, LibraryTree.childId(parentId, it.id), browser.packageName) }
            }
            LibraryResult.ofItemList(ImmutableList.copyOf(items), params)
        }

    private fun <T> page(source: List<T>, page: Int, size: Int, map: (T) -> MediaItem): List<MediaItem> =
        source.drop((page.toLong() * size).coerceAtMost(source.size.toLong()).toInt()).take(size).map(map)

    override fun onGetItem(session: MediaLibrarySession, browser: MediaSession.ControllerInfo, mediaId: String): ListenableFuture<LibraryResult<MediaItem>> =
        whenReady { state ->
            val folder = LibraryTree.folder(mediaId, state)
            val track = state.tracks.firstOrNull { it.id == LibraryTree.trackId(mediaId) && it.available }
            when {
                !mayBrowse(browser) -> LibraryResult.ofError<MediaItem>(SessionError.ERROR_PERMISSION_DENIED)
                folder != null -> LibraryResult.ofItem(folderItem(folder), null)
                track != null -> LibraryResult.ofItem(browseItem(track, mediaId, browser.packageName), null)
                else -> LibraryResult.ofError(SessionError.ERROR_BAD_VALUE)
            }
        }

    override fun onSearch(session: MediaLibrarySession, browser: MediaSession.ControllerInfo, query: String, params: LibraryParams?): ListenableFuture<LibraryResult<Void>> =
        whenReady { state ->
            if (!mayBrowse(browser)) return@whenReady LibraryResult.ofError<Void>(SessionError.ERROR_PERMISSION_DENIED)
            session.notifySearchResultChanged(browser, query, LibraryTree.search(query, state).size, params)
            LibraryResult.ofVoid()
        }

    override fun onGetSearchResult(session: MediaLibrarySession, browser: MediaSession.ControllerInfo, query: String, page: Int, pageSize: Int, params: LibraryParams?): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> =
        whenReady { state ->
            if (!mayBrowse(browser)) return@whenReady LibraryResult.ofError<ImmutableList<MediaItem>>(SessionError.ERROR_PERMISSION_DENIED)
            val found = page(LibraryTree.search(query, state), page, pageSize) { browseItem(it, it.id, browser.packageName) }
            LibraryResult.ofItemList(ImmutableList.copyOf(found), params)
        }

    /** Controllers may send bare ids or a voice query; the player needs the local file URIs. */
    private fun resolve(items: List<MediaItem>, state: MusicState): List<MediaItem> {
        val byId = state.tracks.filter { it.available }.associateBy { it.id }
        return items.flatMap { item ->
            val query = item.requestMetadata.searchQuery
            when {
                item.localConfiguration != null -> listOf(item)
                query != null -> LibraryTree.search(query, state).map { it.asMediaItem() }
                else -> listOfNotNull(byId[LibraryTree.trackId(item.mediaId)]?.asMediaItem())
            }
        }
    }

    override fun onAddMediaItems(mediaSession: MediaSession, controller: MediaSession.ControllerInfo, mediaItems: MutableList<MediaItem>): ListenableFuture<MutableList<MediaItem>> {
        if (mediaItems.all { it.localConfiguration != null }) return Futures.immediateFuture(mediaItems)
        return whenReady { resolve(mediaItems, it).toMutableList() }
    }

    override fun onSetMediaItems(mediaSession: MediaSession, controller: MediaSession.ControllerInfo, mediaItems: MutableList<MediaItem>, startIndex: Int, startPositionMs: Long): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
        if (mediaItems.all { it.localConfiguration != null })
            return Futures.immediateFuture(MediaSession.MediaItemsWithStartPosition(mediaItems, startIndex, startPositionMs))
        return whenReady { state ->
            val expanded = mediaItems.singleOrNull()?.takeIf { it.requestMetadata.searchQuery == null }?.let { LibraryTree.expand(it.mediaId, state) }
            if (expanded != null) MediaSession.MediaItemsWithStartPosition(expanded.first.map { it.asMediaItem() }, expanded.second, startPositionMs)
            else MediaSession.MediaItemsWithStartPosition(resolve(mediaItems, state), startIndex, startPositionMs)
        }
    }

    /** Headset or car "play" after the app was closed. */
    override fun onPlaybackResumption(mediaSession: MediaSession, controller: MediaSession.ControllerInfo): ListenableFuture<MediaSession.MediaItemsWithStartPosition> =
        whenReady { saved ->
            val (queue, index) = MusicRules.restore(saved.queue, saved.queueIndex, saved.tracks)
            val byId = saved.tracks.associateBy { it.id }
            val media = queue.mapNotNull { byId[it]?.asMediaItem() }
            require(media.isNotEmpty()) { "Nothing to resume" }
            MediaSession.MediaItemsWithStartPosition(media, index, if (saved.settings.rememberPosition) saved.position.coerceAtLeast(0) else 0)
        }
}
