package com.baraa.masroof.application.dashboard

import com.baraa.masroof.core.money.Currency
import com.baraa.masroof.core.money.Money
import com.baraa.masroof.domain.ids.FinancialContainerIdFactory
import com.baraa.masroof.domain.model.Bank
import com.baraa.masroof.domain.model.FinancialTransaction
import com.baraa.masroof.domain.model.FinancialTransactionType
import com.baraa.masroof.domain.period.FinancialPeriodPolicy
import com.baraa.masroof.domain.rules.FinanceCompanyPolicy
import java.time.Instant
import java.math.BigDecimal
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/** Cash in one owned account, known only when the user set its opening balance. A negative balance is never cash. */
data class AccountCash(val maskedNumber: String, val balance: SignedMoneyAmount,
    /** The day of the reference balance. The figure keeps moving after it, so this is never "last updated". */
    val asOf: LocalDate,
    /** The day of the newest movement since the reference; null when the account did not move. */
    val lastMovement: LocalDate? = null,
    /** Why the figure cannot be relied on; empty when it can. An old reference alone is no reason. */
    val doubts: Set<BalanceDoubt> = emptySet()) {
    val doubtful: Boolean get() = doubts.isNotEmpty()

    /** The newest day this figure knows about. */
    val updated: LocalDate get() = lastMovement?.let { maxOf(it, asOf) } ?: asOf

    /** True when the account is below zero: shown under commitments as money owed, never subtracted from cash. */
    val overdrawn: Boolean get() = balance.amount.signum() < 0
}

/** What makes a bank's figure unreliable, in the order it is told. */
enum class BalanceDoubt {
    /** An owned account of the bank has no balance yet, so it is missing from the figure. */
    NO_BALANCE,
    /** The worked-out balance is below zero: a message is probably missing. */
    BELOW_ZERO,
    /** Part of the movement is money whose message was not read completely. */
    UNREAD_MOVEMENT,
}

/**
 * One bank. [total] adds only accounts above zero, so it is never negative; an overdrawn account stays listed in
 * [accounts] (marked [AccountCash.overdrawn]) and its shortfall appears once in the commitments.
 */
data class BankCash(val bank: Bank, val total: Money?, val accounts: List<AccountCash>,
    val accountsWithoutBalance: List<String>) {
    /** The newest movement of any of its accounts; null when none moved since its reference balance. */
    val lastMovement: LocalDate? get() = accounts.mapNotNull { it.lastMovement }.maxOrNull()

    /** The newest reference balance behind the figure. */
    val referenceAsOf: LocalDate? get() = accounts.maxOfOrNull { it.asOf }

    val doubts: Set<BalanceDoubt> get() = (accounts.flatMap { it.doubts } +
        listOfNotNull(BalanceDoubt.NO_BALANCE.takeIf { accountsWithoutBalance.isNotEmpty() })).toSortedSet()
}

/** A credit card as the card app shows it. [dueConfirmed] is false while the amount is an estimate before the statement. */
data class CardGlance(
    val bank: Bank,
    val last4: String,
    val cycleSpending: SignedMoneyAmount,
    val owedNow: SignedMoneyAmount?,
    val dueAmount: Money?,
    val dueDate: LocalDate?,
    val dueConfirmed: Boolean,
)

/**
 * The main screen's answers, computed once from a loaded [DashboardOverview]: what came in, what went out, how much
 * cash there is (all banks and each bank, never negative), what is owed this month, and what is due in the next
 * 30 days, each commitment once. Display values only; nothing here reads storage or writes.
 */
