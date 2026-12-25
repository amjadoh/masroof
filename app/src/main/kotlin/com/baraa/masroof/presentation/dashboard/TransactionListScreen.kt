package com.baraa.masroof.presentation.dashboard


import com.baraa.masroof.ui.theme.MasroofSpacing
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.size
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import com.baraa.masroof.presentation.common.MasroofText as Text
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.layout
import kotlin.math.roundToInt
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import com.baraa.masroof.R
import com.baraa.masroof.domain.model.FinancialTransactionType
import com.baraa.masroof.presentation.common.MasroofSecondaryScaffold
import com.baraa.masroof.presentation.common.ShareActionIcon

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TransactionListScreen(
    periodLabel: String,
    transactions: List<TransactionPreviewUi>,
    projection: TransactionListProjectionUi,
    onFilterChanged: (TransactionListFilterState) -> Unit,
    onBack: () -> Unit,
    onOpenTransaction: (String) -> Unit,
    ownedCards: List<OwnedCardUi> = emptyList(),
    ownedAccounts: List<OwnedAccountUi> = emptyList(),
    /** Searching every month (set by the chip, or automatically while a search text is typed). */
    onAllMonthsChange: (Boolean) -> Unit = {},
    poolLoading: Boolean = false,
    poolMonths: Int = 0,
    /** Messages that need fixing; shown on the second segment, which opens the review list. */
    reviewCount: Int = 0,
    onOpenReview: () -> Unit = {},
    /** Money read with doubt: counted in the figures, listed first with its small mark. */
    doubtful: List<DoubtfulMovementUi> = emptyList(),
    /** Sends a doubtful reading back to be fixed. */
    onFixDoubtful: (String) -> Unit = {},
    /** Opened from the foreign-currency notification: shows only what the totals left out, once. */
    openUnconverted: Boolean = false,
    onOpenedUnconverted: () -> Unit = {},
) {
    var fixingDoubtful by rememberSaveable { mutableStateOf<String?>(null) }
    fixingDoubtful?.let { id ->
        androidx.compose.material3.AlertDialog(onDismissRequest = { fixingDoubtful = null },
            title = { Text(stringResource(R.string.doubtful_fix_title)) },
            text = { Text(stringResource(R.string.doubtful_fix_body)) },
            confirmButton = { com.baraa.masroof.presentation.common.MasroofTextButton({ fixingDoubtful = null; onFixDoubtful(id) }) {
                Text(stringResource(R.string.doubtful_fix_confirm)) } },
            dismissButton = { com.baraa.masroof.presentation.common.MasroofTextButton({ fixingDoubtful = null }) {
                Text(stringResource(R.string.settings_cancel)) } })
    }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var allMonthsChip by rememberSaveable { mutableStateOf(false) }
    val allMonths = allMonthsChip || searchQuery.isNotBlank()
    LaunchedEffect(allMonths) { onAllMonthsChange(allMonths) }
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { onAllMonthsChange(false) } }
    var selectedTypeNames by rememberSaveable { mutableStateOf(listOf<String>()) }
    var selectedCardKeys by rememberSaveable { mutableStateOf(listOf<String>()) }
    var selectedAccountContainerIds by rememberSaveable { mutableStateOf(listOf<String>()) }
    var unconvertedOnly by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(openUnconverted) { if (openUnconverted) { unconvertedOnly = true; onOpenedUnconverted() } }
    var filtersSheetOpen by rememberSaveable { mutableStateOf(false) }
    val listState = rememberLazyListState()

    val filterState = remember(
        searchQuery,
        selectedTypeNames,
        selectedCardKeys,
        selectedAccountContainerIds,
        unconvertedOnly,
    ) {
        TransactionListFilterState(
            searchQuery = searchQuery,
            types = selectedTypeNames.mapNotNull { name ->
                runCatching { FinancialTransactionType.valueOf(name) }.getOrNull()
            }.toSet(),
            cardKeys = selectedCardKeys.toSet(),
            accountContainerIds = selectedAccountContainerIds.toSet(),
            unconvertedOnly = unconvertedOnly,
        )
    }

    LaunchedEffect(filterState) { onFilterChanged(filterState) }
    val filterResult = projection.result
    val availableTypes = projection.availableTypes
    val availableCards = projection.availableCards
    val availableAccounts = projection.availableAccounts
    val context = LocalContext.current
    val shareChooserTitle = stringResource(R.string.transaction_share)
    val shareSubject = stringResource(R.string.transaction_list_title)
    val canShare = filterResult.transactions.isNotEmpty()

    val clearFilters = {
        searchQuery = ""
        allMonthsChip = false
        selectedTypeNames = emptyList()
        selectedCardKeys = emptyList()
        selectedAccountContainerIds = emptyList()
        unconvertedOnly = false
        filtersSheetOpen = false
    }

    MasroofSecondaryScaffold(
        title = stringResource(R.string.transaction_list_title),
        onBack = onBack,
        backContentDescription = stringResource(R.string.review_back),
        actions = {
            ShareActionIcon(
                enabled = canShare,
                onClick = {
                    SharePlainText.share(
                        context = context,
                        text = transactionListShareText(
                            context = context,
                            periodLabel = periodLabel,
                            filter = filterState,
                            transactions = filterResult.transactions,
                            totalAmount = filterResult.totalAmount,
                            ownedCards = ownedCards,
                            ownedAccounts = ownedAccounts,
                        ),
                        chooserTitle = shareChooserTitle,
                        subject = shareSubject,
                    )
                },
            )
        },
    ) { contentModifier ->
        val compactHeight = androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp.toFloat() < com.baraa.masroof.ui.theme.MasroofReference.compactScreenHeight.value
        val header = remember { CollapsingHeader() }
        header.enabled = compactHeight
        val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
        header.onCollapse = { focusManager.clearFocus() }
        Column(
            modifier = contentModifier.fillMaxSize().then(if (compactHeight) Modifier.nestedScroll(header) else Modifier),
        ) {
            // What narrows the list stays written on its button, whatever is being searched.
            val accountKeys = ((if (allMonths) emptyList() else availableAccounts) + selectedAccountContainerIds).distinct()
            val cardKeys = (availableCards + selectedCardKeys).distinct()
            val named = accountKeys.map { "account:$it" to (accountDisplayLabel(ownedAccounts, it) ?: it) } +
                cardKeys.map { "card:$it" to cardKeyDisplayLabel(ownedCards, it) }
            val selectedSources = selectedAccountContainerIds.map { "account:$it" } + selectedCardKeys.map { "card:$it" }
            val several = selectedSources.takeIf { it.size > 1 }
                ?.let { keys -> SEVERAL_SOURCES to named.filter { it.first in keys }.joinToString(" + ") { it.second } }
            val sourceChoices = listOfNotNull(several) + named
            val selectedSource = several?.first ?: selectedSources.singleOrNull()
            Column(header.layoutModifier) {
                TransactionListHeader(
                    allMonths = allMonths,
                    searching = searchQuery.isNotBlank(),
                    periodLabel = periodLabel,
                    onToggleAllMonths = { allMonthsChip = !allMonthsChip },
                    poolLoading = poolLoading,
                    poolMonths = poolMonths,
                    reviewCount = reviewCount,
                    onOpenReview = onOpenReview,
                    searchQuery = searchQuery,
                    onSearchQueryChange = { searchQuery = it },
                    onOpenFilters = { filtersSheetOpen = true },
                    onClearFilters = clearFilters,
                    filteredCount = filterResult.transactions.size,
                    filterActive = filterState.isActive || allMonthsChip,
                    typeChoices = availableTypes.map { it.name to transactionTypeLabel(it) },
                    selectedType = selectedTypeNames.singleOrNull(),
                    onSelectType = { name -> selectedTypeNames = if (name.isEmpty()) emptyList() else listOf(name) },
                    sourceChoices = sourceChoices,
                    selectedSource = selectedSource,
                    onSelectSource = { key -> if (key != SEVERAL_SOURCES) {
                        selectedAccountContainerIds = if (key.startsWith("account:")) listOf(key.removePrefix("account:")) else emptyList()
                        selectedCardKeys = if (key.startsWith("card:")) listOf(key.removePrefix("card:")) else emptyList()
                    } },
                )
                Spacer(Modifier.height(MasroofSpacing.cardInnerGap))
            }

            androidx.compose.material3.Surface(modifier = Modifier.weight(1f),
                shape = com.baraa.masroof.ui.theme.MasroofCardShape,
                border = androidx.compose.foundation.BorderStroke(MasroofSpacing.borderWidth, com.baraa.masroof.ui.theme.MasroofThemeExtras.extendedColors.cardBorder)) {
            LazyColumn(
                state = listState,
                modifier = Modifier.padding(horizontal = MasroofSpacing.cardInnerPadding),
                verticalArrangement = Arrangement.spacedBy(MasroofSpacing.none),
            ) {
                if (doubtful.isNotEmpty() && searchQuery.isBlank() && !filterState.isActive) {
                    items(doubtful, key = { "doubtful:" + it.id }) { movement ->
                        DoubtfulMovementRow(movement, onClick = { fixingDoubtful = movement.id })
                    }
                }
                if (filterResult.transactions.isEmpty()) {
                    item {
                        Text(
                            stringResource(if (transactions.isEmpty() && !allMonths) R.string.dashboard_empty_period
                                else if (poolLoading) R.string.tx_scope_loading else R.string.transaction_list_no_filter_results),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(vertical = MasroofSpacing.contentPaddingLarge),
                        )
                    }
                } else {
                    items(filterResult.transactions, key = { it.id }) { row ->
                        TransactionPreviewRow(
                            row = row,
                            ownedCards = ownedCards,
                            onClick = { onOpenTransaction(row.id) },
                        )
                    }
                }

                item { Spacer(Modifier.height(MasroofSpacing.screenHorizontal)) }
            }
            }
        }

        TransactionListFilterBottomSheet(
            visible = filtersSheetOpen,
            onDismiss = { filtersSheetOpen = false },
            filterState = filterState,
            availableTypes = availableTypes,
            availableCards = availableCards,
            availableAccounts = availableAccounts,
            ownedCards = ownedCards,
            ownedAccounts = ownedAccounts,
            onApply = { draft ->
                selectedTypeNames = draft.types.map { it.name }
                selectedCardKeys = draft.cardKeys.toList()
                selectedAccountContainerIds = draft.accountContainerIds.toList()
                searchQuery = draft.searchQuery
                unconvertedOnly = draft.unconvertedOnly
            },
        )
    }
}

