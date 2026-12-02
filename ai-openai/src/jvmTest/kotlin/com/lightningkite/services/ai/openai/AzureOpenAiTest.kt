@file:OptIn(Untested::class)

package com.lightningkite.services.ai.openai

import com.lightningkite.services.TestSettingContext
import com.lightningkite.services.Untested
import com.lightningkite.services.ai.LlmAccess
import com.lightningkite.services.ai.LlmMessage
import com.lightningkite.services.ai.LlmModelId
import com.lightningkite.services.ai.LlmPart
import com.lightningkite.services.ai.LlmPrompt
import com.lightningkite.services.ai.openai.OpenAiLlmAccess.Companion.azureOpenAi
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.http.HttpHeaders
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals

class AzureOpenAiTest {
    private val sent = mutableListOf<HttpRequestData>()

    private fun access(): OpenAiLlmAccess {
        val fromSettings = LlmAccess.Settings.azureOpenAi(resourceName = "my-resource", apiKey = "az-key")("azure", TestSettingContext()) as OpenAiLlmAccess
        val mock = HttpClient(MockEngine { request ->
            sent += request
            if (request.url.encodedPath.endsWith("/models")) {
                respond("""{"data":[]}""", headers = headersOf(HttpHeaders.ContentType, "application/json"))
            } else {
                respond("data: [DONE]\n\n", headers = headersOf(HttpHeaders.ContentType, "text/event-stream"))
            }
        })
        return OpenAiLlmAccess(
            name = fromSettings.name,
            context = fromSettings.context,
            baseUrl = fromSettings.baseUrl,
            apiKey = fromSettings.apiKey,
            organization = fromSettings.organization,
            httpClient = mock,
        )
    }

    @Test
    fun chatGoesToTheV1EndpointWithTheDeploymentAsModel() = runTest {
        access().stream(
            LlmModelId("my-deployment"),
            LlmPrompt(messages = listOf(LlmMessage.User(listOf(LlmPart.Text("hi"))))),
        ).toList()
        val request = sent.single()
        assertEquals("https://my-resource.openai.azure.com/openai/v1/chat/completions", request.url.toString())
        assertEquals("Bearer az-key", request.headers[HttpHeaders.Authorization])
        val body = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
        assertEquals("my-deployment", body["model"]!!.jsonPrimitive.content)
    }

    @Test
    fun modelsGoToTheV1Endpoint() = runTest {
        access().getModels()
        val request = sent.single()
        assertEquals("https://my-resource.openai.azure.com/openai/v1/models", request.url.toString())
        assertEquals("Bearer az-key", request.headers[HttpHeaders.Authorization])
    }
}
