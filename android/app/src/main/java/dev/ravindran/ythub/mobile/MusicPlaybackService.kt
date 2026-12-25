package dev.ravindran.ythub.mobile

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.audiofx.BassBoost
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
class MusicPlaybackService : MediaLibraryService() {
    private lateinit var activeDeck: ExoPlayer
    private var standbyDeck: ExoPlayer? = null
    private var session: MediaLibrarySession? = null
    private var queueReplaced = false
    private var replayVolume = 1f
    private var fadeInVolume = 1f
    private var failedInARow = 0
    private var unsavedId = ""
    private var unsavedMs = 0L
    private var lastTickAt = 0L
    private val handler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val crossfade = CrossfadeController()
    private var restored = false
    private var pendingWidgetAction: String? = null
    private var lastSaved = 0L
    private var counted = ""
    private var heardMs = 0L
    private var eq: ToneControl? = null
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
            activeDeck.volume = outGain * replayVolume
            standbyDeck?.volume = inGain * fadeInVolume
            if (progress >= 1f) {
                completeCrossfade()
            } else {
                handler.postDelayed(this, 30L)
            }
        }
    }
    private val startFade = Runnable { evaluateCrossfade(SystemClock.elapsedRealtime()) }
    private val tick = object : Runnable {
        override fun run() {
            val now = SystemClock.elapsedRealtime()
            if (MusicRules.sleepExpired(MusicPlayback.deadline, now)) MusicPlayback.cancelTimer().also { cancelCrossfade(false); activeDeck.pause() }
            if (activeDeck.isPlaying) {
                heardMs += 500
                val id = activeDeck.currentMediaItem?.mediaId.orEmpty()
                val half = activeDeck.duration.takeIf { it > 0 }?.div(2) ?: 5000L
                if (id != counted && heardMs >= minOf(5000L, half)) { MusicRepository.played(id); counted = id }
            }
            // Real elapsed time, written in ten-second steps.
            val playingId = if (activeDeck.isPlaying) activeDeck.currentMediaItem?.mediaId.orEmpty() else ""
            if (playingId != unsavedId || unsavedMs >= 10_000) flushListening()
            if (playingId.isNotEmpty() && lastTickAt > 0) unsavedMs += (now - lastTickAt).coerceIn(0, 1_000)
            unsavedId = playingId; lastTickAt = now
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
            if (!playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM && MusicPlayback.sleepMode == "End of track") {
                MusicPlayback.cancelTimer(); updatePauseAtEnd()
            }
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
            // If the outgoing file ended slightly early, hand over instead of restarting the incoming one.
            if (crossfade.phase == CrossfadePhase.FADING && (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO || reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT)) {
                completeCrossfade(); return
            }
            cancelCrossfade(false)
            heardMs = 0; counted = ""
            applyReplayGain()
            save()
        }
        override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
            if (deck !== activeDeck) return
            // Moving forward to the next track before half of this one was heard is a skip.
            if (reason == Player.DISCONTINUITY_REASON_SEEK && oldPosition.mediaItemIndex != newPosition.mediaItemIndex &&
                newPosition.mediaItemIndex == activeDeck.currentTimeline.getNextWindowIndex(oldPosition.mediaItemIndex, Player.REPEAT_MODE_ALL, activeDeck.shuffleModeEnabled)) {
                val id = oldPosition.mediaItem?.mediaId.orEmpty()
                val length = MusicRepository.state.value.tracks.firstOrNull { it.id == id }?.durationMs ?: 0
                if (length > 0 && oldPosition.positionMs < minOf(length / 2, 30_000L)) MusicRepository.skipped(id)
            }
            if (reason == Player.DISCONTINUITY_REASON_SEEK || reason == Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT || reason == Player.DISCONTINUITY_REASON_REMOVE || reason == Player.DISCONTINUITY_REASON_SKIP) {
                cancelCrossfade(false)
            }
            if (reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION && MusicPlayback.sleepMode == "End of playlist" && oldPosition.mediaItemIndex >= 0 && activeDeck.currentTimeline.getNextWindowIndex(oldPosition.mediaItemIndex, Player.REPEAT_MODE_OFF, activeDeck.shuffleModeEnabled) == C.INDEX_UNSET) {
                activeDeck.pause(); MusicPlayback.cancelTimer()
            }
        }
        override fun onTimelineChanged(timeline: Timeline, reason: Int) {
            if (deck !== activeDeck) return
            if (reason != Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) return
            cancelCrossfade(false)
            if (queueReplaced && !timeline.isEmpty) { queueReplaced = false; if (activeDeck.shuffleModeEnabled) startShuffleHere() }
        }
        override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
            if (deck !== activeDeck) return
            cancelCrossfade(false)
            if (shuffleModeEnabled) startShuffleHere()
        }
        override fun onRepeatModeChanged(repeatMode: Int) { if (deck === activeDeck) cancelCrossfade(false) }
        override fun onTracksChanged(tracks: Tracks) { if (deck === activeDeck) applyReplayGain() }
        override fun onPlaybackStateChanged(state: Int) {
            if (deck !== activeDeck) return
            if (state == Player.STATE_READY) failedInARow = 0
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
            val title = activeDeck.currentMediaItem?.mediaMetadata?.title ?: "this file"
            // One broken file must not end the listening session; give up after a few in a row.
            if (MusicRepository.state.value.settings.autoNext && activeDeck.hasNextMediaItem() && ++failedInARow <= 5) {
                MusicPlayback.error.value = "Skipped “$title”: it cannot be played."
                activeDeck.seekToNextMediaItem(); activeDeck.prepare()
            } else MusicPlayback.error.value = "Cannot play “$title”: ${error.localizedMessage}. Rescan the library to check access."
            save()
        }
    }

    private fun attachEffects(audioSessionId: Int) {
        releaseEffects()
        if (audioSessionId != C.AUDIO_SESSION_ID_UNSET) {
            eq = ToneControl.create(audioSessionId)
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
        session = MediaLibrarySession.Builder(this, activeDeck, LibraryCallback(this))
            .setSessionActivity(
                PendingIntent.getActivity(
                    this,
                    700,
                    Intent(this, MainActivity::class.java).putExtra("open_player", true),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
            )
            .build()
        // Register now so notifications and foreground state work even without a connected controller.
        session?.let(::addSession)
        MusicPlayback.engine = this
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
            enterForeground()
            if (restored) handleWidgetAction(action!!) else pendingWidgetAction = action
        }
        return super.onStartCommand(intent, flags, startId)
    }

    private fun enterForeground() {
        getSystemService(android.app.NotificationManager::class.java).createNotificationChannel(
            android.app.NotificationChannel("playback", getString(R.string.playback_channel_name), android.app.NotificationManager.IMPORTANCE_LOW))
        val notification = androidx.core.app.NotificationCompat.Builder(this, "playback")
            .setSmallIcon(R.drawable.hertix_notification).setContentTitle("Hertix").setOnlyAlertOnce(true).build()
        runCatching {
            androidx.core.app.ServiceCompat.startForeground(this, 8, notification,
                if (android.os.Build.VERSION.SDK_INT >= 29) android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0)
        }.onFailure { android.util.Log.w("YTHubPlayback", "Could not enter foreground", it) }
    }

    /** Hands the placeholder back to Media3, or removes it when there is nothing to show. */
    private fun settleForeground() {
        val current = session ?: return
        if (activeDeck.mediaItemCount == 0) { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf(); return }
        if (!activeDeck.playWhenReady) stopForeground(STOP_FOREGROUND_DETACH)
        onUpdateNotification(current, activeDeck.playWhenReady)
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
        settleForeground()
    }
    private fun applySettings() {
        val settings = MusicRepository.state.value.settings
        activeDeck.setPlaybackSpeed(settings.speed)
        standbyDeck?.setPlaybackSpeed(settings.speed)
        activeDeck.skipSilenceEnabled = settings.skipSilence
        standbyDeck?.skipSilenceEnabled = settings.skipSilence
        updatePauseAtEnd()
        applyReplayGain()
        if (CrossfadeRules.clampSeconds(settings.crossfadeSeconds) == 0) cancelCrossfade(releaseStandby = true)
        runCatching {
            eq?.apply(settings)
            bass?.let { check(it.setEnabled(settings.bass > 0) == android.media.audiofx.AudioEffect.SUCCESS) { "Bass boost is unavailable on this output" }; if (it.strengthSupported) it.setStrength(settings.bass.coerceIn(0, 1000).toShort()) }
        }.onFailure { releaseEffects(); MusicPlayback.error.value = "Audio effect unavailable: ${it.message}" }
    }
    private fun evaluateCrossfade(nowMs: Long) {
        if (crossfade.phase == CrossfadePhase.FADING || crossfade.phase == CrossfadePhase.PAUSED) return
        val settings = MusicRepository.state.value.settings
        val requestedSeconds = CrossfadeRules.clampSeconds(settings.crossfadeSeconds)
        if (requestedSeconds == 0) {
            if (crossfade.phase != CrossfadePhase.IDLE || standbyDeck != null) cancelCrossfade(releaseStandby = true)
            if (activeDeck.volume != replayVolume) activeDeck.volume = replayVolume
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
            // The 500 ms tick is too coarse to start on time, so schedule the exact moment.
            handler.removeCallbacks(startFade)
            if (remainingMs > effectiveMs && remainingMs - effectiveMs < 500) handler.postDelayed(startFade, remainingMs - effectiveMs)
            if (remainingMs <= effectiveMs) {
                val deck = standbyDeck ?: return
                val fadeMs = CrossfadeRules.fadeAtStart(effectiveMs, remainingMs)
                if (fadeMs > 0 && (deck.playbackState == Player.STATE_READY || deck.playbackState == Player.STATE_BUFFERING)) {
                    fadeInVolume = replayGainOf(deck)
                    deck.volume = 0f
                    deck.play()
                    crossfade.startFading(nowMs, fadeMs)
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
        deck.skipSilenceEnabled = activeDeck.skipSilenceEnabled
        deck.setMediaItems(items, nextIndex, 0L)
        if (activeDeck.shuffleModeEnabled && !activeDeck.currentTimeline.isEmpty) {
            deck.setShuffleOrder(shuffleOrder(playOrder(activeDeck.currentTimeline, true)))
        }
        deck.prepare()
    }

    private fun completeCrossfade() {
        val incoming = standbyDeck ?: run { cancelCrossfade(false); return }
        val outgoing = activeDeck
        replayVolume = fadeInVolume
        incoming.volume = replayVolume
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
        handler.removeCallbacks(startFade)
        crossfade.reset()
        if (::activeDeck.isInitialized && activeDeck.volume != replayVolume) activeDeck.volume = replayVolume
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

    private fun shuffleOrder(order: IntArray) = ShuffleOrder.DefaultShuffleOrder(order, System.nanoTime())
    private fun startShuffleHere() {
        if (activeDeck.mediaItemCount > 0) activeDeck.setShuffleOrder(shuffleOrder(QueueOrder.startingAt(activeDeck.currentMediaItemIndex, activeDeck.mediaItemCount)))
    }

    internal fun queueWillBeReplaced() { queueReplaced = true }

    /** Queue edits take play-order positions: the sequence the queue screen shows, shuffled or not. */
    private fun order() = playOrder(activeDeck.currentTimeline, activeDeck.shuffleModeEnabled)
    private fun position(order: IntArray) = order.indexOf(activeDeck.currentMediaItemIndex)

    internal fun addToQueue(items: List<MediaItem>, next: Boolean) {
        if (items.isEmpty()) return
        val count = activeDeck.mediaItemCount
        val insertAt = if (next && count > 0) activeDeck.currentMediaItemIndex + 1 else count
        val order = order()
        val at = if (next) position(order) + 1 else order.size
        activeDeck.addMediaItems(insertAt, items)
        if (activeDeck.shuffleModeEnabled) activeDeck.setShuffleOrder(shuffleOrder(QueueOrder.insert(order, insertAt, items.size, at)))
    }
    internal fun livePosition(): Long = activeDeck.currentPosition.coerceAtLeast(0)
    internal fun removeFromQueue(position: Int) {
        val order = order()
        if (position > position(order) && position in order.indices) activeDeck.removeMediaItem(order[position])
    }
    internal fun moveInQueue(from: Int, to: Int) {
        val order = order()
        val current = position(order)
        if (from <= current || to <= current || from !in order.indices || to !in order.indices) return
        if (activeDeck.shuffleModeEnabled) activeDeck.setShuffleOrder(shuffleOrder(QueueOrder.move(order, from, to)))
        else activeDeck.moveMediaItem(from, to)
    }
    internal fun clearUpcomingQueue() {
        val order = order()
        order.drop(position(order) + 1).sortedDescending().forEach { activeDeck.removeMediaItem(it) }
    }
    internal fun shuffleUpcomingQueue() {
        val order = order()
        if (activeDeck.shuffleModeEnabled) { activeDeck.setShuffleOrder(shuffleOrder(QueueOrder.shuffleAfter(order, position(order)))); return }
        val start = activeDeck.currentMediaItemIndex + 1
        val items = (start until activeDeck.mediaItemCount).map { activeDeck.getMediaItemAt(it) }.shuffled()
        activeDeck.replaceMediaItems(start, activeDeck.mediaItemCount, items)
    }
    internal fun playQueuePosition(position: Int) {
        val index = order().getOrNull(position) ?: return
        activeDeck.seekTo(index, 0); activeDeck.prepare(); activeDeck.play()
    }
    /** Removed or deleted tracks must not stay queued. */
    internal fun dropFromQueue(ids: Set<String>) {
        for (index in activeDeck.mediaItemCount - 1 downTo 0) if (activeDeck.getMediaItemAt(index).mediaId in ids) activeDeck.removeMediaItem(index)
    }

    internal fun updatePauseAtEnd() {
        if (!::activeDeck.isInitialized) return
        activeDeck.pauseAtEndOfMediaItems = MusicPlayback.sleepMode == "End of track" || !MusicRepository.state.value.settings.autoNext
    }
    internal fun sleepTimerChanged() { if (::activeDeck.isInitialized) { cancelCrossfade(false); updatePauseAtEnd() } }

    private fun replayGainOf(deck: ExoPlayer): Float {
        if (!MusicRepository.state.value.settings.replayGain) return 1f
        val tags = mutableMapOf<String, String>()
        for (group in deck.currentTracks.groups) {
            val metadata = group.getTrackFormat(0).metadata ?: continue
            for (i in 0 until metadata.length()) when (val entry = metadata.get(i)) {
                is androidx.media3.extractor.metadata.id3.TextInformationFrame ->
                    entry.description?.let { name -> entry.values.firstOrNull()?.let { tags[name.uppercase()] = it } }
                is androidx.media3.extractor.metadata.id3.InternalFrame -> tags[entry.description.uppercase()] = entry.text
                is androidx.media3.extractor.metadata.vorbis.VorbisComment -> tags[entry.key.uppercase()] = entry.value
            }
        }
        return ReplayGain.volume(tags)
    }
    private fun applyReplayGain() {
        replayVolume = replayGainOf(activeDeck)
        if (crossfade.phase != CrossfadePhase.FADING && crossfade.phase != CrossfadePhase.PAUSED) activeDeck.volume = replayVolume
    }

    private fun save() {
        if (!::activeDeck.isInitialized || !restored) return
        MusicRepository.update { it.copy(queue = (0 until activeDeck.mediaItemCount).map { i -> activeDeck.getMediaItemAt(i).mediaId }, queueIndex = activeDeck.currentMediaItemIndex.coerceAtLeast(0),
            position = if (it.settings.rememberPosition) activeDeck.currentPosition.coerceAtLeast(0) else 0, repeat = activeDeck.repeatMode, shuffle = activeDeck.shuffleModeEnabled) }
    }
    private fun flushListening() {
        if (unsavedMs > 0 && unsavedId.isNotEmpty()) MusicRepository.listened(unsavedId, unsavedMs)
        unsavedMs = 0
    }
    private fun releaseEffects() { eq?.release(); eq = null; bass?.release(); bass = null }
    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? = session
    override fun onTaskRemoved(rootIntent: Intent?) {
        if (!MusicRepository.state.value.settings.background) { cancelCrossfade(false); activeDeck.pause() }
        if (!activeDeck.playWhenReady || activeDeck.mediaItemCount == 0 || activeDeck.playbackState == Player.STATE_ENDED) stopSelf()
    }
    override fun onDestroy() {
        flushListening(); save(); cancelCrossfade(releaseStandby = true); scope.cancel(); handler.removeCallbacksAndMessages(null); releaseEffects(); MusicPlayback.engineSettings = null; MusicPlayback.engine = null
        // The UI and widget must not keep showing "playing" after the engine is gone.
        MusicPlayback.stopped(this)
        session?.release(); activeDeck.release(); super.onDestroy()
    }
}

/** Media-item indices in the order they will play. */
internal fun playOrder(timeline: Timeline, shuffle: Boolean): IntArray {
    val order = ArrayList<Int>(timeline.windowCount)
    var index = timeline.getFirstWindowIndex(shuffle)
    while (index != C.INDEX_UNSET && order.size < timeline.windowCount) {
        order.add(index)
        index = timeline.getNextWindowIndex(index, Player.REPEAT_MODE_OFF, shuffle)
    }
    return order.toIntArray()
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
    val shortcut = MutableStateFlow<String?>(null)
    val voiceQuery = MutableStateFlow<String?>(null)
    val importPlaylist = MutableStateFlow<String?>(null)
    @Volatile internal var deadline = 0L
    internal var sleepMode = "Off"
    internal var engineSettings: (() -> Unit)? = null
    /** Same-process handle for edits a MediaController cannot express, such as shuffle order. */
    internal var engine: MusicPlaybackService? = null
    internal fun stopped(ctx: Context) {
        _state.value = _state.value.copy(playing = false)
        HertixMusicWidgetProvider.requestUpdate(ctx, _state.value)
    }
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
    /** The player's own clock, exact at any moment; [state] is only refreshed twice a second. Main thread only. */
    fun livePosition(): Long = engine?.livePosition() ?: _state.value.position
    fun restore() = command { }
    fun play(ids: List<String>, start: Int = 0) = command { p ->
        val tracks = MusicRepository.state.value.tracks.associateBy { it.id }
        val media = ids.mapNotNull { id -> tracks[id]?.takeIf { it.available }?.asMediaItem() }
        require(media.isNotEmpty()) { "No accessible audio files. Refresh the library or import audio." }
        val selected = ids.take(start.coerceAtLeast(0)).count { id -> tracks[id]?.available == true }.coerceAtMost(media.lastIndex)
        lastPlaybackError = ""; error.value = null; engine?.queueWillBeReplaced(); p.setMediaItems(media, selected, 0); p.prepare(); p.play()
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
        command { _ ->
            val byId = MusicRepository.state.value.tracks.associateBy { it.id }
            engine?.addToQueue(ids.mapNotNull { id -> byId[id]?.takeIf { it.available }?.asMediaItem() }, next)
        }
    }
    fun remove(position: Int) = command { engine?.removeFromQueue(position) }
    fun move(from: Int, to: Int) = command { engine?.moveInQueue(from, to) }
    fun clearUpcoming() = command { engine?.clearUpcomingQueue() }
    fun shuffleUpcoming() = command { engine?.shuffleUpcomingQueue() }
    fun jumpTo(position: Int) = command { engine?.playQueuePosition(position) }
    fun drop(ids: Set<String>) { engine?.let { service -> scope.launch { service.dropFromQueue(ids) } } }
    fun timer(mode: String, minutes: Int = 0) { require(minutes in 0..1440); sleepMode = mode; deadline = if (minutes > 0) SystemClock.elapsedRealtime() + minutes * 60000L else 0; command { engine?.sleepTimerChanged() } }
    fun cancelTimer() { sleepMode = "Off"; deadline = 0; engine?.updatePauseAtEnd() }
    fun applySettings() { engineSettings?.invoke() }
    internal var lastPlaybackError = ""
    internal var lastPlayIntent = ""
    internal var diagnostics = ""
        private set
    private var timeline: Timeline? = null
    private var shuffled = false
    private var orderSnapshot = IntArray(0)
    private var queueSnapshot: List<String> = emptyList()
    private var trackSource: List<LocalTrack>? = null
    private var trackIndex: Map<String, LocalTrack> = emptyMap()
    internal fun publish(p: Player, eq: ToneControl?, bass: BassBoost?) {
        diagnostics = "state=${p.playbackState}, ready=${p.playWhenReady}, suppression=${p.playbackSuppressionReason}, error=${p.playerError?.message}, count=${p.mediaItemCount}"
        val tracks = MusicRepository.state.value.tracks
        if (trackSource !== tracks) { trackSource = tracks; trackIndex = tracks.associateBy { it.id } }
        if (timeline !== p.currentTimeline || shuffled != p.shuffleModeEnabled) {
            timeline = p.currentTimeline; shuffled = p.shuffleModeEnabled
            orderSnapshot = playOrder(p.currentTimeline, shuffled)
            queueSnapshot = orderSnapshot.map { p.getMediaItemAt(it).mediaId }
        }
        _state.value = PlaybackSnapshot(trackIndex[p.currentMediaItem?.mediaId] ?: p.currentMediaItem?.let { item ->
            LocalTrack(item.mediaId, item.localConfiguration?.uri.toString(), item.mediaMetadata.title?.toString() ?: "Current track", item.mediaMetadata.artist?.toString() ?: "Unknown artist")
        }, p.isPlaying, p.currentPosition.coerceAtLeast(0), p.duration.coerceAtLeast(0),
            queueSnapshot, orderSnapshot.indexOf(p.currentMediaItemIndex).coerceAtLeast(0), p.shuffleModeEnabled, p.repeatMode,
            error.value, deadline, sleepMode, eq?.bandsHz.orEmpty(), eq?.range ?: (-1500 to 1500), eq != null,
            bass?.strengthSupported == true, eq?.presetNames.orEmpty(), runCatching { eq?.levels() }.getOrNull().orEmpty())
        if (::context.isInitialized) {
            HertixMusicWidgetProvider.requestUpdateIfChanged(context, _state.value)
        }
    }
}