/** The choice that names several accounts or cards picked in the filter sheet. */
private const val SEVERAL_SOURCES = "several"

/**
 * Short screens slide the filter header away while the list scrolls and bring it back at the top.
 * The header stays composed, so a focused search field keeps its focus and keyboard.
 */
private class CollapsingHeader : androidx.compose.ui.input.nestedscroll.NestedScrollConnection {
    private var height = 0
    private var offset by androidx.compose.runtime.mutableFloatStateOf(0f)
    var enabled by androidx.compose.runtime.mutableStateOf(false)
    // A collapsed header must not keep a hidden search field focused.
    var onCollapse: () -> Unit = {}

    val layoutModifier: Modifier = Modifier.clipToBounds().layout { measurable, constraints ->
        val placeable = measurable.measure(constraints)
        height = placeable.height
        offset = if (enabled) offset.coerceIn(-height.toFloat(), 0f) else 0f
        layout(placeable.width, (placeable.height + offset).roundToInt()) { placeable.place(0, offset.roundToInt()) }
    }

    private fun consume(delta: Float): androidx.compose.ui.geometry.Offset {
        val next = (offset + delta).coerceIn(-height.toFloat(), 0f)
        val consumed = next - offset
        offset = next
        return androidx.compose.ui.geometry.Offset(0f, consumed)
    }

