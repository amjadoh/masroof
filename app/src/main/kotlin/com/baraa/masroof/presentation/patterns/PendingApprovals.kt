package com.baraa.masroof.presentation.patterns

import com.baraa.masroof.application.patterns.PatternApprovalStatus
import com.baraa.masroof.application.patterns.PatternCatalog
import com.baraa.masroof.application.patterns.PatternDefinitionView

/** One message pattern that waits for the user's approval, with the bank it belongs to. */
internal data class PendingApprovalItem(val bankId: String, val bankName: String?, val pattern: PatternDefinitionView)

/**
 * The single place the app asks "how many patterns wait for my approval, and which".
 * Home, Settings (top row and tab badge) and the approvals list all read it.
 *
 * TODO(auto-decision-log): the auto-approval work adds a log of decisions the app took by itself. When it lands,
 * this is the hook: subtract auto-approved patterns here, and add the log entries (with a "تراجع" action that
 * calls the log's undo) to [PendingApprovalsScreen] as a second section. Nothing else needs to change.
 */
internal object PendingApprovals {
    fun items(catalog: PatternCatalog?): List<PendingApprovalItem> = catalog?.banks.orEmpty().flatMap { bank ->
        bank.currentPatterns.filter { it.status == PatternApprovalStatus.PREVIEW_ONLY }
            .map { PendingApprovalItem(bank.bankId, bank.displayName, it) }
    }

    fun count(catalog: PatternCatalog?): Int = items(catalog).size
}
