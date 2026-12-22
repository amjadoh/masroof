package com.baraa.masroof

import android.app.Application
import android.content.Context
import android.os.Build
import androidx.work.Configuration
import com.baraa.masroof.application.AppContainer
import com.baraa.masroof.application.logging.AppLogCategories
import com.baraa.masroof.application.sms.DebugProcessHalt
import com.baraa.masroof.application.update.UpdateCheckScheduler
import com.baraa.masroof.presentation.locale.AppLocaleContext

/**
 * Application entry and composition root holder for Masroof.
 */
class MasroofApplication : Application(), Configuration.Provider {
    lateinit var container: AppContainer
        private set

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(
            AppLocaleContext.wrap(base, AppLocaleContext.readStoredLanguageTag(base)),
        )
    }

    override fun onCreate() {
        super.onCreate()
        if (BuildConfig.DEBUG) {
            DebugProcessHalt.consumeScheduledResume(filesDir)
        }
        // AppContainer runs restore recovery before it opens the database.
        container = AppContainer(this)
        installCrashLog(container.appLogService, container::onCrash)
        if (!isRobolectricUnitTest()) {
            com.baraa.masroof.application.maintenance.RetiredWorkCleanup.schedule(this, container.applicationScope, container.appLogService)
            container.runStartupMaintenance()
            UpdateCheckScheduler.schedule(this)
            com.baraa.masroof.application.credit.CardDueReminderWorker.schedule(this)
            com.baraa.masroof.application.export.FinanceSync.schedule(this)
        }
    }

    private companion object {
        /** The current process's log; replaced, never chained, when the application is created again (tests). */
        @Volatile private var crashLog: com.baraa.masroof.application.logging.AppLogService? = null
        @Volatile private var crashed: () -> Unit = {}
        private val crashHandlerInstalled = java.util.concurrent.atomic.AtomicBoolean(false)

        /** The log write is synchronous, so the entry survives the process dying right after. */
        fun installCrashLog(log: com.baraa.masroof.application.logging.AppLogService, onCrash: () -> Unit) {
            crashLog = log
            crashed = onCrash
            if (!crashHandlerInstalled.compareAndSet(false, true)) return
            val previous = Thread.getDefaultUncaughtExceptionHandler()
            Thread.setDefaultUncaughtExceptionHandler { thread, error ->
                runCatching { crashLog?.failure(AppLogCategories.CRASH, "Uncaught on ${thread.name}", error) }
                runCatching { crashed() }
                previous?.uncaughtException(thread, error)
            }
        }
    }

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(container.workerFactory)
            .build()

    override fun onTerminate() {
        if (::container.isInitialized) {
            container.close()
        }
        super.onTerminate()
    }

    private fun isRobolectricUnitTest(): Boolean =
        Build.FINGERPRINT.equals("robolectric", ignoreCase = true)
}
