package com.baraa.masroof.application.patterns

import com.baraa.masroof.data.patterns.MessagePatternConfigurationCodec
import com.baraa.masroof.engine.bank.Interpretation
import com.baraa.masroof.engine.bank.MessageFamily
import com.baraa.masroof.engine.bank.MessageInput
import com.baraa.masroof.engine.bank.ParseStatus
import com.baraa.masroof.engine.bank.patterns.PatternAccountBinding
import com.baraa.masroof.engine.bank.patterns.PatternAccountRole
import com.baraa.masroof.engine.bank.patterns.PatternFactInterpreter
import com.baraa.masroof.finance.value.BankId
import com.baraa.masroof.finance.value.Currency
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File
import java.time.Instant

/** Invented account 0678…2345, written by the bank's Arabic line with its ending first: «345*067». */
class SnbMiddleMaskReadingTest {
    private fun read(rule: String, field: String?, body: String, last4: String = "2345"): Interpretation {
        val bundled = MessagePatternConfigurationCodec.decode(File("src/main/assets/bank-patterns/BANK_SNB.patterns.json").readText())
        val bank = bundled.banks.single()
        val pattern = bank.currentPatterns.single { it.id == rule }
        val incoming = pattern.factContract!!.family == MessageFamily.TRANSFER_IN
        val linked = pattern.copy(revision = pattern.revision + 1, factContract = pattern.factContract!!.copy(version = 2, currency = Currency.SAR,
            accountBindings = listOf(PatternAccountBinding(if (incoming) PatternAccountRole.DESTINATION else PatternAccountRole.SOURCE,
                BankId("BANK_SNB"), last4, field, field?.let { last4.takeLast(3) }))))
        return PatternFactInterpreter(bundled.copy(banks = listOf(bank.copy(patterns = bank.patterns + linked)))).interpretRouted(
            MessageInput("fictional", "SNB-AlAhli", body, Instant.parse("2026-11-08T15:39:00Z"), true), BankId("BANK_SNB"))
    }

    private val installment = "خصم قسط تمويل\nمن 345*067\nالقسط 640 SAR\nالمبلغ المتبقي 9200.50 SAR\nلـ تمويل شخصي\nفي 08/11/26 04:42"
    private val fine = "مدفوعات وزارة الداخلية\nمن 345*067\nمبلغ 75 SAR\nالجهة المخالفات المرورية\nالخدمة خدمة الاختبار\nرقم الفاتورة 5550001112\nفي 08/11/26 20:26"

    @Test fun theEndingWrittenFirstNamesTheSetUpAccount() {
        val paid = read("snb.installment", null, installment)
        assertEquals(paid.diagnostics.toString(), ParseStatus.SUCCESS, paid.status)
        assertEquals("2345", paid.facts.sourceAccount?.maskedNumber)
        val deposit = read("snb.transfer-in", null, "حوالة واردة داخلية\nمبلغ 90 SAR\nحساب 345*067\nفي 08/11/26 21:21")
        assertEquals("2345", deposit.facts.destinationAccount?.maskedNumber)
    }

    @Test fun anotherAccountsMaskIsNeverTakenAsTheSetUpOne() {
        val other = read("snb.installment", null, installment, last4 = "2999")
        assertEquals(ParseStatus.REVIEW_REQUIRED, other.status)
        assertNull(other.facts.sourceAccount)
    }

    @Test fun aBillLinkedByItsReferencePostsFromTheAccountAndACardBillStaysOnItsCard() {
        val bill = read("snb.bill", "source_account", fine)
        assertEquals(bill.diagnostics.toString(), ParseStatus.SUCCESS, bill.status)
        assertEquals("2345", bill.facts.sourceAccount?.maskedNumber)
        val byCard = read("snb.bill", "source_account", "سداد فاتورة\nبطاقة ائتمانية **8765\nمبلغ 61.00 SAR\nمفوتر 905\nفي 08/11/26 02:46")
        assertEquals(byCard.diagnostics.toString(), ParseStatus.SUCCESS, byCard.status)
        assertNull(byCard.facts.sourceAccount)
        assertEquals("8765", byCard.facts.card?.last4)
    }
}
