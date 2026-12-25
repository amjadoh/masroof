package com.baraa.masroof.instrumentation

import com.baraa.masroof.application.dashboard.*
import com.baraa.masroof.application.notification.*
import com.baraa.masroof.application.logging.*
import com.baraa.masroof.application.update.*
import com.baraa.masroof.core.money.Currency
import com.baraa.masroof.core.money.Money
import com.baraa.masroof.domain.ids.FinancialContainerIdFactory
import com.baraa.masroof.domain.model.*
import com.baraa.masroof.domain.period.FinancialPeriod
import com.baraa.masroof.presentation.dashboard.*
import com.baraa.masroof.presentation.settings.*
import com.baraa.masroof.presentation.review.*
import com.baraa.masroof.presentation.notification.*
import com.baraa.masroof.R
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** Synthetic facts from the approved prototype; never reads the installed ledger. */
internal object FidelityFixtures {
    private val bank = Bank.BANK_ALJAZIRA
    private val zone = ZoneId.of("Asia/Riyadh")
    private val period = FinancialPeriod(LocalDate.parse("2026-09-27"), LocalDate.parse("2026-10-27"))
    private fun money(value: String) = Money.of(value, Currency.SAR)
    private fun signed(value: String) = SignedMoneyAmount.of(money(value))
    private fun account(number: String) = FinancialContainerIdFactory.accountId(bank, number)
    private fun card(number: String) = FinancialContainerIdFactory.cardId(bank, number)
    private data class Row(val id: Int, val name: String, val type: FinancialTransactionType, val amount: String,
        val day: String, val account: String? = null, val card: String? = null, val destination: String? = null)
    private val rows = listOf(
        Row(1,"الراتب",FinancialTransactionType.INCOME,"12000","2026-09-27","3001"),
        Row(2,"حوالة واردة",FinancialTransactionType.EXTERNAL_TRANSFER_IN,"1000","2026-09-28","3001"),
        Row(3,"سداد البطاقة الائتمانية",FinancialTransactionType.CREDIT_CARD_PAYMENT,"2200","2026-09-29","3001","7271"),
        Row(4,"القرض الشخصي",FinancialTransactionType.LOAN_REPAYMENT,"1800","2026-09-27","3001"),
        Row(5,"AMAZON",FinancialTransactionType.EXPENSE,"900","2026-10-03","3001","4421"),
        Row(6,"AMAZON",FinancialTransactionType.EXPENSE,"500","2026-10-07","3001","4421"),
        Row(7,"AMAZON",FinancialTransactionType.REFUND,"150","2026-10-09","3001","4421"),
        Row(8,"TAMIMI",FinancialTransactionType.EXPENSE,"200","2026-10-04","3001","4421"),
        Row(9,"TAMIMI",FinancialTransactionType.EXPENSE,"200","2026-10-08","3001","4421"),
        Row(10,"NOON",FinancialTransactionType.EXPENSE,"800","2026-10-02",card="7271"),
        Row(11,"NOON",FinancialTransactionType.EXPENSE,"600","2026-10-06",card="8842"),
        Row(12,"فاتورة الإنترنت",FinancialTransactionType.BILL_PAYMENT,"200","2026-10-05","3001"),
        Row(13,"فاتورة الكهرباء",FinancialTransactionType.BILL_PAYMENT,"400","2026-10-09","3001"),
        Row(14,"حوالة صادرة",FinancialTransactionType.EXTERNAL_TRANSFER_OUT,"500","2026-10-01","3001"),
        Row(15,"سحب نقدي",FinancialTransactionType.CASH_WITHDRAWAL,"400","2026-10-06","3001","4421"),
        Row(16,"رسوم بنكية",FinancialTransactionType.FEE,"50","2026-10-02","3001"),
        Row(17,"من الجاري إلى الادخار",FinancialTransactionType.SELF_TRANSFER,"1000","2026-10-08","3001",destination="5002"),
    )
    private fun transaction(row: Row): FinancialTransaction {
        val inward = row.type in listOf(FinancialTransactionType.INCOME, FinancialTransactionType.EXTERNAL_TRANSFER_IN, FinancialTransactionType.REFUND)
        val source = if (inward) null else row.account?.let(::account) ?: row.card?.let(::card)
        val destination = if (inward) row.account?.let(::account) ?: row.card?.let(::card) else row.destination?.let(::account)
        return FinancialTransaction("ref-${row.id}",row.type,money(row.amount),LocalDate.parse(row.day).atStartOfDay(zone).toInstant(),
            source,destination,if (row.name in listOf("AMAZON","NOON","TAMIMI")) row.name else null,null,null,emptyList(), occurredAtZone = zone.id)
    }
    private val transactions = rows.map(::transaction)
    private fun trend(selected: List<FinancialTransaction>, outflows: Boolean = false) = DailySpendingTrendBuilder.build(
        period, selected, emptyList(), Currency.SAR, emptyMap(), zone, LocalDate.parse("2026-10-10"), outflows)
    private fun summary(saving: Boolean = false) = CurrentAccountSummary.of(Currency.SAR,
        salary = money(if(saving)"0" else "12000"), otherIncome=money("0"), externalTransfersIn=money(if(saving)"0" else "1000"),
        selfTransfersIn=money(if(saving)"1000" else "0"), creditCardPayments=money(if(saving)"0" else "2200"),
        billPayments=money(if(saving)"0" else "600"), externalTransfersOut=money(if(saving)"0" else "500"),
        cashWithdrawals=money(if(saving)"0" else "400"), posPurchases=money(if(saving)"0" else "1800"),
        fees=money(if(saving)"0" else "50"), loanRepayments=money(if(saving)"0" else "1800"),
        selfTransfersOut=money(if(saving)"0" else "1000"), accountRefunds=money(if(saving)"0" else "150"))

