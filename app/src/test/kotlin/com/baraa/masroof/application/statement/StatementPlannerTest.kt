package com.baraa.masroof.application.statement

import com.baraa.masroof.core.money.Currency
import com.baraa.masroof.core.money.Money
import com.baraa.masroof.domain.model.Bank
import com.baraa.masroof.domain.model.FinancialTransaction
import com.baraa.masroof.domain.model.FinancialTransactionType
import com.baraa.masroof.domain.statement.BankStatementEntry
import com.baraa.masroof.domain.statement.CanonicalStatementFormat
import com.baraa.masroof.domain.statement.ParsedBankStatement
import com.baraa.masroof.domain.statement.StatementCoverage
import com.baraa.masroof.domain.statement.StatementDirection
import com.baraa.masroof.domain.statement.StatementMatchPolicy.QualifiedAccount
import com.baraa.masroof.domain.statement.StatementProof
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/** What a statement would change in a ledger. Every account, name and amount is invented. */
class StatementPlannerTest {
    private val zone = ZoneId.of("Asia/Riyadh")
    private val main = QualifiedAccount(Bank("BANK_SNB"), "5555")
    private val second = QualifiedAccount(Bank("BANK_SNB"), "6666")
    private val wallet = QualifiedAccount(Bank("BANK_BARQ"), "7777")
    private val card = QualifiedAccount(Bank("BANK_SNB"), "8888", card = true)
    private val planner = StatementPlanner(zone)

    @Test fun aMissingLineIsAddedAndAWrongAmountIsCorrectedAndTheRestIsLeftAlone() {
        val plan = plan(listOf(statement(main, line(3, "-48.00", "TEST SHOP شراء عبر نقاط بيع"), line(4, "-53.00", "OTHER SHOP شراء عبر نقاط بيع"), line(5, "-20.00", "سحب نقدي صراف آلي"))),
            tx("right", "-48.00", 3), tx("off", "-52.99", 4))
        assertEquals(listOf("20.00" to FinancialTransactionType.CASH_WITHDRAWAL), plan.added.map { it.amount.amount.toPlainString() to it.type })
        assertEquals(listOf("off" to "53.00"), plan.corrected.map { it.after.id to it.after.amount.amount.toPlainString() })
        assertEquals(setOf(CorrectionReason.AMOUNT), plan.corrected.single().reasons)
        assertAllSettled(plan)
    }

    @Test fun aDayOrTwoApartIsTheSameMovementAndEqualAmountsStayOneToOne() {
        val plan = plan(listOf(statement(main, line(5, "-10.00", "شراء"), line(5, "-10.00", "شراء"), line(6, "-10.00", "شراء"))), tx("a", "-10.00", 3), tx("b", "-10.00", 5))
        assertEquals(1, plan.added.size)
        assertEquals(3, plan.settled.size)
        assertEquals(3, plan.settled.values.toSet().size)
        assertTrue(plan.corrected.isEmpty())
    }

    @Test fun aFeeOnItsOwnLineOrInsideTheAmountIsNeverCountedTwice() {
        // The bank prints one line for the transfer with its fee; the app has two rows.
        val inside = plan(listOf(statement(main, line(5, "-1000.58", "حوالة صادرة"))), tx("t", "-1000.00", 5, FinancialTransactionType.EXTERNAL_TRANSFER_OUT),
            tx("t:fee", "-0.58", 5, FinancialTransactionType.FEE))
        assertTrue(inside.added.isEmpty() && inside.corrected.isEmpty() && inside.appOnly.isEmpty())
        // The bank prints the fee and its tax; the app has one row.
        val apart = plan(listOf(statement(main, line(5, "-5.00", "رسوم حوالة"), line(5, "-0.75", "ضريبة القيمة المضافة"))), tx("f", "-5.75", 5, FinancialTransactionType.FEE))
        assertTrue(apart.added.isEmpty() && apart.corrected.isEmpty())
        assertAllSettled(apart)
    }

    @Test fun aMovementTheStatementDoesNotShowIsShownAndNeverTouched() {
        val plan = plan(listOf(statement(main, line(5, "-10.00", "شراء"))), tx("a", "-10.00", 5), tx("extra", "-99.00", 6), tx("last-day", "-7.00", 31), tx("before", "-8.00", 1, month = 9))
        assertEquals(listOf("extra"), plan.appOnly.map { it.id })
        assertTrue(plan.corrected.isEmpty() && plan.replaced.isEmpty())
    }

