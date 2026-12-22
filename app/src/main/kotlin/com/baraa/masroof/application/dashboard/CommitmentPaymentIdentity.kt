package com.baraa.masroof.application.dashboard

import com.baraa.masroof.domain.model.FinancialTransaction
import com.baraa.masroof.domain.model.FinancialTransactionType
import com.baraa.masroof.parsing.repository.ParsedEventRecord

/** Stable persisted evidence, separate from the editable commitment display label. */
data class CommitmentPaymentIdentity(val names: Set<String>, val billerCodes: Set<String> = emptySet()) {
    fun matches(other: CommitmentPaymentIdentity): Boolean =
        if (billerCodes.isNotEmpty() && other.billerCodes.isNotEmpty()) {
            billerCodes.size == 1 && other.billerCodes.size == 1 && billerCodes == other.billerCodes
        } else names.intersect(other.names).isNotEmpty()

    companion object {
        /** The one list of payments a commitment can be made from and matched to; a regular transfer (rent) is one. */
        fun supports(type: FinancialTransactionType): Boolean = type == FinancialTransactionType.EXPENSE ||
            type == FinancialTransactionType.FEE || type == FinancialTransactionType.BILL_PAYMENT ||
            type == FinancialTransactionType.EXTERNAL_TRANSFER_OUT
        /**
         * [supports] for one payment: a payment to a finance company ([com.baraa.masroof.domain.rules.FinanceCompanyPolicy])
         * also pays a commitment the user wrote for it. A bank loan's own installment (it names its loan) never does:
         * the loan row carries it.
         */
        fun supports(transaction: FinancialTransaction): Boolean = supports(transaction.type) ||
            transaction.type == FinancialTransactionType.LOAN_REPAYMENT && transaction.destinationContainerId == null
        /** The dashboard's merchant key, so a commitment matches the merchant the dashboard groups. */
        fun normalize(value: String): String = MerchantNameNormalizer.key(value)
        fun from(transaction: FinancialTransaction, records: Map<String, ParsedEventRecord> = emptyMap()): CommitmentPaymentIdentity {
            val facts = transaction.linkedParsedEventIds.mapNotNull { records[it]?.details }
            return CommitmentPaymentIdentity(
                (listOfNotNull(transaction.merchant, transaction.counterparty) + facts.mapNotNull { it.biller })
                    .map(::normalize).filter { it.isNotEmpty() }.toSet(),
                facts.mapNotNull { it.billerCode?.trim()?.takeIf(String::isNotEmpty) }.toSet(),
            )
        }
    }
}

enum class CommitmentMatchIssue { AMBIGUOUS_PAYMENT, MISSING_SOURCE }
