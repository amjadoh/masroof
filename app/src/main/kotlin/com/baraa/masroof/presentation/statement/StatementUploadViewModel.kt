package com.baraa.masroof.presentation.statement

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.baraa.masroof.application.dashboard.SignedMoneyAmount
import com.baraa.masroof.application.statement.DriftedAccount
import com.baraa.masroof.application.statement.FiguresNow
import com.baraa.masroof.application.statement.PickedStatement
import com.baraa.masroof.application.statement.PlannedOrder
import com.baraa.masroof.application.statement.RefusedStatement
import com.baraa.masroof.application.statement.StatementLine
import com.baraa.masroof.application.statement.StatementLineKind
import com.baraa.masroof.application.statement.StatementLineReading
import com.baraa.masroof.application.statement.StatementPlan
import com.baraa.masroof.application.statement.StatementPreview
import com.baraa.masroof.application.statement.StatementUploads
import com.baraa.masroof.core.money.Currency
import com.baraa.masroof.domain.statement.ActualPrepaid
import com.baraa.masroof.domain.model.Bank
import com.baraa.masroof.domain.model.FinancialTransaction
import com.baraa.masroof.domain.model.FinancialTransactionType
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class StatementUploadStep { PICK, READING, PREVIEW, APPLYING, DONE }

/** What stopped, told by what it left behind. */
enum class StatementFailure {
    /** Nothing was changed. */
    NOTHING_CHANGED,
    /** The ledger was saved; what follows it is finished at the next start. */
    SAVED,
    /** Taking it back did not finish; another try goes on from there. */
    UNDO,
}

/** One account or card of the uploaded statements. [after] is its balance once applied, or what was owed on a card. */
data class StatementAccountUi(
    val bank: Bank,
    val number: String,
    val card: Boolean,
    val from: LocalDate,
    val to: LocalDate,
    val after: SignedMoneyAmount?,
    val isNew: Boolean = false,
    /** Payments of a financing the file defines on this account, and the first of them. */
    val installments: Int = 0,
    val firstInstallment: LocalDate? = null,
)

/** One movement of the plan. [was] is the amount the app had, when that changes. */
data class StatementRowUi(
    val id: String,
    val name: String?,
    val type: FinancialTransactionType,
    val date: LocalDate,
    val amount: SignedMoneyAmount,
    val was: SignedMoneyAmount? = null,
)

/** One figure of his banks a file gives: [was] here, [will] be. Null [will]: a financing that is over. */
data class ActualFigureUi(val bank: Bank, val number: String?, val was: SignedMoneyAmount?, val will: SignedMoneyAmount?, val isNew: Boolean = false)

data class StatementUploadUiState(
    val step: StatementUploadStep = StatementUploadStep.PICK,
    val lines: Int = 0,
    val accounts: List<StatementAccountUi> = emptyList(),
    val missing: List<StatementRowUi> = emptyList(),
    val corrected: List<StatementRowUi> = emptyList(),
    val appOnly: List<StatementRowUi> = emptyList(),
    /** Lines whose message the owner had ignored: not added, on his word. */
    val ignored: List<StatementRowUi> = emptyList(),
    /** Lines that may be a foreign purchase already here: not added until its rate is known. */
    val undetermined: List<StatementRowUi> = emptyList(),
    val refused: List<RefusedStatement> = emptyList(),
    val nothingToChange: Boolean = false,
    val failed: StatementFailure? = null,
    /** Movements the owner changed after the statement, left as they are when it was taken back. */
    val keptOnUndo: Int = 0,
    /** When the upload that can be taken back was applied; null when there is none. */
    val lastUploadAt: Instant? = null,
    /** Accounts whose balance here is not what their bank last wrote. */
    val drifted: List<DriftedAccount> = emptyList(),
    /** The day of the figures the owner read in his banks, when a file gives them. */
    val actualOn: LocalDate? = null,
    /** All that such a file would change, shown before it is applied. */
    val balances: List<ActualFigureUi> = emptyList(),
    val loans: List<ActualFigureUi> = emptyList(),
    val orders: List<PlannedOrder> = emptyList(),
    /** Money on prepaid cards, said beside the cash and not in it. */
    val prepaid: List<ActualPrepaid> = emptyList(),
)

