package com.baraa.masroof.data.statement

import com.baraa.masroof.domain.statement.StatementDirection
import com.baraa.masroof.domain.statement.ParsedBankStatement
import com.baraa.masroof.application.statement.StatementFileReader
import com.baraa.masroof.domain.statement.AccountStatementParser
import com.baraa.masroof.domain.statement.StatementMatchPolicy.QualifiedAccount
import com.baraa.masroof.domain.statement.StatementParseResult
import com.baraa.masroof.domain.statement.StatementParser
import com.baraa.masroof.domain.statement.StatementRejection
import java.io.BufferedInputStream
import java.io.InputStream

/** Tells by its first bytes what a picked file is: a bank's PDF, a picture, or the app's own CSV table. */
class StatementFiles(private val pdf: AccountStatementParser, private val table: StatementParser) : StatementFileReader {
    override fun read(stream: InputStream, own: Set<QualifiedAccount>): StatementParseResult {
        val input = stream.buffered()
        val head = head(input)
        if (head.startsWith(PDF)) return pdf.parse(input, own)
        if (PICTURES.any(head::startsWith)) return StatementParseResult.Rejected(StatementRejection.IMAGE_ONLY)
        val result = table.parse(input, own.mapTo(hashSetOf()) { it.bank.id } + KNOWN_BANKS)
        if (result !is StatementParseResult.Accepted) return result
        val named = result.statement.accounts + result.statement.entries.map { it.account }
        // Nothing but what his banks show now: no account of it needs a statement's proof.
        if (named.isEmpty() && result.statement.actuals != null) return result
        val unknown = named.filter { it !in own }.distinct()
        // The table is made for this app: an account it declares by itself is the owner's, and the page says it will be added.
        if (named.isEmpty() || unknown.isNotEmpty()) return StatementParseResult.Rejected(StatementRejection.UNOWNED_ACCOUNT,
            unknown.singleOrNull(), declared = unknown.singleOrNull() in result.statement.accounts)
        if (!addsUp(result.statement)) return StatementParseResult.Rejected(StatementRejection.DOES_NOT_ADD_UP)
        // A table without the account directives names its accounts by its rows.
        return StatementParseResult.Accepted(result.statement.copy(accounts = named.distinct()))
    }

    /** An account whose table gives both of its balances is held to them, like a bank's own statement. */
    private fun addsUp(statement: ParsedBankStatement): Boolean = statement.balances.all { balance ->
        val opening = balance.opening?.amount ?: return@all true
        val closing = balance.closing?.amount ?: return@all true
        statement.entries.filter { it.bank == balance.bank && it.accountMasked == balance.accountMasked }
            .fold(opening) { sum, it -> if (it.direction == StatementDirection.DEBIT) sum - it.amount.amount else sum + it.amount.amount }.compareTo(closing) == 0
    }

    private fun head(input: BufferedInputStream): String {
        input.mark(HEAD)
        val bytes = ByteArray(HEAD)
        var read = 0
        while (read < HEAD) {
            val n = input.read(bytes, read, HEAD - read)
            if (n < 0) break
            read += n
        }
        input.reset()
        return String(bytes, 0, read, Charsets.ISO_8859_1)
    }

    companion object {
        private const val HEAD = 12
        /** A bank's PDF, or a picture that is told to be one. */
        fun isDocument(head: String): Boolean = head.startsWith(PDF) || PICTURES.any(head::startsWith)

        /** Banks a table may name although none of his accounts is there yet, those that send no messages among them. */
        private val KNOWN_BANKS = setOf("BANK_SNB", "BANK_SAB", "BANK_ALRAJHI", "BANK_ALINMA", "BANK_ALJAZIRA", "BANK_RIYAD", "BANK_ANB", "BANK_BSF", "BANK_ALBILAD",
            "BANK_BARQ", "BANK_STC", "BANK_D360", "BANK_EMIRATES_NBD")
        private const val PDF = "%PDF-"
        private val PICTURES = listOf("\u00ff\u00d8\u00ff", "\u0089PNG", "GIF8", "RIFF", "BM")
    }
}
