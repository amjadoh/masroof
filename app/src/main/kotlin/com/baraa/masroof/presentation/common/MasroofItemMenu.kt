package com.baraa.masroof.presentation.common

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.baraa.masroof.R
import com.baraa.masroof.application.commitment.UndoChoice
import com.baraa.masroof.ui.theme.MasroofGlance
import com.baraa.masroof.ui.theme.MasroofIconSizes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

class MasroofMenuItem(val label: String, val tag: String, val onClick: () -> Unit)

/** Three small dots beside an item, opening its choices. Nothing is drawn when it has none. [name] tells a screen reader whose they are. */
@Composable
fun MasroofItemMenu(name: String, items: List<MasroofMenuItem>, modifier: Modifier = Modifier,
    tint: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    if (items.isEmpty()) return
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        IconButton({ open = true }, Modifier.size(MasroofGlance.touchTarget).testTag("item-menu")) {
            Icon(MasroofIcons.more, com.baraa.masroof.application.locale.AppDigits.display(stringResource(R.string.item_menu_description, name)),
                Modifier.size(MasroofIconSizes.md), tint = tint)
        }
        DropdownMenu(open, { open = false }) {
            items.forEach { item ->
                DropdownMenuItem(text = { MasroofText(item.label) }, onClick = { open = false; item.onClick() }, modifier = Modifier.testTag(item.tag))
            }
        }
    }
}

/** Applies a choice at once, then offers to take it back in the bar at the bottom of the screen. */
class UndoBar internal constructor(private val scope: CoroutineScope?, internal val host: SnackbarHostState, private val undoLabel: String) {
    private var shown: Job? = null

    /** Says something is done where there is nothing to take back. */
    fun say(message: String) {
        val scope = scope ?: return
        shown?.cancel()
        shown = scope.launch { host.showSnackbar(com.baraa.masroof.application.locale.AppDigits.display(message)) }
    }

    fun apply(message: String, choice: suspend () -> UndoChoice?) {
        val scope = scope ?: return
        scope.launch {
            val undo = choice() ?: return@launch
            shown?.cancel()
            shown = scope.launch {
                if (host.showSnackbar(com.baraa.masroof.application.locale.AppDigits.display(message), undoLabel, duration = SnackbarDuration.Long) ==
                    SnackbarResult.ActionPerformed) undo()
            }
        }
    }
}

val LocalUndoBar = staticCompositionLocalOf { UndoBar(null, SnackbarHostState(), "") }

@Composable
fun UndoBarHost(content: @Composable () -> Unit) {
    val scope = rememberCoroutineScope()
    val label = stringResource(R.string.undo_action)
    val bar = remember(label) { UndoBar(scope, SnackbarHostState(), label) }
    CompositionLocalProvider(LocalUndoBar provides bar) {
        Box(Modifier.fillMaxSize()) {
            content()
            SnackbarHost(bar.host, Modifier.align(Alignment.BottomCenter).safeDrawingPadding().testTag("undo-bar"))
        }
    }
}
