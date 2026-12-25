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
import com.baraa.masroof.application.dashboard.CreditFacilityOverview
import com.baraa.masroof.application.dashboard.DashboardOverview
import com.baraa.masroof.application.dashboard.DueState
import com.baraa.masroof.application.locale.AppDigits
import com.baraa.masroof.application.locale.AppLocale
import com.baraa.masroof.application.locale.AppLocaleBootstrap
import com.baraa.masroof.application.locale.AppLocaleContextFactory
import com.baraa.masroof.core.money.Currency
import com.baraa.masroof.domain.period.FinancialPeriod
import com.baraa.masroof.domain.period.FinancialPeriodPolicy
import com.baraa.masroof.ui.components.MasroofMoneyDisplay
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/**
 * The one notification about payments, each payment in one line of it:
 * - its reminder, before its date and on the day ([CommitmentDueReminders], [CardDueReminders]);
 * - in the [SHORT_DAYS] days before its date, that the money in the accounts does not cover it; several such payments make
 *   one alert that says what is missing for all of them;
 * - "was it taken?" in the [ASK_DAYS] days after its date, when no debit message arrived.
 *
 * Each of these is told once, with a sound. Whatever else changes is written in its place without one: a day less to go, or
 * a date that passed. A line goes as soon as its debit is recorded (the row is paid), and the notification with the last one.
 * How early he is reminded is the owner's own number of days, and with his reminders turned off nothing of this is told.
 */
object CommitmentPaymentAlerts {
    const val SHORT_DAYS = 5L
    const val ASK_DAYS = 10L
    private const val CHANNEL = "masroof_payment_alerts"
    private const val TAG = "masroof-payment-alert"
    private const val ID = 1
    private const val PREFS = "commitment_payment_alerts"
    private const val ACTIVE = "active"

    /** The page a tap on the notification opens: the cards when every line is about a card, else what is owed. */
    const val EXTRA_PAGE = "payment_page"
    const val PAGE_CARDS = "cards"
    const val PAGE_OWED = "owed"

    /** In the order they speak for a payment that has more than one. */
    enum class Kind { DUE, CARD_STATEMENT, CARD_CLOSES, ASK_TAKEN, LATE, SHORT_BALANCE }

    data class Alert(val key: String, val kind: Kind,
        /** Of the payment; of a card's own reminder, the card's last digits. */
        val name: String,
        val amount: BigDecimal, val payBy: LocalDate,
        /** For [Kind.SHORT_BALANCE]: what the accounts hold against this payment and the ones before it. */
        val available: BigDecimal? = null,
        /** The payments of one alert for several, in order; [amount] is then what is missing for all, and [payBy] the first date. */
        val payments: List<Alert> = emptyList(),
        val currency: String = Currency.SAR.name) {
        /** Which payment it is about: [key] without what it says about it. */
        val payment: String get() = paymentOf(key)
    }

    private fun paymentOf(key: String): String = key.substringAfter(':')

    /** The page for a notification about [payments] ([Alert.payment]), whatever it says about each of them. */
    internal fun pageOf(payments: List<String>): String =
        if (payments.isNotEmpty() && payments.all { it.startsWith(CreditFacilityOverview.DUE_PREFIX) }) PAGE_CARDS else PAGE_OWED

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

    /** The day's reminders, told before the date and again on it; what a card bought after its statement is told once. */
    private fun reminders(facilities: List<CreditFacilityOverview>, rows: List<CommitmentDashboardRow>, today: LocalDate, daysBefore: Int): List<Alert> {
        fun stage(payBy: LocalDate) = if (payBy == today) "day" else "soon"
        return CommitmentDueReminders.due(rows, today, daysBefore).map {
            Alert("${stage(it.payBy)}:${it.key.substringBeforeLast(':')}", Kind.DUE, it.name, it.amount, it.payBy, currency = it.currency)
        } + CardDueReminders.due(facilities, today, daysBefore).map {
            if (it.statement) Alert("${stage(it.payBy)}:${it.key}", Kind.CARD_STATEMENT, it.last4, it.amount, it.payBy, currency = it.currency)
            else Alert("closes:${it.key}", Kind.CARD_CLOSES, it.last4, it.amount, it.payBy, currency = it.currency)
        }
    }

