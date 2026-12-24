package com.baraa.masroof.application.maintenance

import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.baraa.masroof.application.AppContainer
import com.baraa.masroof.core.money.Currency
import com.baraa.masroof.core.money.Money
import com.baraa.masroof.data.preferences.SharedPrefsOnboardingPreferencesRepository
import com.baraa.masroof.domain.model.Bank
import com.baraa.masroof.domain.model.CardConfiguration
import com.baraa.masroof.domain.model.CardReference
import com.baraa.masroof.domain.model.CardRole
import com.baraa.masroof.domain.model.CardType
import com.baraa.masroof.domain.model.FinancialTransaction
import com.baraa.masroof.domain.model.FinancialTransactionType
import com.baraa.masroof.domain.model.UserCorrection
import com.baraa.masroof.sms.datasource.InboxRow
import com.baraa.masroof.sms.datasource.SmsDataSource
import com.baraa.masroof.sms.mapper.AndroidSmsMapper
import com.baraa.masroof.sms.model.ProviderSmsRecord
import com.baraa.masroof.testsupport.TestStorageContext
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.util.TimeZone

/**
 * One invented owner: his messages, his set-up and his decisions. [HistoryCorrectionTest] opens a ledger that version
 * 0.3.33 built from them (`src/test/resources/upgrade/0.3.33`) and compares it with one built from them today.
 *
 * The stored ledger was made by this file itself: copied into a checkout of 0.3.33 (commit 93f3a2269) and run there as
 * [UpgradeLedgerDump] with `MASROOF_UPGRADE_DUMP` naming the folder to write to. It uses only what that version has.
 */
object UpgradeLedger {
    val zone: ZoneId = ZoneId.of("Asia/Riyadh")
    const val SNB = "BANK_SNB"
    const val SAB = "BANK_SAB"
    const val STC = "BANK_STC"
    const val ALINMA = "BANK_ALINMA"
    const val FIN = "BANK_EMIRATES_NBD"

    class Message(val id: String, val sender: String, val body: String, at: String) {
        val at: Instant = Instant.parse(at)
        val raw = AndroidSmsMapper.toRawSms(ProviderSmsRecord(null, sender, body, this.at))
    }

    private fun purchase(amount: String, time: String, left: String) =
        "شراء-POS\nبـ$amount SAR\nمن متجر الاختبار\nإئتمانية **8765 (أثير)\nفي $time\nالصرف المتبقي $left SAR"
    private fun bill(amount: String, time: String) =
        "سداد فاتورة\nبطاقة ائتمانية **8765\nمبلغ $amount SAR\nمفوتر 905\nفي $time\nالرصيد المتبقي 900.00 SAR"
    private fun installment(amount: String, day: String, time: String) =
        "خصم قسط تمويل\nPersonal Finance : نوع التمويل\n$amount : القسط المستحق\n1500.00 : اجمالي المبلغ المتبقي\nXX1234 : رقم الحساب\n$day : التاريخ\n$time : الوقت"

