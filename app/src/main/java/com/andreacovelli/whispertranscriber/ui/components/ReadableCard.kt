package com.andreacovelli.whispertranscriber.ui.components

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics

/** A list card that opens its text in the reader; [selected] marks the one shown beside the list. */
@Composable
internal fun ReadableCard(
    onOpen: (() -> Unit)?,
    selected: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = if (selected) {
        CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.secondaryContainer,
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        )
    } else {
        CardDefaults.cardColors()
    }
    if (onOpen == null) {
        Card(modifier = modifier, colors = colors, content = content)
    } else {
        Card(
            onClick = onOpen,
            modifier = modifier.semantics { if (selected) this.selected = true },
            colors = colors,
            content = content,
        )
    }
}
