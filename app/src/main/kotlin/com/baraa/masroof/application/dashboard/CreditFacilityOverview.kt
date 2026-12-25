package com.baraa.masroof.application.dashboard

import com.baraa.masroof.core.money.Currency
import com.baraa.masroof.core.money.Money
import com.baraa.masroof.domain.ids.FinancialContainerIdFactory
import com.baraa.masroof.domain.model.Bank
import com.baraa.masroof.domain.model.CardRegistryEntry
import com.baraa.masroof.domain.model.CardRole
import com.baraa.masroof.domain.model.FinancialTransaction
import com.baraa.masroof.domain.model.FinancialTransactionType
import com.baraa.masroof.parsing.repository.ParsedEventRecord
import java.time.LocalDate

/** One amount owed on a card and the day it is asked for. */
data class CardDuePart(val kind: Kind, val amount: Money, val payBy: LocalDate?) {
    enum class Kind {
        /** What is left of the bank's statement, by the bank's own date. */
        STATEMENT,
        /** What was bought after that statement, by the day the running one closes. */
        AFTER_STATEMENT,
        /** Everything owed, while no statement stands. */
        WHOLE,
    }
}

data class CreditFacilityOverview(
    val bank: Bank,
    val primary: CreditCardDashboardRow,
    val supplementaries: List<CreditCardDashboardRow>,
    val facilityDue: StatementDueSnapshot?,
    val facilitySalaryPeriodSpending: SignedMoneyAmount,
    val facilityStatementSpending: SignedMoneyAmount,
    val aggregateStatementPeriodLabel: String?,
    val salaryPeriodLabel: String?,
    val currency: Currency,
    /** See [estimateCurrentOwed]; null when no statement due is known. */
    val currentOwed: SignedMoneyAmount? = null,
    /** Set when the primary card has a companion limit. Without a standing statement [facilityDue] holds its positive part. */
    val companionDue: CompanionDue? = null,
    /** What was bought after the statement in [facilityDue]: by the day the running statement closes, not by that statement's date. */
    val beforeClose: StatementDueSnapshot? = null,
    /** What is still to pay of the bank's statement in [facilityDue]; null when that due is not a standing statement. */
    val statementLeft: Money? = null,
    /** Paid into any of its cards since the statement in [facilityDue]; null while each card counts from the same statement. */
    val paidSinceDue: Money? = null,
    /** The same payments in the currency of [facilityDue], when that is not the card's; null when the movements were not read for it. */
    val paidInDueCurrency: Money? = null,
) {
    /** What is to be paid next: the statement while something of it is left, then what came after it. */
    val nextDue: StatementDueSnapshot?
        get() = when {
            statementLeft == null || facilityDue == null -> facilityDue
            statementLeft.amount.signum() == 0 && beforeClose != null -> beforeClose
            else -> facilityDue.copy(amount = statementLeft)
        }

    /** The amount that belongs beside the date of [nextDue]: never the whole debt on a statement's date. A credit is negative. */
    val nextDueShown: SignedMoneyAmount?
        get() = companionDue?.amount?.takeIf { beforeClose == null } ?: nextDue?.amount?.let { SignedMoneyAmount(it.amount, it.currency) }

    /** The day beside [nextDueShown]; null once nothing is left to pay, so no date stands beside a zero or a credit. */
    val nextDueDate: LocalDate? get() = nextDue?.takeIf { it.amount.amount.signum() > 0 }?.dueDate

    /** What is owed on the card, each amount on its own day. The card's page and the reminder read it here, so they cannot differ. */
    val dueParts: List<CardDuePart>
        get() = listOfNotNull(
            facilityDue?.let {
                val whole = statementLeft == null && companionDue != null
                CardDuePart(if (whole) CardDuePart.Kind.WHOLE else CardDuePart.Kind.STATEMENT, statementLeft ?: it.amount, it.dueDate)
            },
            beforeClose?.let { CardDuePart(CardDuePart.Kind.AFTER_STATEMENT, it.amount, it.dueDate) },
        ).filter { it.amount.amount.signum() > 0 }

    /** False when part of [currentOwed] has no day: what a card with no limit saved bought after its statement. */
    val everythingOwedHasADay: Boolean
        get() = currentOwed == null || dueParts.sumOf { it.amount.amount }.compareTo(currentOwed.amount.max(java.math.BigDecimal.ZERO)) == 0

    val allCards: List<CreditCardDashboardRow>
        get() = listOf(primary) + supplementaries

    val primaryLast4: String get() = primary.last4

    /** The key of its due among the commitments; with [closing], of what was bought after the statement and is due that day. */
    fun dueKey(closing: LocalDate? = null): String = "$DUE_PREFIX${bank.id}:$primaryLast4" + closing?.let { "#$it" }.orEmpty()

    private val cardContainerIds: Set<String> by lazy {
        allCards.map { FinancialContainerIdFactory.cardId(it.bank, it.last4) }.toSet()
    }

    /** A card payment counts toward [due] when it reaches one of this facility's cards on or after the due update. */
    fun isPaymentToward(due: StatementDueSnapshot, transaction: FinancialTransaction): Boolean =
        transaction.type == FinancialTransactionType.CREDIT_CARD_PAYMENT &&
            transaction.destinationContainerId in cardContainerIds &&
            !transaction.occurredAt.isBefore(due.updatedAt)

    companion object {
        /** What [dueKey] starts with for every card, and for nothing else among the commitments. */
        const val DUE_PREFIX = "credit:"
    }
}

