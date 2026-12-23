package com.personal.allmodelsvoice.voice

import com.personal.allmodelsvoice.network.AllModelsVoiceEntry

data class CloudVoiceSpec(
    val modelId: String,
    val voiceId: String
)

object CloudVoiceCatalog {
    const val CLOUD_VOICE_PREFIX = "allmodels:"
    const val FISH_S3_PRO_MODEL_ID = "fish/s3-pro"
    const val DEFAULT_FISH_VOICE_ID = "9a9cf47702da476aa4629e2506d4a857" // Hannah (Female, Conversation specialist)
    const val DEFAULT_FISH_VOICE_KEY = "$CLOUD_VOICE_PREFIX$FISH_S3_PRO_MODEL_ID:$DEFAULT_FISH_VOICE_ID"

    fun encodeVoiceKey(modelId: String, voiceId: String): String =
        "$CLOUD_VOICE_PREFIX${modelId.trim()}:${voiceId.trim()}"

    fun isCloudVoice(voiceKey: String): Boolean =
        parseVoiceKey(voiceKey) != null

    fun parseVoiceKey(voiceKey: String): CloudVoiceSpec? {
        val trimmed = voiceKey.trim()
        if (!trimmed.startsWith(CLOUD_VOICE_PREFIX)) return null
        val rest = trimmed.removePrefix(CLOUD_VOICE_PREFIX)
        val sep = rest.lastIndexOf(':')
        if (sep <= 0 || sep >= rest.lastIndex) return null
        val modelId = rest.substring(0, sep).trim()
        val voiceId = rest.substring(sep + 1).trim()
        if (modelId.isEmpty() || voiceId.isEmpty()) return null
        return CloudVoiceSpec(modelId = modelId, voiceId = voiceId)
    }

    /**
     * Verified official English voices for fish/s3-pro from api.allmodels.io/v1/voices.
     * Ordered with expressive female conversational voices first (Hannah #1), then male voices.
     */
    fun builtInFishS3ProVoices(): List<TtsVoiceOption> = listOf(
        fishOption(
            voiceId = "9a9cf47702da476aa4629e2506d4a857",
            displayName = "Hannah",
            genderTag = "Female",
            summary = "Conversation specialist • Clear, Confident",
            previewUrl = "https://platform.r2.fish.audio/task/08d658835feb427db808e37060b78eb0.mp3"
        ),
        fishOption(
            voiceId = "933563129e564b19a115bedd57b7406a",
            displayName = "Sarah",
            genderTag = "Female",
            summary = "Engaged speaker • Conversational, Gentle",
            previewUrl = "https://platform.r2.fish.audio/task/4e204945670c460c86fdab57512cb308.mp3"
        ),
        fishOption(
            voiceId = "e3cd384158934cc9a01029cd7d278634",
            displayName = "Laura",
            genderTag = "Female",
            summary = "Confident narrator • Calm, Conversational",
            previewUrl = "https://platform.r2.fish.audio/task/e821bef995344d519caa1c93d808db23.mp3"
        ),
        fishOption(
            voiceId = "b347db033a6549378b48d00acb0d06cd",
            displayName = "Selene",
            genderTag = "Female",
            summary = "Meditative voice • Calm, Breathy, Gentle",
            previewUrl = "https://platform.r2.fish.audio/task/fcf629b4a0b343558f461338ba1b9da4.mp3"
        ),
        fishOption(
            voiceId = "536d3a5e000945adb7038665781a4aca",
            displayName = "Ethan",
            genderTag = "Male",
            summary = "Curious explainer • Calm, Clear",
            previewUrl = "https://platform.r2.fish.audio/task/bdd677ed767744fc91f166468786264b.mp3"
        ),
        fishOption(
            voiceId = "79d0bd3e4e5444b18f7b6d89b5927bf1",
            displayName = "Jordan",
            genderTag = "Male",
            summary = "Motivational speaker • Calm, Confident",
            previewUrl = "https://platform.r2.fish.audio/task/edecbc0bdd4c46c39eda8520a0f729ef.mp3"
        ),
        fishOption(
            voiceId = "bf322df2096a46f18c579d0baa36f41d",
            displayName = "Adrian",
            genderTag = "Male",
            summary = "Steady narrator • Deep, Dramatic",
            previewUrl = "https://platform.r2.fish.audio/task/d730b09f4a484316a77ecc86137e85fb.mp3"
        )
    )

