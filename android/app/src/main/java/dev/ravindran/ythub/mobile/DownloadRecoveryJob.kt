package dev.ravindran.ythub.mobile

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class DownloadRecoveryJob : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var monitorJob: Job? = null

    override fun onStartJob(params: JobParameters?): Boolean {
        if (!DownloadStore.hasWork()) {
            return false
        }
        monitorJob?.cancel()
        monitorJob = scope.launch {
            DownloadStore.awaitEngineAndStartQueue()
            while (DownloadStore.hasWork()) {
                delay(1_000L)
            }
            jobFinished(params, DownloadStore.hasWork())
        }
        return true
    }

    override fun onStopJob(params: JobParameters?): Boolean {
        monitorJob?.cancel()
        return DownloadStore.hasWork()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val JOB_ID = 4102

        fun syncSchedule(context: Context, hasWork: Boolean, requireUnmetered: Boolean) {
            val scheduler = context.getSystemService(JobScheduler::class.java) ?: return
            if (!hasWork) {
                scheduler.cancel(JOB_ID)
                return
            }
            val networkType = if (requireUnmetered) JobInfo.NETWORK_TYPE_UNMETERED else JobInfo.NETWORK_TYPE_ANY
            val existing = scheduler.getPendingJob(JOB_ID)
            if (existing != null && existing.networkType == networkType && existing.isPersisted) {
                return
            }
            val info = JobInfo.Builder(JOB_ID, ComponentName(context, DownloadRecoveryJob::class.java))
                .setPersisted(true)
                .setRequiredNetworkType(networkType)
                .setBackoffCriteria(30_000L, JobInfo.BACKOFF_POLICY_EXPONENTIAL)
                .build()
            scheduler.schedule(info)
        }
    }
}

class DownloadBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action == Intent.ACTION_BOOT_COMPLETED || action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            DownloadStore.scheduleRecoveryIfNeeded()
        }
    }
}
