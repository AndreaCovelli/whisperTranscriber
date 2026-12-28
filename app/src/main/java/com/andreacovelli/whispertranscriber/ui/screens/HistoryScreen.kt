package com.andreacovelli.whispertranscriber.ui.screens

import android.text.format.DateUtils
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.paging.LoadState
import androidx.paging.compose.LazyPagingItems
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.paging.compose.itemKey
import com.andreacovelli.whispertranscriber.R
import com.andreacovelli.whispertranscriber.history.HistoryDateBucket
import com.andreacovelli.whispertranscriber.history.HistoryDateLabel
import com.andreacovelli.whispertranscriber.history.HistoryExportFormat
import com.andreacovelli.whispertranscriber.history.HistoryListRow
import com.andreacovelli.whispertranscriber.history.suggestedHistoryExportFileName
import com.andreacovelli.whispertranscriber.ui.components.HistoryItemCard
import com.andreacovelli.whispertranscriber.ui.components.SavedTextActions
import com.andreacovelli.whispertranscriber.ui.components.rememberSavedTextActions
import com.andreacovelli.whispertranscriber.ui.history.HistoryMsg
import com.andreacovelli.whispertranscriber.ui.history.HistoryUiEvent
import com.andreacovelli.whispertranscriber.ui.history.HistoryViewModel
import com.andreacovelli.whispertranscriber.ui.reader.HistoryUndoViewModel
import com.andreacovelli.whispertranscriber.ui.reader.ListWithReader
import com.andreacovelli.whispertranscriber.ui.reader.rememberReaderNavigator
import kotlinx.coroutines.launch

@Composable
fun HistoryScreen(
    undoViewModel: HistoryUndoViewModel,
    onNavigateBack: () -> Unit,
    historyViewModel: HistoryViewModel = hiltViewModel(),
) {
    val pagedItems = historyViewModel.pagedHistoryItems.collectAsLazyPagingItems()
    val listState = rememberLazyListState()
    val navigator = rememberReaderNavigator()
    val textActions = rememberSavedTextActions(historyViewModel::loadText, historyViewModel::shareText)
    val searchQuery by historyViewModel.searchQuery.collectAsStateWithLifecycle()
    var showDeleteAllDialog by rememberSaveable { mutableStateOf(false) }
    var showExportDialog by rememberSaveable { mutableStateOf(false) }
    val txtExportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument(HistoryExportFormat.TXT.mimeType),
    ) { uri ->
        uri?.let { historyViewModel.dispatch(HistoryMsg.ExportHistory(it, HistoryExportFormat.TXT)) }
    }
    val csvExportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument(HistoryExportFormat.CSV.mimeType),
    ) { uri ->
        uri?.let { historyViewModel.dispatch(HistoryMsg.ExportHistory(it, HistoryExportFormat.CSV)) }
    }
    val jsonExportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument(HistoryExportFormat.JSON.mimeType),
    ) { uri ->
        uri?.let { historyViewModel.dispatch(HistoryMsg.ExportHistory(it, HistoryExportFormat.JSON)) }
    }

    ObserveHistoryEvents(
        historyViewModel = historyViewModel,
        onLaunchExport = { format ->
            val fileName = suggestedHistoryExportFileName(format)
            when (format) {
                HistoryExportFormat.TXT -> txtExportLauncher.launch(fileName)
                HistoryExportFormat.CSV -> csvExportLauncher.launch(fileName)
                HistoryExportFormat.JSON -> jsonExportLauncher.launch(fileName)
            }
        },
    )
    if (showDeleteAllDialog) {
        DeleteAllHistoryDialog(
            onDismiss = { showDeleteAllDialog = false },
            onConfirm = {
                historyViewModel.dispatch(HistoryMsg.DeleteAll)
                showDeleteAllDialog = false
            },
        )
    }
    if (showExportDialog) {
        ExportHistoryDialog(
            onDismiss = { showExportDialog = false },
            onExport = { format ->
                showExportDialog = false
                historyViewModel.dispatch(HistoryMsg.PrepareExport(format))
            },
        )
    }

    ListWithReader(navigator = navigator, undoViewModel = undoViewModel) { snackbarHost ->
        Scaffold(
            snackbarHost = snackbarHost,
            topBar = {
                HistoryTopBar(
                    canDeleteAll = pagedItems.itemCount > 0 || searchQuery.isNotEmpty(),
                    onNavigateBack = onNavigateBack,
                    onExport = { showExportDialog = true },
                    onDeleteAll = { showDeleteAllDialog = true },
                )
            },
        ) { paddingValues ->
            HistoryScreenContent(
                pagedItems = pagedItems,
                listState = listState,
                searchQuery = searchQuery,
                selectedId = navigator.selectedId,
                textActions = textActions,
                onOpen = { historyId -> navigator.open(historyId, searchQuery) },
                dispatch = historyViewModel::dispatch,
                modifier = Modifier
                    .padding(paddingValues)
                    .consumeWindowInsets(paddingValues),
            )
        }
    }
}

