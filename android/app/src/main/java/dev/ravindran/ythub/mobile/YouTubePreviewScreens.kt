package dev.ravindran.ythub.mobile

import android.net.Uri
import android.view.TextureView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import coil.compose.AsyncImage
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private val PreviewPagePadding = 16.dp
private val PreviewSuccessColor = Color(0xFF28B872)

@OptIn(ExperimentalMaterial3Api::class)
@androidx.annotation.OptIn(UnstableApi::class)
@Composable
internal fun YouTubeVideoPreviewScreen(
    result: YouTubeResult,
    onBack: () -> Unit,
    onQueued: (String) -> Unit,
    onOpenDownloads: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs by DownloadStore.prefs.collectAsStateWithLifecycle()
    val jobs by DownloadStore.items.collectAsStateWithLifecycle()
    val resultKey = remember(result.url) { normalizeYouTubeKey(result.url) }
    val matchingJob = remember(jobs, resultKey) {
        jobs.firstOrNull { normalizeYouTubeKey(it.media.url) == resultKey }
    }

    var stream by remember(result.url) { mutableStateOf<PreviewStreamInfo?>(null) }
    var loadingStream by remember(result.url) { mutableStateOf(true) }
    var streamError by remember(result.url) { mutableStateOf("") }
    var retryToken by remember { mutableIntStateOf(0) }

    var audioOnly by rememberSaveable(result.id) { mutableStateOf(true) }
    var quality by rememberSaveable(result.id, audioOnly) {
        mutableStateOf(if (audioOnly) prefs.audioQuality else prefs.videoQuality)
    }
    var showQualitySheet by remember { mutableStateOf(false) }
    var enqueueBusy by remember { mutableStateOf(false) }

    // ExoPlayer preview state
    var isPlaying by remember { mutableStateOf(false) }
    var isBuffering by remember { mutableStateOf(true) }
    var isMuted by remember { mutableStateOf(false) }
    var positionMs by remember { mutableLongStateOf(0L) }
    var durationMs by remember { mutableLongStateOf(result.durationSeconds * 1000L) }
    var showControls by remember { mutableStateOf(true) }
    var videoAspect by remember { mutableFloatStateOf(16f / 9f) }
    var seeking by remember { mutableStateOf(false) }
    var seekDraft by remember { mutableFloatStateOf(0f) }

    val player = remember(result.url) {
        ExoPlayer.Builder(context).build().apply {
            setAudioAttributes(
                AudioAttributes.Builder()
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .setUsage(C.USAGE_MEDIA)
                    .build(),
                true
            )
            playWhenReady = true
        }
    }

    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying = playing
                if (playing && MusicPlayback.state.value.playing) {
                    MusicPlayback.toggle()
                }
            }
            override fun onPlaybackStateChanged(state: Int) {
                isBuffering = state == Player.STATE_BUFFERING
                if (state == Player.STATE_READY && player.duration > 0L) {
                    durationMs = player.duration
                }
            }
            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) {
                    videoAspect = (videoSize.width.toFloat() * videoSize.pixelWidthHeightRatio) / videoSize.height.toFloat()
                }
            }
            override fun onPlayerError(error: PlaybackException) {
                streamError = "Could not play preview (${error.errorCodeName}). Tap Retry or open on YouTube."
                isBuffering = false
            }
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
            player.release()
        }
    }

    LaunchedEffect(result.url, retryToken) {
        loadingStream = true
        streamError = ""
        isBuffering = true
        try {
            val resolved = DownloadStore.resolvePreviewStream(result.url)
            stream = resolved
            if (resolved.durationSeconds > 0L) durationMs = resolved.durationSeconds * 1000L
            if (resolved.width > 0 && resolved.height > 0) {
                videoAspect = resolved.width.toFloat() / resolved.height.toFloat()
            }
            val dataSourceFactory = DefaultHttpDataSource.Factory()
                .setAllowCrossProtocolRedirects(true)
                .setConnectTimeoutMs(10_000)
                .setReadTimeoutMs(15_000)
                .apply {
                    if (resolved.headers.isNotEmpty()) {
                        setDefaultRequestProperties(resolved.headers)
                    } else {
                        setUserAgent("Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/131.0.0.0 Mobile Safari/537.36")
                    }
                }
            val mediaSourceFactory = ProgressiveMediaSource.Factory(dataSourceFactory)
            val source = if (resolved.audioUrl.isNotBlank()) {
                val videoSource = mediaSourceFactory.createMediaSource(MediaItem.fromUri(Uri.parse(resolved.videoUrl)))
                val audioSource = mediaSourceFactory.createMediaSource(MediaItem.fromUri(Uri.parse(resolved.audioUrl)))
                MergingMediaSource(videoSource, audioSource)
            } else {
                mediaSourceFactory.createMediaSource(MediaItem.fromUri(Uri.parse(resolved.videoUrl)))
            }
            player.setMediaSource(source)
            player.prepare()
            player.playWhenReady = true
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            streamError = e.message?.ifBlank { "Preview stream unavailable." } ?: "Preview stream unavailable."
        } finally {
            loadingStream = false
        }
    }

    LaunchedEffect(player, isPlaying, seeking) {
        while (true) {
            if (!seeking && player.isPlaying) {
                positionMs = player.currentPosition.coerceAtLeast(0L)
                if (player.duration > 0L) durationMs = player.duration
            }
            delay(250)
        }
    }

    LaunchedEffect(isPlaying, showControls) {
        if (isPlaying && showControls) {
            delay(3500)
            showControls = false
        }
    }

    LaunchedEffect(isMuted) {
        player.volume = if (isMuted) 0f else 1f
    }

    val displayTitle = stream?.title?.ifBlank { result.title } ?: result.title
    val displayChannel = stream?.channel?.ifBlank { result.channel } ?: result.channel
    val displayThumb = stream?.thumbnail?.ifBlank { result.thumbnail } ?: result.thumbnail
    val displayDuration = (stream?.durationSeconds ?: 0L).takeIf { it > 0L } ?: result.durationSeconds
    val displayViews = result.viewsText.ifBlank {
        stream?.views?.takeIf { it > 0L }?.let { formatCompactViews(it) }.orEmpty()
    }

    fun queueNow() {
        if (enqueueBusy) return
        enqueueBusy = true
        scope.launch {
            runCatching {
                val info = MediaInfo(
                    url = result.url,
                    title = displayTitle,
                    channel = displayChannel,
                    thumbnail = highResYouTubeThumb(displayThumb),
                    duration = displayDuration,
                    playlist = false,
                    count = 1
                )
                DownloadStore.enqueueWhenReady(info, audioOnly, quality)
            }.onSuccess { id ->
                onQueued(id)
            }.onFailure { err ->
                MusicRepository.message.value = err.message ?: "Could not add to queue"
            }
            enqueueBusy = false
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(bottom = LocalMusicBottomPadding.current + 28.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // 16:9 video preview player with audio
        Box(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = PreviewPagePadding)
                .clip(RoundedCornerShape(22.dp))
                .background(Color.Black)
                .aspectRatio(videoAspect.coerceIn(1.2f, 2.1f))
                .clickable { showControls = !showControls }
        ) {
            // Thumbnail placeholder while loading / on error
            if (displayThumb.isNotBlank()) {
                AsyncImage(
                    model = highResYouTubeThumb(displayThumb, 720),
                    contentDescription = displayTitle,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop
                )
            }

            if (stream != null && streamError.isBlank()) {
                AndroidView(
                    factory = { ctx ->
                        TextureView(ctx).also { tv ->
                            player.setVideoTextureView(tv)
                        }
                    },
                    update = { tv ->
                        player.setVideoTextureView(tv)
                    },
                    modifier = Modifier.fillMaxSize()
                )
            }

            // Dim scrim when loading, errored, or controls visible
            val scrimVisible = loadingStream || isBuffering || streamError.isNotBlank() || showControls || !isPlaying
            this@Column.AnimatedVisibility(visible = scrimVisible, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.fillMaxSize()) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                listOf(Color.Black.copy(alpha = 0.45f), Color.Black.copy(alpha = 0.25f), Color.Black.copy(alpha = 0.72f))
                            )
                        )
                )
            }

            // Top-right mute toggle + badge
            Row(
                Modifier
                    .align(Alignment.TopEnd)
                    .padding(10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(color = Color.Black.copy(alpha = 0.65f), shape = RoundedCornerShape(10.dp)) {
                    Text(
                        if (stream != null && streamError.isBlank()) "PREVIEW · AUDIO ON".let { if (isMuted) "MUTED" else it } else "PREVIEW",
                        Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White
                    )
                }
                if (stream != null && streamError.isBlank()) {
                    IconButton(
                        onClick = { isMuted = !isMuted },
                        modifier = Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.55f))
                    ) {
                        Icon(
                            if (isMuted) Icons.Rounded.VolumeOff else Icons.Rounded.VolumeUp,
                            contentDescription = if (isMuted) "Unmute" else "Mute",
                            tint = Color.White,
                            modifier = Modifier.size(19.dp)
                        )
                    }
                }
            }

            // Center control / spinner / error state
            when {
                streamError.isNotBlank() -> {
                    Column(
                        Modifier
                            .align(Alignment.Center)
                            .padding(horizontal = 20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Rounded.WifiOff, null, tint = Color.White, modifier = Modifier.size(28.dp))
                        Text(
                            streamError,
                            style = MaterialTheme.typography.bodySmall,
                            color = Color.White,
                            textAlign = TextAlign.Center,
                            maxLines = 3
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilledTonalButton(onClick = { retryToken++ }) {
                                Icon(Icons.Rounded.Refresh, null, Modifier.size(16.dp))
                                Spacer(Modifier.width(5.dp))
                                Text("Retry")
                            }
                            OutlinedButton(
                                onClick = { openYouTubeLink(context, result.url) },
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White)
                            ) {
                                Text("YouTube")
                            }
                        }
                    }
                }
                loadingStream || isBuffering -> {
                    Column(
                        Modifier.align(Alignment.Center),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        CircularProgressIndicator(Modifier.size(34.dp), color = Color.White, strokeWidth = 3.dp)
                        Text(
                            if (loadingStream) "Loading video & audio preview…" else "Buffering…",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White.copy(alpha = 0.9f)
                        )
                    }
                }
                showControls || !isPlaying -> {
                    IconButton(
                        onClick = {
                            if (player.playbackState == Player.STATE_ENDED) player.seekTo(0)
                            if (player.isPlaying) player.pause() else player.play()
                            showControls = true
                        },
                        modifier = Modifier
                            .align(Alignment.Center)
                            .size(58.dp)
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.62f))
                    ) {
                        Icon(
                            if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            contentDescription = if (isPlaying) "Pause preview" else "Play preview",
                            tint = Color.White,
                            modifier = Modifier.size(34.dp)
                        )
                    }
                }
            }

            // Bottom seek bar
            if (stream != null && streamError.isBlank() && (showControls || !isPlaying)) {
                Row(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    val safeDuration = durationMs.coerceAtLeast(1L)
                    val shownPos = if (seeking) (seekDraft * safeDuration).toLong() else positionMs.coerceIn(0L, safeDuration)
                    Text(durationLabel(shownPos / 1000), style = MaterialTheme.typography.labelSmall, color = Color.White)
                    Slider(
                        value = if (seeking) seekDraft else (positionMs.toFloat() / safeDuration.toFloat()).coerceIn(0f, 1f),
                        onValueChange = { seeking = true; seekDraft = it },
                        onValueChangeFinished = {
                            player.seekTo((seekDraft * safeDuration).toLong())
                            seeking = false
                        },
                        modifier = Modifier.weight(1f),
                        colors = SliderDefaults.colors(
                            thumbColor = MobileUi.accent,
                            activeTrackColor = MobileUi.accent,
                            inactiveTrackColor = Color.White.copy(alpha = 0.35f)
                        )
                    )
                    Text(durationLabel(safeDuration / 1000), style = MaterialTheme.typography.labelSmall, color = Color.White)
                }
            }
        }

        // Metadata section
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = PreviewPagePadding),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(displayTitle, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, lineHeight = 26.sp)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    displayChannel.ifBlank { "YouTube" },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (displayViews.isNotBlank()) {
                    Text("·", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(displayViews, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (displayDuration > 0L) {
                    Text("·", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(durationLabel(displayDuration), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }

        // Active / completed queue banner if already added
        if (matchingJob != null) {
            GlassControlSurface(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = PreviewPagePadding),
                shape = RoundedCornerShape(20.dp),
                tintAlpha = .24f
            ) {
                Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Icon(
                            when (matchingJob.state) {
                                "Completed" -> Icons.Rounded.CheckCircle
                                "Failed", "Cancelled" -> Icons.Rounded.ErrorOutline
                                else -> Icons.Rounded.Downloading
                            },
                            null,
                            tint = if (matchingJob.state == "Completed") PreviewSuccessColor else if (matchingJob.state == "Failed") MaterialTheme.colorScheme.error else MobileUi.accent
                        )
                        Column(Modifier.weight(1f)) {
                            Text(
                                when (matchingJob.state) {
                                    "Completed" -> "Downloaded"
                                    "Queued" -> "In download queue"
                                    "Downloading" -> "Downloading · ${matchingJob.progress.toInt()}%"
                                    else -> matchingJob.state
                                },
                                style = MaterialTheme.typography.titleSmall
                            )
                            Text(matchingJob.line, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        TextButton(onClick = onOpenDownloads) { Text("View") }
                    }
                    if (!matchingJob.terminal) {
                        LinearProgressIndicator(
                            progress = { (matchingJob.progress / 100f).coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(50))
                        )
                    }
                }
            }
        }

        // Download confirmation controls
        GlassControlSurface(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = PreviewPagePadding),
            shape = RoundedCornerShape(24.dp),
            tintAlpha = .20f
        ) {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Download this track", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                FormatSelector(audioOnly) { audioOnly = it }
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .clickable { showQualitySheet = true }
                        .padding(horizontal = 8.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Icon(Icons.Rounded.HighQuality, null, tint = MobileUi.accent, modifier = Modifier.size(22.dp))
                    Column(Modifier.weight(1f)) {
                        Text("Quality", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                        Text(qualityLabel(audioOnly, quality), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Icon(Icons.Rounded.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                PrimaryButton(
                    text = when {
                        enqueueBusy -> "Adding to queue…"
                        matchingJob != null && !matchingJob.terminal && matchingJob.audio == audioOnly -> "Already in queue"
                        audioOnly -> "Download audio (MP3)"
                        else -> "Download video (MP4)"
                    },
                    icon = if (matchingJob != null && !matchingJob.terminal && matchingJob.audio == audioOnly) Icons.Rounded.Check else Icons.Rounded.Download,
                    onClick = ::queueNow,
                    enabled = !enqueueBusy && !(matchingJob != null && !matchingJob.terminal && matchingJob.audio == audioOnly)
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(
                        onClick = { openYouTubeLink(context, result.url) },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Icon(Icons.Rounded.OpenInNew, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Open YouTube", maxLines = 1)
                    }
                    FilledTonalButton(
                        onClick = onBack,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Back to list", maxLines = 1)
                    }
                }
            }
        }
    }

    if (showQualitySheet) {
        GlassSheet(onDismissRequest = { showQualitySheet = false }) {
            Column(Modifier.fillMaxWidth().padding(PreviewPagePadding).navigationBarsPadding()) {
                Text(if (audioOnly) "MP3 audio quality" else "Video quality", style = MaterialTheme.typography.headlineSmall)
                Spacer(Modifier.height(8.dp))
                val choices = if (audioOnly) listOf("320", "256", "192", "128", "best") else listOf("best", "2160", "1440", "1080", "720", "480")
                choices.forEach { option ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 50.dp)
                            .clickable { quality = option; showQualitySheet = false },
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(selected = option == quality, onClick = { quality = option; showQualitySheet = false })
                        Text(qualityLabel(audioOnly, option), modifier = Modifier.padding(start = 8.dp))
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun YouTubePlaylistPreviewScreen(
    result: YouTubeResult,
    onBack: () -> Unit,
    onPreviewTrack: (YouTubeResult) -> Unit,
    onQueued: (String) -> Unit,
    onOpenDownloads: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs by DownloadStore.prefs.collectAsStateWithLifecycle()
    val jobs by DownloadStore.items.collectAsStateWithLifecycle()
    val jobsByKey = remember(jobs) {
        jobs.groupBy { normalizeYouTubeKey(it.media.url) }
            .mapValues { (_, list) -> list.firstOrNull { !it.terminal } ?: list.first() }
    }

    var preview by remember(result.id) { mutableStateOf<YouTubePlaylistPreview?>(null) }
    var loading by remember(result.id) { mutableStateOf(true) }
    var loadError by remember(result.id) { mutableStateOf("") }
    var retryToken by remember { mutableIntStateOf(0) }

    var audioOnly by rememberSaveable(result.id) { mutableStateOf(true) }
    var quality by rememberSaveable(result.id, audioOnly) {
        mutableStateOf(if (audioOnly) prefs.audioQuality else prefs.videoQuality)
    }
    var showQualitySheet by remember { mutableStateOf(false) }
    var saveAsPlaylist by rememberSaveable(result.id) {
        mutableStateOf(MusicRepository.state.value.settings.downloadPlaylists)
    }
    var playlistName by rememberSaveable(result.id) { mutableStateOf(result.title) }
    var selectionMode by remember(result.id) { mutableStateOf(false) }
    var selectedIds by remember(result.id) { mutableStateOf(setOf<String>()) }
    var enqueueBusy by remember { mutableStateOf(false) }

    LaunchedEffect(result.url, retryToken) {
        loading = true
        loadError = ""
        try {
            val fast = runCatching { fetchYouTubePlaylist(result.url, result) }.getOrNull()
            if (fast != null && fast.tracks.isNotEmpty()) {
                preview = fast
                if (playlistName.isBlank()) playlistName = fast.title
            } else {
                val playlistId = parsePlaylistId(result.url)
                if (fast != null && playlistId.startsWith("RD")) {
                    val radio = fetchYouTubeRadioPlaylist(result)
                    preview = radio
                    if (playlistName.isBlank()) playlistName = radio.title
                } else {
                    // Fallback to yt-dlp flat-playlist if WEB_REMIX browse returned empty
                    val analyzed = DownloadStore.analyze(result.url, true)
                    check(analyzed.entries.isNotEmpty()) { "No tracks were found in this playlist." }
                    val fallbackTracks = analyzed.entries.map { entry ->
                        val entryKey = normalizeYouTubeKey(entry.url).removePrefix("v:")
                        YouTubeResult(
                            id = entryKey,
                            type = "video",
                            title = entry.title,
                            channel = entry.channel,
                            thumbnail = highResYouTubeThumb(entry.thumbnail, 360),
                            url = entry.url,
                            durationSeconds = entry.duration,
                            badge = "SONG"
                        )
                    }
                    preview = YouTubePlaylistPreview(
                        id = parsePlaylistId(result.url).ifBlank { result.id },
                        title = analyzed.title.ifBlank { result.title },
                        channel = analyzed.channel.ifBlank { result.channel },
                        thumbnail = highResYouTubeThumb(analyzed.thumbnail.ifBlank { result.thumbnail }, 720),
                        itemCountText = "${fallbackTracks.size} tracks",
                        url = result.url,
                        tracks = fallbackTracks
                    )
                    if (playlistName.isBlank()) playlistName = analyzed.title.ifBlank { result.title }
                }
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            loadError = e.message?.ifBlank { "Could not load playlist tracks." } ?: "Could not load playlist tracks."
        } finally {
            loading = false
        }
    }

    val tracks = preview?.tracks.orEmpty()
    val totalDuration = remember(tracks) { tracks.sumOf { it.durationSeconds } }
    val selectedTracks = remember(tracks, selectedIds) { tracks.filter { it.id in selectedIds } }
    val activeQueueCount = remember(jobs) { jobs.count { !it.terminal } }

    fun queueWholePlaylist() {
        val current = preview ?: return
        if (enqueueBusy || current.tracks.isEmpty()) return
        if (audioOnly && saveAsPlaylist && playlistName.isBlank()) {
            MusicRepository.message.value = "Enter a name for the playlist"
            return
        }
        enqueueBusy = true
        scope.launch {
            runCatching {
                val chosen = if (selectionMode && selectedTracks.isNotEmpty()) selectedTracks else current.tracks
                val info = youTubePlaylistToMediaInfo(current, chosen)
                DownloadStore.enqueueWhenReady(
                    media = info,
                    audio = audioOnly,
                    quality = quality,
                    createLibraryPlaylist = if (audioOnly) saveAsPlaylist else false,
                    libraryPlaylistName = if (audioOnly && saveAsPlaylist) playlistName.trim() else null
                )
            }.onSuccess { id ->
                if (selectionMode) {
                    selectionMode = false
                    selectedIds = emptySet()
                }
                onQueued(id)
            }.onFailure { err ->
                MusicRepository.message.value = err.message ?: "Could not queue playlist"
            }
            enqueueBusy = false
        }
    }

    fun queueSingleTrack(track: YouTubeResult) {
        scope.launch {
            runCatching {
                DownloadStore.enqueueWhenReady(youtubeResultToMediaInfo(track), audioOnly, quality)
            }.onSuccess { id ->
                onQueued(id)
            }.onFailure { err ->
                MusicRepository.message.value = err.message ?: "Could not queue track"
            }
        }
    }

    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = PreviewPagePadding,
                end = PreviewPagePadding,
                top = 8.dp,
                bottom = LocalMusicBottomPadding.current + 36.dp
            ),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // YouTube Music style Hero Header
            item {
                val heroThumb = preview?.thumbnail?.ifBlank { result.thumbnail } ?: result.thumbnail
                val heroTitle = preview?.title?.ifBlank { result.title } ?: result.title
                val heroChannel = preview?.channel?.ifBlank { result.channel } ?: result.channel
                val heroCount = preview?.itemCountText?.ifBlank { result.itemCountText } ?: result.itemCountText

                Box(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(28.dp))
                        .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.35f))
                ) {
                    if (heroThumb.isNotBlank()) {
                        AsyncImage(
                            model = highResYouTubeThumb(heroThumb, 720),
                            contentDescription = null,
                            modifier = Modifier.matchParentSize().blur(42.dp),
                            contentScale = ContentScale.Crop,
                            alpha = 0.32f
                        )
                    }
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .padding(20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Box(
                            Modifier
                                .size(196.dp)
                                .clip(RoundedCornerShape(20.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant)
                                .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(20.dp))
                        ) {
                            AsyncImage(
                                model = highResYouTubeThumb(heroThumb, 720),
                                contentDescription = heroTitle,
                                modifier = Modifier.fillMaxSize(),
                                contentScale = ContentScale.Crop
                            )
                            Surface(
                                Modifier
                                    .align(Alignment.BottomEnd)
                                    .padding(8.dp),
                                color = Color.Black.copy(alpha = 0.72f),
                                shape = RoundedCornerShape(8.dp)
                            ) {
                                Text(
                                    "PLAYLIST",
                                    Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color.White
                                )
                            }
                        }

                        Text(
                            heroTitle,
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.Bold,
                            textAlign = TextAlign.Center,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (heroChannel.isNotBlank()) {
                            Text(
                                heroChannel,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        val metaLine = buildList {
                            if (heroCount.isNotBlank()) add(heroCount)
                            if (totalDuration > 0L) add(durationLabel(totalDuration))
                        }.joinToString(" · ")
                        if (metaLine.isNotBlank()) {
                            Text(metaLine, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }

                        // Action chips row
                        Row(
                            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)
                        ) {
                            FilterChip(
                                selected = audioOnly,
                                onClick = { audioOnly = true },
                                leadingIcon = { Icon(Icons.Rounded.MusicNote, null, Modifier.size(16.dp)) },
                                label = { Text("MP3") }
                            )
                            FilterChip(
                                selected = !audioOnly,
                                onClick = { audioOnly = false },
                                leadingIcon = { Icon(Icons.Rounded.Videocam, null, Modifier.size(16.dp)) },
                                label = { Text("MP4") }
                            )
                            AssistChip(
                                onClick = { showQualitySheet = true },
                                leadingIcon = { Icon(Icons.Rounded.HighQuality, null, Modifier.size(16.dp)) },
                                label = { Text(qualityLabel(audioOnly, quality)) }
                            )
                            if (tracks.isNotEmpty()) {
                                FilterChip(
                                    selected = selectionMode,
                                    onClick = {
                                        selectionMode = !selectionMode
                                        if (!selectionMode) selectedIds = emptySet()
                                    },
                                    leadingIcon = { Icon(Icons.Rounded.Checklist, null, Modifier.size(16.dp)) },
                                    label = { Text(if (selectionMode && selectedIds.isNotEmpty()) "${selectedIds.size} selected" else "Select") }
                                )
                            }
                        }

                        if (audioOnly && preview != null) {
                            PlaylistDownloadOptions(
                                enabled = saveAsPlaylist,
                                onEnabled = { saveAsPlaylist = it },
                                name = playlistName,
                                onName = { playlistName = it }
                            )
                        }

                        // Primary download button
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Button(
                                onClick = ::queueWholePlaylist,
                                enabled = !loading && tracks.isNotEmpty() && !enqueueBusy && (!audioOnly || !saveAsPlaylist || playlistName.isNotBlank()),
                                modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                                shape = RoundedCornerShape(16.dp)
                            ) {
                                Icon(if (enqueueBusy) Icons.Rounded.Downloading else Icons.Rounded.Download, null, Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    when {
                                        enqueueBusy -> "Adding…"
                                        selectionMode && selectedIds.isNotEmpty() -> "Download ${selectedIds.size}"
                                        else -> "Download all"
                                    },
                                    maxLines = 1
                                )
                            }
                            if (selectionMode && selectedIds.isNotEmpty()) {
                                FilledTonalButton(
                                    onClick = {
                                        scope.launch {
                                            runCatching {
                                                DownloadStore.enqueueMultiple(selectedTracks.map(::youtubeResultToMediaInfo), audioOnly, quality)
                                            }.onSuccess { ids ->
                                                ids.firstOrNull()?.let(onQueued)
                                                selectionMode = false
                                                selectedIds = emptySet()
                                            }.onFailure { err ->
                                                MusicRepository.message.value = err.message ?: "Could not queue selected tracks"
                                            }
                                        }
                                    },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                    shape = RoundedCornerShape(16.dp)
                                ) {
                                    Text("Queue each")
                                }
                            } else {
                                FilledTonalIconButton(
                                    onClick = { openYouTubeLink(context, result.url) },
                                    modifier = Modifier.size(48.dp)
                                ) {
                                    Icon(Icons.Rounded.OpenInNew, "Open playlist on YouTube")
                                }
                            }
                        }

                        if (activeQueueCount > 0) {
                            TextButton(onClick = onOpenDownloads) {
                                Icon(Icons.Rounded.Downloading, null, Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("$activeQueueCount in download queue · View")
                            }
                        }
                    }
                }
            }

            if (selectionMode && tracks.isNotEmpty()) {
                item {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("${selectedIds.size} of ${tracks.size} selected", style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
                        TextButton(onClick = {
                            selectedIds = if (selectedIds.size == tracks.size) emptySet() else tracks.map { it.id }.toSet()
                        }) {
                            Text(if (selectedIds.size == tracks.size) "Clear all" else "Select all")
                        }
                    }
                }
            }

            if (loading) {
                item {
                    Column(
                        Modifier.fillMaxWidth().padding(vertical = 36.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        CircularProgressIndicator(Modifier.size(30.dp), color = MobileUi.accent, strokeWidth = 3.dp)
                        Text("Loading playlist tracks…", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            } else if (loadError.isNotBlank()) {
                item {
                    GlassControlSurface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp), tintAlpha = .22f) {
                        Column(
                            Modifier.fillMaxWidth().padding(18.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(Icons.Rounded.ErrorOutline, null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(28.dp))
                            Text(loadError, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center)
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Button(onClick = { retryToken++ }) { Text("Retry") }
                                OutlinedButton(onClick = { openYouTubeLink(context, result.url) }) { Text("Open on YouTube") }
                            }
                        }
                    }
                }
            } else if (tracks.isNotEmpty()) {
                item {
                    Row(Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 2.dp, start = 4.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("TRACKS", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                        Text("Tap a song to preview", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }

                itemsIndexed(tracks, key = { index, track -> "pl-${track.id}-$index" }) { index, track ->
                    val trackJob = jobsByKey[normalizeYouTubeKey(track.url)]
                    val isSelected = track.id in selectedIds
                    Column {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(if (isSelected) MobileUi.accent.copy(alpha = 0.12f) else Color.Transparent)
                                .clickable {
                                    if (selectionMode) {
                                        selectedIds = if (isSelected) selectedIds - track.id else selectedIds + track.id
                                    } else {
                                        onPreviewTrack(track)
                                    }
                                }
                                .padding(horizontal = 4.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            if (selectionMode) {
                                Checkbox(
                                    checked = isSelected,
                                    onCheckedChange = { checked ->
                                        selectedIds = if (checked) selectedIds + track.id else selectedIds - track.id
                                    },
                                    modifier = Modifier.size(32.dp)
                                )
                            } else {
                                Text(
                                    "%02d".format(index + 1),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier.width(24.dp)
                                )
                            }

                            Box(
                                Modifier
                                    .size(50.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(MaterialTheme.colorScheme.surfaceVariant)
                            ) {
                                AsyncImage(
                                    model = highResYouTubeThumb(track.thumbnail, 360),
                                    contentDescription = track.title,
                                    modifier = Modifier.fillMaxSize(),
                                    contentScale = ContentScale.Crop
                                )
                                Box(
                                    Modifier
                                        .align(Alignment.Center)
                                        .size(22.dp)
                                        .clip(CircleShape)
                                        .background(Color.Black.copy(alpha = 0.45f)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(Icons.Rounded.PlayArrow, null, tint = Color.White, modifier = Modifier.size(14.dp))
                                }
                            }

                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    track.title,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                val subtitle = buildList {
                                    if (track.channel.isNotBlank()) add(track.channel)
                                    if (track.durationSeconds > 0L) add(durationLabel(track.durationSeconds))
                                }.joinToString(" · ")
                                if (subtitle.isNotBlank()) {
                                    Text(
                                        subtitle,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }

                            when {
                                trackJob?.state == "Completed" -> Icon(Icons.Rounded.CheckCircle, "Downloaded", tint = PreviewSuccessColor, modifier = Modifier.size(22.dp).padding(end = 2.dp))
                                trackJob != null && !trackJob.terminal -> Box(Modifier.size(36.dp), contentAlignment = Alignment.Center) {
                                    CircularProgressIndicator(
                                        progress = { (trackJob.progress / 100f).coerceIn(0.08f, 1f) },
                                        modifier = Modifier.size(22.dp),
                                        strokeWidth = 2.5.dp,
                                        color = MobileUi.accent
                                    )
                                }
                                else -> IconButton(
                                    onClick = { queueSingleTrack(track) },
                                    modifier = Modifier.size(36.dp)
                                ) {
                                    Icon(Icons.Rounded.Download, "Queue ${track.title}", modifier = Modifier.size(20.dp), tint = MobileUi.accent)
                                }
                            }
                        }
                        HorizontalDivider(
                            Modifier.padding(start = 74.dp),
                            thickness = 0.5.dp,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f)
                        )
                    }
                }
            }
        }
    }

    if (showQualitySheet) {
        GlassSheet(onDismissRequest = { showQualitySheet = false }) {
            Column(Modifier.fillMaxWidth().padding(PreviewPagePadding).navigationBarsPadding()) {
                Text(if (audioOnly) "MP3 audio quality" else "Video quality", style = MaterialTheme.typography.headlineSmall)
                Spacer(Modifier.height(8.dp))
                val choices = if (audioOnly) listOf("320", "256", "192", "128", "best") else listOf("best", "2160", "1440", "1080", "720", "480")
                choices.forEach { option ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 50.dp)
                            .clickable { quality = option; showQualitySheet = false },
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(selected = option == quality, onClick = { quality = option; showQualitySheet = false })
                        Text(qualityLabel(audioOnly, option), modifier = Modifier.padding(start = 8.dp))
                    }
                }
            }
        }
    }
}

internal fun formatCompactViews(views: Long): String = when {
    views >= 1_000_000_000L -> String.format(java.util.Locale.US, "%.1fB views", views / 1_000_000_000.0)
    views >= 1_000_000L -> String.format(java.util.Locale.US, "%.1fM views", views / 1_000_000.0)
    views >= 1_000L -> String.format(java.util.Locale.US, "%.1fK views", views / 1_000.0)
    else -> "$views views"
}
