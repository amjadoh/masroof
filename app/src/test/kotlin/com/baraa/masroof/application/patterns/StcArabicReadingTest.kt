package com.baraa.masroof.application.patterns

import com.baraa.masroof.data.patterns.MessagePatternConfigurationCodec
import com.baraa.masroof.engine.bank.Interpretation
import com.baraa.masroof.engine.bank.MessageFamily
import com.baraa.masroof.engine.bank.MessageInput
import com.baraa.masroof.engine.bank.MoneyDirection
import com.baraa.masroof.engine.bank.ParseStatus
import com.baraa.masroof.engine.bank.patterns.PatternFactContract
import com.baraa.masroof.engine.bank.patterns.PatternFactInterpreter
import com.baraa.masroof.finance.value.BankId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.Instant

/** STC Bank's Arabic layouts with invented shops, people, cards and amounts. */
class StcArabicReadingTest {
    private val configuration = MessagePatternConfigurationCodec.decode(
        File("src/main/assets/bank-patterns/BANK_STC.patterns.json").readText())

    private fun read(body: String, approved: Pair<String, PatternFactContract>? = null): Interpretation {
        val banks = configuration.banks.map { bank -> bank.copy(patterns = bank.patterns.map {
            if (it.id == approved?.first) it.copy(factContract = approved.second) else it }) }
        return PatternFactInterpreter(configuration.copy(banks = banks)).interpretRouted(
            MessageInput("fictional", "STC Bank", body, Instant.parse("2026-10-12T15:06:00Z"), true), BankId("BANK_STC"))
    }

    @Test fun aCardPurchaseReadsByItselfInBothTitles() {
        for (title in listOf("شراء mada (Atheer)", "شراء ***4545")) {
            val result = read("$title\nعبر:*4545\nبـ:37 SAR\nمن: متجر الاختبار\nفي: 12/10/26 18:06")
            assertEquals("$title ${result.diagnostics}", ParseStatus.SUCCESS, result.status)
            assertEquals(MessageFamily.PURCHASE, result.facts.family)
            assertEquals("37.00", result.facts.amount?.amount?.toPlainString())
            assertEquals("4545", result.facts.card?.last4)
            assertEquals("متجر الاختبار", result.facts.merchant)
        }
    }

    @Test fun aPurchaseWhoseTitleAloneNamesTheCardStillFindsIt() {
        val result = read("شراء ***4545\nبـ:37.50 SAR\nمن: متجر الاختبار\nفي: 12/10/26 18:06")
        assertEquals(result.diagnostics.toString(), ParseStatus.SUCCESS, result.status)
        assertEquals("4545", result.facts.card?.last4)
    }

    @Test fun aDeclinedPurchaseAndACodeNeverCount() {
        val body = "عبر:*4545\nبـ:37 SAR\nمن: متجر الاختبار\nفي: 12/10/26 18:06"
        for (text in listOf("رصيد غير كافي\nشراء\n$body", "رصيد غير كافي\n$body", "شراء mada (Atheer)\nرصيد غير كافي\n$body")) {
            assertTrue(text, read(text).status != ParseStatus.SUCCESS)
        }
        assertEquals(ParseStatus.NON_FINANCIAL, read("رمز التحقق: 0000\nشراء\n$body").status)
    }

    @Test fun theSendersBankLineIsNeverTakenAsHisName() {
        val contract = "stc-sarie-in-lines-ar" to PatternFactContract(MessageFamily.TRANSFER_IN, MoneyDirection.INCOMING,
            currency = com.baraa.masroof.finance.value.Currency.SAR, version = 2, contextReferences = setOf("counterparty_bank", "destination_account"))
        fun body(first: String, second: String) = "حوالة واردة (سريع)\n415.00 رس\nمن $first\nمن $second\nحساب *772\n10-10-2026 18:14\nمرجع *QX13"
        assertEquals("فلان بن فلان الاختبار", read(body("TESTBANK", "فلان بن فلان الاختبار"), contract).facts.counterparty)
        assertEquals("فلان بن فلان الاختبار", read(body("فلان بن فلان الاختبار", "TESTBANK"), contract).facts.counterparty)
        assertEquals("فلان بن فلان الاختبار", read(body("مصرف الاختبار", "فلان بن فلان الاختبار"), contract).facts.counterparty)
        // The currency is written in more than one way.
        for (currency in listOf("ر.س", "SAR", "SR")) assertEquals("415.00",
            read(body("TESTBANK", "فلان الاختبار").replace("رس", currency), contract).facts.amount?.amount?.toPlainString())
        // The older form with the word «بنك» keeps its own definition; the two never conflict.
        val older = PatternFactInterpreter(configuration).previewRouted(MessageInput("fictional", "STC Bank",
            "حوالة واردة (سريع)\n415.00 رس\nمن فلان الاختبار\nمن بنك الاختبار\nحساب *772\n10-10-2026 18:14\nمرجع *QX13",
            Instant.parse("2026-10-12T15:06:00Z"), true), BankId("BANK_STC"))
        assertEquals(listOf("stc-sarie-in-rs"), older.matches.map { it.first.id })
    }

