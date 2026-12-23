package com.baraa.masroof.domain.statement

import com.baraa.masroof.core.money.Money
import com.baraa.masroof.domain.model.Bank
import java.io.InputStream
import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalDateTime

/**
 * Canonical statement CSV, version [CanonicalStatementFormat.VERSION].
 *
 * The contract lives here so the screen cannot invent columns. A file is one
 * UTF-8 comma-separated table. The optional first record is the directive
 * `# masroof-statement-v1`. The next directives are required and are the only
 * coverage period: `# periodStart=YYYY-MM-DD` and `# periodEnd=YYYY-MM-DD`.
 * Coverage is not taken from the first or last movement. A file with no
 * movement rows names its account with `# bankId=` and `# accountMasked=`.
 * The header row names columns; order does not matter. Movement rows are optional.
 *
 * Required headers: `bankId`, `accountMasked`, `bookedAt`, `direction`,
 * `amount`, `currency`, `description`.
 *
 * Optional headers: `reference`, `openingBalance`, `openingBalanceCurrency`,
 * `closingBalance`, `closingBalanceCurrency`.
 *
 * `bankId` is an existing [Bank] id such as `BANK_ALJAZIRA`. `UNKNOWN` and any
 * id outside the caller-supplied known set are rejected. The bank is never
 * inferred from the account suffix.
 *
 * `accountMasked` is the exact suffix stored by
 * [com.baraa.masroof.domain.ids.FinancialContainerIdFactory.accountId]:
 * `account:<bankId>:<accountMasked>`. A shared last4 is not an identity.
 *
 * `bookedAt` is an offset-less ISO-8601 local date (`YYYY-MM-DD`) or local
 * date-time (`YYYY-MM-DDTHH:MM:SS` with optional fraction). It is civil time in
 * [com.baraa.masroof.domain.assembly.BankTransactionTimePolicy]. AlJazira is
 * `Asia/Riyadh`. An offset or `Z` is rejected. A date-only value matches that
 * civil date. A date-time also requires the ledger clock to fall inside
 * [StatementMatchPolicy.BOOKING_TIME_WINDOW].
 *
 * `reference`, when present, matches only a ledger side that carries exactly
 * that one comparable reference. It does not match a same-day amount whose
 * ledger reference is missing or different. See [StatementMatchPolicy].
 *
 * `direction` is `DEBIT` or `CREDIT`. `amount` is a non-negative exact decimal
 * with at most two non-zero fractional digits. `currency` is an ISO code the
 * app already models. Spreadsheet formulas are rejected and never evaluated.
 *
 * Every movement date must fall inside that inclusive coverage period. A row
 * outside it is rejected. Ledger rows for the statement accounts are compared
 * across the whole period, including days with no statement movement.
 *
 * Opening and closing balances are optional exact decimals with their own ISO
 * currency. They are repeated facts for one bank account, not movement lines.
 * This comparison does not rebuild a running balance from SMS.
 *
 * The parser streams with [CanonicalStatementFormat.MAX_BYTES] and
 * [CanonicalStatementFormat.MAX_DATA_ROWS]. It keeps text in memory for the
 * comparison only. It does not upload, sync, log raw statement text, or write
 * a temp file.
 */
