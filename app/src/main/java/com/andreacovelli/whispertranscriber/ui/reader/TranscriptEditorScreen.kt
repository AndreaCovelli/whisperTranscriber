package com.andreacovelli.whispertranscriber.ui.reader

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.material3.AlertDialog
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.andreacovelli.whispertranscriber.R

/** Corrects a transcript in the whole pane. A blank draft can't be saved: clearing has its own action. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TranscriptEditorScreen(editor: TranscriptEditor, confirmDiscard: Boolean, dispatch: (ReaderMsg) -> Unit) {
    if (confirmDiscard) DiscardChangesDialog(dispatch)
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.history_edit_transcript)) },
                navigationIcon = {
                    IconButton(onClick = { dispatch(ReaderMsg.CloseEditor) }) {
                        Icon(painterResource(R.drawable.ic_close), stringResource(R.string.reader_close_editor))
                    }
                },
                actions = {
                    TextButton(
                        onClick = { dispatch(ReaderMsg.SaveEdit) },
                        enabled = editor.hasChanges && editor.text.text.isNotBlank(),
                    ) {
                        Text(stringResource(R.string.history_edit_transcript_save))
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .consumeWindowInsets(padding)
                .imePadding()
                .fillMaxSize()
                .padding(horizontal = 16.dp)
                .padding(bottom = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                state = editor.text,
                label = { Text(stringResource(R.string.history_edit_transcript_label)) },
                lineLimits = TextFieldLineLimits.MultiLine(),
                modifier = Modifier
                    .weight(1f)
                    .widthIn(max = READER_MAX_WIDTH)
                    .fillMaxWidth(),
            )
            if (editor.hasSummary) {
                Text(
                    stringResource(R.string.history_edit_transcript_summary_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun DiscardChangesDialog(dispatch: (ReaderMsg) -> Unit) {
    AlertDialog(
        onDismissRequest = { dispatch(ReaderMsg.KeepEditing) },
        title = { Text(stringResource(R.string.reader_discard_title)) },
        confirmButton = {
            TextButton(onClick = { dispatch(ReaderMsg.DiscardEdit) }) {
                Text(stringResource(R.string.reader_discard_confirm), color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = {
            TextButton(onClick = { dispatch(ReaderMsg.KeepEditing) }) {
                Text(stringResource(R.string.reader_discard_keep_editing))
            }
        },
    )
}
