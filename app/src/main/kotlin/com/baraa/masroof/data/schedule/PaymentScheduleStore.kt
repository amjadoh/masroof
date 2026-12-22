package com.baraa.masroof.data.schedule

import android.content.Context
import com.baraa.masroof.application.commitment.PaymentSchedule
import com.baraa.masroof.application.commitment.PaymentScheduleOrigin
import com.baraa.masroof.application.commitment.ScheduledPayment
import com.baraa.masroof.core.money.Currency
import com.baraa.masroof.core.money.Money
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.LocalDate

@Serializable
data class StoredScheduledPayment(val number: Int, val dueDate: String, val amount: String, val markedPaidOn: String? = null,
    val saidLateOn: String? = null)

@Serializable
data class StoredPaymentSchedule(
    val id: String,
    val origin: String,
    val name: String,
    val currency: String,
    val payments: List<StoredScheduledPayment>,
    val accountKey: String? = null,
    val total: String? = null,
    val confirmed: Boolean = true,
)

@Serializable
data class StoredPaymentSchedules(
    val version: Int = 1,
    val schedules: List<StoredPaymentSchedule> = emptyList(),
    /** Ids the user deleted: the same pay-later message read again never brings one back. */
    val deletedIds: Set<String> = emptySet(),
    /** `scheduleId#number` of a late payment the user was already asked about once. */
    val askedLate: Set<String> = emptySet(),
)

/**
 * Payment schedules in a local file beside the decision log, so no database table changes. Amounts and dates only:
 * no message text is stored.
 */
class PaymentScheduleStore(private val file: File) {
    constructor(context: Context) : this(File(context.filesDir, "schedules/payment-schedules.json"))

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }
    private var cached: StoredPaymentSchedules? = null

    fun all(): List<PaymentSchedule> = load().schedules.mapNotNull(::toDomain)

    fun deletedIds(): Set<String> = load().deletedIds

    /** Adds [schedule], or replaces the one with its id. A deleted id stays deleted unless [restore] is set. */
    fun put(schedule: PaymentSchedule, restore: Boolean = false): Boolean {
        var stored = false
        update { current ->
            if (schedule.id in current.deletedIds && !restore) return@update current
            stored = true
            current.copy(
                schedules = current.schedules.filterNot { it.id == schedule.id } + toStored(schedule),
                deletedIds = current.deletedIds - schedule.id,
            )
        }
        return stored
    }

    fun delete(id: String) {
        update { current -> current.copy(schedules = current.schedules.filterNot { it.id == id }, deletedIds = current.deletedIds + id) }
    }

    /** Marks payment [number] of schedule [id] as paid on [day]; null takes the mark off. */
    fun markPaid(id: String, number: Int, day: LocalDate?) {
        update { current ->
            current.copy(schedules = current.schedules.map { schedule ->
                if (schedule.id != id) schedule else schedule.copy(payments = schedule.payments.map { payment ->
                    if (payment.number == number) payment.copy(markedPaidOn = day?.toString()) else payment
                })
            })
        }
    }

    fun askedLate(): Set<String> = load().askedLate

    fun rememberAskedLate(keys: Set<String>) {
        if (keys.isEmpty()) return
        update { current -> current.copy(askedLate = (current.askedLate + keys).toList().takeLast(MAX_ASKED).toSet()) }
    }

    private fun load(): StoredPaymentSchedules = synchronized(lock) { cached ?: read().also { cached = it } }

    private fun update(change: (StoredPaymentSchedules) -> StoredPaymentSchedules) = synchronized(lock) {
        val current = load()
        val next = change(current)
        if (next != current) {
            write(next)
            cached = next
        }
    }

    private fun read(): StoredPaymentSchedules {
        if (!file.isFile || file.length() > MAX_BYTES) return StoredPaymentSchedules()
        return runCatching { json.decodeFromString(StoredPaymentSchedules.serializer(), file.readText(Charsets.UTF_8)) }
            .getOrDefault(StoredPaymentSchedules())
    }

    private fun write(value: StoredPaymentSchedules) {
        val target = file.absoluteFile
        val directory = requireNotNull(target.parentFile)
        check(directory.isDirectory || directory.mkdirs()) { "Cannot create schedules directory" }
        val temporary = Files.createTempFile(directory.toPath(), ".schedules-", ".new")
        try {
            FileOutputStream(temporary.toFile()).use { output ->
                output.write(json.encodeToString(StoredPaymentSchedules.serializer(), value).toByteArray(Charsets.UTF_8))
                output.fd.sync()
            }
            Files.move(temporary, target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(temporary)
        }
    }

    private fun toStored(schedule: PaymentSchedule) = StoredPaymentSchedule(
        id = schedule.id,
        origin = schedule.origin.name,
        name = schedule.name,
        currency = (schedule.payments.firstOrNull()?.amount?.currency ?: schedule.total?.currency ?: Currency.SAR).name,
        payments = schedule.payments.map {
            StoredScheduledPayment(it.number, it.dueDate.toString(), it.amount.amount.toPlainString(), it.markedPaidOn?.toString(), it.saidLateOn?.toString())
        },
        accountKey = schedule.accountKey,
        total = schedule.total?.amount?.toPlainString(),
        confirmed = schedule.confirmed,
    )

    /** A row that no longer reads (a hand-edited file) is dropped alone; the others stay. */
    private fun toDomain(stored: StoredPaymentSchedule): PaymentSchedule? = runCatching {
        val currency = Currency.valueOf(stored.currency)
        PaymentSchedule(
            id = stored.id,
            origin = PaymentScheduleOrigin.valueOf(stored.origin),
            name = stored.name,
            payments = stored.payments.map {
                ScheduledPayment(it.number, LocalDate.parse(it.dueDate), Money.of(it.amount, currency), it.markedPaidOn?.let(LocalDate::parse), it.saidLateOn?.let(LocalDate::parse))
            },
            accountKey = stored.accountKey,
            total = stored.total?.let { Money.of(it, currency) },
            confirmed = stored.confirmed,
        )
    }.getOrNull()

    private companion object {
        const val MAX_BYTES = 4L * 1024 * 1024
        const val MAX_ASKED = 500
        val lock = Any()
    }
}