object CanonicalStatementFormat {
    const val VERSION: Int = 1
    const val VERSION_DIRECTIVE: String = "# masroof-statement-v1"
    const val PERIOD_START_DIRECTIVE: String = "# periodStart="
    const val PERIOD_END_DIRECTIVE: String = "# periodEnd="
    const val BANK_ID_DIRECTIVE: String = "# bankId="
    const val ACCOUNT_MASKED_DIRECTIVE: String = "# accountMasked="
    /** What the account just declared holds at the end of the period. */
    const val CLOSING_BALANCE_DIRECTIVE: String = "# closingBalance="
    /** `firstDue;count;amount;name` of a financing the account just declared pays. Amounts that differ: `a|b|c`. */
    const val INSTALLMENTS_DIRECTIVE: String = "# installments="
    const val MAX_INSTALLMENTS: Int = 480
    /** The moment, in the phone's zone, of every `actual` line after it. */
    const val ACTUAL_AT_DIRECTIVE: String = "# actualAt="
    /** `bankId;accountMasked;amount` */
    const val ACTUAL_BALANCE_DIRECTIVE: String = "# actualBalance="
    /** `bankId;loanType;amount` still to pay */
    const val ACTUAL_LOAN_DIRECTIVE: String = "# actualLoan="
    /** `bankId;loanType` with nothing left to pay */
    const val CLOSED_LOAN_DIRECTIVE: String = "# loanClosed="
    /** `TAMARA` or `TABBY`, and how many: the orders after it are all it still has. */
    const val PAY_LATER_DIRECTIVE: String = "# payLater="
    /** `store;next;count;amount;nextDue;remaining` */
    const val ORDER_DIRECTIVE: String = "# order="
    /** `bankId;last4;currency;amount` */
    const val ACTUAL_PREPAID_DIRECTIVE: String = "# actualPrepaid="
    const val MAX_BYTES: Long = 1_048_576L
    const val MAX_DATA_ROWS: Int = 5_000
    const val MAX_AMOUNT_PLAIN: String = "1000000000.00"
    const val MAX_DESCRIPTION_LENGTH: Int = 500
    const val MAX_REFERENCE_LENGTH: Int = 128

    val REQUIRED_HEADERS: Set<String> = setOf(
        "bankId",
        "accountMasked",
        "bookedAt",
        "direction",
        "amount",
        "currency",
        "description",
    )

    val OPTIONAL_HEADERS: Set<String> = setOf(
        "reference",
        "openingBalance",
        "openingBalanceCurrency",
        "closingBalance",
        "closingBalanceCurrency",
    )

    val HEADERS: Set<String> = REQUIRED_HEADERS + OPTIONAL_HEADERS
}

enum class StatementRejection {
    OVERSIZED,
    TRUNCATED,
    UNRECOGNIZED,
    AMBIGUOUS_HEADER,
    UNSUPPORTED_SEPARATOR,
    DUPLICATE_ROW,
    OUT_OF_RANGE,
    UNKNOWN_BANK,
    FORMULA,
    UNREADABLE,
    UNOWNED_ACCOUNT,
    /** The file opens only with a password. */
    ENCRYPTED,
    /** The pages are pictures: there is no text to read. */
    IMAGE_ONLY,
    /** Another app may hand over a bank's PDF and nothing else; the rest is picked by the owner himself. */
    SHARED_NOT_PDF,
    /** The figures in it are of a time that has not come. */
    ACTUALS_IN_FUTURE,
    /** Another picked file holds newer figures. */
    ACTUALS_OLDER,
    /** A ZIP with too many files, or files too large once opened. */
    ARCHIVE_TOO_BIG,
    ARCHIVE_EMPTY,
    /** A ZIP inside the ZIP is not opened. */
    ARCHIVE_NESTED,
    /** Its name inside the ZIP points outside of it. */
    ARCHIVE_UNSAFE_NAME,
    /** The movements do not give the balances or totals the statement prints. */
    DOES_NOT_ADD_UP,
}

/**
 * One movement from a canonical statement. Text stays in memory for the session.
 */
data class BankStatementEntry(
    val lineNumber: Int,
    val bank: Bank,
    val accountMasked: String,
    val bookedDate: LocalDate,
    val bookedAtTime: LocalDateTime?,
    val bookedAtRaw: String,
    val direction: StatementDirection,
    val amount: Money,
    val description: String,
    val reference: String?,
    /** The line is on a credit card's statement, and [accountMasked] is that card's last four digits. */
    val onCard: Boolean = false,
) {
    val account: StatementMatchPolicy.QualifiedAccount get() = StatementMatchPolicy.QualifiedAccount(bank, accountMasked.trim(), onCard)
}

