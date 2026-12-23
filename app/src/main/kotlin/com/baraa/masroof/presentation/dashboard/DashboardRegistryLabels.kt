package com.baraa.masroof.presentation.dashboard

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.baraa.masroof.R
import com.baraa.masroof.application.dashboard.CreditCardDashboardRow
import com.baraa.masroof.domain.ids.FinancialContainerIdParser
import com.baraa.masroof.domain.model.Bank
import com.baraa.masroof.presentation.common.formatCardLast4

object DashboardRegistryLabels {
    fun customName(displayName: String?): String? =
        displayName?.trim()?.takeIf { it.isNotEmpty() }

    fun accountLast4(maskedNumber: String): String {
        val trimmed = maskedNumber.trim()
        val last4 = if (trimmed.length <= 4) trimmed else trimmed.takeLast(4)
        return formatCardLast4(last4)
    }
}

@Composable
fun OwnedAccountUi.displayLabel(): String {
    val custom = DashboardRegistryLabels.customName(displayName)
    if (custom != null) return custom
    return stringResource(
        R.string.dashboard_account_item,
        DashboardRegistryLabels.accountLast4(maskedNumber),
    )
}

/**
 * Accounts screen title: the user's name for the account; otherwise "الحساب الرئيسي" when it is
 * the bank's only account, else the account number label until the user names it.
 */
@Composable
fun OwnedAccountUi.summaryTitle(onlyAccountInBank: Boolean): String {
    DashboardRegistryLabels.customName(displayName)?.let { return it }
    return if (onlyAccountInBank) stringResource(R.string.dashboard_account_main) else displayLabel()
}

@Composable
fun OwnedCardUi.displayLabel(): String {
    val custom = DashboardRegistryLabels.customName(displayName)
    if (custom != null) return custom
    return stringResource(R.string.dashboard_credit_card_last4, formatCardLast4(last4))
}

@Composable
fun CreditCardDashboardRow.displayLabel(ownedCards: List<OwnedCardUi>): String {
    val match = ownedCards.find { it.bank == bank && it.last4 == last4 }
    val custom = DashboardRegistryLabels.customName(match?.displayName)
    if (custom != null) return custom
    return stringResource(R.string.dashboard_credit_card_last4, formatCardLast4(last4))
}

/** Localized like credit cards: the user's name, else "بطاقة ···1234" (never the English registry default). */
@Composable
fun com.baraa.masroof.application.dashboard.DebitCardOverview.displayLabel(ownedCards: List<OwnedCardUi>): String =
    cardDisplayLabel(ownedCards, bank, last4)

/** Mada cards read "مدى"; other networks read "خصم مباشر · فيزا"; unknown network reads "خصم مباشر". */
@Composable
fun debitCardTypeLabel(network: com.baraa.masroof.domain.model.CardNetwork?): String = when (network) {
    com.baraa.masroof.domain.model.CardNetwork.MADA -> stringResource(R.string.card_network_mada)
    null, com.baraa.masroof.domain.model.CardNetwork.UNKNOWN -> stringResource(R.string.settings_card_type_debit)
    else -> stringResource(R.string.settings_card_type_debit) + " · " + com.baraa.masroof.presentation.settings.cardNetworkLabel(network)
}

@Composable
fun accountDisplayLabel(
    accounts: List<OwnedAccountUi>,
    bank: Bank,
    maskedNumber: String,
): String = accountDisplayLabel(LocalContext.current, accounts, bank, maskedNumber)

fun accountDisplayLabel(
    context: Context,
    accounts: List<OwnedAccountUi>,
    bank: Bank,
    maskedNumber: String,
): String {
    val match = accounts.find { it.bank == bank && it.maskedNumber == maskedNumber }
    val custom = DashboardRegistryLabels.customName(match?.displayName)
    if (custom != null) return custom
    return context.getString(
        R.string.dashboard_account_item,
        DashboardRegistryLabels.accountLast4(maskedNumber),
    )
}

