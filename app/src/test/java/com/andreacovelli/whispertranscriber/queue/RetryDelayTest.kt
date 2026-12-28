package com.andreacovelli.whispertranscriber.queue

import org.junit.Assert.assertEquals
import org.junit.Test

class RetryDelayTest {
    @Test
    fun retryDelay_doublesFromThirtySecondsToTwoMinutes() {
        assertEquals(listOf(30_000L, 60_000L, 120_000L, 120_000L), (1..4).map(::retryDelayMillis))
    }

    @Test
    fun retryDelay_forAFileRequeuedWithoutARetry_isTheFirstDelay() {
        assertEquals(30_000L, retryDelayMillis(0))
    }
}
