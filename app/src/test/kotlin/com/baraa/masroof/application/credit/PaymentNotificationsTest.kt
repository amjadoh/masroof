package com.baraa.masroof.application.credit

import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.baraa.masroof.application.dashboard.AccountBalance
import com.baraa.masroof.application.dashboard.CommitmentDashboardRow
import com.baraa.masroof.application.dashboard.CommitmentDashboardSource
import com.baraa.masroof.application.dashboard.CommitmentPaymentStatus
import com.baraa.masroof.application.dashboard.CommitmentsOverviewBuilder
import com.baraa.masroof.application.dashboard.CreditFacilitiesOverview
import com.baraa.masroof.application.dashboard.LoansOverview
import com.baraa.masroof.application.dashboard.LocalizedDueNames
import com.baraa.masroof.application.dashboard.SignedMoneyAmount
import com.baraa.masroof.application.locale.AppLocaleContextFactory
import com.baraa.masroof.application.locale.AppLocalePreferences
import com.baraa.masroof.application.logging.AppLogService
import com.baraa.masroof.application.maintenance.MaintenancePreferences
import com.baraa.masroof.application.maintenance.RetiredWorkCleanup
import com.baraa.masroof.core.money.Currency
import com.baraa.masroof.core.money.Money
import com.baraa.masroof.domain.model.Bank
import com.baraa.masroof.domain.period.FinancialPeriod
import com.baraa.masroof.testsupport.CardDueCases
import com.baraa.masroof.ui.components.MasroofAmountPrivacy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.math.BigDecimal
import java.time.LocalDate
import java.time.ZoneId

