package com.andreacovelli.whispertranscriber.ui.reader

import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SecondaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.andreacovelli.whispertranscriber.R
import com.andreacovelli.whispertranscriber.data.HistoryContentField
import com.andreacovelli.whispertranscriber.history.suggestedTextExportFileName
import com.andreacovelli.whispertranscriber.ui.components.copiedMessage
import com.andreacovelli.whispertranscriber.ui.components.rememberTextFileSaveLauncher
import com.andreacovelli.whispertranscriber.ui.components.shareTitle
import com.andreacovelli.whispertranscriber.ui.components.title
import com.andreacovelli.whispertranscriber.ui.copyTextWithFeedback
import kotlinx.coroutines.launch

@Composable
internal fun ReaderPane(
    request: ReaderRequest,
    showBack: Boolean,
    onClose: () -> Unit,
    snackbarHost: @Composable () -> Unit,
) {
    val viewModel = hiltViewModel<ReaderViewModel, ReaderViewModel.Factory>(key = "reader-${request.historyId}") {
        it.create(request.historyId)
    }
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    LaunchedEffect(viewModel, request) { viewModel.dispatch(ReaderMsg.Opened(request)) }
    LaunchedEffect(state.message) {
        val message = state.message ?: return@LaunchedEffect
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
        viewModel.dispatch(ReaderMsg.MessageShown)
    }
    ReaderScreen(
        state = state,
        openedAt = request.openedAt,
        showBack = showBack,
        dispatch = viewModel::dispatch,
        shareText = viewModel::shareText,
        onClose = onClose,
        snackbarHost = snackbarHost,
    )
}

/** Stateless reader layout; [openedAt] identifies the opening the state belongs to. */
@Composable
internal fun ReaderScreen(
    state: ReaderUiState,
    openedAt: Long,
    showBack: Boolean,
    dispatch: (ReaderMsg) -> Unit,
    shareText: suspend (text: String, title: String, launch: (Intent) -> Unit) -> Boolean,
    onClose: () -> Unit,
    snackbarHost: @Composable () -> Unit,
) {
    val content = state.content
    LaunchedEffect(state.loaded, content == null) { if (state.loaded && content == null) onClose() }
    when {
        !state.loaded -> Scaffold { padding ->
            Box(Modifier.padding(padding).fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
        }

        content == null -> ReaderPlaceholder()

        state.editor != null -> {
            BackHandler { dispatch(ReaderMsg.CloseEditor) }
            TranscriptEditorScreen(state.editor, state.confirmDiscard, dispatch)
        }

        else -> {
            BackHandler(enabled = state.find != null) { dispatch(ReaderMsg.CloseFind) }
            ReaderContentScreen(state, content, openedAt, showBack, dispatch, shareText, onClose, snackbarHost)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ReaderContentScreen(
    state: ReaderUiState,
    content: ReaderContent,
    openedAt: Long,
    showBack: Boolean,
    dispatch: (ReaderMsg) -> Unit,
    shareText: suspend (text: String, title: String, launch: (Intent) -> Unit) -> Boolean,
    onClose: () -> Unit,
    snackbarHost: @Composable () -> Unit,
) {
    Scaffold(
        snackbarHost = snackbarHost,
        topBar = {
            Column {
                TopAppBar(
                    title = {
                        Text(
                            content.item.displayName.ifBlank { stringResource(R.string.job_audio_file) },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    navigationIcon = {
                        if (showBack) {
                            IconButton(onClick = onClose) {
                                Icon(painterResource(R.drawable.ic_arrow_back), stringResource(R.string.back))
                            }
                        }
                    },
                    actions = { ReaderActions(content, state.field, dispatch, shareText) },
                )
                state.find?.let { find -> key(openedAt) { FindBar(find, dispatch) } }
            }
        },
    ) { padding ->
        Column(
            Modifier
                .padding(padding)
                .consumeWindowInsets(padding)
                .imePadding()
                .fillMaxSize(),
        ) {
            val fields = content.fields
            if (fields.size > 1) {
                SecondaryTabRow(selectedTabIndex = fields.indexOf(state.field)) {
                    fields.forEach { field ->
                        Tab(
                            selected = field == state.field,
                            onClick = { dispatch(ReaderMsg.SelectField(field)) },
                            text = { Text(stringResource(field.title)) },
                        )
                    }
                }
            }
            ReaderText(content, state.field, state.find, dispatch)
        }
    }
}

@Composable
private fun ReaderActions(
    content: ReaderContent,
    field: HistoryContentField,
    dispatch: (ReaderMsg) -> Unit,
    shareText: suspend (text: String, title: String, launch: (Intent) -> Unit) -> Boolean,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val text = content.text(field)
    if (text.isNotBlank()) {
        IconButton(
            onClick = { scope.launch { copyTextWithFeedback(context, clipboard, text, field.copiedMessage) } },
        ) {
            Icon(
                painterResource(R.drawable.ic_content_copy),
                stringResource(R.string.copy_type, stringResource(field.title)),
            )
        }
        IconButton(
            onClick = {
                scope.launch {
                    if (!shareText(text, resources.getString(field.shareTitle), context::startActivity)) {
                        Toast.makeText(context, R.string.text_share_failed, Toast.LENGTH_SHORT).show()
                    }
                }
            },
        ) {
            Icon(painterResource(R.drawable.ic_share), stringResource(field.shareTitle))
        }
    }
    ReaderMenu(content, field, dispatch)
}

@Composable
private fun ReaderMenu(content: ReaderContent, field: HistoryContentField, dispatch: (ReaderMsg) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val saveToFile = rememberTextFileSaveLauncher { savedField, destination ->
        dispatch(ReaderMsg.SaveToFile(savedField, destination))
    }
    val fileName = suggestedTextExportFileName(content.item.displayName, field)
    val hasText = content.blocks(field).isNotEmpty()
    val isTranscript = field == HistoryContentField.TRANSCRIPT

    Box {
        IconButton(onClick = { expanded = true }) {
            Icon(painterResource(R.drawable.ic_more_vert), stringResource(R.string.reader_more_actions))
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            @Composable
            fun Item(label: Int, icon: Int, destructive: Boolean = false, onClick: () -> Unit) {
                val color = if (destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
                DropdownMenuItem(
                    text = { Text(stringResource(label), color = color) },
                    leadingIcon = { Icon(painterResource(icon), contentDescription = null, tint = color) },
                    onClick = {
                        expanded = false
                        onClick()
                    },
                )
            }
            if (hasText) {
                Item(R.string.reader_find, R.drawable.ic_search) { dispatch(ReaderMsg.OpenFind) }
            }
            if (hasText && isTranscript) {
                Item(R.string.history_edit_transcript, R.drawable.ic_edit) { dispatch(ReaderMsg.EditTranscript) }
            }
            if (hasText) {
                Item(R.string.reader_save_to_file, R.drawable.ic_download) { saveToFile(field, fileName) }
            }
            // A pending summary is stopped instead, or it would fill the cleared text again.
            if (hasText && (isTranscript || !content.isSummaryPending)) {
                Item(
                    if (isTranscript) R.string.clear_transcription else R.string.clear_summary,
                    R.drawable.ic_delete_sweep,
                    destructive = true,
                ) { dispatch(ReaderMsg.Clear(field)) }
            }
            Item(R.string.delete_item_description, R.drawable.ic_delete, destructive = true) {
                dispatch(ReaderMsg.Delete)
            }
        }
    }
}