data class MoneyAtAGlance(
    val month: MonthFlow?,
    /** Sum of every SAR account above zero; null when no balance is known yet. Never negative. */
    val cashTotal: Money?,
    val banks: List<BankCash>,
    /** Each commitment once (see [CommitmentDues.unique]): overdue first, then nearest date, undated last. */
    val upcoming: List<CommitmentDue>,
    /**
     * "عليك هالشهر": every unpaid commitment due by the end of the month, overdue ones included. Never subtracted from cash.
     * An overdrawn account's shortfall is a worked-out figure, so it counts only while its reference balance is at
     * most [FRESH_REFERENCE_DAYS] days old; an older one still shows in [upcoming], marked doubtful.
     */
    val owedThisMonth: Money,
    val cards: List<CardGlance> = emptyList(),
    /** "فيه X ريال قراءتها مشكوكة": money already inside the figures above whose message was not read completely; null when none. */
    val doubtfulReading: Money? = null,
    /** The last day [owedThisMonth] covers: the end of the financial period, not of the calendar month. Null for any period but the current one. */
    val owedUntil: LocalDate? = null,
) {
    val nextDue: CommitmentDue? get() = upcoming.firstOrNull { it.dueDate != null && it.state == DueState.UPCOMING }

    /** Commitments due from today through [days] days ahead, overdue ones included. */
    fun dueWithin(days: Long = UPCOMING_DAYS): List<CommitmentDue> =
        upcoming.filter { it.state == DueState.OVERDUE || it.daysUntil != null && it.daysUntil <= days }

    /**
     * SAR due from today through [days] days ahead with everything overdue: the same commitments [owedThisMonth] adds up,
     * over another stretch of days ([countsAsOwed]).
     */
    fun owedWithin(days: Long, today: LocalDate): Money = total(dueWithin(days).filter { countsAsOwed(it, today) })

    /** The dues of [group] inside [owedThisMonth]: late, or due by [owedUntil]. The groups together are exactly that figure. */
    fun owedIn(group: OwedGroup, today: LocalDate): List<CommitmentDue> =
        upcoming.filter { OwedGroup.of(it.source) == group && askedForBy(it, owedUntil) && countsAsOwed(it, today) }

    fun owedTotal(group: OwedGroup, today: LocalDate): Money = total(owedIn(group, today))

    /** Where [due] stands under its group's figure: in it ([OwedStand.ASKED], exactly the dues of [owedIn]), or why it is not. Null when the period claims no figure. */
    fun standOf(due: CommitmentDue?, today: LocalDate): OwedStand? = when {
        owedUntil == null -> null
        due == null -> OwedStand.UNDATED
        isUnsure(due, today) -> OwedStand.UNSURE
        !countsAsOwed(due, today) -> OwedStand.OTHER_CURRENCY
        askedForBy(due, owedUntil) -> OwedStand.ASKED
        due.dueDate == null -> OwedStand.UNDATED
        else -> OwedStand.AFTER
    }

    companion object {
        /** A worked-out shortfall is trusted for this many days after its reference balance. */
        const val FRESH_REFERENCE_DAYS = 30L
        /** How far ahead "الجاي عليك" looks; the dashboard loads the next period's commitments to cover it. */
        const val UPCOMING_DAYS = 30L

        fun from(overview: DashboardOverview, today: LocalDate): MoneyAtAGlance = from(
            balances = overview.accountBalances,
            owned = overview.ownedAccountPeriodSummaries.map { it.bank to it.maskedNumber },
            month = monthFlow(overview.currentAccount.accountFlow(), overview.creditFacilities)?.let {
                outsideTheAccountFlow(
                    month = it,
                    transactions = overview.transactions,
                    prepaidCardIds = overview.creditFacilities.prepaidCards
                        .map { card -> FinancialContainerIdFactory.cardId(card.bank, card.last4) }.toSet(),
                    ownedAccountIds = overview.ownedAccountContainerIds,
                    creditCardIds = MonthMovements.creditCardIds(overview.creditFacilities),
                    sarEquivalents = overview.labSarEquivalents,
                    start = FinancialPeriodPolicy.toInclusiveStartInstant(overview.period.startDate, overview.zoneId),
                    endExclusive = FinancialPeriodPolicy.toExclusiveEndInstant(overview.period.endDateExclusive, overview.zoneId),
                )
            }?.let {
                DoubtfulMovements.addTo(it, overview.doubtfulMovements, overview.period.startDate, overview.period.endDateExclusive, overview.zoneId)
            }?.copy(incomeIds = MonthMovements.income(overview.flowDetailGrouping),
                spendingIds = MonthMovements.spending(overview.flowDetailGrouping, overview.creditFacilities, overview.transactions)),
            commitments = overview.commitmentsOverview.rows + overview.nextPeriodCommitmentRows,
            today = today,
            monthEnd = overview.period.endDateExclusive.minusDays(1),
            cards = cards(overview.creditFacilities),
        ).copy(
            doubtfulReading = DoubtfulMovements.total(overview.doubtfulMovements),
            // A period that is over, or one still to come, asks for nothing now: its pages show what it held and claim no sum by a day.
            owedUntil = overview.period.endDateExclusive.minusDays(1).takeIf { overview.isCurrentPeriod },
        )

        fun from(balances: List<AccountBalance>, owned: List<Pair<Bank, String>>, month: MonthFlow?,
            commitments: List<CommitmentDashboardRow>, today: LocalDate, monthEnd: LocalDate,
            cards: List<CardGlance> = emptyList()): MoneyAtAGlance {
            val known = balances.map { it.bank.id to it.maskedNumber }.toSet()
            val bankIds = (balances.map { it.bank } + owned.map { it.first }).distinctBy { it.id }
            val banks = bankIds.map { bank ->
                val mine = balances.filter { it.bank.id == bank.id }
                val accounts = mine.map {
                    AccountCash(it.maskedNumber, it.balance, it.asOfDate, it.lastMovement?.takeUnless { day -> day.isAfter(today) }, setOfNotNull(
                        BalanceDoubt.BELOW_ZERO.takeIf { _ -> it.balance.amount.signum() < 0 },
                        BalanceDoubt.UNREAD_MOVEMENT.takeIf { _ -> it.includesDoubtful }))
                }.sortedBy { it.maskedNumber }
                BankCash(bank, positiveSar(mine), accounts,
                    owned.filter { it.first.id == bank.id && (bank.id to it.second) !in known }.map { it.second }.distinct().sorted())
            }.sortedByDescending { it.total?.amount ?: BigDecimal.ZERO }
            val upcoming = CommitmentDues.unique(commitments, today)
            val owed = total(upcoming.filter { askedForBy(it, monthEnd) && countsAsOwed(it, today) })
            return MoneyAtAGlance(month, positiveSar(balances), banks, upcoming, owed, cards, owedUntil = monthEnd)
        }

        /** The one rule for what enters a total of dues: SAR, and a worked-out shortfall only while its reference is recent. */
        fun countsAsOwed(due: CommitmentDue, today: LocalDate): Boolean = due.amount.currency == Currency.SAR && !isUnsure(due, today)

        /** A worked-out shortfall whose reference balance is old: it is shown apart, and stands in no total. */
        fun isUnsure(due: CommitmentDue, today: LocalDate): Boolean =
            due.source == CommitmentDashboardSource.ACCOUNT_OVERDRAFT && !CommitmentDues.freshReference(due.referenceAsOf, today)

        private fun askedForBy(due: CommitmentDue, until: LocalDate?): Boolean =
            due.state == DueState.OVERDUE || due.dueDate != null && until != null && !due.dueDate.isAfter(until)

        private fun total(dues: List<CommitmentDue>): Money = dues.fold(Money.zero(Currency.SAR)) { total, due -> total + due.amount }

        /** The owner's in/out definition applied to one period's account flow plus credit card spending. */
        fun monthFlow(flow: AccountFlow, credit: CreditFacilitiesOverview): MonthFlow? {
            if (flow.currency != Currency.SAR) return null
            // Below zero when the cards got back more than they bought: that lowers the rest of the spending.
            val cardSpending = credit.aggregateCreditSalaryPeriodSpending().takeIf { it.currency == Currency.SAR }?.amount ?: BigDecimal.ZERO
            return MonthFlow.EMPTY
                .plusIncome(MonthItem.SALARY to flow.salary.amount, MonthItem.TRANSFERS_IN to flow.externalTransfersIn.amount,
                    MonthItem.OTHER_INCOME to flow.otherIncome.amount)
                .plusSpending(MonthItem.CARD_PURCHASES to cardSpending, MonthItem.MADA_PURCHASES to flow.posPurchases.amount,
                    MonthItem.INSTALLMENTS to flow.loan.amount, MonthItem.BILLS to flow.billPayments.amount,
                    MonthItem.TRANSFERS_OUT to flow.externalTransfersOut.amount,
                    MonthItem.CASH_AND_FEES to flow.cashWithdrawals.amount + flow.fees.amount,
                    MonthItem.RETURNED to flow.accountRefunds.amount.negate())
                .copy(notIncome = MonthFlow.merge(emptyList(), listOf(MonthItem.RETURNED to flow.accountRefunds.amount,
                    MonthItem.OWN_ACCOUNTS to flow.internalTransfersIn.amount)))
                .plusNotSpending(MonthItem.CARD_REPAYMENTS to flow.creditCardPayments.amount, MonthItem.PREPAID_TOP_UPS to flow.prepaidCardTopUps.amount,
                    MonthItem.OWN_ACCOUNTS to flow.internalTransfersOut.amount)
        }

        /**
         * What the account flow and the cards cannot correct by themselves:
         * - what a prepaid (traveler) card paid for is spending, in SAR at the message's rate; its top-up from the
         *   account was only the owner's money changing place, so nothing is counted twice;
         * - a transfer that paid a financing off ([FinanceCompanyPolicy.SETTLEMENT]) left the account but is not
         *   spending: the debt it closed was never income;
         * - a wallet filled from a credit card is owed on that card, so its spending has it, but the money is still the owner's:
         *   the month counts what the wallet pays for, not the filling too.
         */
        fun outsideTheAccountFlow(month: MonthFlow, transactions: List<FinancialTransaction>, prepaidCardIds: Set<String>,
            ownedAccountIds: Set<String>, sarEquivalents: Map<String, Money>, start: Instant, endExclusive: Instant,
            creditCardIds: Set<String> = emptySet()): MonthFlow {
            fun sar(tx: FinancialTransaction): BigDecimal? =
                if (tx.amount.currency == Currency.SAR) tx.amount.amount
                else sarEquivalents[tx.id]?.takeIf { it.currency == Currency.SAR }?.amount
            var bought = BigDecimal.ZERO
            var returned = BigDecimal.ZERO
            var paidOff = BigDecimal.ZERO
            var filled = BigDecimal.ZERO
            for (tx in transactions.distinctBy { it.id }) {
                if (tx.occurredAt < start || tx.occurredAt >= endExclusive) continue
                val amount = sar(tx) ?: continue
                when {
                    FinanceCompanyPolicy.isSettlement(tx) && tx.sourceContainerId in ownedAccountIds -> paidOff += amount
                    tx.type == FinancialTransactionType.REFUND && tx.destinationContainerId in prepaidCardIds -> returned += amount
                    tx.type == FinancialTransactionType.SELF_TRANSFER && tx.sourceContainerId in creditCardIds -> filled += amount
                    tx.sourceContainerId in prepaidCardIds && tx.type in PREPAID_SPENDING_TYPES -> bought += amount
                }
            }
            if (listOf(bought, returned, paidOff, filled).all { it.signum() == 0 }) return month
            return month.plusSpending(MonthItem.CARD_PURCHASES to filled.negate(), MonthItem.PREPAID_PURCHASES to bought,
                MonthItem.RETURNED to returned.negate(), MonthItem.INSTALLMENTS to paidOff.negate())
                .plusNotSpending(MonthItem.FINANCING_PAID_OFF to paidOff, MonthItem.PREPAID_TOP_UPS to filled)
        }

        internal val PREPAID_SPENDING_TYPES = setOf(FinancialTransactionType.EXPENSE, FinancialTransactionType.BILL_PAYMENT,
            FinancialTransactionType.FEE, FinancialTransactionType.LOAN_REPAYMENT)

        fun cards(credit: CreditFacilitiesOverview): List<CardGlance> = credit.facilities.map { facility ->
            val due = facility.nextDue
            CardGlance(
                bank = facility.bank,
                last4 = facility.primaryLast4,
                cycleSpending = facility.facilityStatementSpending,
                owedNow = facility.currentOwed,
                dueAmount = due?.amount
                    ?: facility.currentOwed?.takeIf { it.amount.signum() > 0 }?.let { Money.of(it.amount, it.currency) },
                dueDate = due?.dueDate,
                dueConfirmed = due != null && due !== facility.beforeClose,
            )
        }

        /** SAR accounts above zero only: cash is what the owner would find on opening each bank, never a net figure. */
        private fun positiveSar(balances: List<AccountBalance>): Money? {
            val sar = balances.filter { it.balance.currency == Currency.SAR }
            if (sar.isEmpty()) return null
            return sar.filter { it.balance.amount.signum() > 0 }
                .fold(Money.zero(Currency.SAR)) { total, it -> total + Money.of(it.balance.amount, Currency.SAR) }
        }
    }
}

