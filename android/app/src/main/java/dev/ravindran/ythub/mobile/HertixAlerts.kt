package dev.ravindran.ythub.mobile

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.time.LocalDate
import java.time.LocalTime

/** Once a day: a new Hertix version, new songs by the artists heard most, and at most one note about your own listening. */
internal object HertixAlerts {
    /** A release whose Download button was tapped; the open app picks it up. */
    val download = MutableStateFlow<String?>(null)
    val playTrack = MutableStateFlow<String?>(null)

    private const val JOB_ID = 4103
    private const val UPDATE_ID = 9101
    private const val LISTENING_ID = 9102
    private const val DAY = 24L * 60 * 60 * 1000
    private fun memory(context: Context) = context.getSharedPreferences("hertix-alerts", Context.MODE_PRIVATE)

    fun schedule(context: Context) {
        val prefs = DownloadStore.prefs.value
        val manager = context.getSystemService(NotificationManager::class.java)
        if (memory(context).getInt("update", 0) in 1..BuildConfig.VERSION_CODE) manager.cancel(UPDATE_ID)
        val scheduler = context.getSystemService(JobScheduler::class.java) ?: return
        if (!prefs.alertUpdates && !prefs.alertReleases && !prefs.alertListening) { scheduler.cancel(JOB_ID); return }
        if (scheduler.getPendingJob(JOB_ID) != null) return
        scheduler.schedule(JobInfo.Builder(JOB_ID, ComponentName(context, AlertsJob::class.java))
            .setPersisted(true).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setPeriodic(DAY).build())
    }

    suspend fun check(context: Context) {
        val prefs = DownloadStore.prefs.value
        if (prefs.alertUpdates) attempt { update(context) }
        if (withTimeoutOrNull(30_000) { MusicRepository.ready.first { it } } == null) return
        val library = MusicRepository.state.value
        if (prefs.alertListening) attempt { listening(context, library) }
        if (prefs.alertReleases) attempt { releases(context, library) }
    }
    /** One failed check must not stop the others; tomorrow tries again. */
    private suspend fun attempt(block: suspend () -> Unit) {
        try { block() } catch (cancelled: CancellationException) { throw cancelled } catch (failure: Exception) { android.util.Log.w("HertixAlerts", "Check failed", failure) }
    }

    private suspend fun update(context: Context) {
        val release = (AppUpdater.checkForUpdate() as? AppUpdateStatus.Available)?.release ?: return
        if (memory(context).getInt("update", 0) >= release.versionCode) return
        post(context, UPDATE_ID, "updates", context.getString(R.string.alert_update_title, release.versionName), context.getString(R.string.alert_update_text),
            open(context, UPDATE_ID, "shortcut", "updates"))
        memory(context).edit().putInt("update", release.versionCode).apply()
    }

    private suspend fun releases(context: Context, library: MusicState) {
        val memory = memory(context)
        val now = System.currentTimeMillis()
        val year = LocalDate.now().year
        val told = memory.getStringSet("told", emptySet()).orEmpty().toMutableSet()
        val found = mutableListOf<Release>()
        for (artist in AlertRules.favouriteArtists(library)) attempt {
            val key = artist.lowercase()
            if (now - memory.getLong("none-$key", 0) < 30 * DAY) return@attempt
            val channel = memory.getString("channel-$key", null) ?: ReleaseFinder.artistChannel(artist)
            if (channel == null) { memory.edit().putLong("none-$key", now).apply(); return@attempt }
            val shelves = ReleaseFinder.shelves(channel, artist)
            val seen = memory.getStringSet("seen-$channel", null)
            shelves.forEach { found += AlertRules.newReleases(it, seen, year) }
            memory.edit().putString("channel-$key", channel).putStringSet("seen-$channel", seen.orEmpty() + shelves.flatten().map { it.id }).apply()
            delay(300)
        }
        for (release in found.distinctBy { it.id }.filter { it.id !in told && !AlertRules.inLibrary(it.title, library.tracks) }.take(3)) attempt {
            val link = ReleaseFinder.link(release) ?: return@attempt
            val id = release.id.hashCode()
            post(context, id, "releases", context.getString(R.string.alert_release_title, release.artist), release.title, open(context, id, "share_link", link)) {
                addAction(android.R.drawable.stat_sys_download, context.getString(R.string.alert_download), open(context, id + 1, "download_link", link, alert = id))
            }
            told += release.id
        }
        memory.edit().putStringSet("told", told).apply()
    }

