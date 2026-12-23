package com.baraa.masroof.data.statement

import com.baraa.masroof.core.money.Currency
import com.baraa.masroof.core.money.Money
import com.baraa.masroof.domain.model.Bank
import com.baraa.masroof.domain.model.LoanType
import com.baraa.masroof.domain.statement.BankStatementEntry
import com.baraa.masroof.domain.statement.CanonicalStatementFormat
import com.baraa.masroof.domain.statement.ParsedBankStatement
import com.baraa.masroof.domain.statement.StatementAccountBalance
import com.baraa.masroof.domain.statement.StatementCoverage
import com.baraa.masroof.domain.statement.ActualOrder
import com.baraa.masroof.domain.statement.ActualPrepaid
import com.baraa.masroof.domain.statement.StatementActuals
import com.baraa.masroof.domain.statement.StatementInstallments
import com.baraa.masroof.domain.statement.StatementMatchPolicy
import com.baraa.masroof.domain.statement.StatementDirection
import com.baraa.masroof.domain.statement.StatementParseResult
import com.baraa.masroof.domain.statement.StatementParser
import com.baraa.masroof.domain.statement.StatementRejection
import java.io.InputStream
import java.io.InputStreamReader
import java.math.BigDecimal
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeParseException

/**
 * Streaming reader for [CanonicalStatementFormat]. Rejects the whole file before
 * any comparison. Does not evaluate formulas, infer a bank from a suffix, or
 * write the bytes to disk.
 */
class CanonicalCsvStatementParser : StatementParser {
    override fun parse(stream: InputStream, knownBankIds: Set<String>): StatementParseResult {
        val text = try {
            readBoundedUtf8(stream)
        } catch (limit: ByteLimitExceeded) {
            return StatementParseResult.Rejected(StatementRejection.OVERSIZED)
        } catch (malformed: CharacterCodingException) {
            return StatementParseResult.Rejected(StatementRejection.UNRECOGNIZED)
        } catch (io: java.io.IOException) {
            return StatementParseResult.Rejected(StatementRejection.UNREADABLE)
        }
        return try {
            StatementParseResult.Accepted(parseText(text.removePrefix("\uFEFF"), knownBankIds))
        } catch (failure: ParseFailure) {
            StatementParseResult.Rejected(failure.reason)
        }
    }

    private fun readBoundedUtf8(stream: InputStream): String {
        val decoder = StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        return InputStreamReader(ByteLimitedInputStream(stream, CanonicalStatementFormat.MAX_BYTES), decoder)
            .use { it.readText() }
    }

