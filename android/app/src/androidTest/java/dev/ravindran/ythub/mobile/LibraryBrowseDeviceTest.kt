package dev.ravindran.ythub.mobile

import android.content.ComponentName
import androidx.media3.session.MediaBrowser
import androidx.media3.session.SessionToken
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Read-only: safe to run against a device that holds a real library. */
@RunWith(AndroidJUnit4::class)
class LibraryBrowseDeviceTest {
    @Test fun carStyleBrowsersCanListAndSearchTheLibrary() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        runBlocking { MusicRepository.ready.first { it } }
        lateinit var future: com.google.common.util.concurrent.ListenableFuture<MediaBrowser>
        instrumentation.runOnMainSync { future = MediaBrowser.Builder(context, SessionToken(context, ComponentName(context, MusicPlaybackService::class.java))).buildAsync() }
        val browser = future.get()
        fun <T> ask(call: () -> com.google.common.util.concurrent.ListenableFuture<T>): T {
            lateinit var result: com.google.common.util.concurrent.ListenableFuture<T>
            instrumentation.runOnMainSync { result = call() }
            return result.get()
        }
        try {
            val state = MusicRepository.state.value
            val folders = ask { browser.getChildren(LibraryTree.ROOT, 0, 50, null) }.value!!
            assertEquals(LibraryTree.folders.map { it.id }, folders.map { it.mediaId })
            val songs = ask { browser.getChildren("songs", 0, 10_000, null) }.value!!
            assertEquals(LibraryTree.tracks("songs", state).size, songs.size)
            val playlists = ask { browser.getChildren("playlists", 0, 100, null) }.value!!
            assertEquals(state.playlists.size, playlists.size)
            ask { browser.search("a", null) }
            assertTrue(ask { browser.getSearchResult("a", 0, 5, null) }.value!!.size <= 5)
        } finally { instrumentation.runOnMainSync { browser.release() } }
    }
}