    /** Payments not recorded after their date: a line already on the screen stays, and only says that the day has passed. */
    private fun late(rows: List<CommitmentDashboardRow>, today: LocalDate): List<Alert> = CommitmentDues.unique(rows, today)
        .filter { it.source != CommitmentDashboardSource.ACCOUNT_OVERDRAFT && (it.daysUntil ?: 0L) in -ASK_DAYS..-1L }
        .map { Alert("late:${it.key}:${it.dueDate}", Kind.LATE, it.name, it.amount.amount, it.dueDate!!, currency = it.amount.currency.name) }

    /** What to post and what to take down, given the alerts already told ([active]). */
    data class Change(val post: List<Alert>, val cancel: Set<String>, val active: Set<String>)

    fun change(current: List<Alert>, active: Set<String>, postNew: Boolean): Change {
        val keys = current.mapTo(linkedSetOf()) { it.key }
        val post = if (postNew) current.filter { it.key !in active } else emptyList()
        val cancel = active - keys
        return Change(post, cancel, (active - cancel) + post.map { it.key })
    }

    /** True while the notification is on the screen: only then is a pass after a new message worth its cost. */
    fun hasActive(context: Context): Boolean =
        context.getSystemService(NotificationManager::class.java).activeNotifications.any { it.tag == TAG }

    /** The owner turned his reminders off: what is on the screen goes, and nothing counts as told. */
    fun clear(context: Context) {
        NotificationManagerCompat.from(context).cancel(TAG, ID)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().apply()
    }

    /**
     * Reads the current period and brings the notification in step. [postNew] is false after a new message: a debit that
     * just arrived takes its line away at once, while anything new to tell waits for the morning check. [daysBefore] is
     * the owner's own number of days, null when he turned his reminders off.
     */
    suspend fun refresh(context: Context, daysBefore: Int?, postNew: Boolean, loadOverview: suspend (FinancialPeriod) -> DashboardOverview) {
        if (daysBefore == null) return clear(context)
        val today = LocalDate.now(ZoneId.systemDefault())
        // The coming days may reach into the next salary period: its commitments come with the current one.
        val overview = loadOverview(FinancialPeriodPolicy.periodContaining(today))
        publish(context, overview.creditFacilities.facilities, overview.commitmentsOverview.rows + overview.nextPeriodCommitmentRows,
            overview.accountBalances, today, daysBefore, postNew)
    }

