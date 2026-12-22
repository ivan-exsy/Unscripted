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
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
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
    override val message: String,
    val errorCode: String? = null
) : IOException(message)

sealed class ApiKeyVerificationResult {
    data class ValidWithBalance(val credits: CreditsData) : ApiKeyVerificationResult()
    data class ValidZeroBalance(val credits: CreditsData) : ApiKeyVerificationResult()
    data class InvalidKey(val message: String) : ApiKeyVerificationResult()
    data class AccountRestricted(val message: String) : ApiKeyVerificationResult()
    data class NetworkError(val message: String) : ApiKeyVerificationResult()
}

class AllModelsClient(
    private val baseUrl: String = AllModelsDefaults.BASE_URL,
    private val okHttpClient: OkHttpClient = defaultOkHttpClient(),
    private val enforceOfficialHost: Boolean = true
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    fun buildRequest(
        config: ChatRequestConfig,
        history: List<ApiMessage>,
        stream: Boolean = true,
        maxTokens: Int? = null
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
            stream = stream,
            temperature = config.temperature.toDouble(),
            maxTokens = maxTokens,
            reasoningEffort = config.reasoningEffort.trim().ifEmpty { null },
            provider = providerPreference
        )
    }

    fun streamChatCompletion(
        apiKey: String,
        config: ChatRequestConfig,
        history: List<ApiMessage>
    ): Flow<StreamEvent> = callbackFlow {
        val cleanKey = sanitizeApiKey(apiKey)
        if (cleanKey.isEmpty()) {
            close(AllModelsApiException(401, "Missing AllModels API key. Set it up in Settings."))
            return@callbackFlow
        }

        val endpointUrl = "${baseUrl.trimEnd('/')}/chat/completions"
        if (!isAuthorizedDestination(endpointUrl)) {
            close(AllModelsApiException(0, "Blocked: API key can only be sent over HTTPS to ${AllModelsDefaults.OFFICIAL_API_HOST}."))
            return@callbackFlow
        }

        val payload = buildRequest(config, history, stream = true)
        val payloadJson = json.encodeToString(payload)
        val request = Request.Builder()
            .url(endpointUrl)
            .header("Authorization", "Bearer $cleanKey")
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
                        close(parseApiException(resp.code, errorBody))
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

    /**
     * Zero-cost live verification via GET /oai/credits.
     * Confirms key validity and remaining credit balance without spending tokens.
     */
    suspend fun verifyApiKey(apiKey: String): ApiKeyVerificationResult = withContext(Dispatchers.IO) {
        val cleanKey = sanitizeApiKey(apiKey)
        if (cleanKey.isEmpty()) {
            return@withContext ApiKeyVerificationResult.InvalidKey("Paste your AllModels API key first.")
        }

        val endpointUrl = "${baseUrl.trimEnd('/')}/credits"
        if (!isAuthorizedDestination(endpointUrl)) {
            return@withContext ApiKeyVerificationResult.NetworkError(
                "Blocked: API key can only be sent over HTTPS to ${AllModelsDefaults.OFFICIAL_API_HOST}."
            )
        }

        val request = Request.Builder()
            .url(endpointUrl)
            .header("Authorization", "Bearer $cleanKey")
            .get()
            .build()

        try {
            okHttpClient.newCall(request).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                when {
                    resp.isSuccessful -> {
                        val parsed = json.decodeFromString<CreditsResponse>(body)
                        val data = parsed.data ?: CreditsData()
                        if (data.remainingUsd > 0.0) {
                            ApiKeyVerificationResult.ValidWithBalance(data)
                        } else {
                            ApiKeyVerificationResult.ValidZeroBalance(data)
                        }
                    }
                    resp.code == 401 -> ApiKeyVerificationResult.InvalidKey(
                        "Invalid or revoked API key. Check for extra characters or generate a new key in AllModels."
                    )
                    resp.code == 403 -> ApiKeyVerificationResult.AccountRestricted(
                        parseApiException(resp.code, body).message
                    )
                    else -> ApiKeyVerificationResult.NetworkError(
                        parseApiException(resp.code, body).message
                    )
                }
            }
        } catch (e: Exception) {
            ApiKeyVerificationResult.NetworkError(
                "Connection failed: ${e.message ?: "check your internet connection"}"
            )
        }
    }

    /**
     * Optional 1-token chat ping to confirm the user's AllModels Guardrail allows
     * the chosen model and ZDR provider route (catches 403 provider_not_allowed / 404).
     */
    suspend fun testModelRoute(
        apiKey: String,
        config: ChatRequestConfig
    ): Result<String> = withContext(Dispatchers.IO) {
        val cleanKey = sanitizeApiKey(apiKey)
        if (cleanKey.isEmpty()) {
            return@withContext Result.failure(AllModelsApiException(401, "API key is empty."))
        }

        val endpointUrl = "${baseUrl.trimEnd('/')}/chat/completions"
        if (!isAuthorizedDestination(endpointUrl)) {
            return@withContext Result.failure(
                AllModelsApiException(0, "Blocked: API key can only be sent over HTTPS to ${AllModelsDefaults.OFFICIAL_API_HOST}.")
            )
        }

        val payload = buildRequest(
            config = config.copy(systemPrompt = ""),
            history = listOf(ApiMessage("user", "hi")),
            stream = false,
            maxTokens = 1
        )
        val payloadJson = json.encodeToString(payload)
        val request = Request.Builder()
            .url(endpointUrl)
            .header("Authorization", "Bearer $cleanKey")
            .header("Content-Type", "application/json")
            .post(payloadJson.toRequestBody(JSON_MEDIA_TYPE))
            .build()

        runCatching {
            okHttpClient.newCall(request).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw parseApiException(resp.code, body)
                }
                val parsed = runCatching {
                    json.decodeFromString<ChatCompletionNonStreamResponse>(body)
                }.getOrNull()
                val provider = parsed?.provider?.takeIf { it.isNotBlank() } ?: "AllModels"
                "Route verified via $provider"
            }
        }
    }

    suspend fun fetchCredits(apiKey: String): Result<CreditsData> = withContext(Dispatchers.IO) {
        when (val check = verifyApiKey(apiKey)) {
            is ApiKeyVerificationResult.ValidWithBalance -> Result.success(check.credits)
            is ApiKeyVerificationResult.ValidZeroBalance -> Result.success(check.credits)
            is ApiKeyVerificationResult.InvalidKey -> Result.failure(AllModelsApiException(401, check.message))
            is ApiKeyVerificationResult.AccountRestricted -> Result.failure(AllModelsApiException(403, check.message))
            is ApiKeyVerificationResult.NetworkError -> Result.failure(AllModelsApiException(0, check.message))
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
                    throw parseApiException(resp.code, body)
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

    internal fun isAuthorizedDestination(url: String): Boolean {
        if (!enforceOfficialHost) return true
        val parsed = url.toHttpUrlOrNull() ?: return false
        return parsed.scheme.equals("https", ignoreCase = true) &&
            parsed.host.equals(AllModelsDefaults.OFFICIAL_API_HOST, ignoreCase = true)
    }

    internal fun parseApiException(statusCode: Int, rawBody: String): AllModelsApiException {
        val parsed = runCatching { json.decodeFromString<ApiErrorEnvelope>(rawBody) }.getOrNull()
        val apiMessage = parsed?.error?.message?.takeIf { it.isNotBlank() }
        val apiCode = parsed?.error?.code?.takeIf { it.isNotBlank() }

        val friendly = when {
            apiCode == "provider_not_allowed" ->
                "Blocked by your AllModels Guardrail (provider_not_allowed). Allow ZDR providers (hopper/lyber/nodecode) on this key or change routing."
            apiCode == "tenant_disabled" ->
                "This AllModels account or key is disabled."
            apiCode == "invalid_api_key" || statusCode == 401 ->
                "Invalid or revoked AllModels API key."
            apiCode == "insufficient_balance" || statusCode == 402 ->
                "Insufficient AllModels credit balance. Top up at dash.allmodels.io/billing."
            statusCode == 403 ->
                apiMessage ?: "Access forbidden (HTTP 403). Check your key's Guardrail settings in AllModels."
            statusCode == 404 ->
                "Model not found or provider routing excluded all eligible routes."
            statusCode == 429 ->
                "Rate limited across eligible providers. Try again shortly."
            statusCode == 502 || statusCode == 503 ->
                "AllModels upstream providers are temporarily unavailable."
            apiMessage != null -> "HTTP $statusCode: $apiMessage"
            else -> "Request failed (HTTP $statusCode)."
        }
        return AllModelsApiException(statusCode, friendly, apiCode)
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        fun sanitizeApiKey(raw: String): String =
            raw.replace(Regex("\\s+"), "").trim()

        fun defaultOkHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(90, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .build()
    }
}
