package com.baraa.masroof.application.patterns

import com.baraa.masroof.data.autoreview.AutoDecisionRecord
import com.baraa.masroof.data.autoreview.AutoDecisionStore
import com.baraa.masroof.data.patterns.MessagePatternStore
import com.baraa.masroof.data.room.DatabaseAccessGate
import com.baraa.masroof.engine.bank.patterns.SavedMessagePattern
import com.baraa.masroof.engine.bank.patterns.unmaskedReference
import com.baraa.masroof.parsing.normalizer.MessageNormalizer
import kotlinx.coroutines.CancellationException
import java.time.Instant
import java.util.UUID

/** Why a pattern with waiting messages still needs the user after an automatic pass. */
enum class PatternStillAsksReason {
    /** The bank has no owned account yet, or more than one: the app cannot pick where the money went. */
    ACCOUNT_CHOICE,
    /** A waiting message names a card the user does not own. */
    CARD_NOT_OWNED,
    /** One of its waiting messages does not read completely (amount, time or currency). */
    INCONSISTENT_READING,
    /** The user un-approved it once; it is never approved automatically again. */
    BLOCKED_BY_YOU,
}

data class PatternStillAsks(val bankId: String, val patternId: String, val label: String,
    val reason: PatternStillAsksReason, val reviewIds: Set<String>) {
    val waiting: Int get() = reviewIds.size
}

data class AutoPatternApprovalReport(val approved: List<AutoDecisionRecord>, val stillAsks: List<PatternStillAsks>)

/**
 * Approves a known message format by itself when nothing about it is a guess: the bank has exactly one owned
 * account, any card a message names is owned, and every waiting message of that format reads completely through
 * the same approval checks the user's own approval runs. Approval then posts through the existing pending pipeline,
 * so the usual duplicate guards apply. A built-in rule is touched for one thing only: when its waiting messages name
 * the paying account by digits that a single owned account ends with, that account is linked to it. And a bank with one
 * account, his, is set up with it: his bank's short messages name none, and there was never another answer to ask him for.
 */
