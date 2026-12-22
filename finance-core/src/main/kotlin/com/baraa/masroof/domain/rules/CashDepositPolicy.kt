package com.baraa.masroof.domain.rules

/**
 * Cash the owner put into an own account at a machine or a branch. It is the owner's money changing place, like a
 * cash withdrawal in the other direction: it raises the account's balance and is never income.
 */
object CashDepositPolicy {
    private val TITLES = listOf(
        "ايداع صراف", "ايداع نقدي", "ايداع نقد", "ايداع عبر الصراف", "cash deposit", "atm deposit", "cdm deposit",
    )

    /** True when the message's title (its first line with text) names a cash deposit. */
    fun isCashDeposit(body: String?): Boolean {
        val title = body?.lineSequence()?.map { it.trim() }?.firstOrNull { it.isNotEmpty() } ?: return false
        val folded = title.lowercase().replace('إ', 'ا').replace('أ', 'ا').replace('آ', 'ا').replace("ـ", "")
        return TITLES.any { it in folded }
    }
}
