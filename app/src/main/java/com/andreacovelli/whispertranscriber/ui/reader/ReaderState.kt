package com.andreacovelli.whispertranscriber.ui.reader

import android.net.Uri
import androidx.annotation.StringRes
import androidx.compose.foundation.text.input.TextFieldState
import com.andreacovelli.whispertranscriber.UserMessage
import com.andreacovelli.whispertranscriber.data.HistoryContentField
import com.andreacovelli.whispertranscriber.data.TranscriptionHistory
import com.andreacovelli.whispertranscriber.history.HistorySearchMatcher
import com.andreacovelli.whispertranscriber.summary.SummaryStyle
import com.andreacovelli.whispertranscriber.ui.components.SummaryStyleChoices
import java.io.Serializable

sealed interface SummaryProgress {
    data object Idle : SummaryProgress
    data object WaitingForNetwork : SummaryProgress
    data object Running : SummaryProgress
    data class Failed(val error: UserMessage) : SummaryProgress
}

/** A saved item with its texts split into blocks. */
internal data class ReaderContent(
    val item: TranscriptionHistory,
    val transcript: List<TextBlock>,
    val summary: List<TextBlock>,
    val summaryProgress: SummaryProgress = SummaryProgress.Idle,
    val canSummarize: Boolean = false,
    val summaryStyleChoices: SummaryStyleChoices = SummaryStyleChoices(),
) {
    val isSummaryPending: Boolean
        get() = summaryProgress == SummaryProgress.Running || summaryProgress == SummaryProgress.WaitingForNetwork

    /** The texts to offer: a summary also counts while it is being written or after it failed. */
    val fields: List<HistoryContentField> = buildList {
        if (transcript.isNotEmpty()) add(HistoryContentField.TRANSCRIPT)
        if (summary.isNotEmpty() || summaryProgress != SummaryProgress.Idle) add(HistoryContentField.SUMMARY)
    }

    fun blocks(field: HistoryContentField): List<TextBlock> = when (field) {
        HistoryContentField.TRANSCRIPT -> transcript
        HistoryContentField.SUMMARY -> summary
    }

    fun text(field: HistoryContentField): String = when (field) {
        HistoryContentField.TRANSCRIPT -> item.text
        HistoryContentField.SUMMARY -> item.summary
    }
}

/** Matches of the find query in each text; [query] says what they were computed for. */
internal data class ReaderMatches(
    val query: String = "",
    val transcript: List<TextMatch> = emptyList(),
    val summary: List<TextMatch> = emptyList(),
) {
    operator fun get(field: HistoryContentField): List<TextMatch> = when (field) {
        HistoryContentField.TRANSCRIPT -> transcript
        HistoryContentField.SUMMARY -> summary
    }
}

/** Holds just the previous search while the reader is open, so a new summary need not rescan the transcript. */
internal data class ReaderSearch(val content: ReaderContent? = null, val matches: ReaderMatches = ReaderMatches()) {
    fun update(item: TranscriptionHistory?, query: String): ReaderSearch {
        if (item == null) return ReaderSearch(matches = ReaderMatches(query))
        val sameText = content?.item?.text == item.text
        val sameSummary = content?.item?.summary == item.summary
        val next = ReaderContent(
            item,
            if (sameText) content.transcript else splitIntoBlocks(item.text),
            if (sameSummary) content.summary else splitIntoBlocks(item.summary),
        )
        val sameQuery = matches.query == query
        if (sameQuery && sameText && sameSummary) return ReaderSearch(next, matches)
        val matcher = HistorySearchMatcher.of(query) ?: return ReaderSearch(next, ReaderMatches(query))
        val transcript = if (sameText &&
            sameQuery
        ) {
            matches.transcript
        } else {
            findMatches(item.text, next.transcript, matcher)
        }
        val summary = if (sameSummary &&
            sameQuery
        ) {
            matches.summary
        } else {
            findMatches(item.summary, next.summary, matcher)
        }
        return ReaderSearch(next, ReaderMatches(query, transcript, summary))
    }
}

/** Opens a saved item in the reader at the first match of [searchQuery]; [openedAt] tells two openings apart. */
data class ReaderRequest(val historyId: Int, val searchQuery: String = "", val openedAt: Long) : Serializable {
    private companion object {
        const val serialVersionUID = 1L
    }
}

/** An open find bar. [steps] counts moves to the next (or, below zero, previous) match since the query changed. */
data class FindRequest(val query: String = "", val steps: Int = 0, val fromHistorySearch: Boolean = false)

/**
 * A transcript being corrected. The draft lives in the view model rather than in saved instance state, so a
 * long transcript survives rotation without being written into a Bundle.
 */
class TranscriptEditor(private val originalText: String, val hasSummary: Boolean) {
    val text = TextFieldState(originalText)
    val hasChanges: Boolean get() = !text.text.contentEquals(originalText)
}

/** What the user chose in the reader, apart from the saved content. A null [field] follows the content. */
data class ReaderViewState(
    val request: ReaderRequest? = null,
    val field: HistoryContentField? = null,
    val find: FindRequest? = null,
    val editor: TranscriptEditor? = null,
    val confirmDiscard: Boolean = false,
    @param:StringRes val message: Int? = null,
)

/** The find bar as shown. [matches] is null until the text was searched; [current] is the index of the one shown. */
internal data class ReaderFind(
    val request: FindRequest,
    val matches: List<TextMatch>? = null,
    val current: Int? = null,
) {
    val currentMatch: TextMatch? get() = current?.let { matches?.get(it) }
}