/** The page a due belongs to: the cards have one of their own, loans and other commitments share one in two parts. */
enum class OwedGroup {
    VISA, LOANS, COMMITMENTS;

    companion object {
        fun of(source: CommitmentDashboardSource): OwedGroup = when (source) {
            CommitmentDashboardSource.CREDIT_CARD -> VISA
            CommitmentDashboardSource.LOAN -> LOANS
            CommitmentDashboardSource.SCHEDULE, CommitmentDashboardSource.USER, CommitmentDashboardSource.ACCOUNT_OVERDRAFT -> COMMITMENTS
        }
    }
}

/** Whether a due is still ahead or already late. */
enum class DueState { UPCOMING, OVERDUE }

/** Where a due stands under a figure of dues ([MoneyAtAGlance.standOf]), in the order a page shows them. Only [ASKED] is in the figure. */
enum class OwedStand { ASKED, AFTER, UNDATED, OTHER_CURRENCY, UNSURE }

/** How sure the date and amount are: a bank statement or balance says so, the app worked it out, or something conflicts. */
enum class DueCertainty { CONFIRMED, EXPECTED, DOUBTFUL }

/** One commitment still to pay. [mergedKeys] are other rows that were the same debt and are not counted again. */
data class CommitmentDue(
    val key: String,
    val name: String,
    val source: CommitmentDashboardSource,
    val amount: Money,
    val dueDate: LocalDate?,
    val daysUntil: Long?,
    val state: DueState = DueState.UPCOMING,
    val certainty: DueCertainty = DueCertainty.EXPECTED,
    /** For an overdrawn account: the installment whose payment took it below zero, when the app can tell. */
    val causedBy: String? = null,
    val mergedKeys: List<String> = emptyList(),
    /** For an overdrawn account: the day of the reference balance behind the shortfall. */
    val referenceAsOf: LocalDate? = null,
    /** For one payment of a schedule (typed in, Tamara, Tabby): its number, how many there are, and what is left of the whole. */
    val installmentNumber: Int? = null,
    val installmentCount: Int? = null,
    val scheduleRemaining: Money? = null,
)