    private fun parseText(text: String, knownBankIds: Set<String>): ParsedBankStatement {
        if (text.isBlank()) fail(StatementRejection.UNRECOGNIZED)
        val records = csvRecords(text).filterNot { record -> record.all { it.isBlank() } }
        if (records.isEmpty()) fail(StatementRejection.UNRECOGNIZED)

        var cursor = 0
        var sawVersion = false
        var periodStart: LocalDate? = null
        var periodEnd: LocalDate? = null
        var pendingBankId: String? = null
        val declaredAccounts = linkedSetOf<StatementMatchPolicy.QualifiedAccount>()
        val installments = mutableListOf<StatementInstallments>()
        val actuals = Actuals()
        val balances = linkedMapOf<String, BalanceBuilder>()
        while (cursor < records.size && isDirective(records[cursor])) {
            val directive = records[cursor][0].trim()
            when {
                directive == CanonicalStatementFormat.VERSION_DIRECTIVE -> {
                    if (sawVersion) fail(StatementRejection.UNRECOGNIZED)
                    sawVersion = true
                }
                directive.startsWith(CanonicalStatementFormat.PERIOD_START_DIRECTIVE) -> {
                    if (periodStart != null) fail(StatementRejection.AMBIGUOUS_HEADER)
                    periodStart = parseCoverageDate(directive.removePrefix(CanonicalStatementFormat.PERIOD_START_DIRECTIVE))
                }
                directive.startsWith(CanonicalStatementFormat.PERIOD_END_DIRECTIVE) -> {
                    if (periodEnd != null) fail(StatementRejection.AMBIGUOUS_HEADER)
                    periodEnd = parseCoverageDate(directive.removePrefix(CanonicalStatementFormat.PERIOD_END_DIRECTIVE))
                }
                directive.startsWith(CanonicalStatementFormat.BANK_ID_DIRECTIVE) -> {
                    if (pendingBankId != null) fail(StatementRejection.AMBIGUOUS_HEADER)
                    pendingBankId = parseDirectiveBankId(
                        directive.removePrefix(CanonicalStatementFormat.BANK_ID_DIRECTIVE),
                        knownBankIds,
                    )
                }
                directive.startsWith(CanonicalStatementFormat.ACCOUNT_MASKED_DIRECTIVE) -> {
                    val bankId = pendingBankId ?: fail(StatementRejection.AMBIGUOUS_HEADER)
                    val masked = parseDirectiveAccount(
                        directive.removePrefix(CanonicalStatementFormat.ACCOUNT_MASKED_DIRECTIVE),
                    )
                    val account = StatementMatchPolicy.QualifiedAccount(Bank.fromId(bankId), masked)
                    if (!declaredAccounts.add(account)) fail(StatementRejection.AMBIGUOUS_HEADER)
                    pendingBankId = null
                }
                directive.startsWith(CanonicalStatementFormat.CLOSING_BALANCE_DIRECTIVE) -> {
                    val account = declaredAccounts.lastOrNull() ?: fail(StatementRejection.AMBIGUOUS_HEADER)
                    balances.getOrPut(account.bank.id + "\u001f" + account.accountMasked) { BalanceBuilder(account.bank, account.accountMasked) }
                        .merge(null, money(directive.removePrefix(CanonicalStatementFormat.CLOSING_BALANCE_DIRECTIVE).trim(), Currency.SAR))
                }
                directive.startsWith(CanonicalStatementFormat.INSTALLMENTS_DIRECTIVE) ->
                    installments += installments(declaredAccounts.lastOrNull() ?: fail(StatementRejection.AMBIGUOUS_HEADER),
                        directive.removePrefix(CanonicalStatementFormat.INSTALLMENTS_DIRECTIVE))
                actuals.takes(directive) -> Unit
                else -> fail(StatementRejection.UNRECOGNIZED)
            }
            cursor += 1
        }
        if (pendingBankId != null) fail(StatementRejection.AMBIGUOUS_HEADER)
        if (cursor >= records.size) {
            if (declaredAccounts.isEmpty()) {
                // Nothing but what is true now: it covers no day of any statement.
                val now = actuals.build() ?: fail(StatementRejection.AMBIGUOUS_HEADER)
                val day = now.at.atZone(java.time.ZoneId.systemDefault()).toLocalDate()
                return ParsedBankStatement(CanonicalStatementFormat.VERSION, StatementCoverage(day, day), emptyList(), emptyList(), emptyList(), actuals = now)
            }
            return statementWithoutRows(requireCoverage(periodStart, periodEnd), declaredAccounts).copy(
                balances = balances.values.map { it.build() }, installments = installments, actuals = actuals.build())
        }
        val headerRecord = records[cursor]
        rejectUnsupportedSeparator(headerRecord)
        val headers = headerRecord.map { it.trim() }
        validateHeaders(headers)
        val coverage = requireCoverage(periodStart, periodEnd)
        val headerIndex = headers.withIndex().associate { it.value to it.index }
        cursor += 1

        val seen = HashSet<MovementKey>()
        val entries = mutableListOf<BankStatementEntry>()
        var lineNumber = 0
        for (record in records.drop(cursor)) {
            lineNumber += 1
            if (lineNumber > CanonicalStatementFormat.MAX_DATA_ROWS) {
                fail(StatementRejection.OVERSIZED)
            }
            if (record.size < headers.size) fail(StatementRejection.TRUNCATED)
            if (record.size > headers.size) fail(StatementRejection.UNRECOGNIZED)
            record.forEach { cell ->
                if (cell.trimStart().startsWith("=")) fail(StatementRejection.FORMULA)
            }
            entries += parseRow(
                record = record,
                headerIndex = headerIndex,
                lineNumber = lineNumber,
                knownBankIds = knownBankIds,
                seen = seen,
                balances = balances,
                coverage = coverage,
                declaredAccounts = declaredAccounts,
            )
        }
        if (entries.isEmpty() && declaredAccounts.isEmpty()) fail(StatementRejection.AMBIGUOUS_HEADER)
        return ParsedBankStatement(
            formatVersion = CanonicalStatementFormat.VERSION,
            coverage = coverage,
            accounts = declaredAccounts.toList(),
            entries = entries,
            balances = balances.values.map { it.build() },
            installments = installments,
            actuals = actuals.build(),
        )
    }

