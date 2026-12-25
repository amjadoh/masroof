package com.baraa.masroof.application.review.auto

import com.baraa.masroof.application.review.UnconfirmedOtpFinder
import com.baraa.masroof.core.money.Currency
import com.baraa.masroof.core.money.Money
import com.baraa.masroof.domain.model.MessageFamily
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Invented messages only: fictional amounts, names and references. */
class AutoReviewPolicyTest {
    private val unreadable = listOf("parse_review_required")

    private fun decide(body: String, family: MessageFamily? = MessageFamily.UNKNOWN, amount: Money? = null,
        reasons: List<String> = unreadable, counted: Boolean = false, ignored: Boolean = false, again: Boolean = false, onCard: Boolean = false,
        accountPaid: Boolean = false, prepaid: Boolean = false, debit: Boolean = false) =
        AutoReviewPolicy.decide(WaitingMessage(reasons, family, amount, body, counted, ignored, again, cardHoldsNoAccountMoney = onCard,
            prepaidCard = prepaid, debitCard = debit, accountPaid = accountPaid))

    @Test fun noticeWithoutAmountIsSetAside() {
        assertEquals(AutoReviewDecision.Quiet(QuietReason.NO_AMOUNT, null),
            decide("تحديث بيانات\nتم تحديث رقم جوالك بنجاح"))
    }

    @Test fun offerWithANumberButNoMovementIsSetAside() {
        val decision = decide("عرض خاص\nاحصل على تمويل حتى 50000 SAR") as AutoReviewDecision.Quiet
        assertEquals(QuietReason.NO_MOVEMENT_WORDS, decision.reason)
        assertEquals(Money.of("50000", Currency.SAR), decision.amount)
    }

    private fun reason(d: AutoReviewDecision) = (d as AutoReviewDecision.Quiet).reason

    @Test fun smallDeclinedOperationIsSetAsideButALargeOneStaysDoubtful() {
        assertEquals(QuietReason.NOT_EXECUTED,
            (decide("عملية شراء مرفوضة\nالمبلغ: 90 SAR\nلدى متجر تجريبي") as AutoReviewDecision.Quiet).reason)
        // Real transfers often end with "if this was not done by you": a large one is never hidden by that wording.
        assertEquals(QuietReason.LARGE_UNREADABLE,
            reason(decide("تحويل مبلغ\nالمبلغ: 9000 SAR\nاذا لم تتم العملية من قبلك اتصل بنا")))
        org.junit.Assert.assertTrue(QuietReason.LARGE_UNREADABLE.doubtful)
        org.junit.Assert.assertFalse(QuietReason.NOT_EXECUTED.doubtful)
    }

    @Test fun theLargestAmountCountsAndALabelledBareNumberIsRiyals() {
        assertEquals(QuietReason.LARGE_UNREADABLE,
            reason(decide("تحويل مبلغ\nالرصيد: 150 SAR\nتحويل 3,000 SAR الى حساب تجريبي")))
        assertEquals(QuietReason.LARGE_UNREADABLE, reason(decide("Transfer\nAmount: 5,000.00\nTo: TEST PERSON")))
        assertEquals(QuietReason.SMALL_UNREADABLE, (decide("Transfer\nAmount: 45.50\nTo: TEST PERSON") as AutoReviewDecision.Quiet).reason)
    }

    @Test fun smallUnreadableMovementIsSetAsideAndLargeOneIsDoubtful() {
        assertEquals(QuietReason.SMALL_UNREADABLE,
            (decide("تحويل مبلغ\nالمبلغ: 120 SAR\nالى: حساب تجريبي") as AutoReviewDecision.Quiet).reason)
        assertEquals(QuietReason.LARGE_UNREADABLE, reason(decide("تحويل مبلغ\nالمبلغ: 7500 SAR\nالى: حساب تجريبي")))
        // The threshold itself is doubtful.
        assertEquals(QuietReason.LARGE_UNREADABLE, reason(decide("تحويل مبلغ\nالمبلغ: 2000 SAR")))
        assertEquals(QuietReason.SMALL_UNREADABLE, (decide("تحويل مبلغ\nالمبلغ: 1999.99 SAR") as AutoReviewDecision.Quiet).reason)
    }

