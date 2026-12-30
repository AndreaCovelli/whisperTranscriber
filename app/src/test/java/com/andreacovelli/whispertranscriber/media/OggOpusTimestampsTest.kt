package com.andreacovelli.whispertranscriber.media

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class OggOpusTimestampsTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun correct_stampsPagesWithTheEndOfTheirAudio() {
        val file = oggFile(startStamped)
        assertTrue(OggOpusTimestamps.areInvalid(file))

        OggOpusTimestamps.correct(file)

        assertArrayEquals(valid, file.readBytes())
        assertFalse(OggOpusTimestamps.areInvalid(file))
    }

    @Test
    fun correct_leavesAnIncompleteLastPageAsItIs() {
        val file = oggFile(startStamped.copyOf(LAST_PAGE + 100))

        OggOpusTimestamps.correct(file)

        assertArrayEquals(
            valid.copyOf(LAST_PAGE) + startStamped.copyOfRange(LAST_PAGE, LAST_PAGE + 100),
            file.readBytes(),
        )
    }

    @Test
    fun areInvalid_acceptsAnOnlyPageThatLeavesOutPadding() {
        val onlyPage = startStamped.copyOf(SECOND_AUDIO_PAGE).also { it[FIRST_AUDIO_PAGE + 5] = 4 }

        assertFalse(OggOpusTimestamps.areInvalid(oggFile(onlyPage)))
    }

    @Test
    fun areInvalid_ignoresOtherContent() {
        assertFalse(OggOpusTimestamps.areInvalid(oggFile(ByteArray(0))))
        assertFalse(OggOpusTimestamps.areInvalid(oggFile(ByteArray(100))))
    }

    private fun oggFile(content: ByteArray): File = folder.newFile().apply { writeBytes(content) }

    private companion object {
        const val FIRST_AUDIO_PAGE = 91
        const val SECOND_AUDIO_PAGE = 122
        const val LAST_PAGE = 157

        // Pages with one, two and one packets of 20 ms. The last packet fills more than one segment with zeros.
        val valid: ByteArray = Base64.getDecoder().decode(
            "T2dnUwACAAAAAAAAAAABAAAAAAAAAByf9dkBE09wdXNIZWFkAQE4AYC7AAAAAABPZ2dTAAAAAAAAAAAAAAEAAAABAAAA" +
                "h1hgGgEQT3B1c1RhZ3MAAAAAAAAAAE9nZ1MAAMADAAAAAAAAAQAAAAIAAADYOL1QAQP4//5PZ2dTAABACwAAAAAAAAEA" +
                "AAADAAAAnNUjZAIDA/j//vj//k9nZ1MAAAAPAAAAAAAAAQAAAAQAAACfGomEAv8D+0H9//4=",
        ) + ByteArray(253)

        // The same file with the timestamps that Android writes.
        val startStamped: ByteArray = valid.clone().also { bytes ->
            val ogg = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            listOf(FIRST_AUDIO_PAGE, SECOND_AUDIO_PAGE, LAST_PAGE).forEach { page ->
                ogg.putLong(page + 6, ogg.getLong(page + 6) - 960)
            }
        }
    }
}
