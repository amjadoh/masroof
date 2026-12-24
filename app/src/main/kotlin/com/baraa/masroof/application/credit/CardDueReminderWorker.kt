package com.baraa.masroof.application.credit

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.baraa.masroof.MasroofApplication
import com.baraa.masroof.application.dashboard.CardDuePart
import com.baraa.masroof.application.dashboard.CommitmentDashboardRow
import com.baraa.masroof.application.dashboard.CommitmentDashboardSource
import com.baraa.masroof.application.dashboard.CommitmentDues
import com.baraa.masroof.application.dashboard.CreditFacilityOverview
import com.baraa.masroof.application.dashboard.DueState
import com.baraa.masroof.application.maintenance.StartupMaintenanceOutcome
import java.math.BigDecimal
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.util.concurrent.TimeUnit

/** The morning check behind the notification about payments ([CommitmentPaymentAlerts]). */
class CardDueReminderWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = try {
        val container = (applicationContext as MasroofApplication).container
        if (container.awaitStartupMaintenance() != StartupMaintenanceOutcome.READY) Result.retry()
        else {
            CommitmentPaymentAlerts.refresh(applicationContext, container.analytics.reminderDays(), postNew = true) { container.dashboardService.loadOverview(it) }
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

/** Which cards to remind about. */
object CardDueReminders {
    /** [key] is the payment's row among the commitments and its day. */
    data class Reminder(val key: String, val last4: String, val amount: BigDecimal, val currency: String, val payBy: LocalDate,
        /** The date of a statement already issued, not the day the running one closes. */
        val statement: Boolean = false)

    /**
     * Cards with something to pay, each amount on its own day ([CreditFacilityOverview.dueParts]): what is left of the
     * statement from [daysBefore] days before the bank's date, and what was bought after it on the last two days before
     * the running statement closes. A card with no saved limit is reminded about its statement too.
     */
    fun due(facilities: List<CreditFacilityOverview>, today: LocalDate, daysBefore: Int = CommitmentDueReminders.DAYS_BEFORE): List<Reminder> = facilities.flatMap { facility ->
        facility.dueParts.mapNotNull { part ->
            val statement = part.kind == CardDuePart.Kind.STATEMENT
            val payBy = part.payBy?.takeIf { it in today..today.plusDays(if (statement) daysBefore.toLong() else 1L) } ?: return@mapNotNull null
            val row = facility.dueKey(closing = payBy.takeIf { part.kind == CardDuePart.Kind.AFTER_STATEMENT })
            Reminder("$row:$payBy", facility.primaryLast4, part.amount.amount, part.amount.currency.name, payBy, statement)
        }
    }
}

/**
 * Reminds before every commitment except credit cards (those have [CardDueReminders]): once in the days before the date
 * and once on the morning of it. Each debt is reminded once even when it shows up from two sources ([CommitmentDues]).
 */
object CommitmentDueReminders {
    /** While the owner chose no number of his own. */
    const val DAYS_BEFORE = 3

    data class Reminder(val key: String, val name: String, val amount: BigDecimal, val currency: String,
        val payBy: LocalDate, val daysLeft: Long) {
        val today: Boolean get() = daysLeft == 0L
    }

    fun due(rows: List<CommitmentDashboardRow>, today: LocalDate, daysBefore: Int = DAYS_BEFORE): List<Reminder> =
        CommitmentDues.unique(rows, today).asSequence()
            .filter { it.source != CommitmentDashboardSource.CREDIT_CARD }
            .filter { it.state == DueState.UPCOMING }
            .mapNotNull { due ->
                val date = due.dueDate ?: return@mapNotNull null
                val left = due.daysUntil ?: return@mapNotNull null
                if (left !in 0L..daysBefore) return@mapNotNull null
                Reminder("${due.key}:$date:${if (left == 0L) "day" else "soon"}", due.name, due.amount.amount,
                    due.amount.currency.name, date, left)
            }
            .toList()
}
