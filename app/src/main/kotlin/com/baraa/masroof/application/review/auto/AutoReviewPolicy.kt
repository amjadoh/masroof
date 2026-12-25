package com.baraa.masroof.application.review.auto

import com.baraa.masroof.application.review.IngestionReviewService
import com.baraa.masroof.application.review.UnconfirmedOtpFinder
import com.baraa.masroof.core.money.Currency
import com.baraa.masroof.core.money.Money
import com.baraa.masroof.core.text.ArabicTextFolding
import com.baraa.masroof.domain.model.ExplicitBankSelection
import com.baraa.masroof.domain.model.MessageFamily
import com.baraa.masroof.domain.rules.FinanceCompanyPolicy
import com.baraa.masroof.parsing.normalizer.MessageNormalizer
import java.math.BigDecimal

/**
 * Why a waiting message no longer asks the user. Stored by name in the decision log.
 * [doubtful] reasons are money the app could not settle: kept out of the queue (the owner's decision of
 * 21 Dec: no messages under review), shown with a small mark in the log and undoable from there.
 * A doubtful message that names an amount and a movement is counted as a doubtful movement
 * ([AutoReviewDecision.Quiet.incoming]); it is never dropped from the totals.
 */
enum class QuietReason(val doubtful: Boolean = false) {
    /** Unreadable message with no amount at all: a notice, an offer, a security message. */
    NO_AMOUNT,
    /** It names an amount but no movement words (limits, offers, points). */
    NO_MOVEMENT_WORDS,
    /** Declined, failed or cancelled: no money moved. */
    NOT_EXECUTED,
    /** A movement below [AutoReviewPolicy.LARGE_SAR] that could not be read completely. */
    SMALL_UNREADABLE(doubtful = true),
    /** Marketing that names an amount and a movement word (an offer, a discount, cashback): no money moved. */
    OFFER,
    /** A one-time code for a small operation whose bank message never came. */
    SMALL_CODE_WITHOUT_MESSAGE,
    /** The user set aside a message with the same structure from the same sender before. */
    YOU_IGNORED_SIMILAR,
    /** Large and unreadable: spending or an own transfer cannot be told apart. */
    LARGE_UNREADABLE(doubtful = true),
    /** A known movement type whose amount cannot be read. */
    MOVEMENT_WITHOUT_AMOUNT(doubtful = true),
    /** The user counted a message with the same structure before; this one could not be read. */
    LIKE_ONE_YOU_COUNTED(doubtful = true),
    /** A one-time code for a large operation whose bank message never came. */
    LARGE_CODE_WITHOUT_MESSAGE(doubtful = true),
}

/** Why a waiting message still shows to the user: only when he asked to see it himself. */
enum class AskReason {
    /** The user undid an automatic decision for this message or structure. */
    YOU_ASKED_TO_SEE,
}

sealed interface AutoReviewDecision {
    /**
     * [incoming] is set only when the message is counted as a doubtful movement of [amount]: true for money in,
     * false for money out. Null means it counts nowhere.
     */
    data class Quiet(val reason: QuietReason, val amount: Money?, val bankId: String? = null,
        val incoming: Boolean? = null,
        /** A counted move between the owner's own account and card: it moves the balance, not income or spending. */
        val ownMove: Boolean = false,
        /** A counted purchase on a credit or a prepaid card: it is spending, and moves no account's balance. */
        val offAccount: Boolean = false,
        /** Counted money that was given back: it lowers the month's spending and is no income. */
        val returned: Boolean = false) : AutoReviewDecision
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
    /** The reading found a card or an account of the owner's side. */
    val namesInstrument: Boolean = true,
    /** The reading found a shop. */
    val namesMerchant: Boolean = true,
    /** A move of the same amount into the owner's account at the same bank was posted within minutes. */
    val otherSidePosted: Boolean = false,
    /** The card it names is a credit or a prepaid one, by the bank's word or the owner's. */
    val cardHoldsNoAccountMoney: Boolean = false,
    /** Known only as the owner's prepaid card: cash drawn with it still leaves the account, as it does once posted. */
    val prepaidCard: Boolean = false,
    /** The card it names is an account's own (mada), by the bank's word or the owner's: another line cannot make it a credit one. */
    val debitCard: Boolean = false,
    /** The message itself names the account the money left: that account paid, whatever card is mentioned beside it. */
    val accountPaid: Boolean = false,
)

