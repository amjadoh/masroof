package com.baraa.masroof.presentation.statement

import com.baraa.masroof.ui.theme.MasroofAdaptiveTokens
import com.baraa.masroof.ui.components.masroofWideWindow
import androidx.compose.runtime.toMutableStateList
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.layout.fillMaxHeight
import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import com.baraa.masroof.R
import com.baraa.masroof.application.statement.PickedStatement
import com.baraa.masroof.application.statement.PlannedOrder
import com.baraa.masroof.application.statement.RefusedStatement
import com.baraa.masroof.domain.model.Bank
import com.baraa.masroof.domain.statement.StatementRejection
import com.baraa.masroof.presentation.common.MasroofButton
import com.baraa.masroof.presentation.common.MasroofCard
import com.baraa.masroof.presentation.common.MasroofIcons
import com.baraa.masroof.presentation.common.MasroofOutlinedButton
import com.baraa.masroof.presentation.common.MasroofSecondaryScaffold
import com.baraa.masroof.presentation.common.MasroofText
import com.baraa.masroof.presentation.common.toUiLabelRes
import com.baraa.masroof.presentation.locale.formatLocalizedMoney
import com.baraa.masroof.presentation.locale.formatLocalizedTransactionDate
import com.baraa.masroof.presentation.settings.settingsBankLabel
import com.baraa.masroof.ui.theme.MasroofIconSizes
import com.baraa.masroof.ui.theme.MasroofSpacing
import com.baraa.masroof.ui.theme.MasroofThemeExtras
import java.time.ZoneId

const val STATEMENT_PICK_TAG: String = "statement-pick"
const val STATEMENT_APPLY_TAG: String = "statement-apply"
const val STATEMENT_UNDO_TAG: String = "statement-undo"
const val STATEMENT_SUMMARY_TAG: String = "statement-summary"
const val STATEMENT_ACTUALS_TAG: String = "statement-actuals"

const val STATEMENT_PAGE_TAG = "statement-page"

fun statementDetailsTag(group: String): String = "statement-details-$group"

@Composable
fun StatementUploadRoute(viewModel: StatementUploadViewModel, onBack: () -> Unit) {
    val state by viewModel.uiState.collectAsState()
    val resolver = LocalContext.current.contentResolver
    LaunchedEffect(Unit) { viewModel.refresh() }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris -> viewModel.read(uris.picked(resolver)) }
    val leave = {
        if (state.step == StatementUploadStep.PREVIEW || state.step == StatementUploadStep.DONE) viewModel.close()
        onBack()
    }
    BackHandler(onBack = leave)
    StatementUploadScreen(state, onBack = leave, onPick = { picker.launch(arrayOf("application/pdf", "application/zip", "application/x-zip-compressed", "image/*", "text/*")) },
        onApply = viewModel::apply, onUndo = viewModel::undo)
}

/** Names and bytes are asked of the other app only while reading, one file at a time, and nothing of them is copied. */
fun List<Uri>.picked(resolver: ContentResolver, shared: Boolean = false): List<PickedStatement> = map { uri ->
    PickedStatement(readName = {
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }.orEmpty()
    }, shared = shared) { resolver.openInputStream(uri) }
}

