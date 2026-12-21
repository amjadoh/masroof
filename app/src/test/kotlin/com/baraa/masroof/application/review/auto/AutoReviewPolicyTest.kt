package com.baraa.masroof.application.review.auto

import com.baraa.masroof.application.review.UnconfirmedOtpFinder
import com.baraa.masroof.core.money.Currency
import com.baraa.masroof.core.money.Money
import com.baraa.masroof.domain.model.MessageFamily
import org.junit.Assert.assertEquals
import org.junit.Test

/** Invented messages only: fictional amounts, names and references. */
class AutoReviewPolicyTest {
    private val unreadable = listOf("parse_review_required")

    private fun decide(body: String, family: MessageFamily? = MessageFamily.UNKNOWN, amount: Money? = null,
        reasons: List<String> = unreadable, counted: Boolean = false, ignored: Boolean = false, again: Boolean = false) =
        AutoReviewPolicy.decide(WaitingMessage(reasons, family, amount, body, counted, ignored, again))

    @Test fun noticeWithoutAmountIsSetAside() {
        assertEquals(AutoReviewDecision.Quiet(QuietReason.NO_AMOUNT, null),
            decide("تحديث بيانات\nتم تحديث رقم جوالك بنجاح"))
    }

    @Test fun offerWithANumberButNoMovementIsSetAside() {
        val decision = decide("عرض خاص\nاحصل على تمويل حتى 50000 SAR") as AutoReviewDecision.Quiet
        assertEquals(QuietReason.NO_MOVEMENT_WORDS, decision.reason)
        assertEquals(Money.of("50000", Currency.SAR), decision.amount)
    }

    @Test fun smallDeclinedOperationIsSetAsideButALargeOneAlwaysAsks() {
        assertEquals(QuietReason.NOT_EXECUTED,
            (decide("عملية شراء مرفوضة\nالمبلغ: 90 SAR\nلدى متجر تجريبي") as AutoReviewDecision.Quiet).reason)
        // Real transfers often end with "if this was not done by you": a large one is never hidden by that wording.
        assertEquals(AutoReviewDecision.Ask(AskReason.LARGE_AMOUNT),
            decide("تحويل مبلغ\nالمبلغ: 9000 SAR\nاذا لم تتم العملية من قبلك اتصل بنا"))
    }

    @Test fun theLargestAmountCountsAndALabelledBareNumberIsRiyals() {
        assertEquals(AutoReviewDecision.Ask(AskReason.LARGE_AMOUNT),
            decide("تحويل مبلغ\nالرصيد: 150 SAR\nتحويل 3,000 SAR الى حساب تجريبي"))
        assertEquals(AutoReviewDecision.Ask(AskReason.LARGE_AMOUNT), decide("Transfer\nAmount: 5,000.00\nTo: TEST PERSON"))
        assertEquals(QuietReason.SMALL_UNREADABLE, (decide("Transfer\nAmount: 45.50\nTo: TEST PERSON") as AutoReviewDecision.Quiet).reason)
    }

    @Test fun smallUnreadableMovementIsSetAsideAndLargeOneAsks() {
        assertEquals(QuietReason.SMALL_UNREADABLE,
            (decide("تحويل مبلغ\nالمبلغ: 120 SAR\nالى: حساب تجريبي") as AutoReviewDecision.Quiet).reason)
        assertEquals(AutoReviewDecision.Ask(AskReason.LARGE_AMOUNT), decide("تحويل مبلغ\nالمبلغ: 7500 SAR\nالى: حساب تجريبي"))
        // The threshold itself asks.
        assertEquals(AutoReviewDecision.Ask(AskReason.LARGE_AMOUNT), decide("تحويل مبلغ\nالمبلغ: 2000 SAR"))
        assertEquals(QuietReason.SMALL_UNREADABLE, (decide("تحويل مبلغ\nالمبلغ: 1999.99 SAR") as AutoReviewDecision.Quiet).reason)
    }

    @Test fun foreignAmountUsesTheLowerForeignThreshold() {
        assertEquals(AutoReviewDecision.Ask(AskReason.LARGE_AMOUNT), decide("Transfer\nAmount: USD 600"))
        assertEquals(QuietReason.SMALL_UNREADABLE, (decide("Transfer\nAmount: USD 40") as AutoReviewDecision.Quiet).reason)
    }

    @Test fun knownMovementWithoutAmountAsks() {
        assertEquals(AutoReviewDecision.Ask(AskReason.MOVEMENT_WITHOUT_AMOUNT),
            decide("حوالة صادرة\nالى: شخص تجريبي", family = MessageFamily.TRANSFER_OUT))
    }

    @Test fun parsedAmountWinsOverTextAndKnownMovementSkipsTheWordCheck() {
        val decision = decide("نص بدون كلمات حركة", family = MessageFamily.PURCHASE, amount = Money.of("15.00", Currency.SAR))
        assertEquals(AutoReviewDecision.Quiet(QuietReason.SMALL_UNREADABLE, Money.of("15.00", Currency.SAR)), decision)
    }

    @Test fun humanPrecedentAndUndoWin() {
        val large = "تحويل مبلغ\nالمبلغ: 7500 SAR"
        assertEquals(QuietReason.YOU_IGNORED_SIMILAR, (decide(large, ignored = true) as AutoReviewDecision.Quiet).reason)
        assertEquals(AutoReviewDecision.Ask(AskReason.YOU_COUNTED_SIMILAR), decide("تحديث بيانات", counted = true))
        assertEquals(AutoReviewDecision.Ask(AskReason.YOU_ASKED_TO_SEE), decide("تحديث بيانات", again = true))
        // An ignored sibling never hides a message the bank rules already read as a movement.
        assertEquals(AutoReviewDecision.Ask(AskReason.LARGE_AMOUNT),
            decide(large, family = MessageFamily.TRANSFER_OUT, amount = Money.of("7500", Currency.SAR), ignored = true))
    }

    @Test fun ownershipPairingBankChoiceAndRetriesAreNotThisPolicys() {
        val body = "تحديث بيانات"
        listOf(listOf("purchase_instrument_ownership_unknown"), listOf("transfer_pending_match"), listOf("ambiguous_bank_route"),
            listOf("processing_error"), listOf("parse_review_required", "instrument_ownership_unknown"),
            listOf("user_selected_bank:BANK_TEST", "parse_review_required")).forEach { reasons ->
            assertEquals(reasons.toString(), AutoReviewDecision.NotMine, decide(body, reasons = reasons))
        }
    }

    @Test fun oneTimeCodeWithoutBankMessageAsksOnlyWhenLarge() {
        val reasons = listOf(UnconfirmedOtpFinder.REASON)
        val small = "لا تشارك رمز التفعيل 1111\nتحويل لبنك محلي | مبلغ SAR 84"
        val large = "لا تشارك رمز التفعيل 2222\nتحويل لبنك محلي | مبلغ SAR 3,500"
        assertEquals(AutoReviewDecision.Quiet(QuietReason.SMALL_CODE_WITHOUT_MESSAGE, Money.of("84.0", Currency.SAR)),
            decide(small, family = MessageFamily.OTP, reasons = reasons))
        assertEquals(AutoReviewDecision.Ask(AskReason.LARGE_AMOUNT), decide(large, family = MessageFamily.OTP, reasons = reasons))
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
