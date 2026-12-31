package dev.ravindran.ythub.mobile

import org.junit.Assert.*
import org.junit.Test

class YouTubeDiscoveryTest {
    @Test fun parsesDurationsCorrectly() {
        assertEquals(0L, parseDurationSeconds(""))
        assertEquals(45L, parseDurationSeconds("0:45"))
        assertEquals(225L, parseDurationSeconds("3:45"))
        assertEquals(3723L, parseDurationSeconds("1:02:03"))
        assertEquals(210L, parseDurationSeconds("Artist · 3:30"))
    }

    @Test fun upgradesThumbnailsToHighRes() {
        val gUrl = "https://lh3.googleusercontent.com/abc123=w60-h60-l90-rj"
        assertEquals("https://lh3.googleusercontent.com/abc123=w544-h544-l90-rj", highResYouTubeThumb(gUrl))
        val ytUrl = "https://i.ytimg.com/vi/dQw4w9WgXcQ/mqdefault.jpg"
        assertEquals("https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg", highResYouTubeThumb(ytUrl))
        assertEquals("", highResYouTubeThumb(""))
    }

    @Test fun extractsPlaylistIdsAndNormalizesKeys() {
        assertEquals("PL123456", parsePlaylistId("https://music.youtube.com/playlist?list=PL123456"))
        assertEquals("PL123456", parsePlaylistId("https://www.youtube.com/watch?v=abc12345678&list=VLPL123456"))
        assertEquals("PL123456", parsePlaylistId("VLPL123456"))
        assertEquals("v:dQw4w9WgXcQ", normalizeYouTubeKey("https://music.youtube.com/watch?v=dQw4w9WgXcQ"))
        assertEquals("v:dQw4w9WgXcQ", normalizeYouTubeKey("https://youtu.be/dQw4w9WgXcQ"))
        assertEquals("p:PL999", normalizeYouTubeKey("https://music.youtube.com/playlist?list=PL999"))
    }

    @Test fun convertsSearchResultToMediaInfoWithoutBlocking() {
        val res = YouTubeResult(
            id = "dQw4w9WgXcQ",
            type = "video",
            title = "Test Song",
            channel = "Test Artist",
            thumbnail = "https://lh3.googleusercontent.com/xyz=w120-h120-l90-rj",
            url = "https://music.youtube.com/watch?v=dQw4w9WgXcQ",
            durationSeconds = 213L,
            viewsText = "12M views",
            badge = "SONG"
        )
        val info = youtubeResultToMediaInfo(res)
        assertEquals("Test Song", info.title)
        assertEquals("Test Artist", info.channel)
        assertEquals(213L, info.duration)
        assertFalse(info.playlist)
        assertTrue(info.thumbnail.contains("=w544-h544-l90-rj"))
    }
}