/** Inclusive civil coverage of one statement file. Not derived from movement dates. */
data class StatementCoverage(
    val periodStart: LocalDate,
    val periodEnd: LocalDate,
) {
    init {
        require(!periodEnd.isBefore(periodStart)) { "Coverage period ends before it starts" }
    }
}

data class StatementAccountBalance(
    val bank: Bank,
    val accountMasked: String,
    val opening: Money?,
    val closing: Money?,
)

data class ParsedBankStatement(
    val formatVersion: Int,
    val coverage: StatementCoverage,
    /**
     * Accounts named by `# bankId` / `# accountMasked` directives.
     * Empty when every account is named by a movement row.
     */
    val accounts: List<StatementMatchPolicy.QualifiedAccount> = emptyList(),
    val entries: List<BankStatementEntry>,
    val balances: List<StatementAccountBalance>,
    /** What the statement's own figures proved; null for a file that states no balances. */
    val proof: StatementProof? = null,
    val installments: List<StatementInstallments> = emptyList(),
    /** When the bank made the file, if it says: what moved later is not in it, whatever period it prints. */
    val madeAt: java.time.Instant? = null,
    /** What the owner's banks and services show at one moment, when a table made for this app gives it. */
    val actuals: StatementActuals? = null,
)

/** The balance before the first movement and after the last one; for a card, what was owed on it. Either may be negative. */
data class StatementProof(val opening: BigDecimal, val closing: BigDecimal)

sealed interface StatementParseResult {
    data class Accepted(val statement: ParsedBankStatement) : StatementParseResult

    /**
     * [named]: the account or card the statement is about, when it could be told but is not one of the owner's.
     * [heading]: what the statement prints above its movements, to see whose it is.
     * [declared]: a table made for this app declares [named] as the owner's.
     */
    data class Rejected(val reason: StatementRejection, val named: StatementMatchPolicy.QualifiedAccount? = null, val heading: String = "",
        val declared: Boolean = false) : StatementParseResult
}

/** Dated payments of a financing the account pays, as the file defines them: the first on [firstDue], then the same day each month. */
data class StatementInstallments(val account: StatementMatchPolicy.QualifiedAccount, val name: String, val firstDue: LocalDate, val amounts: List<Money>)

/**
 * The truth at [at] as the owner read it in his banks' own apps: it starts every later figure. [payLater] is, for each
 * service in it, the whole list of orders still to pay; what is not on the list is over.
 */
data class StatementActuals(val at: java.time.Instant, val balances: Map<StatementMatchPolicy.QualifiedAccount, BigDecimal> = emptyMap(),
    val loans: Map<Pair<Bank, String>, BigDecimal> = emptyMap(), val payLater: Map<String, List<ActualOrder>> = emptyMap(), val prepaid: List<ActualPrepaid> = emptyList(),
    /** Loans with nothing left to pay. */
    val closedLoans: Set<Pair<Bank, String>> = emptySet())

/** The payments [next] to [count] of one order, monthly from [nextDue]; the last takes what is left of [remaining]. */
data class ActualOrder(val store: String, val next: Int, val count: Int, val amount: Money, val nextDue: LocalDate, val remaining: Money)

/** Money on a prepaid card, in one of its currencies. It is his, and it is not cash in an account. */
data class ActualPrepaid(val bank: Bank, val last4: String, val amount: Money,
    /** When it was read: it does not follow what is spent or added since. */
    val at: java.time.Instant? = null)

/** Reads one canonical CSV. Implementations must not persist the file. */
fun interface StatementParser {
    fun parse(stream: InputStream, knownBankIds: Set<String>): StatementParseResult
}

/**
 * Reads a statement whose account is not named by a canonical directive (e.g. a bank PDF).
 * The parser picks the account from [candidates] only when the statement itself identifies it.
 */
fun interface AccountStatementParser {
    fun parse(stream: InputStream, candidates: Set<StatementMatchPolicy.QualifiedAccount>): StatementParseResult
}
