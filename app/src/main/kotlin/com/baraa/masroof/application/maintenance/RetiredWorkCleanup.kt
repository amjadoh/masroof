package com.baraa.masroof.application.maintenance

import android.content.Context
import android.content.SharedPreferences
import android.app.NotificationManager
import androidx.work.WorkManager
import androidx.work.await
import com.baraa.masroof.application.logging.AppLogService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** Retires what older versions left on the phone, without touching their data: jobs, notifications and their channels. */
object RetiredWorkCleanup {
    fun schedule(context: Context, scope: CoroutineScope, log: AppLogService) {
        val prefs = context.getSharedPreferences(MaintenancePreferences.PREFS_NAME, Context.MODE_PRIVATE)
        retireSeparatePaymentReminders(context, prefs)
        retireUpdateCheck(context, prefs)
        if (prefs.getBoolean("retired_lab_work_v1", false)) return
        scope.launch {
            try {
                val work = WorkManager.getInstance(context)
                listOf("lab-replica:live-sms-processing", "lab-replica:model-refresh",
                    "lab-replica:exchange-rate-enrichment", "lab-replica:analytics")
                    .forEach { work.cancelAllWorkByTag(it).await() }
                listOf("lab-replica:startup-recovery", "lab-replica:historical-derived-recovery",
                    "lab-replica:parsed-event-facts-backfill", "lab-replica:masroof_update_check")
                    .forEach { work.cancelUniqueWork(it).await() }
                val notifications = context.getSystemService(NotificationManager::class.java)
                notifications.activeNotifications.filter { it.tag == "lab-analysis" }
                    .forEach { notifications.cancel(it.tag, it.id) }
                notifications.deleteNotificationChannel("lab_replica_analysis")
                check(prefs.edit().putBoolean("retired_lab_work_v1", true).commit())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log.warn("MAINTENANCE", "Retired work cleanup stage=cancel failed=1 retry=pending (${e.javaClass.simpleName})")
            }
        }
    }

    /** New versions are handed over by the app that receives the owner's data; the daily look at a public page is over, with what it left. */
    private fun retireUpdateCheck(context: Context, prefs: SharedPreferences) {
        if (prefs.getBoolean("retired_update_check_v1", false)) return
        WorkManager.getInstance(context).cancelUniqueWork("masroof_update_check")
        java.io.File(context.cacheDir, "updates").deleteRecursively()
        prefs.edit().putBoolean("retired_update_check_v1", true).apply()
    }

    /**
     * Card reminders, commitment reminders and payment alerts had notifications, channels and memories of their own before
     * they became one. Done at once: the next check may already post that one, and what is still on the screen would stand
     * beside it.
     */
    private fun retireSeparatePaymentReminders(context: Context, prefs: SharedPreferences) {
        if (prefs.getBoolean("retired_payment_reminders_v1", false)) return
        val notifications = context.getSystemService(NotificationManager::class.java)
        notifications.activeNotifications.filter { it.tag in setOf("masroof-card-due", "masroof-commitment-due", "masroof-payment-alert") }
            .forEach { notifications.cancel(it.tag, it.id) }
        listOf("masroof_card_due", "masroof_commitment_due").forEach(notifications::deleteNotificationChannel)
        listOf("card_due_reminders", "commitment_due_reminders", "commitment_payment_alerts").forEach(context::deleteSharedPreferences)
        prefs.edit().putBoolean("retired_payment_reminders_v1", true).apply()
    }
}