    @Test fun foreignAmountUsesTheLowerForeignThreshold() {
        assertEquals(QuietReason.LARGE_UNREADABLE, reason(decide("Transfer\nAmount: USD 600")))
        assertEquals(QuietReason.SMALL_UNREADABLE, (decide("Transfer\nAmount: USD 40") as AutoReviewDecision.Quiet).reason)
    }

    @Test fun knownMovementWithoutAmountIsDoubtfulNotAQuestion() {
        assertEquals(AutoReviewDecision.Quiet(QuietReason.MOVEMENT_WITHOUT_AMOUNT, null),
            decide("حوالة صادرة\nالى: شخص تجريبي", family = MessageFamily.TRANSFER_OUT))
    }

    @Test fun parsedAmountWinsOverTextAndKnownMovementSkipsTheWordCheck() {
        val decision = decide("نص بدون كلمات حركة", family = MessageFamily.PURCHASE, amount = Money.of("15.00", Currency.SAR))
        assertEquals(AutoReviewDecision.Quiet(QuietReason.SMALL_UNREADABLE, Money.of("15.00", Currency.SAR), incoming = false), decision)
    }

    @Test fun humanPrecedentAndUndoWin() {
        val large = "تحويل مبلغ\nالمبلغ: 7500 SAR"
        assertEquals(QuietReason.YOU_IGNORED_SIMILAR, (decide(large, ignored = true) as AutoReviewDecision.Quiet).reason)
        assertEquals(QuietReason.LIKE_ONE_YOU_COUNTED, reason(decide("تحديث بيانات", counted = true)))
        assertEquals(AutoReviewDecision.Ask(AskReason.YOU_ASKED_TO_SEE), decide("تحديث بيانات", again = true))
        // An ignored sibling never hides a message the bank rules already read as a movement.
        assertEquals(QuietReason.LARGE_UNREADABLE,
            reason(decide(large, family = MessageFamily.TRANSFER_OUT, amount = Money.of("7500", Currency.SAR), ignored = true)))
    }

    /** Regression: a message with an amount and a movement word used to be set aside and counted nowhere. */
    @Test fun anAmountWithAMovementWordIsCountedAsADoubtfulMovementWhateverItsSize() {
        val small = decide("عملية انترنت\nب: 180.25 SAR\nمن: متجر تجريبي") as AutoReviewDecision.Quiet
        assertEquals(QuietReason.SMALL_UNREADABLE, small.reason)
        assertEquals(false, small.incoming)
        assertEquals(Money.of("180.25", Currency.SAR), small.amount)
        org.junit.Assert.assertTrue(small.reason.doubtful)
        val large = decide("تحويل مبلغ\nالمبلغ: 7500 SAR\nالى: حساب تجريبي") as AutoReviewDecision.Quiet
        assertEquals(false, large.incoming)
        // Money in is told by the title line, or by the family the bank rules read.
        assertEquals(true, (decide("حوالة داخلية واردة\nالمبلغ: 300 SAR\nمن: شخص تجريبي") as AutoReviewDecision.Quiet).incoming)
        assertEquals(true, (decide("استرجاع شراء اون لاين\nمبلغ العملية 45.00 SAR") as AutoReviewDecision.Quiet).incoming)
        assertEquals(true, (decide("نص", family = MessageFamily.REFUND, amount = Money.of("20", Currency.SAR)) as AutoReviewDecision.Quiet).incoming)
        // A purchase that mentions a refund policy lower down is still money out.
        assertEquals(false, (decide("شراء عبر الانترنت\nالمبلغ: 60 SAR\nالاسترداد خلال 7 ايام") as AutoReviewDecision.Quiet).incoming)
        // A structure the user counted before is counted too when it names an amount.
        assertEquals(false, (decide("تحويل مبلغ\nالمبلغ: 90 SAR", counted = true) as AutoReviewDecision.Quiet).incoming)
    }