    val messages: List<Message> = listOf(
        // Read or placed wrongly by 0.3.33.
        Message("refund", "SNB-AlAhli", "إسترداد مبلغ\nمبلغ SAR 21.50\nمن بطاقة إئتمانية **8765\nتاريخ 10/05/26 12:04\nحد الصرف المتبقي SAR 300.00", "2026-05-10T09:04:00Z"),
        Message("sent-with-fee", "alinma", "حوالة صادرة محلية\nمبلغ 70 SAR\nرسوم: 0.58 SAR\nلـ فلان الاختبار\nلحساب *7777\nفي 26-05-10 12:10", "2026-05-10T09:10:00Z"),
        Message("sent-with-fee-2", "alinma", "حوالة صادرة محلية\nمبلغ 900 SAR\nرسوم: 0.58 SAR\nلـ فلان الاختبار\nلحساب *7778\nفي 26-05-11 12:30", "2026-05-11T09:30:00Z"),
        Message("atm", "STC Bank", "سحب صراف آلي\nالبطاقة: ***4545؛ VISA\nالمبلغ: 300 SAR\nالرسوم: 7 SAR\nفي: TEST\nبتاريخ: 12/10/26 18:06", "2026-10-12T15:06:00Z"),
        Message("cash-in", "SNB-AlAhli", "ايداع صراف آلي\nمبلغ 700 SAR\nحساب 2345*\nفي 19/07/26 21:21", "2026-07-19T18:21:00Z"),
        Message("card-fee", "SAB", "عزيزي العميل,\nتم خصم مبلغ Annual Fee + VAT من بطاقة الأول Visa Test الائتمانية (6543).\nالمبلغ: 57.50 ريال سعودي\nالتاريخ: 30/09/2026", "2026-09-30T14:38:00Z"),
        Message("twice-plain", "EmiratesNBD", "حوالة صادرة\nمن: XX1234\nمبلغ: 90.00 SAR", "2026-09-20T09:30:00Z"),
        Message("twice-installment", "EmiratesNBD", installment("90.00", "2026-09-20", "12:39"), "2026-09-20T09:39:00Z"),
        Message("bill-1", "SNB-AlAhli", bill("700.00", "27/03/26 10:00"), "2026-03-27T07:00:00Z"),
        Message("taken-1", "EmiratesNBD", installment("700.00", "2026-04-01", "00:10"), "2026-03-31T21:12:00Z"),
        Message("bill-2", "SNB-AlAhli", bill("701.00", "26/04/26 10:00"), "2026-04-26T07:00:00Z"),
        Message("taken-2", "EmiratesNBD", installment("701.00", "2026-05-01", "00:10"), "2026-04-30T21:12:00Z"),
        Message("wallet-card", "SNB-AlAhli", purchase("250", "13/10/26 18:05", "310.00"), "2026-10-13T15:05:00Z"),
        Message("wallet-fill", "STC Bank", "إضافة أموال لحسابك\nبـ:250.00 ر.س\nعبر:*8765\nفي:13/10/26 18:06", "2026-10-13T15:06:00Z"),
        Message("wallet-buy", "STC Bank", "شراء mada (Atheer)\nعبر:*4545\nبـ:37 SAR\nمن: متجر الاختبار\nفي: 14/10/26 18:06", "2026-10-14T15:06:00Z"),
        Message("wallet-out", "STC Bank", "حوالة داخلية صادرة\nبـ: 133.40ر.س\nإلى: فلان الاختبار\nحساب:5514*\nفي:15/10/26 18:06", "2026-10-15T15:06:00Z"),
        // Read rightly by both.
        Message("bought", "SNB-AlAhli", purchase("60", "09/05/26 12:00", "240.00"), "2026-05-09T09:00:00Z"),
        Message("received", "SAB", "إيداع حوالة واردة (سريع)\nمن: فلان بن فلان الاختبار\nالبنك الأهلي السعودي\nإلى: 4321\nآيبان: 7777\nمبلغ: SAR 310.00\nفي: 2026-10-05 12:00:00", "2026-10-05T09:00:00Z"),
        // The owner decided about these.
        Message("ignored", "SNB-AlAhli", purchase("81", "02/05/26 12:00", "219.00"), "2026-05-02T09:00:00Z"),
        Message("retyped", "SNB-AlAhli", purchase("82", "03/05/26 12:00", "137.00"), "2026-05-03T09:00:00Z"),
        Message("renamed", "SNB-AlAhli", "إسترداد مبلغ\nمبلغ SAR 33.25\nمن بطاقة إئتمانية **8765\nتاريخ 12/05/26 12:04\nحد الصرف المتبقي SAR 333.25", "2026-05-12T09:04:00Z"),
    ).sortedBy { it.at }

    fun message(id: String): Message = messages.single { it.id == id }

