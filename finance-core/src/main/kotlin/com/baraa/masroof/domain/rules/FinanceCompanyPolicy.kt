package com.baraa.masroof.domain.rules

import com.baraa.masroof.domain.model.FinancialTransaction
import com.baraa.masroof.domain.model.FinancialTransactionType
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate

/**
 * Money paid to a finance company (a lender or a pay-later service) settles a commitment the owner already has:
 * it is never a purchase and never a transfer to someone else, whichever account or card paid it.
 *
 * - A card purchase, a bill or a direct debit to one is an installment ([FinancialTransactionType.LOAN_REPAYMENT]).
 * - A bank transfer to one pays the debt itself off ([SETTLEMENT]): it leaves the account, and the month's
 *   spending leaves it out, like a credit card repayment.
 * - Money that comes in from one is the financing itself, or a payment of his returned ([FUNDED]): the account goes up and
 *   nothing was earned.
 */
object FinanceCompanyPolicy {
    /** [FinancialTransaction.categoryId] of a transfer that paid a financing off. */
    const val SETTLEMENT = "liability:settlement"

    /** [FinancialTransaction.categoryId] of money a financing put into the owner's account: the balance has it, the month's income does not. */
    const val FUNDED = "statement:financing-funded"

    /** Prefix of [FinancialTransaction.categoryId] for a debit inside a financing account that an earlier payment covered. */
    private const val INSIDE_PREFIX = "liability:inside:"

    private val NAMES = listOf(
        "emkan", "امكان", "tamara", "تمارا", "tabby", "تابي", "nayifat", "النايفات", "tasheel", "تسهيل للتمويل",
        "al yusr", "alyusr", "اليسر", "quara", "كوارا", "amlak", "املاك العالميه", "bidaya", "بدايه لتمويل",
        "tamweel aloula", "تمويل الاولى", "murabaha marina", "مرابحه مرنه", "saudi home loans", "dar al tamleek",
        "دار التمليك", "al amthal", "الامثل للتمويل", "sulfah", "سلفه", "madfu", "mispay", "ميس باي", "spotii",
        "d360 finance", "تمويل d360", "تمويل دال",
    ).map(::fold)

    /** Names that are also a person's name or an everyday word: alone inside a longer text they do not make its sender a company. */
    private val EVERYDAY = listOf("emkan", "امكان", "tamara", "تمارا", "tabby", "تابي", "tasheel", "al yusr", "alyusr", "اليسر", "amlak", "bidaya",
        "sulfah", "سلفه", "madfu").map(::fold).toSet()
    private val COMPANY_TITLES = listOf("شركه", "مؤسسه")
    private val COMPANY_WORDS = COMPANY_TITLES + listOf("finance", "financing", "company", "co", "llc")
    private val GENERIC = listOf("للتمويل", "شركه تمويل", "تمويليه", "finance co", "financing co", "finance company")
    private val NOT_LENDERS = listOf("ministry", "وزاره")

    /** The finance company a longer text names, such as a statement's line; null when it names none. */
    fun companyIn(text: String): String? = fold(text).let { folded -> NAMES.firstOrNull { containsWord(folded, it) } }

    /** True when [name] (a merchant, a beneficiary or a biller) is a finance company. */
    fun isFinanceCompany(name: String?): Boolean {
        val folded = fold(name ?: return false)
        if (folded.isBlank() || NOT_LENDERS.any { it in folded }) return false
        return NAMES.any { containsWord(folded, it) } || GENERIC.any { it in folded }
    }

    /**
     * True when [name], who sent money, is a finance company. It asks for more than [isFinanceCompany]: money from a person is
     * income whatever it was for (D-010), and a person may be called Tamara, or have "سلفة" or a lender's name written
     * beside his transfer. Such a name counts when it is all that is said, or when a company's word stands with it.
     */
    fun isLender(name: String?): Boolean {
        if (!isFinanceCompany(name)) return false
        val folded = fold(name.orEmpty())
        return GENERIC.any { it in folded } || COMPANY_WORDS.any { containsWord(folded, it) } ||
            NAMES.any { it == folded || it !in EVERYDAY && containsWord(folded, it) }
    }

    /**
     * [isLender] for a name of [words] words that a longer [text] may have cut: the company must begin inside them. One that
     * begins after them is in the note of a transfer someone else sent.
     */
    fun isLenderCutAfter(text: String, words: Int): Boolean {
        val all = text.split(' ').filter(String::isNotBlank)
        val shown = all.take(words).joinToString(" ")
        if (isLender(shown)) return true
        if (!isLender(all.joinToString(" "))) return false
        val folded = fold(all.joinToString(" "))
        val cut = fold(shown).length
        val named = NAMES.any { name ->
            occurrences(folded, name).any { at ->
                val before = folded.substring(0, at).trimEnd().substringAfterLast(' ')
                val after = folded.substring(at + name.length).trimStart().substringBefore(' ')
                val titled = before in COMPANY_TITLES
                (if (titled) at - before.length - 1 else at) < cut && (titled || name !in EVERYDAY || after in COMPANY_WORDS)
            }
        }
        return named || GENERIC.any { word ->
            val at = folded.indexOf(word)
            at >= 0 && (COMPANY_TITLES.flatMap { occurrences(folded, it) }.filter { it <= at }.maxOrNull() ?: at) < cut
        }
    }

    /** [transaction] as what money to a finance company ([asRepayment]) or from one ([asFunding]) is; otherwise unchanged. */
    fun classify(transaction: FinancialTransaction, otherNames: List<String> = emptyList(), salary: Boolean = false): FinancialTransaction =
        asRepayment(transaction, otherNames).let { if (salary) it else asFunding(it) }