    @Test fun moneyBetweenTheOwnersAccountsIsOneMoveNotIncome() {
        val out = "حوالة صادرة 20261005 SA0030100000000000007777"
        // Known as sent to someone; the wallet's statement shows it arrived in the owner's own account.
        val filled = plan(listOf(statement(wallet, line(5, "300.00", "Incoming local transfer, *5555 TEST PERSON"))), tx("sent", "-300.00", 5, FinancialTransactionType.EXTERNAL_TRANSFER_OUT))
        assertTrue(filled.added.isEmpty())
        filled.corrected.single().let {
            assertEquals(FinancialTransactionType.SELF_TRANSFER, it.after.type)
            assertEquals(wallet.containerId, it.after.destinationContainerId)
        }
        // Neither end was known: two statements, one row.
        val both = plan(listOf(statement(main, line(5, "-300.00", out)), statement(wallet, line(5, "300.00", "Incoming local transfer, *5555 TEST PERSON"))))
        both.added.single().let {
            assertEquals(FinancialTransactionType.SELF_TRANSFER, it.type)
            assertEquals(main.containerId to wallet.containerId, it.sourceContainerId to it.destinationContainerId)
        }
        assertAllSettled(both)
        // Equal amounts on one day with nothing that ties them stay two movements.
        val strangers = plan(listOf(statement(main, line(5, "-300.00", "حوالة صادرة TEST STRANGER")), statement(wallet, line(5, "300.00", "Incoming local transfer, *1212 OTHER STRANGER"))))
        assertEquals(setOf(FinancialTransactionType.EXTERNAL_TRANSFER_OUT, FinancialTransactionType.EXTERNAL_TRANSFER_IN), strangers.added.map { it.type }.toSet())
    }

    @Test fun aCardRepaymentMeetsTheAccountThatPaidIt() {
        val plan = plan(listOf(statement(card, line(6, "400.00", "BRANCH APP CREDIT CARD PAYMENT"), line(7, "-60.00", "LOCAL E-COMM TEST STORE"))),
            tx("paid", "-400.00", 5, FinancialTransactionType.CREDIT_CARD_PAYMENT))
        assertEquals(card.containerId, plan.corrected.single().after.destinationContainerId)
        assertEquals(FinancialTransactionType.EXPENSE, plan.added.single().type)
        assertEquals(card.containerId, plan.added.single().sourceContainerId)
        assertEquals(null, plan.accounts.single().balanceAfter)
    }

    @Test fun aPurchaseMovedToInstallmentsIsNeitherARefundNorASecondPurchase() {
        val visa = QualifiedAccount(Bank("BANK_SAB"), "9999", card = true)
        val plan = plan(listOf(statement(visa, line(5, "-200.00", "TEST Riyadh"), line(8, "200.00", "EPP REG-test.com"), line(28, "-50.00", "DEAL 01 INT 0 % 1 of 04"))),
            tx("bought", "-200.00", 5, source = visa.containerId), own = listOf(visa))
        assertEquals(listOf(FinancialTransactionType.ADJUSTMENT, FinancialTransactionType.ADJUSTMENT), plan.added.map { it.type })
    }

    @Test fun aForeignPurchaseTakesTheRiyalsTheBankCharged() {
        val dollars = FinancialTransaction("usd", FinancialTransactionType.EXPENSE, Money.of("7.00", Currency.USD), at(5), card.containerId, null, "Test App", null, null, listOf("e"), occurredAtZone = zone.id)
        val plan = planner.plan(listOf(statement(card, line(6, "-28.75", "INT. E-COMMERCE Test App"))), facts(listOf(LedgerFact(dollars, BigDecimal("26.25"), "BANK_SNB", decided = false))))
        assertEquals(Money.of("28.75", Currency.SAR), plan.corrected.single().after.amount)
        assertTrue(plan.added.isEmpty())
    }

    @Test fun whatTheOwnerDecidedIsMatchedButNeverChanged() {
        val decided = tx("mine", "-52.99", 4)
        val plan = planner.plan(listOf(statement(main, line(4, "-53.00", "شراء"), line(5, "-80.00", "شراء"))), facts(listOf(LedgerFact(decided, null, "BANK_SNB", decided = true)),
            setAside = listOf(SetAsideFact("ignored", BigDecimal("80.00"), false, "BANK_SNB", null, at(5), ignoredByOwner = true))))
        assertTrue(plan.corrected.isEmpty() && plan.added.isEmpty())
        assertEquals(listOf("80.00"), plan.leftByOwner.map { it.entry.amount.amount.toPlainString() })
        assertEquals("mine", plan.settled.values.single())
    }

    @Test fun aDoubtfulMessageGivesWayToItsLine() {
        val plan = planner.plan(listOf(statement(main, line(5, "-80.00", "شراء"))), facts(emptyList(),
            setAside = listOf(SetAsideFact("doubt", BigDecimal("80.00"), false, "BANK_SNB", "5555", at(6), ignoredByOwner = false))))
        assertEquals(1, plan.added.size)
        assertEquals(listOf("doubt"), plan.covered.map { it.rawSmsId })
    }

    @Test fun aWorkedOutMovementGivesWayToTheRealLines() {
        val worked = LedgerFact(tx("unseen", "-90.00", 5, source = card.containerId), null, null, decided = false, inferred = true)
        val plan = planner.plan(listOf(statement(card, line(4, "-40.00", "LOCAL SHOP"), line(5, "-50.00", "LOCAL SHOP"))), facts(listOf(worked)))
        assertEquals(listOf("unseen"), plan.replaced.map { it.id })
        assertEquals(2, plan.added.size)
    }

