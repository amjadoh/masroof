package com.baraa.masroof.ui.theme

import androidx.compose.ui.unit.dp

/** Where the layout changes with the window. Widths are of the window or the pane, never of the device. */
object MasroofAdaptiveTokens {
    /** From here the tabs move from the bottom to a rail at the side (Material's compact limit). */
    val railFrom = 600.dp
    /** Room for a tab's count beside its icon. */
    val railWidth = 92.dp
    val railItemGap = 8.dp
    /** A second column appears only when both get at least this much; it grows with the font. */
    val columnMin = 280.dp
    val columnGap = 16.dp
    /** One column of text and rows is never wider than this. */
    val contentMax = 600.dp
    /** The soft edge of a sideways strip that ends inside the page instead of at the edge of the screen. */
    val stripFade = 16.dp
}