/** One page from picking the files to taking the result back: what is missing, what gets corrected, and the balance after it. */
@Composable
fun StatementUploadScreen(state: StatementUploadUiState, onBack: () -> Unit, onPick: () -> Unit, onApply: () -> Unit = {}, onUndo: () -> Unit = {}) {
    val open = rememberSaveable(saver = androidx.compose.runtime.saveable.listSaver({ it.toList() }, { it.toMutableStateList() })) { mutableStateListOf<String>() }
    MasroofSecondaryScaffold(
        title = stringResource(R.string.statement_upload_title),
        onBack = onBack,
        backContentDescription = stringResource(R.string.settings_back),
        fillsWide = true,
    ) { modifier ->
        val gap = Arrangement.spacedBy(MasroofSpacing.sectionGap)
        // An unfolded phone or a tablet shows the result beside what it is made of, instead of one stretched column.
        if (masroofWideWindow()) Row(modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(MasroofAdaptiveTokens.columnGap)) {
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = gap) { Main(state, onBack, onPick, onApply, onUndo, figures = false) }
            // Months of movements: only what is on the screen is drawn.
            LazyColumn(Modifier.weight(1f).fillMaxHeight().testTag(STATEMENT_PAGE_TAG), verticalArrangement = gap) {
                // Beside the button, so both are seen at once; on one column they come before it.
                if (state.showsFigures) item("figures") { ActualsCard(state) }
                beside(state, open, onUndo)
            }
        } else LazyColumn(modifier.fillMaxSize().testTag(STATEMENT_PAGE_TAG), verticalArrangement = gap) {
            item("main") { Column(verticalArrangement = gap) { Main(state, onBack, onPick, onApply, onUndo) } }
            beside(state, open, onUndo)
        }
    }
}

@Composable
private fun Main(state: StatementUploadUiState, onBack: () -> Unit, onPick: () -> Unit, onApply: () -> Unit, onUndo: () -> Unit, figures: Boolean = true) {
    state.failed?.let { failure ->
        Notice(stringResource(when (failure) {
            StatementFailure.NOTHING_CHANGED -> R.string.statement_failed
            StatementFailure.SAVED -> R.string.statement_saved_not_finished
            StatementFailure.UNDO -> R.string.statement_undo_failed
        }))
    }
    if (state.keptOnUndo > 0) Notice(pluralStringResource(R.plurals.statement_kept_on_undo, state.keptOnUndo, state.keptOnUndo))
    when (state.step) {
        StatementUploadStep.PICK -> {
            PickCard(state, onPick)
            state.refused.forEach { RefusedFile(it) }
        }
        StatementUploadStep.READING -> Working(stringResource(R.string.statement_reading))
        StatementUploadStep.APPLYING -> Working(stringResource(R.string.statement_applying))
        // The one button stands right under the summary, however many accounts follow.
        StatementUploadStep.PREVIEW, StatementUploadStep.DONE -> {
            SummaryCard(state)
            if (figures && state.showsFigures) ActualsCard(state)
            when {
                state.step == StatementUploadStep.DONE ->
                    MasroofOutlinedButton(onUndo, Modifier.fillMaxWidth().testTag(STATEMENT_UNDO_TAG)) { MasroofText(stringResource(R.string.undo_action)) }
                state.nothingToChange -> MasroofOutlinedButton(onBack, Modifier.fillMaxWidth()) { MasroofText(stringResource(R.string.statement_close)) }
                else -> MasroofButton(onApply, Modifier.fillMaxWidth().testTag(STATEMENT_APPLY_TAG)) { MasroofText(stringResource(R.string.statement_apply)) }
            }
            state.refused.forEach { RefusedFile(it) }
        }
    }
}

private fun LazyListScope.beside(state: StatementUploadUiState, open: MutableList<String>, onUndo: () -> Unit) {
    if (state.step == StatementUploadStep.PICK) state.lastUploadAt?.let { at -> item("last") { LastUpload(at.atZone(ZoneId.systemDefault()).toLocalDate(), onUndo) } }
    if (state.step != StatementUploadStep.PREVIEW && state.step != StatementUploadStep.DONE) return
    itemsIndexed(state.accounts) { _, account -> AccountCard(account, done = state.step == StatementUploadStep.DONE) }
    // Closed until the owner wants to look. Nothing in here waits for an answer.
    group("missing", R.string.statement_details_missing, null, state.missing, open)
    group("corrected", R.string.statement_details_corrected, null, state.corrected, open)
    group("undetermined", R.string.statement_details_undetermined, R.string.statement_details_undetermined_note, state.undetermined, open)
    group("ignored", R.string.statement_details_ignored, R.string.statement_details_ignored_note, state.ignored, open)
    group("app-only", R.string.statement_details_app_only, R.string.statement_details_app_only_note, state.appOnly, open)
}