/** The reader's state. [content] is null while loading and, once [loaded], when the item no longer exists. */
internal data class ReaderUiState(
    val loaded: Boolean = false,
    val content: ReaderContent? = null,
    val field: HistoryContentField = HistoryContentField.TRANSCRIPT,
    val find: ReaderFind? = null,
    val editor: TranscriptEditor? = null,
    val confirmDiscard: Boolean = false,
    @param:StringRes val message: Int? = null,
)

/** User actions from the reader. */
sealed interface ReaderMsg {
    data class Opened(val request: ReaderRequest) : ReaderMsg
    data class SelectField(val field: HistoryContentField) : ReaderMsg
    data object OpenFind : ReaderMsg
    data class SetFindQuery(val query: String) : ReaderMsg
    data object FindNext : ReaderMsg
    data object FindPrevious : ReaderMsg
    data object CloseFind : ReaderMsg

    /** A null [style] uses the summary style chosen in settings. */
    data class Summarize(val style: SummaryStyle? = null) : ReaderMsg
    data object StopSummary : ReaderMsg
    data object EditTranscript : ReaderMsg
    data class EditorOpened(val editor: TranscriptEditor) : ReaderMsg
    data object SaveEdit : ReaderMsg

    /** Leaves the editor, after asking when there are unsaved changes. */
    data object CloseEditor : ReaderMsg
    data object DiscardEdit : ReaderMsg
    data object KeepEditing : ReaderMsg
    data class SaveToFile(val field: HistoryContentField, val destination: Uri) : ReaderMsg
    data class Clear(val field: HistoryContentField) : ReaderMsg
    data object Delete : ReaderMsg
    data class ShowMessage(@param:StringRes val message: Int) : ReaderMsg
    data object MessageShown : ReaderMsg
}

/** Pure state transitions; everything that touches saved data runs in [ReaderViewModel]. */
internal object ReaderReducer {
    fun reduce(state: ReaderViewState, msg: ReaderMsg): ReaderViewState = when (msg) {
        // Sent again when the reader is recreated, which must keep what the user chose since.
        is ReaderMsg.Opened -> if (state.request == msg.request) {
            state
        } else {
            state.copy(
                request = msg.request,
                field = null,
                find = msg.request.searchQuery
                    .takeIf(String::isNotBlank)
                    ?.let { FindRequest(it, fromHistorySearch = true) },
            )
        }

        is ReaderMsg.SelectField -> state.copy(field = msg.field, find = state.find?.copy(steps = 0))

        ReaderMsg.OpenFind -> state.copy(find = FindRequest())

        // The bar reports its initial text too, which must not count as a change.
        is ReaderMsg.SetFindQuery -> if (state.find == null || state.find.query == msg.query) {
            state
        } else {
            state.copy(find = FindRequest(msg.query))
        }

        ReaderMsg.FindNext -> state.copy(find = state.find?.run { copy(steps = steps + 1) })

        ReaderMsg.FindPrevious -> state.copy(find = state.find?.run { copy(steps = steps - 1) })

        ReaderMsg.CloseFind -> state.copy(find = null)

        is ReaderMsg.Summarize -> state.copy(field = HistoryContentField.SUMMARY, find = null)

        is ReaderMsg.EditorOpened -> state.copy(editor = msg.editor, confirmDiscard = false)

        ReaderMsg.CloseEditor -> if (state.editor?.hasChanges == true) {
            state.copy(confirmDiscard = true)
        } else {
            state.copy(editor = null)
        }

        ReaderMsg.SaveEdit, ReaderMsg.DiscardEdit -> state.copy(editor = null, confirmDiscard = false)

        ReaderMsg.KeepEditing -> state.copy(confirmDiscard = false)

        is ReaderMsg.ShowMessage -> state.copy(message = msg.message)

        ReaderMsg.MessageShown -> state.copy(message = null)

        else -> state
    }
}

internal fun buildReaderUiState(
    content: ReaderContent?,
    matches: ReaderMatches,
    view: ReaderViewState,
): ReaderUiState {
    val field = shownField(content, matches, view)
    return ReaderUiState(
        loaded = true,
        content = content,
        field = field,
        find = view.find?.let { showFind(it, matches, field) },
        editor = view.editor,
        confirmDiscard = view.confirmDiscard,
        message = view.message,
    )
}

// A search result may have matched only the summary, which then has to be the text shown first.
private fun shownField(content: ReaderContent?, matches: ReaderMatches, view: ReaderViewState): HistoryContentField {
    val fields = content?.fields.orEmpty()
    return view.field?.takeIf { it in fields }
        ?: fields.firstOrNull { view.find != null && matches[it].isNotEmpty() }
        ?: fields.firstOrNull()
        ?: HistoryContentField.TRANSCRIPT
}

private fun showFind(request: FindRequest, matches: ReaderMatches, field: HistoryContentField): ReaderFind? {
    // Results for an earlier query are about to be replaced.
    if (matches.query != request.query) return ReaderFind(request)
    // The search matched only the file name, so there is nothing to step through.
    if (request.fromHistorySearch && matches.transcript.isEmpty() && matches.summary.isEmpty()) return null
    val shown = matches[field]
    return ReaderFind(request, shown, if (shown.isEmpty()) null else request.steps.mod(shown.size))
}
