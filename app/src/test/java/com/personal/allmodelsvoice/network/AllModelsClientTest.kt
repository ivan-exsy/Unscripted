package com.personal.allmodelsvoice.network

import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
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
        client = AllModelsClient(baseUrl = server.url("/oai").toString())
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
        // 1 system prompt + last 4 history messages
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
        // Default DeepSeek Flash Abliterated is prioritized first
        assertEquals("deepseek/deepseek-v4.1-flash-abliterated", models[0].id)
        assertEquals(0.116, models[0].inputPerMillionUsd!!, 0.001)
        assertEquals("z-ai/glm-5.3-abliterated", models[1].id)
    }
}
