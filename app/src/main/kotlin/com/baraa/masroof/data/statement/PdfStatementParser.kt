package com.baraa.masroof.data.statement

import android.content.Context
import com.baraa.masroof.core.money.Currency
import com.baraa.masroof.core.money.Money
import com.baraa.masroof.domain.model.Bank
import com.baraa.masroof.domain.statement.AccountStatementParser
import com.baraa.masroof.domain.statement.BankStatementEntry
import com.baraa.masroof.domain.statement.CanonicalStatementFormat
import com.baraa.masroof.domain.statement.ParsedBankStatement
import com.baraa.masroof.domain.statement.StatementAccountBalance
import com.baraa.masroof.domain.statement.StatementCoverage
import com.baraa.masroof.domain.statement.StatementDirection
import com.baraa.masroof.domain.statement.StatementMatchPolicy
import com.baraa.masroof.domain.statement.StatementParseResult
import com.baraa.masroof.domain.statement.StatementProof
import com.baraa.masroof.domain.statement.StatementRejection
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import java.io.ByteArrayOutputStream
import java.io.InputStream

/**
 * A bank statement PDF, read in memory on the phone. The account or card is the one of the owner's whose number the
 * statement prints in its heading; the movements come from [StatementTableReader], which accepts them only when the
 * statement's own figures prove them. Nothing is written to disk, logged or sent.
 */
class PdfStatementParser(private val context: Context) : AccountStatementParser {
    override fun parse(stream: InputStream, candidates: Set<StatementMatchPolicy.QualifiedAccount>): StatementParseResult {
        val bytes = bounded(stream) ?: return StatementParseResult.Rejected(StatementRejection.OVERSIZED)
        PDFBoxResourceLoader.init(context.applicationContext)
        return try {
            // Kept in memory and within a limit: a small file may unpack into one that fills the phone.
            PDDocument.load(bytes, "", null, null, MemoryUsageSetting.setupMainMemoryOnly(MAX_UNPACKED)).use { document ->
                if (document.numberOfPages > MAX_PAGES) return StatementParseResult.Rejected(StatementRejection.OVERSIZED)
                // Print order first; the order the bank wrote the text in for layouts that print one text over another.
                StatementDocumentReader.read(listOf(true, false).asSequence().map { byPosition -> StatementPdfText.read(document, byPosition) }, candidates,
                    madeAt = runCatching { document.documentInformation?.creationDate?.toInstant() }.getOrNull())
            }
        } catch (_: InvalidPasswordException) {
            StatementParseResult.Rejected(StatementRejection.ENCRYPTED)
        } catch (_: java.io.IOException) {
            StatementParseResult.Rejected(StatementRejection.UNREADABLE)
        } catch (_: OutOfMemoryError) {
            StatementParseResult.Rejected(StatementRejection.OVERSIZED)
        } catch (_: StackOverflowError) {
            StatementParseResult.Rejected(StatementRejection.UNREADABLE)
        } catch (_: RuntimeException) {
            // A damaged file may break the reader anywhere; it says nothing about the other files.
            StatementParseResult.Rejected(StatementRejection.UNREADABLE)
        }
    }

    private fun bounded(stream: InputStream): ByteArray? {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(BUFFER)
        while (true) {
            val read = stream.read(buffer)
            if (read < 0) return out.toByteArray()
            if (out.size() + read > MAX_BYTES) return null
            out.write(buffer, 0, read)
        }
    }

    private companion object {
        const val MAX_PAGES = 200
        const val MAX_BYTES = 25 * 1024 * 1024
        const val BUFFER = 64 * 1024
        const val MAX_UNPACKED = 64L * 1024 * 1024
    }
}

/** From the printed text of a statement to its lines on one of the owner's accounts or cards. */
object StatementDocumentReader {
    /** [ways]: the same document, its words put in order in different ways; the first one that proves itself is taken. */
    fun read(ways: Sequence<StatementPages>, candidates: Set<StatementMatchPolicy.QualifiedAccount>, madeAt: java.time.Instant? = null): StatementParseResult {
        var refused: StatementRejection? = null
        for (pages in ways) {
            if (pages.isBlank) return StatementParseResult.Rejected(StatementRejection.IMAGE_ONLY)
            when (val result = StatementTableReader.read(pages)) {
                is StatementTableReader.Result.Read -> return statement(result.reading, candidates, madeAt)
                is StatementTableReader.Result.Refused -> if (refused == null || refused == StatementRejection.UNRECOGNIZED) refused = result.reason
            }
        }
        return StatementParseResult.Rejected(refused ?: StatementRejection.UNREADABLE)
    }

    /** The day the file was made ends what it can tell, even when it prints a longer period. A moment before its own last line is no such day. */
    private fun made(reading: StatementReading, madeAt: java.time.Instant?): java.time.Instant? = madeAt?.takeIf { made ->
        val day = made.atZone(java.time.ZoneId.systemDefault()).toLocalDate()
        !reading.card && !day.isAfter(reading.periodEnd) && !day.isBefore(reading.movements.maxOfOrNull { it.date } ?: reading.periodStart)
    }

