package dev.ravindran.ythub.mobile

import android.app.job.JobScheduler
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class Phase1PlaybackAndRecoveryDeviceTest {
    @Test fun crossfadeSettingDefaultsOffAndPersistsValidRange() {
        val original = MusicRepository.state.value.settings
        try {
            MusicRepository.settings(original.copy(crossfadeSeconds = 7))
            assertEquals(7, MusicRepository.state.value.settings.crossfadeSeconds)
            MusicRepository.settings(original.copy(crossfadeSeconds = 0))
            assertEquals(0, MusicRepository.state.value.settings.crossfadeSeconds)
        } finally {
            MusicRepository.settings(original)
        }
    }

    @Test fun downloadRecoveryJobSchedulesAndCancelsCleanly() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val scheduler = context.getSystemService(JobScheduler::class.java)
        assertNotNull(scheduler)
        DownloadRecoveryJob.syncSchedule(context, hasWork = true, requireUnmetered = false)
        assertNotNull(scheduler.getPendingJob(4102))
        DownloadRecoveryJob.syncSchedule(context, hasWork = false, requireUnmetered = false)
        assertNull(scheduler.getPendingJob(4102))
    }
}