@Composable
fun accountDisplayLabel(
    accounts: List<OwnedAccountUi>,
    containerId: String,
): String? = accountDisplayLabel(LocalContext.current, accounts, containerId)

fun accountDisplayLabel(
    context: Context,
    accounts: List<OwnedAccountUi>,
    containerId: String,
): String? {
    val bankId = containerId.removePrefix("account:").substringBefore(':').trim().takeIf { it.isNotEmpty() }
        ?: return null
    val masked = FinancialContainerIdParser.accountMaskedNumber(containerId) ?: return null
    return accountDisplayLabel(context, accounts, Bank(bankId), masked)
}

@Composable
fun cardDisplayLabel(
    cards: List<OwnedCardUi>,
    bank: Bank,
    last4: String,
): String {
    val match = cards.find { it.bank == bank && it.last4 == last4 }
    val custom = DashboardRegistryLabels.customName(match?.displayName)
    if (custom != null) return custom
    return stringResource(R.string.dashboard_credit_card_last4, formatCardLast4(last4))
}

@Composable
fun cardDisplayLabel(
    cards: List<OwnedCardUi>,
    last4: String,
): String = cardDisplayLabel(LocalContext.current, cards, last4)

fun cardDisplayLabel(
    context: Context,
    cards: List<OwnedCardUi>,
    last4: String,
): String = cardDisplayLabel(context, cards.find { it.last4 == last4 }, last4)

/** Label for a [CardOwnershipKey] (`bankId:last4`), using the card registered at that bank. */
@Composable
fun cardKeyDisplayLabel(cards: List<OwnedCardUi>, cardKey: String): String =
    cardKeyDisplayLabel(LocalContext.current, cards, cardKey)

fun cardKeyDisplayLabel(context: Context, cards: List<OwnedCardUi>, cardKey: String): String =
    cardDisplayLabel(context, cards.find { CardOwnershipKey.of(it) == cardKey }, cardKey.substringAfterLast(':'))

/** A custom name wins; a registry Mada card says Mada; any other card stays "Card", since rows do not know credit vs debit. */
private fun cardDisplayLabel(context: Context, match: OwnedCardUi?, last4: String): String {
    val custom = DashboardRegistryLabels.customName(match?.displayName)
    if (custom != null) return custom
    return context.getString(R.string.dashboard_credit_card_last4, formatCardLast4(last4))
}

@Composable
fun cardDisplayLabelFromTransaction(
    row: TransactionPreviewUi,
    cards: List<OwnedCardUi>,
): String? {
    val last4 = row.cardLast4 ?: return null
    val containerId = listOfNotNull(row.sourceContainerId, row.destinationContainerId)
        .firstOrNull { it.startsWith("card:") }
    val bank = containerId?.let { FinancialContainerIdParser.cardBankId(it)?.let(::Bank) }
    return if (bank != null) {
        cardDisplayLabel(cards, bank, last4)
    } else {
        cardDisplayLabel(cards, last4)
    }
}

/** The owner's own name for a financing, or its bank's name in the app's language. */
@Composable
internal fun com.baraa.masroof.application.dashboard.LoanOverview.label(): String {
    if (displayLabel != com.baraa.masroof.application.dashboard.RegistryDisplayLabels.loanTypeLabel(loanType)) return displayLabel
    val context = androidx.compose.ui.platform.LocalContext.current
    return com.baraa.masroof.application.dashboard.LocalizedDueNames { context }.loan(bank, loanType)
}

/** The owner's own name for a prepaid card, or its bank's name and digits in the app's language. */
@Composable
internal fun com.baraa.masroof.application.dashboard.PrepaidCardOverview.label(): String {
    if (displayLabel != "Prepaid ••$last4") return displayLabel
    val context = androidx.compose.ui.platform.LocalContext.current
    return com.baraa.masroof.application.dashboard.LocalizedDueNames { context }.card(bank, last4)
}
