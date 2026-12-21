package com.baraa.masroof.application.review.auto

import com.baraa.masroof.application.review.IngestionReviewService
import com.baraa.masroof.application.review.UnconfirmedOtpFinder
import com.baraa.masroof.core.money.Currency
import com.baraa.masroof.core.money.Money
import com.baraa.masroof.core.text.ArabicTextFolding
import com.baraa.masroof.domain.model.ExplicitBankSelection
import com.baraa.masroof.domain.model.MessageFamily
import com.baraa.masroof.parsing.normalizer.MessageNormalizer
import java.math.BigDecimal

/** Why a waiting message no longer asks the user. Stored by name in the decision log. */
enum class QuietReason {
    /** Unreadable message with no amount at all: a notice, an offer, a security message. */
    NO_AMOUNT,
    /** It names an amount but no movement words (limits, offers, points). */
    NO_MOVEMENT_WORDS,
    /** Declined, failed or cancelled: no money moved. */
    NOT_EXECUTED,
    /** A movement below [AutoReviewPolicy.LARGE_SAR] that could not be read completely. */
    SMALL_UNREADABLE,
    /** A one-time code for a small operation whose bank message never came. */
    SMALL_CODE_WITHOUT_MESSAGE,
    /** The user set aside a message with the same structure from the same sender before. */
    YOU_IGNORED_SIMILAR,
}

/** Why a waiting message still asks the user. */
enum class AskReason {
    /** Large amount and the app cannot tell spending from a transfer between own accounts. */
    LARGE_AMOUNT,
    /** The message is a known movement type but no amount can be read. */
    MOVEMENT_WITHOUT_AMOUNT,
    /** The user counted a message with the same structure before; never hide its siblings. */
    YOU_COUNTED_SIMILAR,
    /** The user undid an automatic decision for this message or structure. */
    YOU_ASKED_TO_SEE,
}

sealed interface AutoReviewDecision {
    data class Quiet(val reason: QuietReason, val amount: Money?, val bankId: String? = null) : AutoReviewDecision
    data class Ask(val reason: AskReason) : AutoReviewDecision
    /** Not a reading question (ownership, pairing, bank choice, retries): left exactly as it is. */
    data object NotMine : AutoReviewDecision
}

/** Everything the policy may look at for one waiting message. Built outside; the policy never reads storage. */
data class WaitingMessage(
    val reasons: List<String>,
    val family: MessageFamily?,
    val amount: Money?,
    val body: String,
    /** The same sender's message structure was explicitly counted (financial) by the user. */
    val countedSimilar: Boolean = false,
    /** The same sender's message structure was explicitly set aside by the user. */
    val ignoredSimilar: Boolean = false,
    /** The user undid an automatic decision for this message or its structure. */
    val askAgain: Boolean = false,
)

/**
 * Decides which waiting messages need the user. Asks only when no amount can be read for a known movement,
 * or when the amount is large and the app cannot tell what it was. Everything else is set aside quietly and
 * written to the decision log, where it can be undone. Setting aside never posts, deletes or resolves anything:
 * the message stays in the queue, so a later rule that reads it still posts it once.
 */
object AutoReviewPolicy {
    /**
     * 2,000 SAR: above the 98th percentile of one person's card purchases and about an eighth of a typical
     * month's spending, so one wrong guess at this size would visibly change a month. Smaller items are not
     * worth a question; their error is small and the decision log keeps them reversible.
     */
    val LARGE_SAR: BigDecimal = BigDecimal("2000")

    /** USD, EUR and GBP are all worth at least 3.75 SAR, so 500 units is never below [LARGE_SAR]. */
    val LARGE_FOREIGN: BigDecimal = BigDecimal("500")

    /** Reading problems this policy may settle. Anything else on the row (ownership, pairing, bank choice) is not ours. */
    val READING_REASONS: Set<String> = setOf(
        IngestionReviewService.REASON_UNSUPPORTED_FORMAT,
        IngestionReviewService.REASON_PARSE_REVIEW_REQUIRED,
        IngestionReviewService.REASON_INVALID_PARSED_EVENT,
        "unknown_message_family",
        "missing_amount",
        "needs_review",
        UnconfirmedOtpFinder.REASON,
    )

