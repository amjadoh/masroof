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
import com.baraa.masroof.MainActivity
import com.baraa.masroof.R
import com.baraa.masroof.application.dashboard.AccountBalance
import com.baraa.masroof.application.dashboard.CommitmentDashboardRow
import com.baraa.masroof.application.dashboard.CommitmentDashboardSource
import com.baraa.masroof.application.dashboard.CommitmentDue
import com.baraa.masroof.application.dashboard.CommitmentDues
import com.baraa.masroof.application.dashboard.DashboardOverview
import com.baraa.masroof.application.dashboard.DueState
import com.baraa.masroof.core.money.Currency
import com.baraa.masroof.domain.period.FinancialPeriod
import com.baraa.masroof.domain.period.FinancialPeriodPolicy
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import java.time.ZoneId

/**
 * Two alerts about a payment, each shown once and taken down by itself:
 * - in the [SHORT_DAYS] days before its date, when the money in the accounts does not cover it; several such payments make
 *   one alert that says what is missing for all of them;
 * - "was it taken?" in the [ASK_DAYS] days after its date, when no debit message arrived.
 *
 * Both go away as soon as the debit is recorded (the row is paid), and the first also when the balance covers it again.
 */
object CommitmentPaymentAlerts {
    const val SHORT_DAYS = 5L
    const val ASK_DAYS = 10L
    private const val CHANNEL = "masroof_payment_alerts"
    private const val TAG = "masroof-payment-alert"
    private const val PREFS = "commitment_payment_alerts"
    private const val ACTIVE = "active"

    enum class Kind { SHORT_BALANCE, ASK_TAKEN }

    data class Alert(val key: String, val kind: Kind, val name: String, val amount: BigDecimal, val payBy: LocalDate,
        /** For [Kind.SHORT_BALANCE]: what the accounts hold against this payment and the ones before it. */
        val available: BigDecimal? = null,
        /** The payments of one alert for several, in order; [amount] is then what is missing for all, and [payBy] the first date. */
        val payments: List<Alert> = emptyList())

    /**
     * The alerts that hold on [today]. Money is counted in riyals only. A payment is short when the payments due up
     * to its date add up to more than what is available: its own account's balance when the payment is tied to an
     * account with a known balance (payments of that account only), otherwise all accounts above zero. With no known balance nothing can be said, so
     * nothing is raised.
     */
    fun alerts(rows: List<CommitmentDashboardRow>, balances: List<AccountBalance>, today: LocalDate): List<Alert> {
        val dues = CommitmentDues.unique(rows, today).filter {
            it.amount.currency == Currency.SAR && it.dueDate != null && it.source != CommitmentDashboardSource.ACCOUNT_OVERDRAFT
        }
        val accountOf = rows.filter { it.source == CommitmentDashboardSource.SCHEDULE }.associate { it.key to it.accountKey }
        val sar = balances.filter { it.balance.currency == Currency.SAR }
        val byAccount = sar.associate { "${it.bank.id}:${it.maskedNumber}" to it.balance.amount }
        val total = sar.filter { it.balance.amount.signum() > 0 }.fold(BigDecimal.ZERO) { sum, it -> sum.add(it.balance.amount) }

        var needAll = BigDecimal.ZERO
        val needByAccount = hashMapOf<String, BigDecimal>()
        val short = buildList {
            if (sar.isEmpty()) return@buildList
            dues.filter { it.state == DueState.UPCOMING && (it.daysUntil ?: -1L) in 0L..SHORT_DAYS }
                .sortedWith(compareBy<CommitmentDue>({ it.dueDate }, { it.key }))
                .forEach { due ->
                    needAll = needAll.add(due.amount.amount)
                    val account = accountOf[due.key]?.takeIf { it in byAccount }
                    val need: BigDecimal
                    val available: BigDecimal
                    if (account != null) {
                        // The payment is taken from this account: what the other accounts hold does not pay it.
                        need = (needByAccount[account] ?: BigDecimal.ZERO).add(due.amount.amount)
                        needByAccount[account] = need
                        available = byAccount.getValue(account).max(BigDecimal.ZERO)
                    } else {
                        need = needAll
                        available = total
                    }
                    if (available < need) add(Alert("short:${due.key}:${due.dueDate}", Kind.SHORT_BALANCE, due.name, due.amount.amount,
                        due.dueDate!!, available.setScale(2, RoundingMode.HALF_EVEN)))
                }
        }
        val ask = dues.filter { it.state == DueState.OVERDUE && it.source != CommitmentDashboardSource.CREDIT_CARD }
            .filter { due -> (due.daysUntil ?: 0L) in -ASK_DAYS..-1L }
            .map { due -> Alert("ask:${due.key}:${due.dueDate}", Kind.ASK_TAKEN, due.name, due.amount.amount, due.dueDate!!) }
        // Missing from all the money he has, or from the accounts that must hold their own payments, whichever is more.
        val missing = maxOf(needAll - total, needByAccount.entries.fold(BigDecimal.ZERO) { sum, (account, need) -> sum + (need - byAccount.getValue(account).max(BigDecimal.ZERO)).max(BigDecimal.ZERO) })
        return together(short, missing, total) + ask
    }

