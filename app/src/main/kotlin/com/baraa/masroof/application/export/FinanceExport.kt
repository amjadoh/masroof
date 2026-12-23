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
 * SMS-reported balances, each card's limit and what is due on it and when, loans (apart from any account balance),
 * dated installments, and commitments. Never: SMS text, full card or account numbers, IBANs, codes, counterparties.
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

    /** What the dashboard knows and a balance message alone cannot say. Amounts in halalas. */
    data class Extras(val cards: List<Card> = emptyList(), val loans: List<Loan> = emptyList(),
        val installments: List<Installment> = emptyList())

    data class Card(val bankId: String, val last4: String, val limit: Long?, val due: Long?, val dueDate: java.time.LocalDate?)

    /** A loan is a debt of its own: what is left of it is never an account's balance. */
    data class Loan(val bankId: String, val type: String, val label: String?, val remaining: Long?, val installment: Long?, val asOf: Instant?)

    /** One dated payment: a loan installment, or one payment of a schedule with its number and what is left after it. */
    data class Installment(val id: String, val source: String, val name: String?, val amount: Long, val dueDate: java.time.LocalDate?,
        val number: Int?, val count: Int?, val remaining: Long?, val paid: Boolean)

    private fun bankKey(bankId: String) = bankId.replace(keyChars, "").take(20)

    fun loan(l: Loan): JsonObject = JsonObject(linkedMapOf(
        "key" to JsonPrimitive("loan:${bankKey(l.bankId)}:${l.type.replace(keyChars, "").take(20)}"), "label" to s(clean(l.label, 60)),
        "outstanding" to n(l.remaining), "installment" to n(l.installment), "at" to s(l.asOf?.truncatedTo(ChronoUnit.SECONDS)?.toString())))

    fun installment(i: Installment): JsonObject = JsonObject(linkedMapOf(
        "uid" to JsonPrimitive(uid("installment:" + i.id)), "source" to JsonPrimitive(i.source), "name" to s(clean(i.name, 80)),
        "amount" to JsonPrimitive(i.amount), "due" to s(i.dueDate?.toString()), "number" to n(i.number?.toLong()),
        "count" to n(i.count?.toLong()), "remaining" to n(i.remaining), "paid" to JsonPrimitive(i.paid)))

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

    /**
     * The latest SMS-reported balance per card or account (SAR only). A card also carries its limit and what is due on
     * it and when ([cards]); a card known only from there is listed with those alone, stamped [now]. With null [cards] those
     * could not be worked out: their fields are left out, so the receiver keeps what it has.
     */
    fun balances(facts: List<ParsedEventEntity>, labels: Map<String, String> = emptyMap(), cards: List<Card>? = emptyList(),
        now: Instant? = null): List<JsonObject> {
        val extras = cards.orEmpty().associateBy { "card:${bankKey(it.bankId)}:${it.last4}" }
        val latest = linkedMapOf<String, Pair<ParsedEventEntity, String?>>()
        facts.filter { it.occurredAtEpochMillis != null && (sarAvailable(it) != null || sarOutstanding(it) != null) }
            .sortedBy { it.occurredAtEpochMillis }.forEach { f ->
            val card = last4(f.cardLast4)
            val acct = last4(f.sourceAccountMaskedNumber) ?: last4(f.debitSourceAccountLast4)
            val bank = bankKey(f.cardBankId ?: f.sourceAccountBankId ?: f.bankId)
            val key = when {
                card != null -> "card:$bank:$card"
                acct != null -> "account:$bank:$acct"
                else -> return@forEach
            }
            latest[key] = f to (card ?: acct)
        }
        val known = latest.map { (key, pair) ->
            val (f, l4) = pair
            val available = sarAvailable(f)
            val outstanding = sarOutstanding(f)
            val bank = key.split(':')[1]
            val card = extras[key]
            JsonObject(linkedMapOf("key" to JsonPrimitive(key), "label" to s(clean(labels[key] ?: "$bank ••$l4", 60)), "last4" to s(l4),
                "available" to n(available), "limit" to n(card?.limit), "outstanding" to n(outstanding),
                "due" to n(card?.due), "due_date" to s(card?.dueDate?.toString()), "at" to JsonPrimitive(stamp(f.occurredAtEpochMillis!!)))
                .filterKeys { cards != null || it !in CARD_EXTRAS })
        }
        val unseen = if (now == null) emptyList() else extras.filter { (key, card) ->
            key !in latest && last4(card.last4) != null && (card.limit != null || card.due != null)
        }.map { (key, card) ->
            JsonObject(linkedMapOf("key" to JsonPrimitive(key), "label" to s(clean(labels[key] ?: "${bankKey(card.bankId)} ••${card.last4}", 60)),
                "last4" to s(card.last4), "available" to JsonNull, "limit" to n(card.limit), "outstanding" to JsonNull,
                "due" to n(card.due), "due_date" to s(card.dueDate?.toString()),
                "at" to JsonPrimitive(now.truncatedTo(ChronoUnit.SECONDS).toString())))
        }
        return known + unseen
    }

    private fun sarAvailable(f: ParsedEventEntity) = f.availableBalanceDecimal?.takeIf { (f.availableBalanceCurrency ?: "SAR") == "SAR" }?.let(::halalas)

    /** What is left of a loan is reported by its installment message; it is the loan's, listed under `loans`, never the account's. */
    private fun sarOutstanding(f: ParsedEventEntity) = f.outstandingBalanceDecimal
        ?.takeIf { (f.outstandingBalanceCurrency ?: "SAR") == "SAR" && f.loanType == null && f.messageFamily != "FINANCING_INSTALLMENT" }
        ?.let(::halalas)

    fun commitment(c: CommitmentEntity): JsonObject? {
        val amount = halalas(c.amountDecimal)?.let { kotlin.math.abs(it) } ?: return null
        val due = c.dueDateIso?.take(10)?.takeIf { Regex("\\d{4}-\\d{2}-\\d{2}").matches(it) }
        return JsonObject(linkedMapOf("uid" to JsonPrimitive(uid("commitment:" + c.id)), "name" to s(clean(c.name, 80)),
            "amount" to JsonPrimitive(amount), "recurrence" to s(clean(c.recurrence, 20)), "next_due" to s(due),
            "active" to JsonPrimitive(c.active)))
    }

    private val CARD_EXTRAS = setOf("limit", "due", "due_date")

    /**
     * Batches of at most [BATCH] transactions; the first also carries the complete balance and commitment lists. Null
     * [extras] means the dashboard could not be worked out: an empty list would say there are no loans, so none is sent.
     */
    fun batches(transactions: List<FinancialTransactionEntity>, balanceFacts: List<ParsedEventEntity>, commitments: List<CommitmentEntity>,
                now: Instant, labels: Map<String, String> = emptyMap(), extras: Extras? = Extras(),
                /** Movements the receiver still has and this ledger no longer does ([SentRows.voided]). */
                gone: List<JsonObject> = emptyList()): List<String> {
        val rows = gone + transactions.mapNotNull(::transaction)
        val chunks = if (rows.isEmpty()) listOf(emptyList()) else rows.chunked(BATCH)
        return chunks.mapIndexed { i, chunk ->
            val body = linkedMapOf<String, JsonElement>("v" to JsonPrimitive(1), "sent_at" to JsonPrimitive(now.truncatedTo(ChronoUnit.SECONDS).toString()),
                "transactions" to JsonArray(chunk))
            if (i == 0) {
                body["snapshot"] = JsonPrimitive(true)
                body["balances"] = JsonArray(balances(balanceFacts, labels, extras?.cards, now))
                extras?.let {
                    body["loans"] = JsonArray(it.loans.map(::loan))
                    body["installments"] = JsonArray(it.installments.map(::installment))
                }
                body["commitments"] = JsonArray(commitments.mapNotNull(::commitment))
            }
            JsonObject(body).toString()
        }
    }
}