/**
 * Decides waiting messages without the user. Nothing asks unless the user undid a decision himself; what the
 * app could not settle is set aside as doubtful ([QuietReason.doubtful]). Everything is written to the
 * decision log, where it can be undone. Setting aside never posts, deletes or resolves anything:
 * the message stays in the queue, so a later rule that reads it still posts it once.
 */
object AutoReviewPolicy {
    /**
     * 2,000 SAR: one wrong guess at this size would visibly change a month. Smaller items are not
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

        if (UnconfirmedOtpFinder.REASON in reasons) {
            val coded = UnconfirmedOtpFinder.operation(message.body)?.amount
                ?: return AutoReviewDecision.NotMine
            return if (isLarge(coded)) AutoReviewDecision.Quiet(QuietReason.LARGE_CODE_WITHOUT_MESSAGE, coded)
            else AutoReviewDecision.Quiet(QuietReason.SMALL_CODE_WITHOUT_MESSAGE, coded)
        }

        val folded = fold(message.body)
        val amount = message.amount?.takeIf { it.amount.signum() > 0 } ?: amountIn(folded)
        val knownMovement = message.family != null && message.family in MOVEMENT_FAMILIES
        // A structure the user counted before is money: never set aside as plain noise.
        // The largest number sizes the decision; what is counted is the movement's own amount, never a balance line.
        val counted = message.amount?.takeIf { it.amount.signum() > 0 } ?: movementAmountIn(folded)
        val offAccount = counted != null && paidOffAccount(message, folded)
        if (message.countedSimilar) return AutoReviewDecision.Quiet(QuietReason.LIKE_ONE_YOU_COUNTED, counted ?: amount,
            incoming = counted?.let { isIncoming(message.family, folded) }, ownMove = counted != null && isOwnMove(message, folded),
            offAccount = offAccount, returned = counted != null && isReturned(message.family, folded))
        if (message.ignoredSimilar && !knownMovement) return AutoReviewDecision.Quiet(QuietReason.YOU_IGNORED_SIMILAR, amount)
        if (amount == null) {
            return if (knownMovement) AutoReviewDecision.Quiet(QuietReason.MOVEMENT_WITHOUT_AMOUNT, null)
            else AutoReviewDecision.Quiet(QuietReason.NO_AMOUNT, null)
        }
        // Many banks end real transfers with "if this was not done by you"; a large amount stays doubtful unless the
        // title line itself says the operation was declined.
        val title = titleOf(folded)
        if (NOT_EXECUTED.any { title.contains(it) }) return AutoReviewDecision.Quiet(QuietReason.NOT_EXECUTED, amount)
        // A wallet filled from an account names none of these words, and the money left the account all the same.
        if (!knownMovement && MOVEMENT_WORDS.none { folded.contains(it) } && TITLE_MOVEMENT_WORDS.none { title.contains(it) } &&
            !REFUND_WORDS.containsMatchIn(title) && !filledFromAccount(message, folded)) {
            return AutoReviewDecision.Quiet(QuietReason.NO_MOVEMENT_WORDS, amount)
        }
        if (!knownMovement && OFFER_WORDS.any { title.contains(it) }) return AutoReviewDecision.Quiet(QuietReason.OFFER, amount)
        // Cash back into a shop's own wallet never reaches an account of the bank that announces it.
        if (!knownMovement && CASH_BACK.any { folded.contains(it) } && SHOP_WALLET.containsMatchIn(folded)) {
            return AutoReviewDecision.Quiet(QuietReason.OFFER, amount)
        }
        // What a card owes and until when: the bill is coming, nothing was paid.
        if (!knownMovement && CARD_BILL.any { title.contains(it) }) return AutoReviewDecision.Quiet(QuietReason.NO_MOVEMENT_WORDS, amount)
        // «شراء» and an amount are not a purchase by themselves: an advertisement or an awareness message has both. One that
        // names no card and no account, and no shop either (or is worded as an offer), moved nothing.
        if (message.family == MessageFamily.PURCHASE && !message.namesInstrument &&
            (!message.namesMerchant || OFFER_WORDS.any { folded.contains(it) })) {
            return AutoReviewDecision.Quiet(QuietReason.OFFER, amount)
        }
        // The card's side of a cash advance whose deposit is posted already: one move, told twice.
        if (message.otherSidePosted && CARD_ADVANCE.any { title.contains(it) }) return AutoReviewDecision.Quiet(QuietReason.NO_MOVEMENT_WORDS, amount)
        // An amount and a movement: counted as a doubtful movement, so spending and the balance never miss it.
        val incoming = isIncoming(message.family, folded)
        return AutoReviewDecision.Quiet(if (isLarge(amount)) QuietReason.LARGE_UNREADABLE else QuietReason.SMALL_UNREADABLE,
            counted ?: amount, incoming = incoming.takeIf { counted != null }, ownMove = counted != null && isOwnMove(message, folded), offAccount = offAccount,
            returned = counted != null && isReturned(message.family, folded))
    }

    /**
     * A card repayment or a financing installment the bank itself named settles a debt: the balance moves, but it is
     * not spending (the purchases on the card, and the installment due, already count). So does a bill to a finance company,
     * whatever else could not be read. A wallet or a prepaid card that was filled still holds the owner's money;
     * a shop's own wallet does not, for what is in it buys from that shop only.
     */
    private fun isOwnMove(message: WaitingMessage, folded: String): Boolean {
        val title = titleOf(folded)
        return OWN_MOVE_WORDS.any { title.contains(it) } || message.family in SETTLES_A_DEBT || message.family == MessageFamily.CARD_TOP_UP ||
            message.family == MessageFamily.BILL_PAYMENT && FinanceCompanyPolicy.isFinanceCompany(title) ||
            repaysACard(message, title) || message.family.isUnread() && fills(title) &&
            !FILLED_SHOP_WALLET.containsMatchIn(title) && !ENGLISH_SHOP_WALLET.containsMatchIn(title)
    }

