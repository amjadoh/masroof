package com.baraa.masroof.domain.rules

/**
 * Money the owner put into an own account: cash at a machine or a branch, or a wallet filled from a card. It is the
 * owner's money changing place, like a cash withdrawal in the other direction: it raises the account's balance and
 * is never income.
 */
object CashDepositPolicy {
    private val WALLET_FILL = listOf("اضافة اموال", "adding money to account")
    private val TITLES = listOf(
        "ايداع صراف", "ايداع نقدي", "ايداع نقد", "ايداع عبر الصراف", "cash deposit", "atm deposit", "cdm deposit",
        "ايداع من بطاقة",
    ) + WALLET_FILL

    /** The card that filled a wallet, as its message writes it: a masked group of exactly four digits. */
    private val MASKED_CARD = Regex("[*x]([0-9]{4})(?![0-9*x])")

    /** True when the message's title (its first line with text) names a deposit the owner made. */
    fun isCashDeposit(body: String?): Boolean = titleHas(body, TITLES)

    /** Last digits of the card a wallet-filling message names; null for any other message or when it names none or two. */
    fun fillingCard(body: String?): String? = body?.takeIf { titleHas(it, WALLET_FILL) }
        ?.let { text -> MASKED_CARD.findAll(text.lowercase()).map { it.groupValues[1] }.distinct().singleOrNull() }

    private fun titleHas(body: String?, titles: List<String>): Boolean {
        val title = body?.lineSequence()?.map { it.trim() }?.firstOrNull { it.isNotEmpty() } ?: return false
        val folded = title.lowercase().replace('إ', 'ا').replace('أ', 'ا').replace('آ', 'ا').replace("ـ", "")
        return titles.any { it in folded }
    }
}
