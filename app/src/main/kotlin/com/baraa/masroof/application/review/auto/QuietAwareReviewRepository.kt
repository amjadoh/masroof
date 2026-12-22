package com.baraa.masroof.application.review.auto

import com.baraa.masroof.domain.model.ReviewItem
import com.baraa.masroof.domain.repository.ReviewRepository

/**
 * The review queue as the user sees it: rows set aside automatically are left out of the waiting list and its
 * count. Only screens and their counts use this view. Processing, pattern application, learning and
 * reconciliation keep the full queue, so a set-aside message that later reads completely still posts once.
 */
class QuietAwareReviewRepository(
    private val delegate: ReviewRepository,
    private val quietReviewIds: () -> Set<String>,
    /** False while the correction after an update runs: what is left from the older version is not a question yet. */
    private val settled: () -> Boolean = { true },
) : ReviewRepository by delegate {
    override suspend fun listRequired(): List<ReviewItem> {
        if (!settled()) return emptyList()
        val quiet = quietReviewIds()
        return delegate.listRequired().filter { it.id !in quiet }
    }

    override suspend fun countRequired(): Int {
        if (!settled()) return 0
        val quiet = quietReviewIds()
        if (quiet.isEmpty()) return delegate.countRequired()
        return listRequired().size
    }
}
