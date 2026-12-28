package com.andreacovelli.whispertranscriber.ui.reader

import androidx.lifecycle.ViewModel
import com.andreacovelli.whispertranscriber.services.UndoOffer
import com.andreacovelli.whispertranscriber.services.UndoableHistoryService
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.StateFlow

/** Offers to undo the latest deletion or clearing on every screen, until the activity is finished. */
@HiltViewModel
class HistoryUndoViewModel @Inject constructor(private val undoableHistory: UndoableHistoryService) : ViewModel() {
    val offer: StateFlow<UndoOffer?> = undoableHistory.offer

    fun undo(offer: UndoOffer) = undoableHistory.undo(offer)

    fun dismiss(offer: UndoOffer) = undoableHistory.dismiss(offer)

    override fun onCleared() = undoableHistory.dismissCurrent()
}