    @Test fun aDepositFromTheOwnersCardMovesTheBalanceButIsNotIncome() {
        val deposit = decide("ايداع من بطاقة ائتمان\nمبلغ 900SAR\nحساب1234*") as AutoReviewDecision.Quiet
        assertEquals(true, deposit.incoming)
        assertEquals(true, deposit.ownMove)
        assertEquals(false, (decide("ايداع صراف\nمبلغ 700 SAR") as AutoReviewDecision.Quiet).ownMove)
    }

    /**
     * Private measure finding: a card repayment and a loan installment the parser named but could not finish counted
     * as spending, beside the card's purchases and the installment due.
     */
    @Test fun aCardRepaymentOrAnInstallmentSetAsideMovesTheBalanceButIsNotSpending() {
        for (family in listOf(MessageFamily.CARD_PAYMENT, MessageFamily.FINANCING_INSTALLMENT)) {
            val decision = decide("عملية سداد\nالمبلغ: 2500 SAR", family = family,
                reasons = unreadable) as AutoReviewDecision.Quiet
            assertEquals(family.name, false, decision.incoming)
            assertEquals(family.name, true, decision.ownMove)
        }
        val bill = decide("سداد فاتورة\nالمبلغ: 250 SAR", family = MessageFamily.BILL_PAYMENT,
            reasons = unreadable) as AutoReviewDecision.Quiet
        assertEquals(false, bill.ownMove)
    }

