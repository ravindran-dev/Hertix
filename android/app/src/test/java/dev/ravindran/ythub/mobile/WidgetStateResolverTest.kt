package dev.ravindran.ythub.mobile

import org.junit.Assert.*
import org.junit.Test

class WidgetStateResolverTest {
    private fun track(id: String, title: String = "Song $id", artist: String = "Artist $id", art: String = "/tmp/$id.jpg") =
        LocalTrack(id = id, uri = "content://audio/$id", title = title, artist = artist, album = "Album $id", artwork = art)

    @Test fun usesActivePlaybackSnapshotWhenTrackIsPlaying() {
        val t = track("1")
        val snapshot = PlaybackSnapshot(track = t, playing = true, queue = listOf("1", "2"), index = 0)
        val state = WidgetStateResolver.resolve(snapshot, MusicState())
        assertEquals("1", state.trackId)
        assertEquals("Song 1", state.title)
        assertEquals("Artist 1", state.artist)
        assertEquals("Album 1", state.album)
        assertEquals("/tmp/1.jpg", state.artworkPath)
        assertTrue(state.playing)
        assertTrue(state.hasQueue)
    }

    @Test fun recoversSavedTrackWhenPlaybackServiceIsStopped() {
        val t1 = track("1")
        val t2 = track("2")
        val saved = MusicState(tracks = listOf(t1, t2), queue = listOf("1", "2"), queueIndex = 1)
        val state = WidgetStateResolver.resolve(PlaybackSnapshot(), saved)
        assertEquals("2", state.trackId)
        assertEquals("Song 2", state.title)
        assertEquals("Artist 2", state.artist)
        assertFalse(state.playing)
        assertTrue(state.hasQueue)
    }

    @Test fun fallsBackGracefullyWhenLibraryIsEmpty() {
        val state = WidgetStateResolver.resolve(PlaybackSnapshot(), MusicState())
        assertEquals("", state.trackId)
        assertEquals("HERTIX", state.title)
        assertEquals("Tap to choose a song", state.artist)
        assertEquals("", state.artworkPath)
        assertFalse(state.playing)
        assertFalse(state.hasQueue)
    }

    @Test fun normalizesBlankTitleAndArtistOnActiveTrack() {
        val t = track("x", title = "   ", artist = "")
        val state = WidgetStateResolver.resolve(PlaybackSnapshot(track = t, playing = false), MusicState())
        assertEquals("HERTIX", state.title)
        assertEquals("Unknown artist", state.artist)
    }
}
