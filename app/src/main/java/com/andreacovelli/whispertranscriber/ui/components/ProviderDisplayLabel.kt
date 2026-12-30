package com.andreacovelli.whispertranscriber.ui.components

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.andreacovelli.whispertranscriber.R
import com.andreacovelli.whispertranscriber.settings.TranscriptionProvider

@Composable
fun providerDisplayLabel(provider: TranscriptionProvider, customModelName: String): String =
    configuredCustomModelLabel(provider, customModelName) ?: stringResource(
        if (provider == TranscriptionProvider.GEMINI_CUSTOM) {
            R.string.provider_custom_model_not_set
        } else {
            providerFamilyLabel(provider)
        },
    )

/** A configured custom model is labelled by its name; null means a resource label applies. */
internal fun configuredCustomModelLabel(provider: TranscriptionProvider, customModelName: String): String? =
    customModelName.takeIf { provider == TranscriptionProvider.GEMINI_CUSTOM && it.isNotBlank() }

@StringRes
fun providerFamilyLabel(provider: TranscriptionProvider): Int = when (provider) {
    TranscriptionProvider.MICROSOFT_MAI_TRANSCRIBE -> R.string.provider_label_microsoft
    TranscriptionProvider.GEMINI_FLASH_LITE -> R.string.provider_option_flash_lite
    TranscriptionProvider.GEMINI_FLASH -> R.string.provider_option_helium
    TranscriptionProvider.GEMINI_PRO -> R.string.provider_option_neon
    TranscriptionProvider.GEMINI_CUSTOM -> R.string.provider_label_gemini_custom
}

/** Labels a saved result by the model that made it, because the built-in choices used other model families before. */
@StringRes
fun providerFamilyLabel(provider: TranscriptionProvider?, modelName: String): Int = when (provider) {
    TranscriptionProvider.MICROSOFT_MAI_TRANSCRIBE, TranscriptionProvider.GEMINI_CUSTOM -> providerFamilyLabel(provider)
    else -> geminiFamilyLabel(modelName) ?: providerFamilyLabel(provider ?: TranscriptionProvider.GEMINI_CUSTOM)
}

@StringRes
private fun geminiFamilyLabel(modelName: String): Int? {
    val normalizedModelName = modelName.lowercase()
    return when {
        "flash-lite" in normalizedModelName -> R.string.provider_option_flash_lite
        "helium" in normalizedModelName -> R.string.provider_option_helium
        "neon" in normalizedModelName -> R.string.provider_option_neon
        "flash" in normalizedModelName -> R.string.provider_label_gemini_flash
        "pro" in normalizedModelName -> R.string.provider_label_gemini_pro
        else -> null
    }
}
