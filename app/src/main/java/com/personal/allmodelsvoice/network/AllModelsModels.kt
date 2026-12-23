package com.personal.allmodelsvoice.network

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

object AllModelsDefaults {
    const val BASE_URL = "https://api.allmodels.io/oai"
    const val OFFICIAL_API_HOST = "api.allmodels.io"
    const val DASHBOARD_URL = "https://dash.allmodels.io"
    const val BILLING_URL = "https://dash.allmodels.io/billing"
    const val DEFAULT_MODEL = "deepseek/deepseek-v4.1-flash-abliterated"
    const val DEFAULT_REASONING_EFFORT = "none"
    const val DEFAULT_TEMPERATURE = 0.7f
    const val DEFAULT_MAX_CONTEXT_MESSAGES = 40
    const val DEFAULT_SPEECH_RATE = 1.05f
    const val DEFAULT_SPEECH_PITCH = 1.0f
    const val DEFAULT_PROVIDER_ORDER = "hopper,lyber,nodecode"

    const val DEFAULT_SYSTEM_PROMPT =
        "You are a concise, natural-sounding voice assistant. " +
            "Respond in clear spoken sentences suitable for text-to-speech. " +
            "Avoid markdown formatting, asterisks, bullet lists, or code blocks unless explicitly requested."
}

enum class RoutingPreset(val label: String, val description: String) {
    FAST_ZDR(
        label = "Fast ZDR",
        description = "Hopper -> Lyber -> Nodecode (~0.7s TTFT, Zero Data Retention)"
    ),
    NITRO_ZDR(
        label = "Nitro ZDR",
        description = "Auto-fastest healthy ZDR provider (:nitro)"
    ),
    CHEAPEST_ZDR(
        label = "Cheapest ZDR",
        description = "Refuseless first (lowest token cost, ~7s TTFT, ZDR)"
    ),
    CUSTOM(
        label = "Custom Order",
        description = "Use custom provider order list"
    );

    companion object {
        fun fromName(value: String?): RoutingPreset =
            entries.firstOrNull { it.name == value } ?: FAST_ZDR
    }
}

enum class ReasoningEffort(val apiValue: String, val label: String) {
    NONE("none", "None (Fastest)"),
    LOW("low", "Low"),
    HIGH("high", "High"),
    XHIGH("xhigh", "Extra High"),
    MAX("max", "Max");

    companion object {
        fun fromApiValue(value: String?): ReasoningEffort =
            entries.firstOrNull { it.apiValue == value } ?: NONE
    }
}

@Serializable
data class ApiMessage(
    val role: String,
    val content: String
)

@Serializable
data class ProviderPreference(
    val order: List<String>? = null,
    val zdr: Boolean = true,
    @SerialName("allow_fallbacks")
    val allowFallbacks: Boolean = true
)

@Serializable
data class ChatCompletionRequest(
    val model: String,
    val messages: List<ApiMessage>,
    val stream: Boolean = true,
    val temperature: Double? = null,
    @SerialName("max_tokens")
    val maxTokens: Int? = null,
    @SerialName("reasoning_effort")
    val reasoningEffort: String? = null,
    val provider: ProviderPreference? = null
)

@Serializable
data class ChatCompletionNonStreamResponse(
    val id: String? = null,
    val model: String? = null,
    val provider: String? = null
)

@Serializable
data class ChatStreamChunk(
    val id: String? = null,
    val model: String? = null,
    val provider: String? = null,
    val choices: List<StreamChoice> = emptyList()
)

@Serializable
data class StreamChoice(
    val index: Int = 0,
    val delta: StreamDelta? = null,
    @SerialName("finish_reason")
    val finishReason: String? = null
)

@Serializable
data class StreamDelta(
    val role: String? = null,
    val content: String? = null
)

@Serializable
data class ApiErrorEnvelope(
    val error: ApiErrorBody? = null
)

@Serializable
data class ApiErrorBody(
    val message: String? = null,
    val type: String? = null,
    val code: String? = null
)

@Serializable
data class CreditsResponse(
    val data: CreditsData? = null
)

@Serializable
data class CreditsData(
    @SerialName("total_credits")
    val totalCredits: Double = 0.0,
    @SerialName("total_usage")
    val totalUsage: Double = 0.0
) {
    val remainingUsd: Double
        get() = (totalCredits - totalUsage).coerceAtLeast(0.0)
}

@Serializable
data class AllModelsCatalogResponse(
    val data: List<CatalogModel> = emptyList()
)

@Serializable
data class CatalogModel(
    val id: String,
    val name: String? = null,
    val type: String? = null,
    val description: String? = null,
    @SerialName("context_length")
    val contextLength: Long? = null,
    val pricing: ModelPricing? = null,
    val abliterated: Boolean = false
) {
    val displayName: String
        get() = name?.takeIf { it.isNotBlank() } ?: id

    val inputPerMillionUsd: Double?
        get() = pricing?.prompt?.toDoubleOrNull()?.times(1_000_000.0)

    val outputPerMillionUsd: Double?
        get() = pricing?.completion?.toDoubleOrNull()?.times(1_000_000.0)
}

@Serializable
data class ModelPricing(
    val prompt: String? = null,
    val completion: String? = null
)

@Serializable
data class SpeechSynthesisRequest(
    val model: String,
    val voice: String,
    val input: String,
    @SerialName("response_format")
    val responseFormat: String = "mp3",
    val speed: Double? = null
)

@Serializable
data class AllModelsVoicesResponse(
    val voices: List<AllModelsVoiceEntry> = emptyList()
)

@Serializable
data class AllModelsVoiceEntry(
    val model: AllModelsVoiceModelRef? = null,
    val voice: AllModelsVoiceDetail? = null
)

@Serializable
data class AllModelsVoiceModelRef(
    val id: String = "",
    val name: String? = null
)

@Serializable
data class AllModelsVoiceDetail(
    val id: String = "",
    val name: String = "",
    val description: String? = null,
    @SerialName("preview_url")
    val previewUrl: String? = null,
    val labels: List<AllModelsVoiceLabel> = emptyList()
)

@Serializable
data class AllModelsVoiceLabel(
    val value: AllModelsVoiceLabelValue? = null
)

@Serializable
data class AllModelsVoiceLabelValue(
    val id: String = "",
    val name: String = ""
)

sealed class StreamEvent {
    data class Token(val text: String, val provider: String? = null) : StreamEvent()
    data class Completed(val provider: String? = null, val finishReason: String? = null) : StreamEvent()
}
