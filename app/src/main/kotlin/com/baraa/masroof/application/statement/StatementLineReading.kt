package com.baraa.masroof.application.statement

import com.baraa.masroof.core.text.ArabicTextFolding
import com.baraa.masroof.domain.model.Bank
import com.baraa.masroof.domain.statement.BankStatementEntry
import com.baraa.masroof.domain.statement.StatementDirection
import com.baraa.masroof.domain.statement.StatementMatchPolicy.QualifiedAccount
import java.text.Normalizer

/** What a bank's own wording says one statement line is. */
enum class StatementLineKind {
    PURCHASE, CASH_WITHDRAWAL, CASH_DEPOSIT, FEE, FEE_RETURNED, BILL, CARD_PAYMENT, TRANSFER, SALARY, REFUND, LOAN,
    /** A purchase turned into installments, or one of its installments: the purchase itself was already counted. */
    INSTALLMENT_PLAN,
    OTHER,
}

/** Reads a statement line's wording: its kind, the numbers of other accounts it names, and a short name to show. */
object StatementLineReading {
    private val FEE_WORDS = Regex("رسوم|عموله|ضريبه القيمه|\\bfees?\\b|\\bvat\\b|late charge|markup")
    private val FEE_ATTACHED = Regex("vat chrg|charges *:")
    private val RETURNED = Regex("عكس|\\brevers")
    private val PLAN = Regex("\\bepp\\b|\\bdeal \\d")
    private val ATM = Regex("صراف|سحب نقدي|\\batm\\b|cash withdrawal|cash advance")
    private val SALARY = Regex("(?<![\\u0621-\\u064A])[وفبل]?(?:ال|ل)?(?:رواتب|راتب)(?![\\u0621-\\u064A])|payroll|\\bsalary\\b")
    private val CARD_PAID = Regex("credit card payment|payment received|transfer to visa|transfer to .{0,6}card|سداد بطاقه|card *:? *\\d{6}\\*+\\d{4} payment")
    private val BILL = Regex("bill payment|\\bsadad \\d|سداد فاتوره|سداد فواتير|مدفوعات حكوميه|وزاره")
    private val LOAN = Regex("loan|قسط|تمويل|murabaha")
    private val REFUND = Regex("refund|استرداد|استرجاع|مرتجع|cash ?back|reward|مكافاه")
    private val PURCHASE = Regex("شراء|نقاط بيع|\\bpos\\b|posid|mada|e-comm|e-commerce|\\bpurchase|\\blocal\\b(?!.{0,3}transfer)|\\bint\\. ")
    private val TRANSFER = Regex("حواله|تحويل|transfer|instant payment|\\bips")
    private val DEPOSIT = Regex("ايداع نقدي|cash deposit|ايداع من بطاقه|deposit from .{0,8}card")
    private val FROM_CARD = Regex("ايداع من بطاقه|deposit from .{0,8}card")
    private val INSIDE_BANK = Regex("داخلي|داخليه|internal transfer")

    private val LONG_NUMBER = Regex("(?<![\\dA-Za-z])(SA\\d{2}(\\d{2})\\d{18}|\\d{10,24})(?!\\d)")
    private val SHORT_NUMBER = Regex("(?<!\\d)\\*+ ?(\\d{4})(?!\\d)|(?<!\\d)(\\d{4}) ?\\*+(?!\\d)|(?:حساب|رقم) ?(\\d{4})(?!\\d)")
    /** IBANs of these banks also carry the accounts of a wallet that sits on them. */
    private val IBAN_BANKS = mapOf("05" to setOf("BANK_ALINMA"), "10" to setOf("BANK_SNB"), "20" to setOf("BANK_RIYAD"), "30" to setOf("BANK_ANB", "BANK_BARQ"),
        "45" to setOf("BANK_SAB"), "60" to setOf("BANK_ALJAZIRA"), "78" to setOf("BANK_STC"), "80" to setOf("BANK_ALRAJHI"), "95" to setOf("BANK_EMIRATES_NBD"))

    fun fold(text: String): String = ArabicTextFolding.foldForComparison(Normalizer.normalize(text, Normalizer.Form.NFKC)).replace('ة', 'ه')

