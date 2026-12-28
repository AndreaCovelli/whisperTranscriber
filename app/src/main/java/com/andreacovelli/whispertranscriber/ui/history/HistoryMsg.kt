package com.andreacovelli.whispertranscriber.ui.history

import android.net.Uri
import com.andreacovelli.whispertranscriber.history.HistoryExportFormat

/** User actions from the history screen; [HistoryViewModel.dispatch] handles each one. */
sealed interface HistoryMsg {
    data class SetSearchQuery(val query: String) : HistoryMsg
    data class PrepareExport(val format: HistoryExportFormat) : HistoryMsg
    data class ExportHistory(val uri: Uri, val format: HistoryExportFormat) : HistoryMsg

    /** Hides the item at once; it is deleted when the undo offer ends. */
    data class DeleteItem(val historyId: Int) : HistoryMsg
    data object DeleteAll : HistoryMsg
}
