package com.baraa.masroof.bank.contract

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.baraa.masroof.application.commitment.PayLaterIntake
import com.baraa.masroof.application.commitment.PaymentSchedule
import com.baraa.masroof.application.commitment.PaymentSchedules
import com.baraa.masroof.application.ingestion.BankSmsCaptureResult
import com.baraa.masroof.application.ingestion.CaptureBankSmsUseCase
import com.baraa.masroof.application.ingestion.ProcessStoredSmsUseCase
import com.baraa.masroof.application.ingestion.SmsIngestionResult
import com.baraa.masroof.application.transaction.TransactionReconciliationService
import com.baraa.masroof.bank.BankRoutingResult
import com.baraa.masroof.bank.BankSmsRegistry
import com.baraa.masroof.core.money.Currency
import com.baraa.masroof.data.repository.RoomAccountRegistryRepository
import com.baraa.masroof.data.repository.RoomCardRegistryRepository
import com.baraa.masroof.data.repository.RoomFinancialTransactionRepository
import com.baraa.masroof.data.repository.RoomLoanRegistryRepository
import com.baraa.masroof.data.repository.RoomParsedEventRepository
import com.baraa.masroof.data.repository.RoomRawSmsRepository
import com.baraa.masroof.data.repository.RoomReviewRepository
import com.baraa.masroof.data.room.MasroofDatabase
import com.baraa.masroof.domain.model.FinancialTransaction
import com.baraa.masroof.domain.model.FinancialTransactionType
import com.baraa.masroof.domain.model.LoanReference
import com.baraa.masroof.domain.model.MoneyDirection
import com.baraa.masroof.domain.model.ParseStatus
import com.baraa.masroof.domain.ownership.OwnershipConfirmationService
import com.baraa.masroof.domain.ownership.OwnershipResolver
import com.baraa.masroof.domain.rules.FinanceCompanyPolicy
import com.baraa.masroof.sms.mapper.AndroidSmsMapper
import com.baraa.masroof.sms.model.ProviderSmsRecord
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.math.BigDecimal
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId
import java.util.TreeMap

