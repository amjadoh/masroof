package com.baraa.masroof.presentation.dashboard

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import com.baraa.masroof.R
import com.baraa.masroof.application.credit.CardCompanionWorkflow
import com.baraa.masroof.application.dashboard.CompanionBill
import com.baraa.masroof.application.dashboard.CompanionPlanProgress
import com.baraa.masroof.application.dashboard.CompanionPosition
import com.baraa.masroof.application.dashboard.CreditCardDashboardRow
import com.baraa.masroof.core.money.Currency
import com.baraa.masroof.core.money.Money
import com.baraa.masroof.presentation.common.MasroofBadge
import com.baraa.masroof.presentation.common.MasroofCard
import com.baraa.masroof.presentation.common.MasroofCardAccent
import com.baraa.masroof.presentation.common.MasroofGuidanceLabel
import com.baraa.masroof.presentation.common.MasroofText
import com.baraa.masroof.presentation.locale.formatLocalizedMoney
import com.baraa.masroof.ui.theme.MasroofCardFace
import com.baraa.masroof.ui.theme.MasroofFontWeights
import com.baraa.masroof.ui.theme.MasroofReference
import com.baraa.masroof.ui.theme.MasroofSpacing
import java.math.BigDecimal
import java.time.LocalDate

/** Provided by MainActivity so the card detail screen can host the companion without threading it through navigation. */
val LocalCardCompanionViewModel = staticCompositionLocalOf<CardCompanionViewModel?> { null }

/** The tracker's position for [row], for the card face above the tracker. Null until it is loaded. */
@Composable
internal fun companionPosition(row: CreditCardDashboardRow): CompanionPosition? {
    val state by (LocalCardCompanionViewModel.current ?: return null).uiState.collectAsState()
    return state.snapshot?.takeIf { it.cardKey == CardCompanionWorkflow.cardKey(row.bank, row.last4) }?.position
}

/**
 * The SAB Visa tracker, inside Masroof, under what is owed ([CardDueCard]): installment months and the last verified
 * statement. Every number comes from [CompanionPosition]; nothing is summed here.
 */
@Composable
fun CardCompanionSection(row: CreditCardDashboardRow, modifier: Modifier = Modifier, onUploadStatement: (() -> Unit)? = null) {
    val viewModel = LocalCardCompanionViewModel.current ?: return
    LaunchedEffect(row.bank, row.last4, row.snapshot) { viewModel.load(row) }
    val state by viewModel.uiState.collectAsState()
    val snapshot = state.snapshot?.takeIf { it.cardKey == CardCompanionWorkflow.cardKey(row.bank, row.last4) }
    if (snapshot == null) {
        if (state.loading) {
            Box(modifier.fillMaxWidth().padding(MasroofSpacing.sectionGap), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
        }
        return
    }
    val position = snapshot.position
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(MasroofSpacing.sectionGap)) {
        if (position.limit == null || !snapshot.profile.closeDayConfirmed) {
            CardSetupCard(
                hasLimit = position.limit != null,
                initialDay = snapshot.profile.closeDay,
                onSave = viewModel::setup,
            )
        }
        val active = position.plans.filterNot { it.finished }
        if (active.isNotEmpty()) {
            MasroofText(
                stringResource(R.string.cc_plans_title),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(top = MasroofReference.sectionHeadingTop),
            )
            active.forEach { PlanMonths(it, onDismiss = { viewModel.dismissPlan(it.plan.id) }) }
        }
        StatementCard(position.latestBill, onUploadStatement)
        CompanionSettings(
            closeDay = snapshot.profile.closeDay,
            hasLimit = position.limit != null,
            onCloseDay = viewModel::setCloseDay,
            onLimit = viewModel::setLimit,
        )
    }
}

@Composable
private fun Explain(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = MasroofReference.metadataGap), horizontalArrangement = Arrangement.SpaceBetween) {
        MasroofText(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        MasroofText(value, style = MaterialTheme.typography.bodyMedium, fontWeight = MasroofFontWeights.medium)
    }
}

/* ---------- Installment months ---------- */