    fun kind(entry: BankStatementEntry): StatementLineKind {
        val text = fold(entry.description)
        val credit = entry.direction == StatementDirection.CREDIT
        val own = FEE_ATTACHED.replace(text, " ")
        return when {
            entry.onCard && PLAN.containsMatchIn(text) -> StatementLineKind.INSTALLMENT_PLAN
            // A purchase line also prints its own charges; it is a fee only when nothing else is said.
            FEE_WORDS.containsMatchIn(own) && !PURCHASE.containsMatchIn(own.replace(FEE_WORDS, " ")) && !LOAN.containsMatchIn(own) ->
                if (credit || RETURNED.containsMatchIn(own)) StatementLineKind.FEE_RETURNED else StatementLineKind.FEE
            CARD_PAID.containsMatchIn(text) -> StatementLineKind.CARD_PAYMENT
            // Cash he took from his card into this account is a debt of his, like cash he put in is his own: never income.
            DEPOSIT.containsMatchIn(text) -> StatementLineKind.CASH_DEPOSIT
            ATM.containsMatchIn(text) -> StatementLineKind.CASH_WITHDRAWAL
            credit && REFUND.containsMatchIn(text) -> StatementLineKind.REFUND
            // The employer's own name may be a word of another kind (a ministry, a financing company).
            credit && !entry.onCard && SALARY.containsMatchIn(text) -> StatementLineKind.SALARY
            BILL.containsMatchIn(text) -> StatementLineKind.BILL
            LOAN.containsMatchIn(text) -> StatementLineKind.LOAN
            PURCHASE.containsMatchIn(text) -> if (credit) StatementLineKind.REFUND else StatementLineKind.PURCHASE
            TRANSFER.containsMatchIn(text) -> StatementLineKind.TRANSFER
            entry.onCard -> if (credit) StatementLineKind.REFUND else StatementLineKind.PURCHASE
            else -> StatementLineKind.OTHER
        }
    }

    /** The wording kept with a movement says it was a salary, and not one that was returned. */
    fun namesSalary(name: String?): Boolean = name != null && fold(name).let { SALARY.containsMatchIn(it) && !REFUND.containsMatchIn(it) && !RETURNED.containsMatchIn(it) }

    /** Money that came into an account from the owner's credit card. */
    fun fromHisCard(wording: String?): Boolean = wording != null && FROM_CARD.containsMatchIn(fold(wording))

    /**
     * The bank whose code stands right before one of the owner's names: a bank writes «SA<code> <sender>», so the money
     * came from his own account there. Null when the name follows anything else, for it may be the one it reached, and
     * when another father's name stands inside it: others share his first name and his family's.
     */
    fun sentByOwnerFrom(entry: BankStatementEntry, ownerNames: Set<String>): Bank? {
        val printed = tokens(entry)
        val names = ownerNames.map(::words).filter { it.size >= 2 }
        fun his(after: List<String>): Boolean = names.any { own ->
            val family = after.take(OWNER_NAME_WORDS + 1).indexOf(own.last())
            after.firstOrNull() == own.first() && family >= 1 &&
                (family == 1 || names.any { it.size > 2 && it.first() == own.first() && it.last() == own.last() && sameSpelling(it[1], after[1]) })
        }
        return printed.indices.firstNotNullOfOrNull { i ->
            val bank = printed[i].let { BANK_CODE.matchEntire(it) }?.let { BANK_CODES[it.groupValues[1]] } ?: return@firstNotNullOfOrNull null
            Bank(bank).takeIf { his(printed.drop(i + 1)) }
        }
    }

    /** Banks write one Arabic name in different Latin vowels: its consonants tell it. */
    private fun sameSpelling(a: String, b: String): Boolean {
        fun consonants(word: String) = word.filterNot { it in "aeiouy" }.replace(Regex("(.)\\1+"), "$1")
        return a == b || consonants(a).let { it.length >= 3 && it == consonants(b) }
    }

    private val BANK_CODE = Regex("(?:sa)?([a-z]{4})(?:sa[a-z0-9]{2,5})?")
    /** The banks' international codes, as transfers print them. */
    private val BANK_CODES = mapOf("ebil" to "BANK_EMIRATES_NBD", "inma" to "BANK_ALINMA", "ncbk" to "BANK_SNB", "rjhi" to "BANK_ALRAJHI", "sabb" to "BANK_SAB",
        "ribl" to "BANK_RIYAD", "arnb" to "BANK_ANB", "bjaz" to "BANK_ALJAZIRA", "albi" to "BANK_ALBILAD", "bsfr" to "BANK_BSF")

    /** The line is worded as a transfer, whatever it paid. */
    fun isTransfer(entry: BankStatementEntry): Boolean = TRANSFER.containsMatchIn(fold(entry.description))

    /** One of the owner's other accounts or cards that a line names; [sure] when the whole number is printed, not its last four alone. */
    data class NamedOwn(val account: QualifiedAccount, val sure: Boolean)

    fun ownNamed(entry: BankStatementEntry, kind: StatementLineKind, own: Collection<QualifiedAccount>): NamedOwn? {
        val text = Normalizer.normalize(entry.description, Normalizer.Form.NFKC)
        val others = own.filter { it != entry.account && it.accountMasked.filter(Char::isDigit).length >= 4 }
        val long = LONG_NUMBER.findAll(text).map { it.value to it.groupValues[2] }.toList()
        fun single(found: List<QualifiedAccount>) = found.distinct().singleOrNull()
        if (kind == StatementLineKind.CARD_PAYMENT) {
            val cards = others.filter { it.card && it.bank == entry.bank }
            val printed = long.map { it.first } + Regex("\\d{6}\\*+(\\d{4})").findAll(text).map { it.groupValues[1] }
            return single(cards.filter { card -> printed.any { it.endsWith(card.accountMasked) } })?.let { NamedOwn(it, true) }
        }
        if (kind != StatementLineKind.TRANSFER && kind != StatementLineKind.OTHER && kind != StatementLineKind.SALARY) return null
        val inside = INSIDE_BANK.containsMatchIn(fold(text))
        val accounts = others.filter { !it.card && (it.bank == entry.bank) == inside }
        single(accounts.filter { account -> long.any { (number, code) ->
            number.endsWith(account.accountMasked) && (code.isEmpty() || IBAN_BANKS[code]?.contains(account.bank.id) == true)
        } })?.let { return NamedOwn(it, true) }
        val short = SHORT_NUMBER.findAll(text).map { match -> match.groupValues.drop(1).first { it.isNotEmpty() } }.toSet()
        return single(accounts.filter { it.accountMasked.takeLast(4) in short })?.let { NamedOwn(it, false) }
    }