/**
 * The owner's private measurement. It runs only when `MASROOF_PRIVATE_SMS` names a local export of the phone's
 * messages (a JSON list of `from`, `date` in epoch milliseconds, `body`) and `MASROOF_PRIVATE_REPORT` names a file
 * outside this repository to write to; otherwise it does nothing. No message, name, account or amount is in this file.
 *
 * Every message goes through the shipped logic: routing, the five banks' patterns, storage, the whole reconciliation
 * pass (twice, as the app does over time), and the pay-later reader. The report says, for each bank and month, what
 * came in, what went out, what moved between the owner's own accounts, and what is doubtful.
 *
 * What stands in for the owner's setup on the phone:
 * - each bank's own account, for messages that name none: `MASROOF_PRIVATE_ACCOUNTS` as `BANK_ID=last4,...`
 *   (a placeholder when not given; the wallet reached through another bank's IBAN is recognised only when given);
 * - ownership: an account a bank's own message debits or credits, and every card and loan it names, is the owner's.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class FiveBankPrivateMeasureTest {
    @Test
    fun privateMessages_reportIncomeSpendingOwnTransfersAndDoubtfulPerBankAndMonth() {
        val source = System.getenv("MASROOF_PRIVATE_SMS")?.takeIf { it.isNotBlank() }?.let(::File)?.takeIf { it.isFile } ?: return
        val target = System.getenv("MASROOF_PRIVATE_REPORT")?.takeIf { it.isNotBlank() }?.let(::File) ?: return
        val repository = generateSequence(File("").absoluteFile) { it.parentFile }.firstOrNull { File(it, ".git").exists() }
        assertFalse("The report must be written outside the repository",
            repository != null && target.absoluteFile.toPath().normalize().startsWith(repository.toPath()))
        val accounts = System.getenv("MASROOF_PRIVATE_ACCOUNTS").orEmpty().split(',').mapNotNull { pair ->
            val (bank, last4) = pair.split('=').map(String::trim).takeIf { it.size == 2 } ?: return@mapNotNull null
            bank to last4
        }.toMap()
        val banks = FiveBankSmsTest.rows.map { it.getValue("bankId").jsonPrimitive.content }.distinct()
        val registry = BankSmsRegistry(banks.map { FiveBankSmsTest.configuredAdapter(it, accounts[it] ?: PLACEHOLDER_ACCOUNT) })
        val messages = Json.parseToJsonElement(source.readText(Charsets.UTF_8).removePrefix("\uFEFF")).jsonArray
            .map { it.jsonObject }
            .map { Triple(it.getValue("from").jsonPrimitive.content, Instant.ofEpochMilli(it.getValue("date").jsonPrimitive.long), it.getValue("body").jsonPrimitive.content) }
            .filter { it.first.isNotBlank() && it.third.isNotEmpty() }
            .sortedBy { it.second }

        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, MasroofDatabase::class.java).allowMainThreadQueries().build()
        try {
            runBlocking { measure(db, registry, messages, target) }
        } finally {
            db.close()
        }
        assertTrue(target.isFile)
    }

    private suspend fun measure(db: MasroofDatabase, registry: BankSmsRegistry, messages: List<Triple<String, Instant, String>>, target: File) {
        val rawRepo = RoomRawSmsRepository(db.rawSmsDao())
        val parsedRepo = RoomParsedEventRepository(db.parsedEventDao())
        val ftRepo = RoomFinancialTransactionRepository(db.financialTransactionDao(), db.parsedEventDao())
        val accountRegistry = RoomAccountRegistryRepository.from(db)
        val cardRegistry = RoomCardRegistryRepository.from(db)
        val loanRegistry = RoomLoanRegistryRepository.from(db)
        val capture = CaptureBankSmsUseCase(rawRepo, registry)
        val parse = ProcessStoredSmsUseCase(rawSmsRepository = rawRepo, parsedEventRepository = parsedRepo, bankSmsRegistry = registry)
        val schedules = linkedMapOf<String, PaymentSchedule>()
        val payLater = PayLaterIntake(all = { schedules.values.toList() }, put = { schedules[it.id] = it; true }, zoneId = ZONE)

        val cells = TreeMap<String, TreeMap<String, Cell>>()
        fun cell(bank: String?, month: YearMonth) = cells.getOrPut(bank ?: "UNKNOWN") { TreeMap() }.getOrPut(month.toString()) { Cell() }
        val outcomes = TreeMap<String, Int>()
        for ((sender, at, body) in messages) {
            if (payLater.offer(sender, body, at)) outcomes.merge("pay-later", 1, Int::plus)
            val raw = runCatching { AndroidSmsMapper.toRawSms(ProviderSmsRecord(null, sender, body, at)) }.getOrNull() ?: continue
            when (val captured = capture.capture(raw, logOutcome = false)) {
                is BankSmsCaptureResult.Captured -> {
                    val result = parse.parseAndStore(captured.rawSms, captured.route, logOutcome = false)
                    outcomes.merge(result::class.java.simpleName, 1, Int::plus)
                    // Doubtful: a bank message the patterns could not read whole.
                    if (result !is SmsIngestionResult.Parsed && result !is SmsIngestionResult.NonFinancial && result !is SmsIngestionResult.Duplicate) {
                        val bank = (captured.route as? BankRoutingResult.Matched)?.adapter?.bank?.id
                        cell(bank, YearMonth.from(at.atZone(ZONE))).doubtfulCount++
                    }
                }
                else -> outcomes.merge(captured::class.java.simpleName, 1, Int::plus)
            }
        }

        // The owner's setup: what a bank's own message debits or credits is the owner's.
        val confirm = OwnershipConfirmationService(accountRegistry, cardRegistry, loanRegistry)
        val records = parsedRepo.listAll()
        for (record in records.filter { it.event.parseStatus == ParseStatus.SUCCESS }) {
            val event = record.event
            val own = if (event.direction == MoneyDirection.INCOMING) event.destinationAccountRef else event.sourceAccountRef
            if (own != null && own.bank == event.bank && !own.maskedNumber.isNullOrBlank()) confirm.confirmAccountOwned(own)
            event.cardRef?.takeIf { it.bank == event.bank && !it.last4.isNullOrBlank() }?.let { confirm.confirmCardOwned(it) }
            record.details.loanType?.let { confirm.confirmLoanOwned(LoanReference(event.bank, it)) }
        }
        val reconciliation = TransactionReconciliationService(
            parsedEventRepository = parsedRepo, rawSmsRepository = rawRepo, financialTransactionRepository = ftRepo,
            ownershipResolver = OwnershipResolver(accountRegistry, cardRegistry, loanRegistry),
            reviewRepository = RoomReviewRepository(db.reviewItemDao()), zoneId = ZONE, cardRegistry = cardRegistry,
        )
        val first = reconciliation.reconcileStoredEvents()
        val second = reconciliation.reconcileStoredEvents()

        val bankOfEvent = records.associate { it.event.id to it.event.bank.id }
        val transactions = ftRepo.listAll()
        val posted = hashSetOf<String>()
        for (tx in transactions) {
            posted += tx.linkedParsedEventIds
            val month = YearMonth.from(tx.occurredAt.atZone(ZONE))
            val eventBank = tx.linkedParsedEventIds.firstNotNullOfOrNull { bankOfEvent[it] }
            val from = bankOf(tx.sourceContainerId)
            val to = bankOf(tx.destinationContainerId)
            val sar = sar(tx)
            if (sar == null) {
                cell(from ?: to ?: eventBank, month).foreign++
                continue
            }
            when (tx.type) {
                FinancialTransactionType.INCOME, FinancialTransactionType.EXTERNAL_TRANSFER_IN ->
                    cell(to ?: from ?: eventBank, month).add("income", tx, sar)
                FinancialTransactionType.REFUND -> cell(to ?: from ?: eventBank, month).add("refunds", tx, sar)
                FinancialTransactionType.EXPENSE, FinancialTransactionType.BILL_PAYMENT, FinancialTransactionType.FEE,
                FinancialTransactionType.CASH_WITHDRAWAL, FinancialTransactionType.EXTERNAL_TRANSFER_OUT ->
                    cell(from ?: to ?: eventBank, month).add("spending", tx, sar)
                FinancialTransactionType.LOAN_REPAYMENT -> cell(from ?: to ?: eventBank, month)
                    .add(if (FinanceCompanyPolicy.isSettlement(tx)) "financing_paid_off_by_transfer" else "spending", tx, sar)
                FinancialTransactionType.ADJUSTMENT -> cell(from ?: to ?: eventBank, month)
                    .add(if (FinanceCompanyPolicy.insideOriginalType(tx) != null) "inside_financing_not_counted" else "other", tx, sar)
                else -> if (from != null || to != null) {
                    // Money between the owner's own containers: it leaves one bank and reaches another, and is neither spending nor income.
                    if (from != null) cell(from, month).add("own_transfers_out", tx, sar)
                    if (to != null) cell(to, month).add("own_transfers_in", tx, sar)
                } else cell(eventBank, month).add("other", tx, sar)
            }
        }
        // A message that was read but reached no movement (waiting for its other side, or held back): not in any total above.
        for (record in records) {
            val event = record.event
            if (event.id in posted || event.parseStatus == ParseStatus.NON_FINANCIAL) continue
            val at = rawRepo.getById(event.rawSmsId)?.receivedAt ?: continue
            val bucket = cell(event.bank.id, YearMonth.from(at.atZone(ZONE)))
            val amount = event.amount?.takeIf { it.currency == Currency.SAR }?.amount ?: BigDecimal.ZERO
            if (event.parseStatus == ParseStatus.SUCCESS) {
                bucket.unpostedCount++
                bucket.unpostedAmount = bucket.unpostedAmount.add(amount)
            } else {
                bucket.doubtfulAmount = bucket.doubtfulAmount.add(amount)
            }
        }

        val states = PaymentSchedules.states(schedules.values.toList(), transactions, ZONE)
        val report = buildJsonObject {
            put("messages", messages.size)
            put("outcomes", JsonObject(outcomes.mapValues { JsonPrimitive(it.value) }))
            put("first_pass", first.toString())
            put("second_pass", second.toString())
            put("transactions", transactions.size)
            put("banks", JsonObject(cells.mapValues { (_, months) -> JsonObject(months.mapValues { (_, cell) -> cell.json() }) }))
            put("pay_later", JsonArray(states.groupBy { it.schedule.id }.values.map { payments ->
                val schedule = payments.first().schedule
                buildJsonObject {
                    put("origin", schedule.origin.name)
                    put("store", schedule.name)
                    put("total", schedule.total?.amount?.toPlainString())
                    put("confirmed", schedule.confirmed)
                    put("remaining", payments.first().remaining.amount.toPlainString())
                    put("payments", JsonArray(payments.sortedBy { it.payment.number }.map { state ->
                        buildJsonObject {
                            put("number", state.payment.number)
                            put("due", state.payment.dueDate.toString())
                            put("amount", state.amount.amount.toPlainString())
                            put("paid_on", state.paidOn?.toString())
                            put("by_debit", state.paidBy != null)
                        }
                    }))
                }
            }))
        }
        target.absoluteFile.parentFile?.mkdirs()
        target.writeText(Json { prettyPrint = true }.encodeToString(JsonObject.serializer(), report), Charsets.UTF_8)
        println("Private measure written (no message contents): ${messages.size} messages, ${transactions.size} movements")
    }

    /** One bank in one month. Amounts in riyals; [byType] is the same money by movement type. */
    private class Cell {
        val totals = TreeMap<String, BigDecimal>()
        val byType = TreeMap<String, BigDecimal>()
        var foreign = 0
        var doubtfulCount = 0
        var doubtfulAmount: BigDecimal = BigDecimal.ZERO
        var unpostedCount = 0
        var unpostedAmount: BigDecimal = BigDecimal.ZERO

        fun add(bucket: String, tx: FinancialTransaction, sar: BigDecimal) {
            totals.merge(bucket, sar, BigDecimal::add)
            byType.merge("$bucket:${tx.type.name}", sar, BigDecimal::add)
        }

        fun json() = buildJsonObject {
            for (name in BUCKETS) put(name, (totals[name] ?: BigDecimal.ZERO).setScale(2, java.math.RoundingMode.HALF_EVEN).toPlainString())
            put("doubtful_messages", doubtfulCount)
            put("doubtful_amount", doubtfulAmount.setScale(2, java.math.RoundingMode.HALF_EVEN).toPlainString())
            put("read_but_not_posted", unpostedCount)
            put("read_but_not_posted_amount", unpostedAmount.setScale(2, java.math.RoundingMode.HALF_EVEN).toPlainString())
            put("foreign_currency_movements_not_summed", foreign)
            put("by_type", JsonObject(byType.mapValues { JsonPrimitive(it.value.setScale(2, java.math.RoundingMode.HALF_EVEN).toPlainString()) }))
        }
    }

    private fun bankOf(containerId: String?): String? = containerId?.split(':')?.getOrNull(1)?.takeIf { it.isNotBlank() }

    /** Riyals, or the riyal value the app already applied to a foreign amount; null when it has none. */
    private fun sar(tx: FinancialTransaction): BigDecimal? = when {
        tx.amount.currency == Currency.SAR -> tx.amount.amount
        tx.appliedExchangeRate != null -> tx.amount.amount.multiply(tx.appliedExchangeRate)
        else -> null
    }

    private companion object {
        val ZONE: ZoneId = ZoneId.of("Asia/Riyadh")
        const val PLACEHOLDER_ACCOUNT = "0000"
        val BUCKETS = listOf("income", "spending", "refunds", "own_transfers_out", "own_transfers_in",
            "financing_paid_off_by_transfer", "inside_financing_not_counted", "other")
    }
}