class AutoPatternApproval(
    private val store: MessagePatternStore,
    private val gate: DatabaseAccessGate,
    private val pending: PendingPatternsWorkflow,
    private val approval: PatternApprovalWorkflow,
    private val decisions: AutoDecisionStore,
    private val now: () -> Instant = Instant::now,
    /** False once the owner went back to his ledger from before the update: what it decided for a bank is not decided again. */
    private val mayDecideForBanks: () -> Boolean = { true },
    /** The rules changed under a refresh that was already scheduled for them: it is asked for again. */
    private val onRulesChanged: () -> Unit = {},
) {
    suspend fun run(): AutoPatternApprovalReport {
        val approved = mutableListOf<AutoDecisionRecord>()
        val stillAsks = mutableListOf<PatternStillAsks>()
        val configuration = gate.withAccess { store.load() }
        for (bank in configuration.banks) {
            setUpOnlyAccount(bank.bankId)?.let { approved += it }
            val candidates = bank.currentPatterns.filter(::awaitsApproval).associateBy { it.id }
            val unlinked = bank.currentPatterns.filter(PatternApprovalWorkflow::readsAnUnlinkedReference).associateBy { it.id }
            if (candidates.isEmpty() && unlinked.isEmpty()) continue
            val generation = gate.withAccess { store.load() }.generation
            val report = try { pending.preview(bank.bankId, generation) } catch (e: CancellationException) { throw e }
                catch (_: Exception) { continue }
            if (report.rows.any { row -> row.status == PendingPatternStatus.INCOMPLETE && row.matches.any { it.patternId in unlinked } }) {
                approved += linkOwnReferences(bank.bankId)
            }
            val waiting = report.rows.filter { it.status == PendingPatternStatus.MATCHED }
                .groupBy { it.matches.single().patternId }.filterKeys { it in candidates }
            for ((patternId, rows) in waiting) {
                val pattern = candidates.getValue(patternId)
                val reviewIds = rows.mapTo(hashSetOf()) { it.reviewId }
                if ("${bank.bankId}|$patternId" in decisions.load().blockedPatterns) {
                    stillAsks += PatternStillAsks(bank.bankId, patternId, pattern.label, PatternStillAsksReason.BLOCKED_BY_YOU, reviewIds)
                    continue
                }
                // Every waiting message, not only the approval examples, must name a card the user owns.
                val owned = approval.cards(bank.bankId).mapTo(hashSetOf()) { it.last4 }
                if (rows.any { row -> row.matches.single().fields["card"]?.let { cardSuffix(it.text) !in owned } == true }) {
                    stillAsks += PatternStillAsks(bank.bankId, patternId, pattern.label, PatternStillAsksReason.CARD_NOT_OWNED, reviewIds)
                    continue
                }
                when (val outcome = try { approve(bank.bankId, pattern) } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { Outcome.Asks(PatternStillAsksReason.INCONSISTENT_READING) }) {
                    is Outcome.Approved -> approved += outcome.record
                    is Outcome.Asks -> stillAsks += PatternStillAsks(bank.bankId, patternId, pattern.label, outcome.reason, reviewIds)
                }
            }
        }
        return AutoPatternApprovalReport(approved, stillAsks)
    }

    /** The decision is written first: a stop in the middle leaves it in the log, and the next pass finishes it. */
    private suspend fun setUpOnlyAccount(bankId: String): AutoDecisionRecord? {
        val made = decisions.load().records.lastOrNull { it.bankId == bankId && it.reason == AutoDecisionRecord.REASON_ONLY_ACCOUNT &&
            it.undoneAtEpochMillis == null && it.settledAtEpochMillis == null }
        if (made?.accountLast4 != null && !approval.isOnlyAccount(bankId, made.accountLast4)) {
            // Another account is known now: which one a message is about is no longer something the app can say.
            approval.clearOnlyAccount(bankId, made.accountLast4)
            change(made.id) { it.copy(settledAtEpochMillis = now().toEpochMilli(), unfinished = false) }
            return null
        }
        if (made != null && !made.unfinished) return null
        val account = approval.onlyAccountToSetUp(bankId)
        val record = made ?: run {
            if (account == null || !mayDecideForBanks() || "$bankId|$ACCOUNT_SETUP" in decisions.load().blockedPatterns) return null
            AutoDecisionRecord(id = UUID.randomUUID().toString(), kind = AutoDecisionRecord.KIND_PATTERN_APPROVED,
                atEpochMillis = now().toEpochMilli(), bankId = bankId, reason = AutoDecisionRecord.REASON_ONLY_ACCOUNT,
                patternId = ACCOUNT_SETUP, accountLast4 = account.last4, unfinished = true).also { new -> decisions.update { it.copy(records = it.records + new) } }
        }
        try {
            if (account != null) approval.setUpOnlyAccount(bankId, account).also { onRulesChanged() }
        } catch (e: CancellationException) { throw e } catch (_: Exception) {
            decisions.update { log -> log.copy(records = log.records.filterNot { it.id == record.id }) }
            return null
        }
        val applied = pending.apply(bankId, gate.withAccess { store.load() }.generation)
        val done = record.copy(messageCount = applied.processed, postedCount = applied.posted, unfinished = false)
        change(record.id) { done }
        return done
    }

    private fun change(id: String, to: (AutoDecisionRecord) -> AutoDecisionRecord) {
        decisions.update { log -> log.copy(records = log.records.map { if (it.id == id) to(it) else it }) }
    }

    /**
     * Links a built-in rule to the owner's account its messages name. Only when they name one account: messages that
     * fit two different accounts are a choice, and it stays the user's.
     */
    private suspend fun linkOwnReferences(bankId: String): List<AutoDecisionRecord> {
        val made = mutableListOf<AutoDecisionRecord>()
        val blocked = decisions.load().blockedPatterns
        for ((patternId, options) in approval.referenceLinkSuggestions(bankId).groupBy { it.patternId }) {
            val link = options.singleOrNull() ?: continue
            if ("$bankId|$patternId" in blocked) continue
            try { approval.linkReference(bankId, link) } catch (e: CancellationException) { throw e } catch (_: Exception) { continue }
            val saved = gate.withAccess { store.load() }
            val pattern = saved.banks.single { it.bankId == bankId }.currentPatterns.single { it.id == patternId }
            // Logged before posting, like an approval, so it is always visible and undoable.
            val record = AutoDecisionRecord(
                id = UUID.randomUUID().toString(), kind = AutoDecisionRecord.KIND_PATTERN_APPROVED,
                atEpochMillis = now().toEpochMilli(), bankId = bankId, reason = AutoDecisionRecord.REASON_OWN_REFERENCE,
                patternId = patternId, patternLabel = pattern.label, patternRevision = pattern.revision, accountLast4 = link.account.last4,
            )
            decisions.update { it.copy(records = it.records + record) }
            val applied = pending.apply(bankId, saved.generation, patternId = patternId)
            val done = record.copy(messageCount = applied.processed, postedCount = applied.posted)
            decisions.update { log -> log.copy(records = log.records.map { if (it.id == record.id) done else it }) }
            made += done
        }
        return made
    }

    /** Puts an automatically approved pattern back to waiting, and never approves it by itself again. */
    suspend fun undo(record: AutoDecisionRecord): Boolean {
        val bankId = record.bankId ?: return false
        val patternId = record.patternId ?: return false
        val reverted = if (record.reason == AutoDecisionRecord.REASON_OWN_REFERENCE) {
            record.patternRevision != null && approval.unlinkReference(bankId, patternId, record.patternRevision)
        } else if (record.reason == AutoDecisionRecord.REASON_ONLY_ACCOUNT) {
            record.accountLast4 != null && (approval.clearOnlyAccount(bankId, record.accountLast4) || record.unfinished)
        } else gate.withExclusiveAccess {
            val current = store.load()
            val bank = current.banks.singleOrNull { it.bankId == bankId } ?: return@withExclusiveAccess false
            val pattern = bank.currentPatterns.singleOrNull { it.id == patternId } ?: return@withExclusiveAccess false
            // An edit or approval by the user after the automatic one is theirs; undo never overrides it.
            if (pattern.revision != record.patternRevision || pattern.factContract == null) return@withExclusiveAccess false
            store.saveBank(current.generation, bank.copy(patterns = listOf(
                pattern.copy(revision = Math.addExact(pattern.revision, 1), factContract = null))))
            true
        }
        if (reverted) decisions.update { it.copy(blockedPatterns = it.blockedPatterns + "$bankId|$patternId") }
        return reverted
    }

    private sealed interface Outcome {
        data class Approved(val record: AutoDecisionRecord) : Outcome
        data class Asks(val reason: PatternStillAsksReason) : Outcome
    }

    private suspend fun approve(bankId: String, pattern: SavedMessagePattern): Outcome {
        val operation = PatternOperation.entries.first { it.name == pattern.label }
        // A purchase or refund belongs to its card; linking a funding account would read a credit purchase as an account debit.
        val cardOnly = operation in setOf(PatternOperation.PURCHASE, PatternOperation.REFUND)
        val readsCard = pattern.parts.any { it is com.baraa.masroof.engine.bank.patterns.FieldSlot && it.field == "card" && !it.ignored }
        if (cardOnly && !readsCard) return Outcome.Asks(PatternStillAsksReason.CARD_NOT_OWNED)
        // Cash taken or a wallet filled from a card may be a credit card; the account guess would shrink cash wrongly.
        if (readsCard && operation in setOf(PatternOperation.WITHDRAWAL, PatternOperation.CARD_TOP_UP)) {
            return Outcome.Asks(PatternStillAsksReason.ACCOUNT_CHOICE)
        }
        val account = if (cardOnly) null
            else approval.accounts(bankId).singleOrNull() ?: return Outcome.Asks(PatternStillAsksReason.ACCOUNT_CHOICE)
        val cards = approval.cards(bankId)
        val generation = gate.withAccess { store.load() }.generation
        val examples = pending.approvalExamples(bankId, generation, pattern.id)
        if (examples.isEmpty()) return Outcome.Asks(PatternStillAsksReason.INCONSISTENT_READING)
        // A reference the format reads (STC's "Acc:876") names the other side, as the user marks it when approving by hand.
        // When its digits could be the linked account itself, the app cannot tell the sides apart and asks.
        val slots = pattern.parts.filterIsInstance<com.baraa.masroof.engine.bank.patterns.FieldSlot>().filter { !it.ignored }
        // The other side's bank name and a top-up's funding reference are context too, kept as seen and never an account.
        val references = slots.filter { it.field in CONTEXT_FIELDS }.mapTo(linkedSetOf()) { it.field }
        // A format that names the user's own side («حساب ***123») is linked by that field, as the user links it by hand.
        // Only when its visible digits end the one owned account's number; any other digits mean another account.
        val ownField = (if (operation in setOf(PatternOperation.TRANSFER_IN, PatternOperation.REFUND)) "destination_account" else "source_account")
            .takeIf { field -> account != null && slots.any { it.field == field } }
        // An amount the bank writes without a currency is in the currency the user confirmed for this bank's account.
        val confirmedCurrency = account?.let { owned -> gate.withAccess { store.load() }.banks.singleOrNull { it.bankId == bankId }
            ?.currentPatterns?.mapNotNull { rule -> rule.factContract?.takeIf { contract ->
                contract.accountBindings.any { it.last4 == owned.last4 } }?.currency }?.distinct()?.singleOrNull() }
        var currency: com.baraa.masroof.finance.value.Currency? = null
        var previews = emptyList<PatternFinancialPreview>()
        // Read again from the start once the currency is decided, so every example and the saved contract agree.
        for (pass in 0..1) { val start = currency
        previews = examples.map { example ->
            val reference = example.fields["account_reference"]?.text?.filter(Char::isDigit)
            // Four digits that are the linked account's own name it outright: the money is on that account either way.
            if (account != null && !reference.isNullOrEmpty() && reference.length < 4 && account.last4.endsWith(reference)) {
                return Outcome.Asks(PatternStillAsksReason.ACCOUNT_CHOICE)
            }
            if (ownField != null) {
                val own = example.fields[ownField]?.text?.filter(Char::isDigit)
                if (own.isNullOrEmpty() || !account!!.last4.endsWith(own.takeLast(4))) return Outcome.Asks(PatternStillAsksReason.ACCOUNT_CHOICE)
            }
            val cardId = example.fields["card"]?.text?.let { text ->
                cards.singleOrNull { it.last4 == cardSuffix(text) }?.id ?: return Outcome.Asks(PatternStillAsksReason.CARD_NOT_OWNED)
            }
            suspend fun read() = approval.preview(generation, bankId, pattern.id, operation, account?.id, example.body, ownField, references, currency, cardId)
            val preview = try {
                try { read() } catch (e: PatternApprovalException) {
                    if (e.problem != PatternApprovalProblem.CURRENCY_REQUIRED || currency != null || confirmedCurrency == null) throw e
                    currency = confirmedCurrency
                    read()
                }
            } catch (e: CancellationException) { throw e } catch (_: Exception) {
                return Outcome.Asks(PatternStillAsksReason.INCONSISTENT_READING)
            }
            if (preview.amount.amount.signum() <= 0) return Outcome.Asks(PatternStillAsksReason.INCONSISTENT_READING)
            // A message that names its own account must name the one being linked; never post into a guessed account.
            if (account != null && preview.accountLast4 != null && preview.accountLast4 != account.last4) {
                return Outcome.Asks(PatternStillAsksReason.ACCOUNT_CHOICE)
            }
            preview
        }
        if (currency == start) break }
        val saved = approval.save(previews.first())
        val revision = saved.banks.single { it.bankId == bankId }.currentPatterns.single { it.id == pattern.id }.revision
        // Logged right after saving, before posting: an approval is always visible and undoable even if posting stops.
        val record = AutoDecisionRecord(
            id = UUID.randomUUID().toString(), kind = AutoDecisionRecord.KIND_PATTERN_APPROVED,
            atEpochMillis = now().toEpochMilli(), bankId = bankId, reason = AutoDecisionRecord.REASON_KNOWN_FORMAT,
            patternId = pattern.id, patternLabel = pattern.label, patternRevision = revision, accountLast4 = account?.last4,
        )
        decisions.update { it.copy(records = it.records + record) }
        val applied = pending.apply(bankId, saved.generation, patternId = pattern.id)
        val done = record.copy(messageCount = applied.processed, postedCount = applied.posted)
        decisions.update { log -> log.copy(records = log.records.map { if (it.id == record.id) done else it }) }
        return Outcome.Approved(done)
    }

    private fun cardSuffix(text: String): String = unmaskedReference(MessageNormalizer().normalize(text).comparisonBody)

    companion object {
        /** Stands in for a pattern id: the decision is about every rule of the bank. */
        private const val ACCOUNT_SETUP = "account-setup"
        private val CONTEXT_FIELDS = setOf("account_reference", "counterparty_bank", "funding_reference")

        /** A taught or bundled format with no approval yet. Built-in role rules always carry their own contract. */
        fun awaitsApproval(pattern: SavedMessagePattern): Boolean = pattern.enabled && pattern.roleProfile == null &&
            pattern.factContract == null && PatternOperation.entries.any { it.name == pattern.label }
    }
}
