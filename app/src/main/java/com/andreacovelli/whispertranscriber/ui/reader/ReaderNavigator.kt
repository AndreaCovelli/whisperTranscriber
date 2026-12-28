package com.andreacovelli.whispertranscriber.ui.reader

import android.os.SystemClock
import androidx.compose.material3.adaptive.ExperimentalMaterial3AdaptiveApi
import androidx.compose.material3.adaptive.currentWindowAdaptiveInfoV2
import androidx.compose.material3.adaptive.layout.ListDetailPaneScaffoldRole
import androidx.compose.material3.adaptive.layout.PaneScaffoldDirective
import androidx.compose.material3.adaptive.layout.calculatePaneScaffoldDirective
import androidx.compose.material3.adaptive.navigation.ThreePaneScaffoldNavigator
import androidx.compose.material3.adaptive.navigation.rememberListDetailPaneScaffoldNavigator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** Opens saved items in the reader, which replaces the list on narrow windows and is beside it on wide ones. */
@OptIn(ExperimentalMaterial3AdaptiveApi::class)
@Stable
internal class ReaderNavigator(
    val scaffoldNavigator: ThreePaneScaffoldNavigator<ReaderRequest>,
    private val scope: CoroutineScope,
) {
    private val request: ReaderRequest? get() = scaffoldNavigator.currentDestination?.contentKey

    // Kept so the reader does not go blank while it slides away.
    private var lastRequest: ReaderRequest? by mutableStateOf(null)

    val showsBothPanes: Boolean get() = scaffoldNavigator.scaffoldDirective.maxHorizontalPartitions > 1

    /** What the reader shows. */
    val readerRequest: ReaderRequest? get() = request ?: lastRequest.takeUnless { showsBothPanes }

    /** The list item to mark as open. */
    val selectedId: Int? get() = request?.historyId.takeIf { showsBothPanes }

    fun open(historyId: Int, searchQuery: String = "") {
        val opened = ReaderRequest(historyId, searchQuery, openedAt = SystemClock.elapsedRealtimeNanos())
        lastRequest = opened
        scope.launch { scaffoldNavigator.navigateTo(ListDetailPaneScaffoldRole.Detail, opened) }
    }

    /** Returns to the list where the reader covers it. */
    fun showList() {
        scope.launch { if (scaffoldNavigator.canNavigateBack()) scaffoldNavigator.navigateBack() }
    }
}

@OptIn(ExperimentalMaterial3AdaptiveApi::class)
@Composable
internal fun rememberReaderNavigator(): ReaderNavigator {
    val directive = calculatePaneScaffoldDirective(currentWindowAdaptiveInfoV2()).withoutAutoFocus()
    val scaffoldNavigator = rememberListDetailPaneScaffoldNavigator<ReaderRequest>(directive)
    val scope = rememberCoroutineScope()
    return remember(scaffoldNavigator, scope) { ReaderNavigator(scaffoldNavigator, scope) }
}

/** Returning to a list must not focus its search field, which would open the keyboard. `copy` drops this flag. */
@OptIn(ExperimentalMaterial3AdaptiveApi::class)
private fun PaneScaffoldDirective.withoutAutoFocus() = PaneScaffoldDirective(
    maxHorizontalPartitions = maxHorizontalPartitions,
    horizontalPartitionSpacerSize = horizontalPartitionSpacerSize,
    maxVerticalPartitions = maxVerticalPartitions,
    verticalPartitionSpacerSize = verticalPartitionSpacerSize,
    defaultPanePreferredWidth = defaultPanePreferredWidth,
    defaultPanePreferredHeight = defaultPanePreferredHeight,
    excludedBounds = excludedBounds,
    shouldAutoFocusCurrentDestination = false,
)