    private fun listening(context: Context, library: MusicState) {
        val memory = memory(context)
        val today = LocalDate.now()
        val week = AlertRules.lastSunday(today)
        val plays = library.history.values.sumOf { it.count.toLong() }
        val milestone = AlertRules.milestone(plays)
        if (!memory.contains("week")) { // First run: start counting from here instead of reporting the past.
            memory.edit().putString("week", week.toString()).putInt("milestone", milestone).putLong("rediscovered", System.currentTimeMillis()).apply()
            return
        }
        if (memory.getString("week", "") != week.toString()) {
            memory.edit().putString("week", week.toString()).apply()
            val recap = ListeningStats.recap(library, 7, week)
            if (recap.totalMs >= 10 * 60_000) {
                val top = recap.topSongs.firstOrNull()?.first?.title.orEmpty()
                val songs = context.resources.getQuantityString(R.plurals.alert_songs, recap.songCount, recap.songCount)
                val text = context.getString(R.string.alert_week_text, ListeningStats.duration(recap.totalMs), songs, top)
                val change = if (recap.previousMs < 10 * 60_000) "" else "\n" + context.getString(R.string.alert_week_before, ListeningStats.duration(recap.previousMs))
                post(context, LISTENING_ID, "listening", context.getString(R.string.alert_week_title), text + change, open(context, LISTENING_ID, "shortcut", "analytics"))
                return
            }
        }
        if (milestone > memory.getInt("milestone", 0)) {
            memory.edit().putInt("milestone", milestone).apply()
            post(context, LISTENING_ID, "listening", context.getString(R.string.alert_milestone_title, milestone), context.getString(R.string.alert_milestone_text), open(context, LISTENING_ID, "shortcut", "analytics"))
            return
        }
        val now = System.currentTimeMillis()
        if (now - memory.getLong("rediscovered", 0) < 7 * DAY) return
        val suggested = memory.getStringSet("suggested", emptySet()).orEmpty()
        val track = AlertRules.rediscover(library, suggested, now) ?: return
        memory.edit().putLong("rediscovered", now).putStringSet("suggested", suggested + track.id).apply()
        post(context, LISTENING_ID, "listening", context.getString(R.string.alert_rediscover_title), context.getString(R.string.alert_rediscover_text, track.title), open(context, LISTENING_ID, "play_track", track.id))
    }

    private fun open(context: Context, code: Int, key: String, value: String, alert: Int = code): PendingIntent = PendingIntent.getActivity(context, code,
        Intent(context, MainActivity::class.java).setAction("hertix.alert.$key").putExtra(key, value).putExtra("alert_id", alert).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun post(context: Context, id: Int, channel: String, title: String, text: String, tap: PendingIntent, extra: NotificationCompat.Builder.() -> Unit = {}) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannels(listOf(
            NotificationChannel("updates", context.getString(R.string.alert_updates), NotificationManager.IMPORTANCE_DEFAULT),
            NotificationChannel("releases", context.getString(R.string.alert_releases), NotificationManager.IMPORTANCE_DEFAULT),
            NotificationChannel("listening", context.getString(R.string.alert_listening), NotificationManager.IMPORTANCE_LOW)))
        val night = LocalTime.now().hour.let { it >= 22 || it < 8 } // Android picks the hour; never wake anyone for this.
        manager.notify(id, NotificationCompat.Builder(context, channel).setSmallIcon(R.drawable.hertix_notification)
            .setContentTitle(title).setContentText(text).setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(tap).setAutoCancel(true).setSilent(night).apply(extra).build())
    }
}

class AlertsJob : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    override fun onStartJob(params: JobParameters?): Boolean {
        scope.launch { HertixAlerts.check(applicationContext); jobFinished(params, false) }
        return true
    }
    override fun onStopJob(params: JobParameters?): Boolean { scope.cancel(); return true }
    override fun onDestroy() { scope.cancel(); super.onDestroy() }
}
