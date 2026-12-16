package dev.ravindran.ythub.mobile

import android.app.NotificationManager
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import androidx.media3.common.MediaMetadata
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class Phase2WidgetAndNotificationDeviceTest {
    @Test fun widgetProviderIsRegisteredWithAppWidgetManager() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val manager = AppWidgetManager.getInstance(context)
        val providers = manager.installedProviders.map { it.provider }
        assertTrue(ComponentName(context, HertixMusicWidgetProvider::class.java) in providers)
    }

    @Test fun trackMediaItemIncludesMusicMetadataAndFallbackArtwork() {
        val item = LocalTrack(
            id = "track-1",
            uri = "content://audio/1",
            title = "Midnight",
            artist = "Hertix",
            album = "Sessions",
            artwork = "/nonexistent/art.jpg"
        ).asMediaItem()
        assertEquals("Midnight", item.mediaMetadata.title?.toString())
        assertEquals("Hertix", item.mediaMetadata.artist?.toString())
        assertEquals("Sessions", item.mediaMetadata.albumTitle?.toString())
        assertEquals(MediaMetadata.MEDIA_TYPE_MUSIC, item.mediaMetadata.mediaType)
        assertEquals(true, item.mediaMetadata.isPlayable)
        assertTrue(item.mediaMetadata.artworkUri.toString().startsWith("android.resource://"))
    }

    @Test fun downloadNotificationChannelsStaySeparateFromPlaybackChannel() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        DownloadService.channels(context)
        val nm = context.getSystemService(NotificationManager::class.java)
        assertNotNull(nm.getNotificationChannel("downloads"))
        assertNotNull(nm.getNotificationChannel("completed"))
    }
}
