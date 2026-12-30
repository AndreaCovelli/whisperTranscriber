package com.andreacovelli.whispertranscriber.media

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.container.OpusUtil
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel

/**
 * Corrects the timestamps of Ogg-Opus files written by Android, which MediaRecorder's recordings are. Android stamps
 * a page with the time that the Opus encoder gives its last packet. On some devices that is the start of the packet
 * instead of the end, which RFC 7845 makes invalid and Microsoft rejects.
 */
internal object OggOpusTimestamps {
    fun areInvalid(file: File): Boolean = RandomAccessFile(file, "r").use { ogg ->
        val firstPage = audioPages(ogg.channel.map(FileChannel.MapMode.READ_ONLY, 0, ogg.length())).firstOrNull()
        // Only the last page may end before its audio does, to leave out padding.
        firstPage != null && !firstPage.isLast && firstPage.timestamp < firstPage.audioEnd
    }

    /** Stamps every audio page of [file] with the end of its audio. The audio itself does not change. */
    fun correct(file: File) = RandomAccessFile(file, "rw").use { ogg ->
        audioPages(ogg.channel.map(FileChannel.MapMode.READ_WRITE, 0, ogg.length())).forEach { page ->
            page.timestamp = page.audioEnd
        }
    }

    /** The complete pages of [ogg] on which an audio packet ends. */
    @OptIn(UnstableApi::class)
    private fun audioPages(ogg: ByteBuffer): Sequence<AudioPage> = sequence {
        var pageStart = 0
        var headersLeft = HEADER_PACKETS
        var packetSamples: Int? = null
        var audioEnd = 0L
        while (true) {
            val page = pageAt(ogg, pageStart) ?: break
            val segmentCount = page.segmentCount()
            var segmentStart = PAGE_HEADER_BYTES + segmentCount
            var endsAudioPacket = false
            for (index in 0 until segmentCount) {
                val segmentSize = page.unsignedByte(PAGE_HEADER_BYTES + index)
                val samples = packetSamples ?: when {
                    headersLeft > 0 || segmentSize == 0 -> 0
                    else -> OpusUtil.parsePacketAudioSampleCount(page.section(segmentStart, segmentSize))
                }
                segmentStart += segmentSize
                // A full segment means that the packet continues in the next one.
                packetSamples = samples.takeIf { segmentSize == MAX_SEGMENT_BYTES }
                if (packetSamples == null) {
                    if (headersLeft > 0) headersLeft-- else endsAudioPacket = true
                    audioEnd += samples
                }
            }
            if (endsAudioPacket) yield(AudioPage(page, audioEnd))
            pageStart += page.capacity()
        }
    }

    private fun pageAt(ogg: ByteBuffer, start: Int): ByteBuffer? {
        val rest = ogg.section(start, ogg.capacity() - start)
        if (rest.capacity() < PAGE_HEADER_BYTES || rest.getInt(0) != CAPTURE_PATTERN) return null
        val headerSize = PAGE_HEADER_BYTES + rest.segmentCount()
        if (rest.capacity() < headerSize) return null
        val pageSize = headerSize + (PAGE_HEADER_BYTES until headerSize).sumOf { rest.unsignedByte(it) }
        return if (rest.capacity() < pageSize) null else rest.section(0, pageSize).order(ByteOrder.LITTLE_ENDIAN)
    }

    /** A [page] whose audio ends [audioEnd] samples into the stream. */
    private class AudioPage(private val page: ByteBuffer, val audioEnd: Long) {
        val isLast: Boolean get() = page.unsignedByte(FLAGS_OFFSET) and LAST_PAGE_FLAG != 0

        var timestamp: Long
            get() = page.getLong(TIMESTAMP_OFFSET)

            @OptIn(UnstableApi::class)
            set(value) {
                page.putLong(TIMESTAMP_OFFSET, value)
                // The checksum covers the whole page, with zeros in its own place.
                page.putInt(CHECKSUM_OFFSET, 0)
                val bytes = ByteArray(page.capacity()).also { page.duplicate().get(it) }
                page.putInt(CHECKSUM_OFFSET, Util.crc32(bytes, 0, bytes.size, 0))
            }
    }

    private const val CAPTURE_PATTERN = 0x4F676753 // "OggS"
    private const val FLAGS_OFFSET = 5
    private const val LAST_PAGE_FLAG = 4
    private const val TIMESTAMP_OFFSET = 6
    private const val CHECKSUM_OFFSET = 22
    private const val SEGMENT_COUNT_OFFSET = 26
    private const val PAGE_HEADER_BYTES = 27
    private const val MAX_SEGMENT_BYTES = 255

    // OpusHead and OpusTags come before the audio.
    private const val HEADER_PACKETS = 2

    // On Android 14, slice(index, length) returns the wrong bytes when called on a slice.
    private fun ByteBuffer.section(start: Int, size: Int): ByteBuffer =
        duplicate().apply { limit(start + size).position(start) }.slice()

    private fun ByteBuffer.segmentCount(): Int = unsignedByte(SEGMENT_COUNT_OFFSET)

    private fun ByteBuffer.unsignedByte(index: Int): Int = get(index).toUByte().toInt()
}
