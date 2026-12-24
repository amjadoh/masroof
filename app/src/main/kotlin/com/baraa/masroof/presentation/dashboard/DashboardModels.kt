package com.baraa.masroof.presentation.dashboard

import androidx.compose.ui.graphics.vector.ImageVector
import com.baraa.masroof.R
import com.baraa.masroof.application.dashboard.BankHierarchyOverview
import com.baraa.masroof.application.dashboard.CommitmentsOverview
import com.baraa.masroof.application.dashboard.CreditFacilitiesOverview
import com.baraa.masroof.application.dashboard.LoansOverview
import com.baraa.masroof.application.dashboard.AccountsSummary
import com.baraa.masroof.application.dashboard.DashboardLayoutSnapshot
import com.baraa.masroof.application.dashboard.DailySpendingTrend
import com.baraa.masroof.presentation.common.MasroofIcons
import com.baraa.masroof.application.dashboard.CurrentAccountSummary
import com.baraa.masroof.application.dashboard.MonthlyFinancialSummary
import com.baraa.masroof.application.dashboard.MerchantSpendingOverview
import com.baraa.masroof.application.dashboard.SpendingSplitSummary
import com.baraa.masroof.core.money.Money
import com.baraa.masroof.domain.model.Bank
import com.baraa.masroof.domain.model.ExchangeRateSource
import com.baraa.masroof.domain.model.FinancialTransactionType
import com.baraa.masroof.domain.period.FinancialPeriod
import java.math.BigDecimal
import java.time.LocalDate

data class UnknownCardCandidateUi(
    val bank: Bank,
    val last4: String,
)

/** Confirmed owned card — can offer «stop tracking». */
data class OwnedCardUi(
    val bank: Bank,
    val last4: String,
    val displayName: String? = null,
    val cardNetwork: com.baraa.masroof.domain.model.CardNetwork? = null,
    val cardRole: com.baraa.masroof.domain.model.CardRole? = null,
    val parentCardLast4: String? = null,
)

data class OwnedAccountUi(
    val bank: Bank,
    val maskedNumber: String,
    val displayName: String? = null,
    val periodSummary: CurrentAccountSummary? = null,
    /** Present only when the account has a confirmed opening balance. */
    val balance: com.baraa.masroof.application.dashboard.AccountBalance? = null,
)

enum class TransactionDirectionUi {
    OUTWARD,
    INWARD,
    INCOME,
    TRANSFER_IN,
    NEUTRAL,
}

data class TransactionSmsEvidenceUi(
    val body: String,
    val sender: String?,
    val provenance: com.baraa.masroof.application.interpretation.InterpretationProvenance? = null,
)

data class TransactionPreviewUi(
    val id: String,
    /** Merchant/counterparty when present; Compose falls back to Arabic type label when null. */
    val title: String?,
    val amount: Money,
    val localDate: LocalDate,
    val amountLabel: String,
    val dateLabel: String,
    val type: FinancialTransactionType,
    val typeLabelResHint: FinancialTransactionType,
    val direction: TransactionDirectionUi,
    val cardLast4: String?,
    val sourceContainerId: String? = null,
    val destinationContainerId: String? = null,
    /** Lowercase merchant/counterparty text for in-memory search. */
    val searchText: String,
    val sarEquivalent: Money? = null,
    val appliedExchangeRate: BigDecimal? = null,
    val exchangeRateSource: ExchangeRateSource? = null,
)

/**
 * Money a message named but the app could not read completely ("مشكوك"): counted in the figures, not a posted
 * transaction. [id] is its line in the automatic decisions log, so one tap can send the message back to be fixed.
 */
data class DoubtfulMovementUi(
    val id: String,
    val amount: Money,
    val localDate: LocalDate,
    val incoming: Boolean,
    val bankId: String?,
    val accountLast4: String?,
)

/** What a one-touch type change replaced, so it can be put back. [token] changes with every change so the undo bar shows again. */
data class ReclassifyUndo(val transactionId: String, val previousType: FinancialTransactionType, val newType: FinancialTransactionType, val token: Long)