    /**
     * [transaction] as the financing paid out to the owner when a finance company sent it to one of his accounts. Not for a
     * salary: he may work for one.
     */
    fun asFunding(transaction: FinancialTransaction): FinancialTransaction =
        if (transaction.type != FinancialTransactionType.EXTERNAL_TRANSFER_IN || transaction.destinationContainerId == null ||
            listOf(transaction.counterparty, transaction.merchant).none(::isLender)) transaction
        else transaction.copy(type = FinancialTransactionType.ADJUSTMENT, categoryId = FUNDED)

    /**
     * [transaction] as a commitment payment when it pays a finance company named by its merchant, its beneficiary
     * or one of [otherNames] (a biller); otherwise unchanged.
     */
    fun asRepayment(transaction: FinancialTransaction, otherNames: List<String> = emptyList()): FinancialTransaction {
        val transfer = transaction.type == FinancialTransactionType.EXTERNAL_TRANSFER_OUT
        if (!transfer && transaction.type != FinancialTransactionType.EXPENSE &&
            transaction.type != FinancialTransactionType.BILL_PAYMENT) return transaction
        if (transaction.sourceContainerId == null) return transaction
        val names = listOfNotNull(transaction.merchant, transaction.counterparty) + otherNames
        if (names.none(::isFinanceCompany)) return transaction
        return transaction.copy(
            type = FinancialTransactionType.LOAN_REPAYMENT,
            destinationContainerId = null,
            categoryId = if (transfer) SETTLEMENT else transaction.categoryId,
        )
    }

    fun isSettlement(transaction: FinancialTransaction): Boolean =
        transaction.type == FinancialTransactionType.LOAN_REPAYMENT && transaction.categoryId == SETTLEMENT

    /** Marks [transaction] as a debit an earlier payment into the same financing already counted: it counts nowhere. */
    fun markInside(transaction: FinancialTransaction): FinancialTransaction =
        if (insideOriginalType(transaction) != null) transaction
        else transaction.copy(type = FinancialTransactionType.ADJUSTMENT, categoryId = INSIDE_PREFIX + transaction.type.name)

    /** Undoes [markInside]. */
    fun unmarkInside(transaction: FinancialTransaction): FinancialTransaction {
        val original = insideOriginalType(transaction) ?: return transaction
        return transaction.copy(type = original, categoryId = null)
    }

    /** The type [transaction] had before [markInside]; null when it is not marked. */
    fun insideOriginalType(transaction: FinancialTransaction): FinancialTransactionType? {
        if (transaction.type != FinancialTransactionType.ADJUSTMENT) return null
        val name = transaction.categoryId?.takeIf { it.startsWith(INSIDE_PREFIX) }?.removePrefix(INSIDE_PREFIX) ?: return null
        return FinancialTransactionType.entries.firstOrNull { it.name == name }
    }

    private fun containsWord(text: String, word: String): Boolean = occurrences(text, word).any()

    /** Where [word] stands in [text] as a whole word. */
    private fun occurrences(text: String, word: String): Sequence<Int> = generateSequence(text.indexOf(word)) { text.indexOf(word, it + 1) }
        .takeWhile { it >= 0 }.filter { at ->
            text.getOrNull(at - 1)?.isLetterOrDigit() != true && text.getOrNull(at + word.length)?.isLetterOrDigit() != true
        }

    private fun fold(value: String): String = value.lowercase()
        .replace('إ', 'ا').replace('أ', 'ا').replace('آ', 'ا').replace('ة', 'ه').replace('ى', 'ي').replace("ـ", "")
        .replace(Regex("\\s+"), " ").trim()
}

/** One movement of a financing: money paid into it from outside ([funding]) or a debit taken inside it. */
data class LiabilityMovement(
    val id: String,
    /** The financing bank: payments into it and debits inside it share one pool. */
    val bankId: String,
    val day: LocalDate,
    val at: Instant,
    val amount: BigDecimal,
    val funding: Boolean,
)

/**
 * A financing account is fed by the owner's payments and then debits its installment, a late fee and what is left of
 * the installment from that same money. The payment was counted when it left the owner's account or card, so a debit
 * it covers is the same money seen again. Payments fill a pool per financing bank, in time order (a payment before
 * the debits of its day); a debit the pool holds is covered. A debit paid from money that reached the financing
 * account another way (a transfer between the owner's accounts) finds the pool empty and stays counted.
 */
object LiabilityFundingLedger {
    private val TOLERANCE = BigDecimal("0.01")
    const val POOL_DAYS = 31L

    fun coveredDebits(movements: List<LiabilityMovement>): Set<String> {
        val pool = hashMapOf<String, BigDecimal>()
        val fedOn = hashMapOf<String, LocalDate>()
        val covered = linkedSetOf<String>()
        val ordered = movements.sortedWith(compareBy<LiabilityMovement> { it.day }.thenBy { !it.funding }.thenBy { it.at }.thenBy { it.id })
        for (movement in ordered) {
            // What a payment left over does not wait forever: a later fee of that bank is its own money.
            val stale = fedOn[movement.bankId]?.let { it.plusDays(POOL_DAYS).isBefore(movement.day) } ?: false
            val held = if (stale) BigDecimal.ZERO else pool[movement.bankId] ?: BigDecimal.ZERO
            if (movement.funding) {
                fedOn[movement.bankId] = movement.day
                pool[movement.bankId] = held + movement.amount
            } else if (held + TOLERANCE >= movement.amount) {
                pool[movement.bankId] = (held - movement.amount).max(BigDecimal.ZERO)
                covered += movement.id
            }
        }
        return covered
    }
}