    /** The `actual` lines. */
    private inner class Actuals {
        private var at: java.time.Instant? = null
        private val balances = linkedMapOf<StatementMatchPolicy.QualifiedAccount, BigDecimal>()
        private val loans = linkedMapOf<Pair<Bank, String>, BigDecimal>()
        private val payLater = linkedMapOf<String, MutableList<ActualOrder>>()
        private val counts = linkedMapOf<String, Int>()
        private val prepaid = mutableListOf<ActualPrepaid>()
        private val closed = linkedSetOf<Pair<Bank, String>>()

        fun takes(directive: String): Boolean {
            fun after(prefix: String, parts: Int): List<String>? = directive.takeIf { it.startsWith(prefix) }?.removePrefix(prefix)?.split(';')?.map { it.trim() }
                ?.also { if (it.size != parts || it.any(String::isEmpty)) fail(StatementRejection.AMBIGUOUS_HEADER) }
            fun bank(id: String) = if (BANK_ID.matches(id) && id != Bank.UNKNOWN.id) Bank.fromId(id) else fail(StatementRejection.UNKNOWN_BANK)
            fun loan(id: String, type: String) = if (LoanType.entries.any { it.name == type }) bank(id) to type else fail(StatementRejection.OUT_OF_RANGE)
            after(CanonicalStatementFormat.ACTUAL_AT_DIRECTIVE, 1)?.let { (moment) ->
                if (at != null) fail(StatementRejection.AMBIGUOUS_HEADER)
                at = parseBookedAt(moment).time?.atZone(java.time.ZoneId.systemDefault())?.toInstant() ?: fail(StatementRejection.OUT_OF_RANGE)
                return true
            }
            after(CanonicalStatementFormat.ACTUAL_BALANCE_DIRECTIVE, 3)?.let { (id, number, amount) ->
                val signed = money(amount.removePrefix("-"), Currency.SAR).amount.let { if (amount.startsWith("-")) it.negate() else it }
                if (balances.put(StatementMatchPolicy.QualifiedAccount(bank(id), parseDirectiveAccount(number)), signed) != null) fail(StatementRejection.DUPLICATE_ROW)
                return true
            }
            after(CanonicalStatementFormat.ACTUAL_LOAN_DIRECTIVE, 3)?.let { (id, type, amount) ->
                if (loans.put(loan(id, type), money(amount, Currency.SAR).amount) != null) fail(StatementRejection.DUPLICATE_ROW)
                return true
            }
            after(CanonicalStatementFormat.CLOSED_LOAN_DIRECTIVE, 2)?.let { (id, type) ->
                if (!closed.add(loan(id, type))) fail(StatementRejection.DUPLICATE_ROW)
                return true
            }
            after(CanonicalStatementFormat.PAY_LATER_DIRECTIVE, 2)?.let { (service, count) ->
                if (service !in SERVICES || payLater.put(service, mutableListOf()) != null) fail(StatementRejection.OUT_OF_RANGE)
                counts[service] = count.toIntOrNull() ?: fail(StatementRejection.OUT_OF_RANGE)
                return true
            }
            after(CanonicalStatementFormat.ORDER_DIRECTIVE, 6)?.let { parts ->
                val list = payLater.values.lastOrNull() ?: fail(StatementRejection.AMBIGUOUS_HEADER)
                val next = parts[1].toIntOrNull() ?: fail(StatementRejection.OUT_OF_RANGE)
                val count = parts[2].toIntOrNull() ?: fail(StatementRejection.OUT_OF_RANGE)
                val order = ActualOrder(parts[0], next, count, money(parts[3], Currency.SAR), parseCoverageDate(parts[4]), money(parts[5], Currency.SAR))
                // What is left must be these payments, the last one a little apart at most.
                val last = order.remaining.amount - order.amount.amount * BigDecimal(count - next)
                if (next !in 1..count || count > CanonicalStatementFormat.MAX_INSTALLMENTS || order.amount.amount.signum() <= 0 || last.signum() <= 0 || last > order.amount.amount * BigDecimal(2))
                    fail(StatementRejection.DOES_NOT_ADD_UP)
                list += order
                return true
            }
            after(CanonicalStatementFormat.ACTUAL_PREPAID_DIRECTIVE, 4)?.let { (id, last4, currency, amount) ->
                prepaid += ActualPrepaid(bank(id), parseDirectiveAccount(last4), currency(currency).let { money(amount, it) })
                return true
            }
            return false
        }

        fun build(): StatementActuals? {
            if (balances.isEmpty() && loans.isEmpty() && payLater.isEmpty() && prepaid.isEmpty() && closed.isEmpty()) return null
            // A list cut short would close every order it lost.
            if (payLater.any { (service, orders) -> orders.size != counts[service] }) fail(StatementRejection.TRUNCATED)
            // One loan cannot be over and still have something to pay.
            if (closed.any { it in loans }) fail(StatementRejection.AMBIGUOUS_HEADER)
            return StatementActuals(at ?: fail(StatementRejection.AMBIGUOUS_HEADER), balances, loans, payLater, prepaid, closed)
        }
    }