    fun financial(): DashboardUiState {
        val current = summary()
        val saving = summary(true)
        val ordinary = trend(transactions)
        val overall = trend(transactions, true)
        val perCard = listOf("7271","8842","4421").associate { number ->
            "${bank.id}:$number" to trend(transactions.filterIndexed { i, _ -> rows[i].card == number }, outflows = number == "4421") }
        val registryAccounts = listOf(AccountRegistryEntry.forTest(bank, "3001"), AccountRegistryEntry.forTest(bank, "5002"))
        val accountContext = DashboardProjectionContext(period, period.endDateExclusive.atStartOfDay(zone).toInstant(),
            LocalDate.parse("2026-10-10"), DashboardEvidence.EMPTY, transactions, emptyMap(), 0, registryAccounts,
            setOf(account("3001"), account("5002")), setOf("3001", "5002"), emptyList(), emptyList(),
            DebitCardScopeFacts(setOf(card("4421")), mapOf(card("4421") to account("3001"))), java.util.Locale.ENGLISH, zone, Currency.SAR)
        val accountTrends = AccountDailySpendingTrendsBuilder.build(accountContext,
            AccountTransactionInvolvementResolver.buildIndex(transactions, emptyList(), registryAccounts, accountContext.debitCardScope),
            setOf("${bank.id}:7271", "${bank.id}:8842"))
        val snapshot = CreditCardBalanceSnapshot(money("5000"),money("2200"),LocalDate.parse("2026-10-15"),
            Instant.parse("2026-10-02T07:00:00Z"),Instant.parse("2026-10-02T07:00:00Z"))
        val primary = CreditCardDashboardRow(bank,"7271",signed("800"),signed("800"),"2 أكتوبر — 1 نوفمبر",snapshot)
        val child = primary.copy(last4="8842",statementSpendingNet=signed("600"),salaryPeriodSpendingNet=signed("600"),snapshot=null)
        val facility = CreditFacilityOverview(bank,primary,listOf(child),StatementDueSnapshot(money("2200"),snapshot.updatedAt,snapshot.dueDate),
            signed("1400"),signed("1400"),primary.statementPeriodLabel,null,Currency.SAR)
        val mada = DebitCardOverview(bank,"4421","مدى •• 4421","الجاري •• 3001","3001",CardNetwork.MADA,signed("2050"),null)
        val allCards = CreditFacilitiesOverview(listOf(facility),listOf(mada),Currency.SAR)
        val configurableTrends = DashboardSpendingTrendsBuilder.build(accountContext,
            AccountsDashboardProjection.build(accountContext), CardsDashboardSection(allCards,
                rows.associate { "ref-${it.id}" to listOfNotNull(it.card?.let { number -> "${bank.id}:$number" }).toSet() },
                rows.associate { "ref-${it.id}" to if (it.card == "4421") setOf("${bank.id}:4421") else emptySet() }))
        val previews = rows.mapIndexed { i, row ->
            val tx = transactions[i]
            val inward = tx.type in listOf(FinancialTransactionType.INCOME,FinancialTransactionType.EXTERNAL_TRANSFER_IN,FinancialTransactionType.REFUND)
            TransactionPreviewUi(tx.id,row.name,tx.amount,LocalDate.parse(row.day),row.amount,row.day,tx.type,tx.type,
                if(tx.type==FinancialTransactionType.SELF_TRANSFER)TransactionDirectionUi.NEUTRAL else if(inward)TransactionDirectionUi.INCOME else TransactionDirectionUi.OUTWARD,
                row.card,tx.sourceContainerId,tx.destinationContainerId,row.name.lowercase())
        }
        val commitment = CommitmentDashboardRow("internet",CommitmentDashboardSource.USER,"الإنترنت",money("200"),LocalDate.parse("2026-10-05"),CommitmentPaymentStatus.PAID,userCommitmentId="internet")
        val obligations = CommitmentsOverview(listOf(
            CommitmentDashboardRow("credit",CommitmentDashboardSource.CREDIT_CARD,"المبلغ المستحق على البطاقة •• 7271",money("2200"),LocalDate.parse("2026-10-15"),CommitmentPaymentStatus.UNPAID,creditFacilityKey="${bank.id}:7271"),
            CommitmentDashboardRow("loan",CommitmentDashboardSource.LOAN,"قسط القرض الشخصي",money("1800"),LocalDate.parse("2026-09-27"),CommitmentPaymentStatus.PAID,loanKey="${bank.id}:PERSONAL"),commitment,
            // Invented pay-later order and hand-typed financing: one payment each, with its number and what is left.
            CommitmentDashboardRow("schedule:order#2",CommitmentDashboardSource.SCHEDULE,"متجر الأثاث",money("300"),LocalDate.parse("2026-10-20"),CommitmentPaymentStatus.UNPAID,
                scheduleId="order",installmentNumber=2,installmentCount=4,scheduleRemaining=money("900")),
            // A pay-later payment whose day passed with no message about it: neither owed nor late.
            CommitmentDashboardRow("schedule:quiet#1",CommitmentDashboardSource.SCHEDULE,"متجر الألعاب",money("75"),LocalDate.parse("2026-10-03"),CommitmentPaymentStatus.UNSEEN,
                scheduleId="quiet",installmentNumber=1,installmentCount=4,scheduleRemaining=money("225")),
            CommitmentDashboardRow("schedule:car#3",CommitmentDashboardSource.SCHEDULE,"تمويل السيارة",money("1500"),LocalDate.parse("2026-10-25"),CommitmentPaymentStatus.UNPAID,
                scheduleId="car",installmentNumber=3,installmentCount=12,scheduleRemaining=money("15000"))),
            money("6000"),money("2000"),money("4000"),Currency.SAR)
        val merchant = MerchantSpendingOverview(listOf(
            MerchantSpendingRow("noon","NOON",signed("1400"),2,setOf("ref-10","ref-11")),
            MerchantSpendingRow("amazon","AMAZON",signed("1250"),2,setOf("ref-5","ref-6","ref-7")),
            MerchantSpendingRow("tamimi","TAMIMI",signed("400"),2,setOf("ref-8","ref-9"))))
        // The home's own figures: three banks, in and out against last month, and dues spread over the next weeks.
        val today = LocalDate.now()
        val rajhi = Bank("BANK_ALRAJHI")
        val snb = Bank("BANK_SNB")
        fun balance(owner: Bank, number: String, amount: String, daysOld: Long) =
            AccountBalance(owner, number, signed(amount), today.minusDays(daysOld), signed("0"))
        fun due(key: String, source: CommitmentDashboardSource, name: String, amount: String, inDays: Long) =
            CommitmentDashboardRow(key, source, name, money(amount), today.plusDays(inDays), CommitmentPaymentStatus.UNPAID)
        val glance = MoneyAtAGlance.from(
            balances = listOf(balance(rajhi, "1111", "14320.50", 0), balance(snb, "2222", "6150", 2),
                balance(bank, "3001", "3975.25", 1), balance(bank, "5002", "1000", 1)),
            owned = listOf(rajhi to "1111", snb to "2222", bank to "3001", bank to "5002"),
            // 13,000 in and 8,350 out, line by line.
            month = MonthFlow.EMPTY.plusIncome(MonthItem.SALARY to "12000".toBigDecimal(), MonthItem.TRANSFERS_IN to "1000".toBigDecimal())
                .plusSpending(MonthItem.CARD_PURCHASES to "3350".toBigDecimal(), MonthItem.MADA_PURCHASES to "1800".toBigDecimal(),
                    MonthItem.INSTALLMENTS to "1800".toBigDecimal(), MonthItem.BILLS to "600".toBigDecimal(), MonthItem.TRANSFERS_OUT to "500".toBigDecimal(),
                    MonthItem.CASH_AND_FEES to "450".toBigDecimal(), MonthItem.RETURNED to "-150".toBigDecimal())
                .plusNotSpending(MonthItem.CARD_REPAYMENTS to "2200".toBigDecimal(), MonthItem.OWN_ACCOUNTS to "1000".toBigDecimal()),
            commitments = listOf(
                due("glance-card", CommitmentDashboardSource.CREDIT_CARD, "سداد البطاقة •• 7271", "2200", 2),
                due("glance-order", CommitmentDashboardSource.SCHEDULE, "متجر الأثاث", "300", 5)
                    .copy(scheduleId = "order", installmentNumber = 2, installmentCount = 4, scheduleRemaining = money("900")),
                due("glance-loan", CommitmentDashboardSource.LOAN, "قسط القرض الشخصي", "1800", 9),
                due("glance-net", CommitmentDashboardSource.USER, "الإنترنت", "200", 16),
                due("glance-gym", CommitmentDashboardSource.USER, "اشتراك النادي", "350", 24)),
            today = today, monthEnd = today.plusDays(12), cards = MoneyAtAGlance.cards(allCards))
        return DashboardUiState(loading=false, period=period, glance=glance.copy(doubtfulReading=money("430")),
            previousTotals=PeriodTotals(period, money("12400"), money("9100")),
            doubtfulMovements=listOf(DoubtfulMovementUi("doubt-1", money("430"), LocalDate.parse("2026-10-09"), false, bank.id, "3001")),
            summary=MonthlyFinancialSummary(period,Currency.SAR,money("3850"),money("150"),signed("3700"),money("12000"),money("1000"),money("500"),money("2200"),money("400"),money("1000"),17,2),
            currentAccount=CurrentAccountSummary.aggregate(listOf(current,saving)), accountsFleet=AccountsSummary.fromSummaries(listOf(bank to "3001",bank to "5002"),listOf(current,saving)),
            ownedAccounts=listOf(OwnedAccountUi(bank,"3001","الجاري •• 3001",current),OwnedAccountUi(bank,"5002","الادخار •• 5002",saving)),
            ownedCards=listOf(OwnedCardUi(bank,"7271","البطاقة الأساسية •• 7271",CardNetwork.VISA,CardRole.PRIMARY),OwnedCardUi(bank,"8842","البطاقة الفرعية •• 8842",CardNetwork.VISA,CardRole.SUPPLEMENTARY,"7271"),OwnedCardUi(bank,"4421","مدى •• 4421",CardNetwork.MADA)),
            creditFacilities=allCards, loansOverview=LoansOverview(listOf(LoanOverview(bank,LoanType.PERSONAL,"القرض الشخصي",money("84200"),Instant.parse("2026-09-27T07:00:00Z"),money("1800"),Instant.parse("2026-09-27T07:00:00Z"),signed("1800"),null)),null,Currency.SAR),
            commitmentsOverview=obligations,merchantSpending=merchant,dailySpendingTrend=ordinary,
            spendingTrends=configurableTrends,
            recentTransactions=previews.sortedByDescending { it.localDate }.take(3),allTransactions=previews.sortedByDescending { it.localDate },
            transactionAccountInvolvement=rows.associate { "ref-${it.id}" to listOfNotNull(it.account?.let(::account),it.destination?.let(::account)).toSet() },
            transactionCardInvolvement=rows.associate { "ref-${it.id}" to listOfNotNull(it.card?.let { number -> "${bank.id}:$number" }).toSet() },
            transactionDebitSpendInvolvement=rows.associate { "ref-${it.id}" to if(it.card=="4421")setOf("${bank.id}:4421") else emptySet() },
            transactionLoanInvolvement=mapOf("ref-4" to setOf(FinancialContainerIdFactory.loanId(bank,LoanType.PERSONAL))),
            smsPermissionGranted=true)
    }

