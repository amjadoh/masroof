package com.baraa.masroof.application.dashboard

import com.baraa.masroof.core.money.Currency
import com.baraa.masroof.core.money.Money
import com.baraa.masroof.domain.model.Bank
import com.baraa.masroof.domain.model.LoanType
import com.baraa.masroof.domain.period.FinancialPeriod
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** Invented banks, accounts and amounts. */
class MoneyAtAGlanceTest {
    private val today = LocalDate.parse("2026-11-10")
    private fun signed(v: String, c: Currency = Currency.SAR) = SignedMoneyAmount(BigDecimal(v).setScale(2), c)
    private fun balance(bank: String, last4: String, opening: String, moved: String, c: Currency = Currency.SAR) =
        AccountBalance(Bank(bank), last4, signed(opening, c), today.minusDays(30), signed(moved, c))
    private fun row(key: String, date: LocalDate?, status: CommitmentPaymentStatus = CommitmentPaymentStatus.UNPAID,
        source: CommitmentDashboardSource = CommitmentDashboardSource.USER, amount: String = "100") =
        CommitmentDashboardRow(key, source, key, Money.of(amount, Currency.SAR), date, status)

    private val monthEnd = LocalDate.parse("2026-11-26")

    @Test fun cashAddsOnlyAccountsAboveZeroAndAnOverdrawnAccountIsOwedOnce() {
        val balances = listOf(balance("BANK_A", "1111", "3000", "0"), balance("BANK_B", "3333", "200", "-1700"),
            balance("BANK_A", "2222", "500", "-120.50"), balance("BANK_C", "4444", "500", "0", Currency.USD))
        val overdraft = CommitmentsOverviewBuilder.buildOverdraftRows(balances, Currency.SAR)
        val glance = MoneyAtAGlance.from(balances, owned = listOf(Bank("BANK_A") to "1111", Bank("BANK_B") to "5555",
            Bank("BANK_D") to "6666"), month = null, commitments = overdraft, today = today, monthEnd = monthEnd)
        // 3000 + 379.50; the -1500 account is not subtracted.
        assertEquals(Money.of("3379.50", Currency.SAR), glance.cashTotal)
        assertEquals(Money.of("0", Currency.SAR), glance.banks.single { it.bank.id == "BANK_B" }.total)
        assertTrue(glance.banks.single { it.bank.id == "BANK_B" }.accounts.single().overdrawn)
        // Below zero is doubtful; a fresh positive reference is not.
        assertTrue(glance.banks.single { it.bank.id == "BANK_B" }.accounts.single().doubtful)
        assertTrue(glance.banks.single { it.bank.id == "BANK_A" }.accounts.none { it.doubtful })
        assertEquals(Money.of("3379.50", Currency.SAR), glance.banks.first().total)
        assertEquals(listOf("5555"), glance.banks.single { it.bank.id == "BANK_B" }.accountsWithoutBalance)
        assertNull(glance.banks.single { it.bank.id == "BANK_C" }.total)
        assertEquals(listOf("6666"), glance.banks.single { it.bank.id == "BANK_D" }.accountsWithoutBalance)
        // The shortfall shows once, as overdue, and is owed this month.
        val owed = glance.upcoming.single()
        assertEquals(DueState.OVERDUE, owed.state)
        assertEquals(Money.of("1500", Currency.SAR), owed.amount)
        assertEquals(Money.of("1500", Currency.SAR), glance.owedThisMonth)
    }

