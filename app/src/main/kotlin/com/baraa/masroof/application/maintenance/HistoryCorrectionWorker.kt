package com.baraa.masroof.application.maintenance

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ListenableWorker
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters

/**
 * Lets the correction after an update go on when the owner leaves the app. It corrects nothing itself: the app's own
 * start does, once per process, and this only waits for it, so the system keeps the process and brings it back when it
 * ended in the middle. There is never a second pass beside the first.
 */
class HistoryCorrectionWorker(appContext: Context, params: WorkerParameters,
    private val startupReady: suspend () -> Boolean,
    private val awaitCorrection: suspend () -> Unit) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        // Stopped too often by the system, or a blocked start: it goes on when the owner opens the app.
        if (runAttemptCount <= MAX_ATTEMPTS && startupReady()) awaitCorrection()
        return Result.success()
    }

    class Factory(private val startupReady: suspend () -> Boolean, private val awaitCorrection: suspend () -> Unit) : WorkerFactory() {
        override fun createWorker(appContext: Context, workerClassName: String, workerParameters: WorkerParameters): ListenableWorker? =
            if (workerClassName == HistoryCorrectionWorker::class.java.name)
                HistoryCorrectionWorker(appContext, workerParameters, startupReady, awaitCorrection) else null
    }

    companion object {
        const val UNIQUE_WORK_NAME = "history-correction"
        const val MAX_ATTEMPTS = 8

        fun enqueue(workManager: WorkManager) {
            workManager.enqueueUniqueWork(UNIQUE_WORK_NAME, ExistingWorkPolicy.KEEP, OneTimeWorkRequestBuilder<HistoryCorrectionWorker>().build())
        }
    }
}
