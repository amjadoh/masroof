package com.baraa.masroof.ui.theme

import androidx.compose.foundation.BorderStroke
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Tokens of the "sand and emerald" home (2026-12): the emerald vault that holds the cash figure, the in/out bars,
 * the 30-day dues ruler and timeline, and the faces of banks and cards in their own colours. Every colour pair used for text is
 * checked at 4.5:1 in [com.baraa.masroof.ui.theme] tests; the two chart colours pass the colour-blind checks.
 */
object MasroofGlance {
    // The vault: deep emerald with sand ink, and a saffron accent for what is owed.
    val vaultLight = Color(0xFF0F4D3A)
    val vaultDark = Color(0xFF173B2E)
    val onVault = Color(0xFFFBF6EC)
    val onVaultMuted = Color(0xFFC3DACD)
    val vaultAccent = Color(0xFFF6D48F)
    const val vaultRippleAlpha = 0.07f
    const val vaultRippleCount = 7
    val vaultRippleStep = 30.dp
    val vaultRippleStroke = 1.dp
    val vaultPadding = 22.dp
    val vaultNumber = TextStyle(fontFamily = MasroofFontFamily, fontSize = 44.sp, lineHeight = 54.sp,
        fontWeight = MasroofFontWeights.bold, fontFeatureSettings = "tnum")
    val vaultUnit = TextStyle(fontFamily = MasroofFontFamily, fontSize = 15.sp, lineHeight = 22.sp,
        fontWeight = MasroofFontWeights.medium)
    val eyebrow = TextStyle(fontFamily = MasroofFontFamily, fontSize = 13.sp, lineHeight = 20.sp,
        fontWeight = MasroofFontWeights.medium)

    // Shared numbers.
    val figureLarge = TextStyle(fontFamily = MasroofFontFamily, fontSize = 26.sp, lineHeight = 34.sp,
        fontWeight = MasroofFontWeights.bold, fontFeatureSettings = "tnum")
    val figureCard = TextStyle(fontFamily = MasroofFontFamily, fontSize = 31.sp, lineHeight = 40.sp,
        fontWeight = MasroofFontWeights.bold, fontFeatureSettings = "tnum")
    val figure = TextStyle(fontFamily = MasroofFontFamily, fontSize = 17.sp, lineHeight = 26.sp,
        fontWeight = MasroofFontWeights.bold, fontFeatureSettings = "tnum")
    val figureSmall = TextStyle(fontFamily = MasroofFontFamily, fontSize = 14.sp, lineHeight = 22.sp,
        fontWeight = MasroofFontWeights.semiBold, fontFeatureSettings = "tnum")
    val caption = TextStyle(fontFamily = MasroofFontFamily, fontSize = 12.sp, lineHeight = 18.sp,
        fontWeight = MasroofFontWeights.normal)
    val captionStrong = TextStyle(fontFamily = MasroofFontFamily, fontSize = 12.sp, lineHeight = 18.sp,
        fontWeight = MasroofFontWeights.semiBold)
    val sentence = TextStyle(fontFamily = MasroofFontFamily, fontSize = 19.sp, lineHeight = 30.sp,
        fontWeight = MasroofFontWeights.bold)
    val bankMarkText = TextStyle(fontFamily = MasroofFontFamily, fontSize = 13.sp, lineHeight = 20.sp,
        fontWeight = MasroofFontWeights.bold)
    val tilePill = TextStyle(fontFamily = MasroofFontFamily, fontSize = 12.sp, lineHeight = 20.sp,
        fontWeight = MasroofFontWeights.bold)
    val tileTitle = TextStyle(fontFamily = MasroofFontFamily, fontSize = 14.sp, lineHeight = 20.sp,
        fontWeight = MasroofFontWeights.semiBold)
    val dateDay = TextStyle(fontFamily = MasroofFontFamily, fontSize = 17.sp, lineHeight = 20.sp,
        fontWeight = MasroofFontWeights.bold, fontFeatureSettings = "tnum")
    val dateMonth = TextStyle(fontFamily = MasroofFontFamily, fontSize = 10.sp, lineHeight = 13.sp,
        fontWeight = MasroofFontWeights.medium)