    @Test fun anAtmWithdrawalKeepsItsFeeBesideTheAmount() {
        val result = read("سحب صراف آلي\nالبطاقة: ***4545؛ VISA\nالمبلغ: 300 SAR\nالرسوم: 7 SAR\nفي: TESTBK00112233 MAKKAH\nبتاريخ: 12/10/26 18:06")
        assertEquals(MessageFamily.WITHDRAWAL, result.facts.family)
        assertEquals("300.00", result.facts.amount?.amount?.toPlainString())
        assertEquals("7.00", result.facts.transferFee?.amount?.toPlainString())
        assertEquals("4545", result.facts.card?.last4)
        // Until the bank's account is set up nothing says where the fee left, so it waits.
        assertEquals(listOf("MISSING_SOURCE_ROLE"), result.diagnostics.map { it.code }.filter { it != "DURABLE_RECEIPT_TIME" }.distinct())
        assertNull(read("سحب صراف آلي\nالبطاقة: ***4545؛ VISA\nالمبلغ: 300 SAR\nالرسوم: 0 SAR\nفي: TEST\nبتاريخ: 12/10/26 18:06").facts.transferFee)
    }

    @Test fun onlinePurchasesAndTheirRefundsAndReversalsRead() {
        fun online(title: String) = read("$title\nمبلغ العملية 41.90 SAR\nلدى متجر الاختبار\nالدفع عبر الإنترنت\nرقم الحساب ******7123\nتاريخ العملية 12/10/2026 الوقت 18:06")
        val bought = online("عملية شراء اون لاين")
        assertEquals(bought.diagnostics.toString(), ParseStatus.SUCCESS, bought.status)
        assertEquals(MessageFamily.PURCHASE, bought.facts.family)
        assertEquals("7123", bought.facts.sourceAccount?.maskedNumber)
        assertEquals("متجر الاختبار", bought.facts.merchant)
        val returned = online("استرجاع شراء اون لاين")
        assertEquals(returned.diagnostics.toString(), ParseStatus.SUCCESS, returned.status)
        assertEquals(MessageFamily.REFUND, returned.facts.family)
        assertEquals("7123", returned.facts.destinationAccount?.maskedNumber)
        val reversed = read("عكس عملية\nالى: فلان الاختبار\n6 SAR :المبلغ\nفي: متجر الاختبار\nبتاريخ: 12/10/26 18:06")
        assertEquals(MessageFamily.REFUND, reversed.facts.family)
        assertEquals("6.00", reversed.facts.amount?.amount?.toPlainString())
    }

    @Test fun aFeeIsDatedByItsOwnLine() {
        val fee = read("خصم رسوم\nالسبب: إصدار بطاقة وضريبة\nالمبلغ: 11.5 ر.س\nمن: 4545\nبتاريخ: 2026-10-12 18:06:00")
        assertEquals(listOf("MISSING_SOURCE_ROLE"), fee.diagnostics.map { it.code }.distinct())
        assertEquals(MessageFamily.FEE, fee.facts.family)
        assertEquals("11.50", fee.facts.amount?.amount?.toPlainString())
        assertEquals("2026-10-12T18:06", fee.facts.occurredAtLocal.toString())
    }