    fun fromApiEntries(entries: List<AllModelsVoiceEntry>): List<TtsVoiceOption> {
        val mapped = entries.mapNotNull { entry ->
            val v = entry.voice ?: return@mapNotNull null
            val voiceId = v.id.trim()
            val voiceName = v.name.trim()
            if (voiceId.isEmpty() || voiceName.isEmpty()) return@mapNotNull null
            val modelId = entry.model?.id?.trim()?.ifEmpty { FISH_S3_PRO_MODEL_ID } ?: FISH_S3_PRO_MODEL_ID
            val labelNames = v.labels.mapNotNull { it.value?.name?.trim()?.takeIf { n -> n.isNotEmpty() } }
            val isFemale = labelNames.any { it.equals("Female", ignoreCase = true) }
            val isMale = labelNames.any { it.equals("Male", ignoreCase = true) }
            val genderTag = when {
                isFemale -> "Female"
                isMale -> "Male"
                else -> "Expressive"
            }
            val desc = v.description?.trim()?.removeSuffix(".")?.takeIf { it.isNotEmpty() }
            val highlights = labelNames
                .filterNot { it.equals("Female", ignoreCase = true) || it.equals("Male", ignoreCase = true) }
                .take(2)
                .joinToString(", ")
            val summary = listOfNotNull(desc, highlights.takeIf { it.isNotEmpty() }).joinToString(" • ")

            fishOption(
                voiceId = voiceId,
                displayName = voiceName,
                genderTag = genderTag,
                summary = summary.ifEmpty { "Official AllModels Expressive Voice" },
                previewUrl = v.previewUrl?.trim()?.takeIf { it.isNotEmpty() },
                modelId = modelId
            )
        }
        if (mapped.isEmpty()) return builtInFishS3ProVoices()

        // Keep Hannah first, followed by other Female voices, then Male/other voices
        return mapped.sortedWith(
            compareByDescending<TtsVoiceOption> { it.cloudVoiceId == DEFAULT_FISH_VOICE_ID }
                .thenByDescending { it.displayLabel.contains("Female", ignoreCase = true) }
                .thenBy { it.displayLabel }
        )
    }

    fun formatSettingsSubtitle(voiceKey: String, availableVoices: List<TtsVoiceOption>, activeEngine: String): String {
        if (voiceKey.isBlank()) {
            return "System default ($activeEngine) • Free on-device"
        }
        val matched = availableVoices.firstOrNull { it.name == voiceKey }
        if (matched != null) {
            return matched.displayLabel
        }
        val parsed = parseVoiceKey(voiceKey)
        if (parsed != null) {
            val builtIn = builtInFishS3ProVoices().firstOrNull { it.name == voiceKey }
            return builtIn?.displayLabel ?: "${parsed.modelId} • ${parsed.voiceId.take(8)}"
        }
        return voiceKey
    }

    private fun fishOption(
        voiceId: String,
        displayName: String,
        genderTag: String,
        summary: String,
        previewUrl: String?,
        modelId: String = FISH_S3_PRO_MODEL_ID
    ): TtsVoiceOption = TtsVoiceOption(
        name = encodeVoiceKey(modelId, voiceId),
        displayLabel = "Fish S3-Pro • $displayName ($genderTag)",
        localeTag = "en-US",
        isOffline = false,
        quality = 1000,
        isCloud = true,
        cloudModelId = modelId,
        cloudVoiceId = voiceId,
        subtitle = "$summary • $modelId (~\$0.32/hr)",
        previewUrl = previewUrl
    )
}