/**
 * Turns commitment rows into what is owed, counting each debt once even when it shows up from two sources:
 * - paid rows never count (an installment or pay-later charge already taken from an account or a card is done; the
 *   card's own statement carries it from then on);
 * - an overdrawn account is an overdue commitment for its shortfall; when an installment of the same bank is past its
 *   date (unpaid or just paid) and covers the shortfall, the shortfall is that installment's, so the unpaid row is not counted again;
 * - the user's own entry and a bank row with the same amount (within 1%) and dates within 5 days are one debt
 *   (a loan message and a bank bill for the same installment); the bank-backed row is kept;
 * - the same row from two periods counts once.
 */
object CommitmentDues {
    private val SAME_AMOUNT_SHARE = BigDecimal("0.01")
    private const val SAME_DATE_DAYS = 5L

    fun unique(rows: List<CommitmentDashboardRow>, today: LocalDate): List<CommitmentDue> {
        // The unpaid copy of a row wins over a paid copy from another period with the same key.
        val distinct = rows.sortedBy { it.status != CommitmentPaymentStatus.UNPAID }.distinctBy { it.key }
        val unpaid = distinct.filter { it.status == CommitmentPaymentStatus.UNPAID && it.amount.amount.signum() > 0 }
        val merged = hashMapOf<String, MutableList<String>>()
        val causedBy = hashMapOf<String, String>()
        val dropped = hashSetOf<String>()

        for (overdraft in unpaid.filter { it.source == CommitmentDashboardSource.ACCOUNT_OVERDRAFT }) {
            val bankId = overdraft.accountKey?.substringBefore(':') ?: continue
            val loans = distinct.filter { it.source == CommitmentDashboardSource.LOAN && it.loanKey?.substringBefore(':') == bankId }
            val dueLoan = loans.firstOrNull { loan ->
                loan.status == CommitmentPaymentStatus.UNPAID && loan.key !in dropped &&
                    loan.expectedDate != null && loan.expectedDate.isBefore(today) && covers(loan.amount, overdraft.amount)
            }
            if (dueLoan != null && !freshReference(overdraft.referenceAsOf, today)) {
                // A shortfall from an old reference is not counted as owed, so it must not swallow the real installment.
                causedBy[overdraft.key] = dueLoan.displayName
            } else if (dueLoan != null) {
                dropped += dueLoan.key
                merged.getOrPut(overdraft.key) { mutableListOf() } += dueLoan.key
                causedBy[overdraft.key] = dueLoan.displayName
            } else {
                loans.firstOrNull { it.status == CommitmentPaymentStatus.PAID && covers(it.amount, overdraft.amount) }
                    ?.let { causedBy[overdraft.key] = it.displayName }
            }
        }

        val dated = unpaid.filter { it.source != CommitmentDashboardSource.ACCOUNT_OVERDRAFT && it.expectedDate != null }
        for (i in dated.indices) for (j in i + 1 until dated.size) {
            val a = dated[i]
            val b = dated[j]
            // Only the user's own entry can repeat a bank debt; a loan, a card statement and a schedule are never the same debt.
            if (a.source != CommitmentDashboardSource.USER && b.source != CommitmentDashboardSource.USER) continue
            if (a.key in dropped || b.key in dropped || a.source == b.source) continue
            if (!sameAmount(a.amount, b.amount)) continue
            if (kotlin.math.abs(ChronoUnit.DAYS.between(a.expectedDate!!, b.expectedDate!!)) > SAME_DATE_DAYS) continue
            val (keep, drop) = if (rank(a.source) <= rank(b.source)) a to b else b to a
            dropped += drop.key
            merged.getOrPut(keep.key) { mutableListOf() } += drop.key
        }

        // The owner's entry and a schedule for the same debt: once a payment closed one of them, the other is not owed.
        val paidTwins = distinct.filter { it.status == CommitmentPaymentStatus.PAID && it.expectedDate != null &&
            (it.source == CommitmentDashboardSource.USER || it.source == CommitmentDashboardSource.SCHEDULE) }
        for (row in dated) {
            if (row.key in dropped) continue
            if (row.source != CommitmentDashboardSource.USER && row.source != CommitmentDashboardSource.SCHEDULE) continue
            val twin = paidTwins.firstOrNull { paid -> paid.source != row.source && sameAmount(paid.amount, row.amount) &&
                kotlin.math.abs(ChronoUnit.DAYS.between(paid.expectedDate!!, row.expectedDate!!)) <= SAME_DATE_DAYS } ?: continue
            dropped += row.key
            merged.getOrPut(twin.key) { mutableListOf() } += row.key
        }

        return unpaid.filter { it.key !in dropped }.map { row ->
            // A bank's message can take a day or two: an installment is late only after the days of grace.
            val grace = if (row.source == CommitmentDashboardSource.LOAN || row.source == CommitmentDashboardSource.SCHEDULE) LoanRhythm.GRACE_DAYS - 1 else 0L
            val late = row.source == CommitmentDashboardSource.ACCOUNT_OVERDRAFT || row.expectedDate?.plusDays(grace)?.isBefore(today) == true
            CommitmentDue(
                key = row.key, name = row.displayName, source = row.source, amount = row.amount, dueDate = row.expectedDate,
                daysUntil = row.daysUntil(today),
                state = if (late) DueState.OVERDUE else DueState.UPCOMING,
                certainty = certainty(row),
                causedBy = causedBy[row.key],
                mergedKeys = merged[row.key].orEmpty(),
                referenceAsOf = row.referenceAsOf,
                installmentNumber = row.installmentNumber,
                installmentCount = row.installmentCount,
                scheduleRemaining = row.scheduleRemaining,
            )
        }.sortedWith(compareBy<CommitmentDue> { it.state != DueState.OVERDUE }.thenBy { it.dueDate == null }
            .thenBy { it.dueDate }.thenBy { it.name })
    }

