package com.personal.allmodelsvoice.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit

data class ChatRequestConfig(
    val model: String = AllModelsDefaults.DEFAULT_MODEL,
    val systemPrompt: String = AllModelsDefaults.DEFAULT_SYSTEM_PROMPT,
    val routingPreset: RoutingPreset = RoutingPreset.FAST_ZDR,
    val customProviderOrder: String = AllModelsDefaults.DEFAULT_PROVIDER_ORDER,
    val zdrOnly: Boolean = true,
    val allowFallbacks: Boolean = true,
    val reasoningEffort: String = AllModelsDefaults.DEFAULT_REASONING_EFFORT,
    val temperature: Float = AllModelsDefaults.DEFAULT_TEMPERATURE,
    val maxContextMessages: Int = AllModelsDefaults.DEFAULT_MAX_CONTEXT_MESSAGES
)

class AllModelsApiException(
    val statusCode: Int,
    override val message: String
) : IOException(message)

class AllModelsClient(
    private val baseUrl: String = AllModelsDefaults.BASE_URL,
    private val okHttpClient: OkHttpClient = defaultOkHttpClient()
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    fun buildRequest(
        config: ChatRequestConfig,
        history: List<ApiMessage>
    ): ChatCompletionRequest {
        val trimmedHistory = if (config.maxContextMessages > 0 && history.size > config.maxContextMessages) {
            history.takeLast(config.maxContextMessages)
        } else {
            history
        }

        val messages = buildList {
            if (config.systemPrompt.isNotBlank()) {
                add(ApiMessage(role = "system", content = config.systemPrompt.trim()))
            }
            addAll(trimmedHistory)
        }

        val cleanModel = config.model.trim().ifEmpty { AllModelsDefaults.DEFAULT_MODEL }
        val resolvedModel = when (config.routingPreset) {
            RoutingPreset.NITRO_ZDR -> {
                if (cleanModel.endsWith(":nitro") || cleanModel.endsWith(":floor")) cleanModel
                else "$cleanModel:nitro"
            }
            else -> cleanModel
        }

        val providerOrder: List<String>? = when (config.routingPreset) {
            RoutingPreset.FAST_ZDR -> listOf("hopper", "lyber", "nodecode")
            RoutingPreset.NITRO_ZDR -> null
            RoutingPreset.CHEAPEST_ZDR -> listOf("refuseless")
            RoutingPreset.CUSTOM -> config.customProviderOrder
                .split(",")
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .ifEmpty { null }
        }

        val providerPreference = ProviderPreference(
            order = providerOrder,
            zdr = config.zdrOnly,
            allowFallbacks = config.allowFallbacks
        )

        return ChatCompletionRequest(
            model = resolvedModel,
            messages = messages,
            stream = true,
            temperature = config.temperature.toDouble(),
            reasoningEffort = config.reasoningEffort.trim().ifEmpty { null },
            provider = providerPreference
        )
    }

    fun streamChatCompletion(
        apiKey: String,
        config: ChatRequestConfig,
        history: List<ApiMessage>
    ): Flow<StreamEvent> = callbackFlow {
        if (apiKey.isBlank()) {
            close(AllModelsApiException(401, "Missing AllModels API key. Add it in Global Settings."))
            return@callbackFlow
        }

        val payload = buildRequest(config, history)
        val payloadJson = json.encodeToString(payload)
        val request = Request.Builder()
            .url("${baseUrl.trimEnd('/')}/chat/completions")
            .header("Authorization", "Bearer ${apiKey.trim()}")
            .header("Content-Type", "application/json")
            .header("Accept", "text/event-stream")
            .post(payloadJson.toRequestBody(JSON_MEDIA_TYPE))
            .build()

        val call = okHttpClient.newCall(request)
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (!call.isCanceled()) {
                    close(e)
                }
            }

            override fun onResponse(call: Call, response: Response) {
                response.use { resp ->
                    if (!resp.isSuccessful) {
                        val errorBody = runCatching { resp.body?.string().orEmpty() }.getOrDefault("")
                        close(AllModelsApiException(resp.code, parseErrorMessage(resp.code, errorBody)))
                        return
                    }

                    val body = resp.body
                    if (body == null) {
                        close(AllModelsApiException(502, "Empty response body from AllModels."))
                        return
                    }

                    var lastProvider: String? = null
                    var lastFinishReason: String? = null

                    try {
                        val source = body.source()
                        while (!source.exhausted() && !call.isCanceled()) {
                            val rawLine = source.readUtf8Line() ?: break
                            val line = rawLine.trim()
                            if (line.isEmpty() || line.startsWith(":")) continue
                            if (!line.startsWith("data:")) continue

                            val data = line.removePrefix("data:").trim()
                            if (data == "[DONE]") {
                                break
                            }

                            val chunk = runCatching {
                                json.decodeFromString<ChatStreamChunk>(data)
                            }.getOrNull() ?: continue

                            if (!chunk.provider.isNullOrBlank()) {
                                lastProvider = chunk.provider
                            }

                            val choice = chunk.choices.firstOrNull()
                            if (choice?.finishReason != null) {
                                lastFinishReason = choice.finishReason
                            }

                            val tokenText = choice?.delta?.content
                            if (!tokenText.isNullOrEmpty()) {
                                trySend(StreamEvent.Token(text = tokenText, provider = lastProvider))
                            }
                        }
                        if (!call.isCanceled()) {
                            trySend(StreamEvent.Completed(provider = lastProvider, finishReason = lastFinishReason))
                            close()
                        }
                    } catch (e: Exception) {
                        if (!call.isCanceled()) {
                            close(e)
                        }
                    }
                }
            }
        })

        awaitClose {
            call.cancel()
        }
    }

    suspend fun fetchCredits(apiKey: String): Result<CreditsData> = withContext(Dispatchers.IO) {
        if (apiKey.isBlank()) {
            return@withContext Result.failure(AllModelsApiException(401, "API key is empty."))
        }

        val request = Request.Builder()
            .url("${baseUrl.trimEnd('/')}/credits")
            .header("Authorization", "Bearer ${apiKey.trim()}")
            .get()
            .build()

        runCatching {
            okHttpClient.newCall(request).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw AllModelsApiException(resp.code, parseErrorMessage(resp.code, body))
                }
                val parsed = json.decodeFromString<CreditsResponse>(body)
                parsed.data ?: CreditsData()
            }
        }
    }

    suspend fun fetchAvailableModels(): Result<List<CatalogModel>> = withContext(Dispatchers.IO) {
        val trimmedBase = baseUrl.trimEnd('/')
        val catalogUrl = if (trimmedBase.endsWith("/oai")) {
            "${trimmedBase.removeSuffix("/oai")}/or/models"
        } else {
            "$trimmedBase/models"
        }

        val request = Request.Builder()
            .url(catalogUrl)
            .get()
            .build()

        runCatching {
            okHttpClient.newCall(request).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw AllModelsApiException(resp.code, parseErrorMessage(resp.code, body))
                }
                val parsed = json.decodeFromString<AllModelsCatalogResponse>(body)
                parsed.data
                    .filter { model ->
                        (model.type == null || model.type == "chat") &&
                            !model.id.endsWith(":nitro") &&
                            !model.id.endsWith(":floor")
                    }
                    .sortedWith(
                        compareByDescending<CatalogModel> { it.id == AllModelsDefaults.DEFAULT_MODEL }
                            .thenByDescending { it.abliterated }
                            .thenBy { it.displayName }
                    )
            }
        }
    }

    internal fun parseErrorMessage(statusCode: Int, rawBody: String): String {
        val parsed = runCatching { json.decodeFromString<ApiErrorEnvelope>(rawBody) }.getOrNull()
        val apiMessage = parsed?.error?.message?.takeIf { it.isNotBlank() }
        val fallback = when (statusCode) {
            401 -> "Invalid or missing AllModels API key."
            402 -> "Insufficient AllModels credit balance."
            404 -> "Model not found or provider routing excluded all routes."
            429 -> "Rate limited across eligible providers. Try again shortly."
            502, 503 -> "AllModels upstream providers are temporarily unavailable."
            else -> "Request failed (HTTP $statusCode)."
        }
        return if (apiMessage != null) "HTTP $statusCode: $apiMessage" else fallback
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        fun defaultOkHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(90, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .build()
    }
}