    /** Regression: money whose message was not read completely used to be missing from spending and the balance. */
    @Test fun doubtfulMovementsEnterTheMonthAndTheBalanceOfTheirAccount() {
        val zone = ZoneId.of("Asia/Riyadh")
        fun doubt(id: String, amount: String, incoming: Boolean, day: String, bank: String?, last4: String? = null) =
            DoubtfulMovement(id, Money.of(amount, Currency.SAR), incoming, LocalDate.parse(day).atTime(12, 0).atZone(zone).toInstant(), bank, last4)
        val movements = listOf(doubt("a", "180.25", false, "2026-11-03", "BANK_A", "1111"), doubt("b", "50", true, "2026-11-04", "BANK_B"),
            // Before the reference balance: the balance already holds it. Last month: not this month's spending.
            doubt("c", "999", false, "2026-10-01", "BANK_B"),
            // Two accounts in the bank and none named: it moves no balance but still counts in the month.
            doubt("d", "20", false, "2026-11-05", "BANK_A"),
            // A deposit from his own card: the balance moves, the month's income does not.
            doubt("e", "400", true, "2026-11-06", "BANK_B").copy(ownMove = true),
            // Bought with a credit card: spent this month, and no account of the bank paid it.
            doubt("f", "75", false, "2026-11-07", "BANK_B").copy(offAccount = true))
        val month = DoubtfulMovements.addTo(MonthFlow(Money.of("1000", Currency.SAR), Money.of("400", Currency.SAR)), movements,
            LocalDate.parse("2026-10-27"), LocalDate.parse("2026-11-27"), zone)
        assertEquals(Money.of("1050", Currency.SAR), month.inflow)
        assertEquals(Money.of("675.25", Currency.SAR), month.outflow)

        // Given back: it lowers what was spent, and is no income.
        val given = DoubtfulMovements.addTo(MonthFlow(Money.of("1000", Currency.SAR), Money.of("400", Currency.SAR)),
            movements + doubt("g", "35", true, "2026-11-08", "BANK_A").copy(returned = true), LocalDate.parse("2026-10-27"), LocalDate.parse("2026-11-27"), zone)
        assertEquals(month.inflow, given.inflow)
        assertEquals(Money.of("640.25", Currency.SAR), given.outflow)

        val balances = listOf(balance("BANK_A", "1111", "3000", "0"), balance("BANK_A", "2222", "500", "0"), balance("BANK_B", "3333", "200", "0"))
        val starts = balances.associate { "${it.bank.id}:${it.maskedNumber}" to today.minusDays(30).atStartOfDay(zone).toInstant() }
        val moved = DoubtfulMovements.applyTo(balances, starts, movements)
        assertEquals(signed("2819.75"), moved.single { it.maskedNumber == "1111" }.balance)
        assertEquals(signed("500.00"), moved.single { it.maskedNumber == "2222" }.balance)
        assertEquals(signed("650.00"), moved.single { it.maskedNumber == "3333" }.balance)
        val glance = MoneyAtAGlance.from(moved, emptyList(), month, emptyList(), today, monthEnd)
        assertEquals(Money.of("3969.75", Currency.SAR), glance.cashTotal)
        // The accounts that carry doubtful money are marked; the untouched one is not.
        assertEquals(mapOf("1111" to true, "2222" to false, "3333" to true),
            glance.banks.flatMap { it.accounts }.associate { it.maskedNumber to it.doubtful })
        assertEquals(Money.of("1724.25", Currency.SAR), DoubtfulMovements.total(movements))
        assertNull(DoubtfulMovements.total(emptyList()))
    }

    /** Regression: "due in the next 30 days" stopped at the end of the salary period. */
    @Test fun theUpcomingWindowReachesIntoTheNextPeriod() {
        val period = FinancialPeriod(LocalDate.parse("2026-10-27"), LocalDate.parse("2026-11-27"))
        val next = com.baraa.masroof.domain.period.FinancialPeriodPolicy.next(period)
        assertEquals(period.endDateExclusive, next.startDate)
        // 10 Nov + 30 days is 10 Dec, inside the next period: it is loaded too. A past period loads nothing extra.
        assertEquals(next, DashboardService.aheadPeriod(period, today))
        assertNull(DashboardService.aheadPeriod(FinancialPeriod(LocalDate.parse("2026-09-27"), LocalDate.parse("2026-10-27")), today))
        // The window still inside this period needs no second load.
        assertNull(DashboardService.aheadPeriod(period, LocalDate.parse("2026-10-27")))
        val glance = MoneyAtAGlance.from(emptyList(), emptyList(), null, listOf(
            row("this-period", today.plusDays(5)), row("next-period", LocalDate.parse("2026-12-05")),
            row("too-far", LocalDate.parse("2026-12-20")),
            // The same row read from both periods counts once.
            row("this-period", today.plusDays(5))), today, monthEnd)
        assertEquals(listOf("this-period", "next-period"), glance.dueWithin().map { it.key })
        assertEquals(Money.of("100", Currency.SAR), glance.owedThisMonth)
    }

