package com.baraa.masroof.ui.theme

import androidx.compose.ui.graphics.Color
import kotlin.math.pow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GlanceContrastTest {
    private val banks = listOf("BANK_SNB", "BANK_SAB", "BANK_ALRAJHI", "BANK_ALINMA", "BANK_ALJAZIRA", "BANK_RIYAD", "BANK_ANB",
        "BANK_BSF", "BANK_ALBILAD", "BANK_BARQ", "BANK_STC", "BANK_D360", "BANK_EMIRATES_NBD", "BANK_NOT_LISTED")

    @Test
    fun vaultText_isReadable_inBothModes() {
        listOf(MasroofGlance.vaultLight, MasroofGlance.vaultDark).forEach { vault ->
            listOf(MasroofGlance.onVault, MasroofGlance.onVaultMuted, MasroofGlance.vaultAccent).forEach { ink ->
                assertTrue("Vault text must reach 4.5:1", contrast(vault, ink) >= 4.5)
            }
        }
    }

    /**
     * Regression: the faces were the bank's colour mixed with 40% ink, over a colour that for some banks was a guess, so an
     * account looked like no bank at all. These are the colours of the banks' own app icons, drawn unmixed.
     */
    @Test
    fun everyBankIsDrawnInItsOwnColour_unmixed() {
        val own = mapOf("BANK_SNB" to 0xFF287133, "BANK_SAB" to 0xFFE30613, "BANK_ALRAJHI" to 0xFF221AFB, "BANK_ALINMA" to 0xFF002134,
            "BANK_ALJAZIRA" to 0xFF050E1B, "BANK_RIYAD" to 0xFF230871, "BANK_ANB" to 0xFF0172D9, "BANK_BSF" to 0xFF022930,
            "BANK_ALBILAD" to 0xFFCF152D, "BANK_BARQ" to 0xFF000000, "BANK_STC" to 0xFF4F008C, "BANK_D360" to 0xFFEB644C,
            "BANK_EMIRATES_NBD" to 0xFF072447)
        assertEquals(banks - "BANK_NOT_LISTED", own.keys.toList())
        own.forEach { (bank, colour) ->
            assertEquals(bank, Color(colour), MasroofGlance.bankFace(bank))
            assertEquals("$bank on a light page", Color(colour), MasroofGlance.bankMark(bank, dark = false))
        }
    }

    @Test
    fun textIsReadable_onEveryBankAndEveryCard() {
        banks.flatMap { listOf(it, MasroofGlance.creditKey(it)) }.distinct().forEach { key ->
            val colours = MasroofGlance.colours(key)
            listOf(colours.ink, colours.inkMuted, colours.accent).forEach { ink ->
                assertTrue("$key text must reach 4.5:1", contrast(colours.face, ink) >= 4.5)
            }
            assertTrue("$key short name on its pill must reach 4.5:1", contrast(MasroofGlance.onFace, colours.pillInk) >= 4.5)
        }
    }

    /** A bank's line on a chart and its part of the bar, on the page and on a card, by day and by night. */
    @Test
    fun marksShow_inBothModes() {
        banks.flatMap { listOf(it, MasroofGlance.creditKey(it)) }.distinct().forEach { key ->
            assertTrue("$key light mark must reach 3:1", contrast(MasroofLightColors.Surface, MasroofGlance.bankMark(key, dark = false)) >= 3.0)
            listOf(MasroofDarkColors.Surface, MasroofDarkColors.Background).forEach {
                assertTrue("$key dark mark must reach 3:1", contrast(it, MasroofGlance.bankMark(key, dark = true)) >= 3.0)
            }
        }
    }

    @Test
    fun flowBars_standOutFromTheirCard_inBothModes() {
        listOf(MasroofGlance.flowInLight, MasroofGlance.flowOutLight).forEach {
            assertTrue("Light bar must reach 3:1", contrast(MasroofLightColors.Surface, it) >= 3.0)
        }
        listOf(MasroofGlance.flowInDark, MasroofGlance.flowOutDark).forEach {
            assertTrue("Dark bar must reach 3:1", contrast(MasroofDarkColors.Surface, it) >= 3.0)
        }
    }

    private fun contrast(first: Color, second: Color): Double {
        val a = luminance(first); val b = luminance(second)
        return (maxOf(a, b) + 0.05) / (minOf(a, b) + 0.05)
    }

    private fun luminance(color: Color): Double {
        fun channel(value: Float): Double = if (value <= 0.04045f) value / 12.92 else ((value + 0.055) / 1.055).pow(2.4)
        return 0.2126 * channel(color.red) + 0.7152 * channel(color.green) + 0.0722 * channel(color.blue)
    }
}