@Composable
private fun ObserveHistoryEvents(historyViewModel: HistoryViewModel, onLaunchExport: (HistoryExportFormat) -> Unit) {
    val lifecycleOwner = LocalLifecycleOwner.current
    val context = LocalContext.current
    LaunchedEffect(historyViewModel, lifecycleOwner) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            historyViewModel.uiEvents.collect { event ->
                when (event) {
                    is HistoryUiEvent.LaunchExport -> onLaunchExport(event.format)

                    is HistoryUiEvent.Toast -> {
                        Toast.makeText(context, event.messageId, Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }
}

@Composable
private fun DeleteAllHistoryDialog(onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.history_delete_all_title)) },
        text = { Text(stringResource(R.string.history_delete_all_body)) },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(stringResource(R.string.history_delete_all_confirm), color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HistoryTopBar(
    canDeleteAll: Boolean,
    onNavigateBack: () -> Unit,
    onExport: () -> Unit,
    onDeleteAll: () -> Unit,
) {
    TopAppBar(
        title = { Text(stringResource(R.string.history_title)) },
        navigationIcon = {
            IconButton(onClick = onNavigateBack) {
                Icon(painterResource(R.drawable.ic_arrow_back), stringResource(R.string.back))
            }
        },
        actions = {
            TextButton(onClick = onExport) {
                Text(stringResource(R.string.history_export_action))
            }
            if (canDeleteAll) {
                IconButton(onClick = onDeleteAll) {
                    Icon(
                        painterResource(R.drawable.ic_delete_sweep),
                        stringResource(R.string.history_delete_all_description),
                    )
                }
            }
        },
    )
}

@Composable
private fun ExportHistoryDialog(onDismiss: () -> Unit, onExport: (HistoryExportFormat) -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.history_export_dialog_title)) },
        text = {
            Column {
                ExportFormatButton(
                    label = stringResource(R.string.history_export_format_txt),
                    onClick = { onExport(HistoryExportFormat.TXT) },
                )
                ExportFormatButton(
                    label = stringResource(R.string.history_export_format_csv),
                    onClick = { onExport(HistoryExportFormat.CSV) },
                )
                ExportFormatButton(
                    label = stringResource(R.string.history_export_format_json),
                    onClick = { onExport(HistoryExportFormat.JSON) },
                )
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.history_export_cancel))
            }
        },
    )
}

@Composable
private fun ExportFormatButton(label: String, onClick: () -> Unit) {
    TextButton(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(label)
    }
}

@Composable
private fun HistoryScreenContent(
    pagedItems: LazyPagingItems<HistoryListRow>,
    listState: LazyListState,
    searchQuery: String,
    selectedId: Int?,
    textActions: SavedTextActions,
    onOpen: (historyId: Int) -> Unit,
    dispatch: (HistoryMsg) -> Unit,
    modifier: Modifier = Modifier,
) {
    val focusManager = LocalFocusManager.current
    Column(
        modifier = modifier
            .fillMaxSize()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) { focusManager.clearFocus() },
    ) {
        HistorySearchField(
            visible = pagedItems.itemCount > 0 || searchQuery.isNotEmpty(),
            searchQuery = searchQuery,
            onSearchChange = { dispatch(HistoryMsg.SetSearchQuery(it)) },
        )
        // Only the list makes room for the keyboard, so the search field stays visible in short windows.
        Box(
            Modifier
                .fillMaxSize()
                .imePadding(),
        ) {
            when {
                pagedItems.isInitialLoad() -> CircularProgressIndicator(Modifier.align(Alignment.Center))

                pagedItems.loadState.refresh is LoadState.Error && pagedItems.itemCount == 0 ->
                    HistoryLoadError(onRetry = pagedItems::retry)

                pagedItems.itemCount == 0 -> EmptyHistoryState(searchQuery, Modifier.align(Alignment.Center))

                else -> HistoryRowList(
                    pagedItems = pagedItems,
                    listState = listState,
                    selectedId = selectedId,
                    textActions = textActions,
                    onOpen = onOpen,
                    onDelete = { historyId -> dispatch(HistoryMsg.DeleteItem(historyId)) },
                )
            }
        }
    }
}

