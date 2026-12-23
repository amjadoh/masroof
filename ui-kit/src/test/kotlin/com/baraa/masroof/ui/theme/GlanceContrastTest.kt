package com.baraa.masroof.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import kotlin.math.pow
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

    @Test
    fun cardFaceText_isReadable_onEveryBankColour() {
        banks.forEach { bank ->
            val face = MasroofGlance.bankFace(bank)
            listOf(MasroofGlance.onFace, MasroofGlance.onFaceMuted, MasroofGlance.vaultAccent).forEach { ink ->
                assertTrue("$bank card face text must reach 4.5:1", contrast(face, ink) >= 4.5)
            }
        }
    }

    @Test
    fun companionCardText_isReadable_onEveryBankColour_alsoUnderTheUsedShade() {
        banks.forEach { bank ->
            val card = MasroofGlance.creditFace(bank)
            val shaded = MasroofCardFace.usedShade.compositeOver(card.face)
            listOf(card.ink, card.inkMuted, card.accent).forEach { ink ->
                assertTrue("$bank card text must reach 4.5:1", contrast(card.face, ink) >= 4.5)
                assertTrue("$bank card text must reach 4.5:1 under the used shade", contrast(shaded, ink) >= 4.5)
            }
        }
    }

    @Test
    fun bankAvatarLetter_isReadable_inBothModes() {
        banks.forEach { bank ->
            assertTrue("$bank light avatar", contrast(MasroofGlance.bankFace(bank), MasroofGlance.onFace) >= 4.5)
            assertTrue("$bank dark avatar", contrast(MasroofGlance.bankMark(bank, true), MasroofGlance.faceInk) >= 4.5)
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