    /** Regression: the day a balance was entered was shown as if it were the last update, with a warning after 90 days. */
    @Test fun anOldReferenceIsNoDoubtAndTheLastMovementIsTheDayShown() {
        val old = AccountBalance(Bank("BANK_A"), "1111", signed("900"), today.minusDays(120), signed("-50"), lastMovement = today.minusDays(2))
        val still = AccountBalance(Bank("BANK_B"), "2222", signed("10"), today.minusDays(120), signed("0"))
        val banks = MoneyAtAGlance.from(listOf(old, still), emptyList(), null, emptyList(), today, monthEnd).banks.associateBy { it.bank.id }
        assertTrue(banks.values.all { it.doubts.isEmpty() })
        assertEquals(today.minusDays(2), banks.getValue("BANK_A").lastMovement)
        assertEquals(today.minusDays(2), banks.getValue("BANK_A").accounts.single().updated)
        assertNull(banks.getValue("BANK_B").lastMovement)
        assertEquals(today.minusDays(120), banks.getValue("BANK_B").referenceAsOf)
    }

    /** A bank may date a movement ahead: it is not the last thing that happened, and what happened before it is. */
    @Test fun aMovementDatedAfterTodayIsNotTheLastOne() {
        val zone = ZoneId.of("Asia/Riyadh")
        fun movement(id: String, day: LocalDate) = com.baraa.masroof.domain.model.FinancialTransaction(id = id,
            type = com.baraa.masroof.domain.model.FinancialTransactionType.EXPENSE, amount = Money.of("10", Currency.SAR),
            occurredAt = day.atTime(23, 30).atZone(zone).toInstant(), sourceContainerId = "a", destinationContainerId = null, merchant = null,
            counterparty = null, categoryId = null, linkedParsedEventIds = emptyList(), occurredAtZone = zone.id)
        val movements = listOf(movement("old", today.minusDays(9)), movement("now", today), movement("ahead", today.plusDays(3)), movement("other", today))
        val touched = mapOf("old" to setOf("a"), "now" to setOf("b"), "ahead" to setOf("a", "c"), "other" to setOf("b"))
        assertEquals(today.minusDays(9), AccountBalanceCalculator.lastMovement("a", movements, touched, today, zone))
        assertEquals(today, AccountBalanceCalculator.lastMovement("b", movements, touched, today, zone))
        assertNull(AccountBalanceCalculator.lastMovement("c", movements, touched, today, zone))
        val ahead = balance("BANK_A", "1111", "5", "0").copy(lastMovement = today.plusDays(3))
        assertNull(MoneyAtAGlance.from(listOf(ahead), emptyList(), null, emptyList(), today, monthEnd).banks.single().lastMovement)
    }

    @Test fun aDoubtfulFigureKnowsWhy() {
        val balances = listOf(balance("BANK_A", "1111", "100", "-300"), balance("BANK_B", "2222", "100", "5").copy(includesDoubtful = true), balance("BANK_C", "3333", "7", "0"))
        val banks = MoneyAtAGlance.from(balances, listOf(Bank("BANK_B") to "9999", Bank("BANK_C") to "3333"), null, emptyList(), today, monthEnd)
            .banks.associate { it.bank.id to it.doubts.toList() }
        assertEquals(listOf(BalanceDoubt.BELOW_ZERO), banks["BANK_A"])
        assertEquals(listOf(BalanceDoubt.NO_BALANCE, BalanceDoubt.UNREAD_MOVEMENT), banks["BANK_B"])
        assertEquals(emptyList<BalanceDoubt>(), banks["BANK_C"])
    }

