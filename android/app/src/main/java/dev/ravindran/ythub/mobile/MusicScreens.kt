@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class, androidx.compose.foundation.ExperimentalFoundationApi::class)
package dev.ravindran.ythub.mobile

import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.stringResource
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File

private val MusicRed = MobileUi.accent
private val MusicShape = MobileUi.card

@Composable internal fun TrackArtwork(track: LocalTrack?, modifier: Modifier = Modifier, shape: androidx.compose.ui.graphics.Shape = RoundedCornerShape(8.dp)) {
    val identity=track?.album?.takeUnless {it.isBlank() || it=="Unknown album"} ?: track?.artist?.takeUnless {it.isBlank() || it=="Unknown artist"} ?: track?.id.orEmpty()
    val palette=remember(identity) {
        val colors=listOf(Color(0xFF496B70),Color(0xFF58628A),Color(0xFF896456),Color(0xFF725C7D),Color(0xFF697350),Color(0xFF476C86))
        colors[Math.floorMod(identity.hashCode(),colors.size)]
    }
    Box(modifier.clip(shape).background(Brush.linearGradient(listOf(palette,palette.copy(red=palette.red*.38f,green=palette.green*.38f,blue=palette.blue*.38f)))).drawBehind {
        drawCircle(Color.White.copy(alpha=.045f),radius=size.minDimension*.40f,center=Offset(size.width*.78f,size.height*.18f))
        drawCircle(Color.White.copy(alpha=.035f),radius=size.minDimension*.55f,center=Offset(size.width*.10f,size.height*.95f))
    },contentAlignment=Alignment.Center) {
        Image(painterResource(R.drawable.hertix_symbol), "Hertix", Modifier.fillMaxSize(.42f))
        if(track?.artwork?.isNotBlank()==true) AsyncImage(remember(track.artwork) {
            when {
                track.artwork.startsWith("content://") -> Uri.parse(track.artwork)
                track.artwork.startsWith("http://") || track.artwork.startsWith("https://") -> track.artwork
                else -> File(track.artwork)
            }
        },"Album artwork",Modifier.fillMaxSize(),contentScale=androidx.compose.ui.layout.ContentScale.Crop,
            error = painterResource(R.drawable.hertix_symbol), fallback = painterResource(R.drawable.hertix_symbol))
    }
}
@Composable
internal fun LibrarySourceToggle(onOnline: () -> Unit) {
    GlassControlSurface(Modifier.width(114.dp).height(38.dp), shape = RoundedCornerShape(50), tintAlpha = .28f, flexible = false) {
        Row(Modifier.fillMaxSize().padding(3.dp)) {
            Box(Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(50)).background(MusicRed).semantics { selected = true }, contentAlignment = Alignment.Center) {
                Text(stringResource(R.string.ui_offline), style = MaterialTheme.typography.labelMedium, color = Color.White, maxLines = 1)
            }
            Box(Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(50)).clickable(onClick = onOnline), contentAlignment = Alignment.Center) {
                Text(stringResource(R.string.ui_online), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
            }
        }
    }
}

@Composable
private fun SearchSourceSwitch(youtubeSelected: Boolean, onSelectYouTube: () -> Unit, onSelectLibrary: () -> Unit) {
    GlassControlSurface(Modifier.fillMaxWidth().height(46.dp), shape = RoundedCornerShape(50), tintAlpha = .34f, flexible = false) {
        BoxWithConstraints(Modifier.fillMaxSize().padding(4.dp)) {
            val segment = maxWidth / 2
            val target = if (youtubeSelected) 0.dp else segment
            val position by animateDpAsState(target, spring(dampingRatio = .82f, stiffness = 480f), label = "Search source pill")
            Box(Modifier.offset(x = position).width(segment).fillMaxHeight().clip(RoundedCornerShape(50))
                .background(MaterialTheme.colorScheme.glassSelection(.20f)).border(.5.dp, MaterialTheme.colorScheme.glassLine(.10f), RoundedCornerShape(50)))
            Row(Modifier.fillMaxSize()) {
                listOf("YouTube" to onSelectYouTube, "Library" to onSelectLibrary).forEach { (label, action) ->
                    val selected = (label == "YouTube") == youtubeSelected
                    Box(Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(50)).glassTouch(action), contentAlignment = Alignment.Center) {
                        Text(label, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface.copy(alpha = if (selected) 1f else .78f), maxLines = 1)
                    }
                }
            }
        }
    }
}

private data class LibraryRows(val base: List<LocalTrack>, val tracks: List<LocalTrack>)

/** Keeps the latest results so returning from a song/preview does not search again and lose the place. */
private object LastYouTubeSearch {
    var query = ""
    var filter = "all"
    var results: List<YouTubeResult> = emptyList()
}

/** Scroll position of each library section, stored as section, first row and offset. */
private val SectionScrollSaver = androidx.compose.runtime.saveable.listSaver<HashMap<String, LazyListState>, Any>(
    save = { states -> states.flatMap { (key, state) -> listOf(key, state.firstVisibleItemIndex, state.firstVisibleItemScrollOffset) } },
    restore = { saved -> HashMap<String, LazyListState>().apply { saved.chunked(3).forEach { (key, row, offset) -> put(key as String, LazyListState(row as Int, offset as Int)) } } })