    /** `firstDue;count;amount;name`, or as many amounts as payments, `a|b|c`. */
    private fun installments(account: StatementMatchPolicy.QualifiedAccount, raw: String): StatementInstallments {
        val parts = raw.split(';').map { it.trim() }
        if (parts.size != 4) fail(StatementRejection.AMBIGUOUS_HEADER)
        val (first, count, amount, name) = parts
        val payments = count.toIntOrNull()?.takeIf { it in 1..CanonicalStatementFormat.MAX_INSTALLMENTS } ?: fail(StatementRejection.OUT_OF_RANGE)
        val amounts = amount.split('|').map { money(it.trim(), Currency.SAR) }
        if (amounts.any { it.amount.signum() == 0 } || amounts.size != 1 && amounts.size != payments) fail(StatementRejection.OUT_OF_RANGE)
        if (name.isEmpty() || name.length > CanonicalStatementFormat.MAX_REFERENCE_LENGTH || name.startsWith("=")) fail(StatementRejection.OUT_OF_RANGE)
        return StatementInstallments(account, name, parseCoverageDate(first), if (amounts.size == 1) List(payments) { amounts.single() } else amounts)
    }

    private fun requireCoverage(periodStart: LocalDate?, periodEnd: LocalDate?): StatementCoverage {
        if (periodStart == null || periodEnd == null || periodEnd.isBefore(periodStart)) {
            fail(StatementRejection.AMBIGUOUS_HEADER)
        }
        return StatementCoverage(periodStart, periodEnd)
    }

    private fun statementWithoutRows(
        coverage: StatementCoverage,
        accounts: Set<StatementMatchPolicy.QualifiedAccount>,
    ): ParsedBankStatement = ParsedBankStatement(
        formatVersion = CanonicalStatementFormat.VERSION,
        coverage = coverage,
        accounts = accounts.toList(),
        entries = emptyList(),
        balances = emptyList(),
    )

    private fun parseDirectiveBankId(raw: String, knownBankIds: Set<String>): String {
        val bankId = raw.trim()
        if (!BANK_ID.matches(bankId) || bankId == Bank.UNKNOWN.id || bankId !in knownBankIds) {
            fail(StatementRejection.UNKNOWN_BANK)
        }
        return bankId
    }

    private fun parseDirectiveAccount(raw: String): String {
        val masked = raw.trim()
        if (!ACCOUNT_MASKED.matches(masked)) fail(StatementRejection.OUT_OF_RANGE)
        return masked
    }