    /** Regression: a purchase on a credit card was taken out of the bank's account as well. */
    @Test fun whatACreditCardPaidIsSpendingButNoAccountsMoney() {
        fun quiet(decision: AutoReviewDecision) = decision as AutoReviewDecision.Quiet
        val named = quiet(decide("شراء انترنت\nبطاقة ائتمانية *0000\nالمبلغ: 120 SAR"))
        assertEquals(false, named.incoming)
        assertEquals(false, named.ownMove)
        assertTrue(named.offAccount)
        assertTrue(quiet(decide("Credit Card purchase\nAmount: 80 SAR")).offAccount)
        assertTrue(quiet(decide("بطاقة إئتمانية: استرداد مبلغ\nالمبلغ: 45 SAR")).offAccount)
        // The bank does not say it, but the card is known to be one.
        val purchase = "شراء\nبطاقة: *0000\nالمبلغ: 120 SAR"
        assertTrue(quiet(decide(purchase, family = MessageFamily.PURCHASE, onCard = true)).offAccount)
        assertTrue(quiet(decide(purchase, counted = true, onCard = true)).offAccount)
        assertEquals(false, quiet(decide(purchase, family = MessageFamily.PURCHASE)).offAccount)
        assertEquals(false, quiet(decide("عملية انترنت\nالمبلغ: 60 SAR")).offAccount)
        // Paying the card back, or filling it, is the account's money.
        for (title in listOf("سداد بطاقة ائتمانية", "بطاقة إئتمانية: تسديد", "عملية سداد بطاقة ائتمانية")) {
            assertEquals(title, false, quiet(decide("$title\nالمبلغ: 900 SAR", onCard = true)).offAccount)
            assertEquals(title, false, quiet(decide("$title\nالمبلغ: 900 SAR", family = MessageFamily.CARD_PAYMENT, onCard = true)).offAccount)
        }
        assertEquals(false, quiet(decide("ايداع من بطاقة ائتمان\nمبلغ 900 SAR\nحساب1234*", onCard = true)).offAccount)
        // The card's side of money he moved to his account: the deposit's own message raises the balance, this one lowers none.
        assertTrue(quiet(decide("سحب من بطاقة ائتمانية\nمبلغ 900 SAR\nالى حساب 1234*")).offAccount)
        // A prepaid card with no number, by its own words; a phone line paid in advance is no card.
        assertTrue(quiet(decide("شراء انترنت\nبطاقة مسبقة الدفع\nالمبلغ: 75 SAR", family = MessageFamily.PURCHASE)).offAccount)
        assertTrue(quiet(decide("Online purchase\nPrepaid card\nAmount: 75 SAR")).offAccount)
        assertEquals(false, quiet(decide("شراء انترنت\nالمبلغ: 75 SAR\nلدى: باقة مسبقة الدفع", family = MessageFamily.PURCHASE)).offAccount)
        for (family in listOf(null, MessageFamily.PURCHASE)) assertEquals("$family", false,
            quiet(decide("شحن بطاقة مسبقة الدفع\nالمبلغ: 75 SAR", family = family, onCard = true)).offAccount)
        // An advert at the end names a card nobody paid with, and an account the message names is the one that paid.
        assertEquals(false, quiet(decide("شراء عبر مدى\nالمبلغ: 50 SAR\nلدى: متجر\nتقدر الحين تطلب بطاقة ائتمانية بدون رسوم", family = MessageFamily.PURCHASE)).offAccount)
        assertEquals(false, quiet(decide("شراء عبر مدى\nمن حساب 1234\nالمبلغ: 50 SAR\nبطاقة ائتمانية بدون رسوم سنوية", family = MessageFamily.PURCHASE, accountPaid = true)).offAccount)
        // The bank said mada: an advert that starts with the card's name is still an advert.
        for (advert in listOf("بطاقة ائتمانية مجانية، عرض لنهاية الشهر", "لا تفوتك البطاقة الائتمانية بحد 5000 ريال", "عرض البطاقة الائتمانية حتى 31/12/2026")) {
            assertEquals(advert, false, quiet(decide("شراء عبر نقاط البيع\nبطاقة مدى: 0000\nبمبلغ: 127.00 SAR\n$advert", family = MessageFamily.PURCHASE, debit = true)).offAccount)
        }
        // Cash drawn with a prepaid card leaves the account behind it, as the same message does when it is read whole; with a credit card it does not.
        val cash = "سحب صراف آلي\nالبطاقة: ***0000؛ VISA\nالمبلغ: 300 SAR"
        assertEquals(false, quiet(decide(cash, family = MessageFamily.WITHDRAWAL, onCard = true, prepaid = true)).offAccount)
        assertEquals(true, quiet(decide(cash, family = MessageFamily.WITHDRAWAL, onCard = true)).offAccount)
        assertEquals(true, quiet(decide("سحب نقدي\nبطاقة ائتمانية: 0000\nمبلغ: SAR 500", family = MessageFamily.WITHDRAWAL)).offAccount)
        // Nothing to count is nothing on a card either.
        assertEquals(false, quiet(decide("شراء انترنت\nبطاقة ائتمانية *0000\nالرصيد المتاح: 900 SAR")).offAccount)
    }

    /** Regression: a fee or cash on a credit card that could not be read lowered the account as well. */
    @Test fun aFeeOrCashOnACreditCardLeavesTheAccountAlone() {
        fun quiet(body: String, onCard: Boolean = false, prepaid: Boolean = false, accountPaid: Boolean = false) =
            decide(body, onCard = onCard, prepaid = prepaid, accountPaid = accountPaid) as AutoReviewDecision.Quiet
        for (body in listOf("خصم رسوم بطاقة ائتمانية\nالمبلغ: 45 SAR", "سحب نقدي\nبطاقة ائتمانية: 0000\nمبلغ: SAR 500", "Cash withdrawal\nCredit card 0000\nAmount: 500 SAR")) {
            val counted = quiet(body)
            assertEquals(body, false, counted.incoming)
            assertTrue(body, counted.offAccount)
        }
        val cash = "سحب صراف آلي\nالبطاقة: ***0000؛ VISA\nالمبلغ: 300 SAR"
        assertTrue(quiet(cash, onCard = true).offAccount)
        assertEquals("prepaid", false, quiet(cash, onCard = true, prepaid = true).offAccount)
        assertEquals("no credit card", false, quiet(cash).offAccount)
        assertEquals("the account paid", false, quiet("خصم رسوم بطاقة ائتمانية\nالمبلغ: 45 SAR\nمن حساب 1234", accountPaid = true).offAccount)
    }