    @Test fun financingSentencesReadAfterAGreetingAndNoticesAreNotMovements() {
        for (greeting in listOf("مرحبا فلان\n", "مرحباً فلان الاختبار،\n\n", "مرحبا فلان، ")) {
            val paid = read("${greeting}تم سداد دفعة التمويل [منتج الاختبار] بمبلغ 210.75 رس بنجاح!")
            assertEquals(greeting, MessageFamily.FINANCING_INSTALLMENT, paid.facts.family)
            assertEquals("210.75", paid.facts.amount?.amount?.toPlainString())
            assertEquals(com.baraa.masroof.engine.bank.LoanType.PERSONAL, paid.facts.loanType)
            val granted = read("${greeting}تم قبول تمويلك بنجاح! راح يتم إيداع مبلغ بقيمة 2400.5 ر.س في حسابك الأساسي خلال دقايق.")
            assertEquals(greeting + granted.diagnostics, ParseStatus.NON_FINANCIAL, granted.status)
            assertNull(granted.facts.amount)
            assertEquals("2400.50", granted.facts.outstandingBalance?.amount?.toPlainString())
        }
        assertEquals(ParseStatus.NON_FINANCIAL, read("تم تنشيط المستفيد: فلان الاختبار").status)
        // The same words about something that did not happen prove nothing.
        assertTrue(read("مرحبا فلان\nلم تم سداد دفعة التمويل [منتج] بمبلغ 210.75 رس").status != ParseStatus.SUCCESS)
    }

    @Test fun zerosPastTheSecondDecimalAreTheSameAmountAndOtherDigitsAreNot() {
        fun bought(amount: String) = read("شراء mada (Atheer)\nعبر:*4545\nبـ:$amount SAR\nمن: متجر الاختبار\nفي: 12/10/26 18:06")
        assertEquals("37.50", bought("37.5000").facts.amount?.amount?.toPlainString())
        assertTrue(bought("37.505").status != ParseStatus.SUCCESS)
    }

    /** The user taught this purchase himself before the app had a rule for it: his definition reads it, with no conflict. */
    @Test fun aFormatTheUserTaughtAndApprovedWinsOverTheRuleThatCameLater() {
        val body = "شراء mada (Atheer)\nعبر:*4545\nبـ:37 SAR\nمن: متجر الاختبار\nفي: 12/10/26 18:06"
        val taught = com.baraa.masroof.engine.bank.patterns.SavedMessagePattern.fromChoices("mine", "BANK_STC", "STC Bank", "PURCHASE", body,
            listOf("card" to "*4545", "amount" to "37 SAR", "merchant" to "متجر الاختبار", "occurred_at" to "12/10/26 18:06").map { (field, value) ->
                com.baraa.masroof.engine.bank.patterns.FieldChoice(field, body.indexOf(value), body.indexOf(value) + value.length) })
            .copy(factContract = PatternFactContract(MessageFamily.PURCHASE, MoneyDirection.OUTGOING, cardBank = BankId("BANK_STC")))
        val bank = configuration.banks.single().let { it.copy(patterns = it.patterns + taught) }
        val result = PatternFactInterpreter(configuration.copy(banks = listOf(bank))).interpretRouted(
            MessageInput("fictional", "STC Bank", body.replace("37 SAR", "41 SAR"), Instant.parse("2026-10-12T15:06:00Z"), true), BankId("BANK_STC"))
        assertEquals(result.diagnostics.toString(), ParseStatus.SUCCESS, result.status)
        assertEquals("mine", result.patternProvenance?.patternId)
        assertEquals("41.00", result.facts.amount?.amount?.toPlainString())
    }

    @Test fun spacesAtTheEndOfALineDoNotChangeTheFormat() {
        val body = "حوالة واردة محلية \n845SR \nمن فلان الاختبار \nمن TESTBANK\nمن661 \n15-10-2026 10:05"
        val matches = PatternFactInterpreter(configuration).previewRouted(
            MessageInput("fictional", "STC Bank", body, Instant.parse("2026-10-15T07:05:00Z"), true), BankId("BANK_STC")).matches
        assertEquals(listOf("stc-local-in-ar"), matches.map { it.first.id })
        assertEquals("845SR", matches.single().second.fields.getValue("amount").raw)
    }

    @Test fun aWithdrawalWithTheShortCurrencyWordReads() {
        val result = read("سحب صراف\nبـ:Mada *4545\nبـ:200 رس\nفي: 12/10/26 18:06")
        assertEquals("200.00", result.facts.amount?.amount?.toPlainString())
        assertNull(result.diagnostics.firstOrNull { it.code == "MISSING_POSITIVE_PRINCIPAL" })
    }
}