data class DashboardUiState(
    val transactionListQuery: TransactionListFilterState = TransactionListFilterState(),
    val transactionListProjection: TransactionListProjectionUi = TransactionListProjectionUi(),
    /** True while the Transactions list searches every month, not just the open period. */
    val transactionListAllMonths: Boolean = false,
    /** Every month's rows (newest first), filled month by month after the user asks for all months. */
    val searchPool: List<TransactionPreviewUi> = emptyList(),
    val searchPoolLoading: Boolean = false,
    val searchPoolMonths: Int = 0,
    /** Cash, banks, in/out and the next dues, computed by the data layer ([MoneyAtAGlance]). */
    val glance: com.baraa.masroof.application.dashboard.MoneyAtAGlance? = null,
    /** In and out of the month before the one shown; null until loaded. */
    val previousTotals: PeriodTotals? = null,
    /** The last reclassify, kept so the screen can offer "undo" for a few seconds. */
    val lastReclassify: ReclassifyUndo? = null,
    val loading: Boolean = true,
    val period: FinancialPeriod? = null,
    val periodLabel: String = "",
    val periodAdjustmentHint: String? = null,
    val summary: MonthlyFinancialSummary? = null,
    val currentAccount: CurrentAccountSummary? = null,
    val spendingSplit: SpendingSplitSummary? = null,
    val creditFacilities: CreditFacilitiesOverview? = null,
    val loansOverview: LoansOverview? = null,
    val commitmentsOverview: CommitmentsOverview = CommitmentsOverview.empty(),
    /** Rows of the period after this one, which [glance] already looks ahead to: what a due of theirs opens and offers. */
    val nextPeriodRows: List<com.baraa.masroof.application.dashboard.CommitmentDashboardRow> = emptyList(),
    val merchantSpending: MerchantSpendingOverview = MerchantSpendingOverview.empty(),
    val dailySpendingTrend: DailySpendingTrend? = null,
    val spendingTrends: com.baraa.masroof.application.dashboard.DashboardSpendingTrends? = null,
    val bankHierarchy: BankHierarchyOverview? = null,
    val accountsFleet: AccountsSummary? = null,
    /** Every doubtful movement still standing, newest first, whatever the period: the home line's total is theirs. */
    val doubtfulMovements: List<DoubtfulMovementUi> = emptyList(),
    /** `bankId:maskedNumber` of each account the app added by itself, with the log line that takes it back. */
    val autoAddedAccounts: Map<String, String> = emptyMap(),
    val recentTransactions: List<TransactionPreviewUi> = emptyList(),
    val allTransactions: List<TransactionPreviewUi> = emptyList(),
    val isCurrentPeriod: Boolean = true,
    val error: DashboardError? = null,
    val reparsingStored: Boolean = false,
    val selectedTransactionId: String? = null,
    val labSelectedTransaction: TransactionPreviewUi? = null,
    val selectedTransactionSms: List<TransactionSmsEvidenceUi> = emptyList(),
    val selectedTransactionSmsLoading: Boolean = false,
    val reclassifying: Boolean = false,
    val reclassifyError: String? = null,
    val reclassifySuccess: Boolean = false,
    val ignoring: Boolean = false,
    val ignoreError: String? = null,
    val markingCommitment: Boolean = false,
    val markCommitmentError: String? = null,
    val markCommitmentSuccess: Boolean = false,
    val committedSourceTransactionIds: Set<String> = emptySet(),
    val unknownCards: List<UnknownCardCandidateUi> = emptyList(),
    val ownedCards: List<OwnedCardUi> = emptyList(),
    val ownedAccounts: List<OwnedAccountUi> = emptyList(),
    val ownedAccountContainerIds: Set<String> = emptySet(),
    val flowDetailGrouping: com.baraa.masroof.application.dashboard.CurrentAccountFlowDetailGrouping? = null,
    val transactionAccountInvolvement: Map<String, Set<String>> = emptyMap(),
    val transactionCardInvolvement: Map<String, Set<String>> = emptyMap(),
    val transactionLoanInvolvement: Map<String, Set<String>> = emptyMap(),
    val transactionDebitSpendInvolvement: Map<String, Set<String>> = emptyMap(),
    val smsPermissionGranted: Boolean = true,
    val dashboardLayout: DashboardLayoutSnapshot = DashboardLayoutSnapshot.default(),
    val customizeSheetOpen: Boolean = false,
    val customizeDraft: DashboardLayoutSnapshot? = null,
)

