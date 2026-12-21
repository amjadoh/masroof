package com.baraa.masroof.ui.theme

import androidx.compose.ui.graphics.Color
import kotlin.math.pow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ApprovedColorContrastTest {
    @Test
    fun heroesHaveReadableText_inLightAndDarkModes() {
        listOf(false, true).forEach { dark ->
            MasroofHeroRole.entries.forEach { role ->
                val (background, foreground) = heroColors(role, dark)
                assertTrue("$role dark=$dark must reach 4.5:1", contrast(background, foreground) >= 4.5)
            }
        }
        assertEquals(Color.White, MasroofLightColors.OnPrimary)
    }

    @Test
    fun accountBlueAndOtherSemanticText_remainReadableOnTheirSurfaces() {
        listOf(lightExtendedColors(), darkExtendedColors()).forEach { colors ->
            listOf(colors.account to colors.accountSoft, colors.card to colors.cardSoft,
                colors.liability to colors.liabilitySoft, colors.inflow to colors.inflowSoft,
                colors.outflow to colors.outflowSoft).forEach { (foreground, background) ->
                assertTrue("Semantic text must reach 4.5:1", contrast(background, foreground) >= 4.5)
            }
        }
    }

    @Test
    fun warmPalette_keepsTextReadableOnEverySurface_inBothModes() {
        val light = lightExtendedColors(); val dark = darkExtendedColors()
        val checks = mapOf(
            "light text on page" to (MasroofLightColors.OnSurface to MasroofLightColors.Background),
            "light muted on page" to (MasroofLightColors.OnSurfaceVariant to MasroofLightColors.Background),
            "light muted on container" to (MasroofLightColors.OnSurfaceVariant to MasroofLightColors.SurfaceContainer),
            "light muted on highest" to (MasroofLightColors.OnSurfaceVariant to MasroofLightColors.SurfaceContainerHighest),
            "light brand on page" to (MasroofLightColors.Primary to MasroofLightColors.Background),
            "light brand on card" to (MasroofLightColors.Primary to MasroofLightColors.Surface),
            "light error on page" to (MasroofLightColors.Error to MasroofLightColors.Background),
            "light waiting band" to (light.highlightText to light.highlight),
            "light selected tab" to (MasroofLightColors.Primary to MasroofReference.navLight),
            "dark text on page" to (MasroofDarkColors.OnSurface to MasroofDarkColors.Background),
            "dark muted on page" to (MasroofDarkColors.OnSurfaceVariant to MasroofDarkColors.Background),
            "dark muted on container" to (MasroofDarkColors.OnSurfaceVariant to MasroofDarkColors.SurfaceContainer),
            "dark muted on highest" to (MasroofDarkColors.OnSurfaceVariant to MasroofDarkColors.SurfaceContainerHighest),
            "dark brand on page" to (MasroofDarkColors.Primary to MasroofDarkColors.Background),
            "dark brand on card" to (MasroofDarkColors.Primary to MasroofDarkColors.SurfaceContainer),
            "dark error on page" to (MasroofDarkColors.Error to MasroofDarkColors.Background),
            "dark waiting band" to (dark.highlightText to dark.highlight),
            "dark selected tab" to (MasroofDarkColors.Primary to MasroofReference.navDark),
        )
        checks.forEach { (name, pair) -> assertTrue("$name must reach 4.5:1", contrast(pair.second, pair.first) >= 4.5) }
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
