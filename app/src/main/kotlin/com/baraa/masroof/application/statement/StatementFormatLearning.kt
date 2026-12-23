package com.baraa.masroof.application.statement

import com.baraa.masroof.application.patterns.MessagePatternsWorkflow
import com.baraa.masroof.application.patterns.PatternBinding
import com.baraa.masroof.application.patterns.PatternOperation
import com.baraa.masroof.application.patterns.PatternText
import com.baraa.masroof.application.patterns.PendingPatternStatus
import com.baraa.masroof.application.patterns.opensMessage
import com.baraa.masroof.domain.model.RawSms
import com.baraa.masroof.domain.repository.RawSmsRepository
import com.baraa.masroof.domain.repository.ReviewRepository
import kotlinx.coroutines.CancellationException
import java.math.BigDecimal
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import kotlin.math.abs

/**
 * Teaches the app a message format it could not read, from the statement line the message is about.
 *
 * Only a sure pair teaches: one waiting message of the bank names the line's amount near its day, no other line has
 * that amount around then, and no other waiting message names it. The format is saved the way the owner teaches one by
 * hand, and stays unused until the usual automatic approval reads every waiting message of its kind with it.
 */
class StatementFormatLearning(
    private val patterns: MessagePatternsWorkflow,
    private val reviews: ReviewRepository,
    private val rawMessages: RawSmsRepository,
    private val zone: ZoneId = ZoneId.systemDefault(),
) {
    /** How many formats were taught from [lines], the lines no message had told of. */
    suspend fun learn(lines: List<StatementLine>): Int {
        var taught = 0
        for ((bankId, ofBank) in lines.groupBy { it.account.bank.id }) {
            try {
                taught += learnBank(bankId, ofBank)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Learning is an extra: a format that cannot be taught leaves its messages as they are.
            }
        }
        return taught
    }

    private suspend fun learnBank(bankId: String, lines: List<StatementLine>): Int {
        val configuration = patterns.load()
        val bank = configuration.banks.singleOrNull { it.bankId == bankId } ?: return 0
        val unread = patterns.previewPending(bankId, configuration.generation).rows.filter { it.status == PendingPatternStatus.NO_MATCH }
        val messages = unread.mapNotNull { row -> reviews.getById(row.reviewId)?.let { rawMessages.getById(it.rawSmsId) } }.filter { it.sender in bank.senders }
        val amounts = messages.associateWith { message -> patterns.candidates(message.body).filter { it.kind == MONEY } }
        fun near(line: StatementLine, message: RawSms) = abs(ChronoUnit.DAYS.between(line.date, message.receivedAt.atZone(zone).toLocalDate())) <= NEAR_DAYS
        fun names(line: StatementLine, message: RawSms) = near(line, message) && amounts.getValue(message).any { value(it)?.compareTo(line.signed.abs()) == 0 }
        var taught = 0
        for (line in lines) {
            val operation = operation(line) ?: continue
            val message = messages.filter { names(line, it) }.singleOrNull() ?: continue
            if (lines.count { names(it, message) } != 1) continue
            // One that says the operation did not happen teaches nothing, whatever amount it names.
            if (NOT_DONE.containsMatchIn(StatementLineReading.fold(message.body))) continue
            // The amount written once: written twice, the format would not know which of the two to read.
            val amount = amounts.getValue(message).filter { value(it)?.compareTo(line.signed.abs()) == 0 }.singleOrNull()?.takeUnless { opensMessage(message.body, it.start) } ?: continue
            val current = patterns.load()
            // An earlier line may have taught this very format.
            if (patterns.previewPending(bankId, current.generation).rows.none { row -> row.status == PendingPatternStatus.NO_MATCH && reviews.getById(row.reviewId)?.rawSmsId == message.id }) continue
            val bindings = listOfNotNull(PatternBinding("amount", amount.start, amount.end), card(line, message, operation), time(message, operation))
            val preview = patterns.teach(current.generation, bankId, message.sender, operation, message.body, bindings)
            val saved = patterns.saveTeaching(preview)
            patterns.setEnabled(saved.generation, bankId, preview.patternId, true)
            taught++
        }
        return taught
    }

    private suspend fun card(line: StatementLine, message: RawSms, operation: PatternOperation): PatternBinding? {
        if ("card" !in operation.fields) return null
        val digits = Regex("(?<!\\d)" + Regex.escape(line.account.accountMasked.takeLast(4)) + "(?!\\d)")
        val at = digits.findAll(message.body).singleOrNull()?.takeIf { line.account.card } ?: return null
        return PatternBinding("card", at.range.first, at.range.last + 1).takeUnless { opensMessage(message.body, it.start) }
    }

    private suspend fun time(message: RawSms, operation: PatternOperation): PatternBinding? = patterns.candidates(message.body)
        .filter { it.kind == DATE_TIME && !opensMessage(message.body, it.start) }.singleOrNull()?.takeIf { "occurred_at" in operation.fields }
        ?.let { PatternBinding("occurred_at", it.start, it.end) }

    private fun value(text: PatternText): BigDecimal? = Regex("\\d[\\d,]*(?:\\.\\d+)?").find(text.text)?.value?.replace(",", "")?.toBigDecimalOrNull()

    private fun operation(line: StatementLine): PatternOperation? {
        val out = line.signed.signum() < 0
        return when (line.kind) {
            StatementLineKind.PURCHASE -> PatternOperation.PURCHASE.takeIf { line.account.card }
            StatementLineKind.TRANSFER -> if (out) PatternOperation.TRANSFER_OUT else PatternOperation.TRANSFER_IN
            StatementLineKind.FEE -> PatternOperation.FEE.takeIf { out }
            StatementLineKind.BILL -> PatternOperation.BILL_PAYMENT.takeIf { out }
            StatementLineKind.CARD_PAYMENT -> PatternOperation.CARD_PAYMENT.takeIf { out }
            StatementLineKind.CASH_WITHDRAWAL -> PatternOperation.WITHDRAWAL.takeIf { out }
            StatementLineKind.LOAN -> PatternOperation.FINANCING_INSTALLMENT.takeIf { out }
            StatementLineKind.REFUND -> PatternOperation.REFUND.takeIf { line.account.card && !out }
            else -> null
        }
    }

    private companion object {
        const val NEAR_DAYS = 1
        val NOT_DONE = Regex("مرفوض|رفض|لم تتم|لم يتم|لم تنفذ|ما تمت|غير ناجح|فشل|تعذر|ملغ|الغاء|declin|reject|fail|cancel|unsuccess|insufficient|not completed|otp|رمز")
        const val MONEY = "MONEY"
        const val DATE_TIME = "DATE_TIME"
    }
}
