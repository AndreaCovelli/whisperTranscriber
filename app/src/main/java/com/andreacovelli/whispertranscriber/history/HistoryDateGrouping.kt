package com.andreacovelli.whispertranscriber.history

import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId

internal sealed interface HistoryDateLabel {
    data object Today : HistoryDateLabel

    data object Yesterday : HistoryDateLabel

    data class Month(val yearMonth: YearMonth) : HistoryDateLabel
}

internal data class HistoryDateBucket(val key: String, val label: HistoryDateLabel, val zoneId: ZoneId)

internal sealed interface HistoryListRow {
    val stableKey: String

    data class Header(val bucket: HistoryDateBucket, val firstItemId: Int) : HistoryListRow {
        override val stableKey: String = "header:${bucket.key}:$firstItemId"
    }

    data class Item(val preview: HistoryPreview, val bucket: HistoryDateBucket) : HistoryListRow {
        override val stableKey: String = "item:${preview.id}"
    }
}

internal fun historyDateBucket(timestamp: Long, currentDate: LocalDate, zoneId: ZoneId): HistoryDateBucket =
    when (val itemDate = java.time.Instant.ofEpochMilli(timestamp).atZone(zoneId).toLocalDate()) {
        currentDate -> HistoryDateBucket(
            key = "day:$itemDate",
            label = HistoryDateLabel.Today,
            zoneId = zoneId,
        )

        currentDate.minusDays(1) -> HistoryDateBucket(
            key = "day:$itemDate",
            label = HistoryDateLabel.Yesterday,
            zoneId = zoneId,
        )

        else -> {
            val yearMonth = YearMonth.from(itemDate)
            HistoryDateBucket(
                key = "month:$yearMonth",
                label = HistoryDateLabel.Month(yearMonth),
                zoneId = zoneId,
            )
        }
    }

internal fun historyDateHeader(
    previousBucket: HistoryDateBucket?,
    currentBucket: HistoryDateBucket,
    firstItemId: Int,
): HistoryListRow.Header? = if (previousBucket?.key ==
    currentBucket.key
) {
    null
} else {
    HistoryListRow.Header(currentBucket, firstItemId)
}

internal fun historyListItem(preview: HistoryPreview, currentDate: LocalDate, zoneId: ZoneId): HistoryListRow.Item =
    HistoryListRow.Item(
        preview = preview,
        bucket = historyDateBucket(preview.timestamp, currentDate, zoneId),
    )
