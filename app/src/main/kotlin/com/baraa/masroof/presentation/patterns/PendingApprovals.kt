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
 * A pattern asks only while a message waits for it and the automatic approval could not settle it (its key is in
 * `asking`, see [com.baraa.masroof.application.review.auto.NeedsYouSummary.askingFormats]). One that no message uses
 * is not a question: when its first message comes, the automatic approval handles it.
 */
internal object PendingApprovals {
    fun items(catalog: PatternCatalog?, asking: Set<String>): List<PendingApprovalItem> = catalog?.banks.orEmpty().flatMap { bank ->
        bank.currentPatterns.filter { it.status == PatternApprovalStatus.PREVIEW_ONLY && "${bank.bankId}|${it.id}" in asking }
            .map { PendingApprovalItem(bank.bankId, bank.displayName, it) }
    }

    fun count(catalog: PatternCatalog?, asking: Set<String>): Int = items(catalog, asking).size
}
