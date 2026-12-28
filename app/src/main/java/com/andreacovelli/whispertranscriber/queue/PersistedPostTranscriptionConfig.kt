package com.andreacovelli.whispertranscriber.queue

import com.andreacovelli.whispertranscriber.background.PostTranscriptionWorkSpec
import com.andreacovelli.whispertranscriber.data.TranscriptionJob
import com.andreacovelli.whispertranscriber.settings.SummarizationSettings
import com.andreacovelli.whispertranscriber.settings.TranscriptionProvider
import com.andreacovelli.whispertranscriber.summary.decodeSummaryStyle

data class PersistedPostTranscriptionConfig(
    val summarizeAfterTranscription: Boolean,
    val notifyResult: Boolean,
    val queuedSummarizerProviderName: String,
    val queuedSummarizerCustomModelName: String,
    val queuedSummaryStyle: String = "",
    val queuedSummaryCustomPrompt: String = "",
)

internal fun PostTranscriptionWorkSpec.toPersistedConfig(): PersistedPostTranscriptionConfig =
    PersistedPostTranscriptionConfig(
        summarizeAfterTranscription = summarizeAfterTranscription,
        notifyResult = notifyResult,
        queuedSummarizerProviderName = summarizationSettings.provider.name,
        queuedSummarizerCustomModelName = summarizationSettings.customModelName,
        queuedSummaryStyle = summarizationSettings.style.name,
        queuedSummaryCustomPrompt = summarizationSettings.customPrompt,
    )

internal fun PersistedPostTranscriptionConfig.toWorkSpecOrNull(): PostTranscriptionWorkSpec? {
    if (!summarizeAfterTranscription && !notifyResult) return null
    val provider = runCatching { TranscriptionProvider.valueOf(queuedSummarizerProviderName) }
        .getOrDefault(TranscriptionProvider.GEMINI_FLASH)
    return PostTranscriptionWorkSpec(
        summarizeAfterTranscription = summarizeAfterTranscription,
        notifyResult = notifyResult,
        summarizationSettings = SummarizationSettings(
            provider = provider,
            customModelName = queuedSummarizerCustomModelName,
            style = decodeSummaryStyle(queuedSummaryStyle),
            customPrompt = queuedSummaryCustomPrompt,
        ),
    )
}

internal fun TranscriptionJob.persistedPostTranscriptionConfig(): PersistedPostTranscriptionConfig =
    PersistedPostTranscriptionConfig(
        summarizeAfterTranscription = summarizeAfterTranscription,
        notifyResult = notifyResult,
        queuedSummarizerProviderName = queuedSummarizerProviderName,
        queuedSummarizerCustomModelName = queuedSummarizerCustomModelName,
        queuedSummaryStyle = queuedSummaryStyle,
        queuedSummaryCustomPrompt = queuedSummaryCustomPrompt,
    )

internal fun TranscriptionJob.postTranscriptionWorkSpec(): PostTranscriptionWorkSpec? =
    persistedPostTranscriptionConfig().toWorkSpecOrNull()
