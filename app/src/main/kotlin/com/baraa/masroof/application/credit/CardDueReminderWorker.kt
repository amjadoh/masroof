package com.baraa.masroof.application.credit

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.baraa.masroof.MainActivity
import com.baraa.masroof.MasroofApplication
import com.baraa.masroof.R
import com.baraa.masroof.application.dashboard.CreditFacilityOverview
import com.baraa.masroof.application.maintenance.StartupMaintenanceOutcome
import com.baraa.masroof.domain.period.FinancialPeriodPolicy
import java.math.BigDecimal
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.util.concurrent.TimeUnit

/**
 * Daily check: when a credit card's statement closes tomorrow (or today) and something is owed,
 * posts one reminder with the amount to pay. Each card and closing date is notified once.
 */
class CardDueReminderWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = try {
        val container = (applicationContext as MasroofApplication).container
        if (container.awaitStartupMaintenance() != StartupMaintenanceOutcome.READY) Result.retry()
        else {
            val zone = ZoneId.systemDefault()
            val today = LocalDate.now(zone)
            val period = FinancialPeriodPolicy.periodContaining(today)
            val overview = container.dashboardService.loadOverview(period)
            CardDueReminders.publish(applicationContext, overview.creditFacilities.facilities, today)
            // The reminder window may reach into the next salary period; its commitments are read from that period.
            // The current period's overview already carries the next period's rows when the next 30 days reach into it.
            val rows = overview.commitmentsOverview.rows + overview.nextPeriodCommitmentRows
            CommitmentDueReminders.publish(applicationContext, rows, today)
            CommitmentPaymentAlerts.publish(applicationContext, rows, overview.accountBalances, today)
            Result.success()
        }
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (_: Exception) {
        Result.retry()
    }

    companion object {
        const val NAME = "masroof:card-due-reminder"
        private val REMIND_AT: LocalTime = LocalTime.of(8, 0)

        fun schedule(context: Context) {
            val now = LocalDateTime.now()
            var next = now.toLocalDate().atTime(REMIND_AT)
            if (!next.isAfter(now)) next = next.plusDays(1)
            val delay = Duration.between(now, next).toMinutes().coerceAtLeast(1)
            WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
                NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<CardDueReminderWorker>(24, TimeUnit.HOURS)
                    .setInitialDelay(delay, TimeUnit.MINUTES)
                    .addTag(NAME)
                    .build(),
            )
        }
    }
}

/** Which cards to remind about, and the posting itself. */
object CardDueReminders {
    private const val CHANNEL = "masroof_card_due"
    private const val TAG = "masroof-card-due"
    private const val PREFS = "card_due_reminders"

    data class Reminder(val key: String, val last4: String, val amount: BigDecimal, val payBy: LocalDate,
        /** The date of a statement already issued, not the day the running one closes. */
        val statement: Boolean = false)

    /**
     * Cards with a positive amount to pay today or tomorrow: the statement's own amount by its date, and what was bought
     * after it by the day the running statement closes. Never one amount on the other's day.
     */
    fun due(facilities: List<CreditFacilityOverview>, today: LocalDate): List<Reminder> = facilities.flatMap { facility ->
        val due = facility.companionDue ?: return@flatMap emptyList()
        val after = facility.beforeClose
        val parts = if (after == null) listOf(Triple(due.amount.amount, due.payBy, false))
            else listOf(Triple(facility.statementLeft?.amount ?: BigDecimal.ZERO, facility.facilityDue?.dueDate, true), Triple(after.amount.amount, after.dueDate, false))
        parts.mapNotNull { (amount, payBy, statement) ->
            if (payBy == null || amount.signum() <= 0 || payBy.isBefore(today) || payBy.isAfter(today.plusDays(1))) null
            else Reminder("${facility.bank.id}:${facility.primaryLast4}:$payBy", facility.primaryLast4, amount, payBy, statement)
        }
    }

    fun publish(context: Context, facilities: List<CreditFacilityOverview>, today: LocalDate) {
        val reminders = due(facilities, today)
        if (reminders.isEmpty()) return
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        val manager = NotificationManagerCompat.from(context)
        if (!manager.areNotificationsEnabled()) return
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, context.getString(R.string.cc_reminder_channel), NotificationManager.IMPORTANCE_DEFAULT),
        )
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        for (reminder in reminders) {
            if (prefs.getBoolean(reminder.key, false)) continue
            val intent = Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            val pending = PendingIntent.getActivity(context, reminder.key.hashCode(), intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            val text = context.getString(
                when {
                    reminder.statement && reminder.payBy == today -> R.string.cc_reminder_statement_today
                    reminder.statement -> R.string.cc_reminder_statement_tomorrow
                    reminder.payBy == today -> R.string.cc_reminder_today
                    else -> R.string.cc_reminder_tomorrow
                },
                reminder.amount.setScale(2).toPlainString(),
                reminder.last4,
            )
            val notification = NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle(context.getString(R.string.cc_reminder_title))
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setContentIntent(pending)
                .setAutoCancel(true)
                .build()
            try {
                manager.notify(TAG, reminder.key.hashCode(), notification)
            } catch (_: SecurityException) {
                continue
            }
            prefs.edit().putBoolean(reminder.key, true).apply()
        }
    }
}

