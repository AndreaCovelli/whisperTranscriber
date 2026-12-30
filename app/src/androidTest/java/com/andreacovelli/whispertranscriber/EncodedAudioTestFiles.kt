package com.andreacovelli.whispertranscriber

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin

/** A 440 Hz tone whose amplitude steps to the next value of [amplitudes] every second. */
internal fun generateSteppedSine(sampleRate: Int, channelCount: Int, amplitudes: DoubleArray): ByteArray {
    val frameCount = sampleRate * amplitudes.size
    val buffer = ByteBuffer.allocate(frameCount * channelCount * 2).order(ByteOrder.LITTLE_ENDIAN)
    for (frame in 0 until frameCount) {
        val amplitude = amplitudes[frame / sampleRate]
        val sample = (sin(2.0 * PI * 440.0 * frame / sampleRate) * amplitude * Short.MAX_VALUE).toInt().toShort()
        repeat(channelCount) { buffer.putShort(sample) }
    }
    return buffer.array()
}

/**
 * Writes [pcm16] in the given format. [packetDurationUs] stamps each packet with its start; without it, packets keep
 * the encoder's timestamps, which are the start or the end of the packet depending on the device.
 */
internal fun writeEncodedAudio(
    file: File,
    pcm16: ByteArray,
    mimeType: String,
    muxerFormat: Int,
    sampleRate: Int,
    channelCount: Int,
    packetDurationUs: Long? = null,
) {
    val muxer = MediaMuxer(file.absolutePath, muxerFormat)
    var trackIndex = -1
    var packetIndex = 0
    val bufferInfo = MediaCodec.BufferInfo()
    try {
        encodeAudio(
            pcm16 = pcm16,
            mimeType = mimeType,
            sampleRate = sampleRate,
            channelCount = channelCount,
            onOutputFormat = { format ->
                trackIndex = muxer.addTrack(format)
                muxer.start()
            },
            onAccessUnit = { accessUnit, presentationTimeUs ->
                val timeUs = packetDurationUs?.let { it * packetIndex++ } ?: presentationTimeUs
                bufferInfo.set(0, accessUnit.size, timeUs, 0)
                muxer.writeSampleData(trackIndex, ByteBuffer.wrap(accessUnit), bufferInfo)
            },
        )
    } finally {
        if (trackIndex >= 0) {
            runCatching { muxer.stop() }
        }
        runCatching { muxer.release() }
    }
}

internal fun encodeAudio(
    pcm16: ByteArray,
    mimeType: String,
    sampleRate: Int,
    channelCount: Int,
    onOutputFormat: (MediaFormat) -> Unit,
    onAccessUnit: (accessUnit: ByteArray, presentationTimeUs: Long) -> Unit,
) {
    val format = MediaFormat.createAudioFormat(mimeType, sampleRate, channelCount).apply {
        if (mimeType == MediaFormat.MIMETYPE_AUDIO_AAC) {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
        }
        val bitRate = when (mimeType) {
            MediaFormat.MIMETYPE_AUDIO_AAC -> 128_000
            MediaFormat.MIMETYPE_AUDIO_AMR_NB -> 12_200
            else -> 64_000
        }
        setInteger(MediaFormat.KEY_BIT_RATE, bitRate)
        setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16_384)
    }
    val encoder = MediaCodec.createEncoderByType(mimeType)
    val bytesPerFrame = channelCount * 2
    try {
        encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        encoder.start()

        val bufferInfo = MediaCodec.BufferInfo()
        var inputOffset = 0
        var inputDone = false
        var encoderDone = false

        while (!encoderDone) {
            if (!inputDone) {
                val inputIndex = encoder.dequeueInputBuffer(10_000)
                if (inputIndex >= 0) {
                    val inputBuffer = requireNotNull(encoder.getInputBuffer(inputIndex))
                    inputBuffer.clear()
                    val remaining = pcm16.size - inputOffset
                    if (remaining > 0) {
                        val chunkSize = minOf(inputBuffer.capacity(), remaining)
                        inputBuffer.put(pcm16, inputOffset, chunkSize)
                        val presentationTimeUs =
                            ((inputOffset / bytesPerFrame).toLong() * 1_000_000L) / sampleRate.toLong()
                        encoder.queueInputBuffer(inputIndex, 0, chunkSize, presentationTimeUs, 0)
                        inputOffset += chunkSize
                    } else {
                        val endPresentationTimeUs =
                            ((pcm16.size / bytesPerFrame).toLong() * 1_000_000L) / sampleRate.toLong()
                        encoder.queueInputBuffer(
                            inputIndex,
                            0,
                            0,
                            endPresentationTimeUs,
                            MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                        )
                        inputDone = true
                    }
                }
            }

            when (val outputIndex = encoder.dequeueOutputBuffer(bufferInfo, 10_000)) {
                MediaCodec.INFO_TRY_AGAIN_LATER -> Unit

                MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> onOutputFormat(encoder.outputFormat)

                else -> {
                    if (outputIndex >= 0) {
                        val outputBuffer = requireNotNull(encoder.getOutputBuffer(outputIndex))
                        if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                            bufferInfo.size = 0
                        }
                        if (bufferInfo.size > 0) {
                            outputBuffer.position(bufferInfo.offset)
                            outputBuffer.limit(bufferInfo.offset + bufferInfo.size)
                            val accessUnit = ByteArray(bufferInfo.size).also(outputBuffer::get)
                            onAccessUnit(accessUnit, bufferInfo.presentationTimeUs)
                        }
                        encoder.releaseOutputBuffer(outputIndex, false)
                        if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            encoderDone = true
                        }
                    }
                }
            }
        }
    } finally {
        runCatching { encoder.stop() }
        runCatching { encoder.release() }
    }
}
