package dev.ravindran.ythub.mobile

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.audiofx.BassBoost
import android.media.audiofx.Equalizer
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.media3.common.*
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ShuffleOrder
import androidx.media3.session.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** The service owns the sole engine; UI and system controls share its MediaSession. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class MusicPlaybackService : MediaSessionService() {
    private lateinit var activeDeck: ExoPlayer
    private var standbyDeck: ExoPlayer? = null
    private var session: MediaSession? = null
    private val handler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val crossfade = CrossfadeController()
    private var restored = false
    private var pendingWidgetAction: String? = null
    private var lastSaved = 0L
    private var counted = ""
    private var heardMs = 0L
    private var eq: Equalizer? = null
    private var bass: BassBoost? = null
    private val fadeTick = object : Runnable {
        override fun run() {
            if (crossfade.phase != CrossfadePhase.FADING) return
            val now = SystemClock.elapsedRealtime()
            if (!activeDeck.isPlaying) {
                crossfade.pause(now)
                standbyDeck?.pause()
                return
            }
            val progress = crossfade.progress(now)
            val (outGain, inGain) = CrossfadeRules.equalPowerGains(progress)
            activeDeck.volume = outGain
            standbyDeck?.volume = inGain
            if (progress >= 1f) {
                completeCrossfade()
            } else {
                handler.postDelayed(this, 30L)
            }
        }
    }
    private val tick = object : Runnable {
        override fun run() {
            val now = SystemClock.elapsedRealtime()
            if (MusicRules.sleepExpired(MusicPlayback.deadline, now)) MusicPlayback.cancelTimer().also { cancelCrossfade(false); activeDeck.pause() }
            if (activeDeck.isPlaying) {
                heardMs += 500
                val id = activeDeck.currentMediaItem?.mediaId.orEmpty()
                if (id != counted && heardMs >= 5000) { MusicRepository.played(id); counted = id }
            }
            evaluateCrossfade(now)
            MusicPlayback.publish(activeDeck, eq, bass)
            if (now - lastSaved >= 5000) { save(); lastSaved = now }
            handler.postDelayed(this, 500)
        }
    }
    private fun musicAudioAttributes(): AudioAttributes = AudioAttributes.Builder()
        .setUsage(C.USAGE_MEDIA)
        .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
        .build()

    private fun buildDeck(handleAudioFocus: Boolean): ExoPlayer = ExoPlayer.Builder(this).build().apply {
        setAudioAttributes(musicAudioAttributes(), handleAudioFocus)
        setHandleAudioBecomingNoisy(handleAudioFocus)
        setWakeMode(C.WAKE_MODE_LOCAL)
        addListener(deckListener(this))
    }

    private fun deckListener(deck: ExoPlayer) = object : Player.Listener {
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (deck !== activeDeck) return
            MusicPlayback.lastPlayIntent = "$playWhenReady reason=$reason settings=${MusicRepository.state.value.settings} timer=${MusicPlayback.sleepMode}"
            android.util.Log.d("YTHubPlayback", MusicPlayback.lastPlayIntent)
            if (!playWhenReady && crossfade.phase == CrossfadePhase.FADING) {
                crossfade.pause(SystemClock.elapsedRealtime())
                standbyDeck?.pause()
            } else if (playWhenReady && crossfade.phase == CrossfadePhase.PAUSED) {
                standbyDeck?.play()
                crossfade.resume(SystemClock.elapsedRealtime())
                handler.removeCallbacks(fadeTick)
                handler.post(fadeTick)
            }
        }
        override fun onEvents(player: Player, events: Player.Events) {
            if (deck === activeDeck) MusicPlayback.publish(activeDeck, eq, bass)
        }
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            if (deck !== activeDeck) return
            cancelCrossfade(false)
            heardMs = 0; counted = ""
            if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO || reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT) {
                if (MusicPlayback.sleepMode == "End of track" || !MusicRepository.state.value.settings.autoNext) {
                    activeDeck.pause(); MusicPlayback.cancelTimer()
                }
            }
            save()
        }
        override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
            if (deck !== activeDeck) return
            if (reason == Player.DISCONTINUITY_REASON_SEEK || reason == Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT || reason == Player.DISCONTINUITY_REASON_REMOVE || reason == Player.DISCONTINUITY_REASON_SKIP) {
                cancelCrossfade(false)
            }
            if (reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION && MusicPlayback.sleepMode == "End of playlist" && oldPosition.mediaItemIndex >= 0 && activeDeck.currentTimeline.getNextWindowIndex(oldPosition.mediaItemIndex, Player.REPEAT_MODE_OFF, activeDeck.shuffleModeEnabled) == C.INDEX_UNSET) {
                activeDeck.pause(); MusicPlayback.cancelTimer()
            }
        }
        override fun onTimelineChanged(timeline: Timeline, reason: Int) {
            if (deck !== activeDeck) return
            if (reason == Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) cancelCrossfade(false)
        }
        override fun onPlaybackStateChanged(state: Int) {
            if (deck !== activeDeck) return
            if (state == Player.STATE_ENDED && MusicPlayback.sleepMode in listOf("End of playlist", "End of track")) { activeDeck.pause(); MusicPlayback.cancelTimer() }
        }
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (deck !== activeDeck) return
            if (!isPlaying) {
                if (crossfade.phase == CrossfadePhase.FADING) {
                    crossfade.pause(SystemClock.elapsedRealtime())
                    standbyDeck?.pause()
                }
                save()
            } else if (crossfade.phase == CrossfadePhase.PAUSED) {
                standbyDeck?.play()
                crossfade.resume(SystemClock.elapsedRealtime())
                handler.removeCallbacks(fadeTick)
                handler.post(fadeTick)
            }
        }
        override fun onAudioSessionIdChanged(audioSessionId: Int) {
            if (deck !== activeDeck) return
            attachEffects(audioSessionId)
        }
        override fun onPlayerError(error: PlaybackException) {
            if (deck !== activeDeck) {
                cancelCrossfade(false)
                return
            }
            cancelCrossfade(false)
            MusicPlayback.lastPlaybackError = "Cannot play this file: ${error.localizedMessage}"
            MusicPlayback.error.value = "Cannot play this file: ${error.localizedMessage}. Rescan the library to check access."
            save()
        }
    }

    private fun attachEffects(audioSessionId: Int) {
        releaseEffects()
        if (audioSessionId != C.AUDIO_SESSION_ID_UNSET) {
            eq = runCatching { Equalizer(0, audioSessionId) }.getOrNull()
            bass = runCatching { BassBoost(0, audioSessionId) }.getOrNull()
            applySettings()
        }
    }

    override fun onCreate() {
        super.onCreate()
        val notificationProvider = DefaultMediaNotificationProvider.Builder(this)
            .setChannelId("playback")
            .setChannelName(R.string.playback_channel_name)
            .setNotificationId(8)
            .build().apply {
                setSmallIcon(R.drawable.hertix_notification)
            }
        setMediaNotificationProvider(notificationProvider)
        activeDeck = buildDeck(handleAudioFocus = true)
        session = MediaSession.Builder(this, activeDeck)
            .setSessionActivity(
                PendingIntent.getActivity(
                    this,
                    700,
                    Intent(this, MainActivity::class.java).putExtra("open_player", true),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
            )
            .build()
        MusicPlayback.engineSettings = { applySettings() }
        scope.launch {
        MusicRepository.ready.first { it }
        val saved = MusicRepository.state.value
        if (saved.settings.restoreTrack && activeDeck.mediaItemCount == 0) {
            val (queue, index) = MusicRules.restore(saved.queue, saved.queueIndex, saved.tracks)
            val byId = saved.tracks.associateBy { it.id }
            val media = queue.mapNotNull { id -> byId[id]?.asMediaItem() }
            if (media.isNotEmpty()) { activeDeck.setMediaItems(media, index, if (saved.settings.rememberPosition && saved.queue.getOrNull(saved.queueIndex) == queue.getOrNull(index)) saved.position.coerceAtLeast(0) else 0); activeDeck.prepare() }
        }
        activeDeck.repeatMode = saved.repeat.coerceIn(0, 2); activeDeck.shuffleModeEnabled = saved.shuffle
        restored = true
        applySettings(); handler.post(tick)
        pendingWidgetAction?.let { action ->
            pendingWidgetAction = null
            handleWidgetAction(action)
        }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        if (action in listOf(HertixMusicWidgetProvider.ACTION_TOGGLE, HertixMusicWidgetProvider.ACTION_NEXT, HertixMusicWidgetProvider.ACTION_PREV)) {
            if (restored) handleWidgetAction(action!!) else pendingWidgetAction = action
        }
        return super.onStartCommand(intent, flags, startId)
    }

    private fun handleWidgetAction(action: String) {
        if (!::activeDeck.isInitialized) return
        if (activeDeck.mediaItemCount == 0) {
            val saved = MusicRepository.state.value
            val (queue, index) = MusicRules.restore(saved.queue, saved.queueIndex, saved.tracks)
            val byId = saved.tracks.associateBy { it.id }
            val media = queue.mapNotNull { id -> byId[id]?.asMediaItem() }
            if (media.isNotEmpty()) {
                activeDeck.setMediaItems(media, index, if (saved.settings.rememberPosition) saved.position.coerceAtLeast(0) else 0)
                activeDeck.prepare()
            }
        }
        when (action) {
            HertixMusicWidgetProvider.ACTION_TOGGLE -> {
                if (activeDeck.playWhenReady && activeDeck.playbackState != Player.STATE_ENDED) {
                    activeDeck.pause()
                } else if (activeDeck.mediaItemCount > 0) {
                    if (activeDeck.playbackState == Player.STATE_ENDED) activeDeck.seekToDefaultPosition()
                    activeDeck.prepare()
                    activeDeck.play()
                }
            }
            HertixMusicWidgetProvider.ACTION_NEXT -> {
                cancelCrossfade(false)
                if (activeDeck.hasNextMediaItem()) activeDeck.seekToNextMediaItem()
            }
            HertixMusicWidgetProvider.ACTION_PREV -> {
                cancelCrossfade(false)
                activeDeck.seekToPrevious()
            }
        }
        MusicPlayback.publish(activeDeck, eq, bass)
        HertixMusicWidgetProvider.requestUpdate(this, MusicPlayback.state.value)
    }
    private fun applySettings() {
        val settings = MusicRepository.state.value.settings
        activeDeck.setPlaybackSpeed(settings.speed)
        standbyDeck?.setPlaybackSpeed(settings.speed)
        if (CrossfadeRules.clampSeconds(settings.crossfadeSeconds) == 0) cancelCrossfade(releaseStandby = true)
        runCatching {
            eq?.let { effect ->
                check(effect.setEnabled(settings.equalizer) == android.media.audiofx.AudioEffect.SUCCESS) { "Equalizer could not be enabled on this output" }
                val preset = (0 until effect.numberOfPresets.toInt()).firstOrNull { effect.getPresetName(it.toShort()).equals(settings.preset, true) }
                if (settings.preset == "Flat") (0 until effect.numberOfBands.toInt()).forEach { effect.setBandLevel(it.toShort(), 0) }
                else if (preset != null) effect.usePreset(preset.toShort())
                else if (settings.preset == "Custom") settings.bands.take(effect.numberOfBands.toInt()).forEachIndexed { i, level -> effect.setBandLevel(i.toShort(), level.coerceIn(effect.bandLevelRange[0].toInt(), effect.bandLevelRange[1].toInt()).toShort()) }
            }
            bass?.let { check(it.setEnabled(settings.bass > 0) == android.media.audiofx.AudioEffect.SUCCESS) { "Bass boost is unavailable on this output" }; if (it.strengthSupported) it.setStrength(settings.bass.coerceIn(0, 1000).toShort()) }
        }.onFailure { releaseEffects(); MusicPlayback.error.value = "Audio effect unavailable: ${it.message}" }
    }
    private fun evaluateCrossfade(nowMs: Long) {
        if (crossfade.phase == CrossfadePhase.FADING || crossfade.phase == CrossfadePhase.PAUSED) return
        val settings = MusicRepository.state.value.settings
        val requestedSeconds = CrossfadeRules.clampSeconds(settings.crossfadeSeconds)
        if (requestedSeconds == 0) {
            if (crossfade.phase != CrossfadePhase.IDLE || standbyDeck != null) cancelCrossfade(releaseStandby = true)
            if (activeDeck.volume != 1f) activeDeck.volume = 1f
            return
        }
        val duration = activeDeck.duration
        val pos = activeDeck.currentPosition
        if (duration <= 0L || pos < 0L) return
        val nextIndex = CrossfadeRules.nextMediaIndex(activeDeck.currentMediaItemIndex, activeDeck.mediaItemCount, activeDeck.repeatMode, activeDeck.nextMediaItemIndex)
        val hasNextWithoutRepeat = activeDeck.currentMediaItemIndex >= 0 &&
            activeDeck.currentTimeline.getNextWindowIndex(activeDeck.currentMediaItemIndex, Player.REPEAT_MODE_OFF, activeDeck.shuffleModeEnabled) != C.INDEX_UNSET
        if (!CrossfadeRules.shouldCrossfade(requestedSeconds, activeDeck.isPlaying, settings.autoNext, MusicPlayback.sleepMode, duration, nextIndex, hasNextWithoutRepeat)) {
            if (crossfade.phase != CrossfadePhase.IDLE) cancelCrossfade(releaseStandby = false)
            return
        }
        val nextId = activeDeck.getMediaItemAt(nextIndex).mediaId
        val nextDuration = MusicRepository.state.value.tracks.firstOrNull { it.id == nextId }?.durationMs
            ?: standbyDeck?.duration?.takeIf { it > 0L } ?: 0L
        val effectiveMs = CrossfadeRules.effectiveFadeMs(requestedSeconds, duration, nextDuration)
        if (effectiveMs <= 0L) return
        val speed = activeDeck.playbackParameters.speed.coerceAtLeast(0.25f)
        val remainingMs = ((duration - pos) / speed).toLong().coerceAtLeast(0L)
        if (crossfade.phase == CrossfadePhase.IDLE && remainingMs <= effectiveMs + CrossfadeRules.PREPARE_LEAD_MS) {
            prepareStandbyDeck(nextIndex)
            crossfade.beginPreparing(nextIndex, effectiveMs)
        } else if (crossfade.phase == CrossfadePhase.PREPARING) {
            if (crossfade.targetIndex != nextIndex) {
                cancelCrossfade(releaseStandby = false)
                return
            }
            if (remainingMs <= effectiveMs) {
                val deck = standbyDeck ?: return
                if (deck.playbackState == Player.STATE_READY || deck.playbackState == Player.STATE_BUFFERING) {
                    deck.volume = 0f
                    deck.play()
                    crossfade.startFading(nowMs, effectiveMs)
                    handler.removeCallbacks(fadeTick)
                    handler.post(fadeTick)
                }
            }
        }
    }

    private fun prepareStandbyDeck(nextIndex: Int) {
        val deck = standbyDeck ?: buildDeck(handleAudioFocus = false).also { standbyDeck = it }
        val items = (0 until activeDeck.mediaItemCount).map { activeDeck.getMediaItemAt(it) }
        deck.volume = 0f
        deck.playWhenReady = false
        deck.repeatMode = activeDeck.repeatMode
        deck.shuffleModeEnabled = activeDeck.shuffleModeEnabled
        deck.playbackParameters = activeDeck.playbackParameters
        deck.setMediaItems(items, nextIndex, 0L)
        if (activeDeck.shuffleModeEnabled && !activeDeck.currentTimeline.isEmpty) {
            deck.setShuffleOrder(FixedShuffleOrder(extractShuffleOrder(activeDeck.currentTimeline)))
        }
        deck.prepare()
    }

    private fun extractShuffleOrder(timeline: Timeline): IntArray {
        val count = timeline.windowCount
        val order = IntArray(count)
        var i = 0
        var idx = timeline.getFirstWindowIndex(true)
        while (idx != C.INDEX_UNSET && i < count) {
            order[i++] = idx
            idx = timeline.getNextWindowIndex(idx, Player.REPEAT_MODE_OFF, true)
        }
        return if (i == count) order else IntArray(count) { it }
    }

    private fun completeCrossfade() {
        val incoming = standbyDeck ?: run { cancelCrossfade(false); return }
        val outgoing = activeDeck
        incoming.volume = 1f
        incoming.setAudioAttributes(musicAudioAttributes(), true)
        incoming.setHandleAudioBecomingNoisy(true)
        outgoing.setAudioAttributes(musicAudioAttributes(), false)
        outgoing.setHandleAudioBecomingNoisy(false)
        activeDeck = incoming
        standbyDeck = outgoing
        session?.player = incoming
        crossfade.reset()
        outgoing.pause()
        outgoing.clearMediaItems()
        outgoing.volume = 1f
        attachEffects(incoming.audioSessionId)
        applySettings()
        heardMs = 0
        counted = ""
        MusicPlayback.publish(incoming, eq, bass)
        save()
    }

    private fun cancelCrossfade(releaseStandby: Boolean) {
        handler.removeCallbacks(fadeTick)
        crossfade.reset()
        if (::activeDeck.isInitialized && activeDeck.volume != 1f) activeDeck.volume = 1f
        standbyDeck?.let { deck ->
            deck.pause()
            deck.clearMediaItems()
            deck.volume = 1f
            if (releaseStandby) {
                deck.release()
                standbyDeck = null
            }
        }
    }

    private fun save() {
        if (!::activeDeck.isInitialized || !restored) return
        MusicRepository.update { it.copy(queue = (0 until activeDeck.mediaItemCount).map { i -> activeDeck.getMediaItemAt(i).mediaId }, queueIndex = activeDeck.currentMediaItemIndex.coerceAtLeast(0),
            position = if (it.settings.rememberPosition) activeDeck.currentPosition.coerceAtLeast(0) else 0, repeat = activeDeck.repeatMode, shuffle = activeDeck.shuffleModeEnabled) }
    }
    private fun releaseEffects() { eq?.release(); eq = null; bass?.release(); bass = null }
    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session
    override fun onTaskRemoved(rootIntent: Intent?) {
        if (!MusicRepository.state.value.settings.background) { cancelCrossfade(false); activeDeck.pause() }
        if (!activeDeck.playWhenReady || activeDeck.mediaItemCount == 0 || activeDeck.playbackState == Player.STATE_ENDED) stopSelf()
    }
    override fun onDestroy() {
        save(); cancelCrossfade(releaseStandby = true); scope.cancel(); handler.removeCallbacksAndMessages(null); releaseEffects(); MusicPlayback.engineSettings = null
        session?.release(); activeDeck.release(); super.onDestroy()
    }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
private class FixedShuffleOrder(private val order: IntArray) : ShuffleOrder {
    private val indexByItem = IntArray(order.size).apply {
        order.forEachIndexed { pos, item -> if (item in indices) this[item] = pos }
    }
    override fun getLength(): Int = order.size
    override fun getNextIndex(index: Int): Int {
        val pos = indexByItem.getOrNull(index) ?: return C.INDEX_UNSET
        return if (pos + 1 < order.size) order[pos + 1] else C.INDEX_UNSET
    }
    override fun getPreviousIndex(index: Int): Int {
        val pos = indexByItem.getOrNull(index) ?: return C.INDEX_UNSET
        return if (pos - 1 >= 0) order[pos - 1] else C.INDEX_UNSET
    }
    override fun getLastIndex(): Int = if (order.isEmpty()) C.INDEX_UNSET else order.last()
    override fun getFirstIndex(): Int = if (order.isEmpty()) C.INDEX_UNSET else order.first()
    override fun cloneAndInsert(insertionIndex: Int, insertionCount: Int): ShuffleOrder =
        ShuffleOrder.DefaultShuffleOrder(order.size + insertionCount)
    override fun cloneAndRemove(indexFrom: Int, indexToExclusive: Int): ShuffleOrder =
        ShuffleOrder.DefaultShuffleOrder((order.size - (indexToExclusive - indexFrom)).coerceAtLeast(0))
    override fun cloneAndClear(): ShuffleOrder = ShuffleOrder.DefaultShuffleOrder(0)
}
internal fun LocalTrack.asMediaItem(): MediaItem {
    val artUri = artwork.takeIf { it.isNotEmpty() && java.io.File(it).isFile }
        ?.let { android.net.Uri.fromFile(java.io.File(it)) }
        ?: android.net.Uri.parse("android.resource://dev.ravindran.ythub.mobile/${R.drawable.hertix_symbol}")
    return MediaItem.Builder().setMediaId(id).setUri(uri)
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(title)
                .setArtist(artist)
                .setAlbumTitle(album)
                .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
                .setIsPlayable(true)
                .setArtworkUri(artUri)
                .build()
        ).build()
}

object MusicPlayback {
    private var controller: MediaController? = null
    private lateinit var context: Context
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var connecting = false
    private var lastEnqueue: Pair<List<String>, Boolean>? = null
    private var lastEnqueueTime = 0L
    private val pending = mutableListOf<(MediaController) -> Unit>()
    private val _state = MutableStateFlow(PlaybackSnapshot())
    val state = _state.asStateFlow()
    val error = MutableStateFlow<String?>(null)
    val downloadToPlay = MutableStateFlow<String?>(null)
    val openPlayer = MutableStateFlow(false)
    @Volatile internal var deadline = 0L
    internal var sleepMode = "Off"
    internal var engineSettings: (() -> Unit)? = null
    fun init(ctx: Context) { context = ctx.applicationContext }
    fun isConnected(): Boolean = controller?.isConnected == true
    private fun command(action: (MediaController) -> Unit) {
        check(Looper.myLooper() == Looper.getMainLooper())
        if (!MusicRepository.ready.value) { scope.launch { MusicRepository.ready.first { it }; command(action) }; return }
        controller?.let { runCatching { action(it) }.onFailure { e -> error.value = e.message }; return }
        pending.add(action)
        if (connecting) return
        connecting = true
        val future = MediaController.Builder(context, SessionToken(context, ComponentName(context, MusicPlaybackService::class.java))).setListener(object : MediaController.Listener {
            override fun onDisconnected(disconnected: MediaController) { if (controller == disconnected) controller = null }
        }).buildAsync()
        future.addListener({
            connecting = false
            runCatching { future.get() }.onSuccess { connected ->
                controller = connected
                pending.toList().also { pending.clear() }.forEach { operation -> runCatching { operation(connected) }.onFailure { error.value = it.message } }
            }.onFailure { pending.clear(); error.value = "Player connection failed: ${it.message}" }
        }, ContextCompat.getMainExecutor(context))
    }
    fun restore() = command { }
    fun play(ids: List<String>, start: Int = 0) = command { p ->
        val tracks = MusicRepository.state.value.tracks.associateBy { it.id }
        val media = ids.mapNotNull { id -> tracks[id]?.takeIf { it.available }?.asMediaItem() }
        require(media.isNotEmpty()) { "No accessible audio files. Refresh the library or import audio." }
        val selected = ids.take(start.coerceAtLeast(0)).count { id -> tracks[id]?.available == true }.coerceAtMost(media.lastIndex)
        lastPlaybackError = ""; error.value = null; p.setMediaItems(media, selected, 0); p.prepare(); p.play()
    }
    fun toggle() = command { if (it.playWhenReady && it.playbackState != Player.STATE_ENDED) it.pause() else { if (it.playbackState == Player.STATE_ENDED) it.seekToDefaultPosition(); it.prepare(); it.play() } }
    fun pauseIfConnected() { controller?.pause() }
    fun stop() = command { it.stop(); it.clearMediaItems(); cancelTimer() }
    fun seek(position: Long) = command { it.seekTo(position.coerceAtLeast(0)) }
    fun next() = command { if (it.hasNextMediaItem()) it.seekToNextMediaItem() }
    fun previous() = command { it.seekToPrevious() }
    fun repeat() = command { it.repeatMode = (it.repeatMode + 1) % 3 }
    fun shuffle() = command { it.shuffleModeEnabled = !it.shuffleModeEnabled }
    fun enqueue(ids: List<String>, next: Boolean = false) {
        val key = ids.toList() to next
        val now = SystemClock.elapsedRealtime()
        if (key == lastEnqueue && now - lastEnqueueTime < 500) return
        lastEnqueue = key; lastEnqueueTime = now
        command { p ->
        val byId = MusicRepository.state.value.tracks.associateBy { it.id }
        val media = ids.mapNotNull { id -> byId[id]?.takeIf { it.available }?.asMediaItem() }
        p.addMediaItems(if (next) (p.currentMediaItemIndex + 1).coerceAtLeast(0) else p.mediaItemCount, media)
        }
    }
    fun remove(index: Int) = command { if (index > it.currentMediaItemIndex && index < it.mediaItemCount) it.removeMediaItem(index) }
    fun move(from: Int, to: Int) = command { if (from > it.currentMediaItemIndex && to > it.currentMediaItemIndex && to < it.mediaItemCount) it.moveMediaItem(from, to) }
    fun clearUpcoming() = command { it.removeMediaItems((it.currentMediaItemIndex + 1).coerceAtLeast(0), it.mediaItemCount) }
    fun shuffleUpcoming() = command { p ->
        val start = (p.currentMediaItemIndex + 1).coerceAtLeast(0)
        val items = (start until p.mediaItemCount).map { p.getMediaItemAt(it) }.shuffled()
        p.removeMediaItems(start, p.mediaItemCount); p.addMediaItems(items)
    }
    fun timer(mode: String, minutes: Int = 0) { require(minutes in 0..1440); sleepMode = mode; deadline = if (minutes > 0) SystemClock.elapsedRealtime() + minutes * 60000L else 0; restore() }
    fun cancelTimer() { sleepMode = "Off"; deadline = 0 }
    fun applySettings() { engineSettings?.invoke() }
    internal var lastPlaybackError = ""
    internal var lastPlayIntent = ""
    internal var diagnostics = ""
        private set
    private var timeline: Timeline? = null
    private var queueSnapshot: List<String> = emptyList()
    private var trackSource: List<LocalTrack>? = null
    private var trackIndex: Map<String, LocalTrack> = emptyMap()
    internal fun publish(p: Player, eq: Equalizer?, bass: BassBoost?) {
        diagnostics = "state=${p.playbackState}, ready=${p.playWhenReady}, suppression=${p.playbackSuppressionReason}, error=${p.playerError?.message}, count=${p.mediaItemCount}"
        val tracks = MusicRepository.state.value.tracks
        if (trackSource !== tracks) { trackSource = tracks; trackIndex = tracks.associateBy { it.id } }
        if (timeline !== p.currentTimeline) { timeline = p.currentTimeline; queueSnapshot = (0 until p.mediaItemCount).map { p.getMediaItemAt(it).mediaId } }
        _state.value = PlaybackSnapshot(trackIndex[p.currentMediaItem?.mediaId] ?: p.currentMediaItem?.let { item ->
            LocalTrack(item.mediaId, item.localConfiguration?.uri.toString(), item.mediaMetadata.title?.toString() ?: "Current track", item.mediaMetadata.artist?.toString() ?: "Unknown artist")
        }, p.isPlaying, p.currentPosition.coerceAtLeast(0), p.duration.coerceAtLeast(0),
            queueSnapshot, p.currentMediaItemIndex.coerceAtLeast(0), p.shuffleModeEnabled, p.repeatMode,
            error.value, deadline, sleepMode, runCatching { eq?.let { effect -> (0 until effect.numberOfBands.toInt()).map { effect.getCenterFreq(it.toShort()) / 1000 } } }.getOrNull().orEmpty(),
            runCatching { eq?.bandLevelRange?.let { it[0].toInt() to it[1].toInt() } }.getOrNull() ?: (-1500 to 1500), eq != null, bass?.strengthSupported == true, runCatching { eq?.let { e -> (0 until e.numberOfPresets.toInt()).map { e.getPresetName(it.toShort()) } } }.getOrNull().orEmpty(),
            runCatching { eq?.let { e -> (0 until e.numberOfBands.toInt()).map { e.getBandLevel(it.toShort()).toInt() } } }.getOrNull().orEmpty())
        if (::context.isInitialized) {
            HertixMusicWidgetProvider.requestUpdateIfChanged(context, _state.value)
        }
    }
}
