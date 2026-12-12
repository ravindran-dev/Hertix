package dev.ravindran.ythub.mobile

import android.content.ComponentName
import androidx.media3.common.Player
import androidx.media3.session.MediaBrowser
import androidx.media3.session.SessionToken
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Writes to the library under test: run on an emulator, not on a phone with real music. */
@RunWith(AndroidJUnit4::class)
class PlayerFixesDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private lateinit var original: PlayerPreferences
    private lateinit var ids: List<String>

    private fun <T> main(block: () -> T): T {
        var result: T? = null
        instrumentation.runOnMainSync { result = block() }
        @Suppress("UNCHECKED_CAST") return result as T
    }
    private fun await(what: String, timeoutMs: Long = 20_000, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + timeoutMs
        while (!condition()) {
            assertTrue("Timed out waiting for $what · ${MusicPlayback.diagnostics}", System.currentTimeMillis() < end)
            Thread.sleep(50)
        }
    }
    private val now get() = MusicPlayback.state.value

    @Before fun setUp() {
        runBlocking { MusicRepository.ready.first { it } }
        original = MusicRepository.state.value.settings
        ids = runBlocking { MusicRepository.importAudio((1..5).map { MusicTestFixtures.audio(context, "fix-$it") }) }
        assertEquals(5, ids.size)
        main { MusicRepository.settings(original.copy(crossfadeSeconds = 0, autoNext = true, speed = 1f)) }
    }

    @After fun tearDown() {
        main { MusicPlayback.cancelTimer(); if (now.shuffle) MusicPlayback.shuffle(); MusicPlayback.stop() }
        instrumentation.waitForIdleSync()
        main { MusicRepository.settings(original); MusicRepository.remove(ids.toSet()) }
    }

    @Test fun shuffleQueueStartsAtCurrentAndPlayNextReallyPlaysNext() {
        main { MusicPlayback.play(ids.take(4), 2) }
        await("playback") { now.playing && now.track?.id == ids[2] }
        main { MusicPlayback.shuffle() }
        await("shuffled order starting here") { now.shuffle && now.index == 0 && now.queue.size == 4 }
        assertEquals(ids[2], now.queue.first())
        assertEquals(ids.take(4).toSet(), now.queue.toSet())
        val before = now.queue
        main { MusicPlayback.enqueue(listOf(ids[4]), next = true) }
        await("queued item") { now.queue.size == 5 }
        assertEquals(listOf(before[0], ids[4]) + before.drop(1), now.queue)
        val expected = now.queue
        main { MusicPlayback.move(3, 2) }
        await("move") { now.queue != expected }
        assertEquals(expected[3], now.queue[2])
        main { MusicPlayback.remove(2) }
        await("removal") { now.queue.size == 4 }
        assertFalse(expected[3] in now.queue)
        main { MusicPlayback.next() }
        await("next") { now.track?.id == ids[4] }
    }

    @Test fun crossfadeHandsOverWithoutRestartingTheNextTrack() {
        main { MusicRepository.settings(MusicRepository.state.value.settings.copy(crossfadeSeconds = 4)) }
        main { MusicPlayback.play(ids.take(2)) }
        await("playback") { now.playing && now.duration > 0 }
        main { MusicPlayback.seek(now.duration - 7_000) }
        await("handover", 30_000) { now.track?.id == ids[1] }
        // The incoming track has been audible for the whole fade, so it must not be near zero.
        val atHandover = now.position
        assertTrue("Incoming track restarted at $atHandover ms", atHandover >= 2_500)
        Thread.sleep(1_500)
        assertEquals(ids[1], now.track?.id)
        assertTrue(now.playing && now.position > atHandover)
    }

    @Test fun endOfTrackTimerStopsBeforeTheNextTrackStarts() {
        main { MusicPlayback.play(ids.take(2)) }
        await("playback") { now.playing && now.duration > 0 }
        main { MusicPlayback.timer("End of track"); MusicPlayback.seek(now.duration - 1_500) }
        await("stop at end") { !now.playing && now.sleepMode == "Off" }
        assertEquals(ids[0], now.track?.id)
    }

    @Test fun mediaBrowsersSeeTheLibraryAndCanPlayFromIt() {
        val browser = main { MediaBrowser.Builder(context, SessionToken(context, ComponentName(context, MusicPlaybackService::class.java))).buildAsync() }.get()
        try {
            val folders = main { browser.getChildren(LibraryTree.ROOT, 0, 50, null) }.get().value!!
            assertTrue(folders.any { it.mediaId == "songs" })
            val songs = main { browser.getChildren("songs", 0, 500, null) }.get().value!!
            val chosen = songs.first { LibraryTree.trackId(it.mediaId) == ids[3] }
            main { browser.setMediaItem(chosen); browser.prepare(); browser.play() }
            await("browsed playback") { now.track?.id == ids[3] && now.playing }
            assertEquals("The whole folder is queued", songs.size, now.queue.size)
            assertEquals(Player.REPEAT_MODE_OFF, now.repeat)
        } finally { main { browser.release() } }
    }
}
