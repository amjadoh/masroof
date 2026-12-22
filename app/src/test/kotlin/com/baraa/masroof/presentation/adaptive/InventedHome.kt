package com.baraa.masroof.presentation.adaptive

import com.baraa.masroof.application.dashboard.AccountBalance
import com.baraa.masroof.application.dashboard.AccountsSummary
import com.baraa.masroof.application.dashboard.CommitmentDashboardRow
import com.baraa.masroof.application.dashboard.CommitmentDashboardSource
import com.baraa.masroof.application.dashboard.CommitmentPaymentStatus
import com.baraa.masroof.application.dashboard.CurrentAccountSummary
import com.baraa.masroof.application.dashboard.MoneyAtAGlance
import com.baraa.masroof.application.dashboard.MonthFlow
import com.baraa.masroof.application.dashboard.MonthlyFinancialSummary
import com.baraa.masroof.application.dashboard.SignedMoneyAmount
import com.baraa.masroof.core.money.Currency
import com.baraa.masroof.core.money.Money
import com.baraa.masroof.domain.model.Bank
import com.baraa.masroof.domain.period.FinancialPeriod
import com.baraa.masroof.presentation.dashboard.DashboardUiState
import java.time.LocalDate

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
}