    /**
     * Regression: "this week" was larger than "this month" on one screen, because only one of them counted a shortfall
     * worked out from an old balance. Both add up the same commitments now; only the days differ, and the end is named.
     */
    @Test fun theMonthAndTheWeekAddUpTheSameCommitmentsOverDifferentDays() {
        fun shortfall(bank: String, amount: String, daysOld: Long) = CommitmentDashboardRow("overdraft:$bank", CommitmentDashboardSource.ACCOUNT_OVERDRAFT, bank,
            Money.of(amount, Currency.SAR), null, CommitmentPaymentStatus.UNPAID, accountKey = "$bank:1", referenceAsOf = today.minusDays(daysOld))
        val rows = listOf(shortfall("BANK_A", "5200", 130), shortfall("BANK_B", "30", 5), row("late", today.minusDays(3), amount = "200"),
            row("soon", today.plusDays(3), amount = "50"), row("next-week", today.plusDays(6), amount = "7"),
            // The owner's own entry of a debt the bank also states: once in every total.
            row("card", today.plusDays(2), source = CommitmentDashboardSource.CREDIT_CARD, amount = "1000"), row("typed", today.plusDays(2), amount = "1000"))
        fun glance(until: LocalDate) = MoneyAtAGlance.from(emptyList(), emptyList(), null, rows, today, until)
        // The period ends in four days: the week goes past it, so it holds one commitment more and nothing else.
        val short = glance(today.plusDays(4))
        assertEquals(Money.of("1280", Currency.SAR), short.owedThisMonth)
        assertEquals(Money.of("1287", Currency.SAR), short.owedWithin(7, today))
        assertEquals(today.plusDays(4), short.owedUntil)
        // Over the same days they are the same number.
        assertEquals(glance(today.plusDays(7)).owedThisMonth, short.owedWithin(7, today))
        // The old shortfall is still listed.
        assertTrue(short.upcoming.any { it.key == "overdraft:BANK_A" })
    }

    /** The home splits what is owed over the two pages that show it: nothing is on both, and nothing is left out. */
    @Test fun theVisaTheLoansAndTheCommitmentsAddUpToWhatIsOwed() {
        fun shortfall(bank: String, amount: String, daysOld: Long) = CommitmentDashboardRow("overdraft:$bank", CommitmentDashboardSource.ACCOUNT_OVERDRAFT, bank,
            Money.of(amount, Currency.SAR), null, CommitmentPaymentStatus.UNPAID, accountKey = "$bank:1", referenceAsOf = today.minusDays(daysOld))
        val rows = listOf(row("visa", today.plusDays(3), source = CommitmentDashboardSource.CREDIT_CARD, amount = "1000"),
            row("late-visa", today.minusDays(4), source = CommitmentDashboardSource.CREDIT_CARD, amount = "70"),
            row("loan", today.plusDays(5), source = CommitmentDashboardSource.LOAN, amount = "640"),
            row("plan", today.plusDays(6), source = CommitmentDashboardSource.SCHEDULE, amount = "210.50"), row("rent", today.minusDays(1), amount = "90"),
            shortfall("BANK_A", "5200", 130), shortfall("BANK_B", "30", 5),
            row("after", monthEnd.plusDays(1), source = CommitmentDashboardSource.LOAN, amount = "999"), row("undated", null, amount = "55"),
            row("paid", today, CommitmentPaymentStatus.PAID, amount = "12"))
        val glance = MoneyAtAGlance.from(emptyList(), emptyList(), null, rows, today, monthEnd)
        fun of(group: OwedGroup) = glance.owedTotal(group, today).amount.toPlainString()
        // The commitments hold the plan, the rent and the fresh shortfall; the old one is no longer trusted.
        assertEquals(listOf("1070.00", "640.00", "330.50"), listOf(OwedGroup.VISA, OwedGroup.LOANS, OwedGroup.COMMITMENTS).map(::of))
        assertEquals(glance.owedThisMonth.amount, OwedGroup.entries.sumOf { glance.owedTotal(it, today).amount })
        val split = OwedGroup.entries.flatMap { glance.owedIn(it, today) }.map { it.key }
        assertEquals(listOf("late-visa", "loan", "overdraft:BANK_B", "plan", "rent", "visa"), split.sorted())
    }

    @Test fun cashIsNeverNegativeEvenWhenEveryAccountIs() {
        val glance = MoneyAtAGlance.from(listOf(balance("BANK_A", "1111", "-40", "0")), emptyList(), null, emptyList(), today, monthEnd)
        assertEquals(Money.of("0", Currency.SAR), glance.cashTotal)
    }