    val owedActions = com.baraa.masroof.application.commitment.OwedItemActions(LoanMarkStore.NONE, null, null, zone)

    // Invented loans for the late, paid-off and archived states.
    private val running = LoanOverview(bank, LoanType.PERSONAL, "القرض الشخصي", money("84200"), Instant.parse("2026-09-27T07:00:00Z"),
        money("1800"), Instant.parse("2026-09-27T07:00:00Z"), signed("1800"), null, recordedPaid = money("21600"), asOf = LocalDate.parse("2026-10-09"),
        dues = listOf(LoanDueDate(LocalDate.parse("2026-10-27"), money("1800"), late = false)))

    private fun late(vararg days: String) = running.copy(salaryPeriodPayment = signed("0"),
        latestInstallmentAsOf = LocalDate.parse(days.first()).minusMonths(1).atTime(10, 0).atZone(zone).toInstant(),
        remainingBalanceAsOf = LocalDate.parse(days.first()).minusMonths(1).atTime(10, 0).atZone(zone).toInstant(),
        dues = days.map { LoanDueDate(LocalDate.parse(it), money("1800"), late = true) } + running.dues!!)

    private fun ended(name: String, type: LoanType, paid: String, on: String, reason: LoanEndReason): LoanOverview {
        val at = Instant.parse("${on}T09:00:00Z")
        return LoanOverview(bank, type, name, money("0"), at, money("950"), at, signed("950"), null, recordedPaid = money(paid),
            end = LoanEnd(at, LocalDate.parse(on), reason), dues = emptyList(), asOf = LocalDate.parse("2026-10-09"))
    }

