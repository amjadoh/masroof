package com.baraa.masroof.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

enum class MasroofHeroRole { Brand, Account, Card, Liability, Inflow, Outflow }

/** Paired surfaces and content colors keep the approved heroes readable in both modes. */
@Composable
fun approvedHeroColors(role: MasroofHeroRole): Pair<Color, Color> {
    val dark = MaterialTheme.colorScheme.background == MasroofDarkColors.Background
    return heroColors(role, dark)
}

internal fun heroColors(role: MasroofHeroRole, dark: Boolean): Pair<Color, Color> =
    when (role) {
        MasroofHeroRole.Brand -> if (dark) MasroofDarkColors.Primary to MasroofDarkColors.OnPrimary else MasroofLightColors.Primary to MasroofLightColors.OnPrimary
        MasroofHeroRole.Account -> if (dark) Color(0xFF1C2A47) to Color(0xFFDCE8FF) else Color(0xFF2447A8) to Color.White
        MasroofHeroRole.Card -> if (dark) Color(0xFF2C2050) to Color(0xFFE6DCFF) else Color(0xFF6638C4) to Color.White
        MasroofHeroRole.Liability -> if (dark) Color(0xFF3F2D0A) to Color(0xFFFFD98A) else Color(0xFF8F4B00) to Color.White
        MasroofHeroRole.Inflow -> if (dark) Color(0xFF12382A) to Color(0xFFC8F5DA) else Color(0xFF0A6C42) to Color.White
        MasroofHeroRole.Outflow -> if (dark) Color(0xFF4A1D19) to Color(0xFFFFD0CB) else Color(0xFFB02218) to Color.White
    }
