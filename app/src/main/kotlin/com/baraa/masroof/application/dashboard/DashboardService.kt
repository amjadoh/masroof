package com.baraa.masroof.application.dashboard

import com.baraa.masroof.application.locale.AppLocaleRepository
import com.baraa.masroof.core.money.Currency
import com.baraa.masroof.domain.period.FinancialPeriod
import com.baraa.masroof.domain.period.FinancialPeriodPolicy
import com.baraa.masroof.domain.repository.FinancialTransactionRepository
import com.baraa.masroof.domain.repository.RawSmsRepository
import com.baraa.masroof.domain.repository.ReviewRepository
import com.baraa.masroof.domain.repository.AccountRegistryRepository
import com.baraa.masroof.domain.repository.CardRegistryRepository
import com.baraa.masroof.domain.repository.CommitmentRepository
import com.baraa.masroof.domain.repository.LoanRegistryRepository
import com.baraa.masroof.parsing.repository.ParsedEventRepository
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneId

data class DashboardOverview(
    val period: FinancialPeriod,
    val summary: MonthlyFinancialSummary,
    val currentAccount: CurrentAccountSummary,
    val spendingSplit: SpendingSplitSummary,
    /** All transactions in the selected period, newest first. */
    val transactions: List<com.baraa.masroof.domain.model.FinancialTransaction>,
    val creditFacilities: CreditFacilitiesOverview,
    val loansOverview: LoansOverview? = null,
    val commitmentsOverview: CommitmentsOverview = CommitmentsOverview.empty(),
    val merchantSpending: MerchantSpendingOverview = MerchantSpendingOverview.empty(),
    val dailySpendingTrend: DailySpendingTrend = DailySpendingTrend.empty(period),
    val spendingTrends: DashboardSpendingTrends? = null,
    val bankHierarchy: BankHierarchyOverview? = null,
    val accountsFleet: AccountsSummary? = null,
    val ownedAccountPeriodSummaries: List<OwnedAccountPeriodSummary>,
    val flowDetailGrouping: CurrentAccountFlowDetailGrouping,
    /** Transaction id → owned account container ids (SMS-resolved, SingleAccount scope). */
    val transactionAccountInvolvement: Map<String, Set<String>> = emptyMap(),
    /** Transaction id → card keys (`bankId:last4`) from parsed SMS card refs. */
    val transactionCardInvolvement: Map<String, Set<String>> = emptyMap(),
    /** Transaction id → loan container ids for SMS-attributed loan repayments. */
    val transactionLoanInvolvement: Map<String, Set<String>> = emptyMap(),
    val transactionDebitSpendInvolvement: Map<String, Set<String>> = emptyMap(),
    /** Transaction id → display facts (card last4, effective type, SAR equivalent). */
    val transactionFacts: Map<String, DashboardTransactionFacts> = DashboardTransactionFactsBuilder.build(
        transactions = transactions,
        cardInvolvement = transactionCardInvolvement,
        loanInvolvement = transactionLoanInvolvement,
    ),
    /** Container ids of owned registry accounts, for account filtering. */
    val ownedAccountContainerIds: Set<String> = emptySet(),
    val isCurrentPeriod: Boolean,
    val labSarEquivalents: Map<String, com.baraa.masroof.core.money.Money> = emptyMap(),
    /** Owned accounts with a confirmed opening balance: opening + cash position since its day. */
    val accountBalances: List<AccountBalance> = emptyList(),
    /** Money named by messages that could not be read completely; already inside [accountBalances]. */
    val doubtfulMovements: List<DoubtfulMovement> = emptyList(),
    val zoneId: ZoneId = ZoneId.systemDefault(),
    /**
     * Commitment rows of the following period, loaded only for the current period when the next
     * [MoneyAtAGlance.UPCOMING_DAYS] days reach into it. Empty otherwise.
     */
    val nextPeriodCommitmentRows: List<CommitmentDashboardRow> = emptyList(),
)

/**
 * Application service that loads period transactions and builds a dashboard projection.
 *
 * SMS evidence comes from [evidenceSource] — by default the bounded [DashboardEvidenceScope],
 * never a whole-history ParsedEvent scan. Loading is read-only; exchange-rate persistence
 * belongs to `ExchangeRateEnrichmentWorkflow`.
 */