    fun decide(message: WaitingMessage): AutoReviewDecision {
        val reasons = message.reasons.filterNot(ExplicitBankSelection::isSelection)
        // A row where the user already picked the bank is one they are working on.
        if (reasons.size != message.reasons.size) return AutoReviewDecision.NotMine
        if (reasons.isEmpty() || reasons.any { it !in READING_REASONS }) return AutoReviewDecision.NotMine
        if (message.askAgain) return AutoReviewDecision.Ask(AskReason.YOU_ASKED_TO_SEE)
        if (message.countedSimilar) return AutoReviewDecision.Ask(AskReason.YOU_COUNTED_SIMILAR)

        if (UnconfirmedOtpFinder.REASON in reasons) {
            val coded = UnconfirmedOtpFinder.operation(message.body)?.amount
                ?: return AutoReviewDecision.NotMine
            return if (isLarge(coded)) AutoReviewDecision.Ask(AskReason.LARGE_AMOUNT)
            else AutoReviewDecision.Quiet(QuietReason.SMALL_CODE_WITHOUT_MESSAGE, coded)
        }

        val folded = fold(message.body)
        val amount = message.amount?.takeIf { it.amount.signum() > 0 } ?: amountIn(folded)
        val knownMovement = message.family != null && message.family in MOVEMENT_FAMILIES
        if (message.ignoredSimilar && !knownMovement) return AutoReviewDecision.Quiet(QuietReason.YOU_IGNORED_SIMILAR, amount)
        if (amount == null) {
            return if (knownMovement) AutoReviewDecision.Ask(AskReason.MOVEMENT_WITHOUT_AMOUNT)
            else AutoReviewDecision.Quiet(QuietReason.NO_AMOUNT, null)
        }
        // Many banks end real transfers with "if this was not done by you"; a large amount always asks.
        if (!isLarge(amount) && NOT_EXECUTED.any { folded.contains(it) }) return AutoReviewDecision.Quiet(QuietReason.NOT_EXECUTED, amount)
        if (!knownMovement && MOVEMENT_WORDS.none { folded.contains(it) }) {
            return AutoReviewDecision.Quiet(QuietReason.NO_MOVEMENT_WORDS, amount)
        }
        return if (isLarge(amount)) AutoReviewDecision.Ask(AskReason.LARGE_AMOUNT)
        else AutoReviewDecision.Quiet(QuietReason.SMALL_UNREADABLE, amount)
    }

    fun isLarge(amount: Money): Boolean =
        amount.amount >= if (amount.currency == Currency.SAR) LARGE_SAR else LARGE_FOREIGN

    /**
     * The largest amount the text names, so a small balance line never hides a large movement. An amount label with a
     * bare number ("Amount: 5,000.00") counts as riyals. Comparison text only; never displayed.
     */
    internal fun amountIn(folded: String): Money? {
        val found = AMOUNT_AFTER.findAll(folded).map { it.groupValues[2] to it.groupValues[1] } +
            AMOUNT_BEFORE.findAll(folded).map { it.groupValues[1] to it.groupValues[2] } +
            AMOUNT_LABELLED.findAll(folded).map { it.groupValues[2] to "sar" }
        return found.mapNotNull { (number, currency) ->
            val value = number.replace(",", "").toBigDecimalOrNull()?.takeIf { it.signum() > 0 } ?: return@mapNotNull null
            runCatching { Money.of(value.toPlainString(), currencyOf(currency)) }.getOrNull()
        }.maxByOrNull { if (it.currency == Currency.SAR) it.amount else it.amount.multiply(FOREIGN_TO_SAR_FLOOR) }
    }

    private fun currencyOf(token: String): Currency = when (token.lowercase()) {
        "usd", "$" -> Currency.USD
        "eur" -> Currency.EUR
        "gbp" -> Currency.GBP
        else -> Currency.SAR
    }

    internal fun fold(body: String): String = MessageNormalizer().normalize(body).comparisonBody

    private val MOVEMENT_FAMILIES = setOf(
        MessageFamily.PURCHASE, MessageFamily.TRANSFER_IN, MessageFamily.TRANSFER_OUT, MessageFamily.REFUND,
        MessageFamily.WITHDRAWAL, MessageFamily.FEE, MessageFamily.CARD_PAYMENT, MessageFamily.CARD_TOP_UP,
        MessageFamily.BILL_PAYMENT, MessageFamily.FINANCING_INSTALLMENT,
    )

    private const val NUMBER = "(\\d{1,3}(?:,\\d{3})+(?:\\.\\d+)?|\\d+(?:\\.\\d+)?)"
    private const val CURRENCY = "(sar|usd|eur|gbp|sr|ر\\.?س\\.?|ريال|رس)"
    private val AMOUNT_AFTER = Regex("(?<![\\p{L}])$CURRENCY\\s*:?\\s*$NUMBER")
    private val AMOUNT_BEFORE = Regex("$NUMBER\\s*$CURRENCY(?![\\p{L}])")
    private val AMOUNT_LABELLED by lazy {
        val labels = words("المبلغ", "بمبلغ", "مبلغ", "amount").joinToString("|") { Regex.escape(it) }
        Regex("($labels)\\s*:?\\s*$NUMBER(?![\\d%])")
    }
    private val FOREIGN_TO_SAR_FLOOR = BigDecimal("3.75")

    private fun words(vararg values: String) = values.map { ArabicTextFolding.foldForComparison(it) }

    private val NOT_EXECUTED = words("مرفوض", "مرفوضة", "رفض", "غير ناجحة", "غير ناجح", "لم تتم", "تعذر", "رصيد غير كاف",
        "declined", "rejected", "unsuccessful", "failed")

    private val MOVEMENT_WORDS = words("تحويل", "حوالة", "حواله", "شراء", "خصم", "سحب", "ايداع", "سداد", "دفع", "مدفوعات",
        "استرداد", "قسط", "راتب", "واردة", "صادرة", "purchase", "transfer", "debit", "credit", "deposit", "withdraw",
        "payment", "paid", "refund")
}