    // Geometry.
    val touchTarget = 48.dp
    val blockGap = 20.dp
    val innerGap = 14.dp
    val tightGap = 6.dp
    val hairGap = 2.dp
    /** The least a small card of the board gets: three beside each other on the folded phone. */
    val tileMin = 96.dp
    val boardGap = 8.dp
    val tilePadding = 10.dp
    val tilePillSide = 8.dp
    /** Room a wide card keeps on its first line for the three dots in its corner. */
    val tileActionRoom = 30.dp
    /** The least width for the start of a wide card's last line; with less, its end goes under it. */
    val tileTextMin = 64.dp
    const val shareTrackAlpha = 0.26f
    /** Room the doubt mark takes at the end of a tile's last line. */
    val doubtMarkRoom = 24.dp
    val markHorizontal = 10.dp
    val markVertical = 4.dp
    val pageDot = 6.dp
    val pageDotActive = 18.dp
    val pageDotsHeight = 20.dp
    val swipeVelocity = 300f
    val splitBarHeight = 10.dp
    val splitBarRadius = 5.dp
    val flowBarHeight = 10.dp
    val flowBarRadius = 4.dp
    val flowTickWidth = 2.dp
    val flowTickOverhang = 3.dp
    val legendTickHeight = 12.dp
    val rulerHeight = 34.dp
    val lineRulerHeight = 24.dp
    val rulerLine = 2.dp
    val rulerTick = 6.dp
    val rulerDot = 5.dp
    val rulerDotRing = 2.dp
    val rulerDotGap = 1.dp
    val dateBadge = 48.dp
    val dateBadgeRadius = 14.dp
    val railWidth = 2.dp
    val railDash = 4.dp
    val timelineRowGap = 4.dp
    /** The least width for a due's name beside its amount; with less, the amount goes under it. */
    val dueTextMin = 92.dp
    val statePillHorizontal = 8.dp
    val statePillVertical = 2.dp
    val cardFacePadding = 16.dp
    val faceGap = 9.dp
    /** The word on the card's plastic is as wide as the head leaves it, up to this. */
    val noonWidth = 136.dp
    /** A bank's name on a face shrinks down to this and no further; with less room it is left out, since the mark says the bank. */
    const val faceNameMinScale = 0.7f
    val cardFaceRadius = 22.dp
    val meterHeight = 6.dp
    val periodChevron = 40.dp
    val searchIcon = 18.dp
    const val pressedScale = 0.98f
    const val motionMillis = 520
    const val trackAlpha = 0.6f
    const val faceDividerAlpha = 0.22f
    const val faceRippleAlpha = 0.08f

    // In and out: emerald against sand-bronze. Validated for colour-blind separation on both card surfaces.
    val flowInLight = Color(0xFF127A57)
    val flowOutLight = Color(0xFFC08A45)
    val flowInDark = Color(0xFF3FA880)
    val flowOutDark = Color(0xFFCF8A34)

    // Faces are the bank's own colour; the text on them is whichever of these inks is readable there.
    val faceInk = Color(0xFF1A1612)
    val faceNeutral = Color(0xFF3A332C)
    val onFace = Color(0xFFFBF6EC)
    val onFaceMuted = Color(0xFFE4DACB)
    const val readableText = 4.5f
    const val visibleMark = 3f
    const val visibleEdge = 1.6f
    private const val liftStep = 0.05f

    @Composable
    fun isDark(): Boolean = MaterialTheme.colorScheme.background == MasroofDarkColors.Background

    @Composable
    fun vault(): Color = if (isDark()) vaultDark else vaultLight

    @Composable
    fun flowIn(): Color = if (isDark()) flowInDark else flowInLight

    @Composable
    fun flowOut(): Color = if (isDark()) flowOutDark else flowOutLight

    /** Bank colour for small marks (a line, a bar segment). On a dark page it is lifted toward white only as far as it must be to show. */
    fun bankMark(bankId: String, dark: Boolean): Color = colours(bankId).let { if (dark) it.markOnDark else it.markOnLight }

