package com.baraa.masroof.presentation.adaptive

import com.baraa.masroof.application.dashboard.AccountBalance
import com.baraa.masroof.application.dashboard.AccountsSummary
import com.baraa.masroof.application.dashboard.CommitmentDashboardRow
import com.baraa.masroof.application.dashboard.CommitmentDashboardSource
import com.baraa.masroof.application.dashboard.CommitmentPaymentStatus
import com.baraa.masroof.application.dashboard.CommitmentsOverview
import com.baraa.masroof.application.dashboard.CreditCardBalanceSnapshot
import com.baraa.masroof.application.dashboard.CreditCardDashboardRow
import com.baraa.masroof.application.dashboard.CreditFacilitiesOverview
import com.baraa.masroof.application.dashboard.CreditFacilityOverview
import com.baraa.masroof.application.dashboard.CurrentAccountSummary
import com.baraa.masroof.application.dashboard.DebitCardOverview
import com.baraa.masroof.application.dashboard.LoanEnd
import com.baraa.masroof.application.dashboard.LoanEndReason
import com.baraa.masroof.application.dashboard.LoanOverview
import com.baraa.masroof.application.dashboard.LoansOverview
import com.baraa.masroof.application.dashboard.MoneyAtAGlance
import com.baraa.masroof.application.dashboard.MonthFlow
import com.baraa.masroof.application.dashboard.MonthItem
import com.baraa.masroof.application.dashboard.MonthPart
import com.baraa.masroof.application.dashboard.MonthlyFinancialSummary
import com.baraa.masroof.application.dashboard.PrepaidCardCurrencyOverview
import com.baraa.masroof.application.dashboard.PrepaidCardOverview
import com.baraa.masroof.application.dashboard.SignedMoneyAmount
import com.baraa.masroof.application.dashboard.StatementDueSnapshot
import com.baraa.masroof.core.money.Currency
import com.baraa.masroof.core.money.Money
import com.baraa.masroof.domain.model.Bank
import com.baraa.masroof.domain.model.CardNetwork
import com.baraa.masroof.domain.model.LoanType
import com.baraa.masroof.domain.period.FinancialPeriod
import com.baraa.masroof.presentation.dashboard.CardOwnershipKey
import com.baraa.masroof.presentation.dashboard.DashboardUiState
import com.baraa.masroof.presentation.dashboard.LoanOwnershipKey
import com.baraa.masroof.presentation.dashboard.OwnedAccountUi
import com.baraa.masroof.presentation.dashboard.OwnedCardUi
import java.math.BigDecimal
import java.time.LocalDate
import java.time.ZoneId

/**
 * An invented home that is as uneven as a real one: seven banks with long and short names, balances whose reference
 * is old, one bank with no balance, and payments that fall on the same day or next to each other.
 */
internal object InventedHome {
    val today: LocalDate = LocalDate.now()
    val period = FinancialPeriod(today.minusDays(24), today.plusDays(5))
    private fun money(value: String) = Money.of(value, Currency.SAR)
    private fun signed(value: String) = SignedMoneyAmount.of(money(value))
    private fun balance(bank: String, number: String, amount: String, daysOld: Long, moved: Long? = null) =
        AccountBalance(Bank(bank), number, signed(amount), today.minusDays(daysOld), signed("0"), lastMovement = moved?.let(today::minusDays))
    private fun due(key: String, name: String, amount: String, inDays: Long, source: CommitmentDashboardSource = CommitmentDashboardSource.USER) =
        CommitmentDashboardRow(key, source, name, money(amount), today.plusDays(inDays), CommitmentPaymentStatus.UNPAID)

    val names = mapOf("BANK_SAB" to "البنك الأول (ساب)", "BANK_STC" to "STC Bank", "BANK_BARQ" to "برق",
        "BANK_EMIRATES_NBD" to "بنك الإمارات دبي الوطني", "BANK_ALRAJHI" to "الراجحي", "BANK_ALINMA" to "الإنماء", "BANK_SNB" to "البنك الأهلي")

