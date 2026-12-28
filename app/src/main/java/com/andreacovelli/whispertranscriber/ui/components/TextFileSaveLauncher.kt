package com.andreacovelli.whispertranscriber.ui.components

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import com.andreacovelli.whispertranscriber.data.HistoryContentField
import com.andreacovelli.whispertranscriber.history.HistoryExportFormat

/**
 * Opens the system "create document" picker for a plain-text file. Only the chosen field is kept in
 * saved state, so a save still completes if the process is recreated while the picker is open.
 */
@Composable
internal fun rememberTextFileSaveLauncher(
    onDestinationChosen: (HistoryContentField, Uri) -> Unit,
): (HistoryContentField, suggestedFileName: String) -> Unit {
    var pendingField by rememberSaveable { mutableStateOf<HistoryContentField?>(null) }
    val currentOnDestinationChosen by rememberUpdatedState(onDestinationChosen)
    val launcher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument(HistoryExportFormat.TXT.mimeType),
    ) { uri ->
        val field = pendingField
        pendingField = null
        if (uri != null && field != null) currentOnDestinationChosen(field, uri)
    }
    return remember(launcher) {
        { field, suggestedFileName ->
            pendingField = field
            launcher.launch(suggestedFileName)
        }
    }
}