    /** «سداد بطاقة ائتمانية»: a title that settles the card itself, not a bill or a purchase paid with one. */
    private fun repaysACard(message: WaitingMessage, title: String): Boolean =
        (message.family.isUnread() || message.family == MessageFamily.BILL_PAYMENT) && !message.debitCard &&
            CARD_REPAID.containsMatchIn(title) && NOT_A_CARD_REPAYMENT.none { title.contains(it) }

    private fun fills(title: String): Boolean = FILLED.any { title.contains(it) } && HOLDS_MONEY.any { title.contains(it) }

    /** Only the text says where the money of a filling came from; the wallet's own message of what arrived is not one. */
    private fun filledFromAccount(message: WaitingMessage, folded: String): Boolean = message.family.isUnread() &&
        fills(titleOf(folded)) && HIS_WALLET.none { titleOf(folded).contains(it) } && (message.accountPaid || FROM_ACCOUNT.any { folded.contains(it) })

    /** A salary or a transfer that came in is income (D-010): a refund's word after it is in the name of who sent it. */
    private fun isReturned(family: MessageFamily?, folded: String): Boolean {
        val title = titleOf(folded)
        val back = REFUND_WORDS.find(title)?.range?.first
        if (PAID_TO_HIM.find(title)?.let { back == null || it.range.first < back } == true) return false
        return family == MessageFamily.REFUND || (family == null || family !in MOVEMENT_FAMILIES) && back != null
    }

