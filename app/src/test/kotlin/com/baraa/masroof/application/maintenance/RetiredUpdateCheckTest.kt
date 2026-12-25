package com.baraa.masroof.application.maintenance

import android.app.Application
import android.content.Context
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.baraa.masroof.application.logging.AppLogService
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class RetiredUpdateCheckTest {
    class Look(context: Context, parameters: WorkerParameters) : Worker(context, parameters) {
        override fun doWork() = Result.success()
    }

    /** A phone that updates still has the daily look an older version asked for, and what it downloaded. */
    @Test fun theDailyLookAnOlderVersionLeftIsCancelledAndItsFilesGo() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        WorkManagerTestInitHelper.initializeTestWorkManager(app, Configuration.Builder().setMinimumLoggingLevel(Log.ERROR).setExecutor(SynchronousExecutor()).build())
        val work = WorkManager.getInstance(app)
        work.enqueueUniquePeriodicWork("masroof_update_check", ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<Look>(1, TimeUnit.DAYS).setInitialDelay(1, TimeUnit.DAYS).build())
        val left = File(app.cacheDir, "updates/masroof.apk").apply { parentFile!!.mkdirs(); writeText("old") }
        app.getSharedPreferences(MaintenancePreferences.PREFS_NAME, Context.MODE_PRIVATE).edit().putBoolean("retired_lab_work_v1", true).commit()

        RetiredWorkCleanup.schedule(app, CoroutineScope(Dispatchers.Unconfined), AppLogService(app))

        assertEquals(listOf(WorkInfo.State.CANCELLED), work.getWorkInfosForUniqueWork("masroof_update_check").get().map { it.state })
        assertFalse(left.exists())
    }
}