data class CreditFacilitiesOverview(
    val facilities: List<CreditFacilityOverview>,
    val debitCards: List<DebitCardOverview>,
    val currency: Currency,
    val prepaidCards: List<PrepaidCardOverview> = emptyList(),
) {
    val cardCount: Int get() = facilities.sumOf { it.allCards.size } + debitCards.size + prepaidCards.size

    /** What every facility asks for next, each one once. Unknown or mixed-currency dues are not guessed. */
    val totalFacilityDue: Money?
        get() {
            val unique = facilities.distinctBy { "${it.bank.id}:${it.primaryLast4}" }
            if (unique.isEmpty() || unique.any { it.nextDue == null }) return null
            val amounts = unique.map { it.nextDue!!.amount }
            if (amounts.any { it.currency != amounts.first().currency }) return null
            return amounts.reduce { total, amount -> total + amount }
        }
    val hasContent: Boolean
        get() = facilities.isNotEmpty() || debitCards.isNotEmpty() || prepaidCards.isNotEmpty()
}

data class DebitCardOverview(
    val bank: Bank,
    val last4: String,
    val displayLabel: String,
    val linkedAccountLabel: String?,
    val linkedAccountMaskedNumber: String?,
    val network: com.baraa.masroof.domain.model.CardNetwork?,
    val salaryPeriodSpendingNet: SignedMoneyAmount,
    val salaryPeriodLabel: String?,
)

object CreditFacilityOverviewBuilder {
    fun build(
        overview: CreditCardsOverview,
        registryCards: List<CardRegistryEntry>,
        registryAccounts: List<com.baraa.masroof.domain.model.AccountRegistryEntry> = emptyList(),
        debitSpendingByCardKey: Map<String, SignedMoneyAmount> = emptyMap(),
        debitSalaryPeriodLabel: String? = overview.salaryPeriodLabel,
        parsedRecords: List<ParsedEventRecord> = emptyList(),
    ): CreditFacilitiesOverview {
        val ownedCredit = registryCards.filter {
            it.ownership.isOwned() &&
                CardRegistryDebitClassifier.isCreditRegistryEntry(
                    it,
                    parsedRecords = parsedRecords,
                )
        }
        val debitCards = registryCards
            .filter {
                it.ownership.isOwned() &&
                    CardRegistryDebitClassifier.isDebitRegistryEntry(
                        it,
                        parsedRecords = parsedRecords,
                    )
            }
            .map { entry ->
                val cardKey = CardTransactionInvolvementResolver.cardKey(entry.bank.id, entry.last4)
                DebitCardOverview(
                    bank = entry.bank,
                    last4 = entry.last4,
                    displayLabel = RegistryDisplayLabels.cardLabel(entry),
                    linkedAccountLabel = resolveLinkedAccountLabel(
                        entry = entry,
                        registryAccounts = registryAccounts,
                        parsedRecords = parsedRecords,
                    ),
                    linkedAccountMaskedNumber = entry.linkedAccountMaskedNumber
                        ?: DebitLinkedAccountInferrer.inferAccountLast4(
                            bank = entry.bank,
                            cardLast4 = entry.last4,
                            parsedRecords = parsedRecords,
                        ),
                    network = entry.cardNetwork,
                    salaryPeriodSpendingNet = debitSpendingByCardKey[cardKey]
                        ?: SignedMoneyAmount.zero(overview.currency),
                    salaryPeriodLabel = debitSalaryPeriodLabel,
                )
            }

        val rowByBankAndLast4 = overview.cards.associateBy { it.bank to it.last4 }
        val primaryEntries = ownedCredit.filter { it.cardRole == CardRole.PRIMARY }
        val supplementaryEntries = ownedCredit.filter { it.cardRole == CardRole.SUPPLEMENTARY }
        val standaloneEntries = ownedCredit.filter {
            it.cardRole == CardRole.STANDALONE || it.cardRole == null
        }

        val facilities = buildList {
            for (primaryEntry in primaryEntries) {
                val primaryRow = rowByBankAndLast4[primaryEntry.bank to primaryEntry.last4]
                    ?: placeholderRow(primaryEntry, overview)
                val supplements = supplementaryEntries
                    .filter {
                        it.bank == primaryEntry.bank && it.parentCardLast4 == primaryEntry.last4
                    }
                    .mapNotNull {
                        rowByBankAndLast4[it.bank to it.last4] ?: placeholderRow(it, overview)
                    }
                add(buildFacility(overview, primaryRow, supplements))
            }
            for (standalone in standaloneEntries) {
                val row = rowByBankAndLast4[standalone.bank to standalone.last4]
                    ?: placeholderRow(standalone, overview)
                add(buildFacility(overview, row, emptyList()))
            }
            val groupedKeys = (
                primaryEntries.map { it.bank to it.last4 } +
                    standaloneEntries.map { it.bank to it.last4 }
            ).toSet()
            val orphanSupplements = supplementaryEntries.filter { entry ->
                val parentKey = entry.bank to entry.parentCardLast4.orEmpty()
                parentKey !in groupedKeys
            }
            for (orphan in orphanSupplements) {
                val row = rowByBankAndLast4[orphan.bank to orphan.last4]
                    ?: placeholderRow(orphan, overview)
                add(buildFacility(overview, row, emptyList()))
            }
        }

        if (facilities.isEmpty() && debitCards.isEmpty()) {
            return CreditFacilitiesOverview(
                facilities = emptyList(),
                debitCards = emptyList(),
                currency = overview.currency,
            )
        }

        return CreditFacilitiesOverview(
            facilities = facilities,
            debitCards = debitCards,
            currency = overview.currency,
        )
    }