/** A card with its heading, then its rows in cards of [ROWS_IN_CARD], so that a long list is drawn as it is scrolled. */
private fun LazyListScope.group(tag: String, title: Int, note: Int?, rows: List<StatementRowUi>, open: MutableList<String>) {
    if (rows.isEmpty()) return
    item("group-$tag") {
        val shown = tag in open
        MasroofCard {
            Row(Modifier.fillMaxWidth().heightIn(min = MasroofSpacing.minimumTouchTarget).clickable { if (shown) open.remove(tag) else open.add(tag) }.testTag(statementDetailsTag(tag)),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                MasroofText(stringResource(R.string.statement_details_count, stringResource(title), rows.size), Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                MasroofText(stringResource(if (shown) R.string.statement_details_hide else R.string.statement_details_show), style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary)
            }
            if (shown && note != null) MasroofText(stringResource(note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    if (tag in open) rows.chunked(ROWS_IN_CARD).forEachIndexed { i, part -> item("rows-$tag-$i") { SpacedCard { part.forEach { DetailRow(it) } } } }
}

@Composable
private fun PickCard(state: StatementUploadUiState, onPick: () -> Unit) {
    state.drifted.forEach { drifted ->
        Notice(stringResource(R.string.statement_drift_line, settingsBankLabel(Bank(drifted.bankId)), drifted.number.takeLast(LAST_DIGITS)))
    }
    SpacedCard {
        MasroofText(stringResource(R.string.statement_intro), style = MaterialTheme.typography.bodyLarge)
        MasroofText(stringResource(R.string.statement_private), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        MasroofButton(onPick, Modifier.fillMaxWidth().testTag(STATEMENT_PICK_TAG)) { MasroofText(stringResource(R.string.statement_pick)) }
    }
}

/** A card whose text and button do not touch. */
@Composable
private fun SpacedCard(content: @Composable () -> Unit) {
    MasroofCard { Column(verticalArrangement = Arrangement.spacedBy(MasroofSpacing.sectionGap)) { content() } }
}

@Composable
private fun Working(text: String) {
    MasroofCard {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MasroofSpacing.sectionGap)) {
            CircularProgressIndicator(Modifier.size(MasroofIconSizes.md))
            MasroofText(text, style = MaterialTheme.typography.bodyLarge)
        }
    }
}

@Composable
private fun SummaryCard(state: StatementUploadUiState) {
    val done = state.step == StatementUploadStep.DONE
    MasroofCard(modifier = Modifier.testTag(STATEMENT_SUMMARY_TAG)) {
        MasroofText(stringResource(when {
            done -> R.string.statement_done
            state.nothingToChange -> R.string.statement_nothing
            else -> R.string.statement_plan_title
        }), style = MaterialTheme.typography.titleMedium)
        if (!state.nothingToChange) {
            if (state.missing.isNotEmpty()) CountLine(MasroofIcons.importBackup, pluralStringResource(if (done) R.plurals.statement_added else R.plurals.statement_missing,
                state.missing.size, state.missing.size))
            if (state.corrected.isNotEmpty()) CountLine(MasroofIcons.edit, pluralStringResource(if (done) R.plurals.statement_was_corrected else R.plurals.statement_corrected,
                state.corrected.size, state.corrected.size))
        }
        state.actualOn?.let { day -> CountLine(MasroofIcons.moneyMovement, stringResource(if (done) R.string.statement_actuals_done else R.string.statement_actuals, formatLocalizedTransactionDate(day, DAY))) }
        if (state.lines > 0) MasroofText(pluralStringResource(R.plurals.statement_lines, state.lines, state.lines), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private val StatementUploadUiState.showsFigures get() = actualOn != null && (step == StatementUploadStep.PREVIEW || step == StatementUploadStep.DONE)

/** Every figure the file would write, beside what the app has: nothing of it is applied unseen. */
@Composable
private fun ActualsCard(state: StatementUploadUiState) {
    val done = state.step == StatementUploadStep.DONE
    MasroofCard(modifier = Modifier.testTag(STATEMENT_ACTUALS_TAG)) {
        MasroofText(stringResource(R.string.statement_actuals_title), style = MaterialTheme.typography.titleSmall)
        state.balances.forEach { row -> FigureRow(stringResource(R.string.statement_account_name, settingsBankLabel(row.bank), row.number.orEmpty().takeLast(LAST_DIGITS)), row, done) }
        state.loans.forEach { row -> FigureRow(stringResource(R.string.statement_loan_name, settingsBankLabel(row.bank)), row, done) }
        state.orders.forEach { order ->
            TwoSides(order.store, stringResource(when (order.change) {
                PlannedOrder.Change.OVER -> if (done) R.string.statement_order_over_done else R.string.statement_order_over
                PlannedOrder.Change.NEW -> if (done) R.string.statement_order_new_done else R.string.statement_order_new
                PlannedOrder.Change.CHANGED -> R.string.statement_order_left
            }, formatLocalizedMoney(order.remaining)))
        }
    }
}

@Composable
private fun FigureRow(name: String, row: ActualFigureUi, done: Boolean) {
    val will = row.will?.let { formatLocalizedMoney(it) }
    val was = row.was?.let { formatLocalizedMoney(it) }
    TwoSides(name, when {
        will == null -> stringResource(if (done) R.string.statement_loan_over_done else R.string.statement_loan_over)
        row.isNew -> stringResource(R.string.statement_figure_new, will)
        was == null -> will
        row.was?.amount?.stripTrailingZeros() == row.will?.amount?.stripTrailingZeros() -> stringResource(R.string.statement_figure_same, will)
        else -> stringResource(if (done) R.string.statement_figure_was_done else R.string.statement_figure_was, was, will)
    })
}

/** A name and what becomes of it; with a large font, or a long name, the second goes under the first. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun TwoSides(name: String, value: String) {
    androidx.compose.foundation.layout.FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        MasroofText(name, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        MasroofText(value, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun CountLine(icon: androidx.compose.ui.graphics.vector.ImageVector, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MasroofSpacing.sectionHeaderGap)) {
        Icon(icon, null, Modifier.size(MasroofIconSizes.md), tint = MaterialTheme.colorScheme.primary)
        MasroofText(text, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
    }
}

@Composable
private fun AccountCard(account: StatementAccountUi, done: Boolean) {
    MasroofCard {
        MasroofText(stringResource(if (account.card) R.string.statement_card_name else R.string.statement_account_name, settingsBankLabel(account.bank),
            account.number.takeLast(LAST_DIGITS)), style = MaterialTheme.typography.titleSmall)
        MasroofText(stringResource(R.string.statement_period, formatLocalizedTransactionDate(account.from, DAY), formatLocalizedTransactionDate(account.to, DAY)),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        account.after?.let { after ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(MasroofSpacing.sectionGap), verticalAlignment = Alignment.CenterVertically) {
                MasroofText(stringResource(when {
                    account.card -> R.string.statement_card_owed
                    done -> R.string.statement_balance_now
                    else -> R.string.statement_balance_after
                }), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                MasroofText(formatLocalizedMoney(after), style = MaterialTheme.typography.titleMedium)
            }
        }
        account.firstInstallment?.let { first ->
            MasroofText(pluralStringResource(if (done) R.plurals.statement_installments_added else R.plurals.statement_installments, account.installments, account.installments,
                formatLocalizedTransactionDate(first, DAY)), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (account.isNew) MasroofText(stringResource(if (done) R.string.statement_account_added else R.string.statement_account_new),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun DetailRow(row: StatementRowUi) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(MasroofSpacing.sectionGap), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            MasroofText(row.name ?: stringResource(row.type.toUiLabelRes()), style = MaterialTheme.typography.bodyMedium)
            MasroofText(stringResource(R.string.statement_row_detail, stringResource(row.type.toUiLabelRes()), formatLocalizedTransactionDate(row.date)),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Column(horizontalAlignment = Alignment.End) {
            MasroofText(formatLocalizedMoney(row.amount), style = MaterialTheme.typography.bodyMedium)
            row.was?.let { MasroofText(stringResource(R.string.statement_row_was, formatLocalizedMoney(it)), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
}

@Composable
private fun LastUpload(day: java.time.LocalDate, onUndo: () -> Unit) {
    SpacedCard {
        MasroofText(stringResource(R.string.statement_last, formatLocalizedTransactionDate(day, DAY)), style = MaterialTheme.typography.bodyMedium)
        MasroofOutlinedButton(onUndo, Modifier.fillMaxWidth().testTag(STATEMENT_UNDO_TAG)) { MasroofText(stringResource(R.string.undo_action)) }
    }
}

@Composable
private fun RefusedFile(file: RefusedStatement) {
    val reason = refusedText(file)
    Notice(if (file.name.isBlank()) reason else stringResource(R.string.statement_refused_file, file.name, reason))
}

@Composable
private fun Notice(text: String) {
    val color: Color = MasroofThemeExtras.extendedColors.highlightText
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(MasroofSpacing.sectionHeaderGap)) {
        Icon(MasroofIcons.guidance, null, Modifier.size(MasroofIconSizes.md), tint = color)
        MasroofText(text, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = color)
    }
}

@Composable
private fun refusedText(file: RefusedStatement): String = when (file.reason) {
    StatementRejection.ENCRYPTED -> stringResource(R.string.statement_reject_encrypted)
    StatementRejection.SHARED_NOT_PDF -> stringResource(R.string.statement_reject_shared)
    StatementRejection.ACTUALS_IN_FUTURE -> stringResource(R.string.statement_reject_future)
    StatementRejection.ACTUALS_OLDER -> stringResource(R.string.statement_reject_older)
    StatementRejection.ARCHIVE_TOO_BIG -> stringResource(R.string.statement_reject_zip_big)
    StatementRejection.ARCHIVE_EMPTY -> stringResource(R.string.statement_reject_zip_empty)
    StatementRejection.ARCHIVE_NESTED -> stringResource(R.string.statement_reject_zip_nested)
    StatementRejection.ARCHIVE_UNSAFE_NAME -> stringResource(R.string.statement_reject_zip_name)
    StatementRejection.IMAGE_ONLY -> stringResource(R.string.statement_reject_image)
    StatementRejection.DOES_NOT_ADD_UP -> stringResource(R.string.statement_reject_sums)
    StatementRejection.TRUNCATED -> stringResource(R.string.statement_reject_cut)
    StatementRejection.OVERSIZED -> stringResource(R.string.statement_reject_big)
    StatementRejection.UNOWNED_ACCOUNT -> file.named?.let { stringResource(R.string.statement_reject_other_account, settingsBankLabel(it.bank), it.accountMasked.takeLast(LAST_DIGITS)) }
        ?: stringResource(R.string.statement_reject_unknown_account)
    StatementRejection.UNREADABLE -> stringResource(R.string.statement_reject_unreadable)
    StatementRejection.UNRECOGNIZED, StatementRejection.UNKNOWN_BANK -> stringResource(R.string.statement_reject_unknown)
    StatementRejection.AMBIGUOUS_HEADER, StatementRejection.UNSUPPORTED_SEPARATOR, StatementRejection.DUPLICATE_ROW, StatementRejection.OUT_OF_RANGE,
    StatementRejection.FORMULA -> stringResource(R.string.statement_reject_table)
}

private const val LAST_DIGITS = 4
private const val ROWS_IN_CARD = 10
private const val DAY = "d MMM yyyy"