    /** Regression: a card repayment whose message was not read counted as spending beside the card's own purchases. */
    @Test fun aCardRepaymentThatWasNotReadIsNotSpending() {
        fun quiet(body: String, family: MessageFamily? = MessageFamily.UNKNOWN, debit: Boolean = false, counted: Boolean = false) =
            decide(body, family = family, debit = debit, counted = counted) as AutoReviewDecision.Quiet
        for (title in listOf("سداد بطاقة ائتمانية", "عملية سداد بطاقة ائتمانية", "سداد مستحقات البطاقة الائتمانية", "Credit card payment"))
            for (family in listOf(null, MessageFamily.UNKNOWN, MessageFamily.BILL_PAYMENT)) for (counted in listOf(false, true)) {
                val repaid = quiet("$title\nالمبلغ: 900 SAR", family, counted = counted)
                assertEquals(title, false, repaid.incoming)
                assertTrue("$title $family", repaid.ownMove)
                assertEquals(title, false, repaid.offAccount)
            }
        // The card's own word for it raises no account and is no income.
        val received = quiet("تم استلام سداد بطاقتك الائتمانية\nالمبلغ: 900 SAR")
        assertTrue(received.ownMove)
        assertTrue(received.offAccount)
        // What was paid with a card is still spending.
        for (title in listOf("سداد فاتورة بالبطاقة الائتمانية", "سداد من بطاقة ائتمانية", "سداد مشتريات ببطاقة ائتمانية", "بطاقة ائتمانية: سداد فاتورة", "سداد بطاقة مدى"))
            assertEquals(title, false, quiet("$title\nالمبلغ: 90 SAR").ownMove)
        assertEquals(false, quiet("سداد بطاقة 0000\nالمبلغ: 90 SAR", debit = true).ownMove)
    }

    /** Regression: a wallet filled from the account counted nowhere, so the balance stayed too high. */
    @Test fun aWalletFilledFromTheAccountMovesTheBalanceAndIsNotSpending() {
        val filled = decide("شحن محفظة\nالمبلغ: 200 SAR\nمن حساب 1234") as AutoReviewDecision.Quiet
        assertEquals(false, filled.incoming)
        assertTrue(filled.ownMove)
        assertEquals(false, filled.offAccount)
        assertTrue((decide("شحن بطاقة\nالمبلغ: 200 SAR", family = MessageFamily.CARD_TOP_UP) as AutoReviewDecision.Quiet).ownMove)
        // Nothing says an account paid, or it is the wallet that says what arrived in it.
        assertEquals(null, (decide("شحن محفظة\nالمبلغ: 200 SAR") as AutoReviewDecision.Quiet).incoming)
        assertEquals(null, (decide("تم شحن محفظتك\nالمبلغ: 200 SAR\nمن حساب 1234") as AutoReviewDecision.Quiet).incoming)
        assertEquals(null, (decide("شحن جوال\nالمبلغ: 20 SAR\nمن حساب 1234") as AutoReviewDecision.Quiet).incoming)
    }