    fun loansFor(page: String): LoansOverview = when (page) {
        "loanLateOne" -> LoansOverview(listOf(late("2026-09-27")), null, Currency.SAR)
        "loanLateTwo" -> LoansOverview(listOf(late("2026-08-27", "2026-09-27")), null, Currency.SAR)
        // Closed by itself this period: the last payment took what was left to zero.
        "loanPaidOff" -> LoansOverview(listOf(running, ended("تمويل السيارة", LoanType.AUTO, "11400", "2026-10-04", LoanEndReason.PAID_DOWN)), null, Currency.SAR)
        "loanMenu" -> LoansOverview(listOf(running), null, Currency.SAR)
        else -> LoansOverview(listOf(running), null, Currency.SAR, finished = listOf(
            ended("تمويل السيارة", LoanType.AUTO, "11400", "2026-08-04", LoanEndReason.PAID_DOWN),
            ended("تمويل الأثاث", LoanType.PERSONAL, "3800", "2026-05-19", LoanEndReason.OWNER_SAID)))
    }

    /** The upload page before a file is picked: one account whose bank wrote another balance, and an earlier upload to take back. */
    fun statementPick() = com.baraa.masroof.presentation.statement.StatementUploadUiState(lastUploadAt = Instant.parse("2026-10-02T09:00:00Z"),
        drifted = listOf(com.baraa.masroof.application.statement.DriftedAccount("BANK_SNB", "5555", java.math.BigDecimal("40.00"))))

