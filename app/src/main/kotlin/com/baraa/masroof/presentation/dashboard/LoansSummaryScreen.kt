package com.baraa.masroof.presentation.dashboard

import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import com.baraa.masroof.presentation.common.MasroofText as Text
import com.baraa.masroof.presentation.common.MasroofTextButton as TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.baraa.masroof.R
import com.baraa.masroof.application.dashboard.LoanOverview
import com.baraa.masroof.presentation.common.MasroofSectionTitle

@Composable
fun LoansSummaryRoute(
    viewModel: DashboardViewModel,
    initialSelectedLoanKey: String? = null,
    detailBackExitsSummary: Boolean = false,
    onInitialSelectionConsumed: () -> Unit = {},
    onBack: () -> Unit,
    onOpenTransaction: (String) -> Unit,
) {
    val state by viewModel.uiState.collectAsState()
    // Chosen from the first frame, so the list never shows before the loan that was tapped.
    var selectedLoanKey by rememberSaveable { mutableStateOf(initialSelectedLoanKey) }
    val followedLoans = state.followedLoansOverview()

    androidx.compose.runtime.LaunchedEffect(initialSelectedLoanKey) {
        if (initialSelectedLoanKey != null) {
            selectedLoanKey = initialSelectedLoanKey
            onInitialSelectionConsumed()
        }
    }

    val selectedLoan = selectedLoanKey?.let { key ->
        followedLoans?.loans?.find { LoanOwnershipKey.of(it) == key }
    }

    fun clearLoanSelection() {
        if (detailBackExitsSummary) {
            onBack()
        } else {
            selectedLoanKey = null
        }
    }

    BackHandler {
        when {
            selectedLoan != null -> clearLoanSelection()
            else -> onBack()
        }
    }

    when {
        selectedLoan != null -> {
            LoanDetailScreen(
                loan = selectedLoan,
                state = state,
                onBack = { clearLoanSelection() },
                onOpenTransaction = onOpenTransaction,
                actions = viewModel.owedActions,
            )
        }

        else -> {
            LoansSummaryScreen(
                state = state,
                onBack = onBack,
                onOpenLoan = { loan -> selectedLoanKey = LoanOwnershipKey.of(loan) },
                actions = viewModel.owedActions,
            )
        }
    }
}

@Composable
fun LoansSummaryScreen(
    state: DashboardUiState,
    onBack: () -> Unit,
    onOpenLoan: (LoanOverview) -> Unit,
    actions: com.baraa.masroof.application.commitment.OwedItemActions? = null,
    finishedExpanded: Boolean = false,
) {
    val followedLoans = state.followedLoansOverview()

    DashboardSummaryScaffold(
        title = stringResource(R.string.dashboard_loans_summary_screen_title),
        state = state,
        onBack = onBack,
        showPeriod = false,
        columns = true,
    ) {
        if (followedLoans == null || !followedLoans.hasContent) {
            Text(
                stringResource(R.string.dashboard_loans_summary_empty),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
        com.baraa.masroof.ui.components.MasroofColumns {
        com.baraa.masroof.presentation.common.MasroofColumnPart {
            if (followedLoans.loans.isEmpty()) Text(
                stringResource(R.string.loans_none_running),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            ) else DashboardSummaryHeroCard(spec = loansSummaryHeroSpec(overview = followedLoans))
        }
        com.baraa.masroof.presentation.common.MasroofColumnPart(second = true) {
            followedLoans.loans.forEach { loan ->
                LoanCompactListRow(
                    loan = loan,
                    onClick = { onOpenLoan(loan) },
                    menu = { tint -> LoanMenu(loan, actions, tint = tint) },
                )
            }
            FinishedLoansSection(followedLoans.finished, actions, finishedExpanded)
        }
        }
        }
    }
}

@Composable
fun LoanCompactListRow(loan: LoanOverview, onClick: () -> Unit, modifier: Modifier = Modifier, menu: (@Composable (androidx.compose.ui.graphics.Color) -> Unit)? = null) {
    LoanSummaryTile(loan, modifier, onClick, menu)
}
