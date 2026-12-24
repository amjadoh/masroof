package com.baraa.masroof.presentation.common

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import com.baraa.masroof.presentation.common.MasroofText as Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.baraa.masroof.ui.components.inSecondColumn
import com.baraa.masroof.ui.theme.MasroofSpacing

@Composable
fun MasroofScreenBackground(
    modifier: Modifier = Modifier,
    /** True when [content] keeps clear of the system bars and the camera by itself ([MasroofFrame]). */
    edgeToEdge: Boolean = false,
    content: @Composable () -> Unit,
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            // One colour to every edge: a strip of another colour beside the camera looks like a cut page.
            .background(MaterialTheme.colorScheme.background)
            .then(if (edgeToEdge) Modifier else Modifier.windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.displayCutout))),
    ) {
        androidx.compose.runtime.CompositionLocalProvider(
            androidx.compose.material3.LocalContentColor provides MaterialTheme.colorScheme.onBackground,
        ) { content() }
    }
}

@Composable
fun MasroofAppBar(
    title: String,
    modifier: Modifier = Modifier,
    showLogo: Boolean = true,
    onBack: (() -> Unit)? = null,
    backContentDescription: String? = null,
    insets: WindowInsets = WindowInsets(0, 0, 0, 0),
    actions: @Composable RowScope.() -> Unit = {},
) {
    com.baraa.masroof.ui.components.MasroofAppBar(com.baraa.masroof.application.locale.AppDigits.display(title), modifier, showLogo,
        navigation = if (onBack != null) ({ BackNavigationIcon(onBack, backContentDescription) }) else null, insets = insets, actions = actions)

}

@Composable
fun MasroofSecondaryScaffold(
    title: String,
    /** Null on a page the bar at the bottom opens: there is nowhere to go back to, so no arrow is drawn. */
    onBack: (() -> Unit)?,
    backContentDescription: String?,
    modifier: Modifier = Modifier,
    actions: @Composable RowScope.() -> Unit = {},
    /** A page that fills a wide window by itself ([com.baraa.masroof.ui.components.MasroofColumns]); others stay one column of a readable width. */
    fillsWide: Boolean = false,
    content: @Composable (Modifier) -> Unit,
) {
    Column(modifier = modifier.fillMaxSize()) {
        MasroofAppBar(
            title = title,
            showLogo = false,
            onBack = onBack,
            backContentDescription = backContentDescription,
            actions = actions,
        )
        content(
            Modifier
                .weight(1f)
                .then(if (fillsWide) Modifier else Modifier.align(androidx.compose.ui.Alignment.CenterHorizontally)
                    .widthIn(max = com.baraa.masroof.ui.theme.MasroofAdaptiveTokens.contentMax + MasroofSpacing.screenHorizontal * 2))
                .fillMaxWidth()
                .padding(horizontal = MasroofSpacing.screenHorizontal)
                .padding(bottom = MasroofSpacing.screenVertical),
        )
    }
}

@Composable
fun MasroofSectionTitle(
    title: String,
    modifier: Modifier = Modifier,
) {
    Text(
        title,
        modifier = modifier,
        style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.onSurface,
    )
}

/** One of the columns of [com.baraa.masroof.ui.components.MasroofColumns]: its parts under each other with the page's gap. */
@Composable
fun MasroofColumnPart(second: Boolean = false, content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) =
    Column(Modifier.inSecondColumn(second), verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(MasroofSpacing.sectionGap), content = content)