    /** Three invented decisions: a card taken from the account it debits, a statement line its message replaced, one taken back. */
    fun decisions(): List<com.baraa.masroof.application.review.auto.AutoDecisionView> {
        fun one(id: String, kind: com.baraa.masroof.application.review.auto.AutoDecisionKind, amount: String?, last4: String?, undone: Boolean = false) =
            com.baraa.masroof.application.review.auto.AutoDecisionView(id, kind, Instant.parse("2026-10-12T09:00:00Z"), "BANK_SNB", null, amount?.let(::money), null, null, last4, 1, 1, undone)
        return listOf(one("card", com.baraa.masroof.application.review.auto.AutoDecisionKind.CARD_ADDED, null, "4545"),
            one("line", com.baraa.masroof.application.review.auto.AutoDecisionKind.STATEMENT_LINE_COVERED, "64", null),
            one("format", com.baraa.masroof.application.review.auto.AutoDecisionKind.PATTERN_APPROVED, null, "5555", undone = true))
    }

    /** Many statements at once, with long names, large amounts and long file names: what the page must still hold. */
    fun statementPlanFull(): com.baraa.masroof.presentation.statement.StatementUploadUiState {
        val small = statementPlan()
        val shop = "شركة الاختبار التجارية المحدودة لبيع الأجهزة المنزلية والكهربائية فرع المدينة"
        fun many(rows: List<com.baraa.masroof.presentation.statement.StatementRowUi>, count: Int, tag: String) = (0 until count).map { i ->
            rows[i % rows.size].let { row -> row.copy(id = "$tag$i", name = if (i % 3 == 0) shop else row.name, amount = if (i % 4 == 0) SignedMoneyAmount(java.math.BigDecimal("1234567.89"), Currency.SAR) else row.amount) } }
        return small.copy(lines = 725, accounts = (small.accounts + small.accounts + small.accounts.take(2)).mapIndexed { i, account ->
            account.copy(number = "100$i", after = if (i % 2 == 0) SignedMoneyAmount(java.math.BigDecimal("-1234567.89"), Currency.SAR) else account.after) },
            missing = many(small.missing, 24, "m"), corrected = many(small.corrected, 8, "c"), appOnly = many(small.appOnly, 6, "o"), ignored = many(small.appOnly, 2, "i"), undetermined = many(small.appOnly, 3, "u"),
            refused = small.refused + com.baraa.masroof.application.statement.RefusedStatement("Account_Statement_of_the_whole_year_exported_from_the_bank_application_final_copy.pdf",
                com.baraa.masroof.domain.statement.StatementRejection.TRUNCATED))
    }

