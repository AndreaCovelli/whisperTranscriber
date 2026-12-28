package com.andreacovelli.whispertranscriber

import com.andreacovelli.whispertranscriber.data.TranscriptionHistory
import com.andreacovelli.whispertranscriber.history.HistoryDateBucket
import com.andreacovelli.whispertranscriber.history.HistoryDateLabel
import com.andreacovelli.whispertranscriber.history.HistoryListRow
import com.andreacovelli.whispertranscriber.history.HistoryPreview
import com.andreacovelli.whispertranscriber.history.historyDateBucket
import com.andreacovelli.whispertranscriber.history.historyDateHeader
import com.andreacovelli.whispertranscriber.history.historyListItem
import com.andreacovelli.whispertranscriber.history.toPreview
import java.time.Clock
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HistoryDateGroupingTest {
    private val zoneId: ZoneId = ZoneId.of("Europe/Rome")

    @Test
    fun historyDateBucket_returnsToday_forItemsOnCurrentLocalDate() {
        val clock = fixedClock(month = 4, day = 15)
        val currentDate = LocalDate.now(clock.withZone(zoneId))

        val bucket =
            historyDateBucket(timestamp = millisAt(2026, 4, 15, 8, 30), currentDate = currentDate, zoneId = zoneId)

        assertEquals("day:2026-04-15", bucket.key)
        assertEquals(HistoryDateLabel.Today, bucket.label)
    }

    @Test
    fun historyDateBucket_returnsYesterday_forItemsOnPreviousLocalDate() {
        val clock = fixedClock(month = 4, day = 15)
        val currentDate = LocalDate.now(clock.withZone(zoneId))

        val bucket =
            historyDateBucket(timestamp = millisAt(2026, 4, 14, 23, 45), currentDate = currentDate, zoneId = zoneId)

        assertEquals("day:2026-04-14", bucket.key)
        assertEquals(HistoryDateLabel.Yesterday, bucket.label)
    }

    @Test
    fun historyDateBucket_returnsMonthBucket_forOlderItemsInSameMonth() {
        val clock = fixedClock(month = 4, day = 15)
        val currentDate = LocalDate.now(clock.withZone(zoneId))

        val bucket =
            historyDateBucket(timestamp = millisAt(2026, 4, 10, 9, 0), currentDate = currentDate, zoneId = zoneId)

        assertEquals("month:2026-04", bucket.key)
        assertEquals(HistoryDateLabel.Month(YearMonth.of(2026, 4)), bucket.label)
    }

    @Test
    fun historyDateHeader_returnsNull_whenAdjacentItemsShareTheSameBucket() {
        val clock = fixedClock(month = 4, day = 15)
        val currentDate = LocalDate.now(clock.withZone(zoneId))
        val beforeBucket =
            historyDateBucket(timestamp = millisAt(2026, 4, 15, 9, 0), currentDate = currentDate, zoneId = zoneId)
        val afterBucket =
            historyDateBucket(timestamp = millisAt(2026, 4, 15, 8, 0), currentDate = currentDate, zoneId = zoneId)

        val header = historyDateHeader(previousBucket = beforeBucket, currentBucket = afterBucket, firstItemId = 2)

        assertNull(header)
    }

    @Test
    fun historyDateHeader_returnsMonthHeader_whenMonthChanges() {
        val clock = fixedClock(month = 5, day = 3)
        val currentDate = LocalDate.now(clock.withZone(zoneId))
        val beforeBucket =
            historyDateBucket(timestamp = millisAt(2026, 4, 30, 18, 0), currentDate = currentDate, zoneId = zoneId)
        val afterBucket =
            historyDateBucket(timestamp = millisAt(2026, 3, 31, 21, 0), currentDate = currentDate, zoneId = zoneId)

        val header = historyDateHeader(previousBucket = beforeBucket, currentBucket = afterBucket, firstItemId = 2)

        assertEquals(
            HistoryListRow.Header(
                HistoryDateBucket(
                    key = "month:2026-03",
                    label = HistoryDateLabel.Month(YearMonth.of(2026, 3)),
                    zoneId = zoneId,
                ),
                firstItemId = 2,
            ),
            header,
        )
    }

    @Test
    fun buildHistoryListRows_addsOneHeaderPerBucket_forDescendingResults() {
        val clock = fixedClock(month = 4, day = 15)
        val currentDate = LocalDate.now(clock.withZone(zoneId))
        val rows = buildRowsForTest(
            items = listOf(
                historyItem(id = 1, year = 2026, month = 4, day = 15, hour = 9),
                historyItem(id = 2, year = 2026, month = 4, day = 15, hour = 7),
                historyItem(id = 3, year = 2026, month = 4, day = 14, hour = 20),
                historyItem(id = 4, year = 2026, month = 4, day = 10, hour = 12),
                historyItem(id = 5, year = 2026, month = 4, day = 2, hour = 8),
            ),
            currentDate = currentDate,
            zoneId = zoneId,
        )

        assertEquals(
            listOf(
                HistoryListRow.Header(HistoryDateBucket("day:2026-04-15", HistoryDateLabel.Today, zoneId), 1),
                historyListItem(historyItem(id = 1, year = 2026, month = 4, day = 15, hour = 9), currentDate, zoneId),
                historyListItem(historyItem(id = 2, year = 2026, month = 4, day = 15, hour = 7), currentDate, zoneId),
                HistoryListRow.Header(HistoryDateBucket("day:2026-04-14", HistoryDateLabel.Yesterday, zoneId), 3),
                historyListItem(historyItem(id = 3, year = 2026, month = 4, day = 14, hour = 20), currentDate, zoneId),
                HistoryListRow.Header(
                    HistoryDateBucket("month:2026-04", HistoryDateLabel.Month(YearMonth.of(2026, 4)), zoneId),
                    firstItemId = 4,
                ),
                historyListItem(historyItem(id = 4, year = 2026, month = 4, day = 10, hour = 12), currentDate, zoneId),
                historyListItem(historyItem(id = 5, year = 2026, month = 4, day = 2, hour = 8), currentDate, zoneId),
            ),
            rows,
        )
    }

    @Test
    fun historyDateBucket_usesProvidedZoneNearMidnight() {
        val losAngeles = ZoneId.of("America/Los_Angeles")
        val clock = Clock.fixed(
            ZonedDateTime.of(2026, 1, 1, 0, 15, 0, 0, losAngeles).toInstant(),
            losAngeles,
        )
        val currentDate = LocalDate.now(clock.withZone(losAngeles))

        val bucket = historyDateBucket(
            timestamp = millisAt(2025, 12, 31, 23, 45, losAngeles),
            currentDate = currentDate,
            zoneId = losAngeles,
        )

        assertEquals("day:2025-12-31", bucket.key)
        assertEquals(HistoryDateLabel.Yesterday, bucket.label)
    }

    private fun fixedClock(month: Int, day: Int): Clock = Clock.fixed(
        ZonedDateTime.of(2026, month, day, 10, 0, 0, 0, zoneId).toInstant(),
        zoneId,
    )

    private fun buildRowsForTest(
        items: List<HistoryPreview>,
        currentDate: LocalDate,
        zoneId: ZoneId,
    ): List<HistoryListRow> = buildList {
        var previousBucket: HistoryDateBucket? = null
        items.forEach { preview ->
            val item = historyListItem(preview, currentDate, zoneId)
            historyDateHeader(previousBucket, item.bucket, item.preview.id)?.let(::add)
            add(item)
            previousBucket = item.bucket
        }
    }

    private fun historyItem(id: Int, year: Int, month: Int, day: Int, hour: Int, minute: Int = 0) =
        TranscriptionHistory(
            id = id,
            text = "Transcript $id",
            language = "en",
            displayName = "item-$id.wav",
            timestamp = millisAt(year, month, day, hour, minute),
        ).toPreview(matcher = null)

    private fun millisAt(year: Int, month: Int, day: Int, hour: Int, minute: Int, zone: ZoneId = zoneId): Long =
        LocalDateTime.of(year, month, day, hour, minute)
            .atZone(zone)
            .toInstant()
            .toEpochMilli()
}
