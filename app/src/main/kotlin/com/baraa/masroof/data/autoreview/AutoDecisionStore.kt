package com.baraa.masroof.data.autoreview

import android.content.Context
import com.baraa.masroof.core.money.Currency
import com.baraa.masroof.core.money.Money
import com.baraa.masroof.domain.model.FinancialTransaction
import com.baraa.masroof.domain.model.FinancialTransactionType
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** One automatic decision. Ids, amounts and reasons only: no message text is ever stored here. */
@Serializable
data class AutoDecisionRecord(
    val id: String,
    /** One of the `KIND_` names below. */
    val kind: String,
    val atEpochMillis: Long,
    val bankId: String?,
    /** A `QuietReason` name, or [REASON_KNOWN_FORMAT] for an approval. */
    val reason: String,
    val reviewId: String? = null,
    val rawSmsId: String? = null,
    val patternId: String? = null,
    val patternLabel: String? = null,
    val patternRevision: Int? = null,
    val accountLast4: String? = null,
    val messageCount: Int = 0,
    val postedCount: Int = 0,
    val amount: String? = null,
    val currency: String? = null,
    val undoneAtEpochMillis: Long? = null,
    /** Set when a set-aside message stopped needing the decision: it left the queue, or the rules now ask about it. */
    val settledAtEpochMillis: Long? = null,
    /**
     * Set when the set-aside message counts as a doubtful movement of [amount]: true for money in, false for money
     * out. Null counts nowhere.
     */
    val incoming: Boolean? = null,
    /** When the message arrived (not when it was decided): the day a counted movement belongs to. */
    val messageAtEpochMillis: Long? = null,
    /** A counted move between the owner's own account and card: it moves the balance only. */
    val ownMove: Boolean = false,
    /** A counted purchase on a credit or a prepaid card: it moves no account's balance. */
    val offAccount: Boolean = false,
    /** Counted money that was given back: it lowers spending and is no income. */
    val returned: Boolean = false,
    /** For [KIND_STATEMENT_LINE_COVERED]: the line as the owner added it, to put it back. */
    val removedLine: RemovedStatementLine? = null,
    /** Written before what it decides is done, and cleared after: the next start finishes one that was stopped. */
    val unfinished: Boolean = false,
) {
    /** A set-aside that still hides a waiting message. */
    val activeQuiet: Boolean get() = kind == KIND_MESSAGE_QUIETED && undoneAtEpochMillis == null && settledAtEpochMillis == null

    companion object {
        const val KIND_PATTERN_APPROVED = "PATTERN_APPROVED"
        const val KIND_MESSAGE_QUIETED = "MESSAGE_QUIETED"
        /** An account added as the owner's own because its sender carries the owner's name. Shown as «added automatically». */
        const val KIND_ACCOUNT_ADDED = "ACCOUNT_ADDED"
        /** A card repayment posted from its one-time code because the card's remaining limit rose by exactly that amount. */
        const val KIND_CARD_PAYMENT_PROVEN = "CARD_PAYMENT_PROVEN"
        /** A biller learned as the way the owner pays a financing in another bank. [patternId] holds the biller code. */
        const val KIND_LOAN_BILLER_LEARNED = "LOAN_BILLER_LEARNED"
        /** Two messages of one operation joined as one movement. [rawSmsId] is the message that lost its own row. */
        const val KIND_MESSAGES_JOINED = "MESSAGES_JOINED"
        /** A loan the messages showed to be over. [patternId] holds the loan type, [messageAtEpochMillis] the moment of the proof. */
        const val KIND_LOAN_CLOSED = "LOAN_CLOSED"
        /** Card spending no message told of, shown by the balance the bank wrote around it. [patternId] holds the movement's id. */
        const val KIND_UNSEEN_MOVEMENT = "UNSEEN_MOVEMENT"
        /** A line the owner added from a statement whose message was read since: the message's movement counts. [patternId] holds the line's id. */
        /** A card taken as the owner's from the account it debits. [accountLast4] holds the card's last four. */
        const val KIND_CARD_ADDED = "CARD_ADDED"
        const val KIND_STATEMENT_LINE_COVERED = "STATEMENT_LINE_COVERED"
        /** A transfer with the owner's own name on its other side. [patternId] holds the other account's message, when it told of the same move. */
        const val KIND_OWN_TRANSFER = "OWN_TRANSFER"
        const val REASON_CARD_BALANCE = "CARD_BALANCE"
        const val REASON_SAME_OPERATION = "SAME_OPERATION"
        const val REASON_CARD_LIMIT = "CARD_LIMIT"
        const val REASON_DEBITS_MATCH = "DEBITS_MATCH"
        /** The bank's message names the owner's account by its last digits. */
        const val REASON_OWN_REFERENCE = "OWN_REFERENCE"
        /** The bank's one account was taken as the one its short messages are about. */
        const val REASON_ONLY_ACCOUNT = "ONLY_ACCOUNT"
        const val REASON_OWNER_NAME = "OWNER_NAME"
        const val REASON_KNOWN_FORMAT = "KNOWN_FORMAT"
    }
}