    private fun MessageFamily?.isUnread(): Boolean = this == null || this == MessageFamily.UNKNOWN

    /**
     * The money was a credit or a prepaid card's, not an account's. Repaying such a card or filling it is the account's own
     * money, so only what was bought, returned, charged or withdrawn with it counts here.
     */
    private fun paidOffAccount(message: WaitingMessage, folded: String): Boolean {
        val title = titleOf(folded)
        val unread = message.family.isUnread()
        // The card's side of money moved to an account: the deposit has its own message.
        if (unread && CARD_ADVANCE.any { title.contains(it) }) return true
        // The card's own word that it was repaid: the money left an account that says so in a message of its own.
        if (repaysACard(message, title) && RECEIVED_WORDS.any { title.contains(it) }) return true
        if (message.accountPaid || FILLED.any { title.contains(it) }) return false
        val ownLines = if (message.debitCard) emptySequence() else folded.lineSequence()
        val onCard = message.cardHoldsNoAccountMoney || ownLines.any { namesSuchACard(it, title) }
        // Cash drawn with a prepaid card still leaves the account behind it.
        val cashOnCredit = message.cardHoldsNoAccountMoney && !message.prepaidCard ||
            ownLines.any { line -> CREDIT_CARD.any { line.contains(it) } && namesSuchACard(line, title) }
        return when (message.family) {
            MessageFamily.PURCHASE, MessageFamily.REFUND, MessageFamily.FEE -> onCard
            MessageFamily.WITHDRAWAL -> cashOnCredit
            // A bill may be the card's own: only the card that paid says where the money came from.
            MessageFamily.BILL_PAYMENT -> message.cardHoldsNoAccountMoney
            null, MessageFamily.UNKNOWN -> REPAID.none { title.contains(it) } && (onCard && (BOUGHT.any { title.contains(it) } || REFUND_WORDS.containsMatchIn(title) || CHARGED.containsMatchIn(title)) ||
                cashOnCredit && DRAWN.any { title.contains(it) })
            else -> false
        }
    }

    /**
     * A credit or a prepaid card on the message's own lines: the title, one that starts with the card, or one with its number.
     * An advert at the end of a purchase names a card nobody paid with.
     */
    private fun namesSuchACard(line: String, title: String): Boolean =
        (CREDIT_CARD.any { line.contains(it) } || PREPAID_CARD.containsMatchIn(line)) && OFFER_WORDS.none { line.contains(it) } &&
            (line == title || CARD_FIRST.any { line.trimStart().startsWith(it) } || CARD_NUMBER.containsMatchIn(line))

    /**
     * Money in when the family says so, or the title line does. A title with no direction of its own («تحويل محلي»)
     * is money in only when the text says the money reached the owner; any other mention lower down stays money out.
     */
    private fun isIncoming(family: MessageFamily?, folded: String): Boolean = when {
        family == MessageFamily.TRANSFER_IN || family == MessageFamily.REFUND -> true
        family != null && family in MOVEMENT_FAMILIES -> false
        else -> {
            val title = titleOf(folded)
            // "Refund of a purchase" names both; the refund wins.
            REFUND_WORDS.containsMatchIn(title) || RECEIVED_WORDS.any { title.contains(it) } ||
                INCOMING_WORDS.any { title.contains(it) } && OUTGOING_WORDS.none { title.contains(it) } ||
                OUTGOING_WORDS.none { title.contains(it) } && REACHED_THE_OWNER.any { folded.contains(it) }
        }
    }

    /** The first amount outside balance, limit and fee lines: the movement itself. Null when every amount sits on such a line. */
    internal fun movementAmountIn(folded: String): Money? = folded.lineSequence()
        .filter { line -> NOT_THE_MOVEMENT.none { line.contains(it) } }
        .firstNotNullOfOrNull { amountIn(it) }