class DashboardService(
    private val financialTransactionRepository: FinancialTransactionRepository,
    private val reviewRepository: ReviewRepository,
    parsedEventRepository: ParsedEventRepository,
    rawSmsRepository: RawSmsRepository,
    private val appLocaleRepository: AppLocaleRepository,
    private val accountRegistryRepository: AccountRegistryRepository,
    private val cardRegistryRepository: CardRegistryRepository,
    private val loanRegistryRepository: LoanRegistryRepository,
    private val commitmentRepository: CommitmentRepository,
    private val sarEquivalentResolver: TransactionSarEquivalentResolver,
    private val zoneId: ZoneId = ZoneId.systemDefault(),
    private val clock: Clock = Clock.systemDefaultZone(),
    private val primaryCurrency: Currency = Currency.SAR,
    private val evidenceSource: DashboardEvidenceSource = DashboardEvidenceScope(
        financialTransactionRepository = financialTransactionRepository,
        parsedEventRepository = parsedEventRepository,
        rawSmsRepository = rawSmsRepository,
    ),
    private val openingBalances: AccountOpeningBalanceSource = AccountOpeningBalanceSource { emptyList() },
    private val cardDueSource: CardDueSource = CardDueSource.NONE,
    private val doubtfulMovements: DoubtfulMovementSource = DoubtfulMovementSource.NONE,
    private val paymentSchedules: com.baraa.masroof.application.commitment.PaymentScheduleSource =
        com.baraa.masroof.application.commitment.PaymentScheduleSource.NONE,
    private val loanMarks: LoanMarkStore = LoanMarkStore.NONE,
    private val onLoansRead: (LoansOverview) -> Unit = {},
    private val names: DueNames = DueNames.PLAIN,
    private val computeDispatcher: kotlinx.coroutines.CoroutineDispatcher = kotlinx.coroutines.Dispatchers.Default,
) : DashboardOverviewLoader {
    private val projectionBuilder by lazy {
        DashboardProjectionBuilder(
            financialTransactionRepository = financialTransactionRepository,
            reviewRepository = reviewRepository,
            accountRegistryRepository = accountRegistryRepository,
            cardRegistryRepository = cardRegistryRepository,
            loanRegistryRepository = loanRegistryRepository,
            commitmentRepository = commitmentRepository,
            appLocaleRepository = appLocaleRepository,
            sarEquivalentResolver = sarEquivalentResolver,
            evidenceSource = evidenceSource,
            zoneId = zoneId,
            clock = clock,
            primaryCurrency = primaryCurrency,
            openingBalances = openingBalances,
            cardDueSource = cardDueSource,
            doubtfulMovements = doubtfulMovements,
            paymentSchedules = paymentSchedules,
            loanMarks = loanMarks,
            onLoansRead = onLoansRead,
            names = names,
        )
    }

    // Callers run in viewModelScope (Main); mapping and every builder/calculator belong off the UI thread.
    override suspend fun loadOverview(period: FinancialPeriod): DashboardOverview = kotlinx.coroutines.withContext(computeDispatcher) {
        val startInclusive = FinancialPeriodPolicy.toInclusiveStartInstant(period.startDate, zoneId)
        val endExclusive = FinancialPeriodPolicy.toExclusiveEndInstant(period.endDateExclusive, zoneId)
        val transactions = financialTransactionRepository.listOccurredBetween(
            startInclusive = startInclusive,
            endExclusive = endExclusive,
        )
        val overview = projectionBuilder.build(period = period, transactions = transactions)
        val ahead = aheadPeriod(period, LocalDate.now(clock)) ?: return@withContext overview
        // "الجاي عليك خلال 30 يوم" reaches past this period's end: its dues are read from the next period, the same
        // way the reminder worker reads them.
        val next = projectionBuilder.commitmentRows(ahead, financialTransactionRepository.listOccurredBetween(
            startInclusive = FinancialPeriodPolicy.toInclusiveStartInstant(ahead.startDate, zoneId),
            endExclusive = FinancialPeriodPolicy.toExclusiveEndInstant(ahead.endDateExclusive, zoneId),
        ), overview.accountBalances)
        overview.copy(nextPeriodCommitmentRows = next)
    }

    companion object {
        /** The period after [period] when [period] holds [today] and the upcoming window ends beyond it; else null. */
        fun aheadPeriod(period: FinancialPeriod, today: LocalDate): FinancialPeriod? {
            if (today.isBefore(period.startDate) || !today.isBefore(period.endDateExclusive)) return null
            if (today.plusDays(MoneyAtAGlance.UPCOMING_DAYS).isBefore(period.endDateExclusive)) return null
            return FinancialPeriodPolicy.next(period)
        }
    }

    suspend fun loadCurrentOverview(): DashboardOverview =
        loadOverview(FinancialPeriodPolicy.periodContaining(LocalDate.now(clock)))
}
