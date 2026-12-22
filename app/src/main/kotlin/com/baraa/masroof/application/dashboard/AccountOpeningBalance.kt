package com.baraa.masroof.application.dashboard

import com.baraa.masroof.core.money.Currency
import com.baraa.masroof.core.money.Money
import com.baraa.masroof.domain.model.Bank
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * A balance the user confirmed for one owned account. It is the movement base, not a fact to post.
 *
 * With [setAt] (an ISO instant) the balance already includes everything up to that instant, so
 * movement counts strictly after it (transactions are stored to the millisecond). Without it, movement counts from the start of [asOfDate]
 * in the dashboard zone.
 */
@Serializable
data class AccountOpeningBalance(
    val bankId: String,
    val maskedNumber: String,
    val amount: String,
    val currency: String,
    val asOfDate: String,
    val setAt: String? = null,
) {
    init {
        require(bankId.isNotBlank() && bankId != Bank.UNKNOWN.id && maskedNumber.isNotBlank())
        require(BigDecimal(amount).scale() <= Money.SCALE)
        Currency.valueOf(currency)
        LocalDate.parse(asOfDate)
        setAt?.let(Instant::parse)
    }

    val date: LocalDate get() = LocalDate.parse(asOfDate)

    /** First instant whose transactions move this balance. */
    fun movementStart(zoneId: ZoneId): Instant =
        setAt?.let { Instant.parse(it).truncatedTo(java.time.temporal.ChronoUnit.MILLIS).plusMillis(1) } ?: date.atStartOfDay(zoneId).toInstant()

    val opening: SignedMoneyAmount
        get() = SignedMoneyAmount(BigDecimal(amount).setScale(Money.SCALE, RoundingMode.HALF_EVEN), Currency.valueOf(currency))

    val key: String get() = "$bankId:$maskedNumber"
}

/** Read-only source; dashboard loads never write it. */
fun interface AccountOpeningBalanceSource {
    fun load(): List<AccountOpeningBalance>
}

/** Settings writes one opening per account; a new one replaces the old. */
interface AccountOpeningBalanceStore : AccountOpeningBalanceSource {
    fun save(balance: AccountOpeningBalance)

    fun remove(bankId: String, maskedNumber: String)

    companion object {
        fun of(
            bankId: String,
            maskedNumber: String,
            amount: SignedMoneyAmount,
            setAt: Instant,
            zoneId: ZoneId,
        ): AccountOpeningBalance = AccountOpeningBalance(
            bankId = bankId,
            maskedNumber = maskedNumber,
            amount = amount.amount.setScale(Money.SCALE, RoundingMode.HALF_EVEN).toPlainString(),
            currency = amount.currency.name,
            asOfDate = setAt.atZone(zoneId).toLocalDate().toString(),
            setAt = setAt.toString(),
        )
    }
}

object AccountOpeningBalanceCodec {
    private val serializer = ListSerializer(AccountOpeningBalance.serializer())

    fun encode(balances: List<AccountOpeningBalance>): String {
        require(balances.map { it.key }.distinct().size == balances.size) { "One opening balance per account" }
        return Json.encodeToString(serializer, balances)
    }

    /** A corrupt value shows no balance rather than a wrong one. */
    fun decodeOrEmpty(raw: String?): List<AccountOpeningBalance> =
        raw?.let { runCatching { Json.decodeFromString(serializer, it) }.getOrNull() }
            ?.takeIf { list -> list.map { it.key }.distinct().size == list.size }
            .orEmpty()
}

/** Current balance: the confirmed opening plus the account's cash position since that day. */
data class AccountBalance(
    val bank: Bank,
    val maskedNumber: String,
    val opening: SignedMoneyAmount,
    val asOfDate: LocalDate,
    val movementSinceOpening: SignedMoneyAmount,
    /** Part of the movement is money whose message could not be read completely ([DoubtfulMovement]). */
    val includesDoubtful: Boolean = false,
    /** The day of the newest movement counted since the opening; null when there is none. */
    val lastMovement: LocalDate? = null,
) {
    init { require(opening.currency == movementSinceOpening.currency) }

    val balance: SignedMoneyAmount
        get() = SignedMoneyAmount(opening.amount.add(movementSinceOpening.amount).setScale(Money.SCALE, RoundingMode.HALF_EVEN), opening.currency)
}

object AccountBalanceCalculator {
    /** The day of the newest movement that touched [account], leaving out what is dated after [today]. */
    fun lastMovement(account: String, transactions: List<com.baraa.masroof.domain.model.FinancialTransaction>, touched: Map<String, Set<String>>,
        today: LocalDate, zoneId: ZoneId): LocalDate? = transactions.filter { account in touched[it.id].orEmpty() }
        .map { it.occurredAt.atZone(zoneId).toLocalDate() }.filterNot { it.isAfter(today) }.maxOrNull()

    /** [summaries] cover the transactions since [opening]'s day for the same account. */
    fun balances(openings: List<AccountOpeningBalance>, summaries: List<OwnedAccountPeriodSummary>): List<AccountBalance> {
        val byKey = summaries.associateBy { "${it.bank.id}:${it.maskedNumber}" }
        return openings.mapNotNull { opening ->
            val movement = byKey[opening.key]?.summary?.cashPosition()?.remaining ?: return@mapNotNull null
            if (movement.currency != opening.opening.currency) return@mapNotNull null
            AccountBalance(Bank(opening.bankId), opening.maskedNumber, opening.opening, opening.date, movement)
        }
    }
}
