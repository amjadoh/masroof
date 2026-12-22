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

    @Test fun aWithdrawalWithTheShortCurrencyWordReads() {
        val result = read("سحب صراف\nبـ:Mada *4545\nبـ:200 رس\nفي: 12/10/26 18:06")
        assertEquals("200.00", result.facts.amount?.amount?.toPlainString())
        assertNull(result.diagnostics.firstOrNull { it.code == "MISSING_POSITIVE_PRINCIPAL" })
    }
}