@Composable
private fun HistorySearchField(visible: Boolean, searchQuery: String, onSearchChange: (String) -> Unit) {
    if (!visible) return
    OutlinedTextField(
        value = searchQuery,
        onValueChange = onSearchChange,
        placeholder = { Text(stringResource(R.string.history_search_placeholder)) },
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        singleLine = true,
        trailingIcon = if (searchQuery.isNotEmpty()) {
            {
                IconButton(onClick = { onSearchChange("") }) {
                    Icon(painterResource(R.drawable.ic_delete), stringResource(R.string.history_clear_search))
                }
            }
        } else {
            null
        },
    )
}

@Composable
private fun EmptyHistoryState(searchQuery: String, modifier: Modifier = Modifier) {
    Text(
        if (searchQuery.isEmpty()) {
            stringResource(R.string.history_empty)
        } else {
            stringResource(R.string.history_no_results, searchQuery)
        },
        style = MaterialTheme.typography.bodyLarge,
        modifier = modifier,
    )
}

@Composable
internal fun HistoryRowList(
    pagedItems: LazyPagingItems<HistoryListRow>,
    listState: LazyListState,
    selectedId: Int?,
    textActions: SavedTextActions,
    onOpen: (historyId: Int) -> Unit,
    onDelete: (historyId: Int) -> Unit,
) {
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(vertical = 8.dp),
    ) {
        if (pagedItems.loadState.refresh is LoadState.Error) {
            item(key = "refresh-error") { HistoryLoadError(onRetry = pagedItems::retry) }
        }
        items(count = pagedItems.itemCount, key = pagedItems.itemKey { it.stableKey }) { index ->
            when (val row = pagedItems[index]) {
                null -> HistoryItemPlaceholderCard()

                is HistoryListRow.Header -> HistoryDateHeaderRow(bucket = row.bucket)

                is HistoryListRow.Item -> HistoryItemCard(
                    item = row.preview,
                    selected = row.preview.id == selectedId,
                    textActions = textActions,
                    onOpen = { onOpen(row.preview.id) },
                    onDelete = { onDelete(row.preview.id) },
                )
            }
        }
        when (pagedItems.loadState.append) {
            is LoadState.Error -> item(key = "append-error") { HistoryLoadError(onRetry = pagedItems::retry) }
            is LoadState.Loading -> item(key = "append-loading") { CircularProgressIndicator() }
            else -> Unit
        }
    }
}

@Composable
private fun HistoryItemPlaceholderCard() {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            PlaceholderBlock(widthFraction = 0.55f, height = 20.dp)
            Spacer(Modifier.height(8.dp))
            PlaceholderBlock(widthFraction = 0.4f, height = 12.dp)
            Spacer(Modifier.height(4.dp))
            PlaceholderBlock(widthFraction = 0.3f, height = 12.dp)
            Spacer(Modifier.height(12.dp))
            PlaceholderBlock(widthFraction = 1f, height = 16.dp)
            Spacer(Modifier.height(6.dp))
            PlaceholderBlock(widthFraction = 0.92f, height = 16.dp)
        }
    }
}

@Composable
private fun PlaceholderBlock(widthFraction: Float, height: androidx.compose.ui.unit.Dp) {
    Spacer(
        modifier = Modifier
            .fillMaxWidth(widthFraction)
            .height(height)
            .background(
                color = MaterialTheme.colorScheme.surfaceVariant,
                shape = MaterialTheme.shapes.extraSmall,
            ),
    )
}

@Composable
private fun HistoryDateHeaderRow(bucket: HistoryDateBucket) {
    val context = LocalContext.current
    val text = when (val label = bucket.label) {
        HistoryDateLabel.Today -> stringResource(R.string.history_group_today)

        HistoryDateLabel.Yesterday -> stringResource(R.string.history_group_yesterday)

        is HistoryDateLabel.Month -> remember(label.yearMonth, bucket.zoneId, context) {
            DateUtils.formatDateTime(
                context,
                label.yearMonth
                    .atDay(1)
                    .atStartOfDay(bucket.zoneId)
                    .toInstant()
                    .toEpochMilli(),
                DateUtils.FORMAT_SHOW_DATE or
                    DateUtils.FORMAT_NO_MONTH_DAY or
                    DateUtils.FORMAT_SHOW_YEAR,
            )
        }
    }
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
    )
}

private fun <T : Any> LazyPagingItems<T>.isInitialLoad(): Boolean =
    loadState.refresh is LoadState.Loading && itemCount == 0

@Composable
internal fun HistoryLoadError(onRetry: () -> Unit) {
    Column(modifier = Modifier.fillMaxWidth().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(stringResource(R.string.history_load_failed))
        androidx.compose.material3.TextButton(onClick = onRetry) { Text(stringResource(R.string.retry)) }
    }
}