    // Collapse before the list scrolls up; expand only with what the list left over at its top.
    override fun onPreScroll(available: androidx.compose.ui.geometry.Offset, source: androidx.compose.ui.input.nestedscroll.NestedScrollSource) =
        if (available.y < 0) consume(available.y).also { if (it.y != 0f) onCollapse() } else androidx.compose.ui.geometry.Offset.Zero

    override fun onPostScroll(consumed: androidx.compose.ui.geometry.Offset, available: androidx.compose.ui.geometry.Offset,
        source: androidx.compose.ui.input.nestedscroll.NestedScrollSource) =
        if (available.y > 0) consume(available.y) else androidx.compose.ui.geometry.Offset.Zero
}

@Composable
private fun TransactionListHeader(
    allMonths: Boolean, searching: Boolean, periodLabel: String, onToggleAllMonths: () -> Unit, poolLoading: Boolean, poolMonths: Int,
    reviewCount: Int, onOpenReview: () -> Unit,
    searchQuery: String, onSearchQueryChange: (String) -> Unit, onOpenFilters: () -> Unit, onClearFilters: () -> Unit,
    filteredCount: Int, filterActive: Boolean,
    typeChoices: List<Pair<String, String>>, selectedType: String?, onSelectType: (String) -> Unit,
    sourceChoices: List<Pair<String, String>>, selectedSource: String?, onSelectSource: (String) -> Unit,
) {
    val all = stringResource(R.string.reference_all_types)
    val allSources = stringResource(R.string.reference_all_sources)
    val types = listOf("" to all) + typeChoices
    val sources = listOf("" to allSources) + sourceChoices
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(MasroofSpacing.cardInnerGap)) {
        com.baraa.masroof.presentation.common.MasroofSegmentedSwitch(
            listOf(
                com.baraa.masroof.presentation.common.MasroofSegment(stringResource(R.string.tx_segment_all)),
                com.baraa.masroof.presentation.common.MasroofSegment(stringResource(R.string.approved_nav_review), reviewCount),
            ),
            selectedIndex = 0,
            onSelect = { if (it == 1) onOpenReview() },
        )
        com.baraa.masroof.presentation.common.MasroofFormField(searchQuery, onSearchQueryChange, Modifier.fillMaxWidth(),
            placeholder = { Text(stringResource(R.string.tx_search_all_note), color = MaterialTheme.colorScheme.onSurfaceVariant) }, singleLine = true)
        com.baraa.masroof.presentation.common.MasroofChipRow {
            com.baraa.masroof.presentation.common.MasroofChoice(stringResource(R.string.tx_scope_all_months), allMonths, onToggleAllMonths,
                enabled = !searching)
            com.baraa.masroof.presentation.common.MasroofMenuChoice(
                stringResource(R.string.tx_filter_type), types.map { it.second },
                types.indexOfFirst { it.first == (selectedType ?: "") }.coerceAtLeast(0),
                { index -> onSelectType(types[index].first) })
            if (sourceChoices.isNotEmpty()) com.baraa.masroof.presentation.common.MasroofMenuChoice(
                stringResource(R.string.tx_filter_card), sources.map { it.second },
                sources.indexOfFirst { it.first == (selectedSource ?: "") }.coerceAtLeast(0),
                { index -> onSelectSource(sources[index].first) })
            com.baraa.masroof.presentation.common.MasroofChoice(stringResource(R.string.transaction_list_filter_sheet_title), false, onOpenFilters)
        }
        androidx.compose.foundation.layout.Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween) {
            Text(
                if (allMonths) androidx.compose.ui.res.pluralStringResource(R.plurals.tx_scope_hint_all_months, poolMonths, poolMonths).let { hint ->
                    if (poolLoading) hint + " · " + stringResource(R.string.tx_scope_loading) else hint + " · " + stringResource(R.string.dashboard_summary_transactions_title, filteredCount)
                } else periodLabel + " · " + stringResource(R.string.dashboard_summary_transactions_title, filteredCount),
                Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (filterActive) com.baraa.masroof.presentation.common.MasroofTextButton(onClearFilters) { Text(stringResource(R.string.tx_filter_clear)) }
        }
    }
}