/**
 * Regression: one payment had up to four notifications, each beside the others. Everything here is read from what is on
 * the screen, morning after morning. Invented payments.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "ar")
class PaymentNotificationsTest {
    /** In the language of the app, as the application itself is. */
    private val app: Context = AppLocaleContextFactory.wrap(ApplicationProvider.getApplicationContext<Application>(), "ar")
    private val manager = app.getSystemService(NotificationManager::class.java)
    private val due = LocalDate.parse("2026-12-27")
    private val cases = CardDueCases(due.minusDays(8))

    /* ---------- What runs ---------- */

    private fun check(today: LocalDate, rows: List<CommitmentDashboardRow>, cards: CreditFacilitiesOverview?, held: String, days: Int?, postNew: Boolean) =
        if (days == null) CommitmentPaymentAlerts.clear(app)
        else CommitmentPaymentAlerts.publish(app, cards?.facilities.orEmpty(), rows + cards?.let(::rows).orEmpty(), listOf(balance(held, today)), today, days, postNew)

    /** The check of every morning. [days] is the owner's own number, null when he turned his reminders off. */
    private fun morning(today: LocalDate, rows: List<CommitmentDashboardRow> = emptyList(), cards: CreditFacilitiesOverview? = null, held: String = "99999", days: Int? = 3) =
        check(today, rows, cards, held, days, postNew = true)

    /** What runs after a new message of a bank. */
    private fun message(today: LocalDate, rows: List<CommitmentDashboardRow> = emptyList(), cards: CreditFacilitiesOverview? = null, held: String = "99999") =
        check(today, rows, cards, held, days = 3, postNew = false)

    private fun row(name: String, day: LocalDate = due, amount: String = "1500", source: CommitmentDashboardSource = CommitmentDashboardSource.USER) =
        CommitmentDashboardRow("key-$name", source, name, Money.of(amount, Currency.SAR), day, CommitmentPaymentStatus.UNPAID,
            loanKey = "BANK_A:AUTO".takeIf { source == CommitmentDashboardSource.LOAN })

    private fun paid(row: CommitmentDashboardRow) = row.copy(status = CommitmentPaymentStatus.PAID)

    private fun rows(cards: CreditFacilitiesOverview) = CommitmentsOverviewBuilder.build(
        salaryPeriod = FinancialPeriod(due.minusDays(40), due.plusDays(40)), commitments = emptyList(), creditFacilities = cards,
        loansOverview = LoansOverview(emptyList(), null, Currency.SAR), transactions = emptyList(), primaryCurrency = Currency.SAR,
        sarEquivalents = emptyMap(), zoneId = ZoneId.of("Asia/Riyadh"), names = LocalizedDueNames { app }).rows

    private fun balance(amount: String, today: LocalDate) = AccountBalance(Bank("BANK_A"), "1111", SignedMoneyAmount(BigDecimal(amount).setScale(2), Currency.SAR),
        today.minusDays(1), SignedMoneyAmount(BigDecimal("0.00"), Currency.SAR))

    /** As on a phone where nothing was told yet. */
    private fun forget() {
        manager.cancelAll()
        for (memory in listOf("commitment_payment_alerts", "commitment_due_reminders", "card_due_reminders"))
            app.getSharedPreferences(memory, Context.MODE_PRIVATE).edit().clear().commit()
    }

    /* ---------- What is on the screen ---------- */

    private data class Shown(val tag: String?, val id: Int, val title: String, val lines: List<String>, val silent: Boolean) {
        fun line(about: String): String = lines.single { about in it }
    }

    private fun screen(): List<Shown> = manager.activeNotifications.map {
        val extras = it.notification.extras
        Shown(it.tag, it.id, extras.getCharSequence(Notification.EXTRA_TITLE).toString(), extras.getCharSequence(Notification.EXTRA_BIG_TEXT).toString().lines(),
            silent = it.notification.flags and Notification.FLAG_ONLY_ALERT_ONCE != 0)
    }

    private fun only(): Shown = screen().also { assertEquals(it.joinToString("\n"), 1, it.size) }.single()

    private fun assertNothing() = assertEquals(emptyList<Shown>(), screen())

    /* ---------- One payment ---------- */

    @Test fun anInstallmentKeepsOneNotificationFromItsFirstAlertToItsDebit() {
        val loan = row("قسط السيارة", source = CommitmentDashboardSource.LOAN)
        val seen = listOf(5L, 3L, 0L, -1L, -3L).associateWith { before -> morning(due.minusDays(before), listOf(loan), held = "1000"); only() }

        assertEquals("one tag and one number all along", 1, seen.values.distinctBy { it.tag to it.id }.size)
        for (before in listOf(5L, 3L, 0L)) assertEquals("الرصيد ما يكفي لدفعة قريبة", seen.getValue(before).title)
        assertTrue(seen.toString(), "موعدها" in seen.getValue(5).line("قسط السيارة"))
        assertTrue(seen.toString(), "باقي على موعده 3 أيام" in seen.getValue(3).line("قسط السيارة"))
        assertTrue(seen.toString(), "موعده اليوم" in seen.getValue(0).line("قسط السيارة"))
        // The bank's message can take a day or two: it is not asked about yet, and it did not go as if it were paid.
        assertTrue(seen.toString(), "كان موعدها" in seen.getValue(-1).line("قسط السيارة") && seen.getValue(-1).silent)
        assertEquals("انخصمت دفعة قسط السيارة؟", seen.getValue(-3).title)

        message(due.plusDays(3), listOf(paid(loan)))
        assertNothing()
    }

    @Test fun aCardStatementKeepsOneNotificationUntilItIsPaid() {
        val statement = cases.cards("700", owed = "700")
        val seen = listOf(5L, 3L, 1L, 0L, -1L).associateWith { before -> morning(due.minusDays(before), cards = statement, held = "100"); only() }

        assertEquals("one tag and one number all along", 1, seen.values.distinctBy { it.tag to it.id }.size)
        assertTrue(seen.toString(), "بطاقة ساب •• 4321" in seen.getValue(5).lines.first())
        assertTrue(seen.toString(), "آخر يوم لسداد كشف البطاقة 4321 بعد 3 أيام" in seen.getValue(3).lines.first())
        assertTrue(seen.toString(), "آخر يوم لسداد كشف البطاقة 4321 بكرة" in seen.getValue(1).lines.first())
        assertTrue(seen.toString(), "اليوم آخر يوم لسداد كشف البطاقة 4321" in seen.getValue(0).lines.first())
        assertTrue(seen.toString(), "كان موعدها" in seen.getValue(-1).line("بطاقة ساب •• 4321"))

        message(due.plusDays(1), cards = cases.cards("700", paidSince = "700", owed = "0"))
        assertNothing()
    }

    @Test fun oneDayLessIsWrittenInItsPlaceWithoutASoundAndWhatHeSwipedAwayWaitsForNews() {
        val gym = listOf(row("النادي"))
        morning(due.minusDays(3), gym)
        assertFalse("the first one is heard", only().silent)
        morning(due.minusDays(2), gym)
        assertTrue(only().toString(), "باقي على موعده يومين" in only().line("النادي") && only().silent)

        manager.cancel(only().tag, only().id)
        morning(due.minusDays(1), gym)
        assertNothing()
        morning(due, gym)
        assertTrue(only().toString(), "موعده اليوم" in only().line("النادي") && !only().silent)
    }

    /** The page a tap on what is on the screen opens. */
    private fun page(): String? = shadowOf(manager.activeNotifications.single().notification.contentIntent).savedIntent.getStringExtra(CommitmentPaymentAlerts.EXTRA_PAGE)

    /** Regression: a card's alert opened the commitments when it was about the balance or a day that passed, not its reminder. */
    @Test fun whateverItSaysAboutACardATapOpensTheCards() {
        val statement = cases.cards("700", owed = "700")
        morning(due.minusDays(5), cards = statement, held = "100")
        assertEquals("the balance does not cover it: ${only()}", CommitmentPaymentAlerts.PAGE_CARDS, page())
        morning(due.minusDays(1), cards = statement)
        assertEquals("its reminder: ${only()}", CommitmentPaymentAlerts.PAGE_CARDS, page())
        morning(due.plusDays(1), cards = statement)
        assertTrue(only().toString(), "كان موعدها" in only().lines.single())
        assertEquals("its day passed", CommitmentPaymentAlerts.PAGE_CARDS, page())

        forget()
        morning(due.minusDays(1), listOf(row("النادي")), statement)
        assertEquals("a card and a commitment: ${only()}", CommitmentPaymentAlerts.PAGE_OWED, page())
    }

    /* ---------- Several ---------- */

    @Test fun severalInOneMorningAreOneNotificationAndTheOneTheBalanceDoesNotCoverSaysSoInItsLine() {
        val rows = listOf(row("الإيجار", due, "3000"), row("النادي", due.plusDays(2), "250"))
        // 3,800 covers the rent and the statement of the day, not the club two days later.
        morning(due.minusDays(1), rows, cases.cards("700", owed = "700"), held = "3800")
        val shown = only()
        assertEquals("مواعيد سداد قريبة: 3", shown.title)
        assertEquals(shown.toString(), listOf("الإيجار", "البطاقة 4321", "النادي", "المتوفر في حساباتك"),
            shown.lines.map { line -> listOf("الإيجار", "البطاقة 4321", "النادي", "المتوفر في حساباتك").single { it in line } })
        assertEquals(shown.toString(), listOf(shown.line("النادي")), shown.lines.filter { "الرصيد ما يكفي" in it })
    }

    @Test fun whatIsMissingForAllOfThemIsStillOneSumInTheTitle() {
        morning(due.minusDays(1), listOf(row("الإيجار", due, "3000"), row("النادي", due.plusDays(2), "250")), held = "2000")
        assertTrue(only().toString(), only().title.startsWith("ينقصك 1") && "250" in only().title)
        assertTrue("the title says it for every line", only().lines.none { "الرصيد ما يكفي" in it })
    }

    @Test fun aDebitTakesItsOwnLineAndWhatIsNewWaitsForTheMorning() {
        val rent = row("الإيجار")
        val gym = row("النادي")
        val water = row("المويه", due.plusDays(1))
        morning(due, listOf(rent, gym))
        assertEquals(2, only().lines.size)

        message(due, listOf(paid(rent), gym, water))
        assertTrue(only().toString(), only().lines.size == 1 && "النادي" in only().lines.single() && only().silent)
        message(due, listOf(paid(rent), paid(gym), water))
        assertNothing()

        morning(due.plusDays(1), listOf(paid(rent), paid(gym), water))
        assertTrue(only().toString(), "المويه" in only().lines.single() && !only().silent)
    }

    /* ---------- His switch, and his number of days ---------- */

    /** How many days before [day] something is told, from two weeks before it, when he swipes it away each time. */
    private fun heard(days: Int?, rows: List<CommitmentDashboardRow> = emptyList(), cards: CreditFacilitiesOverview? = null, day: LocalDate = due): List<Long> {
        forget()
        return (14L downTo 0L).filter { before ->
            morning(day.minusDays(before), rows, cards, days = days)
            screen().isNotEmpty().also { manager.cancelAll() }
        }
    }

    @Test fun heIsRemindedHisOwnNumberOfDaysBeforeAndAlwaysOnTheDay() {
        val gym = listOf(row("النادي"))
        val statement = cases.cards("700", owed = "700")
        for (days in listOf(3, 7, 1)) {
            assertEquals("a commitment, $days", listOf(days.toLong(), 0L), heard(days, gym))
            assertEquals("the bank's statement, $days", listOf(days.toLong(), 0L), heard(days, cards = statement))
        }
        // Not a date to be reminded of early: it is what the running statement will ask for if it is not paid before.
        val afterTheStatement = cases.cards("700", paidSince = "700", boughtAfter = "200", owed = "200")
        assertEquals("what was bought after the statement", listOf(1L), heard(7, cards = afterTheStatement, day = cases.closingDay))
    }

    @Test fun turnedOffNothingAboutPaymentsIsToldAndWhatIsOnTheScreenGoes() {
        // Not the same amount: his own entry of a loan's amount, days apart, is the same debt written twice.
        val rows = listOf(row("قسط السيارة", source = CommitmentDashboardSource.LOAN), row("النادي", due.minusDays(1), "250"))
        val statement = cases.cards("700", owed = "700")
        assertEquals(emptyList<Long>(), heard(days = null, rows, statement))

        morning(due, rows, statement, held = "100")
        assertEquals(3, only().lines.count { "المتوفر" !in it })
        morning(due, rows, statement, held = "100", days = null)
        assertNothing()
        // Turned on again: it is told like the first time.
        morning(due, rows, statement, held = "100")
        assertFalse(only().silent)
    }

    /* ---------- Its words ---------- */

    /** The title and the lines as he reads them. */
    private fun said(today: LocalDate, rows: List<CommitmentDashboardRow> = emptyList(), cards: CreditFacilitiesOverview? = null, held: String = "99999"): String {
        forget()
        morning(today, rows, cards, held)
        return screen().joinToString("\n") { (listOf(it.title) + it.lines).joinToString("\n") }
    }

    @Test fun everyAmountAndDayIsWrittenAsTheScreensWriteIt() {
        val loan = listOf(row("قسط السيارة", source = CommitmentDashboardSource.LOAN))
        val statement = cases.cards("1500", owed = "1500")
        val afterTheStatement = cases.cards("700", paidSince = "700", boughtAfter = "1500", owed = "1500")
        val texts = listOf(
            said(due.minusDays(5), loan, held = "1000") to """
                الرصيد ما يكفي لدفعة قريبة
                قسط السيارة: 1,500 ر.س موعدها 27 ديسمبر.
                المتوفر في حساباتك 1,000 ر.س.""",
            said(due.minusDays(5), loan + row("الإيجار", due.minusDays(1), "2250.50"), held = "1000") to """
                ينقصك 2,750.50 ر.س لدفعات أولها 26 ديسمبر
                الإيجار: 2,250.50 ر.س موعدها 26 ديسمبر.
                قسط السيارة: 1,500 ر.س موعدها 27 ديسمبر.
                المتوفر في حساباتك 1,000 ر.س.""",
            said(due.minusDays(3), loan) to """
                موعد سداد قريب
                قسط السيارة: باقي على موعده 3 أيام، المبلغ 1,500 ر.س.""",
            said(due, loan) to """
                موعد سداد قريب
                قسط السيارة: موعده اليوم، المبلغ 1,500 ر.س.""",
            said(due.plusDays(3), loan) to """
                انخصمت دفعة قسط السيارة؟
                قسط السيارة: 1,500 ر.س كان موعدها 27 ديسمبر وما وصلت رسالة خصمها. لو انخصمت، افتح الالتزامات واختر «دفعت القسط» من النقاط الثلاث.""",
            said(due.minusDays(3), cards = statement) to """
                سداد البطاقة الائتمانية
                آخر يوم لسداد كشف البطاقة 4321 بعد 3 أيام. سدّد 1,500 ر.س.""",
            said(due, cards = statement) to """
                سداد البطاقة الائتمانية
                اليوم آخر يوم لسداد كشف البطاقة 4321. سدّد 1,500 ر.س.""",
            said(cases.closingDay.minusDays(1), cards = afterTheStatement) to """
                سداد البطاقة الائتمانية
                كشف البطاقة 4321 ينقفل بكرة. سدّد 1,500 ر.س اليوم.""",
        )
        assertEquals(texts.joinToString("\n\n") { it.second.trimIndent().trim() }, texts.joinToString("\n\n") { it.first })
    }

    @Test fun itSpeaksTheLanguageOfTheAppAndTheEyeButtonIsForTheScreens() {
        app.getSharedPreferences(AppLocalePreferences.PREFS_NAME, Context.MODE_PRIVATE).edit().putString(AppLocalePreferences.KEY_LANGUAGE_TAG, "en").commit()
        MasroofAmountPrivacy.hidden = true
        try {
            assertEquals("Balance does not cover an upcoming payment\nCar: 1,500 SAR is due on 27 Dec.\nYour accounts hold 1,000 SAR.", said(due.minusDays(5), listOf(row("Car")), held = "1000"))
            assertEquals("Credit card payment\nThe statement of card 4321 is due tomorrow. Pay 1,500 SAR.", said(due.minusDays(1), cards = cases.cards("1500", owed = "1500")))
        } finally {
            MasroofAmountPrivacy.hidden = false
        }
    }

    /* ---------- The phone ---------- */

    @Test fun whatThePhoneDidNotShowIsToldOnceItCan() {
        val gym = listOf(row("النادي"))
        shadowOf(manager).setNotificationsEnabled(false)
        morning(due.minusDays(3), gym)
        shadowOf(manager).setNotificationsEnabled(true)
        morning(due.minusDays(2), gym)
        assertTrue(only().toString(), "النادي" in only().lines.single() && !only().silent)
    }

    @Test fun whatTheOlderVersionLeftOnThePhoneGoesOnce() {
        val old = listOf("masroof-card-due" to "masroof_card_due", "masroof-commitment-due" to "masroof_commitment_due", "masroof-payment-alert" to "masroof_payment_alerts")
        fun leave() = old.forEach { (tag, channel) ->
            manager.createNotificationChannel(NotificationChannel(channel, channel, NotificationManager.IMPORTANCE_DEFAULT))
            manager.notify(tag, 77, Notification.Builder(app, channel).setSmallIcon(android.R.drawable.ic_dialog_info).build())
        }
        app.getSharedPreferences(MaintenancePreferences.PREFS_NAME, Context.MODE_PRIVATE).edit().putBoolean("retired_lab_work_v1", true).commit()
        fun start() = RetiredWorkCleanup.schedule(app, CoroutineScope(Dispatchers.Unconfined), AppLogService(app))
        leave()
        start()
        assertEquals("nothing old beside the new one", 0, manager.activeNotifications.size)
        assertEquals(listOf("masroof_payment_alerts"), manager.notificationChannels.map { it.id })

        morning(due, listOf(row("النادي")))
        start()
        assertTrue("the new one is not touched by the next start", "النادي" in only().lines.single())
    }
}
