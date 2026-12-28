package com.andreacovelli.whispertranscriber.ui.reader

import android.content.Intent
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.andreacovelli.whispertranscriber.R
import com.andreacovelli.whispertranscriber.StoredMessages
import com.andreacovelli.whispertranscriber.UserMessage
import com.andreacovelli.whispertranscriber.background.SummaryRequestState
import com.andreacovelli.whispertranscriber.background.SummaryScheduler
import com.andreacovelli.whispertranscriber.data.HistoryContentField
import com.andreacovelli.whispertranscriber.data.HistoryRepository
import com.andreacovelli.whispertranscriber.data.SummaryAttempt
import com.andreacovelli.whispertranscriber.data.TranscriptionHistory
import com.andreacovelli.whispertranscriber.di.IoDispatcher
import com.andreacovelli.whispertranscriber.services.TranscriptionQueueService
import com.andreacovelli.whispertranscriber.services.UndoableHistoryService
import com.andreacovelli.whispertranscriber.settings.ApiKeyManager
import com.andreacovelli.whispertranscriber.settings.ApiKeyState
import com.andreacovelli.whispertranscriber.summary.SummaryRepository
import com.andreacovelli.whispertranscriber.summary.SummaryStyle
import com.andreacovelli.whispertranscriber.ui.TextTransfer
import com.andreacovelli.whispertranscriber.ui.components.SummaryStyleChoices
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Shows one saved item and everything the user can do with it. */
@HiltViewModel(assistedFactory = ReaderViewModel.Factory::class)
class ReaderViewModel @AssistedInject constructor(
    @Assisted private val historyId: Int,
    private val settings: ApiKeyManager,
    private val historyRepository: HistoryRepository,
    private val summaryRepository: SummaryRepository,
    private val summaryScheduler: SummaryScheduler,
    private val queueService: TranscriptionQueueService,
    private val undoableHistory: UndoableHistoryService,
    private val textTransfer: TextTransfer,
    @param:IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) : ViewModel() {
    @AssistedFactory
    interface Factory {
        fun create(historyId: Int): ReaderViewModel
    }

    private data class Texts(
        val item: TranscriptionHistory,
        val transcript: List<TextBlock>,
        val summary: List<TextBlock>,
    )

    private data class SummaryOptions(val canSummarize: Boolean, val styleChoices: SummaryStyleChoices)

    private val viewState = MutableStateFlow(ReaderViewState())

    private val texts: Flow<Texts?> = historyRepository.observeById(historyId)
        .distinctUntilChanged()
        .map { item -> item?.let { Texts(it, splitIntoBlocks(it.text), splitIntoBlocks(it.summary)) } }

    private val summaryProgress: Flow<SummaryProgress> = combine(
        summaryRepository.observeAttempt(historyId),
        summaryScheduler.requestState(historyId),
        ::summaryProgress,
    )

    private val summaryOptions: Flow<SummaryOptions> = combine(
        settings.summarizationSettingsFlow,
        settings.geminiApiKeyStateFlow,
    ) { summarization, geminiKeyState ->
        SummaryOptions(
            canSummarize = geminiKeyState is ApiKeyState.Present,
            styleChoices = SummaryStyleChoices(
                defaultStyle = summarization.style,
                customPromptAvailable = summarization.customPrompt.isNotBlank(),
            ),
        )
    }

    private val content: Flow<ReaderContent?> = combine(
        texts,
        undoableHistory.deletedIds,
        summaryProgress,
        summaryOptions,
    ) { texts, deletedIds, progress, options ->
        texts?.takeIf { historyId !in deletedIds }?.let {
            ReaderContent(
                item = it.item,
                transcript = it.transcript,
                summary = it.summary,
                summaryProgress = progress,
                canSummarize = options.canSummarize,
                summaryStyleChoices = options.styleChoices,
            )
        }
    }

    // Splitting and searching hours of speech is too slow for the main thread. The texts are let go while the
    // reader is closed, because the view model of every opened item stays until the user leaves the screen.
    @OptIn(ExperimentalCoroutinesApi::class)
    internal val uiState: StateFlow<ReaderUiState> = combine(
        content,
        viewState.map { it.find?.query.orEmpty() }.distinctUntilChanged(),
        ::Pair,
    )
        .mapLatest { (content, query) -> content to (content?.let { findMatches(it, query) } ?: ReaderMatches(query)) }
        .flowOn(ioDispatcher)
        .combine(viewState) { (content, matches), view -> buildReaderUiState(content, matches, view) }
        .stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(stopTimeoutMillis = 5_000, replayExpirationMillis = 0),
            ReaderUiState(),
        )

    suspend fun shareText(text: String, title: String, launch: (Intent) -> Unit): Boolean =
        textTransfer.share(text, title, launch)

    fun dispatch(msg: ReaderMsg) {
        val editor = viewState.value.editor
        viewState.update { ReaderReducer.reduce(it, msg) }
        when (msg) {
            is ReaderMsg.Summarize -> requestSummary(msg.style)

            ReaderMsg.StopSummary -> viewModelScope.launch {
                queueService.cancelAutomaticSummary(historyId)
                summaryScheduler.cancel(historyId)
            }

            ReaderMsg.EditTranscript -> uiState.value.content?.item?.let { item ->
                dispatch(ReaderMsg.EditorOpened(TranscriptEditor(item.text, hasSummary = item.summary.isNotBlank())))
            }

            ReaderMsg.SaveEdit -> editor?.let(::saveEdit)

            is ReaderMsg.SaveToFile -> saveToFile(msg.field, msg.destination)

            is ReaderMsg.Clear -> undoableHistory.clear(historyId, msg.field)

            ReaderMsg.Delete -> undoableHistory.delete(historyId)

            else -> Unit
        }
    }

    private fun requestSummary(style: SummaryStyle?) {
        viewModelScope.launch {
            val current = settings.getSummarizationSettings()
            summaryScheduler.enqueue(historyId, style?.let { current.copy(style = it) } ?: current)
        }
    }

    private fun saveEdit(editor: TranscriptEditor) {
        viewModelScope.launch {
            // The draft is gone already, so leaving the screen must not stop the save.
            withContext(NonCancellable) {
                queueService.updateHistoryTranscript(historyId, editor.text.text.toString().trim())
            }
            dispatch(ReaderMsg.ShowMessage(R.string.history_transcript_updated))
        }
    }

    private fun saveToFile(field: HistoryContentField, destination: Uri) {
        viewModelScope.launch {
            val text = historyRepository.getContent(historyId, field)
            val saved = text.isNotBlank() && textTransfer.save(text, destination)
            dispatch(ReaderMsg.ShowMessage(if (saved) R.string.text_save_success else R.string.text_save_failed))
        }
    }
}

/** Combines the stored attempt with the user's request, which exists before the attempt and ends after it. */
internal fun summaryProgress(attempt: SummaryAttempt?, request: SummaryRequestState): SummaryProgress = when {
    attempt?.isRunning == true || request == SummaryRequestState.RUNNING -> SummaryProgress.Running

    request == SummaryRequestState.WAITING_FOR_NETWORK -> SummaryProgress.WaitingForNetwork

    attempt != null -> SummaryProgress.Failed(
        StoredMessages.decode(attempt.error) ?: UserMessage(R.string.provider_request_failed),
    )

    else -> SummaryProgress.Idle
}