/** A doubtful reading as a row: saffron, never green or red, with the small "مشكوك" mark beside its bank. */
@Composable
internal fun DoubtfulMovementRow(movement: DoubtfulMovementUi, modifier: Modifier = Modifier, onClick: (() -> Unit)? = null) {
    val colors = com.baraa.masroof.ui.theme.MasroofThemeExtras.extendedColors
    val money = com.baraa.masroof.presentation.locale.formatLocalizedMoney(movement.amount)
    val where = listOfNotNull(
        movement.bankId?.let { com.baraa.masroof.presentation.settings.settingsBankLabel(com.baraa.masroof.domain.model.Bank.fromId(it)) },
        movement.accountLast4?.let { "•• " + it.takeLast(4) },
    ).joinToString(" ")
    androidx.compose.foundation.layout.Column(modifier.fillMaxWidth().testTag("doubtful-row")
        .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)) {
        androidx.compose.foundation.layout.Row(Modifier.fillMaxWidth().padding(vertical = com.baraa.masroof.ui.theme.MasroofReference.rowVertical),
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(com.baraa.masroof.ui.theme.MasroofReference.rowGap)) {
            androidx.compose.material3.Surface(shape = com.baraa.masroof.ui.theme.MasroofShapes.small, color = colors.highlight) {
                androidx.compose.foundation.layout.Box(Modifier.size(com.baraa.masroof.ui.theme.MasroofReference.iconBox),
                    contentAlignment = androidx.compose.ui.Alignment.Center) {
                    androidx.compose.material3.Icon(com.baraa.masroof.presentation.common.MasroofIcons.guidance, null,
                        Modifier.size(com.baraa.masroof.ui.theme.MasroofReference.icon), tint = colors.highlightText)
                }
            }
            androidx.compose.foundation.layout.Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(MasroofSpacing.hairlineGap)) {
                Text(stringResource(R.string.doubtful_row_title), style = com.baraa.masroof.ui.theme.MasroofReference.pair)
                androidx.compose.foundation.layout.FlowRow(itemVerticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(MasroofSpacing.smallGap)) {
                    androidx.compose.material3.Surface(shape = com.baraa.masroof.ui.theme.MasroofBadgeShape, color = colors.highlight,
                        contentColor = colors.highlightText) {
                        Text(stringResource(R.string.data_state_doubtful),
                            Modifier.padding(horizontal = com.baraa.masroof.ui.theme.MasroofGlance.statePillHorizontal,
                                vertical = com.baraa.masroof.ui.theme.MasroofGlance.statePillVertical).testTag("doubtful-mark"),
                            style = com.baraa.masroof.ui.theme.MasroofGlance.caption, maxLines = 1)
                    }
                    if (where.isNotEmpty()) Text(com.baraa.masroof.application.locale.AppDigits.display(where),
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            androidx.compose.foundation.layout.Column(horizontalAlignment = androidx.compose.ui.Alignment.End) {
                Text((if (movement.incoming) "+" else "\u2212") + money.substringBeforeLast(' '),
                    style = com.baraa.masroof.ui.theme.MasroofReference.rowAmount, color = colors.highlightText)
                Text(com.baraa.masroof.presentation.locale.formatLocalizedTransactionDate(movement.localDate) + " · " + money.substringAfterLast(' '),
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        androidx.compose.material3.HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    }
}
