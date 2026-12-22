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
    private fun worker(ready: Boolean, wait: suspend () -> Unit) =
        TestListenableWorkerBuilder<HistoryCorrectionWorker>(ApplicationProvider.getApplicationContext<Context>())
            .setWorkerFactory(HistoryCorrectionWorker.Factory({ ready }, wait)).build()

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
}