    @Test fun upcomingListsOverdueThenNearestWithDaysLeftAndOwedThisMonthStopsAtMonthEnd() {
        val glance = MoneyAtAGlance.from(emptyList(), emptyList(), null, listOf(
            row("paid", today.plusDays(1), CommitmentPaymentStatus.PAID), row("undated", null),
            row("late", today.minusDays(2)), row("next-month", monthEnd.plusDays(3)),
            row("tomorrow", today.plusDays(1), source = CommitmentDashboardSource.CREDIT_CARD, amount = "300")), today, monthEnd)
        assertEquals(listOf("late", "tomorrow", "next-month", "undated"), glance.upcoming.map { it.key })
        assertEquals(1L, glance.nextDue?.daysUntil)
        assertEquals(DueCertainty.CONFIRMED, glance.nextDue?.certainty)
        assertEquals(Money.of("400", Currency.SAR), glance.owedThisMonth)
        assertEquals(listOf("late", "tomorrow", "next-month"), glance.dueWithin(30).map { it.key })
        assertNull(glance.cashTotal)
    }

    @Test fun monthInAndOutLeaveOutOwnTransfersCardRepaymentsAndWalletTopUps() {
        fun m(v: String) = Money.of(v, Currency.SAR)
        val flow = AccountFlow(Currency.SAR, salary = m("15000"), otherIncome = m("100"), externalTransfersIn = m("400"),
            accountRefunds = m("50"), internalTransfersIn = m("3000"), externalTransfersOut = m("1200"), creditCardPayments = m("2500"),
            cashWithdrawals = m("300"), billPayments = m("450"), posPurchases = m("900"), fees = m("10"),
            internalTransfersOut = m("3000"), loan = m("1800"), prepaidCardTopUps = m("700"))
        val month = MoneyAtAGlance.monthFlow(flow, CreditFacilitiesOverview(emptyList(), emptyList(), Currency.SAR))!!
        assertEquals(m("15500"), month.inflow)
        assertEquals(m("4610"), month.outflow)
        assertEquals(BigDecimal("10890.00"), month.net.amount)
    }

    /** Invented amounts. A traveler card's purchases are spending in riyals; a transfer that paid a financing off is not. */
    @Test fun travelerCardSpendingCountsInRiyalsAndAFinancingPaidOffByTransferDoesNot() {
        fun m(v: String) = Money.of(v, Currency.SAR)
        val card = "card:BANK_A:7777"
        val account = "account:BANK_A:1111"
        val at = Instant.parse("2026-11-05T09:00:00Z")
        fun tx(id: String, type: com.baraa.masroof.domain.model.FinancialTransactionType, amount: Money, source: String?,
            destination: String? = null, category: String? = null, time: Instant = at) =
            com.baraa.masroof.domain.model.FinancialTransaction(id, type, amount, time, source, destination, null, null, category, emptyList())
        val expense = com.baraa.masroof.domain.model.FinancialTransactionType.EXPENSE
        val rows = listOf(
            tx("sar", expense, m("80"), card),
            tx("usd", expense, Money.of("20", Currency.USD), card),
            tx("usd-unknown-rate", expense, Money.of("9", Currency.USD), card),
            tx("refund", com.baraa.masroof.domain.model.FinancialTransactionType.REFUND, m("5"), null, card),
            tx("other-card", expense, m("999"), "card:BANK_A:8888"),
            tx("before", expense, m("999"), card, time = Instant.parse("2026-10-01T09:00:00Z")),
            tx("paid-off", com.baraa.masroof.domain.model.FinancialTransactionType.LOAN_REPAYMENT, m("4000"), account,
                category = com.baraa.masroof.domain.rules.FinanceCompanyPolicy.SETTLEMENT),
            tx("installment", com.baraa.masroof.domain.model.FinancialTransactionType.LOAN_REPAYMENT, m("300"), account),
        )
        // The account flow already holds both loan payments (4,300) inside its 5,000.
        val month = MoneyAtAGlance.outsideTheAccountFlow(MonthFlow(m("9000"), m("5000")), rows, setOf(card), setOf(account),
            mapOf("usd" to m("75")), Instant.parse("2026-10-27T00:00:00Z"), Instant.parse("2026-11-27T00:00:00Z"))
        // 5,000 + 80 + 75 − 5 − 4,000.
        assertEquals(m("1150"), month.outflow)
        assertEquals(m("9000"), month.inflow)
        val untouched = MonthFlow(m("1"), m("2"))
        assertTrue(untouched === MoneyAtAGlance.outsideTheAccountFlow(untouched, emptyList(), setOf(card), setOf(account), emptyMap(),
            Instant.parse("2026-10-27T00:00:00Z"), Instant.parse("2026-11-27T00:00:00Z")))
    }

