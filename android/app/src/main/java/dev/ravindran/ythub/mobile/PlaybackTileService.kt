package dev.ravindran.ythub.mobile

import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.core.content.ContextCompat

/** Play or pause from Quick Settings; opens the app when there is nothing to play yet. */
class PlaybackTileService : TileService() {
    override fun onStartListening() = show(MusicPlayback.state.value.playing)

    private fun show(playing: Boolean) {
        val tile = qsTile ?: return
        tile.state = if (playing) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = "Hertix"
        if (Build.VERSION.SDK_INT >= 29) tile.subtitle = if (playing) "Playing" else "Play"
        tile.updateTile()
    }

    @android.annotation.SuppressLint("StartActivityAndCollapseDeprecated")
    override fun onClick() {
        val playing = MusicPlayback.state.value.playing
        if (MusicRepository.ready.value && MusicRepository.state.value.queue.isEmpty()) {
            val open = Intent(this, MainActivity::class.java).putExtra("shortcut", "library").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (Build.VERSION.SDK_INT >= 34) startActivityAndCollapse(PendingIntent.getActivity(this, 120, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            else @Suppress("DEPRECATION") startActivityAndCollapse(open)
            return
        }
        ContextCompat.startForegroundService(this, Intent(this, MusicPlaybackService::class.java).setAction(HertixMusicWidgetProvider.ACTION_TOGGLE))
        show(!playing)
    }
}