    private fun statement(reading: StatementReading, candidates: Set<StatementMatchPolicy.QualifiedAccount>, madeAt: java.time.Instant?): StatementParseResult {
        val made = made(reading, madeAt)
        val account = StatementAccountMatcher.match(reading.heading, candidates.filterTo(hashSetOf()) { it.card == reading.card })
            ?: return StatementParseResult.Rejected(StatementRejection.UNOWNED_ACCOUNT, StatementAccountMatcher.named(reading.heading, reading.card), reading.heading)
        if (reading.movements.size > CanonicalStatementFormat.MAX_DATA_ROWS) return StatementParseResult.Rejected(StatementRejection.OVERSIZED)
        val entries = reading.movements.mapIndexed { index, movement ->
            BankStatementEntry(
                lineNumber = index + 1,
                bank = account.bank,
                accountMasked = account.accountMasked,
                bookedDate = movement.date,
                bookedAtTime = null,
                bookedAtRaw = movement.date.toString(),
                direction = if (movement.signed.signum() < 0) StatementDirection.DEBIT else StatementDirection.CREDIT,
                amount = Money(movement.signed.abs(), Currency.SAR),
                description = movement.description.take(CanonicalStatementFormat.MAX_DESCRIPTION_LENGTH),
                reference = null,
                onCard = account.card,
            )
        }
        return StatementParseResult.Accepted(ParsedBankStatement(
            formatVersion = CanonicalStatementFormat.VERSION,
            coverage = StatementCoverage(reading.periodStart, made?.atZone(java.time.ZoneId.systemDefault())?.toLocalDate() ?: reading.periodEnd),
            accounts = listOf(account),
            entries = entries,
            // An overdrawn balance is not a Money amount; the signed figures are in the proof.
            balances = listOf(StatementAccountBalance(account.bank, account.accountMasked,
                reading.opening.takeIf { it.signum() >= 0 }?.let { Money(it, Currency.SAR) },
                reading.closing.takeIf { it.signum() >= 0 }?.let { Money(it, Currency.SAR) })),
            proof = StatementProof(reading.opening, reading.closing),
            madeAt = made,
        ))
    }
}

/**
 * Picks the candidate the statement is about: its number ends a long number the heading prints (an account number, an
 * IBAN, or a card number with its middle hidden). When several do, the one printed most often wins, then the one whose
 * bank the printed IBAN belongs to; a tie identifies nothing.
 */
object StatementAccountMatcher {
    private val ACCOUNT = Regex("(?<![\\d*xX])(?:SA)?\\d(?:[ -]?\\d){8,}(?![\\d*])")
    private val CARD = Regex("(?<![\\dxX*])(?:\\d{4}[ -]?\\d{2}|[xX*]{2,})[ -]?[xX*]{2}[ -]?(?:[xX*]{2,4}[ -]?)?[xX*]*\\d{2,}(?!\\d)|(?<!\\d)\\d{4} ?\\d{4} ?\\d{4} ?\\d{4}(?!\\d)")
    private val IBAN = Regex("SA\\d{2}(\\d{2})(?: ?\\d){18}")

    /** The bank inside a Saudi IBAN. A wallet that sits on another bank's IBANs is found by its own number instead. */
    private val IBAN_BANKS = mapOf("05" to "BANK_ALINMA", "10" to "BANK_SNB", "20" to "BANK_RIYAD", "30" to "BANK_ANB", "45" to "BANK_SAB",
        "60" to "BANK_ALJAZIRA", "78" to "BANK_STC", "80" to "BANK_ALRAJHI", "95" to "BANK_EMIRATES_NBD")

    /** Wallets whose accounts sit on another bank's IBANs. */
    private val WALLETS_ON = mapOf("30" to setOf("BANK_BARQ"))

    fun match(heading: String, candidates: Set<StatementMatchPolicy.QualifiedAccount>): StatementMatchPolicy.QualifiedAccount? {
        // Four equal last digits are not enough when the statement itself prints another bank's IBAN.
        val issuers = ibanCode(heading)?.let { code -> setOfNotNull(IBAN_BANKS[code]) + WALLETS_ON[code].orEmpty() }?.takeIf { it.isNotEmpty() }
        val counts = candidates.filter { issuers == null || it.bank.id in issuers }.associateWith { candidate ->
            val digits = candidate.accountMasked.filter(Char::isDigit)
            if (digits.length < MIN_DIGITS) 0 else numbers(heading, candidate.card).count { it.endsWith(digits) }
        }.filterValues { it > 0 }
        val best = counts.maxOfOrNull { it.value } ?: return null
        val most = counts.filterValues { it == best }.keys
        return most.singleOrNull() ?: ibanBank(heading)?.let { bank -> most.singleOrNull { it.bank == bank } }
    }

    /** The account or card the heading names when it is not one of the owner's; null when its bank cannot be told. */
    fun named(heading: String, card: Boolean): StatementMatchPolicy.QualifiedAccount? {
        if (card) return null
        val bank = ibanBank(heading) ?: return null
        val number = IBAN.find(heading.replace(Regex("(?<=\\d) (?=\\d)"), ""))?.value ?: return null
        return StatementMatchPolicy.QualifiedAccount(bank, number.takeLast(MIN_DIGITS))
    }

    private fun numbers(heading: String, card: Boolean): List<String> =
        (if (card) CARD else ACCOUNT).findAll(heading).map { it.value.replace(Regex("[ -]"), "") }.toList()

    private fun ibanCode(heading: String): String? = IBAN.find(heading.replace(Regex("(?<=\\d) (?=\\d)"), ""))?.groupValues?.get(1)

    private fun ibanBank(heading: String): Bank? = ibanCode(heading)?.let(IBAN_BANKS::get)?.let(::Bank)

    private const val MIN_DIGITS = 4
}