    /** Regression: money given back whose message was not read counted as income. */
    @Test fun whatWasGivenBackIsMarkedReturned() {
        assertTrue((decide("استرجاع شراء اون لاين\nمبلغ العملية 45.00 SAR") as AutoReviewDecision.Quiet).returned)
        assertTrue((decide("نص", family = MessageFamily.REFUND, amount = Money.of("20", Currency.SAR)) as AutoReviewDecision.Quiet).returned)
        assertEquals(false, (decide("حوالة داخلية واردة\nالمبلغ: 300 SAR\nمن: شخص تجريبي") as AutoReviewDecision.Quiet).returned)
        assertEquals(false, (decide("شراء عبر الانترنت\nالمبلغ: 60 SAR\nالاسترداد خلال 7 ايام") as AutoReviewDecision.Quiet).returned)
    }

    /** Regression: «مبلغ مسترد» counted nowhere, and «شراء مسترجع» was spent once more. */
    @Test fun everyWordForMoneyGivenBackIsUnderstood() {
        for (title in listOf("مبلغ مسترد", "مبلغ مسترجع", "عملية مسترجعة", "شراء مسترجع", "المبلغ المسترد من متجر تجريبي", "حوالة مرتجعة", "مشتريات مرتجعة")) {
            val back = decide("$title\nالمبلغ: 45 SAR") as AutoReviewDecision.Quiet
            assertEquals(title, true, back.incoming)
            assertTrue(title, back.returned)
        }
        // Given back to the credit card: no account of his moved.
        assertTrue((decide("مبلغ مسترد\nالمبلغ: 45 SAR\nبطاقة ائتمانية 0000") as AutoReviewDecision.Quiet).offAccount)
        assertEquals(false, (decide("رسوم غير مستردة\nالمبلغ: 45 SAR\nخصم من حساب 1234") as AutoReviewDecision.Quiet).incoming)
        for (title in listOf("شيك مرتجع", "كاش مسترد حتى 45 ريال"))
            assertEquals(title, null, (decide("$title\nالمبلغ: 45 SAR") as AutoReviewDecision.Quiet).incoming)
        assertEquals(false, (decide("إيداع راتب من شركة المسترجع\nالمبلغ: 9000 SAR") as AutoReviewDecision.Quiet).returned)
    }

    /** Regression: a salary or a transfer from someone called «الاسترجاع» was marked given back, so it lowered the spending and was no income. */
    @Test fun whatCameInIsIncomeWhateverItsSenderIsCalled() {
        for (family in listOf(null, MessageFamily.UNKNOWN, MessageFamily.REFUND)) for (title in listOf("تم إيداع راتب 9000 ريال من شركة الاسترجاع للخدمات",
            "إيداع راتبك من شركة الاسترداد", "حوالة واردة من مؤسسة الاسترجاع", "حوالة محلية واردة من مؤسسة الاسترجاع", "Incoming transfer from TEST REFUND EST", "Salary from TEST REFUND EST")) {
            val came = decide("$title\nالمبلغ: 9000 SAR", family = family, amount = Money.of("9000", Currency.SAR)) as AutoReviewDecision.Quiet
            assertEquals("$title $family", true, came.incoming)
            assertEquals("$title $family", false, came.returned)
        }
        for (title in listOf("استرجاع عملية انترنت", "عكس حوالة واردة", "استرجاع مراتب", "إيداع استرجاع مراتب"))
            assertTrue(title, (decide("$title\nالمبلغ: 90 SAR") as AutoReviewDecision.Quiet).returned)
    }