    /** Movements the owner decided about: each stays as it was, whatever the current rules would make of it. */
    val decided = listOf("retyped", "renamed")
    const val ADDED = "statement:invented-line"
    /** A line he added because 0.3.33 could not read the message of the same money ("wallet-out"). */
    const val ADDED_UNREAD = "statement:invented-unread"

    suspend fun build(c: AppContainer, settle: suspend (AppContainer) -> Unit) {
        val patterns = c.messagePatternsWorkflow
        for ((bank, account) in listOf(SNB to "2345", SAB to "4321", ALINMA to "5432", STC to "7123", FIN to "1234")) {
            val owned = patterns.confirmPatternAccount(bank, account)
            patterns.configureBankAccount(patterns.load().generation, bank, owned.id, "SAR", personalLoan = bank == FIN)
        }
        for ((bank, last4, type) in listOf(Triple(SNB, "8765", CardType.CREDIT), Triple(SAB, "6543", CardType.CREDIT), Triple(STC, "4545", CardType.PREPAID))) {
            val card = CardReference(Bank(bank), last4)
            c.onboardingOwnershipWorkflow.confirmCardOwned(card)
            c.settingsRegistryWorkflow.configureCard(card, CardConfiguration(network = null, type = type,
                role = CardRole.STANDALONE.takeIf { type == CardType.CREDIT }))
        }
        for (message in messages) c.processRawSmsUseCase.ingest(message.raw, logOutcome = false)
        settle(c)
    }

    suspend fun decide(c: AppContainer) {
        suspend fun posted(id: String) = requireNotNull(c.financialTransactionRepository.findByRawSmsId(message(id).raw.id)) { "not posted: $id" }
        c.transactionIgnoreService.ignore(posted("ignored").id)
        c.transactionReclassificationService.reclassify(posted("retyped").id, FinancialTransactionType.BILL_PAYMENT)
        c.userCorrectionRepository.save(UserCorrection("invented-correction", message("renamed").raw.id, null, null, "Shop the owner named", null, Instant.parse("2026-05-13T09:00:00Z")))
        c.financialTransactionRepository.saveWithoutSms(FinancialTransaction(id = ADDED, type = FinancialTransactionType.EXPENSE, amount = Money.of("19.75", Currency.SAR),
            occurredAt = Instant.parse("2026-05-14T09:00:00Z"), sourceContainerId = "account:$SNB:2345", destinationContainerId = null, merchant = "Added from a statement",
            counterparty = null, categoryId = null, linkedParsedEventIds = emptyList(), occurredAtZone = zone.id))
        c.financialTransactionRepository.saveWithoutSms(FinancialTransaction(id = ADDED_UNREAD, type = FinancialTransactionType.EXPENSE, amount = Money.of("133.40", Currency.SAR),
            occurredAt = Instant.parse("2026-10-15T09:00:00Z"), sourceContainerId = "account:$STC:7123", destinationContainerId = null, merchant = "Added from a statement too",
            counterparty = null, categoryId = null, linkedParsedEventIds = emptyList(), occurredAtZone = zone.id))
        c.commitmentFromTransactionService.createFromTransaction(posted("wallet-card").id, fallbackName = "Invented commitment")
    }

