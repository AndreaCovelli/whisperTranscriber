package com.andreacovelli.whispertranscriber.ui.history

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.paging.PagingData
import androidx.paging.cachedIn
import androidx.paging.filter
import androidx.paging.insertSeparators
import androidx.paging.map
import com.andreacovelli.whispertranscriber.R
import com.andreacovelli.whispertranscriber.data.HistoryContentField
import com.andreacovelli.whispertranscriber.data.HistoryRepository
import com.andreacovelli.whispertranscriber.di.IoDispatcher
import com.andreacovelli.whispertranscriber.history.HistoryDateSource
import com.andreacovelli.whispertranscriber.history.HistoryExportFormat
import com.andreacovelli.whispertranscriber.history.HistoryListRow
import com.andreacovelli.whispertranscriber.history.HistorySearchMatcher
import com.andreacovelli.whispertranscriber.history.historyDateHeader
import com.andreacovelli.whispertranscriber.history.historyListItem
import com.andreacovelli.whispertranscriber.history.toPreview
import com.andreacovelli.whispertranscriber.services.TranscriptionQueueService
import com.andreacovelli.whispertranscriber.services.UndoableHistoryService
import com.andreacovelli.whispertranscriber.ui.TextTransfer
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed interface HistoryUiEvent {
    data class LaunchExport(val format: HistoryExportFormat) : HistoryUiEvent

    data class Toast(@param:StringRes val messageId: Int) : HistoryUiEvent
}

@HiltViewModel
class HistoryViewModel @Inject constructor(
    @param:ApplicationContext private val appContext: Context,
    private val historyRepository: HistoryRepository,
    private val queueService: TranscriptionQueueService,
    private val textTransfer: TextTransfer,
    private val dateSource: HistoryDateSource,
    private val undoableHistory: UndoableHistoryService,
    @param:IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) : ViewModel() {
    suspend fun shareText(text: String, title: String, launch: (Intent) -> Unit): Boolean =
        textTransfer.share(text, title, launch)

    suspend fun loadText(historyId: Int, field: HistoryContentField): String =
        historyRepository.getContent(historyId, field)

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _uiEvents = Channel<HistoryUiEvent>()
    val uiEvents = _uiEvents.receiveAsFlow()

    fun prepareExport(format: HistoryExportFormat) {
        viewModelScope.launch {
            if (!historyRepository.hasHistory()) {
                _uiEvents.send(HistoryUiEvent.Toast(R.string.history_export_empty))
                return@launch
            }
            _uiEvents.send(HistoryUiEvent.LaunchExport(format))
        }
    }

    fun exportHistory(uri: Uri, format: HistoryExportFormat) {
        viewModelScope.launch {
            val result = runCatching {
                historyRepository.exportHistory(format, appContext.cacheDir) {
                    appContext.contentResolver.openOutputStream(uri)
                        ?: throw IOException("Failed to open export destination.")
                }
            }

            result.onSuccess {
                _uiEvents.send(HistoryUiEvent.Toast(R.string.history_export_success))
            }.onFailure {
                if (it is CancellationException) throw it
                _uiEvents.send(HistoryUiEvent.Toast(R.string.history_export_failed))
            }
        }
    }

    fun dispatch(msg: HistoryMsg) {
        when (msg) {
            is HistoryMsg.SetSearchQuery -> _searchQuery.value = msg.query
            is HistoryMsg.PrepareExport -> prepareExport(msg.format)
            is HistoryMsg.ExportHistory -> exportHistory(msg.uri, msg.format)
            is HistoryMsg.DeleteItem -> undoableHistory.delete(msg.historyId)
            HistoryMsg.DeleteAll -> deleteAllHistory()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
    internal val pagedHistoryItems: Flow<PagingData<HistoryListRow>> = _searchQuery
        .debounce(250)
        .distinctUntilChanged()
        .flatMapLatest { query ->
            val matcher = HistorySearchMatcher.of(query)
            historyRepository.getPagedHistory(query).map { pagingData ->
                pagingData.map { history -> withContext(ioDispatcher) { history.toPreview(matcher) } }
            }
        }
        .cachedIn(viewModelScope)
        .combine(
            combine(dateSource.changes, undoableHistory.deletedIds, ::Pair),
        ) { pagingData, (groupingContext, deletedIds) ->
            pagingData
                .filter { preview -> preview.id !in deletedIds }
                .map { preview ->
                    historyListItem(
                        preview = preview,
                        currentDate = groupingContext.currentDate,
                        zoneId = groupingContext.zoneId,
                    ) as HistoryListRow
                }
                .insertSeparators { before: HistoryListRow?, after: HistoryListRow? ->
                    val previousItem = before as? HistoryListRow.Item
                    val nextItem = after as? HistoryListRow.Item ?: return@insertSeparators null
                    historyDateHeader(
                        previousBucket = previousItem?.bucket,
                        currentBucket = nextItem.bucket,
                        firstItemId = nextItem.preview.id,
                    )
                }
        }
        .cachedIn(viewModelScope)

    fun deleteAllHistory() {
        viewModelScope.launch {
            queueService.cancelRemovedHistoryJobs(historyRepository.deleteAll())
        }
    }
}