    /** Regression: filling a shop's wallet, whose money buys from that shop only, left the spending. */
    @Test fun fillingAShopsWalletIsStillSpending() {
        for (title in listOf("شحن محفظة نون", "تم شحن محفظة نون بمبلغ 200 ريال", "شحن محفظة متجر تجريبي",
            "Noon wallet top-up", "Top up Noon wallet", "Noon Pay wallet topup", "Noon e-wallet top-up")) {
            val shop = decide("$title\nالمبلغ: 200 SAR\nمن حساب 1234") as AutoReviewDecision.Quiet
            assertEquals(title, false, shop.incoming)
            assertEquals(title, false, shop.ownMove)
            assertEquals(title, false, shop.offAccount)
        }
        for (title in listOf("شحن محفظة", "شحن محفظة من حساب 1234", "شحن محفظة بمبلغ 200 ريال", "شحن محفظة مبلغ 200 ريال", "شحن محفظة عبر التطبيق", "شحن محفظة إلى 0000", "شحن محفظة برق",
            "شحن محفظة رقم 0000", "شحن محفظة لحساب 0000", "شحن محفظة اس تي سي", "شحن محفظة إس تي سي باي", "شحن محفظة barq", "شحن محفظة stcpay",
            "Wallet top-up", "Top up wallet", "Digital wallet top-up", "Your e-wallet top-up", "STC Pay wallet top-up", "Barq wallet topup",
            "STCPay wallet top-up", "urpay wallet top-up", "Card top-up from Apple Pay wallet", "Top up via wallet", "Top-up completed wallet"))
            assertTrue(title, (decide("$title\nالمبلغ: 200 SAR\nمن حساب 1234") as AutoReviewDecision.Quiet).ownMove)
    }

    /** Regression: the card's word that its repayment arrived raised the balance of the account it came from. */
    @Test fun aRepaymentTheCardReceivedRaisesNoAccountEvenWhenItNamesOne() {
        for (named in listOf(false, true)) {
            val received = decide("تم استلام سداد بطاقتك الائتمانية\nالمبلغ: 900 SAR\nمن حساب 1234", accountPaid = named) as AutoReviewDecision.Quiet
            assertTrue("$named", received.offAccount)
            assertTrue("$named", received.ownMove)
        }
    }

    /** Review finding: the largest number in the text was counted, so a balance line became the spending. */
    @Test fun aTitleWithoutADirectionIsMoneyInOnlyWhenTheTextSaysItArrived() {
        assertEquals(true, (decide("تحويل محلي\nالمبلغ: 300 SAR\nالى حسابك 1234") as AutoReviewDecision.Quiet).incoming)
        assertEquals(true, (decide("Local transfer\nAmount: 300 SAR\nCredited to your account") as AutoReviewDecision.Quiet).incoming)
        // Nothing says it arrived: still money out, as before.
        assertEquals(false, (decide("تحويل محلي\nالمبلغ: 300 SAR\nالى: حساب تجريبي") as AutoReviewDecision.Quiet).incoming)
        // A title that says «out» wins over anything lower down.
        assertEquals(false, (decide("حوالة صادرة\nالمبلغ: 300 SAR\nمن حسابك الى حسابك الاخر") as AutoReviewDecision.Quiet).incoming)
    }

    @Test fun theMovementsOwnAmountIsCountedNeverTheBalanceLine() {
        val purchase = decide("شراء\nبـ: 50 SAR\nالرصيد: 3,200 SAR") as AutoReviewDecision.Quiet
        assertEquals(QuietReason.LARGE_UNREADABLE, purchase.reason)
        assertEquals(Money.of("50", Currency.SAR), purchase.amount)
        assertEquals(false, purchase.incoming)
        // Only a balance is named: nothing to count.
        assertEquals(null, (decide("سحب\nالرصيد المتاح: 900 SAR") as AutoReviewDecision.Quiet).incoming)
        // A small real transfer ending with the bank's "if this was not you" line is still counted.
        assertEquals(false, (decide("تحويل مبلغ\nالمبلغ: 300 SAR\nاذا لم تتم العملية من قبلك اتصل بنا") as AutoReviewDecision.Quiet).incoming)
        // "Credit card" in a title is spending, not money in; receiving a payment is money in.
        assertEquals(false, (decide("Credit Card purchase\nAmount: 80 SAR") as AutoReviewDecision.Quiet).incoming)
        assertEquals(true, (decide("تم استلام دفعة\nالمبلغ: 80 SAR") as AutoReviewDecision.Quiet).incoming)
        // A daily limit notice is not a movement.
        assertEquals(QuietReason.NO_MOVEMENT_WORDS, reason(decide("تنبيه\nحد العملية اليومي 5,000 ريال")))
    }