/** The row a due of [DashboardUiState.glance] came from, this period's or the next one's: what it opens and offers. */
internal fun DashboardUiState.commitmentRow(key: String): com.baraa.masroof.application.dashboard.CommitmentDashboardRow? =
    commitmentsOverview.rows.firstOrNull { it.key == key } ?: nextPeriodRows.firstOrNull { it.key == key }

enum class DashboardError {
    LOAD_FAILED,
}

enum class SmsRescanStatus {
    OK,
    ALREADY_UP_TO_DATE,
    NEEDS_REVIEW,
    NO_MESSAGES,
    NO_BANK_SMS,
    NO_TRANSACTIONS,
    PERMISSION_DENIED,
    FAILED,
}

object TransactionDirectionPresentation {
    fun icon(direction: TransactionDirectionUi): ImageVector =
        when (direction) {
            TransactionDirectionUi.OUTWARD -> MasroofIcons.externalOut
            TransactionDirectionUi.INWARD -> MasroofIcons.refunds
            TransactionDirectionUi.INCOME -> MasroofIcons.income
            TransactionDirectionUi.TRANSFER_IN -> MasroofIcons.externalIn
            TransactionDirectionUi.NEUTRAL -> MasroofIcons.selfTransfer
        }

    fun labelRes(direction: TransactionDirectionUi): Int =
        when (direction) {
            TransactionDirectionUi.OUTWARD -> R.string.dashboard_direction_out
            TransactionDirectionUi.INWARD -> R.string.dashboard_direction_in
            TransactionDirectionUi.INCOME -> R.string.dashboard_direction_income
            TransactionDirectionUi.TRANSFER_IN -> R.string.dashboard_direction_transfer_in
            TransactionDirectionUi.NEUTRAL -> R.string.dashboard_direction_neutral
        }
}

object TransactionTypePresentation {
    fun direction(type: FinancialTransactionType): TransactionDirectionUi =
        when (type) {
            FinancialTransactionType.EXPENSE,
            FinancialTransactionType.FEE,
            FinancialTransactionType.EXTERNAL_TRANSFER_OUT,
            FinancialTransactionType.CREDIT_CARD_PAYMENT,
            FinancialTransactionType.CASH_WITHDRAWAL,
            FinancialTransactionType.BILL_PAYMENT,
            FinancialTransactionType.LOAN_REPAYMENT,
            -> TransactionDirectionUi.OUTWARD

            FinancialTransactionType.INCOME,
            -> TransactionDirectionUi.INCOME

            FinancialTransactionType.EXTERNAL_TRANSFER_IN,
            -> TransactionDirectionUi.TRANSFER_IN

            FinancialTransactionType.REFUND,
            -> TransactionDirectionUi.INWARD

            FinancialTransactionType.SELF_TRANSFER,
            FinancialTransactionType.ADJUSTMENT,
            FinancialTransactionType.UNKNOWN,
            -> TransactionDirectionUi.NEUTRAL
        }
}

object ExchangeRateSourcePresentation {
    fun labelRes(source: ExchangeRateSource): Int =
        when (source) {
            ExchangeRateSource.SMS -> R.string.exchange_rate_source_sms
            ExchangeRateSource.HISTORICAL_MERCHANT -> R.string.exchange_rate_source_historical_merchant
            ExchangeRateSource.MARKET -> R.string.exchange_rate_source_market
        }
}

data class PeriodTotals(
    val forPeriod: com.baraa.masroof.domain.period.FinancialPeriod,
    val inflow: com.baraa.masroof.core.money.Money?,
    val outflow: com.baraa.masroof.core.money.Money?,
)