    private fun isDirective(record: List<String>): Boolean =
        record.size == 1 && record[0].trim().startsWith("#")

    private fun parseCoverageDate(raw: String): LocalDate {
        val text = raw.trim()
        if (!DATE.matches(text)) fail(StatementRejection.AMBIGUOUS_HEADER)
        val date = try {
            LocalDate.parse(text)
        } catch (error: DateTimeParseException) {
            fail(StatementRejection.AMBIGUOUS_HEADER)
        }
        if (date.year !in YEAR_MIN..YEAR_MAX) fail(StatementRejection.OUT_OF_RANGE)
        return date
    }

    private fun rejectUnsupportedSeparator(headerRecord: List<String>) {
        if (headerRecord.size != 1) return
        val raw = headerRecord[0]
        val separator = when {
            raw.contains(';') && !raw.contains(',') -> ';'
            raw.contains('\t') && !raw.contains(',') -> '\t'
            else -> return
        }
        val parts = raw.split(separator).map { it.trim() }
        if (CanonicalStatementFormat.REQUIRED_HEADERS.all { it in parts }) {
            fail(StatementRejection.UNSUPPORTED_SEPARATOR)
        }
    }

    private fun validateHeaders(headers: List<String>) {
        val recognized = headers.count { it in CanonicalStatementFormat.HEADERS }
        if (recognized == 0) fail(StatementRejection.UNRECOGNIZED)
        if (headers.any { it.isEmpty() }) fail(StatementRejection.AMBIGUOUS_HEADER)
        if (headers.size != headers.toSet().size) fail(StatementRejection.AMBIGUOUS_HEADER)
        if (headers.any { it !in CanonicalStatementFormat.HEADERS }) fail(StatementRejection.AMBIGUOUS_HEADER)
        if (!CanonicalStatementFormat.REQUIRED_HEADERS.all { it in headers }) {
            fail(StatementRejection.AMBIGUOUS_HEADER)
        }
    }

    private fun parseRow(
        record: List<String>,
        headerIndex: Map<String, Int>,
        lineNumber: Int,
        knownBankIds: Set<String>,
        seen: MutableSet<MovementKey>,
        balances: MutableMap<String, BalanceBuilder>,
        coverage: StatementCoverage,
        declaredAccounts: Set<StatementMatchPolicy.QualifiedAccount>,
    ): BankStatementEntry {
        val bankId = cell(record, headerIndex, "bankId")
        if (!BANK_ID.matches(bankId) || bankId == Bank.UNKNOWN.id || bankId !in knownBankIds) {
            fail(StatementRejection.UNKNOWN_BANK)
        }
        val bank = Bank.fromId(bankId)
        val accountMasked = cell(record, headerIndex, "accountMasked")
        if (!ACCOUNT_MASKED.matches(accountMasked)) fail(StatementRejection.OUT_OF_RANGE)
        if (declaredAccounts.isNotEmpty() &&
            StatementMatchPolicy.QualifiedAccount(bank, accountMasked) !in declaredAccounts
        ) {
            fail(StatementRejection.AMBIGUOUS_HEADER)
        }
        val bookedRaw = cell(record, headerIndex, "bookedAt")
        val booked = parseBookedAt(bookedRaw)
        if (booked.date.isBefore(coverage.periodStart) || booked.date.isAfter(coverage.periodEnd)) {
            fail(StatementRejection.OUT_OF_RANGE)
        }
        val direction = when (cell(record, headerIndex, "direction")) {
            "DEBIT" -> StatementDirection.DEBIT
            "CREDIT" -> StatementDirection.CREDIT
            else -> fail(StatementRejection.OUT_OF_RANGE)
        }
        val currency = currency(cell(record, headerIndex, "currency"))
        val amount = money(cell(record, headerIndex, "amount"), currency)
        val description = cell(record, headerIndex, "description")
        if (description.length > CanonicalStatementFormat.MAX_DESCRIPTION_LENGTH) {
            fail(StatementRejection.OUT_OF_RANGE)
        }
        val reference = optional(record, headerIndex, "reference")?.also { value ->
            if (value.length > CanonicalStatementFormat.MAX_REFERENCE_LENGTH) {
                fail(StatementRejection.OUT_OF_RANGE)
            }
        }
        val opening = optionalMoney(
            record,
            headerIndex,
            amountColumn = "openingBalance",
            currencyColumn = "openingBalanceCurrency",
        )
        val closing = optionalMoney(
            record,
            headerIndex,
            amountColumn = "closingBalance",
            currencyColumn = "closingBalanceCurrency",
        )
        val key = MovementKey(
            bankId = bankId,
            accountMasked = accountMasked,
            bookedAtRaw = bookedRaw,
            direction = direction.name,
            amount = amount.amount.toPlainString(),
            currency = currency.name,
            description = description,
            reference = reference.orEmpty(),
        )
        if (!seen.add(key)) fail(StatementRejection.DUPLICATE_ROW)
        val balanceKey = bankId + "\u001f" + accountMasked
        val builder = balances.getOrPut(balanceKey) { BalanceBuilder(bank, accountMasked) }
        builder.merge(opening, closing)
        return BankStatementEntry(
            lineNumber = lineNumber,
            bank = bank,
            accountMasked = accountMasked,
            bookedDate = booked.date,
            bookedAtTime = booked.time,
            bookedAtRaw = bookedRaw,
            direction = direction,
            amount = amount,
            description = description,
            reference = reference,
        )
    }