/** A line the owner added from a statement, kept whole on this device only. */
@Serializable
data class RemovedStatementLine(val type: String, val amount: String, val currency: String, val atEpochMillis: Long, val zone: String?,
    val source: String?, val destination: String?, val merchant: String?, val counterparty: String?, val category: String?) {
    fun toTransaction(id: String) = FinancialTransaction(id = id, type = FinancialTransactionType.valueOf(type), amount = Money.of(amount, Currency.valueOf(currency)),
        occurredAt = java.time.Instant.ofEpochMilli(atEpochMillis), sourceContainerId = source, destinationContainerId = destination, merchant = merchant,
        counterparty = counterparty, categoryId = category, linkedParsedEventIds = emptyList(), occurredAtZone = zone)

    companion object {
        fun of(line: FinancialTransaction) = RemovedStatementLine(line.type.name, line.amount.amount.toPlainString(), line.amount.currency.name,
            line.occurredAt.toEpochMilli(), line.occurredAtZone, line.sourceContainerId, line.destinationContainerId, line.merchant, line.counterparty, line.categoryId)
    }
}

@Serializable
data class AutoDecisionLog(
    val version: Int = 1,
    val records: List<AutoDecisionRecord> = emptyList(),
    /** Messages the user asked to see again after an automatic decision. */
    val askAgainRawSmsIds: Set<String> = emptySet(),
    /** `sender|structure` keys the user asked to see again; siblings are never set aside again. */
    val askAgainStructures: Set<String> = emptySet(),
    /** `bankId|patternId` the user un-approved; never approved automatically again. */
    val blockedPatterns: Set<String> = emptySet(),
)

/**
 * Local decision log beside the pattern file. It is not part of the backup and changes no database table:
 * a restore keeps every message and posting as it was, and only the "why" history starts again.
 */
class AutoDecisionStore(private val file: File) {
    constructor(context: Context) : this(File(context.filesDir, "auto-review/decisions.json"))

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }
    private var cached: AutoDecisionLog? = null

    fun load(): AutoDecisionLog = synchronized(lock) {
        cached ?: read().also { cached = it }
    }

    /** Applies [change] to the current log and writes it atomically; returns the stored log. */
    fun update(change: (AutoDecisionLog) -> AutoDecisionLog): AutoDecisionLog = synchronized(lock) {
        val next = change(load()).let { it.copy(records = bounded(it.records)) }
        write(next)
        cached = next
        next
    }

    /** Review ids currently set aside (not undone). */
    fun quietReviewIds(): Set<String> = load().records.asSequence()
        .filter { it.activeQuiet }
        .mapNotNull { it.reviewId }.toSet()

    fun clear(): Unit = synchronized(lock) {
        if (file.exists()) check(file.delete()) { "Cannot clear auto-review log" }
        cached = AutoDecisionLog()
    }

    private fun read(): AutoDecisionLog {
        if (!file.exists()) return AutoDecisionLog()
        if (!file.isFile || file.length() > MAX_BYTES) return AutoDecisionLog()
        // A damaged log only loses history; it never blocks the app or a money decision.
        return runCatching { json.decodeFromString(AutoDecisionLog.serializer(), file.readText(Charsets.UTF_8)) }
            .getOrDefault(AutoDecisionLog())
    }

    private fun write(log: AutoDecisionLog) {
        val target = file.absoluteFile
        val directory = requireNotNull(target.parentFile)
        check(directory.isDirectory || directory.mkdirs()) { "Cannot create auto-review directory" }
        val temporary = Files.createTempFile(directory.toPath(), ".decisions-", ".new")
        try {
            FileOutputStream(temporary.toFile()).use { output ->
                output.write(json.encodeToString(AutoDecisionLog.serializer(), log).toByteArray(Charsets.UTF_8))
                output.fd.sync()
            }
            Files.move(temporary, target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(temporary)
        }
    }

    companion object {
        const val MAX_RECORDS = 1_000
        private const val MAX_BYTES = 8L * 1024 * 1024

        /**
         * Keeps the newest history within [MAX_RECORDS], but never drops an active set-aside: dropping one would
         * show its message again, the next pass would hide it again, and the passes would never settle.
         */
        internal fun bounded(records: List<AutoDecisionRecord>): List<AutoDecisionRecord> {
            var excess = records.size - MAX_RECORDS
            if (excess <= 0) return records
            return records.filter { record ->
                if (excess > 0 && !record.activeQuiet) { excess--; false } else true
            }
        }
        private val lock = Any()
    }
}