    /** 9,100 in and 7,654.30 out, with every line a month can have. */
    fun month(): MonthFlow {
        fun parts(vararg lines: Pair<MonthItem, String>) = lines.map { (item, amount) -> MonthPart(item, SignedMoneyAmount(BigDecimal(amount), Currency.SAR)) }
        return MonthFlow(
            income = parts(MonthItem.SALARY to "8500.00", MonthItem.TRANSFERS_IN to "450.00", MonthItem.OTHER_INCOME to "100.00", MonthItem.DOUBTFUL to "50.00"),
            spendingChanges = parts(MonthItem.CARD_PURCHASES to "2310.00", MonthItem.MADA_PURCHASES to "1800.00", MonthItem.PREPAID_PURCHASES to "318.40",
                MonthItem.INSTALLMENTS to "1800.00", MonthItem.BILLS to "600.00", MonthItem.TRANSFERS_OUT to "500.00", MonthItem.CASH_AND_FEES to "450.00",
                MonthItem.DOUBTFUL to "25.90", MonthItem.RETURNED to "-150.00"),
            notIncome = parts(MonthItem.RETURNED to "150.00", MonthItem.OWN_ACCOUNTS to "3000.00"),
            notSpending = parts(MonthItem.CARD_REPAYMENTS to "1540.00", MonthItem.PREPAID_TOP_UPS to "400.00", MonthItem.FINANCING_PAID_OFF to "12500.00", MonthItem.OWN_ACCOUNTS to "3000.00"))
    }

    fun glance(): MoneyAtAGlance = MoneyAtAGlance.from(
        balances = listOf(balance("BANK_ALINMA", "1001", "2345.67", 130, moved = 3), balance("BANK_SAB", "1002", "87.65", 130, moved = 12),
            balance("BANK_STC", "1003", "24.68", 130, moved = 1), balance("BANK_BARQ", "1004", "0.12", 130),
            balance("BANK_EMIRATES_NBD", "1005", "0", 130, moved = 40), balance("BANK_SNB", "1006", "1987.60", 130, moved = 0)),
        owned = listOf("BANK_ALINMA" to "1001", "BANK_SAB" to "1002", "BANK_STC" to "1003", "BANK_BARQ" to "1004",
            "BANK_EMIRATES_NBD" to "1005", "BANK_SNB" to "1006", "BANK_ALRAJHI" to "1007").map { Bank(it.first) to it.second },
        month = month(),
        commitments = listOf(
            due("late", "سداد بطاقة منتهية", "1111.10", -2, CommitmentDashboardSource.CREDIT_CARD),
            due("d3", "سداد البطاقة •• 0001", "2222.20", 3, CommitmentDashboardSource.CREDIT_CARD),
            due("d4a", "اشتراك النادي", "99", 4), due("d4b", "قسط الأثاث", "333.30", 4), due("d5", "الإنترنت", "210", 5),
            due("d6", "تمويل السيارة", "1444.40", 6), due("d10", "الكهرباء", "155.50", 10), due("d11", "الماء", "44.40", 11),
            due("d14", "الجوال", "120", 14), due("d19", "التأمين", "600", 19), due("d23", "إيجار المستودع", "700", 23),
            due("d25", "مدرسة", "800", 25), due("d28", "تطبيق", "35", 28), due("d30", "اشتراك سنوي", "400", 30)),
        today = today, monthEnd = period.endDateExclusive.minusDays(1))

    fun state(): DashboardUiState {
        val current = CurrentAccountSummary.of(Currency.SAR, salary = money("9000"), otherIncome = money("100"), externalTransfersIn = money("0"),
            selfTransfersIn = money("0"), creditCardPayments = money("0"), billPayments = money("600"), externalTransfersOut = money("500"),
            cashWithdrawals = money("400"), posPurchases = money("1800"), fees = money("50"), loanRepayments = money("1800"),
            selfTransfersOut = money("0"), accountRefunds = money("0"))
        return DashboardUiState(loading = false, period = period, glance = glance(), currentAccount = current,
            accountsFleet = AccountsSummary.fromSummaries(listOf(Bank("BANK_SNB") to "1006"), listOf(current)),
            summary = MonthlyFinancialSummary(period, Currency.SAR, money("3850"), money("150"), signed("3700"), money("12000"), money("1000"),
                money("500"), money("2200"), money("400"), money("1000"), 0, 0),
            smsPermissionGranted = true)
    }