    @Test fun aLargeOperationDeclinedInItsTitleIsNotCounted() {
        val declined = decide("رصيد غير كافي-شراء عبر الانترنت\nب: 4200 SAR\nفي: متجر تجريبي") as AutoReviewDecision.Quiet
        assertEquals(QuietReason.NOT_EXECUTED, declined.reason)
        assertEquals(null, declined.incoming)
    }

    @Test fun whatMovedNoMoneyIsNeverCounted() {
        listOf(
            decide("تحديث بيانات\nتم تحديث رقم جوالك بنجاح"),
            decide("عرض خاص\nاحصل على تمويل حتى 50000 SAR"),
            decide("عملية شراء مرفوضة\nالمبلغ: 90 SAR\nلدى متجر تجريبي"),
            decide("حوالة صادرة\nالى: شخص تجريبي", family = MessageFamily.TRANSFER_OUT),
            decide("تحويل مبلغ\nالمبلغ: 7500 SAR", ignored = true),
            // An offer that names a movement word and an amount is marketing, not a movement.
            decide("استمتع بخصم عند الشراء بمبلغ 200 SAR من متجر تجريبي"),
        ).forEach { assertEquals(it.toString(), null, (it as AutoReviewDecision.Quiet).incoming) }
        assertEquals(QuietReason.OFFER, reason(decide("استمتع بخصم عند الشراء بمبلغ 200 SAR من متجر تجريبي")))
    }

    @Test fun ownershipPairingBankChoiceAndRetriesAreNotThisPolicys() {
        val body = "تحديث بيانات"
        listOf(listOf("purchase_instrument_ownership_unknown"), listOf("transfer_pending_match"), listOf("ambiguous_bank_route"),
            listOf("processing_error"), listOf("parse_review_required", "instrument_ownership_unknown"),
            listOf("user_selected_bank:BANK_TEST", "parse_review_required")).forEach { reasons ->
            assertEquals(reasons.toString(), AutoReviewDecision.NotMine, decide(body, reasons = reasons))
        }
    }

    @Test fun oneTimeCodeWithoutBankMessageIsDoubtfulOnlyWhenLarge() {
        val reasons = listOf(UnconfirmedOtpFinder.REASON)
        val small = "لا تشارك رمز التفعيل 1111\nتحويل لبنك محلي | مبلغ SAR 84"
        val large = "لا تشارك رمز التفعيل 2222\nتحويل لبنك محلي | مبلغ SAR 3,500"
        assertEquals(AutoReviewDecision.Quiet(QuietReason.SMALL_CODE_WITHOUT_MESSAGE, Money.of("84.0", Currency.SAR)),
            decide(small, family = MessageFamily.OTP, reasons = reasons))
        assertEquals(QuietReason.LARGE_CODE_WITHOUT_MESSAGE, reason(decide(large, family = MessageFamily.OTP, reasons = reasons)))
    }

    @Test fun structureKeyIgnoresValuesButNotWording() {
        val a = AutoReviewWorkflow.structureKey("BANK TEST", "تحويل مبلغ\nالمبلغ: 7500 SAR\nالتاريخ: 01/02/26")
        val b = AutoReviewWorkflow.structureKey("BANK TEST", "تحويل مبلغ\nالمبلغ: 12.50 SAR\nالتاريخ: 09/10/26")
        val other = AutoReviewWorkflow.structureKey("BANK TEST", "عرض خاص\nالمبلغ: 7500 SAR")
        val otherSender = AutoReviewWorkflow.structureKey("OTHER", "تحويل مبلغ\nالمبلغ: 7500 SAR\nالتاريخ: 01/02/26")
        assertEquals(a, b)
        org.junit.Assert.assertTrue(a != other && a != otherSender)
    }
}