    /** True when the line prints one of the owner's full names, in either order of the letters a PDF may keep. */
    fun namesOwner(entry: BankStatementEntry, ownerNames: Set<String>): Boolean {
        if (ownerNames.isEmpty()) return false
        val words = words(entry.description)
        return ownerNames.any { name -> words(name).let { own -> own.size >= 2 && own.first() in words && own.last() in words } }
    }

    /**
     * The other party of a transfer is the owner himself: his name, from its first word, is what the line prints as a
     * name. A child carries the father's whole name after his own, so the word before must be the bank's wording: one
     * that [leadsIn] many different words.
     */
    fun partyIsOwner(entry: BankStatementEntry, ownerNames: Set<String>, leadsIn: (String) -> Boolean): Boolean {
        val printed = tokens(entry)
        return ownerNames.any { name ->
            val own = words(name)
            own.size >= 2 && printed.indices.any { i -> printed[i] == own.first() && own.last() in printed.drop(i + 1).take(OWNER_NAME_WORDS) &&
                (i == 0 || printed[i - 1].any(Char::isDigit) || leadsIn(printed[i - 1])) }
        }
    }

    /**
     * The statement's heading prints the owner's name as the holder's. A child's name holds the father's after his own, so
     * the name must open its line or follow what a bank writes before a holder's name.
     */
    fun headingNamesOwner(heading: String, ownerNames: Set<String>): Boolean = heading.lines().any { line ->
        val printed = fold(line).split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length > 1 }
        ownerNames.any { name ->
            val own = words(name)
            fun named(words: List<String>) = own.size >= 2 && words.indices.any { i -> words[i] == own.first() && own.last() in words.drop(i + 1).take(OWNER_NAME_WORDS) &&
                (i == 0 || words[i - 1].any(Char::isDigit) || HOLDER.matches(words[i - 1])) }
            named(printed)
        }
    }

    private val HOLDER = Regex("name|holder|customer|client|account|owner|mr|mrs|ms|dear|to|اسم|الاسم|العميل|عميل|صاحب|الحساب|السيد|السيده|حامل|البطاقه|المحترم|الساده")

    /** The line's words and numbers in their order. */
    fun tokens(entry: BankStatementEntry): List<String> = fold(entry.description).split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length > 1 }

    private const val OWNER_NAME_WORDS = 5

    private fun words(text: String) = fold(text).split(Regex("[^\\p{L}]+")).filter { it.length > 1 }.distinct()

    private val NOISE = Regex("(?i)(?:vat chrg|charges|chnl|posid|bic|card|ref|sadad|exchange rate|currency) *:?|\\b(?:SAR|USD|EUR|AED)\\b|online channel|\\bLOCAL\\b|\\bE-COMM(?:ERCE)?\\b|\\bINT\\.|شراء عبر نقاط بيع *-? *(?:مدى)?|رقم المرجع|تاريخ الاستحقاق|[-+]?\\d[\\d,./:*-]*")
    private val CODE = Regex("(?<!\\p{L})(?=\\S*\\d)\\S{5,}")

    /** A name fit to show: the wording without its references, codes, dates and amounts. */
    fun name(entry: BankStatementEntry): String? =
        said(entry).take(NAME_WORDS).joinToString(" ").take(NAME_LENGTH).trim().takeIf { name -> name.count(Char::isLetter) >= 2 }

    /** The [name] with the few words after it, so one that a long line cut in its middle is still whole. Never shown. */
    fun wholeName(entry: BankStatementEntry): String = said(entry).take(NAME_WORDS + CUT_WORDS).joinToString(" ")

    private fun said(entry: BankStatementEntry): List<String> {
        val text = Normalizer.normalize(entry.description, Normalizer.Form.NFKC)
        return NOISE.replace(CODE.replace(text, " "), " ").replace(Regex("[*<>|_،,:()\\-]+"), " ").replace(Regex("\\s+"), " ").trim().split(' ')
    }

    /** How many words of a line are the name of who sent or got its money; what comes after them may be a note. */
    const val NAME_WORDS = 6
    private const val CUT_WORDS = 3
    private const val NAME_LENGTH = 48
}
