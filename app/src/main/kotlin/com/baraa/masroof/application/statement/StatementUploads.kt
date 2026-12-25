package com.baraa.masroof.application.statement

import com.baraa.masroof.domain.model.FinancialTransaction
import com.baraa.masroof.domain.model.FinancialTransactionType
import com.baraa.masroof.core.money.Money
import com.baraa.masroof.application.commitment.PaymentScheduleOrigin
import com.baraa.masroof.application.dashboard.LoanMark
import com.baraa.masroof.application.dashboard.LoanMarkStore
import com.baraa.masroof.data.statement.StoredJoin
import com.baraa.masroof.data.statement.StoredLoanBalance
import com.baraa.masroof.data.statement.StoredPrepaid
import com.baraa.masroof.domain.model.LoanType
import com.baraa.masroof.domain.rules.FinanceCompanyPolicy
import com.baraa.masroof.domain.statement.ActualPrepaid
import com.baraa.masroof.domain.statement.StatementActuals
import com.baraa.masroof.data.schedule.toDomain
import com.baraa.masroof.data.schedule.toStored
import com.baraa.masroof.application.commitment.PaymentSchedule
import com.baraa.masroof.application.commitment.PaymentSchedules
import com.baraa.masroof.domain.statement.StatementInstallments
import com.baraa.masroof.data.statement.StoredStatements
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext
import kotlinx.coroutines.async
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import com.baraa.masroof.domain.repository.CardRegistryRepository
import com.baraa.masroof.domain.model.CardType
import com.baraa.masroof.domain.model.CardReference
import com.baraa.masroof.domain.model.CardNetwork
import com.baraa.masroof.domain.model.CardConfiguration
import com.baraa.masroof.data.statement.StoredCardLink
import com.baraa.masroof.application.dashboard.AccountOpeningBalanceStore
import com.baraa.masroof.application.dashboard.SignedMoneyAmount
import com.baraa.masroof.core.money.Currency
import com.baraa.masroof.data.statement.StatementJournalStore
import com.baraa.masroof.data.statement.StoredCorrection
import com.baraa.masroof.data.statement.StoredCoverage
import com.baraa.masroof.data.statement.StoredMovement
import com.baraa.masroof.data.statement.StoredOpening
import com.baraa.masroof.data.statement.StoredUpload
import com.baraa.masroof.domain.model.AccountReference
import com.baraa.masroof.domain.model.Bank
import com.baraa.masroof.domain.model.OwnershipStatus
import com.baraa.masroof.domain.repository.AccountRegistryRepository
import com.baraa.masroof.domain.repository.FinancialTransactionRepository
import com.baraa.masroof.domain.statement.ParsedBankStatement
import com.baraa.masroof.domain.statement.StatementMatchPolicy.QualifiedAccount
import com.baraa.masroof.domain.statement.StatementParseResult
import com.baraa.masroof.domain.statement.StatementRejection
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.InputStream
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * A picked file: its name to show, and its bytes, read once and kept nowhere. Both come from another app, which may be
 * slow or never answer, so both are asked for only while reading, away from the screen.
 */
class PickedStatement(val readName: () -> String,
    /** Another app handed it over; the owner did not pick it here. */
    val shared: Boolean = false, val open: () -> InputStream?) {
    constructor(name: String, open: () -> InputStream?) : this({ name }, open = open)
}

/** [bankId] and [number] say whose account it is when the file named one that is not the owner's. */
data class RefusedStatement(val name: String, val reason: StatementRejection, val named: QualifiedAccount? = null)

data class StatementPreview(val plan: StatementPlan, val refused: List<RefusedStatement>, internal val statements: List<ParsedBankStatement>)

/** What taking an upload back did. [kept]: movements the owner changed since, which stay as he left them. */
data class StatementUndo(val kept: Int)

/** Reads one file for the owner's accounts and cards. */
fun interface StatementFileReader {
    fun read(stream: InputStream, own: Set<QualifiedAccount>): StatementParseResult
}

/** What one picked file held, when it is an archive of several: the files in it, and those left out with the reason. */
class UnpackedStatements(val files: List<PickedStatement>, val refused: List<RefusedStatement>)

/** Opens a picked file that holds several; null when it is a file by itself. */
fun interface StatementUnpacker {
    fun unpack(name: String, open: () -> InputStream?): UnpackedStatements?
}

/** The payment schedules the rest of the app shows and reminds of. */
interface StatementSchedules {
    fun all(): List<PaymentSchedule>
    fun add(schedule: PaymentSchedule)
    fun remove(id: String)

    object NONE : StatementSchedules {
        override fun all(): List<PaymentSchedule> = emptyList()
        override fun add(schedule: PaymentSchedule) = Unit
        override fun remove(id: String) = Unit
    }
}

/** Gathers what the planner compares statements with. */
fun interface PlannerFactsSource {
    suspend fun load(from: LocalDate): PlannerFacts
}