    /** One alert for all that is short; its key changes with the payments in it, so the one on screen is replaced. */
    private fun together(short: List<Alert>, missing: BigDecimal, total: BigDecimal): List<Alert> = if (short.size < 2) short else
        listOf(Alert("short:" + short.joinToString("+") { it.key.removePrefix("short:") }, Kind.SHORT_BALANCE, "", missing.setScale(2, RoundingMode.HALF_EVEN),
            short.first().payBy, total.setScale(2, RoundingMode.HALF_EVEN), short))

    /** What to post and what to take down, given the alerts already on screen ([active]). */
    data class Change(val post: List<Alert>, val cancel: Set<String>, val active: Set<String>)

    fun change(current: List<Alert>, active: Set<String>, postNew: Boolean): Change {
        val keys = current.mapTo(linkedSetOf()) { it.key }
        val post = if (postNew) current.filter { it.key !in active } else emptyList()
        val cancel = active - keys
        return Change(post, cancel, (active - cancel) + post.map { it.key })
    }

    /** True while an alert is on screen: only then is a pass after a new message worth its cost. */
    fun hasActive(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getStringSet(ACTIVE, emptySet()).orEmpty().isNotEmpty()

    /**
     * Reads the current period and brings the notifications in step. [postNew] is false after a new message: a
     * debit that just arrived takes its alert down at once, while new alerts wait for the morning check.
     */
    suspend fun refresh(context: Context, postNew: Boolean, loadOverview: suspend (FinancialPeriod) -> DashboardOverview) {
        val today = LocalDate.now(ZoneId.systemDefault())
        val overview = loadOverview(FinancialPeriodPolicy.periodContaining(today))
        publish(context, overview.commitmentsOverview.rows + overview.nextPeriodCommitmentRows, overview.accountBalances, today, postNew)
    }

    fun publish(context: Context, rows: List<CommitmentDashboardRow>, balances: List<AccountBalance>, today: LocalDate,
        postNew: Boolean = true) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val active = prefs.getStringSet(ACTIVE, emptySet()).orEmpty().toSet()
        val change = change(alerts(rows, balances, today), active, postNew)
        val manager = NotificationManagerCompat.from(context)
        change.cancel.forEach { manager.cancel(TAG, it.hashCode()) }
        val posted = if (change.post.isEmpty() || !canPost(context)) emptySet() else post(context, manager, change.post)
        prefs.edit().putStringSet(ACTIVE, (change.active - change.post.map { it.key }.toSet()) + posted).apply()
    }

    /** Whether the phone would show an alert now: the permission, and the app's switch in the phone's settings. */
    fun canPost(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return false
        return NotificationManagerCompat.from(context).areNotificationsEnabled()
    }

    private fun post(context: Context, manager: NotificationManagerCompat, alerts: List<Alert>): Set<String> {
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, context.getString(R.string.payment_alert_channel), NotificationManager.IMPORTANCE_DEFAULT),
        )
        val posted = linkedSetOf<String>()
        for (alert in alerts) {
            val amount = "${alert.amount.setScale(2, RoundingMode.HALF_EVEN).toPlainString()} SAR"
            fun riyals(value: BigDecimal?) = "${(value ?: BigDecimal.ZERO).setScale(2, RoundingMode.HALF_EVEN).toPlainString()} SAR"
            val (title, text) = if (alert.payments.isNotEmpty()) context.getString(R.string.payment_alert_short_many_title, riyals(alert.amount), alert.payBy.toString()) to
                (alert.payments.map { context.getString(R.string.payment_alert_short_many_line, it.name, riyals(it.amount), it.payBy.toString()) } +
                    context.getString(R.string.payment_alert_short_many_held, riyals(alert.available))).joinToString("\n")
            else when (alert.kind) {
                Kind.SHORT_BALANCE -> context.getString(R.string.payment_alert_short_title) to context.getString(
                    R.string.payment_alert_short_text, alert.name, amount, alert.payBy.toString(),
                    "${(alert.available ?: BigDecimal.ZERO).setScale(2, RoundingMode.HALF_EVEN).toPlainString()} SAR")
                Kind.ASK_TAKEN -> context.getString(R.string.payment_alert_ask_title, alert.name) to context.getString(
                    R.string.payment_alert_ask_text, alert.name, amount, alert.payBy.toString())
            }
            val intent = Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            val pending = PendingIntent.getActivity(context, alert.key.hashCode(), intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            val notification = NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setContentIntent(pending)
                .setAutoCancel(true)
                .build()
            try {
                manager.notify(TAG, alert.key.hashCode(), notification)
                posted += alert.key
            } catch (_: SecurityException) {
                break
            }
        }
        return posted
    }
}
