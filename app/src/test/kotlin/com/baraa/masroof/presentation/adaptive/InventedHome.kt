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
import com.baraa.masroof.application.dashboard.MonthlyFinancialSummary
import com.baraa.masroof.application.dashboard.PrepaidCardOverview
import com.baraa.masroof.application.dashboard.SignedMoneyAmount
import com.baraa.masroof.application.dashboard.StatementDueSnapshot
import com.baraa.masroof.core.money.Currency
import com.baraa.masroof.core.money.Money
import com.baraa.masroof.domain.model.Bank
import com.baraa.masroof.domain.model.CardNetwork
import com.baraa.masroof.domain.model.LoanType
import com.baraa.masroof.domain.period.FinancialPeriod
import com.baraa.masroof.presentation.dashboard.DashboardUiState
import com.baraa.masroof.presentation.dashboard.LoanOwnershipKey
import com.baraa.masroof.presentation.dashboard.OwnedAccountUi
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

    fun glance(): MoneyAtAGlance = MoneyAtAGlance.from(
        balances = listOf(balance("BANK_ALINMA", "1001", "2345.67", 130, moved = 3), balance("BANK_SAB", "1002", "87.65", 130, moved = 12),
            balance("BANK_STC", "1003", "24.68", 130, moved = 1), balance("BANK_BARQ", "1004", "0.12", 130),
            balance("BANK_EMIRATES_NBD", "1005", "0", 130, moved = 40), balance("BANK_SNB", "1006", "1987.60", 130, moved = 0)),
        owned = listOf("BANK_ALINMA" to "1001", "BANK_SAB" to "1002", "BANK_STC" to "1003", "BANK_BARQ" to "1004",
            "BANK_EMIRATES_NBD" to "1005", "BANK_SNB" to "1006", "BANK_ALRAJHI" to "1007").map { Bank(it.first) to it.second },
        month = MonthFlow(money("9100"), money("7654.30")),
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
        CreditFacilitiesOverview(listOf(facility("BANK_SNB", "4417", "1186.40", "12573.60", "1240", 3), facility("BANK_ALINMA", "2093", "364.25", "7225.25", "410.50", 4),
            facility("BANK_SAB", "8820", "759.35", "3540.65", "700", 26)),
            listOf(DebitCardOverview(Bank("BANK_SNB"), "5530", "•• 5530", "الجاري •• 1006", "1006", CardNetwork.MADA, signed("940.15"), null)), Currency.SAR,
            listOf(PrepaidCardOverview("p", Bank("BANK_ALINMA"), "6671", "بطاقة السفر", emptyList(), emptySet())))
    }

    private val loans = LoansOverview(listOf(
        loan("BANK_ALRAJHI", LoanType.AUTO, "تمويل السيارة", "55100", "1450"), loan("BANK_SNB", LoanType.PERSONAL, "التمويل الشخصي", "98900", "2150"),
        loan("BANK_D360", LoanType.PERSONAL, "تمويل نقدي", "3420", "380")), null, Currency.SAR,
        finished = listOf(loan("BANK_STC", LoanType.PERSONAL, "تمويل قديم", "0", "500").copy(recordedPaid = money("6000"),
            end = LoanEnd(today.minusDays(70).atStartOfDay(ZoneId.systemDefault()).toInstant(), today.minusDays(70), LoanEndReason.PAID_DOWN))))

    private fun loan(bank: String, type: LoanType, name: String, left: String, installment: String) = LoanOverview(Bank(bank), type, name, money(left),
        today.minusDays(20).atStartOfDay(ZoneId.systemDefault()).toInstant(), money(installment), today.minusDays(20).atStartOfDay(ZoneId.systemDefault()).toInstant(), signed("0"), null, asOf = today)

    /** Three credit cards, three loans (one of them late) and pay-later orders beside the rest, so every page has what a real one has. */
    fun full(): DashboardUiState {
        fun card(key: String, last4: String, amount: String, inDays: Long) = due(key, "سداد البطاقة •• $last4", amount, inDays, CommitmentDashboardSource.CREDIT_CARD)
        fun installment(bank: String, type: LoanType, name: String, amount: String, inDays: Long) =
            due("loan-$bank", name, amount, inDays, CommitmentDashboardSource.LOAN).copy(loanKey = LoanOwnershipKey.of(Bank(bank), type))
        fun order(id: String, name: String, amount: String, inDays: Long, number: Int, left: String) = due("schedule:$id", name, amount, inDays, CommitmentDashboardSource.SCHEDULE)
            .copy(scheduleId = id, installmentNumber = number, installmentCount = 4, scheduleRemaining = money(left))
        val rows = listOf(card("c1", "4417", "1240", 3), card("c2", "2093", "410.50", 4), card("c3", "8820", "700", 26),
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
            month = MonthFlow(money("9100"), money("7654.30")), commitments = rows, today = today, monthEnd = period.endDateExclusive.minusDays(1), cards = MoneyAtAGlance.cards(facilities))
        return base.copy(glance = glance, creditFacilities = facilities, loansOverview = loans, commitmentsOverview = CommitmentsOverview(rows, zero, zero, zero, Currency.SAR),
            ownedAccounts = accounts.map { (bank, cash) -> OwnedAccountUi(bank, cash.maskedNumber, periodSummary = base.currentAccount,
                balance = AccountBalance(bank, cash.maskedNumber, cash.balance, cash.asOf, signed("0"), lastMovement = cash.lastMovement)) })
    }
}