@Composable internal fun MusicLibraryScreen(onDetailChanged: (Boolean) -> Unit = {}, onPhoneImportChanged: (Boolean) -> Unit = {}, onPlayer: () -> Unit, onDownload: (String) -> Unit, onPreviewYouTubeVideo: (YouTubeResult) -> Unit = {}, onPreviewYouTubePlaylist: (YouTubeResult) -> Unit = {}, onOpenDownloads: () -> Unit = {}, onNotice: (String) -> Unit = {}, rootRequested: Boolean = false, onRootConsumed: () -> Unit = {}, requestedPlaylist: String? = null, onPlaylistConsumed: () -> Unit = {}, requestedCategory: String? = null, onCategoryConsumed: () -> Unit = {}, searchRequested: Boolean = false, youtubeSearchRequested: Boolean = false, onSearchChanged: (Boolean) -> Unit = {}, onOnline: () -> Unit = {}, onSearchConsumed: () -> Unit = {}, onYoutubeSearchConsumed: () -> Unit = {}, phoneMusicRequested: Boolean = false, onPhoneMusicConsumed: () -> Unit = {}) {
    val libraryFlow = remember { MusicRepository.state.map { it.copy(queue = emptyList(), queueIndex = 0, position = 0, repeat = 0, shuffle = false) }.distinctUntilChanged() }
    val state by libraryFlow.collectAsStateWithLifecycle(initialValue = remember { MusicRepository.state.value })
    val scanning by MusicRepository.scanning.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val pageScroll = LocalPageScroll.current
    LaunchedEffect(Unit) { MusicRepository.restoreMissingArtwork() }
    val dock=LocalDockGlass.current
    DisposableEffect(dock) {onDispose {dock?.scrolling=false}}
    val searchFocus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    var searching by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    val searchPrefs = remember(context) { context.getSharedPreferences("ythub-search-history", android.content.Context.MODE_PRIVATE) }
    var recentSearches by remember { mutableStateOf(searchPrefs.getString("queries", "").orEmpty().split('\n').filter { it.isNotBlank() }) }
    var youtubeMode by rememberSaveable { mutableStateOf(true) }
    var youtubeFilter by rememberSaveable { mutableStateOf("all") }
    var youtubeResults by remember { mutableStateOf(LastYouTubeSearch.results.takeIf { LastYouTubeSearch.query == query.trim() && LastYouTubeSearch.filter == youtubeFilter }.orEmpty()) }
    var youtubeError by remember { mutableStateOf("") }
    var youtubeLoading by remember { mutableStateOf(false) }
    var pendingYouTubeIds by remember { mutableStateOf(setOf<String>()) }
    val downloadJobs by DownloadStore.items.collectAsStateWithLifecycle()
    val downloadJobsByKey = remember(downloadJobs) {
        downloadJobs.groupBy { normalizeYouTubeKey(it.media.url) }
            .mapValues { (_, list) -> list.firstOrNull { !it.terminal } ?: list.first() }
    }
    var category by rememberSaveable { mutableStateOf("Overview") }
    var sort by rememberSaveable { mutableStateOf("Recently added") }
    var source by rememberSaveable { mutableStateOf("All sources") }
    var group by rememberSaveable { mutableStateOf<String?>(null) }
    var playlistId by rememberSaveable { mutableStateOf<String?>(null) }
    // Every section keeps its own place, so closing the player or leaving a playlist returns to the same row.
    val section = "$category:$playlistId:$group"
    val listStates = rememberSaveable(saver = SectionScrollSaver) { HashMap<String, LazyListState>() }
    var listEpoch by remember { mutableIntStateOf(0) }
    val listState = remember(section, searching, listEpoch) { listStates.getOrPut(if (searching) "search" else section) { LazyListState() } }
    LaunchedEffect(listState,dock) {snapshotFlow {listState.isScrollInProgress}.collect {dock?.scrolling=it}}
    var options by remember { mutableStateOf<LocalTrack?>(null) }
    var optionsIndex by remember { mutableIntStateOf(-1) }
    var selected by remember { mutableStateOf(setOf<String>()) }
    var create by remember { mutableStateOf(false) }
    var rename by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    var addTracks by remember { mutableStateOf<List<String>?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }
    var playlistMenu by remember { mutableStateOf(false) }
    var libraryMenu by remember { mutableStateOf(false) }
    var cleanup by remember { mutableStateOf(false) }
    var sharing by remember { mutableStateOf<LocalPlaylist?>(null) }
    var importing by remember { mutableStateOf(false) }
    var devicePicker by rememberSaveable { mutableStateOf(false) }
    var devicePlaylist by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(phoneMusicRequested) {
        if (phoneMusicRequested) { devicePlaylist = null; devicePicker = true; onPhoneMusicConsumed() }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        val destination = devicePlaylist
        scope.launch { val ids = MusicRepository.importAudio(uris); if (destination != null) MusicRepository.addToPlaylist(destination, ids) }
    }
    val zipPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) scope.launch {
        runCatching { MusicRepository.extractPlaylist(uri, "Imported playlist") }.onFailure { MusicRepository.message.value = it.message }
    } }
    LaunchedEffect(rootRequested) {
        if (rootRequested) {
            searching = false; query = ""; category = "Overview"; source = "All sources"
            group = null; playlistId = null; selected = emptySet()
            listStates.clear(); listEpoch++; keyboard?.hide(); focusManager.clearFocus(); onRootConsumed()
        }
    }
    LaunchedEffect(requestedPlaylist) { if (requestedPlaylist != null) { playlistId = requestedPlaylist; category = "Playlists"; searching = false; onPlaylistConsumed() } }
    LaunchedEffect(requestedCategory) { requestedCategory?.let { category = if (it == "Songs") "All Songs" else if (it == "Downloaded") "All Songs" else it; source = if (it == "Downloaded") "Downloaded" else "All sources"; playlistId = null; group = null; searching = false; onCategoryConsumed() } }
    LaunchedEffect(searchRequested) { if (searchRequested) { searching = true; youtubeMode = true; category = "All Songs"; source = "All sources"; playlistId = null; group = null; onSearchConsumed() } }
    LaunchedEffect(youtubeSearchRequested) { if (youtubeSearchRequested) { searching = true; youtubeMode = true; category = "All Songs"; source = "All sources"; playlistId = null; group = null; onYoutubeSearchConsumed() } }
    LaunchedEffect(section) { pageScroll?.reset() }
    // Only a newly opened search takes focus. Coming back from a song leaves the results and keyboard alone.
    var searchOpened by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(searching) {
        onSearchChanged(searching)
        val opening = searching && !searchOpened
        searchOpened = searching
        if (opening) { listState.scrollToItem(0); withFrameNanos { }; searchFocus.requestFocus() }
    }
    LaunchedEffect(query, youtubeMode, youtubeFilter) {
        val trimmed = query.trim()
        if (!youtubeMode || trimmed.length < 2) { youtubeResults = emptyList(); youtubeError = ""; youtubeLoading = false }
        else if (LastYouTubeSearch.query == trimmed && LastYouTubeSearch.filter == youtubeFilter && LastYouTubeSearch.results.isNotEmpty()) { youtubeResults = LastYouTubeSearch.results; youtubeError = ""; youtubeLoading = false }
        else {
            delay(280)
            youtubeLoading = true
            youtubeError = ""
            try {
                youtubeResults = searchYouTube(trimmed, youtubeFilter)
                LastYouTubeSearch.query = trimmed
                LastYouTubeSearch.filter = youtubeFilter
                LastYouTubeSearch.results = youtubeResults
            }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) { youtubeResults = emptyList(); youtubeError = youtubeSearchErrorMessage(e.message) }
            finally { youtubeLoading = false }
        }
    }
    LaunchedEffect(searching, query) {
        val normalized = query.trim()
        if (searching && normalized.length >= 2) {
            delay(650)
            recentSearches = (listOf(normalized) + recentSearches.filterNot { it.equals(normalized, true) }).take(8)
            searchPrefs.edit().putString("queries", recentSearches.joinToString("\n")).apply()
        }
    }
    val sectionReveal = remember { Animatable(1f) }
    LaunchedEffect(playlistId, group, category, searching, devicePicker) {
        onDetailChanged(devicePicker || playlistId != null || group != null || category != "Overview" && !searching)
        sectionReveal.snapTo(1f)
    }
    LaunchedEffect(devicePicker) { onPhoneImportChanged(devicePicker) }
    fun libraryBack() {
        // The page being closed starts from the top next time; the page underneath keeps its place.
        listStates.remove(if (searching) "search" else section)
        when { playlistId != null -> playlistId = null; group != null -> group = null; searching -> { searching = false; query = "" }; else -> category = "Overview" }
    }
    fun enqueueYouTubeAudio(result: YouTubeResult) {
        if (result.id in pendingYouTubeIds) return
        if (result.type == "playlist") {
            // Open playlist preview so the user can witness all tracks before downloading.
            onPreviewYouTubePlaylist(result)
            return
        }
        pendingYouTubeIds = pendingYouTubeIds + result.id
        scope.launch {
            try {
                // Single songs enqueue instantly from search metadata without blocking other downloads or leaving search!
                val media = youtubeResultToMediaInfo(result)
                DownloadStore.enqueueWhenReady(media, true, DownloadStore.prefs.value.audioQuality)
                onNotice("Queued “${result.title.take(36)}”")
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                MusicRepository.message.value = error.message ?: "Could not add this item to downloads"
            } finally {
                pendingYouTubeIds = pendingYouTubeIds - result.id
            }
        }
    }
    BackHandler(enabled = playlistId != null || group != null || searching || category != "Overview", onBack = ::libraryBack)
    val allById = remember(state.tracks) { state.tracks.associateBy { it.id } }
    val playlist = state.playlists.find { it.id == playlistId }
    val effectiveLayout = if (category == "All Songs") state.settings.songsLayout else state.settings.libraryLayout
    val searchQuery = query.trim()
    val searchIndex = remember(state.tracks) { state.tracks.associate { track -> track.id to "${track.title} ${track.artist} ${track.album} ${track.filename}".lowercase() } }
    val normalizedQuery = remember(searchQuery) { searchQuery.lowercase() }
    val playlistIds = remember(playlist) { playlist?.tracks?.toSet() }
    fun buildRows(): LibraryRows {
        val base = (if (category in SmartPlaylists.names) SmartPlaylists.tracks(category, state) else state.tracks).filter { track ->
            (source == "All sources" || (source == "Downloaded") == (track.downloadId != null)) &&
            (category != "Favorites" || track.id in state.favorites) &&
            (category != "Recently Played" || (state.history[track.id]?.lastPlayed ?: 0) > 0) &&
            (playlistIds == null || track.id in playlistIds) &&
            (group == null || when (category) { "Albums" -> MusicRules.albumGroupKey(track) == group || (group?.contains("\u001f") != true && track.album == group); "Artists" -> track.artist == group; "Folders" -> track.folder == group; else -> true }) &&
            (normalizedQuery.isBlank() || searchIndex[track.id].orEmpty().contains(normalizedQuery))
        }
        val byId = base.associateBy { it.id }
        val tracks = if (playlist != null) playlist.tracks.mapNotNull { id -> byId[id] } else if (category in SmartPlaylists.names) base
            else when (if (category == "Recently Played") "Recently played" else if (category == "Recently Added") "Recently added" else sort) {
                "Title" -> base.sortedBy { it.title.lowercase() }; "Artist" -> base.sortedBy { it.artist.lowercase() }
                "Duration" -> base.sortedByDescending { it.durationMs }; "File size" -> base.sortedByDescending { it.bytes }
                "Recently played" -> base.sortedByDescending { state.history[it.id]?.lastPlayed ?: 0 }; else -> base.sortedByDescending { it.added }
            }
        return LibraryRows(base, tracks)
    }
    // A section's first frame must already hold its rows: an empty first frame clamps the restored
    // scroll position, which sent listeners back to the first song after closing the player.
    val rows = remember(section) { mutableStateOf(buildRows()) }
    LaunchedEffect(section, state.tracks, state.favorites, state.history, source, sort, playlist, searchQuery) {
        if (searchQuery.isNotBlank()) delay(120)
        rows.value = withContext(Dispatchers.Default) { buildRows() }
    }
    val base = rows.value.base
    // The lazy item count and occurrence keys must come from the same snapshot.
    val tracks = rows.value.tracks
    val recentPlayed = remember(state.tracks, state.history) { state.tracks.filter { (state.history[it.id]?.lastPlayed ?: 0) > 0 }.sortedByDescending { state.history[it.id]?.lastPlayed }.take(12) }
    val recentAdded = remember(state.tracks) { state.tracks.sortedByDescending { it.added }.take(12) }
    val trackKeys = remember(tracks) { motionTrackKeys(tracks.map { it.id }) }
    Box(Modifier.fillMaxSize()) {
    if (devicePicker) {
        DeviceMusicPicker(devicePlaylist, onDismiss = { devicePicker = false }, onChooseFiles = { devicePicker = false; picker.launch(arrayOf("audio/*")) })
    } else {
    LazyColumn(Modifier.fillMaxSize().graphicsLayer {
        translationY = (1f - sectionReveal.value) * 250f
    }.testTag("music-library-list"), state = listState, contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = if (playlist != null || !searching && (category != "Overview" || group != null)) 60.dp else 0.dp, bottom = LocalMusicBottomPadding.current + 20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (playlist != null) {
                Box(Modifier.fillMaxWidth().padding(vertical = 12.dp), contentAlignment = Alignment.Center) {
                    PlaylistCover(playlist, state.tracks, Modifier.size(216.dp))
                }
            }
            if(playlist==null && group!=null && category in listOf("Albums","Artists")) {
                val members=state.tracks.filter { if(category=="Albums") MusicRules.albumGroupKey(it)==group || (group?.contains("\u001f") != true && it.album==group) else it.artist==group }
                Box(Modifier.fillMaxWidth().padding(top=8.dp,bottom=18.dp),contentAlignment=Alignment.Center) {
                    TrackArtwork(members.firstOrNull {it.artwork.isNotBlank()} ?: members.firstOrNull(),Modifier.size(196.dp),shape=if(category=="Artists") androidx.compose.foundation.shape.CircleShape else RoundedCornerShape(12.dp))
                }
            }
            if (playlist != null || group != null || category != "Overview" && !searching) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(playlist?.name ?: group?.let { if(category=="Albums") MusicRules.albumGroupTitle(it).let { title -> if(title=="Unknown album") "Unsorted songs" else title } else if(it=="Unknown album") "Unsorted songs" else it } ?: if (category == "All Songs") "Songs" else category, style = MaterialTheme.typography.headlineSmall, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            }
            if (!(playlist == null && !searching && category == "Overview")) Text(if (searching) "Find songs, artists, albums or files" else if (playlist == null) when {
                category == "Playlists" -> "${state.playlists.size} playlists"
                category == "Albums" && group == null -> "${base.map { MusicRules.albumGroupKey(it) }.distinct().size} albums"
                category == "Artists" && group == null -> "${base.map { it.artist }.distinct().size} artists"
                else -> "${tracks.size} songs · offline and yours"
            } else "${playlist.tracks.size} tracks · ${durationLabel(playlist.tracks.mapNotNull { id -> allById[id] }.sumOf { it.durationMs } / 1000)} · ${if (playlist.downloadId != null) "Downloaded" else "Local playlist"}", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp).testTag("library-summary"))
            if (playlist == null && !searching) Row(Modifier.fillMaxWidth().padding(top = 4.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                listOf("Playlists", "Artists", "Albums", "Songs", "Downloaded", "Favorites", "Recently Added", "Recently Played").plus(SmartPlaylists.names).forEach { tab ->
                    val categoryForTab = if (tab == "Songs") "All Songs" else tab
                    val selectedTab = category == categoryForTab && (tab != "Downloaded" || source == "Downloaded")
                    FilterChip(selected = selectedTab, onClick = {
                        category = if (tab == "Songs") "All Songs" else tab
                        source = if (tab == "Downloaded") "Downloaded" else "All sources"
                        group = null; playlistId = null
                    }, label = { Text(tab, maxLines = 1) })
                }
            }
            if (playlist == null && !searching && category == "Overview") Row(Modifier.padding(top = 8.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(onClick = { devicePlaylist = playlist?.id; devicePicker = true }) { Icon(Icons.Default.Add, null); Text(stringResource(R.string.ui_phone_music)) }
                IconButton(onClick = { scope.launch { MusicRepository.rescan(true) } }, enabled = !scanning) { Icon(Icons.Default.Refresh, stringResource(R.string.ui_rescan_library)) }
                IconButton(onClick = { zipPicker.launch(arrayOf("application/zip", "application/x-zip-compressed")) }) { Icon(Icons.Default.FolderZip, stringResource(R.string.ui_extract_and_import_playlist_zip)) }
                IconButton(onClick = { MusicPlayback.shortcut.value = "analytics" }) { Icon(Icons.Default.BarChart, stringResource(R.string.ui_listening_stats)) }
                IconButton(onClick = { cleanup = true }) { Icon(Icons.Default.CleaningServices, stringResource(R.string.ui_duplicates_and_cleanup)) }
            }
            if (scanning) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (searching) TextField(query, { query = it },
                placeholder = { Text(stringResource(R.string.ui_artists_songs_lyrics_and_more), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp).focusRequester(searchFocus).testTag("music-search-field")
                    .semantics { contentDescription = "Music search input" },
                singleLine = true, textStyle = MaterialTheme.typography.bodyLarge,
                shape = RoundedCornerShape(16.dp),
                colors = TextFieldDefaults.colors(focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant, unfocusedContainerColor = MaterialTheme.colorScheme.surface,
                    focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent, cursorColor = MusicRed),
                leadingIcon = { Icon(Icons.Rounded.Search, null, Modifier.size(22.dp), tint = MusicRed) },
                trailingIcon = { Row {
                    if (query.isNotEmpty()) IconButton(onClick = { query = "" }) { Icon(Icons.Rounded.Clear, stringResource(R.string.ui_clear_music_search), Modifier.size(20.dp)) }
                    IconButton(onClick = { query = ""; searching = false; selected = emptySet(); keyboard?.hide(); focusManager.clearFocus() }) { Icon(Icons.Rounded.Close, stringResource(R.string.ui_close_music_search), Modifier.size(20.dp)) }
                } }, keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { keyboard?.hide(); focusManager.clearFocus() }))
            if (searching) SearchSourceSwitch(youtubeSelected = youtubeMode, onSelectYouTube = { youtubeMode = true }, onSelectLibrary = { youtubeMode = false })
            if (searching && youtubeMode) {
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(top = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    listOf("all" to "All", "songs" to "Songs", "videos" to "Videos", "playlists" to "Playlists").forEach { (key, label) ->
                        FilterChip(
                            selected = youtubeFilter == key,
                            onClick = { youtubeFilter = key },
                            label = { Text(label, maxLines = 1) }
                        )
                    }
                }
            }

            }
        }
        if (searching && searchQuery.isBlank() && recentSearches.isNotEmpty()) item {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.ui_recent_searches), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    TextButton(onClick = { recentSearches = emptyList(); searchPrefs.edit().remove("queries").apply() }) { Text(stringResource(R.string.ui_clear)) }
                }
                recentSearches.forEach { recent ->
                    Row(Modifier.fillMaxWidth().heightIn(min = 54.dp).clip(RoundedCornerShape(14.dp)).glassTouch({ query = recent }).padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.History, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(recent, Modifier.weight(1f).padding(horizontal = 12.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        IconButton(onClick = { recentSearches = recentSearches - recent; searchPrefs.edit().putString("queries", recentSearches.joinToString("\n")).apply() }) { Icon(Icons.Rounded.Close, "Remove $recent from recent searches", Modifier.size(18.dp)) }
                    }
                }
            }
        }
        if (searching && searchQuery.isNotBlank()) {
            if (youtubeMode) {
                val activeQueueCount = downloadJobs.count { !it.terminal }
                val downloadingNowCount = downloadJobs.count { it.working }
                if (activeQueueCount > 0) item {
                    GlassControlSurface(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).clickable(onClick = onOpenDownloads),
                        shape = RoundedCornerShape(16.dp),
                        tintAlpha = .26f
                    ) {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(Icons.Rounded.Downloading, null, tint = MobileUi.accent, modifier = Modifier.size(19.dp))
                            Text(
                                if (downloadingNowCount > 0) "$downloadingNowCount downloading · ${activeQueueCount - downloadingNowCount} queued"
                                else "$activeQueueCount in download queue",
                                style = MaterialTheme.typography.labelLarge,
                                modifier = Modifier.weight(1f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text("View", style = MaterialTheme.typography.labelLarge, color = MobileUi.accent, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
                item {
                    Row(Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.ui_youtube_results), style = MaterialTheme.typography.titleMedium)
                            Text(if (youtubeLoading) "Searching YouTube Music…" else "${youtubeResults.size} ${if (youtubeResults.size == 1) "result" else "results"} · Tap to preview, or queue multiple",
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (youtubeLoading) CircularProgressIndicator(Modifier.size(19.dp), color = MobileUi.accent, strokeWidth = 2.dp)
                    }
                }
                if (youtubeError.isNotBlank()) item {
                    GlassControlSurface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp), tintAlpha = .22f) {
                        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Icon(Icons.Rounded.ErrorOutline, null, tint = MaterialTheme.colorScheme.error)
                            Text(youtubeError, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
                if (!youtubeLoading && youtubeError.isBlank() && youtubeResults.isEmpty()) item {
                    GlassControlSurface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp), tintAlpha = .18f) {
                        Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 22.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Icon(Icons.Rounded.MusicNote, null, tint = MobileUi.accent, modifier = Modifier.size(25.dp))
                            Text(stringResource(R.string.ui_no_youtube_results), style = MaterialTheme.typography.titleSmall)
                            Text(stringResource(R.string.ui_try_a_different_title_artist_or_keyword), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
                itemsIndexed(youtubeResults, key = { _, r -> "youtube-${r.type}-${r.id}" }) { _, result ->
                    val isPlaylist = result.type == "playlist"
                    val isVideoOrSong = result.type == "video"
                    val existingJob = downloadJobsByKey[normalizeYouTubeKey(result.url)]
                    val isPendingAdd = result.id in pendingYouTubeIds
                    val isActiveJob = existingJob != null && !existingJob.terminal
                    val isDoneJob = existingJob?.state == "Completed"
                    GlassControlSurface(
                        Modifier
                            .fillMaxWidth()
                            .padding(vertical = 3.dp)
                            .clip(RoundedCornerShape(22.dp))
                            .clickable {
                                when {
                                    isPlaylist -> onPreviewYouTubePlaylist(result)
                                    isVideoOrSong -> onPreviewYouTubeVideo(result)
                                    else -> openYouTubeLink(context, result.url)
                                }
                            },
                        shape = RoundedCornerShape(22.dp),
                        flexible = false,
                        tintAlpha = .25f
                    ) {
                        Column(Modifier.fillMaxWidth().padding(11.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Box(
                                    Modifier
                                        .size(width = if (isPlaylist) 88.dp else 128.dp, height = if (isPlaylist) 88.dp else 72.dp)
                                        .clip(RoundedCornerShape(14.dp))
                                        .background(MaterialTheme.colorScheme.surfaceVariant)
                                ) {
                                    AsyncImage(
                                        model = highResYouTubeThumb(result.thumbnail, 480),
                                        contentDescription = "${result.title} thumbnail",
                                        modifier = Modifier.fillMaxSize(),
                                        contentScale = androidx.compose.ui.layout.ContentScale.Crop
                                    )
                                    if (isVideoOrSong) {
                                        Box(
                                            Modifier
                                                .align(Alignment.Center)
                                                .size(32.dp)
                                                .clip(CircleShape)
                                                .background(Color.Black.copy(alpha = .52f)),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Icon(Icons.Rounded.PlayArrow, null, tint = Color.White, modifier = Modifier.size(20.dp))
                                        }
                                    } else if (isPlaylist) {
                                        Surface(
                                            Modifier.align(Alignment.BottomEnd).padding(5.dp),
                                            color = Color.Black.copy(alpha = .78f),
                                            shape = RoundedCornerShape(7.dp)
                                        ) {
                                            Row(Modifier.padding(horizontal = 6.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                                                Icon(Icons.Rounded.PlaylistPlay, null, tint = Color.White, modifier = Modifier.size(13.dp))
                                                Text(result.itemCountText.ifBlank { "LIST" }, style = MaterialTheme.typography.labelSmall, color = Color.White, maxLines = 1)
                                            }
                                        }
                                    }
                                    if (isVideoOrSong && result.durationSeconds > 0L) {
                                        Surface(
                                            Modifier.align(Alignment.BottomEnd).padding(5.dp),
                                            color = Color.Black.copy(alpha = .80f),
                                            shape = RoundedCornerShape(6.dp)
                                        ) {
                                            Text(durationLabel(result.durationSeconds), Modifier.padding(horizontal = 6.dp, vertical = 2.dp), style = MaterialTheme.typography.labelSmall, color = Color.White, maxLines = 1)
                                        }
                                    }
                                }
                                Column(Modifier.weight(1f).padding(start = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(result.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis, lineHeight = 19.sp)
                                    Text(result.channel.ifBlank { if (isPlaylist) "YouTube Music Playlist" else "YouTube" }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Surface(
                                            color = MobileUi.accent.copy(alpha = .14f),
                                            shape = RoundedCornerShape(6.dp)
                                        ) {
                                            Text(
                                                result.badge.ifBlank { result.type.uppercase() },
                                                Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MobileUi.accent,
                                                maxLines = 1
                                            )
                                        }
                                        val extraMeta = if (isPlaylist) result.itemCountText else result.viewsText
                                        if (extraMeta.isNotBlank()) {
                                            Text(extraMeta, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        }
                                    }
                                }
                            }
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                if (isVideoOrSong) {
                                    OutlinedButton(
                                        onClick = { onPreviewYouTubeVideo(result) },
                                        modifier = Modifier.weight(1f).heightIn(min = 42.dp),
                                        shape = RoundedCornerShape(14.dp),
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                                    ) {
                                        Icon(Icons.Rounded.PlayCircle, null, Modifier.size(17.dp)); Spacer(Modifier.width(5.dp))
                                        Text("Preview", maxLines = 1, softWrap = false)
                                    }
                                    Button(
                                        onClick = { enqueueYouTubeAudio(result) },
                                        modifier = Modifier.weight(1.15f).heightIn(min = 42.dp),
                                        enabled = !isPendingAdd && !isActiveJob,
                                        shape = RoundedCornerShape(14.dp),
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                                    ) {
                                        Icon(
                                            when {
                                                isDoneJob -> Icons.Rounded.CheckCircle
                                                isPendingAdd || isActiveJob -> Icons.Rounded.Downloading
                                                else -> Icons.Rounded.Download
                                            },
                                            null, Modifier.size(17.dp)
                                        )
                                        Spacer(Modifier.width(5.dp))
                                        Text(
                                            when {
                                                isPendingAdd -> "Adding…"
                                                existingJob?.state == "Downloading" -> "${existingJob.progress.toInt()}%"
                                                isActiveJob -> "Queued"
                                                isDoneJob -> "Saved"
                                                else -> "Queue MP3"
                                            },
                                            maxLines = 1, softWrap = false
                                        )
                                    }
                                } else if (isPlaylist) {
                                    Button(
                                        onClick = { onPreviewYouTubePlaylist(result) },
                                        modifier = Modifier.weight(1f).heightIn(min = 42.dp),
                                        shape = RoundedCornerShape(14.dp),
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                                    ) {
                                        Icon(Icons.Rounded.QueueMusic, null, Modifier.size(17.dp)); Spacer(Modifier.width(6.dp))
                                        Text(if (isActiveJob) "Queued · View tracks" else "View playlist", maxLines = 1, softWrap = false)
                                    }
                                } else {
                                    OutlinedButton(
                                        onClick = { openYouTubeLink(context, result.url) },
                                        modifier = Modifier.weight(1f).heightIn(min = 42.dp),
                                        shape = RoundedCornerShape(14.dp)
                                    ) {
                                        Icon(Icons.Rounded.OpenInNew, null, Modifier.size(17.dp)); Spacer(Modifier.width(6.dp))
                                        Text(stringResource(R.string.ui_open), maxLines = 1, softWrap = false)
                                    }
                                }
                                IconButton(
                                    onClick = { openYouTubeLink(context, result.url) },
                                    modifier = Modifier.size(40.dp)
                                ) {
                                    Icon(Icons.Rounded.OpenInNew, "Open on YouTube", Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                            if (isActiveJob && existingJob != null) {
                                LinearProgressIndicator(
                                    progress = { (existingJob.progress / 100f).coerceIn(0.03f, 1f) },
                                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(50))
                                )
                            }
                        }
                    }
                }
            } else {
            itemsIndexed(state.playlists.filter { it.name.contains(searchQuery, true) }, key = { _, p -> "search-playlist-${p.id}" }) { _, p ->
                PlaylistArtworkRow(p, state.tracks) { searching = false; query = ""; category = "Playlists"; playlistId = p.id }
            }
            }
        }
        if (category == "Overview") {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(vertical = 8.dp)) {
                    listOf("All Songs" to Icons.Rounded.MusicNote, "Playlists" to Icons.Rounded.LibraryMusic,
                        "Albums" to Icons.Rounded.Album, "Artists" to Icons.Rounded.Person,
                        "Favorites" to Icons.Rounded.FavoriteBorder, "Recently Added" to Icons.Rounded.History).chunked(2).forEach { pair ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            pair.forEach { (destination, icon) ->
                                GlassControlSurface(Modifier.weight(1f).heightIn(min = 52.dp)) {
                                    Row(Modifier.fillMaxWidth().glassTouch({ category = destination; group = null; selected = emptySet() }).padding(horizontal = 14.dp, vertical = 14.dp),
                                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        Icon(icon, null, Modifier.size(20.dp), tint = MusicRed)
                                        Text(when (destination) { "All Songs" -> "Songs"; "Recently Added" -> "Recent"; else -> destination }, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                            }
                        }
                    }
                }
            }
            item { MusicShelf("Recently Played", recentPlayed, "Your recent listens will appear here.", { category = "Recently Played" }) { track -> MusicPlayback.play(listOf(track.id)); onPlayer() } }
            item { MusicShelf("Recently Added", recentAdded, "Download or import audio to start your collection.", { category = "Recently Added" }) { track -> MusicPlayback.play(listOf(track.id)); onPlayer() } }

            item { MusicSectionTitle("Your Playlists", action = "Manage", onAction = { category = "Playlists" }) }
            if (state.playlists.isEmpty()) item { MusicPillButton("Create playlist", Icons.Rounded.Add, { create = true; name = "" }, primary = false) }
            itemsIndexed(state.playlists.take(4), key = { _, p -> p.id }, contentType = { _, _ -> "playlist" }) { _, p -> PlaylistArtworkRow(p, state.tracks) { category = "Playlists"; playlistId = p.id; searching = false; query = "" } }
        } else if (category == "Playlists" && playlist == null) {
            item { MusicPillButton("Create playlist", Icons.Rounded.Add, { create = true; name = "" }) }
            itemsIndexed(state.playlists, key = { _, p -> p.id }, contentType = { _, _ -> "playlist" }) { _, p ->
                PlaylistArtworkRow(p, state.tracks) { playlistId = p.id; searching = false; query = "" }
            }
        } else if (category in listOf("Albums", "Artists", "Folders") && group == null) {
            val groups = base.groupBy { when (category) { "Albums" -> MusicRules.albumGroupKey(it); "Artists" -> it.artist; else -> it.folder } }
            if(category=="Albums") {
                itemsIndexed(groups.keys.sorted().chunked(2),key={index,_->"album-pair-$index"}) {_, names ->
                    Row(Modifier.fillMaxWidth().padding(vertical=4.dp),horizontalArrangement=Arrangement.spacedBy(16.dp)) {
                        names.forEach { name ->
                            val members=groups[name].orEmpty()
                            val cover=members.firstOrNull {it.artwork.isNotBlank()} ?: members.first()
                            val albumTitle=MusicRules.albumGroupTitle(name)
                            val artist=MusicRules.albumGroupArtist(name).takeUnless {it.isBlank() || it=="Unknown artist"} ?: "Unknown artist"
                            MusicArtworkCard(cover.copy(title=if(albumTitle=="Unknown album") "Unsorted songs" else albumTitle,available=true),subtitle="$artist · ${members.size} ${if(members.size==1) "song" else "songs"}",modifier=Modifier.weight(1f)) {group=name}
                        }
                        if(names.size==1)Spacer(Modifier.weight(1f))
                    }
                }
            } else itemsIndexed(groups.keys.sorted(),key={_,key->"group-$key"}) {_,key ->
                val members=groups[key].orEmpty()
                val cover=members.firstOrNull {it.artwork.isNotBlank()} ?: members.firstOrNull()
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).glassTouch({group=key}).padding(vertical=8.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(14.dp)) {
                    TrackArtwork(cover,Modifier.size(60.dp),shape=if(category=="Artists") androidx.compose.foundation.shape.CircleShape else RoundedCornerShape(10.dp))
                    Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(3.dp)) {
                        Text(key,style=MaterialTheme.typography.titleMedium,maxLines=1,overflow=TextOverflow.Ellipsis)
                        Text("${members.size} ${if(members.size==1) "song" else "songs"} · ${durationLabel(members.sumOf {it.durationMs}/1000)}",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Icon(Icons.Rounded.ChevronRight,null,Modifier.size(18.dp),tint=MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        } else {
            item {
                if (!searching) Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MusicPillButton("Play all", Icons.Rounded.PlayArrow, { MusicPlayback.play(playlist?.tracks ?: tracks.map { it.id }); onPlayer() }, enabled = tracks.any { it.available })
                    MusicPillButton("Shuffle", Icons.Rounded.Shuffle, { MusicPlayback.play((playlist?.tracks ?: tracks.filter { it.available }.map { it.id }).shuffled()); onPlayer() }, enabled = tracks.any { it.available }, primary = false)
                }
                if (selected.isNotEmpty()) Row(Modifier.horizontalScroll(rememberScrollState())) {
                    TextButton(onClick = { MusicPlayback.enqueue(selected.toList()); selected = emptySet() }) { Text("Queue ${selected.size}") }
                    TextButton(onClick = { MusicPlayback.enqueue(selected.toList(), true); selected = emptySet() }) { Text(stringResource(R.string.ui_play_next)) }
                    TextButton(onClick = { selected.forEach(MusicRepository::favorite); selected = emptySet() }) { Text(stringResource(R.string.ui_toggle_favorites)) }
                    TextButton(onClick = { addTracks = selected.toList() }) { Text(stringResource(R.string.ui_add_to_playlist)) }
                    TextButton(onClick = { MusicRepository.remove(selected); selected = emptySet() }) { Text(stringResource(R.string.ui_remove_from_library)) }
                }
                if (tracks.isEmpty()) MusicEmpty(if (query.isNotBlank()) "No matching tracks" else "No music here yet", if (query.isNotBlank()) "Try another title, artist, album or filename." else "Download audio or import local files. Your songs remain available offline.")
            }
            if (playlist == null && searching) item {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(if (searching && query.isNotBlank()) "${tracks.size} ${if (tracks.size == 1) "result" else "results"}" else "${tracks.size} tracks", style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).testTag("music-track-count"))
                    if (searching) {
                        TextButton(onClick = { MusicPlayback.play(tracks.map { it.id }); keyboard?.hide(); onPlayer() }, enabled = tracks.any { it.available }) {
                            Icon(Icons.Rounded.PlayArrow, null, Modifier.size(18.dp))
                            Text(if (query.isBlank()) "Play all" else "Play results", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            }
            if (!searching && effectiveLayout == "Grid" && playlist == null && selected.isEmpty()) {
                itemsIndexed(tracks.chunked(2), key = { index, _ -> "grid-$index" }, contentType = { _, _ -> "artwork-pair" }) { _, row ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        row.forEach { track -> Column(Modifier.weight(1f)) {
                            MusicArtworkCard(track, modifier = Modifier.fillMaxWidth(), onMore = { options = track }) { MusicPlayback.play(tracks.map { it.id }, tracks.indexOf(track)); onPlayer() }
                        } }
                        if (row.size == 1) Spacer(Modifier.weight(1f))
                    }
                }

            } else itemsIndexed(tracks, key = { index, _ -> trackKeys[index] }, contentType = { _, _ -> "track" }) { index, track ->
                MusicTrackRow(track, number = playlist?.let { MusicRules.occurrenceIndex(it.tracks, tracks.map { t -> t.id }, index) + 1 }, selected = track.id in selected, selectionActive = selected.isNotEmpty(), showCheckbox = selected.isNotEmpty(), onSelect = { selected = if (track.id in selected) selected - track.id else selected + track.id },
                        onPlay = { MusicPlayback.play(playlist?.tracks ?: tracks.map { it.id }, if (playlist != null) MusicRules.occurrenceIndex(playlist.tracks, tracks.map { it.id }, index) else index); onPlayer() }, onMore = { optionsIndex = if (playlist != null) MusicRules.occurrenceIndex(playlist.tracks, tracks.map { it.id }, index) else -1; options = track },
                        onStep = if (playlist == null || searching || selected.isNotEmpty()) null else { direction ->
                            val visible = tracks.map { it.id }
                            val from = MusicRules.occurrenceIndex(playlist.tracks, visible, index)
                            val to = MusicRules.occurrenceIndex(playlist.tracks, visible, index + direction)
                            if (from >= 0 && to >= 0) MusicRepository.moveInPlaylist(playlist.id, from, to)
                        })
            }
            if (tracks.any { !it.available }) item { TextButton(onClick = { MusicRepository.remove(tracks.filterNot { it.available }.map { it.id }.toSet()) }) { Text(stringResource(R.string.ui_remove_unavailable_entries)) } }
        }
    }
    if (playlist != null || !searching && (category != "Overview" || group != null)) {
        Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp).testTag("fixed-library-glass-actions")) {
            ContextControls(onBack = ::libraryBack,
                onAdd = { devicePlaylist = playlist?.id; devicePicker = true },
                onMore = { if (playlist != null) playlistMenu = true else libraryMenu = true },
                addLabel = if (playlist != null) "Add phone music to playlist" else "Phone music")
            if (libraryMenu) GlassActionPopover("Library options", { libraryMenu = false }) {
                GlassMenuItem(text = { Text(stringResource(R.string.ui_import_music_from_phone)) }, onClick = { devicePlaylist = null; devicePicker = true; libraryMenu = false })
                GlassMenuItem(text = { Text(stringResource(R.string.ui_create_playlist)) }, onClick = { create = true; name = ""; libraryMenu = false })
                GlassMenuItem(text = { Text(stringResource(R.string.ui_import_shared_playlist)) }, onClick = { importing = true; libraryMenu = false })
                GlassMenuItem(text = { Text(stringResource(R.string.ui_listening_stats)) }, onClick = { MusicPlayback.shortcut.value = "analytics"; libraryMenu = false })
                GlassMenuItem(text = { Text(stringResource(R.string.ui_duplicates_and_cleanup)) }, onClick = { cleanup = true; libraryMenu = false })
                listOf("Title", "Artist", "Recently added", "Recently played", "Duration", "File size").forEach { choice ->
                    GlassMenuItem(text = { Text("Sort: $choice") }, onClick = { sort = choice; libraryMenu = false })
                }
                listOf("All sources", "Downloaded", "Imported").forEach { choice ->
                    GlassMenuItem(text = { Text(choice) }, onClick = { source = choice; libraryMenu = false })
                }
                GlassMenuItem(text = { Text(if (effectiveLayout == "Grid") "Use compact list" else "Use artwork grid") }, onClick = {
                    val next = if (effectiveLayout == "Grid") "Compact" else "Grid"
                    MusicRepository.settings(if (category == "All Songs") state.settings.copy(songsLayout = next) else state.settings.copy(libraryLayout = next)); libraryMenu = false
                })
            }
            if (playlistMenu && playlist != null) GlassActionPopover(playlist.name, { playlistMenu = false }) {
                GlassMenuItem(text = { Text(stringResource(R.string.ui_add_phone_music)) }, onClick = { devicePlaylist = playlist.id; devicePicker = true; playlistMenu = false })
                GlassMenuItem(text = { Text(stringResource(R.string.ui_add_playlist_to_queue)) }, onClick = { MusicPlayback.enqueue(playlist.tracks); playlistMenu = false })
                GlassMenuItem(text = { Text(stringResource(R.string.ui_share_as_qr_or_link)) }, onClick = { sharing = playlist; playlistMenu = false })
                GlassMenuItem(text = { Text(stringResource(R.string.ui_rename)) }, onClick = { rename = true; name = playlist.name; playlistMenu = false })
                GlassMenuItem(text = { Text(stringResource(R.string.ui_delete_playlist)) }, onClick = { confirmDelete = true; playlistMenu = false })
            }
        }
    }
    }
    }
    if (create || rename) GlassConfirmDialog(onDismissRequest = { create = false; rename = false }, title = { Text(if (rename) "Rename playlist" else "Create playlist") },
        text = { OutlinedTextField(name, { name = it }, label = { Text(stringResource(R.string.ui_playlist_name)) }) }, confirmButton = { TextButton(enabled = name.isNotBlank(), onClick = {
            MusicRepository.playlist(name, if (rename) playlist?.tracks.orEmpty() else selected.toList(), if (rename) playlist?.id else null); create = false; rename = false
        }) { Text(stringResource(R.string.ui_save)) } }, dismissButton = { TextButton(onClick = { create = false; rename = false }) { Text(stringResource(R.string.ui_cancel)) } })
    if (confirmDelete) GlassConfirmDialog(onDismissRequest = { confirmDelete = false }, title = { Text(stringResource(R.string.ui_delete_playlist_2)) }, text = { Text(stringResource(R.string.ui_your_audio_files_will_be_kept)) }, confirmButton = { TextButton(onClick = { playlist?.let { MusicRepository.deletePlaylist(it.id) }; playlistId = null; confirmDelete = false }) { Text(stringResource(R.string.ui_delete)) } }, dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text(stringResource(R.string.ui_cancel)) } })
    options?.let { track -> TrackOptions(track, onDismiss = { options = null }, onPlaylist = { addTracks = listOf(track.id); options = null }, onDownload = onDownload, extraActions = if (playlist != null && optionsIndex >= 0) listOf(
        "Move to top" to { MusicRepository.moveInPlaylist(playlist.id, optionsIndex, 0); options = null },
        "Move up in playlist" to { MusicRepository.moveInPlaylist(playlist.id, optionsIndex, optionsIndex - 1); options = null },
        "Move down in playlist" to { MusicRepository.moveInPlaylist(playlist.id, optionsIndex, optionsIndex + 1); options = null },
        "Move to bottom" to { MusicRepository.moveInPlaylist(playlist.id, optionsIndex, playlist.tracks.lastIndex); options = null },
        "Remove from playlist" to { MusicRepository.playlist(playlist.name, playlist.tracks.toMutableList().apply { removeAt(optionsIndex) }, playlist.id); options = null }
    ) else emptyList()) }
    addTracks?.let { ids -> PlaylistPicker(ids) { addTracks = null; selected = emptySet() } }
    if (cleanup) CleanupSheet { cleanup = false }
    sharing?.let { p -> SharePlaylistSheet(p.name, p.tracks.mapNotNull { allById[it] }) { sharing = null } }
    if (importing) ImportPlaylistDialog("") { importing = false }
}

private fun youtubeSearchErrorMessage(raw: String?): String {
    val detail = raw.orEmpty()
    val normalized = detail.lowercase()
    return when {
        "429" in normalized || "rate limit" in normalized ->
            "YouTube search is busy right now. Wait a little and try again."
        else -> detail.ifBlank { "YouTube search failed. Please try again." }
    }
}
@Composable private fun MusicTrackRow(track: LocalTrack, number: Int? = null, selected: Boolean, selectionActive: Boolean, showCheckbox: Boolean, onSelect: () -> Unit, onPlay: () -> Unit, onMore: () -> Unit, onStep: ((Int) -> Unit)? = null) {
    val currentFlow=remember {MusicPlayback.state.map {it.track?.id to it.playing}.distinctUntilChanged()}
    val current by currentFlow.collectAsStateWithLifecycle(initialValue=remember {MusicPlayback.state.value.let {it.track?.id to it.playing}})
    val active=current.first==track.id
    var rowHeight by remember { mutableIntStateOf(0) }
    Column(Modifier.onSizeChanged { rowHeight = it.height }) {
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(if(selected || active)MusicRed.copy(alpha=.10f) else Color.Transparent).heightIn(min=68.dp),verticalAlignment=Alignment.CenterVertically) {
            Box(Modifier.width(3.dp).height(34.dp).background(if(active)MusicRed else Color.Transparent,RoundedCornerShape(50)))
            if(showCheckbox)Checkbox(selected,{onSelect()},modifier=Modifier.size(40.dp))
            Row(Modifier.weight(1f).combinedClickable(enabled=track.available,onClick={if(selectionActive)onSelect() else onPlay()},onLongClick=onSelect).padding(vertical=8.dp,horizontal=6.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(14.dp)) {
                if(number!=null && !selectionActive) Box(Modifier.width(24.dp).height(48.dp),contentAlignment=Alignment.Center) {
                    if(active)PlayingNotation(current.second,Modifier.size(19.dp))
                    else Text(number.toString(),fontSize=13.sp,color=MaterialTheme.colorScheme.onSurfaceVariant)
                } else Box(Modifier.size(50.dp)) {
                    TrackArtwork(track,Modifier.fillMaxSize())
                    if(active)Box(Modifier.matchParentSize().clip(RoundedCornerShape(8.dp)).background(Color.Black.copy(alpha=.38f)),contentAlignment=Alignment.Center) {PlayingNotation(current.second,Modifier.size(21.dp),Color.White)}
                }
                Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(3.dp)) {
                    Text(track.title,fontSize=15.sp,lineHeight=21.sp,fontWeight=FontWeight.Medium,maxLines=1,overflow=TextOverflow.Ellipsis,color=if(active)MusicRed else MaterialTheme.colorScheme.onSurface)
                    Text(if(!track.available) "File unavailable" else if(active) "${if(current.second) "Playing" else "Paused"} · ${track.artist}" else track.artist,fontSize=12.sp,lineHeight=17.sp,color=MaterialTheme.colorScheme.onSurfaceVariant,maxLines=1,overflow=TextOverflow.Ellipsis)
                }
            }
            Text(if(track.durationMs>0)durationLabel(track.durationMs/1000) else "—",style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
            IconButton(onClick=onMore) {Icon(Icons.Default.MoreHoriz,"Options for ${track.title}",Modifier.size(20.dp),tint=MaterialTheme.colorScheme.onSurfaceVariant)}
            if (onStep != null) PlaylistDragHandle(track.title, { rowHeight }, onStep)
        }
        HorizontalDivider(Modifier.padding(start=if(number!=null)44.dp else 70.dp),thickness=.5.dp,color=MaterialTheme.colorScheme.onSurface.copy(alpha=.07f))
    }
}
/** Hold, then drag: each row height travelled moves the song one place. */
@Composable private fun PlaylistDragHandle(title: String, rowHeight: () -> Int, onStep: (Int) -> Unit) {
    val step by rememberUpdatedState(onStep)
    val measured by rememberUpdatedState(rowHeight)
    val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
    Icon(Icons.Default.DragHandle, "Hold and drag to reorder $title", Modifier.size(width = 36.dp, height = 48.dp).pointerInput(Unit) {
        var travelled = 0f
        detectDragGesturesAfterLongPress(onDragStart = { travelled = 0f; haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress) }) { change, drag ->
            change.consume(); travelled += drag.y
            val rowHeight = measured().coerceAtLeast(1)
            if (travelled > rowHeight) { step(1); travelled -= rowHeight } else if (travelled < -rowHeight) { step(-1); travelled += rowHeight }
        }
    }.padding(vertical = 12.dp, horizontal = 6.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
}
@Composable internal fun MusicEmpty(title: String, description: String) {
    Column(Modifier.fillMaxWidth().padding(vertical = 20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(Icons.Default.LibraryMusic, null, Modifier.size(36.dp), tint = MusicRed)
        Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(top = 20.dp))
        Text(description, Modifier.padding(top = 8.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
@Composable private fun LibraryLayoutControl(layout: String, onChange: (String) -> Unit) {
    Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = .5f), modifier = Modifier.testTag("music-layout-control")) {
        Row {
            listOf("Grid" to Icons.Rounded.GridView, "Compact" to Icons.Rounded.ViewList).forEach { (value, icon) ->
                IconToggleButton(checked = layout == value, onCheckedChange = { onChange(value) }, modifier = Modifier.size(48.dp)) {
                    Icon(icon, "$value layout", Modifier.size(20.dp), tint = if (layout == value) MusicRed else MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}
@Composable internal fun MusicChoice(title: String, value: String, choices: List<String>, onChange: (String) -> Unit, modifier: Modifier = Modifier.fillMaxWidth()) {
    var expanded by remember { mutableStateOf(false) }
    Row(modifier.heightIn(min = 56.dp).clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = .5f)).clickable { expanded = true }.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(value, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Icon(Icons.Default.ExpandMore, "Choose $title", Modifier.size(20.dp))
    }
    if (expanded) GlassSheet(onDismissRequest = { expanded = false }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp)) {
            Text(title, style = MaterialTheme.typography.titleLarge)
            LazyColumn(Modifier.heightIn(max = 400.dp)) {
                itemsIndexed(choices.distinct()) { _, option ->
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { onChange(option); expanded = false }, verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(option == value || option == value.removeSuffix("x").removeSuffix("s"), { onChange(option); expanded = false })
                        Text(option, Modifier.weight(1f).padding(end = 8.dp))
                    }
                }
            }
        }
    }
}
@Composable internal fun PlaylistPicker(ids: List<String>, onDismiss: () -> Unit) {
    val state by MusicRepository.state.collectAsStateWithLifecycle()
    var name by remember { mutableStateOf("") }
    GlassSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().heightIn(max = 540.dp).navigationBarsPadding().imePadding().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.ui_add_to_playlist), style = MaterialTheme.typography.titleLarge)
            LazyColumn(Modifier.weight(1f, fill = false)) {
                if (state.playlists.isEmpty()) item { Text(stringResource(R.string.ui_create_your_first_playlist_below), Modifier.padding(vertical = 16.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                itemsIndexed(state.playlists, key = { _, p -> p.id }, contentType = { _, _ -> "playlist" }) { _, p ->
                    MusicActionRow(p.name, Icons.Rounded.PlaylistPlay, { MusicRepository.addToPlaylist(p.id, ids); onDismiss() }, subtitle = "${p.tracks.size} tracks", forward = true)
                }
            }
            OutlinedTextField(name, { name = it }, label = { Text(stringResource(R.string.ui_new_playlist_name)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Button(onClick = { MusicRepository.playlist(name, ids); onDismiss() }, enabled = name.isNotBlank(), modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.ui_create_and_add)) }
        }
    }
}
@Composable internal fun TrackOptions(track: LocalTrack, onDismiss: () -> Unit, onPlaylist: () -> Unit, onDownload: (String) -> Unit, extraActions: List<Pair<String, () -> Unit>> = emptyList()) {
    val downloads by DownloadStore.items.collectAsStateWithLifecycle()
    val state by MusicRepository.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var section by remember { mutableStateOf("Actions") }
    val playback by MusicPlayback.state.collectAsStateWithLifecycle()
    var deleting by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(false) }
    if (editing) TagEditorSheet(track) { editing = false; onDismiss() }
    BackHandler(section != "Actions") { section = "Actions" }
    GlassSheet(onDismissRequest = { if (section != "Actions") section = "Actions" else onDismiss() }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().heightIn(max = (LocalConfiguration.current.screenHeightDp * .78f).dp).navigationBarsPadding().imePadding().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            GlassControlSurface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(22.dp), tintAlpha = .17f) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (section != "Actions") IconButton(onClick = { section = "Actions" }) { Icon(Icons.Rounded.ArrowBack, stringResource(R.string.ui_back_to_track_actions)) }
                else TrackArtwork(track, Modifier.size(54.dp).clip(RoundedCornerShape(14.dp)))
                Column(Modifier.weight(1f)) {
                    Text(if (section == "Actions") track.title else section, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(if (section == "Actions") track.artist else track.title, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Box(Modifier.size(38.dp).clip(CircleShape).background(MaterialTheme.colorScheme.onSurface.copy(alpha = .07f)), contentAlignment = Alignment.Center) {
                    IconButton(onClick = onDismiss, modifier = Modifier.size(38.dp)) { Icon(Icons.Rounded.Close, stringResource(R.string.ui_close_track_actions), Modifier.size(19.dp)) }
                }
            }
            }
            AnimatedContent(section, modifier = Modifier.weight(1f, fill = false).fillMaxWidth(), transitionSpec = { fadeIn(tween(150)) togetherWith fadeOut(tween(100)) }, label = "Track action page") { page ->
                Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (page == "Actions") {
                        GlassControlSurface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(22.dp), tintAlpha = .20f) {
                            Column(Modifier.padding(5.dp)) {
                                if (playback.track?.id != track.id) MusicActionRow(stringResource(R.string.ui_play_now), Icons.Rounded.PlayArrow, { MusicPlayback.play(listOf(track.id)); onDismiss() }, enabled = track.available)
                                MusicActionRow(stringResource(R.string.ui_play_next), Icons.Rounded.PlaylistPlay, { MusicPlayback.enqueue(listOf(track.id), true); onDismiss() }, enabled = track.available)
                                MusicActionRow(stringResource(R.string.ui_add_to_queue), Icons.Rounded.QueueMusic, { MusicPlayback.enqueue(listOf(track.id)); onDismiss() }, enabled = track.available)
                                MusicActionRow(stringResource(R.string.ui_add_to_playlist), Icons.Rounded.PlaylistAdd, onPlaylist, forward = true)
                                MusicActionRow(if (track.id in state.favorites) "Remove favorite" else "Add favorite", if (track.id in state.favorites) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder, { MusicRepository.favorite(track.id); onDismiss() })
                            }
                        }
                        if (extraActions.isNotEmpty()) {
                            GlassControlSurface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(22.dp), tintAlpha = .16f) {
                                Column(Modifier.padding(5.dp)) { extraActions.forEach { (label, action) -> MusicActionRow(label, when {
                                    label == "Lyrics" -> Icons.Rounded.Lyrics
                                    label == "Sleep timer" -> Icons.Rounded.Schedule
                                    label == "Audio output" -> Icons.Rounded.DevicesOther
                                    label.startsWith("Skip backward") -> Icons.Rounded.FastRewind
                                    label.startsWith("Skip forward") -> Icons.Rounded.FastForward
                                    label.startsWith("Move") -> Icons.Rounded.ArrowUpward
                                    else -> Icons.Rounded.RemoveCircleOutline
                                }, action) } }
                            }
                        }
                        GlassControlSurface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(22.dp), tintAlpha = .12f) {
                            Column(Modifier.padding(5.dp)) {
                                MusicActionRow(stringResource(R.string.ui_track_information), Icons.Rounded.Info, { section = "Track information" }, forward = true)
                                if (track.downloadId != null && downloads.any { it.id == track.downloadId }) MusicActionRow(stringResource(R.string.ui_open_download_details), Icons.Rounded.Download, { onDownload(track.downloadId); onDismiss() }, forward = true)
                                MusicActionRow(stringResource(R.string.ui_manage_file), Icons.Rounded.FolderOpen, { section = "Manage file" }, forward = true)
                            }
                        }
                    } else if (page == "Manage file") {
                        GlassControlSurface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(22.dp), tintAlpha = .18f) {
                            Column(Modifier.padding(5.dp)) {
                                if (TagEditor.editable(track)) MusicActionRow(stringResource(R.string.ui_edit_song_info), Icons.Rounded.Edit, { editing = true }, subtitle = stringResource(R.string.ui_changes_the_tags_inside_the_mp3_file))
                                MusicActionRow(stringResource(R.string.ui_open_file_location), Icons.Rounded.FolderOpen, { runCatching { context.startActivity(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).putExtra("android.provider.extra.INITIAL_URI", Uri.parse(track.uri))) }.onFailure { MusicRepository.message.value = it.message }; onDismiss() })
                                MusicActionRow(stringResource(R.string.ui_remove_from_library), Icons.Rounded.LibraryMusic, { MusicRepository.remove(setOf(track.id)); onDismiss() }, subtitle = stringResource(R.string.ui_keep_the_audio_file_on_your_phone))
                                HorizontalDivider(Modifier.padding(horizontal = 12.dp, vertical = 5.dp), color = MaterialTheme.colorScheme.outline.copy(alpha = .22f))
                                MusicActionRow(stringResource(R.string.ui_delete_audio_file), Icons.Rounded.DeleteOutline, { deleting = true }, subtitle = stringResource(R.string.ui_permanently_delete_the_source_file), destructive = true)
                            }
                        }
                    } else {
                        GlassControlSurface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(22.dp), tintAlpha = .16f) {
                            Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                listOf("Title" to track.title, "Artist" to track.artist, "Album" to track.album, "File" to track.filename,
                                    "Audio" to "${track.format} · ${if (track.bitrate > 0) "${track.bitrate / 1000} kbps" else "Bitrate unavailable"} · ${bytesLabel(track.bytes)}", "Location" to track.uri).forEach { (label, value) ->
                                    if (value.isNotBlank()) Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        androidx.compose.foundation.text.selection.SelectionContainer { Text(value, style = MaterialTheme.typography.bodyMedium) }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    if (deleting) GlassConfirmDialog(onDismissRequest = { deleting = false }, title = { Text(stringResource(R.string.ui_permanently_delete_this_audio_file)) }, text = { Text("${track.filename}\nThis deletes the source file, including an imported file when its provider allows deletion.") }, confirmButton = { TextButton(onClick = { scope.launch {
        runCatching { withContext(Dispatchers.IO) {
            val uri = Uri.parse(track.uri)
            check(context.contentResolver.delete(uri, null, null) > 0) { "Provider did not allow deletion. Delete it using your file manager." }
            MusicRepository.remove(setOf(track.id))
        } }.onFailure { MusicRepository.message.value = it.message }; deleting = false; onDismiss()
    } }) { Text(stringResource(R.string.ui_delete_file)) } }, dismissButton = { TextButton(onClick = { deleting = false }) { Text(stringResource(R.string.ui_cancel)) } })
}