    private fun parseBookedAt(raw: String): BookedAt {
        if (DATE.matches(raw)) {
            val date = try {
                LocalDate.parse(raw)
            } catch (error: DateTimeParseException) {
                fail(StatementRejection.OUT_OF_RANGE)
            }
            if (date.year !in YEAR_MIN..YEAR_MAX) fail(StatementRejection.OUT_OF_RANGE)
            return BookedAt(date, null)
        }
        if (DATE_TIME.matches(raw)) {
            val time = try {
                LocalDateTime.parse(raw)
            } catch (error: DateTimeParseException) {
                fail(StatementRejection.OUT_OF_RANGE)
            }
            if (time.year !in YEAR_MIN..YEAR_MAX) fail(StatementRejection.OUT_OF_RANGE)
            return BookedAt(time.toLocalDate(), time)
        }
        fail(StatementRejection.OUT_OF_RANGE)
    }

    private fun optionalMoney(
        record: List<String>,
        headerIndex: Map<String, Int>,
        amountColumn: String,
        currencyColumn: String,
    ): Money? {
        val amountRaw = optional(record, headerIndex, amountColumn)
        val currencyRaw = optional(record, headerIndex, currencyColumn)
        if (amountRaw == null && currencyRaw == null) return null
        if (amountRaw == null || currencyRaw == null) fail(StatementRejection.AMBIGUOUS_HEADER)
        return money(amountRaw, currency(currencyRaw))
    }

    private fun currency(code: String): Currency =
        Currency.entries.firstOrNull { it.name == code } ?: fail(StatementRejection.OUT_OF_RANGE)

    private fun money(raw: String, currency: Currency): Money {
        if (!AMOUNT.matches(raw)) fail(StatementRejection.OUT_OF_RANGE)
        val parsed = BigDecimal(raw)
        if (parsed.signum() < 0) fail(StatementRejection.OUT_OF_RANGE)
        if (parsed.stripTrailingZeros().scale() > Money.SCALE) fail(StatementRejection.OUT_OF_RANGE)
        if (parsed > BigDecimal(CanonicalStatementFormat.MAX_AMOUNT_PLAIN)) {
            fail(StatementRejection.OUT_OF_RANGE)
        }
        return Money.of(parsed, currency)
    }

    private fun cell(record: List<String>, headerIndex: Map<String, Int>, name: String): String {
        val value = record[headerIndex.getValue(name)].trim()
        if (value.isEmpty()) fail(StatementRejection.OUT_OF_RANGE)
        return value
    }

    private fun optional(record: List<String>, headerIndex: Map<String, Int>, name: String): String? {
        val index = headerIndex[name] ?: return null
        val value = record[index].trim()
        return value.ifEmpty { null }
    }