    /** The same home with D360 first: an account only its file told of. */
    fun withSilentBank(state: DashboardUiState): DashboardUiState {
        val silent = Bank("BANK_D360")
        val snb = Bank("BANK_SNB")
        val today = LocalDate.now()
        return state.copy(glance = MoneyAtAGlance.from(balances = listOf(AccountBalance(silent, "1234", signed("642.60"), today, signed("0")), AccountBalance(snb, "2222", signed("318.40"), today, signed("0"))),
            owned = listOf(silent to "1234", snb to "2222"), month = MonthFlow(money("3000"), money("1200")), commitments = emptyList(), today = today, monthEnd = today.plusDays(12), cards = emptyList()))
    }

    fun prepaidBesideCash() = com.baraa.masroof.presentation.statement.StatementAsk(null, listOf(
        com.baraa.masroof.domain.statement.ActualPrepaid(Bank("BANK_ALINMA"), "4646", com.baraa.masroof.core.money.Money.of("22.30", Currency.USD), java.time.Instant.parse("2026-10-31T09:00:00Z")),
        com.baraa.masroof.domain.statement.ActualPrepaid(Bank("BANK_ALINMA"), "4646", money("3.50")))) {}

    /** An invented plan for two statements picked together, with one file that could not be read. */
    fun statementPlan(): com.baraa.masroof.presentation.statement.StatementUploadUiState {
        fun riyals(value: String) = SignedMoneyAmount(java.math.BigDecimal(value), Currency.SAR)
        fun row(id: String, name: String?, type: FinancialTransactionType, day: Int, amount: String, was: String? = null) =
            com.baraa.masroof.presentation.statement.StatementRowUi(id, name, type, LocalDate.of(2026, 10, day), riyals(amount), was?.let(::riyals))
        return com.baraa.masroof.presentation.statement.StatementUploadUiState(
            step = com.baraa.masroof.presentation.statement.StatementUploadStep.PREVIEW, lines = 64, actualOn = LocalDate.of(2026, 10, 31),
            balances = listOf(com.baraa.masroof.presentation.statement.ActualFigureUi(Bank("BANK_SNB"), "5555", riyals("4180.00"), riyals("4210.75")),
                com.baraa.masroof.presentation.statement.ActualFigureUi(Bank("BANK_ALINMA"), "4646", riyals("120.00"), riyals("120.00")),
                com.baraa.masroof.presentation.statement.ActualFigureUi(Bank("BANK_ALRAJHI"), "2222", null, riyals("0.00"), isNew = true)),
            loans = listOf(com.baraa.masroof.presentation.statement.ActualFigureUi(Bank("BANK_SNB"), null, riyals("9100.00"), riyals("9000.00")),
                com.baraa.masroof.presentation.statement.ActualFigureUi(Bank("BANK_SAB"), null, null, null)),
            orders = listOf(com.baraa.masroof.application.statement.PlannedOrder("متجر الاختبار", com.baraa.masroof.application.statement.PlannedOrder.Change.OVER, money("120.00")),
                com.baraa.masroof.application.statement.PlannedOrder("محل التجربة", com.baraa.masroof.application.statement.PlannedOrder.Change.NEW, money("240.00"))),
            accounts = listOf(
                com.baraa.masroof.presentation.statement.StatementAccountUi(Bank("BANK_SNB"), "5555", false, LocalDate.of(2026, 10, 1), LocalDate.of(2026, 10, 31), riyals("4210.75")),
                com.baraa.masroof.presentation.statement.StatementAccountUi(Bank("BANK_SAB"), "9999", true, LocalDate.of(2026, 10, 1), LocalDate.of(2026, 10, 31), riyals("1850.00")),
                com.baraa.masroof.presentation.statement.StatementAccountUi(Bank("BANK_ALRAJHI"), "2222", false, LocalDate.of(2026, 10, 1), LocalDate.of(2026, 10, 31), riyals("0.00"), isNew = true, installments = 4, firstInstallment = LocalDate.of(2026, 11, 15))),
            missing = listOf(row("a", "رسوم خدمة", FinancialTransactionType.FEE, 28, "11.50"), row("b", "مكتبة الاختبار", FinancialTransactionType.EXPENSE, 19, "64.00"),
                row("c", null, FinancialTransactionType.CASH_WITHDRAWAL, 7, "200.00")),
            corrected = listOf(row("d", "مقهى الاختبار", FinancialTransactionType.EXPENSE, 12, "23.50", was = "23.00")),
            appOnly = listOf(row("e", "متجر الاختبار", FinancialTransactionType.EXPENSE, 9, "39.00")),
            refused = listOf(com.baraa.masroof.application.statement.RefusedStatement("statement.pdf", com.baraa.masroof.domain.statement.StatementRejection.ENCRYPTED)))
    }

