package com.baraa.masroof.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/**
 * Palette "sand and emerald" (light) / "espresso and mint" (dark), chosen 2026-12-21 to replace the cold
 * teal on neutral grey. Warm paper and warm charcoal surfaces, a brighter emerald as the one brand colour,
 * and amber reserved for "waiting for you". Every text/background pair is checked in tests at 4.5:1.
 */
object MasroofPalette {
    val Primary = Color(0xFF08705F)
    val Account = Color(0xFF2447A8)
    val AccountSoft = Color(0xFFE8EEFF)
    val Card = Color(0xFF6638C4)
    val CardSoft = Color(0xFFF3EEFF)
    val Liability = Color(0xFF8F4B00)
    val LiabilitySoft = Color(0xFFFFF0D6)
    val Inflow = Color(0xFF0A6C42)
    val InflowSoft = Color(0xFFE6F6EC)
    val Outflow = Color(0xFFB02218)
    val OutflowSoft = Color(0xFFFDECE9)
    /** Amber band for things waiting on the user; [HighlightText] is the text on it. */
    val Highlight = Color(0xFFFFEFC2)
    val HighlightBorder = Color(0xFFF2C14E)
    val HighlightText = Color(0xFF5A3A00)
    val Text = Color(0xFF231F1A)
    val Muted = Color(0xFF5E554A)
    val Border = Color(0xFFD9CFBD)
    val HintBackground = Color(0xFFF6F1E7)
}

object MasroofLightColors {
    val Background = Color(0xFFFAF6EE)
    val Surface = Color(0xFFFFFFFF)
    val SurfaceDim = Color(0xFFEDE6D8)
    val SurfaceBright = Color(0xFFFFFFFF)
    val SurfaceContainerLowest = Color(0xFFFFFFFF)
    val SurfaceContainerLow = Color(0xFFF6F1E7)
    val SurfaceContainer = Color(0xFFF2ECE0)
    val SurfaceContainerHigh = Color(0xFFEDE6D8)
    val SurfaceContainerHighest = Color(0xFFE7DFCF)
    val OnSurface = MasroofPalette.Text
    val OnSurfaceVariant = MasroofPalette.Muted
    val Outline = MasroofPalette.Border
    val OutlineVariant = Color(0xFFE6DDCC)
    val Primary = MasroofPalette.Primary
    val OnPrimary = Color(0xFFFFFFFF)
    val PrimaryContainer = MasroofReference.navLight
    val OnPrimaryContainer = Color(0xFF04332B)
    val SecondaryContainer = MasroofPalette.CardSoft
    val OnSecondaryContainer = MasroofPalette.Card
    val Tertiary = MasroofPalette.Inflow
    val OnTertiary = Color(0xFFFFFFFF)
    val Error = MasroofPalette.Outflow
    val OnError = Color(0xFFFFFFFF)
    val ErrorContainer = Color(0xFFFDECE9)
    val OnErrorContainer = Color(0xFF5C0F08)
    val SurfaceVariant = Color(0xFFE7DFCF)
}

object MasroofDarkColors {
    val Background = Color(0xFF1B1712)
    val Surface = Color(0xFF25201A)
    val SurfaceDim = Color(0xFF15120E)
    val SurfaceBright = Color(0xFF322B23)
    val SurfaceContainerLowest = Color(0xFF15120E)
    val SurfaceContainerLow = Color(0xFF201B15)
    val SurfaceContainer = Color(0xFF28221B)
    val SurfaceContainerHigh = Color(0xFF322B23)
    val SurfaceContainerHighest = Color(0xFF3C342B)
    val OnSurface = Color(0xFFF3ECE0)
    val OnSurfaceVariant = Color(0xFFC4B9A8)
    val Outline = MasroofReference.borderDark
    val OutlineVariant = Color(0xFF3C342B)
    val Primary = Color(0xFF5ED8BC)
    val OnPrimary = Color(0xFF00382E)
    val PrimaryContainer = Color(0xFF0F5C4E)
    val OnPrimaryContainer = Color(0xFFBFF5E6)
    val SecondaryContainer = Color(0xFF2C2050)
    val OnSecondaryContainer = Color(0xFFE6DCFF)
    val Tertiary = Color(0xFF7EE2A8)
    val OnTertiary = Color(0xFF06382A)
    val Error = Color(0xFFFF9E94)
    val OnError = Color(0xFF5C0F08)
    val ErrorContainer = Color(0xFF4A1D19)
    val OnErrorContainer = Color(0xFFFFD0CB)
    val SurfaceVariant = SurfaceContainer
}

