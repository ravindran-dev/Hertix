package dev.ravindran.ythub.mobile

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import android.os.Bundle
import android.util.LruCache
import android.util.SizeF
import android.view.View
import android.widget.RemoteViews
import androidx.core.content.ContextCompat
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

internal data class WidgetDisplayState(
    val trackId: String,
    val title: String,
    val artist: String,
    val album: String,
    val artworkPath: String,
    val playing: Boolean,
    val hasQueue: Boolean
)

internal object WidgetStateResolver {
    fun resolve(snapshot: PlaybackSnapshot, saved: MusicState): WidgetDisplayState {
        val activeTrack = snapshot.track
        if (activeTrack != null) {
            return WidgetDisplayState(
                trackId = activeTrack.id,
                title = activeTrack.title.ifBlank { "HERTIX" },
                artist = activeTrack.artist.ifBlank { "Unknown artist" },
                album = activeTrack.album,
                artworkPath = activeTrack.artwork,
                playing = snapshot.playing,
                hasQueue = true
            )
        }
        val (queue, index) = MusicRules.restore(saved.queue, saved.queueIndex, saved.tracks)
        val restoredTrack = queue.getOrNull(index)?.let { id -> saved.tracks.firstOrNull { it.id == id } }
            ?: saved.tracks.firstOrNull { it.available }
        return if (restoredTrack != null) {
            WidgetDisplayState(
                trackId = restoredTrack.id,
                title = restoredTrack.title.ifBlank { "HERTIX" },
                artist = restoredTrack.artist.ifBlank { "Unknown artist" },
                album = restoredTrack.album,
                artworkPath = restoredTrack.artwork,
                playing = false,
                hasQueue = queue.isNotEmpty()
            )
        } else {
            WidgetDisplayState(
                trackId = "",
                title = "HERTIX",
                artist = "Tap to choose a song",
                album = "",
                artworkPath = "",
                playing = false,
                hasQueue = false
            )
        }
    }
}

class HertixMusicWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        updateWidgets(context, appWidgetManager, appWidgetIds, currentDisplayState())
        refreshWhenLibraryLoads(context)
    }

    /** At boot the library is still loading, which would leave the widget empty until something plays. */
    private fun refreshWhenLibraryLoads(context: Context) {
        if (MusicRepository.ready.value) return
        val pending = goAsync() ?: return
        CoroutineScope(Dispatchers.Main).launch {
            try { withTimeoutOrNull(8_000) { MusicRepository.ready.first { it } }; refreshAll(context.applicationContext) }
            finally { pending.finish() }
        }
    }

    override fun onAppWidgetOptionsChanged(context: Context, appWidgetManager: AppWidgetManager, appWidgetId: Int, newOptions: Bundle) {
        updateWidgets(context, appWidgetManager, intArrayOf(appWidgetId), currentDisplayState())
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        val action = intent.action ?: return
        when (action) {
            ACTION_TOGGLE, ACTION_NEXT, ACTION_PREV -> {
                if (MusicPlayback.isConnected()) {
                    when (action) {
                        ACTION_TOGGLE -> MusicPlayback.toggle()
                        ACTION_NEXT -> MusicPlayback.next()
                        ACTION_PREV -> MusicPlayback.previous()
                    }
                } else {
                    ContextCompat.startForegroundService(
                        context,
                        Intent(context, MusicPlaybackService::class.java).setAction(action)
                    )
                }
            }
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED -> {
                refreshAll(context)
                refreshWhenLibraryLoads(context)
            }
        }
    }

    companion object {
        const val ACTION_TOGGLE = "dev.ravindran.ythub.mobile.WIDGET_TOGGLE"
        const val ACTION_NEXT = "dev.ravindran.ythub.mobile.WIDGET_NEXT"
        const val ACTION_PREV = "dev.ravindran.ythub.mobile.WIDGET_PREV"

        @Volatile private var lastSignature: WidgetDisplayState? = null
        private val artworkCache = object : LruCache<String, Bitmap>(16) {}

        internal fun requestUpdateIfChanged(context: Context, snapshot: PlaybackSnapshot) {
            val state = WidgetStateResolver.resolve(snapshot, MusicRepository.state.value)
            if (state == lastSignature) return
            lastSignature = state
            refreshAll(context, state)
        }

        internal fun requestUpdate(context: Context, snapshot: PlaybackSnapshot) {
            val state = WidgetStateResolver.resolve(snapshot, MusicRepository.state.value)
            lastSignature = state
            refreshAll(context, state)
        }

        internal fun refreshAll(context: Context, state: WidgetDisplayState = currentDisplayState()) {
            val manager = AppWidgetManager.getInstance(context) ?: return
            val ids = manager.getAppWidgetIds(ComponentName(context, HertixMusicWidgetProvider::class.java))
            if (ids.isEmpty()) return
            updateWidgets(context, manager, ids, state)
        }

        private fun currentDisplayState(): WidgetDisplayState =
            WidgetStateResolver.resolve(MusicPlayback.state.value, MusicRepository.state.value)

        private fun updateWidgets(
            context: Context,
            manager: AppWidgetManager,
            appWidgetIds: IntArray,
            state: WidgetDisplayState
        ) {
            val artworkBitmap = loadRoundedArtwork(state.artworkPath)
            for (id in appWidgetIds) {
                val views = if (Build.VERSION.SDK_INT >= 31) {
                    val compact = buildViews(context, R.layout.hertix_widget_compact, state, artworkBitmap, expanded = false)
                    val expanded = buildViews(context, R.layout.hertix_widget_expanded, state, artworkBitmap, expanded = true)
                    RemoteViews(
                        mapOf(
                            SizeF(180f, 64f) to compact,
                            SizeF(250f, 120f) to expanded
                        )
                    )
                } else {
                    val minHeight = manager.getAppWidgetOptions(id).getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 64)
                    val expanded = minHeight >= 110
                    buildViews(
                        context,
                        if (expanded) R.layout.hertix_widget_expanded else R.layout.hertix_widget_compact,
                        state,
                        artworkBitmap,
                        expanded = expanded
                    )
                }
                manager.updateAppWidget(id, views)
            }
        }

        private fun buildViews(
            context: Context,
            layoutId: Int,
            state: WidgetDisplayState,
            artworkBitmap: Bitmap?,
            expanded: Boolean
        ): RemoteViews {
            val views = RemoteViews(context.packageName, layoutId)
            views.setTextViewText(R.id.widget_title, state.title)
            views.setTextViewText(R.id.widget_artist, state.artist)
            if (expanded) {
                val subtitle = state.album.takeIf { it.isNotBlank() && it != "Unknown album" }.orEmpty()
                views.setTextViewText(R.id.widget_subtitle, subtitle)
                views.setViewVisibility(R.id.widget_subtitle, if (subtitle.isNotBlank()) View.VISIBLE else View.GONE)
            }
            if (artworkBitmap != null) {
                views.setImageViewBitmap(R.id.widget_artwork, artworkBitmap)
            } else {
                views.setImageViewResource(R.id.widget_artwork, R.drawable.hertix_symbol)
            }
            views.setImageViewResource(
                R.id.widget_toggle,
                if (state.playing) R.drawable.ic_widget_pause else R.drawable.ic_widget_play
            )
            views.setOnClickPendingIntent(R.id.widget_root, openPlayerIntent(context))
            views.setOnClickPendingIntent(R.id.widget_toggle, actionIntent(context, ACTION_TOGGLE, 101))
            views.setOnClickPendingIntent(R.id.widget_next, actionIntent(context, ACTION_NEXT, 102))
            views.setOnClickPendingIntent(R.id.widget_prev, actionIntent(context, ACTION_PREV, 103))
            return views
        }

        private fun openPlayerIntent(context: Context): PendingIntent {
            val intent = Intent(context, MainActivity::class.java).apply {
                putExtra("open_player", true)
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            }
            return PendingIntent.getActivity(
                context,
                100,
                intent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
        }

        private fun actionIntent(context: Context, action: String, requestCode: Int): PendingIntent {
            val intent = Intent(context, HertixMusicWidgetProvider::class.java).setAction(action)
            return PendingIntent.getBroadcast(
                context,
                requestCode,
                intent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
        }

        private fun loadRoundedArtwork(path: String): Bitmap? {
            if (path.isBlank()) return null
            artworkCache.get(path)?.let { if (!it.isRecycled) return it }
            val file = File(path)
            if (!file.isFile) return null
            val targetPx = 192
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var sample = 1
            while (bounds.outWidth / sample > targetPx * 2 && bounds.outHeight / sample > targetPx * 2) {
                sample *= 2
            }
            val decoded = BitmapFactory.decodeFile(
                file.absolutePath,
                BitmapFactory.Options().apply { inSampleSize = sample }
            ) ?: return null
            val size = minOf(decoded.width, decoded.height)
            val left = (decoded.width - size) / 2
            val top = (decoded.height - size) / 2
            val output = Bitmap.createBitmap(targetPx, targetPx, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(output)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            val rect = RectF(0f, 0f, targetPx.toFloat(), targetPx.toFloat())
            canvas.drawRoundRect(rect, 24f, 24f, paint)
            paint.xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN)
            canvas.drawBitmap(decoded, Rect(left, top, left + size, top + size), rect, paint)
            if (decoded !== output) decoded.recycle()
            artworkCache.put(path, output)
            return output
        }
    }
}