    private val facilities: CreditFacilitiesOverview by lazy {
        val zone = ZoneId.systemDefault()
        fun facility(bank: String, last4: String, spent: String, available: String, due: String, inDays: Long): CreditFacilityOverview {
            val said = today.minusDays(12).atStartOfDay(zone).toInstant()
            val row = CreditCardDashboardRow(Bank(bank), last4, signed(spent), signed(spent), null,
                CreditCardBalanceSnapshot(money(available), money(due), today.plusDays(inDays), said, said))
            return CreditFacilityOverview(Bank(bank), row, emptyList(), StatementDueSnapshot(money(due), said, today.plusDays(inDays)),
                signed(spent), signed(spent), null, null, Currency.SAR)
        }
        // The first has a statement and purchases after it: two payments on two days.
        val first = facility("BANK_SNB", "4417", "1186.40", "12573.60", "1240", 3).let {
            it.copy(statementLeft = money("1240"), beforeClose = StatementDueSnapshot(money("300"), it.facilityDue!!.updatedAt, today.plusDays(4)), currentOwed = signed("1540")) }
        CreditFacilitiesOverview(listOf(first, facility("BANK_ALINMA", "2093", "364.25", "7225.25", "410.50", 4),
            facility("BANK_SAB", "8820", "759.35", "3540.65", "700", 26)),
            listOf(DebitCardOverview(Bank("BANK_SNB"), "5530", "•• 5530", "الجاري •• 1006", "1006", CardNetwork.MADA, signed("940.15"), null)), Currency.SAR,
            listOf(PrepaidCardOverview(CardOwnershipKey.of(Bank("BANK_ALINMA"), "6671"), Bank("BANK_ALINMA"), "6671", "بطاقة السفر",
                listOf(currency(Currency.USD, "1250", "318.40", "931.60", 2), currency(Currency.EUR, "400", "120", "280", 9)), emptySet())))
    }

    private fun currency(of: Currency, topUps: String, spent: String, left: String, daysOld: Long) = PrepaidCardCurrencyOverview(of, Money.of(topUps, of), Money.of(spent, of),
        Money.zero(of), SignedMoneyAmount.difference(Money.of(topUps, of), Money.of(spent, of)), Money.of(left, of), today.minusDays(daysOld).atStartOfDay(ZoneId.systemDefault()).toInstant())

    private val loans = LoansOverview(listOf(
        loan("BANK_ALRAJHI", LoanType.AUTO, "تمويل السيارة", "55100", "1450"), loan("BANK_SNB", LoanType.PERSONAL, "التمويل الشخصي", "98900", "2150"),
        // Its bank says what was granted and never what is left.
        loan("BANK_D360", LoanType.PERSONAL, "تمويل نقدي", "3420", "380").copy(remainingBalance = null, principalLeft = money("128450.75"))), null, Currency.SAR,
        finished = listOf(loan("BANK_STC", LoanType.PERSONAL, "تمويل قديم", "0", "500").copy(recordedPaid = money("6000"),
            end = LoanEnd(today.minusDays(70).atStartOfDay(ZoneId.systemDefault()).toInstant(), today.minusDays(70), LoanEndReason.PAID_DOWN))))

    private fun loan(bank: String, type: LoanType, name: String, left: String, installment: String) = LoanOverview(Bank(bank), type, name, money(left),
        today.minusDays(20).atStartOfDay(ZoneId.systemDefault()).toInstant(), money(installment), today.minusDays(20).atStartOfDay(ZoneId.systemDefault()).toInstant(), signed("0"), null, asOf = today)