/** Drives one upload: pick any number of files, see one plan, apply it with one tap, take it back with another. */
class StatementUploadViewModel(
    private val uploads: StatementUploads,
    private val learn: suspend (StatementPlan) -> Unit = {},
    private val drift: suspend () -> List<DriftedAccount> = { emptyList() },
    private val zone: ZoneId = ZoneId.systemDefault(),
    private val figures: suspend () -> FiguresNow = { FiguresNow() },
) : ViewModel() {
    private val _uiState = MutableStateFlow(StatementUploadUiState())
    val uiState: StateFlow<StatementUploadUiState> = _uiState.asStateFlow()
    private var preview: StatementPreview? = null
    /** The figures before the file, kept so that the page after «apply» still says what each one was. */
    private var shown = FiguresNow()
    private val _received = MutableStateFlow(false)

    /** True when another app handed statements over and this page did not open for them yet. */
    val received: StateFlow<Boolean> = _received.asStateFlow()

    /** Statements shared to the app from the bank's app or a file manager. */
    fun receive(files: List<PickedStatement>) {
        if (files.isEmpty() || busy()) return
        read(files)
        _received.value = true
    }

    fun onOpened() { _received.value = false }

    /** What the page shows before a file is picked. */
    fun refresh() {
        viewModelScope.launch {
            val last = quietly(null) { uploads.last() }
            val drifted = quietly(emptyList()) { drift() }
            val prepaid = quietly(emptyList()) { uploads.prepaid() }
            _uiState.update { it.copy(lastUploadAt = last?.let { upload -> Instant.ofEpochMilli(upload.atEpochMillis) }, drifted = drifted, prepaid = prepaid) }
        }
    }

    fun read(files: List<PickedStatement>) {
        if (files.isEmpty() || busy()) return
        _uiState.update { StatementUploadUiState(step = StatementUploadStep.READING, lastUploadAt = it.lastUploadAt, drifted = it.drifted, prepaid = it.prepaid) }
        viewModelScope.launch {
            val read = quietly(null) { uploads.preview(files) }
            val now = if (read?.plan?.actuals == null) FiguresNow() else quietly(FiguresNow()) { figures() }
            shown = now
            preview = read?.takeIf { it.plan.accounts.isNotEmpty() || it.statements.any { file -> file.actuals != null } }
            _uiState.update { before ->
                if (read == null) before.copy(step = StatementUploadStep.PICK, failed = StatementFailure.NOTHING_CHANGED)
                else before.copy(step = if (preview == null) StatementUploadStep.PICK else StatementUploadStep.PREVIEW, refused = read.refused).with(read.plan)
            }
        }
    }

    fun apply() {
        val current = preview ?: return
        if (busy()) return
        _uiState.update { it.copy(step = StatementUploadStep.APPLYING, failed = null) }
        viewModelScope.launch {
            val applied = quietly(null) { uploads.apply(current) }
            if (applied == null) {
                if (uploads.unfinished()) {
                    preview = null
                    _uiState.update { StatementUploadUiState(failed = StatementFailure.SAVED) }
                } else _uiState.update { it.copy(step = StatementUploadStep.PREVIEW, failed = StatementFailure.NOTHING_CHANGED) }
                return@launch
            }
            preview = null
            _uiState.update { it.copy(step = StatementUploadStep.DONE).with(applied) }
            refresh()
            quietly(Unit) { learn(applied) }
        }
    }

    fun undo() {
        if (busy()) return
        _uiState.update { it.copy(step = StatementUploadStep.APPLYING, failed = null) }
        viewModelScope.launch {
            val undone = quietly(null) { uploads.undoLast() }
            _uiState.value = StatementUploadUiState(failed = StatementFailure.UNDO.takeIf { undone == null }, keptOnUndo = undone?.kept ?: 0)
            refresh()
        }
    }

    /** Leaves a plan that was not applied, or the result of one that was. */
    fun close() {
        if (busy()) return
        preview = null
        _uiState.update { StatementUploadUiState(lastUploadAt = it.lastUploadAt, drifted = it.drifted, prepaid = it.prepaid) }
    }

    private fun busy() = _uiState.value.step == StatementUploadStep.READING || _uiState.value.step == StatementUploadStep.APPLYING

    private suspend fun <T> quietly(fallback: T, block: suspend () -> T): T = try {
        withContext(Dispatchers.IO) { block() }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        fallback
    }

    private fun StatementUploadUiState.with(plan: StatementPlan) = copy(
        lines = plan.lines.size,
        accounts = plan.accounts.map { account ->
            val figure = plan.actuals?.balances?.get(account.account) ?: if (account.account.card) account.closing else account.balanceAfter
            StatementAccountUi(account.account.bank, account.account.accountMasked, account.account.card, account.coverage.periodStart,
                account.coverage.periodEnd, figure?.let { SignedMoneyAmount(it, Currency.SAR) }, account.isNew,
                plan.installments.filter { it.account == account.account }.sumOf { it.amounts.size }, plan.installments.filter { it.account == account.account }.minOfOrNull { it.firstDue })
        },
        missing = plan.added.map { it.toUi() }.sortedByDescending { it.date },
        corrected = plan.corrected.map { it.after.toUi(was = it.before) }.sortedByDescending { it.date },
        appOnly = plan.appOnly.map { it.toUi() }.sortedByDescending { it.date },
        ignored = plan.leftByOwner.map { it.toUi() }.sortedByDescending { it.date },
        undetermined = plan.undetermined.map { it.toUi() }.sortedByDescending { it.date },
        balances = plan.actuals?.balances.orEmpty().map { (account, amount) -> ActualFigureUi(account.bank, account.accountMasked,
            shown.balances["${account.bank.id}:${account.accountMasked}"], SignedMoneyAmount(amount, Currency.SAR), isNew = plan.accounts.any { it.account == account && it.isNew } || account in plan.newlyOwned) },
        loans = plan.actuals?.let { actuals -> actuals.loans.map { (loan, left) -> ActualFigureUi(loan.first, null, shown.loans[loan.first.id to loan.second]?.signed(), SignedMoneyAmount(left, Currency.SAR)) } +
            actuals.closedLoans.map { loan -> ActualFigureUi(loan.first, null, shown.loans[loan.first.id to loan.second]?.signed(), null) } }.orEmpty(),
        orders = plan.orders,
        actualOn = plan.actuals?.at?.atZone(zone)?.toLocalDate(),
        nothingToChange = plan.changesNothing,
    )

    private fun StatementLine.toUi() = StatementRowUi(id = id, name = StatementLineReading.name(entry), type = when {
        kind == StatementLineKind.TRANSFER -> if (signed.signum() < 0) FinancialTransactionType.EXTERNAL_TRANSFER_OUT else FinancialTransactionType.EXTERNAL_TRANSFER_IN
        kind == StatementLineKind.FEE -> FinancialTransactionType.FEE
        kind == StatementLineKind.CASH_WITHDRAWAL -> FinancialTransactionType.CASH_WITHDRAWAL
        else -> if (signed.signum() < 0) FinancialTransactionType.EXPENSE else FinancialTransactionType.INCOME
    }, date = date, amount = SignedMoneyAmount(signed.abs(), Currency.SAR))

    private fun FinancialTransaction.toUi(was: FinancialTransaction? = null) = StatementRowUi(
        id = id, name = merchant ?: counterparty, type = type, date = occurredAt.atZone(zone).toLocalDate(),
        amount = SignedMoneyAmount(amount.amount, amount.currency),
        was = was?.takeIf { it.amount != amount }?.let { SignedMoneyAmount(it.amount.amount, it.amount.currency) },
    )
}

fun statementUploadViewModelFactory(
    uploads: StatementUploads,
    learn: suspend (StatementPlan) -> Unit = {},
    drift: suspend () -> List<DriftedAccount> = { emptyList() },
    figures: suspend () -> FiguresNow = { FiguresNow() },
): ViewModelProvider.Factory = viewModelFactory { initializer { StatementUploadViewModel(uploads, learn, drift, figures = figures) } }

private fun com.baraa.masroof.core.money.Money.signed() = SignedMoneyAmount(amount, currency)