    @Composable
    fun bankMark(bankId: String): Color = bankMark(bankId, isDark())

    /**
     * How each bank writes its own short name: plain text, drawn in the bank's colour. Not a logo. Unknown banks
     * return null and the caller shows a name instead.
     */
    fun bankShortMark(bankId: String): String? = shortMarks[bankId]

    private val shortMarks = mapOf(
        "BANK_SNB" to "SNB", "BANK_SAB" to "SAB", "BANK_ALRAJHI" to "الراجحي", "BANK_ALINMA" to "الإنماء",
        "BANK_ALJAZIRA" to "الجزيرة", "BANK_RIYAD" to "الرياض", "BANK_ANB" to "ANB", "BANK_BSF" to "BSF",
        "BANK_ALBILAD" to "البلاد", "BANK_BARQ" to "barq", "BANK_STC" to "stc bank", "BANK_D360" to "D360",
        "BANK_EMIRATES_NBD" to "ENBD",
    )

    /**
     * The colours of a bank or of one of its credit cards: the face, the text on it, the letters on its sand pill, and its
     * line on a light and on a dark page.
     */
    class CardColours(val face: Color, val ink: Color, val inkMuted: Color, val accent: Color, val markOnLight: Color,
        val markOnDark: Color, val pillInk: Color,
        /** The card carries the word "noon" as its plastic does, in the place of the bank's long name. */
        val noon: Boolean = false)

    /** Credit cards whose plastic does not have their bank's colour. Accounts and debit cards of the bank keep the bank's own. */
    private val creditCards = mapOf(
        "CREDIT:BANK_SAB" to CardColours(face = Color(0xFFFFF100), ink = Color(0xFF231F20), inkMuted = Color(0xFF45401A),
            accent = Color(0xFF231F20), markOnLight = Color(0xFF7F7400), markOnDark = Color(0xFFFFF100),
            pillInk = Color(0xFF8B1517), noon = true),
    )

    /** What to hand to [bankMark] or a chart for a credit card of [bankId]. */
    fun creditKey(bankId: String): String = "CREDIT:$bankId".takeIf { it in creditCards } ?: bankId

    fun creditFace(bankId: String): CardColours = colours(creditKey(bankId))

    /** The bank's own colour as a face, the same one wherever the bank is drawn. */
    fun bankFace(bankId: String): Color = colours(bankId).face

    /** The colours of [key]: a bank id, or what [creditKey] gives for a credit card. */
    fun colours(key: String): CardColours = creditCards[key] ?: banks.getOrPut(key) { coloursOn(MasroofBankColors.of(key) ?: faceNeutral) }

    private val banks = java.util.concurrent.ConcurrentHashMap<String, CardColours>()

    private fun coloursOn(face: Color): CardColours {
        val ink = readableOn(face, listOf(onFace, Color.White, faceInk))
        var lifted = face
        var share = 0f
        while (contrast(lifted, MasroofDarkColors.Surface) < visibleMark && share < 1f) {
            share += liftStep
            lifted = lerp(face, Color.White, share)
        }
        return CardColours(face, ink, readableOn(face, listOf(onFaceMuted, ink)), readableOn(face, listOf(vaultAccent, ink)), markOnLight = face,
            markOnDark = lifted, pillInk = readableOn(onFace, listOf(face, faceInk)))
    }

    /** The first of [inks] that is readable on [behind], else the last. */
    private fun readableOn(behind: Color, inks: List<Color>): Color = inks.firstOrNull { contrast(behind, it) >= readableText } ?: inks.last()

    fun contrast(first: Color, second: Color): Float {
        val a = first.luminance(); val b = second.luminance()
        return (maxOf(a, b) + 0.05f) / (minOf(a, b) + 0.05f)
    }

    /** A hairline for a face that would melt into the dark page behind it; none where the face shows by itself. */
    @Composable
    fun faceEdge(face: Color): BorderStroke? = BorderStroke(MasroofSpacing.borderWidth, MaterialTheme.colorScheme.outline)
        .takeIf { isDark() && contrast(face, MasroofDarkColors.Background) < visibleEdge }
}
