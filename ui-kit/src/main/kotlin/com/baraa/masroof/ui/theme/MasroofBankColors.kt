package com.baraa.masroof.ui.theme

import androidx.compose.ui.graphics.Color

/**
 * Each bank's own colour, read from the icon of its app in the store (24 December 2026), so an account here looks like the
 * bank's app beside it on the phone. It is drawn as it is, never toned down: [MasroofGlance.colours] picks the text that
 * stays readable on it. Keyed by the bank id (`BANK_SNB`, ...).
 */
object MasroofBankColors {
    private val byBank = mapOf(
        // Its icon runs from a dark green to a light one; this is the green in the middle of it.
        "BANK_SNB" to Color(0xFF287133),
        "BANK_SAB" to Color(0xFFE30613),
        "BANK_ALRAJHI" to Color(0xFF221AFB),
        "BANK_ALINMA" to Color(0xFF002134),
        "BANK_ALJAZIRA" to Color(0xFF050E1B),
        "BANK_RIYAD" to Color(0xFF230871),
        "BANK_ANB" to Color(0xFF0172D9),
        "BANK_BSF" to Color(0xFF022930),
        "BANK_ALBILAD" to Color(0xFFCF152D),
        "BANK_BARQ" to Color(0xFF000000),
        "BANK_STC" to Color(0xFF4F008C),
        "BANK_D360" to Color(0xFFEB644C),
        "BANK_EMIRATES_NBD" to Color(0xFF072447),
    )

    fun of(bankId: String): Color? = byBank[bankId]
}