@Immutable
data class MasroofExtendedColors(
    val account: Color,
    val accountSoft: Color,
    val card: Color,
    val cardSoft: Color,
    val liability: Color,
    val liabilitySoft: Color,
    val inflow: Color,
    val inflowSoft: Color,
    val outflow: Color,
    val outflowSoft: Color,
    val highlight: Color,
    val highlightBorder: Color,
    /** Text on [highlight]. */
    val highlightText: Color,
    /** Count badge on tabs and rows that wait for the user, and the text on it. */
    val badge: Color,
    val onBadge: Color,
    val miniBackground: Color,
    val hintBackground: Color,
    val cardSurface: Color,
    val navCardSurface: Color,
    val navCardBorder: Color,
    val cardBorder: Color,
)

val LocalMasroofExtendedColors = staticCompositionLocalOf {
    MasroofExtendedColors(
        account = MasroofPalette.Account,
        accountSoft = MasroofPalette.AccountSoft,
        card = MasroofPalette.Card,
        cardSoft = MasroofPalette.CardSoft,
        liability = MasroofPalette.Liability,
        liabilitySoft = MasroofPalette.LiabilitySoft,
        inflow = MasroofPalette.Inflow,
        inflowSoft = MasroofPalette.InflowSoft,
        outflow = MasroofPalette.Outflow,
        outflowSoft = MasroofPalette.OutflowSoft,
        highlight = MasroofPalette.Highlight,
        highlightBorder = MasroofPalette.HighlightBorder,
        highlightText = MasroofPalette.HighlightText,
        badge = MasroofPalette.HighlightBorder,
        onBadge = Color(0xFF3A2500),
        miniBackground = MasroofLightColors.SurfaceContainerLow,
        hintBackground = MasroofPalette.HintBackground,
        cardSurface = MasroofLightColors.Surface,
        navCardSurface = MasroofLightColors.Surface,
        navCardBorder = MasroofPalette.Border,
        cardBorder = MasroofPalette.Border,
    )
}

fun lightExtendedColors() = MasroofExtendedColors(
    account = MasroofPalette.Account,
    accountSoft = MasroofPalette.AccountSoft,
    card = MasroofPalette.Card,
    cardSoft = MasroofPalette.CardSoft,
    liability = MasroofPalette.Liability,
    liabilitySoft = MasroofPalette.LiabilitySoft,
    inflow = MasroofPalette.Inflow,
    inflowSoft = MasroofPalette.InflowSoft,
    outflow = MasroofPalette.Outflow,
    outflowSoft = MasroofPalette.OutflowSoft,
    highlight = MasroofPalette.Highlight,
    highlightBorder = MasroofPalette.HighlightBorder,
    highlightText = MasroofPalette.HighlightText,
    badge = MasroofPalette.HighlightBorder,
    onBadge = Color(0xFF3A2500),
    miniBackground = MasroofLightColors.SurfaceContainerLow,
    hintBackground = MasroofPalette.HintBackground,
    cardSurface = MasroofLightColors.Surface,
    navCardSurface = MasroofLightColors.Surface,
    navCardBorder = MasroofPalette.Border,
    cardBorder = MasroofPalette.Border,
)

fun darkExtendedColors() = MasroofExtendedColors(
    account = MasroofReference.accountChartDark,
    accountSoft = Color(0xFF1C2A47),
    card = MasroofReference.creditChartDark,
    cardSoft = Color(0xFF2C2050),
    liability = Color(0xFFFFC857),
    liabilitySoft = Color(0xFF3F2D0A),
    inflow = Color(0xFF7EE2A8),
    inflowSoft = Color(0xFF12382A),
    outflow = Color(0xFFFF9E94),
    outflowSoft = Color(0xFF4A1D19),
    highlight = Color(0xFF3B2A08),
    highlightBorder = Color(0xFFD9A21B),
    highlightText = Color(0xFFFFD98A),
    badge = Color(0xFFFFC857),
    onBadge = Color(0xFF2A1D00),
    miniBackground = MasroofDarkColors.SurfaceContainerLow,
    hintBackground = MasroofDarkColors.SurfaceContainerLow,
    cardSurface = MasroofDarkColors.SurfaceContainer,
    navCardSurface = MasroofDarkColors.SurfaceContainer,
    navCardBorder = MasroofReference.borderDark,
    cardBorder = MasroofReference.borderDark,
)