    fun publish(context: Context, facilities: List<CreditFacilityOverview>, rows: List<CommitmentDashboardRow>, balances: List<AccountBalance>,
        today: LocalDate, daysBefore: Int, postNew: Boolean = true) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val active = prefs.getStringSet(ACTIVE, emptySet()).orEmpty().toSet()
        val before = active.mapTo(hashSetOf(), ::paymentOf)
        val late = late(rows, today).filter { it.payment in before }
        val alerts = alerts(rows, balances, today)
        val current = alerts.flatMap { it.payments.ifEmpty { listOf(it) } } + reminders(facilities, rows, today, daysBefore) + late
        val change = change(current, active + late.map { it.key }, postNew && canPost(context))
        val told = change.active.mapTo(hashSetOf(), ::paymentOf)
        val lines = current.filter { it.payment in told }.groupBy { it.payment }.values.map(::Line)
            .sortedWith(compareBy<Line>({ it.said.payBy < today }, { it.said.payBy }))
        if (lines.isEmpty()) NotificationManagerCompat.from(context).cancel(TAG, ID)
        else if (change.post.isNotEmpty() || hasActive(context)) {
            val together = alerts.firstOrNull { it.payments.isNotEmpty() }?.takeIf { all -> all.payments.all { it.payment in told } }
            // Not shown, so it was not told: the next morning tries again.
            if (!show(context, lines, together, today, news = change.post.isNotEmpty())) return
        }
        prefs.edit().putStringSet(ACTIVE, change.active).apply()
    }

    /** One payment on the screen: the alert its line is written from, and the one that says the money does not cover it. */
    private class Line(alerts: List<Alert>) {
        val said: Alert = alerts.minBy { it.kind }
        val short: Alert? = alerts.firstOrNull { it.kind == Kind.SHORT_BALANCE }
    }

    /** Whether the phone would show an alert now: the permission, and the switches of the app and of its payments in the phone's settings. */
    fun canPost(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return false
        val manager = context.getSystemService(NotificationManager::class.java)
        return manager.areNotificationsEnabled() && manager.getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE
    }

    /** [together] is the one alert for all that is short, when all of it is in [lines]. [news] makes the sound. */
    private fun show(context: Context, lines: List<Line>, together: Alert?, today: LocalDate, news: Boolean): Boolean {
        // In the language of the app, and amounts and days as its screens write them.
        val language = AppLocaleBootstrap.readStoredLanguageTag(context)
        val words = AppLocaleContextFactory.wrap(context, language).resources
        // The eye button is for the screens: a reminder that does not say how much reminds of nothing.
        fun money(amount: BigDecimal?, currency: String = Currency.SAR.name) = MasroofMoneyDisplay.format(amount ?: BigDecimal.ZERO, currency, language, hidden = false)
        fun day(date: LocalDate) = AppLocale.date(date, language)
        fun text(line: Line): String = with(line.said) {
            val left = ChronoUnit.DAYS.between(today, payBy).toInt()
            val sum = money(amount, currency)
            val text = when (kind) {
                Kind.DUE -> if (left == 0) words.getString(R.string.commitment_reminder_today, name, sum)
                    else words.getQuantityString(R.plurals.commitment_reminder_soon, left, name, sum, left)
                Kind.CARD_STATEMENT -> if (left == 0) words.getString(R.string.cc_reminder_statement_today, sum, name)
                    else words.getQuantityString(R.plurals.cc_reminder_statement_soon, left, sum, name, left)
                Kind.CARD_CLOSES -> words.getString(if (left == 0) R.string.cc_reminder_today else R.string.cc_reminder_tomorrow, sum, name)
                // What he typed in himself has no «paid» of its own to choose: only a message, a new amount or stopping it.
                Kind.ASK_TAKEN -> words.getString(if (payment.startsWith("user:")) R.string.payment_alert_ask_own_text else R.string.payment_alert_ask_text, name, sum, day(payBy))
                Kind.LATE -> words.getString(R.string.payment_alert_late_line, name, sum, day(payBy))
                Kind.SHORT_BALANCE -> words.getString(R.string.payment_alert_short_line, name, sum, day(payBy))
            }
            // Where every line is short the title says it for all of them.
            if (line.short != null && lines.any { it.short == null }) "$text ${words.getString(R.string.payment_alert_short_note)}" else text
        }
        val title = when {
            together != null -> words.getString(R.string.payment_alert_short_many_title, money(together.amount), day(together.payBy))
            lines.all { it.short != null } -> words.getString(R.string.payment_alert_short_title)
            lines.size > 1 -> if (lines.last().said.payBy < today) words.getString(R.string.home_upcoming_title) else words.getString(R.string.commitment_reminder_many, lines.size)
            else -> with(lines.single().said) {
                when (kind) {
                    Kind.ASK_TAKEN -> words.getString(R.string.payment_alert_ask_title, name)
                    Kind.CARD_STATEMENT, Kind.CARD_CLOSES -> words.getString(R.string.cc_reminder_title)
                    Kind.LATE -> words.getString(R.string.home_upcoming_title)
                    Kind.DUE, Kind.SHORT_BALANCE -> words.getString(R.string.commitment_reminder_title)
                }
            }
        }
        val held = (together ?: lines.firstNotNullOfOrNull { it.short })?.let { words.getString(R.string.payment_alert_short_held, money(it.available)) }
        val texts = (lines.map(::text) + listOfNotNull(held)).map(AppDigits::display)
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, words.getString(R.string.payment_alert_channel), NotificationManager.IMPORTANCE_DEFAULT),
        )
        val intent = Intent(context, MainActivity::class.java)
            .putExtra(EXTRA_PAGE, pageOf(lines.map { it.said.payment }))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_masroof)
            .setContentTitle(AppDigits.display(title))
            .setContentText(texts.first())
            .setStyle(NotificationCompat.BigTextStyle().bigText(texts.joinToString("\n")))
            .setContentIntent(PendingIntent.getActivity(context, TAG.hashCode(), intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
            .setOnlyAlertOnce(!news)
            .setAutoCancel(true)
            .build()
        return try {
            NotificationManagerCompat.from(context).notify(TAG, ID, notification)
            true
        } catch (_: SecurityException) {
            false
        }
    }
}