    private fun csvRecords(text: String): List<List<String>> {
        val records = mutableListOf<List<String>>()
        var record = mutableListOf<String>()
        val field = StringBuilder()
        var inQuotes = false
        var index = 0
        while (index < text.length) {
            val character = text[index]
            if (inQuotes) {
                if (character == '"') {
                    if (index + 1 < text.length && text[index + 1] == '"') {
                        field.append('"')
                        index += 2
                        continue
                    }
                    inQuotes = false
                    index += 1
                    continue
                }
                field.append(character)
                index += 1
                continue
            }
            when (character) {
                '"' -> {
                    if (field.isNotEmpty()) fail(StatementRejection.UNRECOGNIZED)
                    inQuotes = true
                    index += 1
                }
                ',' -> {
                    record.add(field.toString())
                    field.clear()
                    if (record.size > MAX_COLUMNS) fail(StatementRejection.UNRECOGNIZED)
                    index += 1
                }
                '\n', '\r' -> {
                    record.add(field.toString())
                    field.clear()
                    records.add(record)
                    record = mutableListOf()
                    index += if (character == '\r' && index + 1 < text.length && text[index + 1] == '\n') 2 else 1
                }
                else -> {
                    field.append(character)
                    index += 1
                }
            }
        }
        if (inQuotes) fail(StatementRejection.TRUNCATED)
        if (field.isNotEmpty() || record.isNotEmpty()) {
            record.add(field.toString())
            records.add(record)
        }
        return records
    }

    private class BalanceBuilder(
        private val bank: Bank,
        private val accountMasked: String,
    ) {
        private var opening: Money? = null
        private var closing: Money? = null

        fun merge(nextOpening: Money?, nextClosing: Money?) {
            opening = agree(opening, nextOpening)
            closing = agree(closing, nextClosing)
        }

        fun build(): StatementAccountBalance =
            StatementAccountBalance(
                bank = bank,
                accountMasked = accountMasked,
                opening = opening,
                closing = closing,
            )

        private fun agree(current: Money?, incoming: Money?): Money? {
            if (incoming == null) return current
            if (current == null) return incoming
            if (current != incoming) fail(StatementRejection.AMBIGUOUS_HEADER)
            return current
        }
    }

    private data class BookedAt(
        val date: LocalDate,
        val time: LocalDateTime?,
    )

    private data class MovementKey(
        val bankId: String,
        val accountMasked: String,
        val bookedAtRaw: String,
        val direction: String,
        val amount: String,
        val currency: String,
        val description: String,
        val reference: String,
    )

    private class ParseFailure(val reason: StatementRejection) : RuntimeException(reason.name)

    private class ByteLimitExceeded : RuntimeException()

    private class ByteLimitedInputStream(
        private val source: InputStream,
        private val maxBytes: Long,
    ) : InputStream() {
        private var readBytes: Long = 0

        override fun read(): Int {
            val value = source.read()
            if (value >= 0) {
                readBytes += 1
                if (readBytes > maxBytes) throw ByteLimitExceeded()
            }
            return value
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            val count = source.read(buffer, offset, length)
            if (count > 0) {
                readBytes += count
                if (readBytes > maxBytes) throw ByteLimitExceeded()
            }
            return count
        }
    }

    private companion object {
        const val MAX_COLUMNS: Int = 32
        const val YEAR_MIN: Int = 2000
        val SERVICES: Set<String> = setOf("TAMARA", "TABBY")
        const val YEAR_MAX: Int = 2100
        val BANK_ID: Regex = Regex("^[A-Z][A-Z0-9_]{0,63}$")
        val ACCOUNT_MASKED: Regex = Regex("^[0-9A-Za-z*]{1,64}$")
        val DATE: Regex = Regex("""\d{4}-\d{2}-\d{2}""")
        val DATE_TIME: Regex = Regex("""\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(\.\d{1,9})?""")
        val AMOUNT: Regex = Regex("""\d+(\.\d+)?""")

        private fun fail(reason: StatementRejection): Nothing = throw ParseFailure(reason)
    }
}
