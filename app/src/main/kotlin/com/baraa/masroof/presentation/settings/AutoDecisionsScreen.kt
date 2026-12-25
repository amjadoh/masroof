package com.baraa.masroof.presentation.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.baraa.masroof.R
import com.baraa.masroof.application.review.auto.AutoDecisionKind
import com.baraa.masroof.application.review.auto.AutoDecisionView
import com.baraa.masroof.domain.model.Bank
import com.baraa.masroof.presentation.common.MasroofCard
import com.baraa.masroof.presentation.common.MasroofSecondaryScaffold
import com.baraa.masroof.presentation.common.MasroofText
import com.baraa.masroof.presentation.common.MasroofTextButton
import com.baraa.masroof.presentation.locale.formatLocalizedMoney
import com.baraa.masroof.presentation.locale.formatLocalizedTransactionDate
import com.baraa.masroof.ui.theme.MasroofSpacing
import java.time.ZoneId

/** What went wrong on the log of decisions. */
enum class DecisionsProblem { READ, UNDO }

@Composable
internal fun AutoDecisionsRoute(viewModel: SettingsViewModel, onBack: () -> Unit) {
    val decisions by viewModel.decisions.collectAsState()
    LaunchedEffect(Unit) { viewModel.loadDecisions() }
    val problem by viewModel.decisionsProblem.collectAsState()
    AutoDecisionsScreen(decisions, onBack, viewModel::undoDecision, problem, viewModel::loadDecisions)
}

/** What the app decided without asking, newest first. Nothing here waits for an answer; each line can be taken back. */
@Composable
internal fun AutoDecisionsScreen(decisions: List<AutoDecisionView>, onBack: () -> Unit, onUndo: (String) -> Unit,
    problem: DecisionsProblem? = null, onRetry: () -> Unit = {}) {
    MasroofSecondaryScaffold(stringResource(R.string.auto_review_log_title), onBack, stringResource(R.string.settings_back)) { modifier ->
        if (decisions.isEmpty() && problem == DecisionsProblem.READ) {
            Column(modifier, verticalArrangement = Arrangement.spacedBy(MasroofSpacing.sectionGap)) {
                Problem(problem)
                com.baraa.masroof.presentation.common.MasroofOutlinedButton(onRetry) { MasroofText(stringResource(R.string.dashboard_retry)) }
            }
            return@MasroofSecondaryScaffold
        }
        if (decisions.isEmpty()) {
            MasroofText(stringResource(R.string.auto_review_log_empty), modifier, color = MaterialTheme.colorScheme.onSurfaceVariant)
            return@MasroofSecondaryScaffold
        }
        LazyColumn(modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(MasroofSpacing.sectionGap)) {
            problem?.let { item(key = "problem") { Problem(it) } }
            items(decisions, key = { it.id }) { DecisionCard(it, onUndo) }
        }
    }
}

@Composable
private fun Problem(problem: DecisionsProblem) = MasroofText(stringResource(when (problem) {
    DecisionsProblem.READ -> R.string.auto_review_log_failed
    DecisionsProblem.UNDO -> R.string.auto_review_undo_failed
}), color = MaterialTheme.colorScheme.error)

@Composable
private fun DecisionCard(decision: AutoDecisionView, onUndo: (String) -> Unit) {
    MasroofCard {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MasroofSpacing.sectionGap)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(MasroofSpacing.hairlineGap)) {
                MasroofText(title(decision), style = MaterialTheme.typography.bodyMedium)
                val place = listOfNotNull(decision.bankId?.let { settingsBankLabel(Bank(it)) }, decision.accountLast4?.takeLast(4),
                    formatLocalizedTransactionDate(decision.at.atZone(ZoneId.systemDefault()).toLocalDate())).joinToString(" · ")
                MasroofText(place, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                decision.amount?.let { MasroofText(formatLocalizedMoney(it), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
            if (decision.undone) MasroofText(stringResource(R.string.auto_decision_undone), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            else MasroofTextButton(onClick = { onUndo(decision.id) }, modifier = Modifier.testTag("undo-decision-${decision.id}")) { MasroofText(stringResource(R.string.auto_review_undo)) }
        }
    }
}

@Composable
private fun title(decision: AutoDecisionView): String = stringResource(when (decision.kind) {
    AutoDecisionKind.PATTERN_APPROVED -> R.string.auto_decision_format
    AutoDecisionKind.MESSAGE_QUIETED -> if (decision.countedIncoming != null) R.string.auto_decision_doubtful else R.string.auto_decision_quiet
    AutoDecisionKind.ACCOUNT_ADDED -> R.string.auto_decision_account
    AutoDecisionKind.CARD_ADDED -> R.string.auto_decision_card
    AutoDecisionKind.CARD_PAYMENT_PROVEN -> R.string.auto_decision_card_payment
    AutoDecisionKind.LOAN_BILLER_LEARNED -> R.string.auto_decision_biller
    AutoDecisionKind.MESSAGES_JOINED -> R.string.auto_decision_joined
    AutoDecisionKind.LOAN_CLOSED -> R.string.auto_decision_loan
    AutoDecisionKind.UNSEEN_MOVEMENT -> R.string.auto_decision_unseen
    AutoDecisionKind.OWN_TRANSFER -> R.string.auto_decision_own_transfer
    AutoDecisionKind.STATEMENT_LINE_COVERED -> R.string.auto_decision_line
})