    /** «سحب من بطاقة ائتمانية … الى حساب»: the card's side of money the owner moved to his account. */
    internal fun isCardAdvance(body: String): Boolean = titleOf(fold(body)).let { title -> CARD_ADVANCE.any { title.contains(it) } }

    private fun titleOf(folded: String): String = folded.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty()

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

    /** Whether the text writes the end of [account]: its last four digits, or its last three alone. An amount is not one. */
    internal fun namesAccount(body: String, account: String?): Boolean {
        val end = account?.filter(Char::isDigit)?.takeLast(4)?.takeIf { it.length >= 3 } ?: return true
        return DIGITS.findAll(fold(body)).any { it.value.endsWith(end) || it.value.length == 3 && end.endsWith(it.value) }
    }

    private val DIGITS = Regex("(?<![\\d.,])\\d{3,}(?!\\d|[.,]\\d)")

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

    /** Title wording of money moved between the owner's own account and card. */
    private val SETTLES_A_DEBT = setOf(MessageFamily.CARD_PAYMENT, MessageFamily.FINANCING_INSTALLMENT)

    private val OWN_MOVE_WORDS = words("ايداع من بطاقة", "سحب من بطاقة ائتمانية", "بين حساباتك", "بين حساباتي", "between your accounts")

    private val PAID_TO_HIM = Regex("(?<!\\p{L})(?:ال)?(?:راتب|رواتب)(?:ك|كم)?(?!\\p{L})|(?:حوال|تحويل)\\S* +(?:\\S+ +){0,2}وارد|\\b(?:salary|payroll)\\b|\\b(?:incoming|inward) +(?:\\S+ +)?transfer")

    /** «غير مسترد» says the opposite, a returned cheque («شيك مرتجع») was never paid, and «نقد مسترد» is an offer's. */
    private val REFUND_WORDS = Regex(words("استرداد", "استرجاع", "عكس", "refund", "reversal").joinToString("|") { Regex.escape(it) } +
        "|(?<!(?:غير|شيك|شيكات|نقد|نقدي|كاش) (?:ال)?)(?:مسترجع|مسترد|مرتجع)")

    /** "Receiving a payment" names a payment word too; receiving wins. */
    private val RECEIVED_WORDS = words("استلام", "received")

    /** The text itself says the money arrived, whatever the title is. */
    private val REACHED_THE_OWNER = words("الى حسابك", "لحسابك", "حوالة واردة", "حواله وارده",
        "credited to your", "to your account", "you received", "incoming transfer")

    private val INCOMING_WORDS = words("واردة", "وارده", "ايداع", "راتب", "اضافة اموال",
        "incoming", "inward", "credited", "deposit", "salary")

    private val NOT_THE_MOVEMENT = words("رصيد", "المتاح", "المتبقي", "الحد", "رسوم", "balance", "available", "limit", "fee")

    /** Words that mean a movement only as the message's title ("عملية انترنت", "استلام قطة"), not anywhere in its text. */
    private val TITLE_MOVEMENT_WORDS = words("عملية", "استلام")

    private val OUTGOING_WORDS = words("صادرة", "صادره", "شراء", "سحب", "خصم", "سداد", "دفع", "purchase", "outward", "debit", "withdraw", "payment")

    /** Narrow on purpose: a wrongly counted offer shows as doubtful and can be undone, a dropped real movement is silent. */
    private val OFFER_WORDS = words("عروض", "العرض", "احصل", "استمتع", "قسيمة", "لفترة محدودة", "اطلب تمويلك",
        "offer", "voucher", "limited time")

