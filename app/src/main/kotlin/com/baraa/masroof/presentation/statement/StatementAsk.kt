package com.baraa.masroof.presentation.statement

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.baraa.masroof.R
import com.baraa.masroof.application.locale.AppDigits
import com.baraa.masroof.application.statement.DriftedAccount
import com.baraa.masroof.domain.statement.ActualPrepaid
import com.baraa.masroof.domain.model.Bank
import com.baraa.masroof.presentation.settings.settingsBankLabel
import com.baraa.masroof.ui.glance.GlanceDoubtLine

/** The one account worth a statement now, and the way to upload it. */
class StatementAsk(val account: DriftedAccount?, val prepaid: List<ActualPrepaid> = emptyList(), val onUpload: () -> Unit)

val LocalStatementAsk = staticCompositionLocalOf { StatementAsk(null) {} }

/** One quiet line, only while an account's balance is not what its bank wrote. */
@Composable
internal fun StatementAskLine(modifier: Modifier = Modifier) {
    val ask = LocalStatementAsk.current
    val account = ask.account ?: return
    GlanceDoubtLine(AppDigits.display(stringResource(R.string.statement_drift_line, settingsBankLabel(Bank(account.bankId)), account.number.takeLast(4))),
        stringResource(R.string.statement_drift_action), ask.onUpload, modifier)
}

/** His money on prepaid cards, in each of its currencies: said beside the cash, for the total does not hold it. */
@Composable
internal fun PrepaidMoneyLine(modifier: Modifier = Modifier) {
    for ((card, money) in LocalStatementAsk.current.prepaid.groupBy { it.bank to it.last4 }) {
        // Each figure keeps its own direction, or a dollar sign beside riyals changes places with its number.
        val figures = money.map { com.baraa.masroof.presentation.locale.formatLocalizedMoney(it.amount) }
        com.baraa.masroof.presentation.common.MasroofText(stringResource(R.string.home_prepaid_beside_cash, settingsBankLabel(card.first), figures.joinToString(" + ") { "\u2068$it\u2069" },
            money.mapNotNull { it.at }.maxOrNull()?.let { com.baraa.masroof.presentation.locale.formatLocalizedTransactionDate(it.atZone(java.time.ZoneId.systemDefault()).toLocalDate(), "d MMMM") }.orEmpty()),
            modifier, style = androidx.compose.material3.MaterialTheme.typography.bodySmall, color = androidx.compose.material3.MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
