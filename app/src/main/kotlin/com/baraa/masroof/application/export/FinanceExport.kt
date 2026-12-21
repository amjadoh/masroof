package com.baraa.masroof.application.export

import com.baraa.masroof.data.room.entity.CommitmentEntity
import com.baraa.masroof.data.room.entity.FinancialTransactionEntity
import com.baraa.masroof.data.room.entity.ParsedEventEntity
import com.baraa.masroof.domain.ids.FinancialContainerIdParser
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.math.BigDecimal
import java.math.RoundingMode
import java.security.MessageDigest
import java.time.Instant
import java.time.temporal.ChronoUnit

/**
 * Optional export of structured records to a receiver app the user picked and confirmed (see [FinanceSync]).
 * Format v1. Only: amount in minor units (halalas), date, merchant, kind, the last 4 digits of a card or account,
 * SMS-reported balances, and commitments. Never: SMS text, full card or account numbers, IBANs, codes, counterparties.
 * Ids are one-way hashes of the internal ids.
 */
object FinanceExport {
    const val BATCH = 400
    private val digitRun = Regex("(?:\\d[\\s./-]?){6,}\\d")
    private val codeWords = Regex("رمز التحقق|رمز الدخول|كلمة المرور|OTP|verification|passcode", RegexOption.IGNORE_CASE)
    private val keyChars = Regex("[^A-Za-z0-9_.-]")

    fun uid(id: String): String = MessageDigest.getInstance("SHA-256").digest("masroof|$id".toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }.take(32)

    /** A display name: digit runs of 7+ masked (card, account, IBAN, phone), code messages dropped. */
    fun clean(text: String?, limit: Int): String? {
        val t = text?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (codeWords.containsMatchIn(t)) return null
        return digitRun.replace(t, "•••").replace(Regex("\\s+"), " ").take(limit).trim().ifEmpty { null }
    }

    fun last4(masked: String?): String? = masked?.filter { it.isDigit() }?.takeLast(4)?.takeIf { it.length == 4 }

    fun kind(type: String): String = when (type) {
        "EXPENSE" -> "purchase"; "INCOME" -> "income"; "SELF_TRANSFER" -> "self_transfer"
        "EXTERNAL_TRANSFER_IN" -> "transfer_in"; "EXTERNAL_TRANSFER_OUT" -> "transfer_out"
        "CREDIT_CARD_PAYMENT" -> "card_payment"; "REFUND" -> "refund"; "CASH_WITHDRAWAL" -> "cash"
        "BILL_PAYMENT" -> "bill"; "LOAN_REPAYMENT" -> "loan_repayment"; "FEE" -> "fee"; "ADJUSTMENT" -> "adjustment"
        else -> "other"
    }

    /** Minor units, or null when the text is not a plain amount in range. */
    fun halalas(decimal: String?): Long? = runCatching {
        BigDecimal(decimal!!.trim()).movePointRight(2).setScale(0, RoundingMode.HALF_UP).longValueExact()
    }.getOrNull()?.takeIf { it in -1_000_000_000_000L..1_000_000_000_000L }

    private fun stamp(millis: Long) = Instant.ofEpochMilli(millis).truncatedTo(ChronoUnit.SECONDS).toString()
    private fun s(v: String?): JsonElement = v?.let(::JsonPrimitive) ?: JsonNull
    private fun n(v: Long?): JsonElement = v?.let(::JsonPrimitive) ?: JsonNull

    private fun container(id: String?): Pair<String?, String?> {
        val card = FinancialContainerIdParser.cardLast4(id)?.let(::last4)
        if (card != null) return card to null
        val masked = FinancialContainerIdParser.accountMaskedNumber(id) ?: return null to null
        val bank = FinancialContainerIdParser.accountBankId(id)
        val l4 = last4(masked) ?: return null to null
        return null to clean(listOfNotNull(bank, "••$l4").joinToString(" "), 60)
    }