/**
 * One reminder the day before and one on the day of every unpaid commitment with a date: subscriptions and
 * user commitments, loan installments, and each card statement's payment date (which moves with the cycle,
 * unlike a loan). Each commitment and date is notified once per day kind.
 */
/**
 * Reminds before every commitment except credit card statements (those have [CardDueReminders]): once in the three
 * days before the date and once on the morning of it. Each debt is reminded once even when it shows up from two
 * sources ([com.baraa.masroof.application.dashboard.CommitmentDues]). Several reminders on one morning come as one
 * notification.
 */
object CommitmentDueReminders {
    private const val CHANNEL = "masroof_commitment_due"
    private const val TAG = "masroof-commitment-due"
    private const val PREFS = "commitment_due_reminders"
    const val DAYS_BEFORE = 3L

    data class Reminder(val key: String, val name: String, val amount: java.math.BigDecimal, val currency: String,
        val payBy: LocalDate, val daysLeft: Long) {
        val today: Boolean get() = daysLeft == 0L
    }

    fun due(rows: List<com.baraa.masroof.application.dashboard.CommitmentDashboardRow>, today: LocalDate): List<Reminder> =
        com.baraa.masroof.application.dashboard.CommitmentDues.unique(rows, today).asSequence()
            .filter { it.source != com.baraa.masroof.application.dashboard.CommitmentDashboardSource.CREDIT_CARD }
            .filter { it.state == com.baraa.masroof.application.dashboard.DueState.UPCOMING }
            .mapNotNull { due ->
                val date = due.dueDate ?: return@mapNotNull null
                val left = due.daysUntil ?: return@mapNotNull null
                if (left !in 0..DAYS_BEFORE) return@mapNotNull null
                Reminder("${due.key}:$date:${if (left == 0L) "day" else "soon"}", due.name, due.amount.amount,
                    due.amount.currency.name, date, left)
            }
            .toList()

    fun publish(context: Context, rows: List<com.baraa.masroof.application.dashboard.CommitmentDashboardRow>, today: LocalDate) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val fresh = due(rows, today).filterNot { prefs.getBoolean(it.key, false) }
        if (fresh.isEmpty()) return
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        val manager = NotificationManagerCompat.from(context)
        if (!manager.areNotificationsEnabled()) return
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, context.getString(R.string.commitment_reminder_channel), NotificationManager.IMPORTANCE_DEFAULT),
        )
        val lines = fresh.map { reminder ->
            val amount = "${reminder.amount.setScale(2, java.math.RoundingMode.HALF_EVEN).toPlainString()} ${reminder.currency}"
            if (reminder.today) context.getString(R.string.commitment_reminder_today, reminder.name, amount)
            else context.resources.getQuantityString(R.plurals.commitment_reminder_soon, reminder.daysLeft.toInt(), reminder.name, amount, reminder.daysLeft.toInt())
        }
        val text = lines.joinToString("\n")
        val intent = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val pending = PendingIntent.getActivity(context, TAG.hashCode(), intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(if (fresh.size == 1) context.getString(R.string.commitment_reminder_title)
                else context.getString(R.string.commitment_reminder_many, fresh.size))
            .setContentText(lines.first())
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(pending)
            .setAutoCancel(true)
            .build()
        try {
            // One notification per morning: a second run the same day adds a new one instead of replacing the first.
            manager.notify(TAG, today.toEpochDay().toInt(), notification)
        } catch (_: SecurityException) {
            return
        }
        // Only the reminders still ahead are remembered; older keys are dropped so the store stays small.
        val keep = due(rows, today).mapTo(hashSetOf()) { it.key } + fresh.map { it.key }
        prefs.edit().apply {
            prefs.all.keys.filter { it !in keep && it.substringAfterLast(':') in setOf("day", "soon", "eve") &&
                runCatching { LocalDate.parse(it.split(':').dropLast(1).last()) }.getOrNull()?.isBefore(today.minusDays(1)) == true
            }.forEach(::remove)
            fresh.forEach { putBoolean(it.key, true) }
        }.apply()
    }
}
