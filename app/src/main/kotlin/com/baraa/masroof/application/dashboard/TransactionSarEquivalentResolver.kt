package com.baraa.masroof.application.dashboard

import com.baraa.masroof.core.money.Currency
import com.baraa.masroof.core.money.Money
import com.baraa.masroof.domain.assembly.BankTransactionTimePolicy
import com.baraa.masroof.domain.model.ExchangeRateSource
import com.baraa.masroof.domain.model.FinancialTransaction
import com.baraa.masroof.domain.model.FinancialTransactionType
import com.baraa.masroof.domain.model.RawSms
import com.baraa.masroof.parsing.repository.ParsedEventRecord
import java.time.LocalDate
import java.time.ZoneId

/**
 * Resolves a foreign amount to SAR.
 *
 * Precedence for each transaction:
 * 1. A complete persisted `(appliedExchangeRate, exchangeRateSource)` pair, used as stored.
 * 2. The exchange rate on the transaction's own linked parsed event.
 * 3. A dated merchant rate from [HistoricalExchangeRateIndex] at [FinancialTransaction.occurredAt].
 * 4. A market rate for the purchase civil date in the bank zone.
 * 5. No resolution. The row stays unconverted.
 *
 * The market civil date uses [FinancialTransaction.occurredAtZone] when it is a real zone id.
 * Otherwise it uses [BankTransactionTimePolicy] for the linked event's bank. It is not the
 * handset zone. When neither zone is known, the market rate is unavailable.
 */
