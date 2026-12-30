package com.andreacovelli.whispertranscriber.ui.reader

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.adaptive.ExperimentalMaterial3AdaptiveApi
import androidx.compose.material3.adaptive.layout.AnimatedPane
import androidx.compose.material3.adaptive.navigation.NavigableListDetailPaneScaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.andreacovelli.whispertranscriber.R
import com.andreacovelli.whispertranscriber.data.HistoryContentField
import com.andreacovelli.whispertranscriber.services.UndoOffer

/** Shows [list] with the reader of the item it opens, and offers to undo deletions and clearings made in either. */
@OptIn(ExperimentalMaterial3AdaptiveApi::class)
@Composable
internal fun ListWithReader(
    navigator: ReaderNavigator,
    undoViewModel: HistoryUndoViewModel,
    list: @Composable (snackbarHost: @Composable () -> Unit) -> Unit,
) {
    val snackbarHostState = remember { SnackbarHostState() }
    UndoSnackbarEffect(undoViewModel, snackbarHostState)
    NavigableListDetailPaneScaffold(
        navigator = navigator.scaffoldNavigator,
        // Shows between the panes.
        modifier = Modifier.background(MaterialTheme.colorScheme.background),
        listPane = {
            AnimatedPane(Modifier.besideOtherPane(navigator, WindowInsetsSides.End)) {
                list { SnackbarHost(snackbarHostState) }
            }
        },
        detailPane = {
            AnimatedPane(Modifier.besideOtherPane(navigator, WindowInsetsSides.Start)) {
                val request = navigator.readerRequest
                if (request == null) {
                    ReaderPlaceholder()
                } else {
                    key(request.historyId) {
                        ReaderPane(
                            request = request,
                            showBack = !navigator.showsBothPanes,
                            onClose = navigator::showList,
                            snackbarHost = { if (!navigator.showsBothPanes) SnackbarHost(snackbarHostState) },
                        )
                    }
                }
            }
        },
    )
}

/**
 * Leaves out the insets on [side], where this pane meets the other one instead of the window's edge.
 * `recalculateWindowInsets` would follow the pane's position, and squeeze its content while it slides away.
 */
@Composable
private fun Modifier.besideOtherPane(navigator: ReaderNavigator, side: WindowInsetsSides): Modifier =
    if (navigator.showsBothPanes) consumeWindowInsets(WindowInsets.safeDrawing.only(side)) else this

// The offer outlives this screen, so another one shows it again after navigation or rotation.
@Composable
private fun UndoSnackbarEffect(undoViewModel: HistoryUndoViewModel, snackbarHostState: SnackbarHostState) {
    val offer by undoViewModel.offer.collectAsStateWithLifecycle()
    val resources = LocalResources.current
    LaunchedEffect(offer) {
        val current = offer ?: return@LaunchedEffect
        val message = when (current) {
            is UndoOffer.Deletion -> R.string.history_item_deleted

            is UndoOffer.Clearing -> when (current.cleared.field) {
                HistoryContentField.TRANSCRIPT -> R.string.transcription_cleared
                HistoryContentField.SUMMARY -> R.string.summary_cleared
            }
        }
        val result = snackbarHostState.showSnackbar(
            message = resources.getString(message),
            actionLabel = resources.getString(R.string.history_undo),
            duration = SnackbarDuration.Long,
        )
        if (result == SnackbarResult.ActionPerformed) undoViewModel.undo(current) else undoViewModel.dismiss(current)
    }
}

@Composable
internal fun ReaderPlaceholder() {
    Surface(modifier = Modifier.fillMaxSize()) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(32.dp)) {
            Text(
                stringResource(R.string.reader_nothing_selected),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}