    private val CASH_BACK = words("استرداد نقدي", "كاش باك", "cashback", "cash back", "تم ايداع", "تم إيداع")
    private val CARD_BILL = words("القيمة المستحقة على بطاقتك")
    private val CARD_ADVANCE = words("سحب من بطاقة ائتمانية")
    private val CREDIT_CARD = words("ائتمانية", "credit card")
    /** Not a telephone line or a package paid in advance. */
    private val PREPAID_CARD = Regex("بطاق\\S* +(?:ال)?مسبق|prepaid card")
    private val CARD_FIRST = words("بطاق", "البطاق", "ائتمانية", "credit card", "prepaid card")
    private val CARD_NUMBER = Regex("(?<![\\d.,])\\d{4}(?![\\d.,])")
    private val BOUGHT = words("شراء", "purchase", "عملية")

    /** A title that settles the card is about the account's money. */
    private val REPAID = words("سداد", "تسديد", "تحويل", "ايداع", "payment", "transfer", "deposit")
    private val CHARGED = Regex(words("رسوم").joinToString("|") { Regex.escape(it) } + "|\\bfees?\\b")
    private val DRAWN = words("سحب", "withdraw", "cash")
    /** The card right after the repayment. */
    private val CARD_REPAID = Regex("(?:سداد|تسديد) +(?:(?:مبلغ|مستحقات|مديوني\\S*) +)?(?:ال)?بطاق|credit card (?:re)?payment")
    private val NOT_A_CARD_REPAYMENT = words("فاتورة", "فواتير", "مدى", "mada", "bill")
    private val HOLDS_MONEY = words("محفظة", "محفظت", "بطاقة", "بطاقت", "wallet", "card")
    private val HIS_WALLET = words("محفظتك", "your wallet")
    private val FROM_ACCOUNT = words("من حساب", "from account", "from your account")
    /** So is one that fills it, however it was read. */
    private val FILLED = words("شحن", "top up", "top-up", "topup")

    /** «محفظة <اسم المتجر>»: a wallet named after someone else. «محفظتك» or «المحفظة» may be the account itself. */
    private val SHOP_WALLET by lazy {
        val own = words("الخاصة", "الخاص", "برق", "stc").joinToString("|") { Regex.escape(it) }
        Regex("(?<!\\p{L})" + Regex.escape(words("محفظة").single()) + " +(?!(?:$own)(?!\\p{L}))\\p{L}+")
    }

    /** The same in the title of a filling, where a word after «محفظة» may only say how much or from where. */
    private val FILLED_SHOP_WALLET by lazy {
        val notAShop = words("الخاصة", "الخاص", "برق", "barq", "stc", "stcpay", "urpay", "اس تي سي", "رقم", "لحساب", "من", "بمبلغ", "مبلغ", "بقيمة", "عبر", "الى", "في", "بنجاح", "الكترونية", "الالكترونية", "رقمية", "الرقمية", "ريال", "sar")
            .joinToString("|") { Regex.escape(it) }
        Regex("(?<!\\p{L})" + Regex.escape(words("محفظة").single()) + " +(?!(?:$notAShop)(?!\\p{L}))\\p{L}+")
    }

    /** «Noon wallet top-up»: in English the shop comes before the wallet, and so may a word that names no shop. */
    private val ENGLISH_SHOP_WALLET = Regex("\\b(?!(?:barq|stc(?:pay)?|ur(?:pay)?|pay|your|my|the|a|an|to|of|for|from|into|in|up|topup|e|digital|electronic|mobile|online|" +
        "successful|completed|account|bank|card|prepaid|sar|apple|google|samsung|via|using|with|main|new)\\b)[a-z]+(?: pay)? (?:e-)?wallet\\b")

    private val MOVEMENT_WORDS = words("تحويل", "حوالة", "حواله", "شراء", "خصم", "سحب", "ايداع", "سداد", "دفع", "مدفوعات",
        "استرداد", "استرجاع", "قسط", "راتب", "واردة", "صادرة", "purchase", "transfer", "debit", "credit", "deposit", "withdraw",
        "payment", "paid", "refund")
}
