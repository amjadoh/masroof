package com.baraa.masroof.application.dashboard

import com.baraa.masroof.core.money.Currency
import com.baraa.masroof.core.money.Money
import com.baraa.masroof.domain.model.FinancialTransactionType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TransactionListWorkflowTest {
    private val workflow = TransactionListWorkflow()

    @Test fun filteredForeignRowsDoNotInventAPrimaryCurrencyTotal() {
        val rows = listOf(row("sar", "local", "10"), row("usd", "foreign", "20", Currency.USD))
        val projection = workflow.project(rows, TransactionListQuery(searchQuery = "foreign"))
        assertEquals(listOf(1), projection.selection.indices)
        assertNull(projection.selection.totalAmount)
    }

    @Test fun selectionKeepsInputOrderAndDoesNotConfuseDuplicateDisplayIds() {
        val rows = listOf(row("same", "alpha", "10"), row("same", "beta", "20"))
        val projection = workflow.project(rows, TransactionListQuery(searchQuery = "beta"))
        assertEquals(listOf(1), projection.selection.indices)
        assertEquals(Money.of("20", Currency.SAR), projection.selection.totalAmount)
    }

    @Test fun mixedIncomeAndPurchaseHaveNoTotal() {
        val rows = listOf(row("salary", "salary", "5000", type = FinancialTransactionType.INCOME), row("buy", "buy", "100"))
        val projection = workflow.project(rows, TransactionListQuery())
        assertEquals(listOf(0, 1), projection.selection.indices)
        assertNull(projection.selection.totalAmount)
    }

    @Test fun sarAndUsdRowsHaveNoTotal() {
        val rows = listOf(row("sar", "local", "10"), row("usd", "foreign", "20", Currency.USD))
        val projection = workflow.project(rows, TransactionListQuery())
        assertEquals(listOf(0, 1), projection.selection.indices)
        assertNull(projection.selection.totalAmount)
    }

    @Test fun theNotificationShowsOnlyWhatTheTotalsLeftOut() {
        val rows = listOf(row("sar", "local", "10"), row("usd", "foreign", "20", Currency.USD).copy(unconverted = true),
            row("rated", "foreign", "30", Currency.USD))
        val query = TransactionListQuery(unconvertedOnly = true)
        assertEquals(listOf(1), workflow.project(rows, query).selection.indices)
        assertEquals(true, query.isActive)
    }

    private fun row(
        id: String,
        title: String,
        amount: String,
        currency: Currency = Currency.SAR,
        type: FinancialTransactionType = FinancialTransactionType.EXPENSE,
    ) = TransactionListRow(id, title, Money.of(amount, currency), type,
            null, null, null, title)
}