class TransactionSarEquivalentResolver(
    private val marketRateProvider: ForeignSarMarketRateProvider,
) {
    suspend fun resolve(
        transactions: List<FinancialTransaction>,
        parsedRecords: List<ParsedEventRecord>,
        rawSmsById: Map<String, RawSms>,
        primaryCurrency: Currency = Currency.SAR,
    ): Map<String, SarEquivalentResolution> {
        val parsedByEventId = parsedRecords.associateBy { it.event.id }
        val rateIndex = HistoricalExchangeRateIndex.build(
            parsedRecords = parsedRecords,
            rawSmsById = rawSmsById,
            persistedZoneIdByEventId = persistedZoneIdByEventId(transactions),
        )
        val result = mutableMapOf<String, SarEquivalentResolution>()
        for (tx in transactions) {
            if (tx.amount.currency == primaryCurrency) continue
            if (!tx.amount.currency.convertsToSar()) continue

            val linkedRecord = linkedParsedRecord(tx, parsedByEventId)
            val prepaidTopUp = tx.type == FinancialTransactionType.SELF_TRANSFER &&
                com.baraa.masroof.domain.ids.FinancialContainerIdParser.cardLast4(tx.destinationContainerId) != null
            val includeFee = tx.type != FinancialTransactionType.REFUND

            val appliedRate = tx.appliedExchangeRate
            val appliedSource = tx.exchangeRateSource
            // A market estimate cannot establish the actual account debit for a prepaid top-up.
            if (prepaidTopUp && appliedSource != null && appliedSource != ExchangeRateSource.SMS) {
                peggedTopUp(tx, primaryCurrency)?.let { result[tx.id] = it }
                continue
            }
            if (appliedRate != null && appliedSource != null) {
                resolutionFromRate(
                    tx = tx,
                    exchangeRate = appliedRate,
                    source = appliedSource,
                    primaryCurrency = primaryCurrency,
                    internationalFee = if (includeFee && appliedSource == ExchangeRateSource.SMS) {
                        linkedRecord?.details?.internationalFee
                    } else {
                        null
                    },
                    includeFee = includeFee,
                )?.let { result[tx.id] = it }
                continue
            }

            val smsFacts = linkedRecord?.details
            if (smsFacts?.exchangeRate != null) {
                ForeignPurchaseSarConverter.foreignToSar(
                    foreignAmount = tx.amount,
                    exchangeRate = smsFacts.exchangeRate,
                    internationalFee = if (includeFee) smsFacts.internationalFee else null,
                    targetCurrency = primaryCurrency,
                )?.let { sar ->
                    result[tx.id] = SarEquivalentResolution(
                        sarAmount = sar,
                        exchangeRate = smsFacts.exchangeRate,
                        source = ExchangeRateSource.SMS,
                    )
                }
                continue
            }

            if (prepaidTopUp) {
                peggedTopUp(tx, primaryCurrency)?.let { result[tx.id] = it }
                continue
            }
            val merchant = tx.merchant
                ?: tx.linkedParsedEventIds.firstNotNullOfOrNull { parsedByEventId[it]?.event?.merchant }
            val historicalRate = rateIndex.rateForMerchant(merchant, tx.amount.currency, tx.occurredAt)
            if (historicalRate != null) {
                ForeignPurchaseSarConverter.foreignToSar(
                    foreignAmount = tx.amount,
                    exchangeRate = historicalRate,
                    internationalFee = null,
                    targetCurrency = primaryCurrency,
                )?.let { sar ->
                    result[tx.id] = SarEquivalentResolution(
                        sarAmount = sar,
                        exchangeRate = historicalRate,
                        source = ExchangeRateSource.HISTORICAL_MERCHANT,
                    )
                }
                continue
            }

            val onDate = marketCivilDate(tx, linkedRecord) ?: continue
            val marketRate = marketRateProvider.rateFor(tx.amount.currency, onDate) ?: continue
            ForeignPurchaseSarConverter.foreignToSar(
                foreignAmount = tx.amount,
                exchangeRate = marketRate,
                internationalFee = null,
                targetCurrency = primaryCurrency,
            )?.let { sar ->
                result[tx.id] = SarEquivalentResolution(
                    sarAmount = sar,
                    exchangeRate = marketRate,
                    source = ExchangeRateSource.MARKET,
                )
            }
        }
        return result
    }

    /**
     * The dollar is pegged to the riyal, so a traveler card's dollar top-up has one account debit, and the bank's
     * statement takes exactly this. Any other currency still needs the message's own rate.
     */
    private fun peggedTopUp(tx: FinancialTransaction, primaryCurrency: Currency): SarEquivalentResolution? {
        val sar = atThePeg(tx.amount, primaryCurrency) ?: return null
        return SarEquivalentResolution(sarAmount = sar, exchangeRate = USD_PEG, source = ExchangeRateSource.MARKET)
    }

    internal companion object {
        /** Saudi riyals per US dollar: the official peg. */
        private val USD_PEG: java.math.BigDecimal = java.math.BigDecimal("3.75")

        /** Dollars in riyals at the official peg. Null for any other currency: its rate is not a fixed one. */
        fun atThePeg(amount: Money, target: Currency): Money? =
            if (amount.currency != Currency.USD) null else ForeignPurchaseSarConverter.foreignToSar(amount, USD_PEG, null, target)

        /** Riyals in dollars at the same peg, never rounded up: one halala short is not all of it. Null for any other pair. */
        fun riyalsAtThePeg(amount: Money, target: Currency): Money? =
            if (amount.currency != Currency.SAR || target != Currency.USD) null
            else Money(amount.amount.divide(USD_PEG, Money.SCALE, java.math.RoundingMode.DOWN), target)
    }

    private fun persistedZoneIdByEventId(transactions: List<FinancialTransaction>): Map<String, String> {
        val zones = linkedMapOf<String, String>()
        for (tx in transactions) {
            val zone = tx.occurredAtZone?.takeIf { it.isNotBlank() } ?: continue
            for (eventId in tx.linkedParsedEventIds) {
                zones.putIfAbsent(eventId, zone)
            }
        }
        return zones
    }

    private fun marketCivilDate(tx: FinancialTransaction, linked: ParsedEventRecord?): LocalDate? {
        val zone = marketZone(tx, linked) ?: return null
        return tx.occurredAt.atZone(zone).toLocalDate()
    }

    /**
     * Stored transaction zone first. Otherwise the linked event's bank policy.
     * No handset-zone fallback.
     */
    private fun marketZone(tx: FinancialTransaction, linked: ParsedEventRecord?): ZoneId? {
        tx.occurredAtZone?.takeIf { it.isNotBlank() }?.let { id ->
            runCatching { ZoneId.of(id) }.getOrNull()?.let { return it }
        }
        val bank = linked?.event?.bank ?: return null
        return BankTransactionTimePolicy.fixedZone(bank)
    }

    private fun linkedParsedRecord(
        tx: FinancialTransaction,
        parsedByEventId: Map<String, ParsedEventRecord>,
    ): ParsedEventRecord? =
        tx.linkedParsedEventIds.firstNotNullOfOrNull { eventId -> parsedByEventId[eventId] }

    private fun resolutionFromRate(
        tx: FinancialTransaction,
        exchangeRate: java.math.BigDecimal,
        source: ExchangeRateSource,
        primaryCurrency: Currency,
        internationalFee: Money?,
        includeFee: Boolean,
    ): SarEquivalentResolution? {
        val sar = ForeignPurchaseSarConverter.foreignToSar(
            foreignAmount = tx.amount,
            exchangeRate = exchangeRate,
            internationalFee = if (includeFee) internationalFee else null,
            targetCurrency = primaryCurrency,
        ) ?: return null
        return SarEquivalentResolution(
            sarAmount = sar,
            exchangeRate = exchangeRate,
            source = source,
        )
    }
}

fun Map<String, SarEquivalentResolution>.sarAmounts(): Map<String, Money> =
    mapValues { (_, resolution) -> resolution.sarAmount }