@Composable
private fun PlanMonths(progress: CompanionPlanProgress, onDismiss: () -> Unit) {
    val plan = progress.plan
    var selected by remember(plan.id) { mutableIntStateOf(-1) }
    MasroofCard {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            MasroofText(plan.name, style = MaterialTheme.typography.titleSmall, fontWeight = MasroofFontWeights.bold, maxLines = 1, modifier = Modifier.weight(1f))
            MasroofText(
                stringResource(R.string.cc_last_installment, monthLabel(plan.billingDate(plan.months - 1))),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Column(Modifier.padding(vertical = MasroofSpacing.sectionGap), verticalArrangement = Arrangement.spacedBy(MasroofCardFace.dotGap + MasroofCardFace.dotGap / 2)) {
            (0 until plan.months).chunked(MONTHS_PER_ROW).forEach { rowIndices ->
                Row(horizontalArrangement = Arrangement.spacedBy(MasroofCardFace.dotGap + MasroofCardFace.dotGap / 2)) {
                    rowIndices.forEach { i -> MonthCell(progress, i, selected == i) { selected = if (selected == i) -1 else i } }
                    repeat(MONTHS_PER_ROW - rowIndices.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
        AnimatedVisibility(selected >= 0) {
            val i = selected.coerceAtLeast(0)
            val text = when {
                i < progress.billed -> stringResource(R.string.cc_month_billed, i + 1, money(plan.installment(i)), monthLabel(plan.billingDate(i)))
                i == progress.billed -> stringResource(R.string.cc_month_current, i + 1, money(plan.installment(i)), monthLabel(plan.billingDate(i)))
                else -> stringResource(R.string.cc_month_future, i + 1, money(plan.installment(i)), monthLabel(plan.billingDate(i)))
            }
            MasroofText(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = MasroofSpacing.sectionHeaderGap))
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Row(Modifier.fillMaxWidth().padding(top = MasroofSpacing.sectionGap)) {
            PlanStat("${progress.billed}", stringResource(if (progress.verified) R.string.cc_billed_verified else R.string.cc_billed))
            PlanStat("${progress.left}", stringResource(R.string.cc_left))
            PlanStat(money(progress.remainingPrincipal), stringResource(R.string.cc_left_principal))
        }
        if (!progress.verified) {
            TextButton(onClick = onDismiss, modifier = Modifier.align(Alignment.End)) {
                MasroofText(stringResource(R.string.cc_not_my_plan), style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

@Composable
private fun RowScope.MonthCell(progress: CompanionPlanProgress, index: Int, selected: Boolean, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val state = when {
        index < progress.billed -> 0
        index == progress.billed -> 1
        else -> 2
    }
    val bg = when (state) {
        0 -> scheme.primary
        1 -> scheme.secondaryContainer
        else -> scheme.surfaceVariant
    }
    val fg = when (state) {
        0 -> scheme.onPrimary
        1 -> scheme.onSecondaryContainer
        else -> scheme.onSurfaceVariant
    }
    val shape = RoundedCornerShape(MasroofCardFace.monthCell)
    Box(
        Modifier.weight(1f).aspectRatio(1f).clip(shape).background(bg)
            .then(if (state == 1 || selected) Modifier.border(MasroofCardFace.monthBorder, if (selected) scheme.primary else MasroofCardFace.gold, shape) else Modifier)
            .clickable(onClick = onClick)
            .testTag("companion-month-${progress.plan.id}-${index + 1}"),
        contentAlignment = Alignment.Center,
    ) {
        MasroofText(
            monthLabel(progress.plan.billingDate(index)),
            style = MaterialTheme.typography.labelSmall,
            color = fg,
            fontWeight = if (state == 1) MasroofFontWeights.bold else MasroofFontWeights.normal,
            maxLines = 1,
        )
        if (state == 0) {
            MasroofText("✓", color = fg, style = MaterialTheme.typography.labelSmall,
                modifier = Modifier.align(Alignment.TopEnd).padding(end = MasroofReference.metadataGap))
        }
    }
}

@Composable
private fun RowScope.PlanStat(value: String, label: String) {
    Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(MasroofReference.metadataGap)) {
        MasroofText(value, style = MaterialTheme.typography.titleMedium, fontWeight = MasroofFontWeights.bold, maxLines = 1)
        MasroofText(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
    }
}

/* ---------- Statement ---------- */

@Composable
private fun StatementCard(bill: CompanionBill?, onUpload: (() -> Unit)?) {
    MasroofCard {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            MasroofText(stringResource(R.string.cc_statement_title), style = MaterialTheme.typography.titleMedium)
            if (bill != null) MasroofBadge(stringResource(R.string.cc_verified), MasroofCardAccent.Inflow)
        }
        if (bill == null) {
            MasroofText(
                stringResource(R.string.cc_statement_invite),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = MasroofSpacing.sectionHeaderGap),
            )
            onUpload?.let { upload ->
                com.baraa.masroof.presentation.common.MasroofOutlinedButton(upload, Modifier.fillMaxWidth()) { MasroofText(stringResource(R.string.cc_statement_upload)) }
            }
        } else {
            Explain(stringResource(R.string.cc_statement_total), money(bill.totalDue))
            Explain(stringResource(R.string.cc_statement_minimum), money(bill.minimumDue))
            Explain(stringResource(R.string.cc_statement_due), shortDate(bill.due))
            Explain(stringResource(R.string.cc_statement_issued), shortDate(bill.issued))
        }
    }
}

/* ---------- Setup ---------- */

@Composable
private fun LimitSetupCard(onSave: (String) -> Boolean) {
    var text by rememberSaveable { mutableStateOf("") }
    var invalid by remember { mutableStateOf(false) }
    MasroofCard {
        MasroofGuidanceLabel(
            label = stringResource(R.string.cc_limit_title),
            message = stringResource(R.string.cc_limit_hint),
            modifier = Modifier.padding(bottom = MasroofSpacing.sectionHeaderGap),
            style = MaterialTheme.typography.titleMedium,
            contentColor = MaterialTheme.colorScheme.onSurface,
        )
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MasroofSpacing.sectionHeaderGap)) {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it; invalid = false },
                modifier = Modifier.weight(1f).testTag("companion-limit-input"),
                singleLine = true,
                isError = invalid,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                supportingText = { if (invalid) MasroofText(stringResource(R.string.cc_limit_invalid)) },
            )
            Button(onClick = { invalid = !onSave(text) }) { MasroofText(stringResource(R.string.cc_limit_save)) }
        }
    }
}

/** Asks for the card's limit and statement day together, the first time the card is opened. */
@Composable
private fun CardSetupCard(hasLimit: Boolean, initialDay: Int, onSave: (String, Int) -> Boolean) {
    var text by rememberSaveable { mutableStateOf("") }
    var day by rememberSaveable { mutableStateOf(initialDay) }
    var invalid by remember { mutableStateOf(false) }
    val context = androidx.compose.ui.platform.LocalContext.current
    // The statement-day reminder needs the notification permission on Android 13+.
    val notifications = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission(),
    ) { }
    MasroofCard(modifier = Modifier.testTag("companion-setup")) {
        MasroofGuidanceLabel(
            label = stringResource(R.string.cc_setup_title),
            message = stringResource(R.string.cc_setup_hint),
            modifier = Modifier.padding(bottom = MasroofSpacing.sectionHeaderGap),
            style = MaterialTheme.typography.titleMedium,
            contentColor = MaterialTheme.colorScheme.onSurface,
        )
        if (!hasLimit) {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it; invalid = false },
                modifier = Modifier.fillMaxWidth().testTag("companion-limit-input"),
                singleLine = true,
                isError = invalid,
                label = { MasroofText(stringResource(R.string.cc_limit_title)) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                supportingText = { if (invalid) MasroofText(stringResource(R.string.cc_limit_invalid)) },
            )
        }
        CloseDayStepper(day = day, onDay = { day = it })
        Button(
            onClick = {
                invalid = !onSave(text, day)
                if (!invalid && android.os.Build.VERSION.SDK_INT >= 33 &&
                    androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.POST_NOTIFICATIONS) !=
                    android.content.pm.PackageManager.PERMISSION_GRANTED
                ) notifications.launch(android.Manifest.permission.POST_NOTIFICATIONS)
            },
            modifier = Modifier.fillMaxWidth().testTag("companion-setup-save"),
        ) { MasroofText(stringResource(R.string.cc_limit_save)) }
    }
}

@Composable
private fun CloseDayStepper(day: Int, onDay: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        MasroofText(stringResource(R.string.cc_close_day), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        TextButton(onClick = { onDay(if (day <= 1) 31 else day - 1) }) { MasroofText("−") }
        MasroofText("$day", style = MaterialTheme.typography.titleMedium, fontWeight = MasroofFontWeights.bold,
            modifier = Modifier.width(MasroofReference.iconBox).testTag("companion-close-day"))
        TextButton(onClick = { onDay(if (day >= 31) 1 else day + 1) }) { MasroofText("+") }
    }
}

@Composable
private fun CompanionSettings(closeDay: Int, hasLimit: Boolean, onCloseDay: (Int) -> Unit, onLimit: (String) -> Boolean) {
    var open by rememberSaveable { mutableStateOf(false) }
    TextButton(onClick = { open = !open }) { MasroofText(stringResource(R.string.cc_settings)) }
    AnimatedVisibility(open) {
        Column(verticalArrangement = Arrangement.spacedBy(MasroofSpacing.sectionGap)) {
            MasroofCard { CloseDayStepper(day = closeDay, onDay = onCloseDay) }
            if (hasLimit) LimitSetupCard(onSave = onLimit)
        }
    }
}

/* ---------- Formatting ---------- */

private const val MONTHS_PER_ROW = 6

@Composable
internal fun money(halalas: Long): String {
    val text = formatLocalizedMoney(Money(BigDecimal.valueOf(kotlin.math.abs(halalas), 2), Currency.SAR))
    return if (halalas < 0) "−$text" else text
}

private fun shortDate(date: LocalDate): String = "${date.dayOfMonth}/${date.monthValue}"

private fun monthLabel(date: LocalDate): String = "${date.monthValue}/${date.year % 100}"
