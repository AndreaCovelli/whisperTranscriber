package com.andreacovelli.whispertranscriber.services

import com.andreacovelli.whispertranscriber.background.SummaryScheduler
import com.andreacovelli.whispertranscriber.data.ClearedContent
import com.andreacovelli.whispertranscriber.data.HistoryContentField
import com.andreacovelli.whispertranscriber.data.HistoryRepository
import com.andreacovelli.whispertranscriber.di.ApplicationScope
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** A deletion or clearing that the user can still take back. */
sealed interface UndoOffer {
    class Deletion(val historyId: Int) : UndoOffer

    class Clearing(val cleared: ClearedContent) : UndoOffer
}

/**
 * Deletes and clears saved transcripts so that the latest change can be undone. It outlives the screens: an offer
 * stays valid after navigation or rotation, and a started change always completes.
 */
@Singleton
class UndoableHistoryService @Inject constructor(
    private val historyRepository: HistoryRepository,
    private val queueService: TranscriptionQueueService,
    private val summaryScheduler: SummaryScheduler,
    @param:ApplicationScope private val applicationScope: CoroutineScope,
) {
    private val _offer = MutableStateFlow<UndoOffer?>(null)

    /** The change to offer an undo for. The screen answers with [undo] or [dismiss]. */
    val offer: StateFlow<UndoOffer?> = _offer.asStateFlow()

    private val _deletedIds = MutableStateFlow<Set<Int>>(emptySet())

    /** Items to hide: they are deleted once their undo offer ends. */
    val deletedIds: StateFlow<Set<Int>> = _deletedIds.asStateFlow()

    fun delete(historyId: Int) {
        _deletedIds.update { it + historyId }
        replaceOffer(UndoOffer.Deletion(historyId))
    }

    fun clear(historyId: Int, field: HistoryContentField) {
        applicationScope.launch {
            // A request waiting for the network would otherwise summarize the text once it is restored.
            summaryScheduler.cancel(historyId)
            val cleared = queueService.clearHistoryContent(historyId, field) ?: return@launch
            if (cleared.text.isNotBlank()) replaceOffer(UndoOffer.Clearing(cleared))
        }
    }

    fun undo(offer: UndoOffer) {
        if (!_offer.compareAndSet(offer, null)) return
        when (offer) {
            is UndoOffer.Deletion -> _deletedIds.update { it - offer.historyId }
            is UndoOffer.Clearing -> applicationScope.launch { queueService.restoreHistoryContent(offer.cleared) }
        }
    }

    fun dismiss(offer: UndoOffer) {
        if (_offer.compareAndSet(offer, null)) finish(offer)
    }

    /** Ends the current offer when no screen is left to answer it. */
    fun dismissCurrent() = replaceOffer(null)

    private fun replaceOffer(offer: UndoOffer?) {
        _offer.getAndUpdate { offer }?.let(::finish)
    }

    // The item stays hidden until its row is gone, so it does not flash back while it is being deleted.
    private fun finish(offer: UndoOffer) {
        if (offer !is UndoOffer.Deletion) return
        applicationScope.launch {
            try {
                queueService.cancelRemovedHistoryJobs(historyRepository.deleteById(offer.historyId))
            } finally {
                _deletedIds.update { it - offer.historyId }
            }
        }
    }
}