/**
 * Uploading bank statements: read any number of them together, show one plan, apply it with one tap, and take the last
 * one back whole. Files are read on the phone and never stored; the ledger changes in one transaction, all or nothing.
 */
class StatementUploads(
    private val reader: StatementFileReader,
    private val facts: PlannerFactsSource,
    private val accounts: AccountRegistryRepository,
    private val cards: CardRegistryRepository,
    private val transactions: FinancialTransactionRepository,
    private val openings: AccountOpeningBalanceStore,
    private val journal: StatementJournalStore,
    private val inTransaction: suspend (suspend () -> Unit) -> Unit,
    /** Payment schedules of a financing: which are there, one to add, and one to take off. */
    private val schedules: StatementSchedules = StatementSchedules.NONE,
    private val loanMarks: LoanMarkStore = LoanMarkStore.NONE,
    private val unpacker: StatementUnpacker = StatementUnpacker { _, _ -> null },
    /** Runs what reads or changes the whole ledger once the correction after an update is over, and never beside it. */
    private val onSettledLedger: suspend (suspend () -> Unit) -> Unit = { it() },
    /** A commitment the owner made from a row follows it to the movement that takes its place. */
    private val moveCommitment: suspend (from: String, to: String) -> Unit = { _, _ -> },
    /** After the ledger changed: queues, screens, learning and the optional export come up to date. */
    private val onChanged: suspend () -> Unit = {},
    private val now: () -> Instant = Instant::now,
    private val zone: ZoneId = ZoneId.systemDefault(),
    /** One file that takes longer is given up, alone. */
    private val fileTimeoutMillis: Long = 60_000,
) {
    private val mutex = Mutex()
    private val planner = StatementPlanner(zone)
    private val lateMessages = LateMessages(planner, facts, transactions, journal, inTransaction, moveCommitment)
    /** A file that never ends is left behind here; what waits for it goes on. */
    private val reading = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Reads the files, however long they take, without holding anything the rest of the app waits for. */
    suspend fun preview(files: List<PickedStatement>): StatementPreview {
        val registered = accounts.listAll()
        val known = facts.load(LocalDate.now(zone))
        val own = known.own.toMutableSet()
        val added = linkedSetOf<QualifiedAccount>()
        val read = mutableListOf<ParsedBankStatement>()
        val refused = mutableListOf<RefusedStatement>()
        val waiting = mutableListOf<PickedStatement>()
        val names = mutableListOf<String>()
        fun someoneElses(account: QualifiedAccount) =
            registered.any { it.bank == account.bank && it.maskedNumber.trim() == account.accountMasked && it.ownership == OwnershipStatus.EXTERNAL }
        /** Reads [file]. In the first round ([his] null) one for an account the app does not know waits: another file may say whose it is. */
        suspend fun take(file: PickedStatement, his: Set<QualifiedAccount>?) {
            val name = within { file.readName() }.orEmpty()
            suspend fun parse() = within { file.open()?.use { stream ->
                val input = stream.buffered()
                if (file.shared && !startsAsPdf(input)) StatementParseResult.Rejected(StatementRejection.SHARED_NOT_PDF) else reader.read(input, own)
            } } ?: StatementParseResult.Rejected(StatementRejection.UNREADABLE)
            var result = parse()
            // His own statement for an account the app never met: the account is added with it. It must print his name,
            // and one he said is someone else's stays refused.
            val rejected = (result as? StatementParseResult.Rejected)?.takeIf { it.reason == StatementRejection.UNOWNED_ACCOUNT }
            val named = rejected?.named?.takeIf { rejected.declared || his?.contains(it) == true || StatementLineReading.headingNamesOwner(rejected.heading, known.ownerNames) }
            if (named != null && !someoneElses(named)) {
                own += named
                result = parse()
                if (result is StatementParseResult.Accepted) added += named else own -= named
            }
            when (result) {
                is StatementParseResult.Accepted -> if (result.statement.actuals?.at?.isAfter(now().plus(CLOCKS_APART)) == true) refused += RefusedStatement(name, StatementRejection.ACTUALS_IN_FUTURE)
                    else {
                        read += result.statement.untilToday()
                        names += name
                    }
                is StatementParseResult.Rejected -> if (his == null && result.reason == StatementRejection.UNOWNED_ACCOUNT && result.named != null) waiting += file
                    else refused += RefusedStatement(name, result.reason, result.named)
            }
        }
        for (picked in files) {
            // An archive is given up whole when it takes too long; as a plain file it could not be read either.
            val inside = if (picked.shared) null else within { unpacker.unpack(picked.readName(), picked.open) }
            if (inside == null) take(picked, his = null)
            else {
                refused += inside.refused
                for (file in inside.files) take(file, his = null)
            }
        }
        // The table made for this app gives his balance in the account: that says it is his, whatever name the app knows him by.
        val his = read.flatMapTo(hashSetOf()) { it.actuals?.balances?.keys.orEmpty() }
        for (file in waiting) take(file, his)
        // Two files of figures: the newer one holds. The other is left whole and said so, not half taken.
        val newest = read.mapNotNull { it.actuals }.maxByOrNull { it.at }
        for (i in read.indices.reversed()) if (read[i].actuals.let { it != null && it != newest }) {
            refused += RefusedStatement(names[i], StatementRejection.ACTUALS_OLDER)
            added.removeAll(read[i].accounts.toSet() - read.filterIndexed { other, _ -> other != i }.flatMap { it.accounts }.toSet())
            read.removeAt(i)
            names.removeAt(i)
        }
        lateinit var plan: StatementPlan
        onSettledLedger { plan = mutex.withLock { plan(read, added) } }
        return StatementPreview(plan, refused, read)
    }

    /**
     * What another app's file answers, or null: when it takes too long, fails, or is made to fill the memory. Only that
     * file is lost. Its stream may not notice being stopped, so nobody waits for it to end.
     */
    private suspend fun <T> within(work: () -> T): T? {
        val answer = reading.async {
            try {
                Result.success(work())
            } catch (e: Exception) {
                Result.failure(e)
            } catch (e: OutOfMemoryError) {
                Result.failure(e)
            } catch (e: StackOverflowError) {
                Result.failure(e)
            }
        }
        return withTimeoutOrNull(fileTimeoutMillis) { answer.await().getOrNull() }.also { answer.cancel() }
    }

    private fun startsAsPdf(input: java.io.BufferedInputStream): Boolean {
        input.mark(PDF.length)
        val head = ByteArray(PDF.length)
        var read = 0
        while (read < head.size) read += input.read(head, read, head.size - read).takeIf { it > 0 } ?: break
        input.reset()
        return String(head, 0, read, Charsets.ISO_8859_1) == PDF
    }

    /** A statement cannot tell of days that have not come, whatever period it prints. */
    private fun ParsedBankStatement.untilToday(): ParsedBankStatement {
        val today = now().atZone(zone).toLocalDate()
        return if (coverage.periodEnd.isAfter(today) && !coverage.periodStart.isAfter(today)) copy(coverage = coverage.copy(periodEnd = today)) else this
    }

    private suspend fun plan(statements: List<ParsedBankStatement>, newAccounts: Set<QualifiedAccount>): StatementPlan {
        val from = statements.minOfOrNull { it.coverage.periodStart } ?: LocalDate.now(zone)
        val start = from.minusDays(MARGIN_DAYS)
        // An account whose bank the statement names takes all its movements with it, however old.
        val unnamed = facts.load(LocalDate.now(zone)).unnamedAccounts.keys
        val oldest = if (unnamed.isEmpty()) null else transactions.listAll().filter { it.sourceContainerId in unnamed || it.destinationContainerId in unnamed }
            .minOfOrNull { it.occurredAt }?.atZone(zone)?.toLocalDate()
        val plan = planner.plan(statements, facts.load(minOf(start, oldest ?: start)).copy(settled = settled()), newAccounts)
        val there = schedules.all()
        val said = statements.mapNotNull { it.actuals }.maxByOrNull { it.at }?.let(::notOlder)
        // An account he said is someone else's stays so, whatever a file gives for it.
        val others = said?.balances?.keys.orEmpty().filter { accounts.get(reference(key(it)))?.ownership == OwnershipStatus.EXTERNAL }.toSet()
        val actuals = said?.copy(balances = said.balances - others)?.takeIf { newAtLeastPartly(it) }
        val later = actuals?.let(::payLater).orEmpty()
        val known = there.associateBy { it.id }
        fun order(schedule: PaymentSchedule, change: PlannedOrder.Change) = PlannedOrder(schedule.name, change,
            schedule.payments.filter { it.markedPaidOn == null }.fold(Money.zero(schedule.payments.first().amount.currency)) { sum, it -> sum + it.amount })
        val orders = later.flatMap { change -> change.over.map { order(it, PlannedOrder.Change.OVER) } +
            change.put.map { order(it, if (it.id in known) PlannedOrder.Change.CHANGED else PlannedOrder.Change.NEW) } }
        return plan.copy(added = plan.added.map { row -> actuals?.let { beforeReading(row, it, statements, plan.lines) } ?: row }, orders = orders, actuals = actuals,
            newlyOwned = actuals?.balances?.keys.orEmpty().filter { accounts.get(reference(key(it)))?.ownership != OwnershipStatus.OWNED }.toSet(), installments = statements.flatMap { it.installments }.distinct().filter { wanted -> there.none { it.same(wanted) } })
    }

    /**
     * Applies [preview] against the ledger as it is now: a message that arrived since the preview is met like any other.
     * What will change is written to the journal first, so a stop at any point is either undone or finished at the next
     * start. Once it begins, leaving the page does not stop it. Fails only when nothing was changed.
     */
    suspend fun apply(preview: StatementPreview): StatementPlan {
        lateinit var plan: StatementPlan
        onSettledLedger { mutex.withLock { withContext(NonCancellable) { plan = applyNow(preview) } } }
        return plan
    }

    private suspend fun applyNow(preview: StatementPreview): StatementPlan {
        val plan = plan(preview.statements, preview.plan.accounts.filter { it.isNew }.mapTo(linkedSetOf()) { it.account })
        val links = plan.corrected.associate { it.before.id to transactions.listRawSmsIds(it.before.id) }
        val linked = plan.cardLinks.map { (card, account) -> cards.get(cardReference(key(card))).let { StoredCardLink(key(card), key(account), it?.cardType?.name, it?.cardNetwork?.name) } }
        val now = transactions.listAll().associateBy { it.id }
        val joined = plan.joins.map { it to transactions.listRawSmsIds(it.row.id) }
        val later = plan.actuals?.let(::payLater).orEmpty()
        val upload = StoredUpload(
            id = UUID.randomUUID().toString(), atEpochMillis = this.now().toEpochMilli(), state = StoredUpload.STATE_PREPARED,
            coverage = plan.accounts.map { StoredCoverage(it.account.containerId, it.coverage.periodStart.toString(), it.coverage.periodEnd.toString()) },
            settled = plan.settled, added = plan.added.map(StoredMovement::of),
            corrected = plan.corrected.map { StoredCorrection(StoredMovement.of(it.before), StoredMovement.of(it.after), links.getValue(it.before.id)) },
            joined = joined.map { (join, raws) -> StoredJoin(StoredMovement.of(join.row), raws, join.into, null) },
            replaced = plan.replaced.map(StoredMovement::of), coveredRawSmsIds = plan.covered.mapTo(linkedSetOf()) { it.rawSmsId },
            unmatched = plan.unmatched.mapNotNull { id -> now[id]?.let { id to LateMessages.content(it) } }.toMap(), ends = plan.ends.map { it.toStored() },
            // Of a statement's closing and what the bank shows, the later moment starts every figure after it.
            openings = (plan.accounts.mapNotNull(::opening) + plan.actuals?.balances.orEmpty().map { (account, amount) ->
                StoredOpening(openings.load().find { it.bankId == account.bank.id && it.maskedNumber == account.accountMasked }, opened(account, amount, requireNotNull(plan.actuals).at)) })
                .groupBy { it.after.key }.values.map { of -> of.maxBy { it.after.movementStart(zone) } },
            newAccounts = (plan.accounts.filter { it.isNew }.map { it.account } + plan.actuals?.balances?.keys.orEmpty().filter { accounts.get(reference(key(it)))?.ownership != OwnershipStatus.OWNED })
                .distinct().associate { key(it) to accounts.get(reference(key(it)))?.ownership?.name }, cardLinks = linked,
            identified = plan.identified.keys.associate { id -> id.removePrefix("account:").let { key -> key to accounts.get(reference(key))?.displayName } },
            schedules = plan.installments.map { toStored(PaymentSchedules.of(scheduleId(it), it)) },
            payLaterBefore = later.flatMap { change -> change.over + schedules.all().filter { old -> change.put.any { it.id == old.id } } }.map(::toStored),
            payLaterAfter = later.flatMap { it.put }.map(::toStored),
            loanBalances = plan.actuals?.let(::loans).orEmpty().filter { it !in loanMarks.load() }.map { StoredLoanBalance(it.bankId, it.loanType.name, it.amount?.toPlainString()) },
            prepaid = plan.actuals?.prepaid.orEmpty().map { StoredPrepaid("${it.bank.id}:${it.last4}", it.amount.currency.name, it.amount.amount.toPlainString()) },
            actualAt = plan.actuals?.at?.toEpochMilli(),
        )
        journal.update { it.copy(uploads = it.uploads + upload) }
        try {
            inTransaction {
                write(plan)
                for ((join, raws) in joined) lateMessages.join(join, raws)
            }
        } catch (e: Throwable) {
            // The ledger says whether it was written, not the error: one that came as it was saved changes nothing in it.
            if (!written(upload)) {
                journal.update { log -> log.copy(uploads = log.uploads.filterNot { it.id == upload.id }) }
                throw e
            }
        }
        finish(upload)
        return plan
    }

    private suspend fun write(plan: StatementPlan) {
        for (gone in plan.replaced) check(transactions.deleteWithoutSms(gone.id)) { "A worked-out movement could not be taken off" }
        for (correction in plan.corrected) {
            check(transactions.getById(correction.before.id) == correction.before) { "A movement changed while it was being corrected" }
            check(transactions.update(correction.after)) { "A movement could not be corrected" }
        }
        for (added in plan.added) transactions.saveWithoutSms(added)
    }

    private fun StoredUpload.marks(): List<LoanMark> = loanBalances.mapNotNull { loan -> LoanType.entries.firstOrNull { it.name == loan.type }
        ?.let { LoanMark(loan.bank, it, if (loan.amount == null) LoanMark.Kind.PAID_OFF else LoanMark.Kind.BALANCE, Instant.ofEpochMilli(requireNotNull(actualAt)), loan.amount?.let { left -> java.math.BigDecimal(left) }) } }

    /** What follows the ledger. Every step can be repeated, so a start after a stop simply runs it again. */
    private suspend fun finish(upload: StoredUpload) {
        upload.schedules.mapNotNull(::toDomain).forEach(schedules::add)
        for (gone in upload.payLaterBefore) if (upload.payLaterAfter.none { it.id == gone.id }) schedules.remove(gone.id)
        upload.payLaterAfter.mapNotNull(::toDomain).forEach(schedules::add)
        for (mark in upload.marks()) if (mark !in loanMarks.load()) loanMarks.add(mark)
        for (key in upload.identified.keys) if (accounts.get(reference(key)) != null) accounts.delete(reference(key))
        for (added in upload.newAccounts.keys) reference(added).let { account ->
            accounts.setOwnership(account, OwnershipStatus.OWNED)
        }
        for (link in upload.cardLinks) if (cards.get(cardReference(link.card))?.linkedAccount == null) cards.linkDebitToAccount(cardReference(link.card), reference(link.account))
        upload.openings.forEach { openings.save(it.after) }
        journal.update { log -> log.copy(uploads = log.uploads.map { if (it.id == upload.id) it.copy(state = StoredUpload.STATE_APPLIED) else it }) }
        followUp()
    }

    /** Screens and queues catch up by themselves later; that they did not now is no failure of what was saved. */
    private suspend fun followUp() {
        try { onChanged() } catch (_: Exception) { }
    }

    /** The statement's closing becomes the account's balance, unless a newer balance is already known. */
    private fun opening(account: AccountPlan): StoredOpening? {
        val closing = account.closing?.takeUnless { account.account.card } ?: return null
        val before = openings.load().find { it.bankId == account.account.bank.id && it.maskedNumber == account.account.accountMasked }
        if (before != null && !before.movementStart(zone).isBefore(account.closedAt)) return null
        return StoredOpening(before, AccountOpeningBalanceStore.of(account.account.bank.id, account.account.accountMasked,
            SignedMoneyAmount(closing + account.unprinted, Currency.SAR), account.closedAt.truncatedTo(ChronoUnit.MILLIS), zone))
    }

    /** The upload «undo» would take back: the last one. */
    fun last(): StoredUpload? = journal.load().uploads.lastOrNull { it.state == StoredUpload.STATE_APPLIED || it.state == StoredUpload.STATE_UNDOING }

    /**
     * Puts everything the last upload changed back as it was. What the owner changed since then stays as he left it, and
     * is counted. Null when there is nothing to take back.
     */
    suspend fun undoLast(): StatementUndo? {
        var undone: StatementUndo? = null
        onSettledLedger { mutex.withLock { withContext(NonCancellable) { undone = undoNow() } } }
        return undone
    }

    private suspend fun undoNow(): StatementUndo? {
        val upload = last() ?: return null
        mark(upload, StoredUpload.STATE_UNDOING)
        return try {
            takeBack(upload)
        } catch (e: Throwable) {
            // The ledger was not touched: the upload is as applied as it was.
            if (written(upload)) mark(upload, StoredUpload.STATE_APPLIED)
            throw e
        }
    }

    private fun mark(upload: StoredUpload, state: String) = journal.update { log -> log.copy(uploads = log.uploads.map { if (it.id == upload.id) it.copy(state = state) else it }) }

    /** Every step can be repeated, so an undo that was stopped is simply finished at the next start. */
    private suspend fun takeBack(upload: StoredUpload): StatementUndo {
        var kept = 0
        inTransaction {
            kept = 0
            for (added in upload.added) transactions.getById(added.id)?.let { row -> if (LateMessages.same(row, added)) transactions.deleteWithoutSms(added.id) else kept++ }
            // Two messages of one move part again before the move is put back as its first message told it.
            for (join in upload.joined) if (transactions.listRawSmsIds(join.into).containsAll(join.rawSmsIds)) {
                for (raw in join.rawSmsIds) check(transactions.unlinkRawSms(raw)) { "A joined message could not be parted" }
                transactions.save(join.row.toDomain(), join.rawSmsIds, listOfNotNull(join.fee?.toDomain()))
            }
            // A movement corrected twice goes back through both, the last first.
            for (correction in upload.corrected.asReversed()) transactions.getById(correction.after.id)?.let { row ->
                if (LateMessages.same(row, correction.after)) check(transactions.update(correction.before.toDomain())) { "A correction could not be taken back" }
                else if (!LateMessages.same(row, correction.before)) kept++
            }
            for (replaced in upload.replaced) if (transactions.getById(replaced.id) == null) transactions.saveWithoutSms(replaced.toDomain())
        }
        for (opening in upload.openings) if (openings.load().find { it.key == opening.after.key } == opening.after) {
            opening.before?.let(openings::save) ?: openings.remove(opening.after.bankId, opening.after.maskedNumber)
        }
        for (link in upload.cardLinks) cards.get(cardReference(link.card))?.takeIf { it.linkedAccount == reference(link.account) }?.let {
            // Only the link was the upload's; what the owner set on the card since then stays.
            cards.configure(cardReference(link.card), CardConfiguration(network = link.network?.let(CardNetwork::valueOf), type = CardType.DEBIT))
            cards.updateCardType(cardReference(link.card), link.type?.let(CardType::valueOf))
        }
        for ((key, name) in upload.identified) if (accounts.get(reference(key)) == null) {
            accounts.setOwnership(reference(key), OwnershipStatus.OWNED)
            accounts.updateDisplayName(reference(key), name)
        }
        upload.schedules.forEach { schedules.remove(it.id) }
        // An order a message changed since is newer than the list: it stays as it is.
        for (made in upload.payLaterAfter) if (upload.payLaterBefore.none { it.id == made.id } && schedules.all().firstOrNull { it.id == made.id }?.let(::toStored) == made) schedules.remove(made.id)
        for (old in upload.payLaterBefore) if (schedules.all().firstOrNull { it.id == old.id }.let { now -> now == null || upload.payLaterAfter.any { it == toStored(now) } }) toDomain(old)?.let(schedules::add)
        upload.marks().forEach(loanMarks::remove)
        // An account he has since said is someone else's stays someone else's.
        for ((added, before) in upload.newAccounts) if (accounts.get(reference(added))?.ownership == OwnershipStatus.OWNED) {
            if (before == null) accounts.delete(reference(added)) else accounts.setOwnership(reference(added), OwnershipStatus.valueOf(before))
        }
        // Last, so a step that failed is done again by the next try.
        journal.update { log -> log.copy(uploads = log.uploads.filterNot { it.id == upload.id }) }
        followUp()
        return StatementUndo(kept)
    }

    /** Whether the ledger holds what [upload] was about to write: its rows are there, and those it replaces are gone. */
    private suspend fun written(upload: StoredUpload): Boolean = when {
        upload.added.isNotEmpty() -> upload.added.any { transactions.getById(it.id) != null }
        upload.corrected.isNotEmpty() -> upload.corrected.any { transactions.getById(it.after.id)?.let { row -> LateMessages.same(row, it.after) } == true }
        upload.replaced.isNotEmpty() -> upload.replaced.none { transactions.getById(it.id) != null }
        else -> true
    }

    private suspend fun elsewhere(upload: StoredUpload): Boolean =
        if (upload.added.isNotEmpty()) upload.added.none { transactions.getById(it.id) != null }
        else upload.corrected.isNotEmpty() && upload.corrected.all { transactions.getById(it.before.id)?.let { row -> LateMessages.same(row, it.before) } != false }

    /** True when an upload was saved but not all that follows it was done; the next start finishes it. */
    fun unfinished(): Boolean = journal.load().uploads.any { it.state != StoredUpload.STATE_APPLIED }

    /**
     * At start: an upload that stopped after the ledger was written is finished; one that stopped before it is dropped.
     * So is one whose rows are all gone: the ledger here is not the one it was applied to (an older one was put back).
     */
    suspend fun recover() = mutex.withLock {
        for (upload in journal.load().uploads) {
            if (upload.state == StoredUpload.STATE_UNDOING) {
                takeBack(upload)
                continue
            }
            val prepared = upload.state == StoredUpload.STATE_PREPARED
            if (if (prepared) !written(upload) else elsewhere(upload)) journal.update { log -> log.copy(uploads = log.uploads.filterNot { it.id == upload.id }) }
            else if (prepared) finish(upload)
        }
    }

    // region what the rest of the app asks

    fun settled(): Map<String, String> = journal.applied().fold(emptyMap()) { all, upload -> all + upload.settled }

    private var heldIn: StoredStatements? = null
    private var held: Set<String> = emptySet()

    /** Messages behind a movement the bank's statement corrected: reading or matching them again must not undo it. */
    fun holds(rawSmsId: String): Boolean = rawSmsId in heldRawSmsIds()

    /** An upload being written holds its messages already: whatever reads the ledger meanwhile must leave them too. */
    fun heldRawSmsIds(): Set<String> = journal.load().let { log ->
        synchronized(this) {
            if (heldIn !== log) {
                held = log.uploads.flatMapTo(hashSetOf()) { upload -> upload.corrected.flatMap { it.rawSmsIds } + upload.joined.flatMap { it.rawSmsIds } }
                heldIn = log
            }
            held
        }
    }

    /** Rows that came from uploaded statements. */
    fun addedIds(): Set<String> = journal.applied().flatMapTo(hashSetOf()) { upload -> upload.added.map { it.id } }

    fun coveredRawSmsIds(): Set<String> = journal.applied().flatMapTo(hashSetOf()) { it.coveredRawSmsIds }

    /** True when a statement already said everything that moved on [containerId] that day. */
    fun covers(containerId: String, at: Instant): Boolean = at.atZone(zone).toLocalDate().let { day ->
        journal.applied().any { upload -> upload.coverage.any { it.containerId == containerId && day >= LocalDate.parse(it.start) && day <= LocalDate.parse(it.end) } }
    }

    // endregion

    /** Gives messages that came after a statement the lines they are about ([LateMessages]). Returns how many met. */
    suspend fun meetLateMessages(): Int = mutex.withLock { lateMessages.meet(MARGIN_DAYS) }

    /**
     * Rows an older version wrote under the wrong kind, told by the wording kept with them: a salary as money returned
     * when the employer's name read like a biller's, and cash from his own card, or a financing paid out to him, as income.
     * The upload remembers them as they are now, so taking it back still removes them. Returns how many.
     */
    suspend fun correctKinds(takenBack: Int = 0): Int = mutex.withLock {
        var count = 0
        for (upload in journal.applied()) for (added in upload.added) {
            val (right, kind) = righted(added, upload.ends.any { it.movement == added.id && it.kind == StatementLineKind.SALARY.name }, takenBack) ?: continue
            val row = transactions.getById(added.id) ?: continue
            // A row the owner gave another type or name is his.
            if (!LateMessages.same(row, right) && !(LateMessages.same(row, added) &&
                    transactions.update(row.copy(type = FinancialTransactionType.valueOf(right.type), categoryId = right.category)))) continue
            journal.update { log -> log.copy(uploads = log.uploads.map { stored -> if (stored.id != upload.id) stored else stored.copy(
                added = stored.added.map { if (it.id == added.id) right else it },
                ends = stored.ends.map { if (kind != null && it.movement == added.id) it.copy(kind = kind.name) else it }) }) }
            count++
        }
        count
    }

    /**
     * What this version writes for a line an older one read otherwise, and the line's kind where that changed too. A correction
     * that was in the update he went back from ([takenBack]) is not made again.
     */
    private fun righted(added: StoredMovement, salary: Boolean, takenBack: Int): Pair<StoredMovement, StatementLineKind?>? = when {
        added.destination?.startsWith("account:") != true || added.source != null -> null
        takenBack < KINDS_SINCE && added.type == FinancialTransactionType.REFUND.name && StatementLineReading.namesSalary(added.merchant) ->
            added.copy(type = FinancialTransactionType.INCOME.name) to StatementLineKind.SALARY
        takenBack < KINDS_SINCE && added.type == FinancialTransactionType.INCOME.name && StatementLineReading.fromHisCard(added.merchant) ->
            added.copy(type = FinancialTransactionType.SELF_TRANSFER.name) to StatementLineKind.CASH_DEPOSIT
        // What a finance company sent is the financing itself; its line stays the transfer it was worded as.
        takenBack < LENDERS_SINCE && (added.type == FinancialTransactionType.EXTERNAL_TRANSFER_IN.name || added.type == FinancialTransactionType.INCOME.name) && !salary &&
            (added.counterparty ?: added.merchant).let { FinanceCompanyPolicy.isLender(it) && !StatementLineReading.namesSalary(it) } ->
            added.copy(type = FinancialTransactionType.ADJUSTMENT.name, category = FinanceCompanyPolicy.FUNDED) to null
        else -> null
    }

    /** What is already here from a later moment than [actuals] stays: an old file is no news. */
    private fun notOlder(actuals: StatementActuals): StatementActuals {
        val starts = openings.load().associate { "${it.bankId}:${it.maskedNumber}" to it.movementStart(zone) }
        val marks = loanMarks.load().filter { it.kind == LoanMark.Kind.BALANCE || it.kind == LoanMark.Kind.PAID_OFF }
        fun newer(loan: Pair<Bank, String>) = marks.any { it.bankId == loan.first.id && it.loanType.name == loan.second && it.at.isAfter(actuals.at) }
        val listed = journal.applied().none { (it.actualAt ?: 0) > actuals.at.toEpochMilli() }
        return actuals.copy(balances = actuals.balances.filterKeys { account -> starts[key(account)]?.isAfter(actuals.at.plusMillis(1)) != true },
            loans = actuals.loans.filterKeys { !newer(it) }, closedLoans = actuals.closedLoans.filterNot(::newer).toSet(),
            payLater = if (listed) actuals.payLater else emptyMap(), prepaid = if (listed) actuals.prepaid else emptyList())
    }

    /**
     * A line with no time stands at noon. On the very day the balance was read, in a statement made before that, it is
     * already in the balance, whatever the hour of the reading.
     */
    private fun beforeReading(row: FinancialTransaction, actuals: StatementActuals, statements: List<ParsedBankStatement>, lines: List<StatementLine>): FinancialTransaction {
        val line = lines.firstOrNull { it.id == row.id }?.takeIf { it.entry.bookedAtTime == null && it.account in actuals.balances } ?: return row
        val day = actuals.at.atZone(zone).toLocalDate()
        val madeLater = statements.filter { line.account in it.accounts && !line.date.isBefore(it.coverage.periodStart) && !line.date.isAfter(it.coverage.periodEnd) }
            .any { it.madeAt?.isAfter(actuals.at) == true }
        return if (line.date != day || madeLater || !row.occurredAt.isAfter(actuals.at)) row else row.copy(occurredAt = actuals.at.truncatedTo(ChronoUnit.MILLIS))
    }

    private fun payLater(actuals: StatementActuals): List<PayLaterChange> = actuals.payLater.map { (service, orders) ->
        PayLaterList.compare(PaymentScheduleOrigin.valueOf(service), orders, schedules.all(), actuals.at.atZone(zone).toLocalDate()) }

    private fun newAtLeastPartly(actuals: StatementActuals): Boolean {
        val stored = openings.load()
        return actuals.balances.any { (account, amount) -> opened(account, amount, actuals.at) !in stored } ||
            loans(actuals).any { it !in loanMarks.load() } || payLater(actuals).any { it.put.isNotEmpty() || it.over.isNotEmpty() } ||
            actuals.prepaid.isNotEmpty() && journal.applied().none { it.actualAt == actuals.at.toEpochMilli() }
    }

    private fun opened(account: QualifiedAccount, amount: java.math.BigDecimal, at: Instant) =
        AccountOpeningBalanceStore.of(account.bank.id, account.accountMasked, SignedMoneyAmount(amount, Currency.SAR), at.truncatedTo(ChronoUnit.MILLIS), zone)

    private fun loans(actuals: StatementActuals): List<LoanMark> = actuals.loans.mapNotNull { (loan, amount) ->
        LoanType.entries.firstOrNull { it.name == loan.second }?.let { LoanMark(loan.first.id, it, LoanMark.Kind.BALANCE, actuals.at.truncatedTo(ChronoUnit.MILLIS), amount) } } +
        actuals.closedLoans.mapNotNull { (bank, type) -> LoanType.entries.firstOrNull { it.name == type }?.let { LoanMark(bank.id, it, LoanMark.Kind.PAID_OFF, actuals.at.truncatedTo(ChronoUnit.MILLIS)) } }

    /** Money on prepaid cards as the owner last gave it: his, and never part of the cash in his accounts. */
    fun prepaid(): List<ActualPrepaid> = journal.applied().filter { it.prepaid.isNotEmpty() }.maxByOrNull { it.actualAt ?: 0 }?.let { upload -> upload.prepaid.map {
        ActualPrepaid(Bank.fromId(it.card.substringBefore(':')), it.card.substringAfter(':'), Money.of(it.amount, Currency.valueOf(it.currency)), upload.actualAt?.let(Instant::ofEpochMilli)) } }.orEmpty()

    /** The same in every later upload of the same file. */
    private fun scheduleId(of: StatementInstallments): String = SCHEDULE_PREFIX +
        java.util.UUID.nameUUIDFromBytes(listOf(key(of.account), of.firstDue, of.amounts.size, of.name).joinToString("|").toByteArray())

    private fun PaymentSchedule.same(of: StatementInstallments) = id == scheduleId(of) ||
        accountKey == key(of.account) && payments.map { it.amount } == of.amounts && payments.firstOrNull()?.dueDate == of.firstDue

    private fun key(account: QualifiedAccount) = "${account.bank.id}:${account.accountMasked}"
    private fun cardReference(key: String) = CardReference(Bank.fromId(key.substringBefore(':')), key.substringAfter(':'))
    private fun reference(key: String) = AccountReference(Bank.fromId(key.substringBefore(':')), key.substringAfter(':'))

    internal companion object {
        /** The update whose automatic changes first held each correction of [correctKinds]. */
        private const val KINDS_SINCE = 1
        const val LENDERS_SINCE = 3
        private const val MARGIN_DAYS = 10L
        private const val SCHEDULE_PREFIX = "statement:"
        private const val PDF = "%PDF-"
        /** A phone's clock may be this far behind the one that wrote the file. */
        private val CLOCKS_APART: java.time.Duration = java.time.Duration.ofMinutes(5)
    }
}