    fun settings(language: String): SettingsUiState {
        val accounts=listOf(ManagedAccountUi("a1",bank,"3001",OwnershipStatus.OWNED,"الجاري •• 3001",AccountType.CURRENT),
            ManagedAccountUi("a2",bank,"5002",OwnershipStatus.OWNED,"الادخار •• 5002",AccountType.SAVINGS))
        val cards=listOf(ManagedCardUi("c1",bank,"7271",OwnershipStatus.OWNED,"البطاقة الأساسية •• 7271",CardNetwork.VISA,CardType.CREDIT,CardRole.PRIMARY),
            ManagedCardUi("c2",bank,"8842",OwnershipStatus.OWNED,"البطاقة الفرعية •• 8842",CardNetwork.VISA,CardType.CREDIT,CardRole.SUPPLEMENTARY,"7271"),
            ManagedCardUi("c3",bank,"4421",OwnershipStatus.OWNED,"مدى •• 4421",CardNetwork.MADA,CardType.DEBIT,linkedAccountMaskedNumber="3001"))
        val loan=ManagedLoanUi("loan",bank,LoanType.PERSONAL,OwnershipStatus.OWNED,"قرض شخصي")
        val commitment=ManagedCommitmentUi("internet","الإنترنت",money("200"),LocalDate.parse("2026-10-05"),CommitmentRecurrence.MONTHLY,null,true,"ref-12")
        return SettingsUiState(loading=false,followedAccounts=accounts,followedCards=cards,loans=listOf(loan),activeCommitments=listOf(commitment),commitmentsLoaded=true,
            bankSummaries=listOf(SettingsBankSummaryUi(bank,2,0,0,3,0,0,1)),appVersion="1.0.0",languageTag=language,
            updateState=AppUpdateUiState.Available(UpdateManifest(2,"1.0.1","masroof.apk","0".repeat(64),"تحسين تجربة عرض البيانات.")))
    }
    fun review() = ReviewUiState(loading=false,items=listOf(
        ReviewListItemUi("review-transfer",ReviewKind.PENDING_MATCH,R.string.review_kind_pending_match,"حوالة تحتاج مطابقة","حوالة تحتاج مطابقة","750 ر.س","8 أكتوبر · بنك الجزيرة","multiple_candidates"),
        ReviewListItemUi("review-card",ReviewKind.NEEDS_REVIEW,R.string.review_kind_needs_review,"بطاقة غير مؤكدة الملكية","بطاقة غير مؤكدة الملكية",null,"8 أكتوبر · بنك الجزيرة","unknown_ownership")))
    fun notifications()=NotificationCenterUiState(false,listOf(
        NotificationItem("review",NotificationType.REVIEW_REQUIRED,2,action=NotificationAction.OPEN_REVIEW),
        NotificationItem("card",NotificationType.UNREGISTERED_CARDS,1,action=NotificationAction.OPEN_SETTINGS_CARDS),
        NotificationItem("update",NotificationType.APP_UPDATE_AVAILABLE,updateVersion="1.0.1",action=NotificationAction.OPEN_SETTINGS_ABOUT)),3)
    fun logs()=listOf(
        AppLogEntry(1,Instant.parse("2026-10-10T07:20:00Z").toEpochMilli(),"sms",AppLogLevel.INFO,"اكتملت معالجة الرسائل المستوردة."),
        AppLogEntry(2,Instant.parse("2026-10-10T07:18:00Z").toEpochMilli(),"sms",AppLogLevel.WARN,"حوالة غير مؤكدة تحتاج مطابقة."),
        AppLogEntry(3,Instant.parse("2026-10-10T06:55:00Z").toEpochMilli(),"sms",AppLogLevel.ERROR,"لم تكتمل معالجة إحدى الرسائل؛ حُفظت لإعادة المحاولة."))

    /**
     * Invented schedules for the commitments page: a financing typed in by hand with a payment whose date has come
     * (so "انخصمت" shows), and a pay-later order that is still expected.
     */
    fun schedules(today: LocalDate): List<com.baraa.masroof.application.commitment.ScheduledPaymentState> {
        val schedules = com.baraa.masroof.application.commitment.PaymentSchedules
        val car = schedules.manual("car", "تمويل السيارة", money("1500"), today.minusMonths(2).minusDays(1), 12, null).let { schedule ->
            schedule.copy(payments = schedule.payments.map { if (it.number <= 2) it.copy(markedPaidOn = it.dueDate) else it })
        }
        val order = com.baraa.masroof.application.commitment.PaymentSchedule("order",
            com.baraa.masroof.application.commitment.PaymentScheduleOrigin.TAMARA, "متجر الأثاث",
            schedules.monthly(today.minusDays(25), schedules.split(money("1200"), 4))
                .map { if (it.number == 1) it.copy(markedPaidOn = it.dueDate) else it }, total = money("1200"))
        return schedules.states(listOf(car, order), emptyList(), zone)
    }
}
