package com.baraa.masroof.domain.rules

import com.baraa.masroof.core.money.Currency
import com.baraa.masroof.core.money.Money
import com.baraa.masroof.domain.model.FinancialTransaction
import com.baraa.masroof.domain.model.FinancialTransactionType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate

/** Invented names and amounts. */
class FinanceCompanyPolicyTest {
    private fun tx(type: FinancialTransactionType, merchant: String? = null, counterparty: String? = null,
        source: String? = "account:BANK_SNB:1111") = FinancialTransaction(
        id = "t", type = type, amount = Money.of("500", Currency.SAR), occurredAt = Instant.parse("2026-09-15T09:00:00Z"),
        sourceContainerId = source, destinationContainerId = null, merchant = merchant, counterparty = counterparty,
        categoryId = null, linkedParsedEventIds = listOf("e"),
    )

    @Test
    fun knownLendersAreRecognisedInBothLanguagesAndOrdinaryNamesAreNot() {
        listOf("EMKAN FINANCE", "شركة إمكان للتمويل", "Tamara", "تمارا", "TABBY SA", "تابي", "شركة الاختبار للتمويل",
            "TEST FINANCE COMPANY").forEach { assertTrue(FinanceCompanyPolicy.isFinanceCompany(it), it) }
        listOf("TAMARAH RESTAURANT", "MINISTRY OF FINANCE", "وزارة المالية", "TEST MARKET", "", null, "تابيوكا")
            .forEach { assertFalse(FinanceCompanyPolicy.isFinanceCompany(it), it.toString()) }
    }

    @Test
    fun aPaymentToAFinanceCompanyIsACommitmentPaymentFromAnyAccountOrCard() {
        val byCard = FinanceCompanyPolicy.asRepayment(tx(FinancialTransactionType.EXPENSE, merchant = "EMKAN FINANCE", source = "card:BANK_SNB:2222"))
        assertEquals(FinancialTransactionType.LOAN_REPAYMENT, byCard.type)
        assertNull(byCard.categoryId)
        assertEquals("card:BANK_SNB:2222", byCard.sourceContainerId)

        val byBill = FinanceCompanyPolicy.asRepayment(tx(FinancialTransactionType.BILL_PAYMENT), otherNames = listOf("تمارا"))
        assertEquals(FinancialTransactionType.LOAN_REPAYMENT, byBill.type)
        assertFalse(FinanceCompanyPolicy.isSettlement(byBill))

        // A bank transfer pays the debt itself off.
        val byTransfer = FinanceCompanyPolicy.asRepayment(tx(FinancialTransactionType.EXTERNAL_TRANSFER_OUT, counterparty = "شركة إمكان للتمويل"))
        assertEquals(FinancialTransactionType.LOAN_REPAYMENT, byTransfer.type)
        assertTrue(FinanceCompanyPolicy.isSettlement(byTransfer))
        assertFalse(FinancialImpactCalculator.forType(byTransfer.type).countsAsExpense)
    }

    @Test
    fun otherPaymentsAndOtherTypesStayAsTheyAre() {
        val shop = tx(FinancialTransactionType.EXPENSE, merchant = "TEST MARKET")
        assertEquals(shop, FinanceCompanyPolicy.asRepayment(shop))
        val incoming = tx(FinancialTransactionType.EXTERNAL_TRANSFER_IN, counterparty = "EMKAN FINANCE")
        assertEquals(incoming, FinanceCompanyPolicy.asRepayment(incoming))
        val own = tx(FinancialTransactionType.SELF_TRANSFER, counterparty = "EMKAN FINANCE")
        assertEquals(own, FinanceCompanyPolicy.asRepayment(own))
    }

    @Test
    fun aDebitInsideTheFinancingIsMarkedAndTheMarkComesOffWhole() {
        val fee = tx(FinancialTransactionType.FEE)
        val marked = FinanceCompanyPolicy.markInside(fee)
        assertEquals(FinancialTransactionType.ADJUSTMENT, marked.type)
        assertEquals(FinancialTransactionType.FEE, FinanceCompanyPolicy.insideOriginalType(marked))
        assertEquals(marked, FinanceCompanyPolicy.markInside(marked))
        assertEquals(fee, FinanceCompanyPolicy.unmarkInside(marked))
        assertNull(FinanceCompanyPolicy.insideOriginalType(tx(FinancialTransactionType.ADJUSTMENT)))
    }

    private fun move(id: String, day: Int, amount: String, funding: Boolean, hour: Int = 10) = LiabilityMovement(
        id, "BANK_TEST", LocalDate.of(2026, 11, day), Instant.parse("2026-11-%02dT%02d:00:00Z".format(day, hour)), BigDecimal(amount), funding,
    )

    /** One payment of 1,000 feeds the installment 600, the late fee 50 and, days later, the 350 left: nothing is counted twice. */
    @Test
    fun aPaymentCoversTheInstallmentTheLateFeeAndTheRestTakenLater() {
        val covered = LiabilityFundingLedger.coveredDebits(listOf(
            // The debits carry an earlier hour than the payment of the same day: the payment still comes first.
            move("installment", 27, "600", funding = false, hour = 8),
            move("late-fee", 27, "50", funding = false, hour = 8),
            move("payment", 27, "1000", funding = true, hour = 12),
            move("rest", 30, "350", funding = false),
        ))
        assertEquals(setOf("installment", "late-fee", "rest"), covered)
    }

    @Test
    fun aDebitNoPaymentFedStaysCounted() {
        // Money that reached the financing account another way (the owner's own transfer) is not in the pool.
        assertEquals(emptySet<String>(), LiabilityFundingLedger.coveredDebits(listOf(move("installment", 1, "600", funding = false))))
        val partly = LiabilityFundingLedger.coveredDebits(listOf(
            move("payment", 1, "100", funding = true),
            move("fee", 2, "100", funding = false),
            move("installment", 3, "600", funding = false),
        ))
        assertEquals(setOf("fee"), partly)
    }
}
