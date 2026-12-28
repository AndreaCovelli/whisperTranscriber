package com.andreacovelli.whispertranscriber.ui.reader

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.andreacovelli.whispertranscriber.R

@Composable
internal fun FindBar(find: ReaderFind, dispatch: (ReaderMsg) -> Unit) {
    val query = rememberTextFieldState(find.request.query)
    val currentDispatch by rememberUpdatedState(dispatch)
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(query) {
        snapshotFlow { query.text.toString() }.collect { currentDispatch(ReaderMsg.SetFindQuery(it)) }
    }
    // A search result opens at its match; the keyboard would cover it.
    LaunchedEffect(Unit) { if (!find.request.fromHistorySearch) focusRequester.requestFocus() }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 4.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        OutlinedTextField(
            state = query,
            placeholder = { Text(stringResource(R.string.reader_find)) },
            lineLimits = TextFieldLineLimits.SingleLine,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            onKeyboardAction = { currentDispatch(ReaderMsg.FindNext) },
            trailingIcon = matchPosition(find)?.let { position ->
                {
                    Text(
                        position,
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier
                            .padding(horizontal = 12.dp)
                            .semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
            },
            modifier = Modifier
                .weight(1f)
                .focusRequester(focusRequester),
        )
        val hasMatches = find.current != null
        IconButton(onClick = { dispatch(ReaderMsg.FindPrevious) }, enabled = hasMatches) {
            Icon(painterResource(R.drawable.ic_keyboard_arrow_up), stringResource(R.string.reader_find_previous))
        }
        IconButton(onClick = { dispatch(ReaderMsg.FindNext) }, enabled = hasMatches) {
            Icon(painterResource(R.drawable.ic_keyboard_arrow_down), stringResource(R.string.reader_find_next))
        }
        IconButton(onClick = { dispatch(ReaderMsg.CloseFind) }) {
            Icon(painterResource(R.drawable.ic_close), stringResource(R.string.reader_find_close))
        }
    }
}

@Composable
private fun matchPosition(find: ReaderFind): String? {
    val matches = find.matches ?: return null
    if (find.request.query.isBlank()) return null
    return if (find.current == null) {
        stringResource(R.string.reader_find_no_matches)
    } else {
        stringResource(R.string.reader_find_position, find.current + 1, matches.size)
    }
}