    /**
     * Three credit cards (one with two payments), three loans (one with a late installment and another before the period ends), pay-later
     * orders and an account whose worked-out shortfall is too old to count, beside the rest: every page has what a real one has.
     */
    fun full(): DashboardUiState {
        fun card(bank: String, last4: String, amount: String, inDays: Long, closing: Boolean = false) =
            due("credit:$bank:$last4" + if (closing) "#${today.plusDays(inDays)}" else "", "سداد البطاقة •• $last4", amount, inDays, CommitmentDashboardSource.CREDIT_CARD)
        fun installment(bank: String, type: LoanType, name: String, amount: String, inDays: Long) =
            due("loan-$bank", name, amount, inDays, CommitmentDashboardSource.LOAN).copy(loanKey = LoanOwnershipKey.of(Bank(bank), type))
        fun order(id: String, name: String, amount: String, inDays: Long, number: Int, left: String) = due("schedule:$id", name, amount, inDays, CommitmentDashboardSource.SCHEDULE)
            .copy(scheduleId = id, installmentNumber = number, installmentCount = 4, scheduleRemaining = money(left))
        val rows = listOf(card("BANK_SNB", "4417", "1240", 3), card("BANK_SNB", "4417", "300", 4, closing = true), card("BANK_ALINMA", "2093", "410.50", 4),
            card("BANK_SAB", "8820", "700", 26), card("BANK_ALINMA", "2093", "615.25", -20).copy(key = "credit:BANK_ALINMA:2093:paid", status = CommitmentPaymentStatus.PAID),
            due("overdraft:BANK_STC:1008", "حساب STC Bank •• 1008", "250", 0, CommitmentDashboardSource.ACCOUNT_OVERDRAFT)
                .copy(expectedDate = null, accountKey = "BANK_STC:1008", referenceAsOf = today.minusDays(45)),
            installment("BANK_SNB", LoanType.PERSONAL, "التمويل الشخصي", "2150", -33).copy(key = "loan-BANK_SNB-before"),
            installment("BANK_SNB", LoanType.PERSONAL, "التمويل الشخصي", "2150", -2), installment("BANK_ALRAJHI", LoanType.AUTO, "تمويل السيارة", "1450", 4),
            installment("BANK_D360", LoanType.PERSONAL, "تمويل نقدي", "380", 9),
            order("tamara:1", "متجر الأثاث المنزلي", "300", 4, 2, "900"), order("tabby:1", "متجر الجوالات", "250", 6, 1, "1000"), order("tamara:2", "متجر الرياضة", "145", 10, 3, "290"),
            due("u1", "اشتراك النادي", "99", 4).copy(userCommitmentId = "u1"), due("u2", "الإنترنت", "230", 15).copy(userCommitmentId = "u2", previousAmount = money("210")),
            due("u3", "الكهرباء", "320.40", -6).copy(status = CommitmentPaymentStatus.PAID, userCommitmentId = "u3"),
            order("tabby:2", "متجر الألعاب", "75", -4, 1, "225").copy(status = CommitmentPaymentStatus.UNSEEN))
        val base = state()
        val accounts = base.glance!!.banks.flatMap { bank -> bank.accounts.map { bank.bank to it } }
        val zero = money("0")
        val glance = MoneyAtAGlance.from(
            balances = accounts.map { (bank, cash) -> AccountBalance(bank, cash.maskedNumber, cash.balance, cash.asOf, signed("0"), lastMovement = cash.lastMovement) },
            owned = accounts.map { (bank, cash) -> bank to cash.maskedNumber } + (Bank("BANK_ALRAJHI") to "1007"),
            month = month(), commitments = rows, today = today, monthEnd = period.endDateExclusive.minusDays(1), cards = MoneyAtAGlance.cards(facilities))
        val owned = facilities.facilities.map { OwnedCardUi(it.bank, it.primaryLast4) } + facilities.debitCards.map { OwnedCardUi(it.bank, it.last4) } +
            facilities.prepaidCards.map { OwnedCardUi(it.bank, it.last4) }
        return base.copy(glance = glance, ownedCards = owned, creditFacilities = facilities, loansOverview = loans, commitmentsOverview = CommitmentsOverview(rows, zero, zero, zero, Currency.SAR),
            ownedAccounts = accounts.map { (bank, cash) -> OwnedAccountUi(bank, cash.maskedNumber, periodSummary = base.currentAccount,
                balance = AccountBalance(bank, cash.maskedNumber, cash.balance, cash.asOf, signed("0"), lastMovement = cash.lastMovement)) })
    }
}
