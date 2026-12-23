package com.baraa.masroof.data.statement

import android.content.Context
import com.baraa.masroof.application.dashboard.AccountOpeningBalance
import com.baraa.masroof.core.money.Currency
import com.baraa.masroof.core.money.Money
import com.baraa.masroof.domain.model.ExchangeRateSource
import com.baraa.masroof.domain.model.FinancialTransaction
import com.baraa.masroof.domain.model.FinancialTransactionType
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Instant

/** A movement exactly as it stood, so that taking an upload back leaves no trace of it. */
@Serializable
data class StoredMovement(val id: String, val type: String, val amount: String, val currency: String, val at: Long, val source: String? = null,
    val destination: String? = null, val merchant: String? = null, val counterparty: String? = null, val category: String? = null,
    val events: List<String> = emptyList(), val rate: String? = null, val rateSource: String? = null, val zone: String? = null) {
    fun toDomain() = FinancialTransaction(id, FinancialTransactionType.valueOf(type), Money.of(amount, Currency.valueOf(currency)), Instant.ofEpochMilli(at),
        source, destination, merchant, counterparty, category, events, rate?.toBigDecimalOrNull(), rateSource?.let(ExchangeRateSource::valueOf), zone)

    companion object {
        fun of(tx: FinancialTransaction) = StoredMovement(tx.id, tx.type.name, tx.amount.amount.toPlainString(), tx.amount.currency.name, tx.occurredAt.toEpochMilli(),
            tx.sourceContainerId, tx.destinationContainerId, tx.merchant, tx.counterparty, tx.categoryId, tx.linkedParsedEventIds,
            tx.appliedExchangeRate?.toPlainString(), tx.exchangeRateSource?.name, tx.occurredAtZone)
    }
}

@Serializable
data class StoredCorrection(val before: StoredMovement, val after: StoredMovement, val rawSmsIds: List<String>)

/** A balance the upload set, and the one it replaced (null: the account had none). */
@Serializable
data class StoredOpening(val before: AccountOpeningBalance? = null, val after: AccountOpeningBalance)

@Serializable
data class StoredCoverage(val containerId: String, val start: String, val end: String)

/** What a loan still had to pay when the owner read it in his bank; null: nothing, it is over. */
@Serializable
data class StoredLoanBalance(val bank: String, val type: String, val amount: String? = null)

/** Money on a prepaid card, `bankId:last4`. */
@Serializable
data class StoredPrepaid(val card: String, val currency: String, val amount: String)

/** `bankId:number` of each; [type] and [network] are the card's before the link. */
@Serializable
data class StoredCardLink(val card: String, val account: String, val type: String? = null, val network: String? = null)

/** [com.baraa.masroof.application.statement.MovementEnd] as stored: [account] is `bankId:number`, [card] says which kind. */
@Serializable
data class StoredEnd(val movement: String, val account: String, val card: Boolean = false, val signed: String, val date: String, val kind: String,
    val line: String? = null, val answered: Boolean = false)

/** A second message of one move, joined to the movement [into] that already told of it: its own row, to put back. */
@Serializable
data class StoredJoin(val row: StoredMovement, val rawSmsIds: List<String>, val into: String, val fee: StoredMovement? = null)

@Serializable
data class StoredUpload(
    val id: String,
    val atEpochMillis: Long,
    /** One of the `STATE_` names. */
    val state: String,
    val coverage: List<StoredCoverage>,
    /** Statement line id, and the movement it belongs to. */
    val settled: Map<String, String>,
    val added: List<StoredMovement> = emptyList(),
    val corrected: List<StoredCorrection> = emptyList(),
    val replaced: List<StoredMovement> = emptyList(),
    val coveredRawSmsIds: Set<String> = emptySet(),
    val openings: List<StoredOpening> = emptyList(),
    /** Movements that met no line when it was applied, and what each said then: one that says something else since is looked at again. */
    val unmatched: Map<String, String> = emptyMap(),
    val ends: List<StoredEnd> = emptyList(),
    val joined: List<StoredJoin> = emptyList(),
    /** `bankId:number` of accounts the upload added as the owner's, and what each was before (null: it was not there). */
    val newAccounts: Map<String, String?> = emptyMap(),
    /** Cards the upload linked to the account they spend from. */
    val cardLinks: List<StoredCardLink> = emptyList(),
    /** `bankId:number` of accounts whose bank was not known, taken off for the statement's own account; and the name each showed. */
    val identified: Map<String, String?> = emptyMap(),
    /** The payment schedules the upload added. */
    val schedules: List<com.baraa.masroof.data.schedule.StoredPaymentSchedule> = emptyList(),
    /** Pay-later orders as they stood before the service's own list, and as it made them. */
    val payLaterBefore: List<com.baraa.masroof.data.schedule.StoredPaymentSchedule> = emptyList(),
    val payLaterAfter: List<com.baraa.masroof.data.schedule.StoredPaymentSchedule> = emptyList(),
    val loanBalances: List<StoredLoanBalance> = emptyList(),
    val prepaid: List<StoredPrepaid> = emptyList(),
    val actualAt: Long? = null,
) {
    companion object {
        /** Written before the ledger is touched. A start that finds it knows the app stopped in between. */
        const val STATE_PREPARED = "PREPARED"
        const val STATE_APPLIED = "APPLIED"
        /** Being taken back: a stop in the middle is finished at the next start. */
        const val STATE_UNDOING = "UNDOING"
    }
}

@Serializable
data class StoredStatements(val version: Int = 1, val uploads: List<StoredUpload> = emptyList())

/**
 * What each uploaded statement changed, in a file of the app's own beside the decision log: no database table changes,
 * it is not in the backup, and the statement itself is never kept.
 */
class StatementJournalStore(private val file: File) {
    constructor(context: Context) : this(File(context.filesDir, "statements/journal.json"))

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }
    private var cached: StoredStatements? = null

    fun load(): StoredStatements = synchronized(this) { cached ?: read().also { cached = it } }

    fun applied(): List<StoredUpload> = load().uploads.filter { it.state == StoredUpload.STATE_APPLIED }

    fun update(change: (StoredStatements) -> StoredStatements): StoredStatements = synchronized(this) {
        change(load()).also { write(it); cached = it }
    }

    fun clear() { update { StoredStatements() } }

    /** A damaged file loses the way back, never the ledger: the same statement uploaded again still matches line for line. */
    private fun read(): StoredStatements {
        if (!file.isFile) return StoredStatements()
        return runCatching { json.decodeFromString(StoredStatements.serializer(), file.readText(Charsets.UTF_8)) }.getOrDefault(StoredStatements())
    }

    private fun write(value: StoredStatements) {
        val target = file.absoluteFile
        val directory = requireNotNull(target.parentFile)
        check(directory.isDirectory || directory.mkdirs()) { "Cannot create the statements directory" }
        val temporary = Files.createTempFile(directory.toPath(), ".journal-", ".new")
        try {
            FileOutputStream(temporary.toFile()).use { output ->
                output.write(json.encodeToString(StoredStatements.serializer(), value).toByteArray(Charsets.UTF_8))
                output.fd.sync()
            }
            Files.move(temporary, target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(temporary)
        }
    }
}
