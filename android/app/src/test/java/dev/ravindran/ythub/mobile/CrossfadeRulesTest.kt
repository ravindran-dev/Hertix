package dev.ravindran.ythub.mobile

import com.google.gson.Gson
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs

class CrossfadeRulesTest {
    @Test fun crossfadeDefaultsToOffAndClampsDuration() {
        assertEquals(0, PlayerPreferences().crossfadeSeconds)
        assertEquals(0, CrossfadeRules.clampSeconds(0))
        assertEquals(0, CrossfadeRules.clampSeconds(-3))
        assertEquals(1, CrossfadeRules.clampSeconds(1))
        assertEquals(12, CrossfadeRules.clampSeconds(12))
        assertEquals(12, CrossfadeRules.clampSeconds(20))
    }

    @Test fun equalPowerGainsTransitionSmoothlyFromOutgoingToIncoming() {
        val (outStart, inStart) = CrossfadeRules.equalPowerGains(0f)
        assertEquals(1f, outStart, 0.001f)
        assertEquals(0f, inStart, 0.001f)

        val (outMid, inMid) = CrossfadeRules.equalPowerGains(0.5f)
        assertTrue(abs(outMid - 0.7071f) < 0.01f)
        assertTrue(abs(inMid - 0.7071f) < 0.01f)
        assertEquals(1f, outMid * outMid + inMid * inMid, 0.001f)

        val (outEnd, inEnd) = CrossfadeRules.equalPowerGains(1f)
        assertEquals(0f, outEnd, 0.001f)
        assertEquals(1f, inEnd, 0.001f)
    }

    @Test fun shortTracksCapOrDisableCrossfade() {
        assertEquals(0L, CrossfadeRules.effectiveFadeMs(6, 1_500L, 10_000L))
        assertEquals(2_000L, CrossfadeRules.effectiveFadeMs(10, 4_000L, 20_000L))
        assertEquals(1_500L, CrossfadeRules.effectiveFadeMs(10, 20_000L, 3_000L))
        assertEquals(5_000L, CrossfadeRules.effectiveFadeMs(5, 180_000L, 180_000L))
        assertEquals(0L, CrossfadeRules.effectiveFadeMs(0, 180_000L, 180_000L))
    }

    @Test fun pauseResumeAndCancelPreserveCrossfadeProgress() {
        val controller = CrossfadeController()
        assertEquals(CrossfadePhase.IDLE, controller.phase)

        controller.beginPreparing(nextIndex = 2, fadeDurationMs = 4_000L)
        assertEquals(CrossfadePhase.PREPARING, controller.phase)
        assertEquals(2, controller.targetIndex)

        controller.startFading(nowMs = 1_000L)
        assertEquals(CrossfadePhase.FADING, controller.phase)
        assertEquals(0.25f, controller.progress(2_000L), 0.001f)

        controller.pause(nowMs = 2_000L)
        assertEquals(CrossfadePhase.PAUSED, controller.phase)
        assertEquals(0.25f, controller.progress(9_999L), 0.001f)

        controller.resume(nowMs = 10_000L)
        assertEquals(CrossfadePhase.FADING, controller.phase)
        assertEquals(0.50f, controller.progress(11_000L), 0.001f)
        assertEquals(1.00f, controller.progress(15_000L), 0.001f)

        controller.reset()
        assertEquals(CrossfadePhase.IDLE, controller.phase)
        assertEquals(-1, controller.targetIndex)
    }

    @Test fun repeatOneAndSleepTimerRulesWorkCorrectly() {
        assertEquals(1, CrossfadeRules.nextMediaIndex(1, 3, repeatMode = 1, timelineNextIndex = 2))
        assertEquals(2, CrossfadeRules.nextMediaIndex(1, 3, repeatMode = 0, timelineNextIndex = 2))
        assertEquals(-1, CrossfadeRules.nextMediaIndex(0, 0, repeatMode = 0, timelineNextIndex = -1))

        assertTrue(CrossfadeRules.shouldCrossfade(5, true, true, "Off", 30_000L, 1, true))
        assertFalse(CrossfadeRules.shouldCrossfade(0, true, true, "Off", 30_000L, 1, true))
        assertFalse(CrossfadeRules.shouldCrossfade(5, false, true, "Off", 30_000L, 1, true))
        assertFalse(CrossfadeRules.shouldCrossfade(5, true, false, "Off", 30_000L, 1, true))
        assertFalse(CrossfadeRules.shouldCrossfade(5, true, true, "End of track", 30_000L, 1, true))
        assertFalse(CrossfadeRules.shouldCrossfade(5, true, true, "End of playlist", 30_000L, 0, false))
        assertTrue(CrossfadeRules.shouldCrossfade(5, true, true, "End of playlist", 30_000L, 2, true))
    }

    @Test fun persistenceRoundTripsCrossfadeSettingAndClampsOutOfRangeValues() {
        val valid = MusicState(settings = PlayerPreferences(crossfadeSeconds = 6))
        assertEquals(6, MusicPersistence.decode(Gson().toJson(valid)).settings.crossfadeSeconds)

        val tooHigh = MusicState(settings = PlayerPreferences(crossfadeSeconds = 99))
        assertEquals(12, MusicPersistence.decode(Gson().toJson(tooHigh)).settings.crossfadeSeconds)

        val negative = MusicState(settings = PlayerPreferences(crossfadeSeconds = -5))
        assertEquals(0, MusicPersistence.decode(Gson().toJson(negative)).settings.crossfadeSeconds)
    }
}