    /** What version 0.3.33 left on the phone of an owner who had set it up. */
    fun stored(context: Context) {
        // The owner had set the older version up, so the update starts with a correction to do.
        SharedPrefsOnboardingPreferencesRepository(context.getSharedPreferences(SharedPrefsOnboardingPreferencesRepository.PREFS_NAME, Context.MODE_PRIVATE))
            .setOnboardingCompleted(true)
        fun resource(name: String) = requireNotNull(UpgradeLedger::class.java.getResourceAsStream("/upgrade/0.3.33/$name")) { name }.bufferedReader(Charsets.UTF_8).use { it.readText() }
        val file = context.getDatabasePath("masroof.db").apply { parentFile?.mkdirs() }
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db -> resource("ledger.sql").split(";\n").filter { it.isNotBlank() }.forEach { db.execSQL(it) } }
        File(context.filesDir, "message-patterns").apply { mkdirs() }.resolve("definitions.json").writeText(resource("definitions.json"))
    }

    /** Runs [block] on a container in its own storage; [prepare] may put files there before the database opens. */
    fun open(prepare: (Context) -> Unit = {}, inbox: List<ProviderSmsRecord> = emptyList(), beforeInbox: () -> Unit = {},
        configure: (AppContainer) -> Unit = {}, block: suspend (AppContainer) -> Unit) = runBlocking<Unit> {
        val host = ApplicationProvider.getApplicationContext<Context>()
        val storage = "upgrade-${java.util.UUID.randomUUID()}"
        val zoneBefore = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone(zone))
        val context = TestStorageContext(host, storage)
        prepare(context)
        val source = object : SmsDataSource {
            override fun queryInbox(receivedAfter: Instant?): Sequence<InboxRow> = beforeInbox().let { inbox }.asSequence().map { InboxRow.Valid(it) }
        }
        val container = AppContainer(context, smsDataSourceOverride = source, restartAfterRestore = {})
        try {
            WorkManagerTestInitHelper.initializeTestWorkManager(host,
                Configuration.Builder().setExecutor(SynchronousExecutor()).setWorkerFactory(container.workerFactory).build())
            configure(container)
            container.runStartupMaintenance()
            assertEquals(StartupMaintenanceOutcome.READY, withTimeout(60_000) { container.awaitStartupMaintenance() })
            container.onboardingPreferencesRepository.setOnboardingCompleted(true)
            block(container)
        } finally {
            runCatching { container.close() }
            runCatching { WorkManagerTestInitHelper.closeWorkDatabase() }
            File(host.filesDir, storage).deleteRecursively()
            TimeZone.setDefault(zoneBefore)
        }
    }
}

/** Writes the ledger the running version builds; does nothing without `MASROOF_UPGRADE_DUMP`. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class UpgradeLedgerDump {
    @Test
    fun write() {
        val target = System.getenv("MASROOF_UPGRADE_DUMP")?.takeIf { it.isNotBlank() }?.let(::File) ?: return
        UpgradeLedger.open { c ->
            UpgradeLedger.build(c) { it.refreshReviewQueue() }
            UpgradeLedger.decide(c)
            target.mkdirs()
            val lines = mutableListOf<String>()
            SQLiteDatabase.openDatabase(c.applicationContext.getDatabasePath("masroof.db").path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
                lines += "PRAGMA user_version = ${db.version}"
                val tables = mutableListOf<String>()
                db.rawQuery("SELECT name, sql FROM sqlite_master WHERE sql IS NOT NULL AND name NOT LIKE 'sqlite_%' AND name != 'android_metadata' ORDER BY type DESC, name", null).use {
                    while (it.moveToNext()) { lines += it.getString(1).replace(Regex("\\s+"), " "); if (it.getString(1).startsWith("CREATE TABLE")) tables += it.getString(0) }
                }
                for (table in tables) db.rawQuery("SELECT * FROM `$table`", null).use { rows ->
                    while (rows.moveToNext()) lines += "INSERT INTO `$table` VALUES (" + (0 until rows.columnCount).joinToString(", ") { literal(rows, it) } + ")"
                }
            }
            File(target, "ledger.sql").writeText(lines.joinToString(";\n") + ";\n")
            File(c.applicationContext.filesDir, "message-patterns/definitions.json").copyTo(File(target, "definitions.json"), overwrite = true)
            assertTrue(lines.any { "INSERT INTO `financial_transaction`" in it })
        }
    }

    private fun literal(row: Cursor, column: Int): String = when (row.getType(column)) {
        Cursor.FIELD_TYPE_NULL -> "NULL"
        Cursor.FIELD_TYPE_INTEGER -> row.getLong(column).toString()
        Cursor.FIELD_TYPE_FLOAT -> row.getDouble(column).toString()
        else -> "'" + row.getString(column).replace("'", "''").replace("\n", "'||char(10)||'") + "'"
    }
}