    /** Invented lender. The owner's entry and a typed-in schedule for one debt: paid under one, it is not owed under the other. */
    @Test fun aDebtPaidUnderTheOwnersEntryIsNotOwedAgainUnderItsSchedule() {
        val today = LocalDate.parse("2026-11-16")
        fun row(key: String, source: CommitmentDashboardSource, day: String, status: CommitmentPaymentStatus, amount: String = "1500") =
            CommitmentDashboardRow(key, source, "TEST FINANCE COMPANY", Money.of(amount, Currency.SAR), LocalDate.parse(day), status)
        val paidEntry = row("user", CommitmentDashboardSource.USER, "2026-11-25", CommitmentPaymentStatus.PAID)
        val schedule = row("schedule:a#3", CommitmentDashboardSource.SCHEDULE, "2026-11-27", CommitmentPaymentStatus.UNPAID)
        assertTrue(CommitmentDues.unique(listOf(paidEntry, schedule), today).isEmpty())
        // The other way round, and a different amount is a different debt.
        assertTrue(CommitmentDues.unique(listOf(paidEntry.copy(status = CommitmentPaymentStatus.UNPAID),
            schedule.copy(status = CommitmentPaymentStatus.PAID)), today).isEmpty())
        assertEquals(1, CommitmentDues.unique(listOf(paidEntry, row("schedule:b#1", CommitmentDashboardSource.SCHEDULE, "2026-11-27",
            CommitmentPaymentStatus.UNPAID, "900")), today).size)
        // Next month's payment of the same schedule is still owed.
        assertEquals(1, CommitmentDues.unique(listOf(paidEntry, schedule.copy(key = "schedule:a#4", expectedDate = LocalDate.parse("2026-12-27"))), today).size)
    }

    @Test fun unpaidLoanTakesTheSameDayNextMonthAfterItsLastInstallment() {
        val zone = ZoneId.of("Asia/Riyadh")
        val loan = LoanOverview(Bank("BANK_A"), LoanType.PERSONAL, "Loan", Money.of("5000", Currency.SAR), null,
            Money.of("900", Currency.SAR), Instant.parse("2026-09-27T06:00:00Z"), SignedMoneyAmount.zero(Currency.SAR), null)
        val period = FinancialPeriod(LocalDate.parse("2026-10-27"), LocalDate.parse("2026-11-27"))
        assertEquals(LocalDate.parse("2026-10-27"), CommitmentsOverviewBuilder.nextLoanInstallmentDate(loan, period, zone))
        val later = FinancialPeriod(LocalDate.parse("2027-01-27"), LocalDate.parse("2027-02-27"))
        assertEquals(LocalDate.parse("2027-01-27"), CommitmentsOverviewBuilder.nextLoanInstallmentDate(loan, later, zone))
        val endOfMonth = loan.copy(latestInstallmentAsOf = Instant.parse("2027-01-31T06:00:00Z"))
        assertEquals(LocalDate.parse("2027-02-28"), CommitmentsOverviewBuilder.nextLoanInstallmentDate(endOfMonth,
            FinancialPeriod(LocalDate.parse("2027-02-01"), LocalDate.parse("2027-03-01")), zone))
        assertNull(CommitmentsOverviewBuilder.nextLoanInstallmentDate(loan.copy(latestInstallmentAsOf = null), period, zone))
    }
}