    fun transaction(t: FinancialTransactionEntity): JsonObject? {
        val amount = halalas(t.amountDecimal)?.let { kotlin.math.abs(it) } ?: return null
        val currency = t.amountCurrency.uppercase().takeIf { Regex("[A-Z]{3}").matches(it) } ?: return null
        val (card, account) = container(t.sourceContainerId).takeIf { it.first != null || it.second != null } ?: container(t.destinationContainerId)
        return JsonObject(linkedMapOf(
            "uid" to JsonPrimitive(uid(t.id)), "kind" to JsonPrimitive(kind(t.type)), "amount" to JsonPrimitive(amount),
            "currency" to JsonPrimitive(currency), "at" to JsonPrimitive(stamp(t.occurredAtEpochMillis)),
            "merchant" to s(clean(t.merchant, 160)), "category" to JsonNull, "last4" to s(card), "account" to s(account),
            "voided" to JsonPrimitive(false)))
    }

    /** The latest SMS-reported balance per card or account (SAR only). */
    fun balances(facts: List<ParsedEventEntity>, labels: Map<String, String> = emptyMap()): List<JsonObject> {
        val latest = linkedMapOf<String, Pair<ParsedEventEntity, String?>>()
        facts.filter { it.occurredAtEpochMillis != null && (sarAvailable(it) != null || sarOutstanding(it) != null) }
            .sortedBy { it.occurredAtEpochMillis }.forEach { f ->
            val card = last4(f.cardLast4)
            val acct = last4(f.sourceAccountMaskedNumber) ?: last4(f.debitSourceAccountLast4)
            val bank = (f.cardBankId ?: f.sourceAccountBankId ?: f.bankId).replace(keyChars, "").take(20)
            val key = when {
                card != null -> "card:$bank:$card"
                acct != null -> "account:$bank:$acct"
                else -> return@forEach
            }
            latest[key] = f to (card ?: acct)
        }
        return latest.map { (key, pair) ->
            val (f, l4) = pair
            val available = sarAvailable(f)
            val outstanding = sarOutstanding(f)
            val bank = key.split(':')[1]
            JsonObject(linkedMapOf("key" to JsonPrimitive(key), "label" to s(clean(labels[key] ?: "$bank ••$l4", 60)), "last4" to s(l4),
                "available" to n(available), "limit" to JsonNull, "outstanding" to n(outstanding), "at" to JsonPrimitive(stamp(f.occurredAtEpochMillis!!))))
        }
    }

    private fun sarAvailable(f: ParsedEventEntity) = f.availableBalanceDecimal?.takeIf { (f.availableBalanceCurrency ?: "SAR") == "SAR" }?.let(::halalas)
    private fun sarOutstanding(f: ParsedEventEntity) = f.outstandingBalanceDecimal?.takeIf { (f.outstandingBalanceCurrency ?: "SAR") == "SAR" }?.let(::halalas)

    fun commitment(c: CommitmentEntity): JsonObject? {
        val amount = halalas(c.amountDecimal)?.let { kotlin.math.abs(it) } ?: return null
        val due = c.dueDateIso?.take(10)?.takeIf { Regex("\\d{4}-\\d{2}-\\d{2}").matches(it) }
        return JsonObject(linkedMapOf("uid" to JsonPrimitive(uid("commitment:" + c.id)), "name" to s(clean(c.name, 80)),
            "amount" to JsonPrimitive(amount), "recurrence" to s(clean(c.recurrence, 20)), "next_due" to s(due),
            "active" to JsonPrimitive(c.active)))
    }

    /** Batches of at most [BATCH] transactions; the first also carries the complete balance and commitment lists. */
    fun batches(transactions: List<FinancialTransactionEntity>, balanceFacts: List<ParsedEventEntity>, commitments: List<CommitmentEntity>,
                now: Instant, labels: Map<String, String> = emptyMap()): List<String> {
        val rows = transactions.mapNotNull(::transaction)
        val chunks = if (rows.isEmpty()) listOf(emptyList()) else rows.chunked(BATCH)
        return chunks.mapIndexed { i, chunk ->
            val body = linkedMapOf<String, JsonElement>("v" to JsonPrimitive(1), "sent_at" to JsonPrimitive(now.truncatedTo(ChronoUnit.SECONDS).toString()),
                "transactions" to JsonArray(chunk))
            if (i == 0) {
                body["snapshot"] = JsonPrimitive(true)
                body["balances"] = JsonArray(balances(balanceFacts, labels))
                body["commitments"] = JsonArray(commitments.mapNotNull(::commitment))
            }
            JsonObject(body).toString()
        }
    }
}
