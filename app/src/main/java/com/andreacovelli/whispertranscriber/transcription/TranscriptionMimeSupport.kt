package com.andreacovelli.whispertranscriber.transcription

internal object TranscriptionMimeSupport {
    private val wavMimeTypes = setOf(
        "audio/wav",
        "audio/x-wav",
        "audio/wave",
    )

    val geminiNativeUploadMimeTypes = wavMimeTypes + setOf(
        "audio/mp3",
        "audio/mpeg",
        "audio/aiff",
        "audio/x-aiff",
        "audio/aac",
        "audio/ogg",
        "audio/vorbis",
        "audio/flac",
        "audio/x-flac",
    )

    val microsoftSpeechNativeUploadMimeTypes = setOf(
        "audio/mp3",
        "audio/mpeg",
        "audio/flac",
        "audio/x-flac",
    ) + wavMimeTypes

    val microsoftSpeechWavReencodeMimeTypes = wavMimeTypes

    /** The type Ogg files with Opus audio are uploaded to Microsoft under. */
    const val MICROSOFT_SPEECH_OGG_OPUS_MIME_TYPE = "audio/ogg"

    /** Leading bytes needed to recognize a container, and the codec of an Ogg stream. */
    const val CONTAINER_SIGNATURE_BYTES = 36

    private const val OGG_SEGMENT_COUNT_OFFSET = 26
    private const val OGG_SEGMENT_TABLE_OFFSET = 27

    private val flacMimeTypes = setOf("audio/flac", "audio/x-flac")
    private val oggMimeTypes = setOf("audio/ogg", "audio/vorbis", "audio/opus")
    private val aiffMimeTypes = setOf("audio/aiff", "audio/x-aiff")
    private val mp4MimeTypes = setOf("audio/mp4", "audio/x-m4a", "audio/m4a", "audio/3gpp", "video/mp4")

    /**
     * Returns the type to treat the audio as. Providers can mislabel files (Google Drive reports some M4A
     * recordings as audio/mpeg), and an upload under the wrong type is rejected, so a container recognized
     * from [header] replaces a [declaredMimeType] that names a different container. MP3 and ADTS AAC have no
     * unambiguous signature and keep the declared type.
     */
    fun resolveUploadMimeType(declaredMimeType: String?, header: ByteArray): String? {
        val detected = detectContainerMimeTypes(header) ?: return declaredMimeType
        return if (declaredMimeType in detected) declaredMimeType else detected.first()
    }

    /**
     * Returns the type to upload the audio under without converting it, or null when the provider needs a
     * conversion. Microsoft accepts Ogg only with Opus audio, which the Ogg MIME types do not tell apart from
     * Vorbis, so that decision reads [header].
     */
    fun nativeUploadMimeType(mimeType: String?, header: ByteArray, usingMicrosoftSpeech: Boolean): String? = when {
        !usingMicrosoftSpeech -> mimeType?.takeIf { it in geminiNativeUploadMimeTypes }
        isOggOpus(header) -> MICROSOFT_SPEECH_OGG_OPUS_MIME_TYPE
        mimeType in microsoftSpeechWavReencodeMimeTypes -> null
        else -> mimeType?.takeIf { it in microsoftSpeechNativeUploadMimeTypes }
    }

    /** The first Ogg page holds only the codec's identification packet, right after the segment table. */
    private fun isOggOpus(header: ByteArray): Boolean {
        if (!header.hasAsciiAt(0, "OggS") || header.size <= OGG_SEGMENT_COUNT_OFFSET) return false
        val segmentCount = header[OGG_SEGMENT_COUNT_OFFSET].toInt() and 0xFF
        return header.hasAsciiAt(OGG_SEGMENT_TABLE_OFFSET + segmentCount, "OpusHead")
    }

    private fun detectContainerMimeTypes(header: ByteArray): Set<String>? = when {
        header.hasAsciiAt(0, "RIFF") && header.hasAsciiAt(8, "WAVE") -> wavMimeTypes

        header.hasAsciiAt(0, "fLaC") -> flacMimeTypes

        header.hasAsciiAt(0, "OggS") -> oggMimeTypes

        header.hasAsciiAt(0, "FORM") && (header.hasAsciiAt(8, "AIFF") || header.hasAsciiAt(8, "AIFC")) ->
            aiffMimeTypes

        header.hasAsciiAt(4, "ftyp") -> mp4MimeTypes

        else -> null
    }

    private fun ByteArray.hasAsciiAt(offset: Int, text: String): Boolean =
        size >= offset + text.length && text.indices.all { index -> this[offset + index] == text[index].code.toByte() }
}
