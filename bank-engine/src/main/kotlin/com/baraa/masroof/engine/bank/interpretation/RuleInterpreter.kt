package com.baraa.masroof.engine.bank.interpretation

import com.baraa.masroof.engine.bank.*
import java.security.MessageDigest

/** Independent rules interpreter. Receipt fallback is explicit durable SMS metadata, never a device clock read. */
class RuleInterpreter(schema: BankRuleSchema, private val familyAssist: FamilyAssist? = null,
    private val confirmedDefaults: Map<String, RuleFactDefaults> = emptyMap()) : BankInterpreter {
    private val snapshot = schema.copy(rules = schema.rules.map { it.copy(
        phrases = it.phrases.toList(), excludes = it.excludes.toList(),
        labels = it.labels.mapValues { entry -> entry.value.toList() },
        detailLabels = it.detailLabels.mapValues { entry -> entry.value.toList() },
        observations = it.observations.mapValues { entry -> entry.value.toList() }) },
        network = schema.network.copy(bankAliases = schema.network.bankAliases.mapValues { it.value.toList() },
            sourceBankLabels = schema.network.sourceBankLabels.toList(),
            destinationBankLabels = schema.network.destinationBankLabels.toList(),
            networkLabels = schema.network.networkLabels.toList(),
            unidentifiedExternalBankMarkers = schema.network.unidentifiedExternalBankMarkers.toList()))
    // Content identity prevents changing literals under an unchanged declared revision.
    val version = InterpretationVersion(1, VERSION, "literal-v${snapshot.schema}-r${snapshot.revision}-" +
        MessageDigest.getInstance("SHA-256").digest(snapshot.toString().toByteArray(Charsets.UTF_8))
            .toHexString())

    // The snapshot is immutable. Validate its shape and normalized literals once.
    private val supportedSchema = run {
        val networkTerms = snapshot.network.bankAliases.values.flatten() + snapshot.network.sourceBankLabels +
            snapshot.network.destinationBankLabels + snapshot.network.networkLabels + snapshot.network.unidentifiedExternalBankMarkers
        runCatching { snapshot.validate() }.isSuccess && "UNKNOWN" !in snapshot.network.bankAliases &&
            networkTerms.none { SourceText(it).text.none(Char::isLetterOrDigit) } && snapshot.rules.none {
                (it.phrases + it.excludes + it.labels.values.flatten() + it.detailLabels.values.flatten() + it.observations.values.flatten())
                    .any { term -> SourceText(term).text.none(Char::isLetterOrDigit) }
            }
    }

    override fun interpret(input: MessageInput, catalog: BankCatalog): Interpretation =
        interpretWithBanks(input, catalog.candidates(input.sender))

    /** Router-selected bank: never re-detect a sender after an explicit/stored bank choice. */
    fun interpretRouted(input: MessageInput, bank: com.baraa.masroof.finance.value.BankId): Interpretation =
        interpretWithBanks(input, setOf(bank))

    private fun interpretWithBanks(input: MessageInput, banks: Set<com.baraa.masroof.finance.value.BankId>): Interpretation {
        val blockers = linkedSetOf<Blocker>()
        val diagnostics = mutableListOf<InterpretationDiagnostic>()
        val evidence = mutableListOf<Evidence>()
        var inference: FamilySuggestion? = null
        fun problem(code: String, blocker: Blocker = Blocker.VALIDATION_ERROR) {
            blockers += blocker
            diagnostics += InterpretationDiagnostic(code, code, DiagnosticSeverity.WARNING)
        }
        fun result(facts: Facts = Facts(MessageFamily.UNKNOWN), status: ParseStatus = ParseStatus.REVIEW_REQUIRED): Interpretation {
            if (facts.family == MessageFamily.UNKNOWN) blockers += Blocker.UNKNOWN_FAMILY
            return Interpretation(input.evidenceId, version, banks.singleOrNull(), facts, status,
                inference?.let { Confidence(it.score,listOf("family_origin:${it.origin}","model:${it.modelVersion}")) }, evidence.toList(), blockers.toSet(), diagnostics.toList(), inference)
        }
        if (banks.size != 1) {
            problem("SENDER_NOT_UNIQUE", if (banks.isEmpty()) Blocker.UNKNOWN_BANK else Blocker.AMBIGUOUS_BANK)
            return result()
        }
        if (input.body.length > MAX_BODY) { problem("MESSAGE_TOO_LONG"); return result() }
        val source = SourceText(input.body)
        fun contains(term: String) = source.phrase(term).containsMatchIn(source.text)
        // Security/non-execution gates are built in; a custom bank rule cannot exclude them.
        val security = otpEvidence(source)
        if (security.isNotEmpty()) {
            evidence += security
            return result(Facts(MessageFamily.OTP), ParseStatus.NON_FINANCIAL)
        }
        source.segmentInlinePurchase().segmentTransferParties()
        if (!supportedSchema) {
            problem("UNSUPPORTED_RULE_CAPABILITY", Blocker.UNSUPPORTED_RULE_SCHEMA); return result()
        }
        // The first meaningful line supplies the family cue; party/reference fields cannot do so.
        val first = source.text.indexOfFirst(Char::isLetterOrDigit)
        var lineStart = if (first < 0) 0 else source.text.lastIndexOf('\n', first).let { it + 1 }
        val firstEnd = source.text.indexOf('\n', lineStart).let { if (it < 0) source.text.length else it }
        // A fixed courtesy header is not financial authority. Only an explicitly
        // configured balance/statement title on the next meaningful line may follow it.
        // A rule whose own cue is a sentence («تم سداد …») may follow a greeting that carries the customer's name.
        val sentences = snapshot.rules.associateWith { it.observations["title.sentence"].orEmpty() }
        val greeting = source.text.substring(lineStart, firstEnd).trim()
        val greetsByName = GREETINGS.any { source.phrase(it).find(greeting)?.range?.first == 0 }
        if (greetsByName || greeting in setOf("عزيزي العميل،", "عزيزي العميل,")) {
            val next = (firstEnd until source.text.length).firstOrNull { source.text[it].isLetterOrDigit() } ?: -1
            if (next >= 0) {
                val nextStart = source.text.lastIndexOf('\n', next).let { it + 1 }
                val nextEnd = source.text.indexOf('\n', nextStart).let { if (it < 0) source.text.length else it }
                val nextTitle = source.text.substring(nextStart, nextEnd).trimStart()
                if (!greetsByName && snapshot.rules.filter { it.family == MessageFamily.BALANCE_NOTICE }.any { rule ->
                    rule.phrases.any { source.phrase(it).find(nextTitle)?.range?.first == 0 }
                } || sentences.values.flatten().any { source.phrase(it).find(nextTitle)?.range?.first == 0 }) lineStart = nextStart
            }
        }
        val lineEnd = source.text.indexOf('\n', lineStart).let { if (it < 0) source.text.length else it }
        val rawTitle = source.text.substring(lineStart, lineEnd)
        val leading = rawTitle.length - rawTitle.trimStart().length
        val title = rawTitle.trimStart()
        val roleLabels = (snapshot.rules.flatMap { it.labels.values.flatten() + it.detailLabels.values.flatten() } +
            snapshot.network.sourceBankLabels + snapshot.network.destinationBankLabels + snapshot.network.networkLabels + ObservationExtractor.roleHeaders().values.flatten() + SECONDARY).distinct()
        val rolePrefixes = roleLabels.map { KnownExpressions.of("^" + source.phrase(it).pattern) }
        fun roleEnd(text: String) = rolePrefixes.mapNotNull { it.find(text)?.range?.last?.plus(1) }.maxOrNull() ?: 0
        val roleEnd = roleEnd(title)
        // Arabic conjunctions may join two independent family cues; never hide that collision.
        fun titleMatches(phrase: String, balanceTitle: Boolean = false) = (if (phrase.firstOrNull() in '\u0600'..'\u06ff') listOf(phrase, "و$phrase") else listOf(phrase))
            .flatMap { source.phrase(it).findAll(title).toList() }
            .filter { roleEnd == 0 || (it.range.first == 0 &&
                (it.range.last + 1 > roleEnd || balanceTitle && it.range.last + 1 == roleEnd)) }
        if (KnownExpressions.of("^ *اسم المستفيد *: *[^\\n]+\\n+ *الاسم المختصر *: *[^\\n]+\\n+ *حالة *: *(?:غير نشط|نشط) *(?:\\n+ *(?:حساب|بنك|في) *: *[^\\n]+)*$").matches(source.text.trim())) {
            evidence += source.evidence("notice.beneficiary.directory", "family", 0..(source.text.length - 1))
            return result(Facts(MessageFamily.NON_FINANCIAL), ParseStatus.NON_FINANCIAL)
        }
        val spansByRule = snapshot.rules.associateWith { rule -> rule.phrases.flatMap {
            titleMatches(it, rule.family == MessageFamily.BALANCE_NOTICE)
        }.map { it.range } }
        val candidates = snapshot.rules.filter { rule -> spansByRule.getValue(rule).isNotEmpty() && rule.excludes.none(::contains) }
        // A configured compound title (e.g. refund of a purchase) consumes its nested literal,
        // but independent movement cues on another span still conflict.
        val refundSpans = candidates.filter { it.family == MessageFamily.REFUND }.flatMap { spansByRule.getValue(it) }
        var matching = candidates.filter { rule ->
            rule.family != MessageFamily.PURCHASE || spansByRule.getValue(rule).any { span ->
                refundSpans.none { it.first <= span.first && it.last >= span.last && it != span }
            }
        }
        matching.forEach { rule -> spansByRule.getValue(rule).forEach { span ->
            evidence += source.evidence(rule.id, "family", (lineStart + leading + span.first)..(lineStart + leading + span.last))
        } }
        if (matching.isNotEmpty() && matching.map { it.family to it.direction }.distinct().size != 1) {
            problem("FAMILY_OR_DIRECTION_CONFLICT", Blocker.CONFLICTING_FACTS); return result()
        }
        if (matching.isEmpty()) {
            val suggestion = familyAssist?.suggest(input,title)
            val supported = suggestion?.let { candidate -> snapshot.rules.filter {it.family==candidate.family} }.orEmpty()
            if (suggestion!=null && supported.isNotEmpty() && suggestion.family in assistFinancialFamilies) {
                inference = suggestion
                matching = supported
                if (lineEnd>lineStart+leading) evidence += source.evidence("family.${suggestion.origin.name.lowercase()}","family",(lineStart+leading)..(lineEnd-1))
            }
        }
        val family = matching.firstOrNull()?.family ?: MessageFamily.UNKNOWN
        // The bank speaks of its own financing in the title itself: no separate line names the lender.
        val financingSentence = inference == null && matching.isNotEmpty() && matching.all { it.observations["financing.own"].orEmpty().isNotEmpty() }
        val direction = matching.firstOrNull()?.direction ?: MoneyDirection.UNKNOWN
        if (family==MessageFamily.UNKNOWN) {
            problem("UNKNOWN_FAMILY",Blocker.UNKNOWN_FAMILY)
            matching = snapshot.rules // Review-only extraction of labelled facts; never automatic authority.
        }
        val familyPhrases = matching.flatMap {it.phrases} + listOfNotNull(title.takeIf {inference!=null})
        val defaults = matching.takeIf { family != MessageFamily.UNKNOWN }.orEmpty().mapNotNull { confirmedDefaults[it.id] }.distinct().let { all ->
            agreed(all).also { if (all.isNotEmpty() && it == null) problem("CONFIRMED_DEFAULT_CONFLICT", Blocker.CONFLICTING_FACTS) }
        }
        val matchingTitleSpans = matching.flatMap { spansByRule.getValue(it) }
        // A second bare movement cue still conflicts; moving it into a party field does not.
        snapshot.rules.filter { it.family != family && it.excludes.none(::contains) }.forEach { rule ->
            rule.phrases.forEach { phrase -> source.phrase(phrase).findAll(source.text).forEach { match ->
                val start = source.text.lastIndexOf('\n', match.range.first).let { it + 1 }
                val end = source.text.indexOf('\n', match.range.last).let { if (it < 0) source.text.length else it }
                val line = source.text.substring(start, end)
                val indent = line.length - line.trimStart().length
                val bound = roleEnd(line.trimStart())
                val cueAtStart = match.range.first == start + indent
                val consumedTitle = family == MessageFamily.REFUND && rule.family == MessageFamily.PURCHASE && start == lineStart && matchingTitleSpans.any {
                    match.range.first >= lineStart + leading + it.first && match.range.last <= lineStart + leading + it.last
                }
                if (!consumedTitle && (bound == 0 || (cueAtStart && match.value.length > bound))) {
                    problem("FAMILY_CONTEXT_CONFLICT", Blocker.CONFLICTING_FACTS)
                    evidence += source.evidence(rule.id, "family", match.range)
                }
            } }
        }
        if (hasQuotedContext(source)) problem("QUOTED_MESSAGE_CONTEXT")
        // A configured refund title (a released card hold) consumes its own cancellation wording.
        val unproven = unprovenExecutionRanges(source).filterNot { cue -> family == MessageFamily.REFUND && matchingTitleSpans.any { span ->
            cue.first >= lineStart + leading + span.first && cue.last <= lineStart + leading + span.last } }
        if (family !in INFORMATIONAL && unproven.isNotEmpty()) problem("EXECUTION_NOT_PROVEN")
        if (hasNoticeContext(source) && family !in setOf(MessageFamily.NON_FINANCIAL, MessageFamily.BALANCE_NOTICE))
            problem("MOVEMENT_NOTICE_CONFLICT", Blocker.CONFLICTING_FACTS)
        // An unrecognized title claims no family for transfer wording to contradict, so an
        // exact learned template for the same bank keeps its authority over the message.
        if ((family == MessageFamily.TRANSFER_IN && OUTGOING.any(::contains)) ||
            (family == MessageFamily.TRANSFER_OUT && INCOMING.any(::contains)) ||
            (family !in setOf(MessageFamily.TRANSFER_IN, MessageFamily.TRANSFER_OUT, MessageFamily.UNKNOWN) && TRANSFER_CONTEXT.any { term ->
                source.phrase(term).findAll(source.text).any { cue ->
                    family != MessageFamily.REFUND || matchingTitleSpans.none { span ->
                        cue.range.first >= lineStart + leading + span.first && cue.range.last <= lineStart + leading + span.last }
                }
            }))
            problem("TRANSFER_CONTEXT_CONFLICT", Blocker.CONFLICTING_FACTS)
        val supported = family in SUPPORTED
        if (!supported) problem("FAMILY_NOT_IMPLEMENTED", Blocker.UNSUPPORTED_RULE_SCHEMA)
        val expected = if (family in setOf(MessageFamily.REFUND, MessageFamily.TRANSFER_IN)) MoneyDirection.INCOMING else MoneyDirection.OUTGOING
        // An unrecognized title has no claimed direction to contradict. It remains
        // review-only here, while an exact learned template may supply that proof.
        if (family != MessageFamily.UNKNOWN && family !in INFORMATIONAL && direction != expected)
            problem("UNSAFE_DIRECTION", Blocker.CONFLICTING_FACTS)

        fun labels(field: ExtractionField): List<String> {
            val sets=matching.map {it.labels[field].orEmpty()}
            // Unknown messages retain only unambiguous merchant labels. A loan/account "from"
            // role must not become a merchant merely because a refund profile also uses it.
            return if (family==MessageFamily.UNKNOWN && field==ExtractionField.MERCHANT)
                sets.drop(1).fold(sets.firstOrNull().orEmpty().toSet()) {common,next->common.intersect(next.toSet())}.toList()
            // Built in like TIME_LABELS: stored bank definitions are never rewritten, so common Arabic
            // amount roles (ب١٠٠ريال, بقيمة 100 ريال) must reach existing installs through the engine.
            else (sets.flatten() + if (field == ExtractionField.AMOUNT) AMOUNT_ROLES else emptyList()).distinct()
        }
        // Opt-in rule capabilities apply only when the message title carries one of the rule's listed phrases.
        fun titleOptIn(key: String) = matching.flatMap { it.observations[key].orEmpty() }.filter { source.phrase(it).containsMatchIn(title) }
        val suffixLabels = titleOptIn("label.suffix").isNotEmpty()
        val currencies = RoleLineReader(source, mapOf("principalCurrency" to listOf("العملة", "currency")), evidence, roleLabels, suffixLabels)
            .read("principalCurrency")
        val currency = currencies.map { it.normalized }.distinct().singleOrNull()
        if (currencies.isNotEmpty() && (currency == null || MoneyGrammar.withCurrency("1", currency) == null))
            problem("INVALID_OR_CONFLICTING_PRINCIPAL_CURRENCY", Blocker.CONFLICTING_FACTS)
        val details = DetailExtractor(source, matching.flatMap { it.detailLabels.entries }.groupBy({ it.key }, { it.value }).mapValues { it.value.flatten().distinct() }, evidence, ::problem, roleLabels, matching.flatMap {it.observations["fee.sar_unlabeled"].orEmpty()}.distinct(), defaults?.currency?.name).read()
        val secondaryRanges = details.reserved.toMutableList()
        // Reserve all known secondary roles even when the selected rule does not expose them.
        SECONDARY.forEach { label ->
            KnownExpressions.of("(?m)^ *" + source.role(label).pattern + "[ \\t]*:?[ \\t]*" + MoneyGrammar.VALUE).findAll(source.text).forEach { secondaryRanges += it.range }
        }
        val primary = PrimaryFieldExtractor(source, ::labels, currency, secondaryRanges, evidence, ::problem, defaults?.currency?.name,
            matching.any { it.observations["balance.signed"].orEmpty().isNotEmpty() }, inlineAmountRoles = AMOUNT_ROLES,
            receivedOn = input.receivedAt.atZone(java.time.ZoneId.of("Asia/Riyadh")).toLocalDate())
        val negativeBalance = primary.negativeBalance()
        val balance = primary.money(ExtractionField.AVAILABLE_BALANCE) ?: negativeBalance?.takeIf { it.amount.signum() == 0 }
        if (balance != null && negativeBalance != null && negativeBalance.amount.signum() > 0)
            problem("CONFLICTING_AVAILABLE_BALANCE", Blocker.CONFLICTING_FACTS)
        val standaloneAmount = matching.flatMap { it.observations["amount.standalone"].orEmpty() }
            .any { source.phrase(it).containsMatchIn(title) }
        val amount = if (family in INFORMATIONAL) null else primary.money(ExtractionField.AMOUNT, standaloneAmount,
            matching.flatMap { it.observations["amount.title"].orEmpty() })
        // A financing just granted is a notice, but the sum it names is what the owner now owes.
        val granted = if (financingSentence && family == MessageFamily.NON_FINANCIAL) primary.money(ExtractionField.AMOUNT) else null
        // A withdrawal states what the machine gave and what it charged on two lines: two amounts, never one.
        val withdrawalFee = if (family != MessageFamily.WITHDRAWAL) null else matching.flatMap { it.observations["fee.withdrawal"].orEmpty() }.distinct()
            .flatMap { label -> KnownExpressions.of("(?m)^ *" + source.role(label).pattern + "[ \\t]*:?[ \\t]*" + MoneyGrammar.VALUE).findAll(source.text).toList() }
            .mapNotNull { match -> evidence += source.evidence("extract.money.withdrawal-fee", "FEE", match.range); MoneyGrammar.read(match) }.distinct().singleOrNull()
        // The fee line of a transfer is read already as the message's one fee: a rule that says so gives it to the transfer.
        // A label the shared fee grammar does not know («الرسوم:SAR 0.58») is read here, by that rule's own word.
        val transferFeeLabels = if (family != MessageFamily.TRANSFER_OUT) emptyList() else matching.flatMap { it.observations["fee.transfer"].orEmpty() }.distinct()
        val statedTransferFee = details.fee?.takeIf { transferFeeLabels.any { label -> source.phrase(label).containsMatchIn(source.text) } }
            ?: transferFeeLabels.flatMap { label -> KnownExpressions.of("(?m)^ *" + source.phrase(label).pattern + "[ \\t]*:[ \\t]*" + MoneyGrammar.VALUE + " *$").findAll(source.text).toList() }
                .mapNotNull { match -> evidence += source.evidence("extract.money.transfer-fee", "FEE", match.range); MoneyGrammar.read(match) }.distinct().singleOrNull()
        val card = primary.card()
        val sourceObservedValue = defaults?.sourceObservedValue
        val account = primary.account(ExtractionField.SOURCE_ACCOUNT, defaults?.source?.maskedNumber?.takeIf {
            family !in INFORMATIONAL && (family !in setOf(MessageFamily.CARD_PAYMENT, MessageFamily.CARD_TOP_UP) || sourceObservedValue != null) &&
                (!primary.hasCardReferenceRole() || family == MessageFamily.WITHDRAWAL || sourceObservedValue != null)
        }, sourceObservedValue)
        val destination = primary.account(ExtractionField.DESTINATION_ACCOUNT, defaults?.destination?.maskedNumber?.takeIf {
            family !in INFORMATIONAL && !primary.hasCardReferenceRole()
        }, defaults?.destinationObservedValue)
        if (card != null && account == null && destination == null && primary.usedAccountCurrencyForAmount &&
            family in setOf(MessageFamily.PURCHASE, MessageFamily.REFUND, MessageFamily.BILL_PAYMENT)) problem("CARD_PRINCIPAL_CURRENCY_UNCONFIRMED")
        val merchant = primary.merchant()
        val times = primary.transactionTimes(ignoreUnbound = family in INFORMATIONAL)
        val receiptTime = times.isEmpty() && input.durableSmsReceipt && diagnostics.none {
            it.code in setOf("INVALID_TIME", "UNBOUND_TIME_ROLE", "CONFLICTING_TIME") }
        if(receiptTime && family !in INFORMATIONAL) diagnostics += InterpretationDiagnostic(
            "DURABLE_RECEIPT_TIME", "Transaction time uses the persisted SMS receipt", DiagnosticSeverity.INFO)
        if (family !in INFORMATIONAL) {
            if (amount == null || amount.amount.signum() <= 0) problem("MISSING_POSITIVE_PRINCIPAL")
            if (times.size != 1 && !receiptTime) problem("MISSING_TRANSACTION_TIME")
            if (family in setOf(MessageFamily.PURCHASE, MessageFamily.REFUND) && card == null && account == null && destination == null) problem("MISSING_CARD_ROLE")
            if (family in setOf(MessageFamily.WITHDRAWAL, MessageFamily.CARD_PAYMENT, MessageFamily.CARD_TOP_UP, MessageFamily.BILL_PAYMENT, MessageFamily.FINANCING_INSTALLMENT) &&
                account == null && !(family in setOf(MessageFamily.BILL_PAYMENT, MessageFamily.WITHDRAWAL) && card != null)) problem("MISSING_SOURCE_ROLE")
            // A rule may say its money must leave a known place: with none it waits, instead of leaving nowhere.
            if (account == null && (matching.any { it.observations["source.required"].orEmpty().isNotEmpty() } ||
                    withdrawalFee != null && withdrawalFee.amount.signum() > 0))
                problem("MISSING_SOURCE_ROLE")
        }
        if (family in setOf(MessageFamily.CARD_PAYMENT, MessageFamily.CARD_TOP_UP) && card == null) problem("MISSING_CARD_ROLE")
        if (family == MessageFamily.BILL_PAYMENT && details.biller == null) problem("MISSING_BILLER_ROLE")
        if (family == MessageFamily.FINANCING_INSTALLMENT && details.counterparty == null && !financingSentence) problem("MISSING_FINANCING_ROLE")
        if (details.foreign != null && amount != null && details.foreign.currency == amount.currency && details.foreign != amount)
            problem("CONFLICTING_FOREIGN_PRINCIPAL", Blocker.CONFLICTING_FACTS)
        val observations = matching.flatMap { it.observations.entries }.groupBy({ it.key }, { it.value }).mapValues { it.value.flatten().distinct() }
        val network = TransferNetworkResolver(source, snapshot.network, observations, evidence, ::problem, defaults != null)
            .resolve(family, banks.single(), familyPhrases, details.counterparty != null && (if (family == MessageFamily.TRANSFER_IN) destination != null else account != null))
        val observed = ObservationExtractor(source, observations, family, familyPhrases, evidence, ::problem).read()
        if (observed.card == CardChannel.STATEMENT && family !in INFORMATIONAL) problem("STATEMENT_CHANNEL_IN_MOVEMENT", Blocker.CONFLICTING_FACTS)
        if (observed.balanceMarker && balance == null && negativeBalance == null) problem("MISSING_OBSERVED_BALANCE")
        val transfer = family in setOf(MessageFamily.TRANSFER_IN, MessageFamily.TRANSFER_OUT)
        if (transfer && account == null && (family == MessageFamily.TRANSFER_OUT || details.counterparty == null && defaults?.destination == null)) problem("MISSING_TRANSFER_SOURCE")
        if (transfer && destination == null && (family == MessageFamily.TRANSFER_IN || details.counterparty == null && defaults?.source == null)) problem("MISSING_TRANSFER_DESTINATION")
        val sourceBank = if (family == MessageFamily.TRANSFER_IN) {
            if (network.kind == BankNetwork.INTRA_BANK) banks.single() else network.source
        } else network.source ?: banks.single()
        val destinationBank = if (family in setOf(MessageFamily.TRANSFER_IN, MessageFamily.REFUND)) network.destination ?: banks.single()
            else if (network.kind == BankNetwork.INTRA_BANK) banks.single() else network.destination
        // One original source range cannot authorize two different field roles.
        val roleEvidence = evidence.filter { it.field != "family" && !it.field.startsWith("observation.") }
        if (roleEvidence.any { a -> roleEvidence.any { b -> a.field != b.field && a.start < b.end && b.start < a.end } })
            problem("FIELD_ROLE_CONFLICT", Blocker.CONFLICTING_FACTS)
        val familyCollision = diagnostics.any { it.code in setOf("FAMILY_CONTEXT_CONFLICT", "MOVEMENT_NOTICE_CONFLICT", "TRANSFER_CONTEXT_CONFLICT", "STATEMENT_CHANNEL_IN_MOVEMENT") }
        val facts = Facts(if (familyCollision) MessageFamily.UNKNOWN else family, amount, if (family in INFORMATIONAL || family==MessageFamily.UNKNOWN) null else direction,
            sourceAccount = account?.let { AccountReference(sourceBank, it) },
            destinationAccount = destination?.let { AccountReference(destinationBank, it) },
            card = card?.let { CardReference(banks.single(), it) }, merchant = merchant,
            availableBalance = balance, occurredAtLocal = times.singleOrNull(),
            occurredAt = input.receivedAt.takeIf {receiptTime && family !in INFORMATIONAL}, outstandingBalance = details.due ?: granted, transferFee = (withdrawalFee ?: statedTransferFee)?.takeIf { it.amount.signum() > 0 },
            labeledForeignAmount = details.foreign ?: amount?.takeIf { it.currency != com.baraa.masroof.finance.value.Currency.SAR }, internationalFee = details.fee?.takeIf { family in setOf(MessageFamily.PURCHASE,MessageFamily.REFUND) }, exchangeRate = details.rate,
            paymentDueDate = details.dueDate, transactionReference = details.reference, counterparty = details.counterparty ?: senderAfterAccount(source, family, labels(ExtractionField.SOURCE_ACCOUNT)),
            biller = details.biller, billerCode = details.billerCode, bankNetwork = network.kind,
            cardChannel = observed.card, purchaseChannel = observed.purchase, loanType = observed.loan ?: LoanType.PERSONAL.takeIf { financingSentence },
            salaryIncomeWording = observed.salary,
            debitSourceAccountLast4 = account?.takeIf { observed.card == CardChannel.DEBIT && family in setOf(MessageFamily.PURCHASE, MessageFamily.REFUND) },
            executionState = if (family in INFORMATIONAL || blockers.isNotEmpty()) null else "EXECUTED",
            negativeAvailableBalance = negativeBalance?.takeIf { it.amount.signum() > 0 })
        return result(facts, when {
            blockers.isNotEmpty() -> ParseStatus.REVIEW_REQUIRED
            family in INFORMATIONAL -> ParseStatus.NON_FINANCIAL
            else -> ParseStatus.SUCCESS
        })
    }

    companion object {
        const val VERSION = "bank-rules-independent-v24"

        /**
         * Two rules of one family may read the same title: one the owner's app was given earlier, one it ships now. When
         * both are linked to the same account and currency they say the same thing, also when only one of them is linked
         * by the digits the message writes. Null when they name different accounts, currencies or digits.
         */
        private fun agreed(all: List<RuleFactDefaults>): RuleFactDefaults? {
            val first = all.firstOrNull() ?: return null
            val sources = all.mapNotNull { it.sourceObservedValue }.distinct()
            val destinations = all.mapNotNull { it.destinationObservedValue }.distinct()
            if (sources.size > 1 || destinations.size > 1 || all.any { it.source != first.source || it.destination != first.destination || it.currency != first.currency }) return null
            return first.copy(sourceObservedValue = sources.singleOrNull(), destinationObservedValue = destinations.singleOrNull())
        }
        private const val MAX_BODY = 16000
        private val INCOMING = listOf("حوالة واردة", "حوالة مالية واردة", "حوالة فورية واردة", "تحويل وارد", "incoming transfer", "fund transfer credited", "salary credited")
        private val OUTGOING = listOf("حوالة صادرة", "حوالة مالية صادرة", "حوالة فورية صادرة", "تحويل صادر", "outgoing transfer", "fund transfer debited", "transfer sent")
        private val TRANSFER_CONTEXT = INCOMING + OUTGOING + listOf("fund transfer", "حوالة", "تحويل")
        private val SECONDARY = listOf("رسوم:", "available balance", "balance", "الرصيد المتاح", "الرصيد", "due amount", "outstanding balance", "المبلغ المستحق", "fee amount", "مبلغ الرسوم", "tax amount", "مبلغ الضريبة", "minimum amount", "minimum payment", "الحد الادني للسداد", "foreign amount", "المبلغ الاجنبي", "international fee", "رسوم العمليات الدولية")
        private val GREETINGS = listOf("مرحبا", "مرحباً", "هلا", "أهلا", "أهلاً")
        private val AMOUNT_ROLES = listOf("ب", "بقيمة", "بمبلغ")
        private val INFORMATIONAL = setOf(MessageFamily.NON_FINANCIAL, MessageFamily.BALANCE_NOTICE)
        /** What follows the account is the other side of the transfer, not a person. */
        private val NOT_A_NAME = listOf("الى ", "إلى ", "الي ", "لحساب", "to ", "حساب ")
        private const val SENDER_AFTER_ACCOUNT = "[ \\t:]*[*x]{0,4}[0-9]{3,6}[*x]{0,4}[ \\t;,،-]+(?<name>[^0-9*\\n\\r]+)$"

        /**
         * The sender's name written after the sender's masked account on one line of an incoming transfer
         * («من *1111 FIRST PERSON», «من1111* FIRST PERSON»). It never changes which message parses: it only fills a
         * counterparty no labelled line gave, so the holder of the sending account is known.
         */
        private fun senderAfterAccount(source: SourceText, family: MessageFamily, sourceLabels: List<String>): String? {
            if (family != MessageFamily.TRANSFER_IN) return null
            return sourceLabels.distinct().flatMap { label ->
                // The label may touch the account digits, so its word-boundary guard is dropped as role prefixes do.
                KnownExpressions.of("(?m)^ *" + source.phrase(label).pattern.removeSuffix("(?![\\p{L}\\p{N}_])") + SENDER_AFTER_ACCOUNT)
                    .findAll(source.text).map { source.original(it.groups["name"]!!.range).trim() }.toList()
            }.filter { name -> name.any(Char::isLetter) && name.length <= 160 && NOT_A_NAME.none { name.lowercase().startsWith(it) } }
                .distinct().singleOrNull()
        }
        private val SUPPORTED = INFORMATIONAL + setOf(MessageFamily.PURCHASE, MessageFamily.REFUND, MessageFamily.WITHDRAWAL, MessageFamily.FEE, MessageFamily.CARD_PAYMENT, MessageFamily.CARD_TOP_UP, MessageFamily.BILL_PAYMENT, MessageFamily.FINANCING_INSTALLMENT, MessageFamily.TRANSFER_IN, MessageFamily.TRANSFER_OUT)
    }
}