    /** A worked-out shortfall counts as owed only while its reference balance is recent. */
    fun freshReference(referenceAsOf: LocalDate?, today: LocalDate): Boolean =
        referenceAsOf != null && ChronoUnit.DAYS.between(referenceAsOf, today) <= MoneyAtAGlance.FRESH_REFERENCE_DAYS

    private fun certainty(row: CommitmentDashboardRow): DueCertainty = when {
        row.paymentMatchIssue != null -> DueCertainty.DOUBTFUL
        // The owner typed the schedule in, or the service's own message stated it.
        row.source == CommitmentDashboardSource.SCHEDULE && row.scheduleConfirmed -> DueCertainty.CONFIRMED
        // The balance runs forward from a reference through every message; one missed message is enough to push it
        // below zero, so a shortfall is never a confirmed debt.
        row.source == CommitmentDashboardSource.ACCOUNT_OVERDRAFT -> DueCertainty.DOUBTFUL
        // A statement says so.
        row.source == CommitmentDashboardSource.CREDIT_CARD && !row.beforeStatement -> DueCertainty.CONFIRMED
        else -> DueCertainty.EXPECTED
    }

    /** Bank-backed rows win over the user's own list: loan, then card statement, then the user's commitment. */
    private fun rank(source: CommitmentDashboardSource): Int = when (source) {
        CommitmentDashboardSource.LOAN -> 0
        CommitmentDashboardSource.CREDIT_CARD -> 1
        CommitmentDashboardSource.SCHEDULE -> 2
        CommitmentDashboardSource.USER -> 3
        CommitmentDashboardSource.ACCOUNT_OVERDRAFT -> 4
    }

    private fun sameAmount(a: Money, b: Money): Boolean = a.currency == b.currency &&
        a.amount.subtract(b.amount).abs() <= a.amount.max(b.amount).multiply(SAME_AMOUNT_SHARE)

    /** The installment is at least the shortfall (within 1%): taking it could have caused it. */
    private fun covers(installment: Money, shortfall: Money): Boolean = installment.currency == shortfall.currency &&
        installment.amount.multiply(BigDecimal.ONE + SAME_AMOUNT_SHARE) >= shortfall.amount
}