    @Test fun theSameStatementAgainAndALongerOneThatOverlapsAddNothingTwice() {
        val first = statement(main, line(5, "-10.00", "شراء"), line(6, "-20.00", "شراء"))
        val applied = plan(listOf(first))
        val ledger = applied.added.map { LedgerFact(it, null, null, decided = false) }
        assertTrue(planner.plan(listOf(first), facts(ledger).copy(settled = applied.settled)).changesNothing)
        // Even when the way back was lost, the rows themselves are found.
        assertTrue(planner.plan(listOf(first), facts(ledger)).changesNothing)
        val longer = statement(main, line(6, "-20.00", "شراء بصيغة ثانية"), line(7, "-30.00", "شراء"))
        assertEquals(listOf("30.00"), planner.plan(listOf(longer), facts(ledger).copy(settled = applied.settled)).added.map { it.amount.amount.toPlainString() })
        assertEquals(3, planner.plan(listOf(first, longer), facts(emptyList())).added.size)
    }

    @Test fun aMovementOnTheWrongAccountOrTheWrongWayRoundIsPutRight() {
        val moved = plan(listOf(statement(main, line(5, "-500.00", "حوالة صادرة")), statement(second, line(9, "-1.00", "شراء"))),
            tx("wrong", "-500.00", 5, FinancialTransactionType.EXTERNAL_TRANSFER_OUT, source = second.containerId), tx("fine", "-1.00", 9, source = second.containerId), own = listOf(main, second))
        assertEquals(main.containerId, moved.corrected.single().after.sourceContainerId)
        val turned = plan(listOf(statement(main, line(5, "250.00", "حوالة واردة"))), tx("out", "-250.00", 5, FinancialTransactionType.EXTERNAL_TRANSFER_OUT))
        assertEquals(FinancialTransactionType.EXTERNAL_TRANSFER_IN, turned.corrected.single().after.type)
        assertEquals(main.containerId, turned.corrected.single().after.destinationContainerId)
        assertTrue(turned.added.isEmpty())
    }

    @Test fun theBalanceAfterIsTheBanksClosingAndWhatCameLater() {
        val plan = plan(listOf(statement(main, line(5, "-10.00", "شراء"), closing = "90.00")), tx("a", "-10.00", 5), tx("later", "-15.00", 5, month = 11))
        assertEquals("75.00", plan.accounts.single().balanceAfter!!.toPlainString())
        assertEquals(LocalDate.of(2026, 10, 31), plan.accounts.single().closedAt.atZone(zone).toLocalDate())
    }

    @Test fun theBanksOwnWordsSayWhatALineIs() {
        fun kind(signed: String, text: String, account: QualifiedAccount = main) = StatementLineReading.kind(statement(account, line(5, signed, text)).entries.single())
        assertEquals(StatementLineKind.FEE, kind("-0.50", "CHNL:Online Channel رسوم تحويل"))
        assertEquals(StatementLineKind.FEE_RETURNED, kind("0.25", "CHNL:Online Channel عكس رسوم تحويل"))
        assertEquals(StatementLineKind.PURCHASE, kind("-48.00", "TEST SHOP شراء عبر نقاط بيع - مدى VAT CHRG: 0.00 Charges: 0.00"))
        // Cash from his own card is his debt, not income.
        assertEquals(StatementLineKind.CASH_DEPOSIT, kind("4500.00", "ايداع من بطاقة إئتمان"))
        // The employer is a ministry: still a salary, and money he pays a ministry is still a bill.
        assertEquals(StatementLineKind.SALARY, kind("9100.00", "وزارة الاختبار TEST/PAYROLL/ BANK ايداع رواتب"))
        assertEquals(StatementLineKind.BILL, kind("-150.00", "وزارة الاختبار"))
        assertEquals(StatementLineKind.SALARY, kind("9100.00", "والراتب الشهري"))
        assertEquals(StatementLineKind.REFUND, kind("250.00", "استرجاع راتب"))
        // A shop of mattresses is no employer: money back from it is money back.
        assertEquals(StatementLineKind.REFUND, kind("250.00", "شراء عبر نقاط بيع مراتب الاختبار"))
        for (name in listOf("استرجاع راتب", "عكس ايداع رواتب", "مراتب الاختبار", "refund salary")) assertFalse(name, StatementLineReading.namesSalary(name))
        for (name in listOf("ايداع رواتب", "الراتب", "PAYROLL TEST")) assertTrue(name, StatementLineReading.namesSalary(name))
        assertEquals(StatementLineKind.CARD_PAYMENT, kind("-400.00", "Transfer to VISA Credit C TO 0000000000008888"))
        assertEquals(StatementLineKind.CARD_PAYMENT, kind("-400.00", "CARD:411111******8888 PAYMENT سداد بطاقة ائتمانية"))
        assertEquals(StatementLineKind.TRANSFER, kind("300.00", "Incoming local transfer, *5555", wallet))
        assertEquals(StatementLineKind.TRANSFER, kind("-900.00", "حوالة فورية صادرة"))
        assertEquals(StatementLineKind.BILL, kind("-100.00", "BILL PAYMENT SADAD 001-00000000001", card))
        assertEquals(StatementLineKind.LOAN, kind("-1500.00", "LOANS-REPAY-1111"))
        assertEquals(StatementLineKind.SALARY, kind("5000.00", "تحويل رواتب TEST PAYROLL"))
        assertEquals("TEST SHOP", StatementLineReading.name(statement(main, line(5, "-48.00", "TEST SHOP POSID:7700000011AAA شراء عبر نقاط بيع - مدى VAT CHRG: 0.00")).entries.single()))
    }

