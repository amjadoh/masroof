package com.baraa.masroof.presentation.dashboard

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.baraa.masroof.application.dashboard.LoanOverview

@Composable
fun LoanDetailScreen(
    loan: LoanOverview,
    state: DashboardUiState,
    onBack: () -> Unit,
    onOpenTransaction: (String) -> Unit,
    actions: com.baraa.masroof.application.commitment.OwedItemActions? = null,
) {
    val loanTransactions = DashboardSummaryTransactionFilter.forLoan(
        transactions = state.allTransactions,
        bank = loan.bank,
        loanType = loan.loanType,
        involvementByTransactionId = state.transactionLoanInvolvement,
    )

    DashboardSummaryScaffold(
        title = androidx.compose.ui.res.stringResource(com.baraa.masroof.R.string.reference_loan_detail_title),
        state = state,
        onBack = onBack,
        showPeriod = false,
    ) {
        LoanDetailSummaryCard(
            loan = loan,
            modifier = Modifier.fillMaxWidth(),
            dues = state.duesOf(loan),
            glance = state.glance,
            menu = { LoanMenu(loan, actions) },
        )
        LoanEndedCard(loan)

        DashboardSummaryTransactionsSection(
            transactions = loanTransactions,
            onOpenTransaction = onOpenTransaction,
            ownedCards = state.ownedCards,
            title = androidx.compose.ui.res.stringResource(com.baraa.masroof.R.string.reference_loan_movements),
        )
    }
}
