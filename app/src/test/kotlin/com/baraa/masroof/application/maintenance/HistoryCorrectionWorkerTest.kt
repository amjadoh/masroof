package com.baraa.masroof.application.maintenance

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.testing.TestListenableWorkerBuilder
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class HistoryCorrectionWorkerTest {
    private fun worker(ready: Boolean, attempt: Int = 0, wait: suspend () -> Unit) =
        TestListenableWorkerBuilder<HistoryCorrectionWorker>(ApplicationProvider.getApplicationContext<Context>())
            .setRunAttemptCount(attempt).setWorkerFactory(HistoryCorrectionWorker.Factory({ ready }, wait)).build()

    /** The process is kept for as long as the app's own correction runs, and not a moment more. */
    @Test fun itEndsWhenTheCorrectionDoes() = runBlocking {
        val over = CompletableDeferred<Unit>()
        val work = async { worker(true) { over.await() }.doWork() }
        assertNull(withTimeoutOrNull(100) { work.await() })
        over.complete(Unit)
        assertEquals(ListenableWorker.Result.success(), work.await())
    }

    @Test fun aBlockedStartIsNotWaitedFor() = runBlocking {
        assertEquals(ListenableWorker.Result.success(), worker(false) { error("nothing runs behind a blocked start") }.doWork())
    }

    /** A correction the system keeps stopping does not come back for ever; opening the app goes on with it. */
    @Test fun afterEightAttemptsItLeavesTheRestToTheNextOpening() = runBlocking {
        var waited = 0
        assertEquals(ListenableWorker.Result.success(), worker(true, attempt = 8) { waited++ }.doWork())
        assertEquals(1, waited)
        assertEquals(ListenableWorker.Result.success(), worker(true, attempt = 9) { waited++ }.doWork())
        assertEquals(1, waited)
    }
}