    /** Regression: 4500 he took from his card stood as income, and beside the card's own line it would have been spending too. */
    @Test fun cashFromHisCardIsOneMoveOfHisWithOrWithoutTheCardsStatement() {
        val into = statement(main, line(5, "4500.00", "ايداع من بطاقة ائتمان"))
        val alone = planner.plan(listOf(into), facts(emptyList())).added.single()
        assertEquals(FinancialTransactionType.SELF_TRANSFER to main.containerId, alone.type to alone.destinationContainerId)
        val both = planner.plan(listOf(into, statement(card, line(5, "-4500.00", "CASH ADVANCE TEST"))), facts(emptyList()))
        assertAllSettled(both)
        val one = both.added.single()
        assertEquals(FinancialTransactionType.SELF_TRANSFER, one.type)
        assertEquals(card.containerId to main.containerId, one.sourceContainerId to one.destinationContainerId)
    }

    /**
     * Regression: a bank printed «SA<sender's bank> <sender>» with no account number, and his own transfer stood as income.
     * The name after another bank's code is the sender's; anywhere else it may be the one it reached.
     */
    @Test fun moneyHeSentHimselfIsKnownByHisNameAfterTheSendingBanksCode() {
        val him = "Test Father Family"
        val lines = arrayOf(line(3, "1165.00", "CITY:Jeddah حوالة فورية محلية واردة SAINMA $him"), line(4, "21.00", "حوالة فورية محلية واردة SAINMA Other Person Name"),
            line(5, "22.00", "حوالة فورية محلية واردة SAINMA Another Person Name"), line(6, "23.00", "حوالة محلية واردة BENEFICIARY $him"))
        val alinma = QualifiedAccount(Bank("BANK_ALINMA"), "7788", false)
        val known = facts(emptyList(), own = listOf(main, wallet, card, alinma)).copy(ownerNames = setOf(him))
        val plan = planner.plan(listOf(statement(main, *lines)), known)
        val rows = plan.added.sortedBy { it.occurredAt }
        val received = FinancialTransactionType.EXTERNAL_TRANSFER_IN
        assertEquals(listOf(FinancialTransactionType.SELF_TRANSFER, received, received, received), rows.map { it.type })
        assertEquals(alinma.containerId, rows.first().sourceContainerId)
        // Someone else with his first name and his family's is told by the father between them, in whatever Latin vowels.
        fun type(name: String, known: PlannerFacts) = planner.plan(listOf(statement(main, lines[1], lines[2], line(7, "31.00", "حوالة فورية محلية واردة SAINMA $name"))), known).added.maxBy { it.occurredAt }.type
        assertEquals(received, type("Test Brother Family", known))
        assertEquals(FinancialTransactionType.SELF_TRANSFER, type("Test Fatheer Family", known))
        assertEquals(FinancialTransactionType.SELF_TRANSFER, type("Test Family", known))
        assertEquals("his father's name is not known", received, type("Test Father Family", known.copy(ownerNames = setOf("Test Family"))))
        // He has no account there: the code says it came from a bank he does not use, so nothing is claimed.
        assertEquals(List(4) { received }, planner.plan(listOf(statement(main, *lines)), known.copy(own = listOf(main))).added.map { it.type })
        // A row an older version wrote from this very line is put right by the same file; one he decided about is not.
        val old = rows.first().copy(type = received, sourceContainerId = null)
        fun again(decided: Boolean) = planner.plan(listOf(statement(main, *lines)), known.copy(ledger = listOf(LedgerFact(old, null, null, decided = decided)), settled = mapOf(old.id to old.id)))
        assertEquals(listOf(FinancialTransactionType.SELF_TRANSFER), again(false).corrected.map { it.after.type })
        assertTrue(again(true).corrected.isEmpty())
    }

    @Test fun aLargeStatementIsComparedInSeconds() {
        val lines = (0 until 3_000).map { line(1 + it % 28, "-${10 + it % 200}.${10 + it % 90}", "شراء رقم") }.toTypedArray()
        val ledger = (0 until 3_000).filter { it % 7 != 0 }.map { LedgerFact(tx("t$it", "-${10 + it % 200}.${10 + it % 90}", 1 + it % 28), null, "BANK_SNB", decided = false) }
        val started = System.nanoTime()
        val plan = planner.plan(listOf(statement(main, *lines)), facts(ledger))
        assertAllSettled(plan)
        assertEquals(3_000 - ledger.size, plan.added.size)
        assertTrue("took ${(System.nanoTime() - started) / 1_000_000} ms", System.nanoTime() - started < 20_000_000_000)
    }

