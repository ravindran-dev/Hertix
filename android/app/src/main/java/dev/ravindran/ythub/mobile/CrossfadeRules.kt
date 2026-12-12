package dev.ravindran.ythub.mobile

import kotlin.math.cos
import kotlin.math.sin

internal enum class CrossfadePhase { IDLE, PREPARING, FADING, PAUSED }

/** Pure crossfade math and lifecycle rules shared by MusicPlaybackService and unit tests. */
internal object CrossfadeRules {
    const val MIN_SECONDS = 1
    const val MAX_SECONDS = 12
    const val MIN_TRACK_DURATION_MS = 2_000L
    const val PREPARE_LEAD_MS = 1_500L
    /** The fade must finish before the outgoing file ends, or that deck auto-advances underneath it. */
    const val END_MARGIN_MS = 150L
    const val MIN_FADE_MS = 250L

    fun clampSeconds(seconds: Int): Int = when {
        seconds <= 0 -> 0
        else -> seconds.coerceIn(MIN_SECONDS, MAX_SECONDS)
    }

    fun effectiveFadeMs(requestedSeconds: Int, currentDurationMs: Long, nextDurationMs: Long = 0L): Long {
        val clamped = clampSeconds(requestedSeconds)
        if (clamped == 0 || currentDurationMs < MIN_TRACK_DURATION_MS) return 0L
        val requestedMs = clamped * 1_000L
        val currentCap = currentDurationMs / 2L
        val nextCap = if (nextDurationMs > 0L) nextDurationMs / 2L else Long.MAX_VALUE
        return minOf(requestedMs, currentCap, nextCap).coerceAtLeast(0L)
    }

    /** Length of a fade starting now, or 0 when too little of the outgoing track is left. */
    fun fadeAtStart(effectiveMs: Long, remainingMs: Long): Long =
        minOf(effectiveMs, remainingMs - END_MARGIN_MS).takeIf { it >= MIN_FADE_MS } ?: 0L

    fun equalPowerGains(progress: Float): Pair<Float, Float> {
        val p = progress.coerceIn(0f, 1f)
        val angle = p * (Math.PI / 2.0)
        val outgoing = cos(angle).toFloat().coerceIn(0f, 1f)
        val incoming = sin(angle).toFloat().coerceIn(0f, 1f)
        return outgoing to incoming
    }

    fun nextMediaIndex(
        currentIndex: Int,
        itemCount: Int,
        repeatMode: Int,
        timelineNextIndex: Int
    ): Int {
        if (itemCount <= 0 || currentIndex !in 0 until itemCount) return -1
        return if (repeatMode == 1) currentIndex else timelineNextIndex
    }

    fun shouldCrossfade(
        requestedSeconds: Int,
        isPlaying: Boolean,
        autoNext: Boolean,
        sleepMode: String,
        currentDurationMs: Long,
        nextIndex: Int,
        hasNextWithoutRepeat: Boolean
    ): Boolean {
        if (clampSeconds(requestedSeconds) == 0) return false
        if (!isPlaying || !autoNext) return false
        if (sleepMode == "End of track") return false
        if (sleepMode == "End of playlist" && !hasNextWithoutRepeat) return false
        if (nextIndex < 0) return false
        return currentDurationMs >= MIN_TRACK_DURATION_MS
    }
}

internal class CrossfadeController {
    var phase: CrossfadePhase = CrossfadePhase.IDLE
        private set
    var targetIndex: Int = -1
        private set
    var durationMs: Long = 0L
        private set
    private var accumulatedMs: Long = 0L
    private var lastTickMs: Long = 0L

    fun beginPreparing(nextIndex: Int, fadeDurationMs: Long) {
        phase = CrossfadePhase.PREPARING
        targetIndex = nextIndex
        durationMs = fadeDurationMs.coerceAtLeast(1L)
        accumulatedMs = 0L
        lastTickMs = 0L
    }

    fun startFading(nowMs: Long, fadeDurationMs: Long = durationMs) {
        phase = CrossfadePhase.FADING
        durationMs = fadeDurationMs.coerceAtLeast(1L)
        accumulatedMs = 0L
        lastTickMs = nowMs
    }

    fun pause(nowMs: Long) {
        if (phase != CrossfadePhase.FADING) return
        accumulatedMs = (accumulatedMs + (nowMs - lastTickMs).coerceAtLeast(0L)).coerceAtMost(durationMs)
        phase = CrossfadePhase.PAUSED
    }

    fun resume(nowMs: Long) {
        if (phase != CrossfadePhase.PAUSED) return
        lastTickMs = nowMs
        phase = CrossfadePhase.FADING
    }

    fun progress(nowMs: Long): Float {
        if (durationMs <= 0L) return 1f
        val elapsed = when (phase) {
            CrossfadePhase.FADING -> (accumulatedMs + (nowMs - lastTickMs).coerceAtLeast(0L)).coerceAtMost(durationMs)
            CrossfadePhase.PAUSED -> accumulatedMs.coerceAtMost(durationMs)
            CrossfadePhase.PREPARING, CrossfadePhase.IDLE -> 0L
        }
        return (elapsed.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
    }

    fun reset() {
        phase = CrossfadePhase.IDLE
        targetIndex = -1
        durationMs = 0L
        accumulatedMs = 0L
        lastTickMs = 0L
    }
}
