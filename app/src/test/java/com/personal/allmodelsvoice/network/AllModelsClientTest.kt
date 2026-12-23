package com.personal.allmodelsvoice.network

import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class AllModelsClientTest {

    private lateinit var server: MockWebServer
    private lateinit var client: AllModelsClient

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        client = AllModelsClient(
            baseUrl = server.url("/oai").toString(),
            enforceOfficialHost = false
        )
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun buildRequestUsesFastZdrDefaultsAndCapsContext() {
        val history = (1..6).map { i ->
            ApiMessage(role = if (i % 2 == 1) "user" else "assistant", content = "msg-$i")
        }
        val config = ChatRequestConfig(
            model = AllModelsDefaults.DEFAULT_MODEL,
            systemPrompt = "Be brief.",
            routingPreset = RoutingPreset.FAST_ZDR,
            zdrOnly = true,
            allowFallbacks = true,
            reasoningEffort = "none",
            maxContextMessages = 4
        )

        val request = client.buildRequest(config, history)

        assertEquals("deepseek/deepseek-v4.1-flash-abliterated", request.model)
        assertEquals(true, request.stream)
        assertEquals("none", request.reasoningEffort)
        assertEquals(listOf("hopper", "lyber", "nodecode"), request.provider?.order)
        assertEquals(true, request.provider?.zdr)
        assertEquals(true, request.provider?.allowFallbacks)
        assertEquals(5, request.messages.size)
        assertEquals("system", request.messages.first().role)
        assertEquals("msg-3", request.messages[1].content)
        assertEquals("msg-6", request.messages.last().content)
    }

    @Test
    fun buildRequestAppliesNitroShortcut() {
        val config = ChatRequestConfig(
            model = "deepseek/deepseek-v4.1-flash-abliterated",
            routingPreset = RoutingPreset.NITRO_ZDR,
            zdrOnly = true
        )

        val request = client.buildRequest(config, listOf(ApiMessage("user", "Hi")))
        assertEquals("deepseek/deepseek-v4.1-flash-abliterated:nitro", request.model)
        assertEquals(null, request.provider?.order)
        assertEquals(true, request.provider?.zdr)
    }

    @Test
    fun streamChatCompletionParsesSseTokensAndProvider() = runTest {
        val sseBody = """
            data: {"id":"1","provider":"hopper","choices":[{"index":0,"delta":{"role":"assistant","content":"Hello "}}]}

            data: {"id":"1","provider":"hopper","choices":[{"index":0,"delta":{"content":"world!"}}]}

            data: {"id":"1","provider":"hopper","choices":[{"index":0,"delta":{},"finish_reason":"stop"}]}

            data: [DONE]
        """.trimIndent() + "\n"

        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "text/event-stream")
                .setBody(sseBody)
        )

        val events = client.streamChatCompletion(
            apiKey = "test-key-123",
            config = ChatRequestConfig(),
            history = listOf(ApiMessage("user", "Say hi"))
        ).toList()

        val recorded = server.takeRequest()
        assertEquals("Bearer test-key-123", recorded.getHeader("Authorization"))
        assertEquals("/oai/chat/completions", recorded.path)
        assertTrue(recorded.body.readUtf8().contains("\"zdr\":true"))

        assertEquals(3, events.size)
        assertEquals(StreamEvent.Token("Hello ", "hopper"), events[0])
        assertEquals(StreamEvent.Token("world!", "hopper"), events[1])
        assertEquals(StreamEvent.Completed("hopper", "stop"), events[2])
    }

    @Test
    fun fetchCreditsParsesRemainingBalance() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"data":{"total_credits":4.25,"total_usage":0.75}}""")
        )

        val result = client.fetchCredits("test-key-123")
        assertTrue(result.isSuccess)
        assertEquals(3.50, result.getOrThrow().remainingUsd, 0.0001)
    }

    @Test
    fun verifyApiKeyDistinguishesBalanceZeroInvalidAndRestricted() = runTest {
        // 1. Valid with balance
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"data":{"total_credits":1.5,"total_usage":0}}"""))
        val valid = client.verifyApiKey("  am_valid_key\n")
        assertTrue(valid is ApiKeyVerificationResult.ValidWithBalance)
        assertEquals(1.5, (valid as ApiKeyVerificationResult.ValidWithBalance).credits.remainingUsd, 0.0001)
        assertEquals("Bearer am_valid_key", server.takeRequest().getHeader("Authorization"))

        // 2. Valid but zero balance
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"data":{"total_credits":0.0,"total_usage":0}}"""))
        val zero = client.verifyApiKey("am_zero_key")
        assertTrue(zero is ApiKeyVerificationResult.ValidZeroBalance)
        server.takeRequest()

        // 3. Invalid key (401)
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":{"code":"invalid_api_key","message":"Bad key"}}"""))
        val invalid = client.verifyApiKey("am_bad_key")
        assertTrue(invalid is ApiKeyVerificationResult.InvalidKey)
        server.takeRequest()

        // 4. Restricted account (403)
        server.enqueue(MockResponse().setResponseCode(403).setBody("""{"error":{"code":"tenant_disabled","message":"Disabled"}}"""))
        val restricted = client.verifyApiKey("am_disabled")
        assertTrue(restricted is ApiKeyVerificationResult.AccountRestricted)
        server.takeRequest()
    }

    @Test
    fun testModelRouteDetectsProviderAndGuardrailBlocks() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"id":"r1","provider":"hopper"}"""))
        val ok = client.testModelRoute("am_test", ChatRequestConfig())
        assertTrue(ok.isSuccess)
        assertEquals("Route verified via hopper", ok.getOrThrow())
        val reqBody = server.takeRequest().body.readUtf8()
        assertTrue(reqBody.contains("\"max_tokens\":1"))
        assertTrue(reqBody.contains("\"stream\":false"))

        server.enqueue(
            MockResponse()
                .setResponseCode(403)
                .setBody("""{"error":{"code":"provider_not_allowed","message":"Provider blocked"}}""")
        )
        val blocked = client.testModelRoute("am_test", ChatRequestConfig())
        assertTrue(blocked.isFailure)
        assertTrue(blocked.exceptionOrNull()!!.message!!.contains("Guardrail"))
    }

    @Test
    fun hostPinningRejectsCleartextAndNonAllModelsHosts() {
        val strictClient = AllModelsClient(enforceOfficialHost = true)
        assertTrue(strictClient.isAuthorizedDestination("https://api.allmodels.io/oai/credits"))
        assertTrue(strictClient.isAuthorizedDestination("https://api.allmodels.io/oai/chat/completions"))
        assertFalse(strictClient.isAuthorizedDestination("http://api.allmodels.io/oai/credits"))
        assertFalse(strictClient.isAuthorizedDestination("https://evil.example.com/oai/credits"))
    }

    @Test
    fun fetchAvailableModelsFiltersVariantsAndParsesPricing() = runTest {
        val catalogJson = """
            {
              "data": [
                {"id":"z-ai/glm-5.3-abliterated","type":"chat","name":"Z.ai: GLM 5.3 Abliterated","abliterated":true,"pricing":{"prompt":"0.000001","completion":"0.000002"}},
                {"id":"deepseek/deepseek-v4.1-flash-abliterated","type":"chat","name":"DeepSeek: DeepSeek V4.1 Flash Abliterated","abliterated":true,"pricing":{"prompt":"0.000000116","completion":"0.000000401"}},
                {"id":"deepseek/deepseek-v4.1-flash-abliterated:nitro","type":"chat","name":"DeepSeek Nitro","abliterated":true},
                {"id":"deepseek/deepseek-v4.1-flash-abliterated:floor","type":"chat","name":"DeepSeek Floor","abliterated":true},
                {"id":"some/decision-model","type":"decision","name":"Decision Only"}
              ]
            }
        """.trimIndent()

        server.enqueue(MockResponse().setResponseCode(200).setBody(catalogJson))

        val result = client.fetchAvailableModels()
        assertTrue(result.isSuccess)
        val models = result.getOrThrow()
        assertEquals("/or/models", server.takeRequest().path)
        assertEquals(2, models.size)
        assertEquals("deepseek/deepseek-v4.1-flash-abliterated", models[0].id)
        assertEquals(0.116, models[0].inputPerMillionUsd!!, 0.001)
        assertEquals("z-ai/glm-5.3-abliterated", models[1].id)
    }

    @Test
    fun synthesizeSpeechPostsFishS3ProPayloadWithoutInstructions() = runTest {
        val fakeMp3 = byteArrayOf(0x49, 0x44, 0x33, 0x03, 0x00, 0x00)
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "audio/mpeg")
                .setBody(okio.Buffer().write(fakeMp3))
        )

        val result = client.synthesizeSpeech(
            apiKey = "am_live_voice_key",
            modelId = com.personal.allmodelsvoice.voice.CloudVoiceCatalog.FISH_S3_PRO_MODEL_ID,
            voiceId = com.personal.allmodelsvoice.voice.CloudVoiceCatalog.DEFAULT_FISH_VOICE_ID,
            text = "Hello! That sounds awesome.",
            speed = 1.1f
        )

        assertTrue(result.isSuccess)
        assertTrue(fakeMp3.contentEquals(result.getOrThrow()))

        val recorded = server.takeRequest()
        assertEquals("/oai/audio/speech", recorded.path)
        assertEquals("Bearer am_live_voice_key", recorded.getHeader("Authorization"))
        val body = recorded.body.readUtf8()
        assertTrue(body.contains("\"model\":\"fish/s3-pro\""))
        assertTrue(body.contains("\"voice\":\"${com.personal.allmodelsvoice.voice.CloudVoiceCatalog.DEFAULT_FISH_VOICE_ID}\""))
        assertTrue(body.contains("\"response_format\":\"mp3\""))
        assertFalse(body.contains("\"instructions\""))
    }

    @Test
    fun fetchOfficialVoicesParsesFishS3ProAndOrdersHannahFirst() = runTest {
        val voicesJson = """
            {
              "voices": [
                {
                  "model": {"id": "fish/s3-pro", "name": "fish/s3-pro"},
                  "voice": {
                    "id": "bf322df2096a46f18c579d0baa36f41d",
                    "name": "Adrian",
                    "description": "A steady narrator.",
                    "preview_url": "https://platform.r2.fish.audio/task/adrian.mp3",
                    "labels": [{"value": {"id": "male", "name": "Male"}}]
                  }
                },
                {
                  "model": {"id": "fish/s3-pro", "name": "fish/s3-pro"},
                  "voice": {
                    "id": "9a9cf47702da476aa4629e2506d4a857",
                    "name": "Hannah",
                    "description": "A conversation specialist.",
                    "preview_url": "https://platform.r2.fish.audio/task/hannah.mp3",
                    "labels": [{"value": {"id": "female", "name": "Female"}}, {"value": {"id": "clear", "name": "Clear"}}]
                  }
                }
              ]
            }
        """.trimIndent()

        server.enqueue(MockResponse().setResponseCode(200).setBody(voicesJson))

        val result = client.fetchOfficialVoices(com.personal.allmodelsvoice.voice.CloudVoiceCatalog.FISH_S3_PRO_MODEL_ID)
        assertTrue(result.isSuccess)

        val recorded = server.takeRequest()
        assertTrue(recorded.path!!.startsWith("/v1/voices?"))
        assertTrue(recorded.path!!.contains("model=fish%2Fs3-pro"))

        val mapped = com.personal.allmodelsvoice.voice.CloudVoiceCatalog.fromApiEntries(result.getOrThrow())
        assertEquals(2, mapped.size)
        assertTrue(mapped[0].isCloud)
        assertEquals("Fish S3-Pro • Hannah (Female)", mapped[0].displayLabel)

        val parsed = com.personal.allmodelsvoice.voice.CloudVoiceCatalog.parseVoiceKey(mapped[0].name)
        assertEquals("fish/s3-pro", parsed?.modelId)
        assertEquals("9a9cf47702da476aa4629e2506d4a857", parsed?.voiceId)
    }

    @Test
    fun buildRealtimeSttUrlOmitsLanguageForAutoAndIncludesWhenLocked() {
        val autoUrl = client.buildRealtimeSttUrl(
            modelId = "soniox/stt-rt-v6",
            languageIsoCode = null
        )
        assertTrue(autoUrl.contains("/v1/stt?"))
        assertTrue(autoUrl.contains("model=soniox%2Fstt-rt-v6"))
        assertTrue(autoUrl.contains("audio_format=pcm_16000"))
        assertTrue(autoUrl.contains("commit_strategy=auto"))
        assertTrue(autoUrl.contains("turn_detection=acoustic"))
        assertFalse(autoUrl.contains("language="))

        val lockedUrl = client.buildRealtimeSttUrl(
            modelId = "soniox/stt-rt-v6",
            languageIsoCode = "ru"
        )
        assertTrue(lockedUrl.contains("language=ru"))
    }

    @Test
    fun languageCatalogAndPcmRmsBehavePredictably() {
        assertEquals("Auto", com.personal.allmodelsvoice.voice.LanguageCatalog.shortCodeFor(""))
        assertEquals("RU", com.personal.allmodelsvoice.voice.LanguageCatalog.shortCodeFor("ru-RU"))
        assertEquals("es", com.personal.allmodelsvoice.voice.LanguageCatalog.toIso639CodeOrNull("es-ES"))
        assertEquals(null, com.personal.allmodelsvoice.voice.LanguageCatalog.toIso639CodeOrNull(""))

        val silence = ByteArray(320)
        assertEquals(0f, com.personal.allmodelsvoice.voice.AllModelsCloudSttManager.computePcm16NormalizedRms(silence, silence.size), 0.001f)

        val loud = ByteArray(4) { i -> if (i % 2 == 1) 0x40 else 0x00 } // sample = 16384 (~0.5 amplitude)
        val loudRms = com.personal.allmodelsvoice.voice.AllModelsCloudSttManager.computePcm16NormalizedRms(loud, loud.size)
        assertTrue(loudRms > 0.8f)
    }
}