    @Test
    fun aDebitCardIsLinkedToTheAccountWhoseStatementPrintsItsPurchases() {
        val debit = QualifiedAccount(Bank("BANK_SNB"), "2222", card = true)
        val prepaid = QualifiedAccount(Bank("BANK_SNB"), "3333", card = true)
        fun bought(id: String, amount: String, day: Int, on: QualifiedAccount) = tx(id, "-$amount", day).copy(sourceContainerId = on.containerId)
        val ledger = listOf(bought("a", "11.00", 3, debit), bought("b", "12.00", 7, debit), bought("c", "13.00", 9, debit), bought("d", "14.00", 12, prepaid),
            bought("e", "15.00", 13, prepaid), bought("f", "16.00", 14, prepaid)).map { LedgerFact(it, null, "BANK_SNB", decided = false) }
        val facts = facts(ledger, own = listOf(main, second, card)).copy(unlinkedCards = setOf(debit, prepaid))
        val plan = planner.plan(listOf(statement(main, line(3, "-11.00", "POS"), line(8, "-12.00", "POS"), line(9, "-13.00", "POS"), line(12, "-14.00", "POS")),
            statement(second, line(20, "-90.00", "POS"))), facts)
        assertEquals(mapOf(debit to main), plan.cardLinks)
        // Its three purchases are the lines, not three more. One likeness links no card, but its purchase is that line.
        assertEquals(setOf("90"), plan.added.map { it.amount.amount.stripTrailingZeros().toPlainString() }.toSet())
        assertTrue(plan.corrected.isEmpty())
        assertAllSettled(plan)
        // The same purchases printed on two accounts do not say which.
        val both = planner.plan(listOf(main, second).map { statement(it, line(3, "-11.00", "POS"), line(7, "-12.00", "POS"), line(9, "-13.00", "POS")) }, facts)
        assertTrue(both.cardLinks.isEmpty())
    }

    @Test
    fun equalMovementsThatNamedNoAccountEachMeetALine() {
        val drawn = listOf(5, 5, 6).mapIndexed { i, day -> tx("w$i", "-100.00", day, FinancialTransactionType.CASH_WITHDRAWAL).copy(sourceContainerId = null) }
        val plan = plan(listOf(statement(main, line(5, "-100.00", "ATM"), line(5, "-100.00", "ATM"), line(7, "-100.00", "ATM"))), *drawn.toTypedArray())
        assertTrue(plan.added.isEmpty())
        assertEquals(setOf("w0", "w1", "w2"), plan.corrected.map { it.after.id }.toSet())
        assertTrue(plan.corrected.all { it.after.sourceContainerId == main.containerId })
    }