    private fun buildFacility(
        overview: CreditCardsOverview,
        primary: CreditCardDashboardRow,
        supplementaries: List<CreditCardDashboardRow>,
    ): CreditFacilityOverview {
        val all = listOf(primary) + supplementaries
        val due = resolveLatestStatementDue(all)
        return CreditFacilityOverview(
            bank = primary.bank,
            primary = primary,
            supplementaries = supplementaries,
            facilityDue = due,
            currentOwed = estimateCurrentOwed(due, all),
            facilitySalaryPeriodSpending = sumCreditCardSpending(all) { it.salaryPeriodSpendingNet },
            facilityStatementSpending = sumCreditCardSpending(all) { it.statementSpendingNet },
            aggregateStatementPeriodLabel = primary.statementPeriodLabel
                ?: overview.aggregateStatementPeriodLabel,
            salaryPeriodLabel = overview.salaryPeriodLabel,
            currency = overview.currency,
        )
    }

    private fun placeholderRow(
        entry: CardRegistryEntry,
        overview: CreditCardsOverview,
    ): CreditCardDashboardRow =
        CreditCardDashboardRow(
            bank = entry.bank,
            last4 = entry.last4,
            statementSpendingNet = SignedMoneyAmount.zero(overview.currency),
            salaryPeriodSpendingNet = SignedMoneyAmount.zero(overview.currency),
            statementPeriodLabel = null,
            snapshot = null,
        )

    private fun com.baraa.masroof.domain.model.OwnershipStatus.isOwned(): Boolean =
        this == com.baraa.masroof.domain.model.OwnershipStatus.OWNED

    private fun resolveLinkedAccountLabel(
        entry: CardRegistryEntry,
        registryAccounts: List<com.baraa.masroof.domain.model.AccountRegistryEntry>,
        parsedRecords: List<ParsedEventRecord>,
    ): String? {
        val masked = entry.linkedAccountMaskedNumber
            ?: DebitLinkedAccountInferrer.inferAccountLast4(
                bank = entry.bank,
                cardLast4 = entry.last4,
                parsedRecords = parsedRecords,
            )
            ?: return null
        val accountEntry = registryAccounts.find {
            it.bank == entry.bank &&
                (it.maskedNumber == masked || it.maskedNumber.endsWith(masked))
        } ?: com.baraa.masroof.domain.model.AccountRegistryEntry.forTest(
            bank = entry.bank,
            maskedNumber = masked,
            ownership = entry.ownership,
            firstSeenRawSmsId = null,
            lastSeenRawSmsId = null,
        )
        return RegistryDisplayLabels.accountLabel(accountEntry)
    }
}
