@file:OptIn(Untested::class)

package com.lightningkite.services.ai.openai

import com.lightningkite.services.TestSettingContext
import com.lightningkite.services.Untested
import com.lightningkite.services.ai.LlmAccess
import com.lightningkite.services.ai.openai.OpenAiLlmAccess.Companion.azureOpenAi
import com.lightningkite.services.ai.openai.OpenAiLlmAccess.Companion.cerebras
import com.lightningkite.services.ai.openai.OpenAiLlmAccess.Companion.cohere
import com.lightningkite.services.ai.openai.OpenAiLlmAccess.Companion.databricks
import com.lightningkite.services.ai.openai.OpenAiLlmAccess.Companion.deepSeek
import com.lightningkite.services.ai.openai.OpenAiLlmAccess.Companion.fireworks
import com.lightningkite.services.ai.openai.OpenAiLlmAccess.Companion.geminiOpenAi
import com.lightningkite.services.ai.openai.OpenAiLlmAccess.Companion.groq
import com.lightningkite.services.ai.openai.OpenAiLlmAccess.Companion.leptonAi
import com.lightningkite.services.ai.openai.OpenAiLlmAccess.Companion.lmStudio
import com.lightningkite.services.ai.openai.OpenAiLlmAccess.Companion.mistral
import com.lightningkite.services.ai.openai.OpenAiLlmAccess.Companion.nvidiaNim
import com.lightningkite.services.ai.openai.OpenAiLlmAccess.Companion.ollamaOpenAi
import com.lightningkite.services.ai.openai.OpenAiLlmAccess.Companion.openAiCompatible
import com.lightningkite.services.ai.openai.OpenAiLlmAccess.Companion.openRouter
import com.lightningkite.services.ai.openai.OpenAiLlmAccess.Companion.openai
import com.lightningkite.services.ai.openai.OpenAiLlmAccess.Companion.ovhcloud
import com.lightningkite.services.ai.openai.OpenAiLlmAccess.Companion.perplexity
import com.lightningkite.services.ai.openai.OpenAiLlmAccess.Companion.sambaNova
import com.lightningkite.services.ai.openai.OpenAiLlmAccess.Companion.togetherAi
import com.lightningkite.services.ai.openai.OpenAiLlmAccess.Companion.vllm
import com.lightningkite.services.ai.openai.OpenAiLlmAccess.Companion.xai
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ProvidersTest {

    @Test
    fun openai() {
        assertEquals("openai://?apiKey=sk-test", LlmAccess.Settings.openai(apiKey = "sk-test").url)
        assertEquals("openai://", LlmAccess.Settings.openai().url)
    }

    @Test
    fun valuesRoundTripThroughTheUrl() {
        val key = "a+b c&d=e%f/g"
        val s = LlmAccess.Settings.openai(apiKey = key)
        assertEquals(key, parseUrlParams(s.url)["apiKey"])
        assertEquals("a b+c", parseUrlParams("openai://?apiKey=a+b%2Bc")["apiKey"])
    }

    @Test
    fun openaiWithOrganization() {
        assertEquals(
            "openai://?apiKey=sk-test&organization=org-123",
            LlmAccess.Settings.openai(apiKey = "sk-test", organization = "org-123").url,
        )
    }

    @Test
    fun builderUrlLoadsWithItsBaseUrl() {
        val access = LlmAccess.Settings.openRouter(apiKey = "sk-or-test")("test", TestSettingContext()) as OpenAiLlmAccess
        assertEquals("https://openrouter.ai/api/v1", access.baseUrl)
        assertEquals("sk-or-test", access.apiKey)
    }

    @Test
    fun hostedProviders() {
        assertEquals("openai://https://openrouter.ai/api/v1?apiKey=sk-or-test", LlmAccess.Settings.openRouter(apiKey = "sk-or-test").url)
        assertEquals("openai://https://openrouter.ai/api/v1?apiKey=%24%7BOPENROUTER_API_KEY%7D", LlmAccess.Settings.openRouter().url)
        assertEquals("openai://https://api.groq.com/openai/v1?apiKey=gsk-test", LlmAccess.Settings.groq(apiKey = "gsk-test").url)
        assertEquals("openai://https://api.together.xyz/v1?apiKey=t-test", LlmAccess.Settings.togetherAi(apiKey = "t-test").url)
        assertEquals("openai://https://api.fireworks.ai/inference/v1?apiKey=fw-test", LlmAccess.Settings.fireworks(apiKey = "fw-test").url)
        assertEquals("openai://https://api.perplexity.ai?apiKey=pplx-test", LlmAccess.Settings.perplexity(apiKey = "pplx-test").url)
        assertEquals("openai://https://api.deepseek.com/v1?apiKey=ds-test", LlmAccess.Settings.deepSeek(apiKey = "ds-test").url)
        assertEquals("openai://https://api.mistral.ai/v1?apiKey=m-test", LlmAccess.Settings.mistral(apiKey = "m-test").url)
        assertEquals("openai://https://api.x.ai/v1?apiKey=xai-test", LlmAccess.Settings.xai(apiKey = "xai-test").url)
        assertEquals("openai://https://api.cerebras.ai/v1?apiKey=cb-test", LlmAccess.Settings.cerebras(apiKey = "cb-test").url)
        assertEquals("openai://https://integrate.api.nvidia.com/v1?apiKey=nv-test", LlmAccess.Settings.nvidiaNim(apiKey = "nv-test").url)
        assertEquals("openai://https://api.sambanova.ai/v1?apiKey=sn-test", LlmAccess.Settings.sambaNova(apiKey = "sn-test").url)
        assertEquals("openai://https://generativelanguage.googleapis.com/v1beta/openai?apiKey=g-test", LlmAccess.Settings.geminiOpenAi(apiKey = "g-test").url)
        assertEquals("openai://https://api.cohere.ai/compatibility/v1?apiKey=co-test", LlmAccess.Settings.cohere(apiKey = "co-test").url)
        assertEquals("openai://https://api.lepton.ai/v1?apiKey=lp-test", LlmAccess.Settings.leptonAi(apiKey = "lp-test").url)
        assertEquals("openai://https://api.ai.cloud.ovh.net/v1?apiKey=ovh-test", LlmAccess.Settings.ovhcloud(apiKey = "ovh-test").url)
    }

    @Test
    fun azureOpenAi() {
        assertEquals(
            "openai://https://my-resource.openai.azure.com/openai/v1?apiKey=az-test",
            LlmAccess.Settings.azureOpenAi(resourceName = "my-resource", apiKey = "az-test").url,
        )
    }

    @Test
    fun baseUrlWithoutSchemeIsRejected() {
        assertFailsWith<IllegalArgumentException> { LlmAccess.Settings.openAiCompatible(baseUrl = "my-server.example.com/v1") }
        assertFailsWith<IllegalArgumentException> { LlmAccess.Settings.databricks(workspaceUrl = "my-ws.cloud.databricks.com") }
    }

    @Test
    fun databricks() {
        assertEquals(
            "openai://https://my-ws.cloud.databricks.com/serving-endpoints?apiKey=db-test",
            LlmAccess.Settings.databricks(workspaceUrl = "https://my-ws.cloud.databricks.com/", apiKey = "db-test").url,
        )
    }

    @Test
    fun localServers() {
        assertEquals("openai://http://localhost:1234/v1?apiKey=lm-studio", LlmAccess.Settings.lmStudio().url)
        assertEquals("openai://http://localhost:11434/v1?apiKey=ollama", LlmAccess.Settings.ollamaOpenAi().url)
        assertEquals("openai://http://gpu-box:8000/v1?apiKey=vllm", LlmAccess.Settings.vllm(host = "gpu-box").url)
    }

    @Test
    fun openAiCompatibleGeneric() {
        assertEquals(
            "openai://https://my-server.example.com/v1?apiKey=test-key",
            LlmAccess.Settings.openAiCompatible(baseUrl = "https://my-server.example.com/v1", apiKey = "test-key").url,
        )
    }
}