    @Test
    fun aLateCardPurchaseIsNotTheEqualOneOfTheCycleBefore() {
        val october = statement(card, line(30, "-40.00", "SHOP"))
        val november = statement(card, line(30, "-40.00", "SHOP")).copy(coverage = StatementCoverage(LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 30)))
        assertEquals(2, StatementLines.merge(listOf(october, november)).size)
        assertEquals(2, StatementLines.merge(listOf(october, november, october, november)).size)
    }

    @Test
    fun aTransferToALenderByNamePaysTheFinancingOffAndADeductionIsAnInstallment() {
        val added = plan(listOf(statement(main, line(5, "-9000.00", "حوالة محلية صادرة رقم 11 المستفيد شركة إمكان للتمويل"), line(6, "-500.00", "خصم قسط شخصي")))).added.sortedBy { it.occurredAt }
        assertEquals(List(2) { FinancialTransactionType.LOAN_REPAYMENT }, added.map { it.type })
        assertEquals(listOf(true, false), added.map(com.baraa.masroof.domain.rules.FinanceCompanyPolicy::isSettlement))
    }

    /** Regression: a lender the line names in English only, with no word for a loan, was income. */
    @Test
    fun moneyFromALenderByNameIsTheFinancingAndNotIncome() {
        val added = plan(listOf(statement(main, line(5, "20000.00", "INWARD TRANSFER EMKAN FINANCE"), line(6, "100.00", "INWARD TRANSFER OTHER PERSON")))).added.sortedBy { it.occurredAt }
        assertEquals(listOf(FinancialTransactionType.ADJUSTMENT, FinancialTransactionType.EXTERNAL_TRANSFER_IN), added.map { it.type })
        assertEquals(StatementPlanner.FUNDED_CATEGORY, added.first().categoryId)
        // Its own message told of it first: one movement, not two.
        val told = tx("told", "20000.00", 5, FinancialTransactionType.ADJUSTMENT).copy(sourceContainerId = null, destinationContainerId = main.containerId,
            merchant = null, counterparty = "EMKAN FINANCE", categoryId = StatementPlanner.FUNDED_CATEGORY)
        val again = plan(listOf(statement(main, line(5, "20000.00", "INWARD TRANSFER EMKAN FINANCE"))), told)
        assertTrue(again.added.isEmpty() && again.corrected.isEmpty())
        assertAllSettled(again)
        // A message that named nobody was income until the statement said who sent it; one that named a person stays his income.
        val unnamed = told.copy(type = FinancialTransactionType.EXTERNAL_TRANSFER_IN, categoryId = null, counterparty = null)
        val learned = plan(listOf(statement(main, line(5, "20000.00", "INWARD TRANSFER EMKAN FINANCE"))), unnamed).corrected.single().after
        assertEquals(FinancialTransactionType.ADJUSTMENT to StatementPlanner.FUNDED_CATEGORY, learned.type to learned.categoryId)
        assertTrue(plan(listOf(statement(main, line(5, "20000.00", "INWARD TRANSFER EMKAN FINANCE"))), unnamed.copy(counterparty = "OTHER PERSON NAME")).corrected.isEmpty())
        // Worded as nothing at all, and a salary from the same company.
        val rest = plan(listOf(statement(main, line(7, "300.00", "EMKAN FINANCE"), line(8, "9000.00", "TRANSFER EMKAN FINANCE PAYROLL")))).added.sortedBy { it.occurredAt }
        assertEquals(listOf(FinancialTransactionType.ADJUSTMENT, FinancialTransactionType.INCOME), rest.map { it.type })
    }

    /** Regression: the name that is shown is cut after six words, and a company's name that stood across the cut was money from a person. */
    @Test
    fun aLendersNameThatALongLineCutsIsStillWhole() {
        val added = plan(listOf(statement(main, line(5, "20000.00", "INWARD TRANSFER RECEIVED FROM ACCOUNT EMKAN FINANCE"),
            line(6, "300.00", "INWARD TRANSFER RECEIVED FROM ACCOUNT OTHER PERSON NAME FOR EMKAN FINANCE")))).added.sortedBy { it.occurredAt }
        assertEquals(listOf(FinancialTransactionType.ADJUSTMENT, FinancialTransactionType.EXTERNAL_TRANSFER_IN), added.map { it.type })
    }

    /** Regression: nine words were read for the name, so a lender in the note after a person's name made his transfer a financing. */
    @Test
    fun aLenderInTheNoteAfterTheNameLeavesAPersonsTransferAsIncome() {
        val file = listOf(statement(main, line(5, "300.00", "INWARD TRANSFER FROM OTHER PERSON NAME FOR EMKAN FINANCE"),
            line(6, "20000.00", "INWARD TRANSFER RECEIVED FROM ACCOUNT EMKAN FINANCE")))
        val added = plan(file).added.sortedBy { it.occurredAt }
        assertEquals(listOf(FinancialTransactionType.EXTERNAL_TRANSFER_IN, FinancialTransactionType.ADJUSTMENT), added.map { it.type })
        // The same file again turns neither of them.
        val again = plan(file, *added.toTypedArray())
        assertTrue(again.corrected.isEmpty() && again.added.isEmpty())
    }

    /** Regression: a salary from a finance company became the financing when the statement's line did not call it a salary. */
    @Test
    fun aSalaryFromAFinanceCompanyStaysASalaryWhateverTheLineSays() {
        val salary = tx("salary", "9000.00", 5, FinancialTransactionType.EXTERNAL_TRANSFER_IN).copy(sourceContainerId = null, destinationContainerId = main.containerId,
            merchant = null, counterparty = "شركة التجربة للتمويل")
        for (text in listOf("حوالة واردة شركة التجربة للتمويل", "INWARD TRANSFER EMKAN FINANCE")) for (type in listOf(FinancialTransactionType.EXTERNAL_TRANSFER_IN, FinancialTransactionType.INCOME)) {
            fun corrected(says: Boolean) = planner.plan(listOf(statement(main, line(5, "9000.00", text))),
                facts(listOf(LedgerFact(salary.copy(type = type), null, "BANK_SNB", decided = false, salary = says)))).corrected
            assertTrue("$text $type", corrected(says = true).isEmpty())
            if (type == FinancialTransactionType.EXTERNAL_TRANSFER_IN) assertEquals(text, FinancialTransactionType.ADJUSTMENT, corrected(says = false).single().after.type)
        }
    }

    /** Regression: the same file uploaded again left a financing an older version took for income as it was. */
    @Test
    fun theSameFilePutsRightAFinancingAnOlderVersionTookForIncome() {
        val file = listOf(statement(main, line(5, "20000.00", "INWARD TRANSFER EMKAN FINANCE")))
        val row = plan(file).added.single()
        val older = row.copy(type = FinancialTransactionType.EXTERNAL_TRANSFER_IN, categoryId = null)
        fun again(tx: FinancialTransaction, decided: Boolean = false, settled: Map<String, String> = emptyMap()) =
            planner.plan(file, facts(listOf(LedgerFact(tx, null, "BANK_SNB", decided))).copy(settled = settled))
        assertEquals(row, again(older).corrected.single().after)
        assertTrue(again(row).let { it.corrected.isEmpty() && it.added.isEmpty() })
        assertTrue("he decided it", again(older, decided = true).corrected.isEmpty())
        // The line had settled a message that named nobody, or one that named a person.
        val message = older.copy(id = "message", counterparty = null)
        assertEquals(FinancialTransactionType.ADJUSTMENT, again(message, settled = mapOf(row.id to "message")).corrected.single().after.type)
        assertTrue(again(message.copy(counterparty = "OTHER PERSON NAME"), settled = mapOf(row.id to "message")).corrected.isEmpty())
    }

    /** Regression: "سلفة" in the note of a friend's transfer, or his name being Tamara, made his money a financing. */
    @Test
    fun aPersonsTransferIsIncomeWhateverItsNoteSays() {
        val lines = arrayOf(line(5, "500.00", "حوالة واردة محمد التجربة سلفة"), line(6, "700.00", "INWARD TRANSFER TAMARA TEST"))
        val added = plan(listOf(statement(main, *lines))).added
        assertEquals(List(2) { FinancialTransactionType.EXTERNAL_TRANSFER_IN }, added.map { it.type })
        // Told by a message first, the line's words do not take it from him either.
        val told = tx("told", "500.00", 5, FinancialTransactionType.EXTERNAL_TRANSFER_IN).copy(sourceContainerId = null,
            destinationContainerId = main.containerId, merchant = null, counterparty = "تمارا التجربة")
        assertTrue(plan(listOf(statement(main, line(5, "500.00", "INWARD TRANSFER EMKAN FINANCE"))), told).corrected.isEmpty())
    }

    @Test
    fun aTransferToTheOwnerHimselfIsNoSpendingAndOneToHisChildIs() {
        val him = "Fahad Salem Testfamily"
        val others = arrayOf("Omar Test", "Hind Test", "Shop Test", "Nora Test")
        fun transfers(text: (String) -> String, vararg to: String) = statement(main, *to.mapIndexed { i, name -> line(i + 2, "-${i + 21}.00", text(name)) }.toTypedArray())
        fun kinds(statement: ParsedBankStatement) = planner.plan(listOf(statement), facts(emptyList()).copy(ownerNames = setOf(him))).added.sortedBy { it.occurredAt }.map { it.type }
        val out = FinancialTransactionType.EXTERNAL_TRANSFER_OUT
        assertEquals(listOf(out, out, out, out, FinancialTransactionType.SELF_TRANSFER, out),
            kinds(transfers({ "حوالة محلية صادرة BENEFICIARY $it OTHER BANK" }, *others, him, "Yousef $him")))
        // Money in that prints him as the one it reached came from someone else.
        val received = statement(main, *(others.toList() + him).mapIndexed { i, name -> line(i + 2, "${i + 21}.00", "حوالة محلية واردة BENEFICIARY $name OTHER BANK") }.toTypedArray())
        assertEquals(List(5) { FinancialTransactionType.EXTERNAL_TRANSFER_IN }, kinds(received))
        // A bank that prints the holder on every transfer says nothing about where the money went.
        assertEquals(List(4) { out }, kinds(transfers({ "حوالة محلية صادرة $him TO $it" }, *others)))
    }

    private fun dollars(id: String, amount: String, day: Int, riyals: String?) =
        LedgerFact(tx(id, "-1.00", day).copy(amount = Money(BigDecimal(amount), Currency.USD)), riyals?.let(::BigDecimal), "BANK_SNB", decided = false)

    @Test
    fun foreignPurchasesCloseToEachOtherEachTakeALineAndNoneIsAdded() {
        val plan = planner.plan(listOf(statement(main, line(5, "-76.10", "SHOP"), line(7, "-76.30", "SHOP"), line(8, "-83.90", "SHOP"))),
            facts(listOf(dollars("a", "20.00", 5, "75.00"), dollars("b", "20.00", 7, "75.00"), dollars("c", "22.00", 8, "82.50"))))
        assertTrue(plan.added.isEmpty())
        assertEquals(mapOf("a" to "76.10", "b" to "76.30", "c" to "83.90"), plan.corrected.associate { it.after.id to it.after.amount.amount.toPlainString() })
        // A third line of the same size had no message: only one is added, and the total is the statement's.
        val more = planner.plan(listOf(statement(main, line(5, "-76.10", "SHOP"), line(6, "-76.20", "SHOP"), line(7, "-76.30", "SHOP"))),
            facts(listOf(dollars("a", "20.00", 5, "75.00"), dollars("b", "20.00", 7, "75.00"))))
        assertEquals(1 to 2, more.added.size to more.corrected.size)
    }

    @Test
    fun aForeignPurchaseWithNoRateHoldsBackTheLinesItMayBe() {
        val one = planner.plan(listOf(statement(main, line(5, "-76.10", "SHOP"))), facts(listOf(dollars("a", "20.00", 5, null))))
        assertEquals("76.10", one.corrected.single().after.amount.amount.toPlainString())
        val two = planner.plan(listOf(statement(main, line(5, "-76.10", "SHOP"), line(6, "-79.00", "SHOP"), line(6, "-500.00", "SHOP"))), facts(listOf(dollars("a", "20.00", 5, null))))
        assertEquals(listOf("76.10", "79.00"), two.undetermined.map { it.signed.abs().toPlainString() })
        assertEquals(listOf("500.00"), two.added.map { it.amount.amount.toPlainString() })
        assertTrue("it is looked at again when its rate comes", "a" !in two.unmatched)
    }

    @Test
    fun anAccountIsNotDebitedTwiceWhenItsOwnTransferWasNotJoined() {
        val out = tx("said", "-300.00", 5, FinancialTransactionType.EXTERNAL_TRANSFER_OUT)
        val into = statement(wallet, line(5, "300.00", "حوالة واردة من SA0010" + "0".repeat(14) + "5555"))
        val plan = planner.plan(listOf(into), facts(listOf(LedgerFact(out, null, "BANK_SNB", decided = true))))
        assertEquals(listOf(null, wallet.containerId, FinancialTransactionType.SELF_TRANSFER), plan.added.single().let { listOf(it.sourceContainerId, it.destinationContainerId, it.type) })
        // Two equal ones the same day and their two lines are two moves.
        val twice = planner.plan(listOf(statement(wallet, *Array(2) { line(5, "300.00", "حوالة واردة من SA0010" + "0".repeat(14) + "5555") })),
            facts(listOf("x", "y").map { LedgerFact(out.copy(id = it, linkedParsedEventIds = listOf("event-$it")), null, "BANK_SNB", decided = false) }))
        assertTrue(twice.added.isEmpty())
        assertEquals(setOf("x", "y"), twice.corrected.filter { it.after.destinationContainerId == wallet.containerId }.map { it.after.id }.toSet())
    }

    @Test
    fun theLastDaysAreNotTakenForGranted() {
        // Bought on the last day and not printed yet, beside money in of the same amount no message told of.
        val plan = planner.plan(listOf(statement(main, line(31, "100.00", "حوالة واردة"), closing = "500.00")), facts(listOf(LedgerFact(tx("late", "-100.00", 31), null, "BANK_SNB", decided = false))))
        assertEquals(1 to 0, plan.added.size to plan.corrected.size)
        assertEquals("400.00", plan.accounts.single().balanceAfter?.toPlainString())
    }

    private fun plan(statements: List<ParsedBankStatement>, vararg ledger: FinancialTransaction, own: List<QualifiedAccount> = listOf(main, wallet, card)) =
        planner.plan(statements, facts(ledger.map { LedgerFact(it, null, "BANK_SNB", decided = false) }, own = own))

    private fun facts(ledger: List<LedgerFact>, setAside: List<SetAsideFact> = emptyList(), own: List<QualifiedAccount> = listOf(main, wallet, card)) =
        PlannerFacts(ledger, setAside, own, cardAccounts = mapOf("card:BANK_SNB:1111" to main.containerId), ownerNames = emptySet())

    private fun assertAllSettled(plan: StatementPlan) = assertEquals(plan.lines.map { it.id }.toSet(), plan.settled.keys)

    private class Line(val day: Int, val signed: BigDecimal, val text: String)

    private fun line(day: Int, signed: String, text: String) = Line(day, BigDecimal(signed), text)

    private fun statement(account: QualifiedAccount, vararg lines: Line, closing: String? = null) = ParsedBankStatement(CanonicalStatementFormat.VERSION,
        StatementCoverage(LocalDate.of(2026, 10, 1), LocalDate.of(2026, 10, 31)), listOf(account), lines.mapIndexed { i, line ->
            BankStatementEntry(i + 1, account.bank, account.accountMasked, LocalDate.of(2026, 10, line.day), null, "", if (line.signed.signum() < 0) StatementDirection.DEBIT else StatementDirection.CREDIT,
                Money(line.signed.abs(), Currency.SAR), line.text, null, account.card)
        }, emptyList(), closing?.let { StatementProof(BigDecimal.ZERO, BigDecimal(it)) })

    private fun at(day: Int, month: Int = 10) = LocalDate.of(2026, month, day).atTime(LocalTime.of(20, 15)).atZone(zone).toInstant()

    private fun tx(id: String, signed: String, day: Int, type: FinancialTransactionType = FinancialTransactionType.EXPENSE, source: String = main.containerId, month: Int = 10) =
        FinancialTransaction(id, type, Money(BigDecimal(signed).abs(), Currency.SAR), at(day, month), source, null, "Shop", null, null, listOf("event-$id"), occurredAtZone = zone.id)
}
