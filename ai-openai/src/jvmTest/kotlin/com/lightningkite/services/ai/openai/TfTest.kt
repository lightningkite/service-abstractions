package com.lightningkite.services.ai.openai

import com.lightningkite.services.TestSettingContext
import com.lightningkite.services.ai.LlmAccess
import com.lightningkite.services.terraform.TerraformNeed
import com.lightningkite.services.test.TerraformEmitterAwsTest
import com.lightningkite.services.test.assertPlannableAws
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class TfTest {
    init {
        OpenAiLlmAccess.Companion
    }

    private fun access(url: String) = LlmAccess.Settings(url)("test", TestSettingContext()) as OpenAiLlmAccess

    @Test
    fun apiKeyComesFromSensitiveVariable() {
        val emitter = TerraformEmitterAwsTest(createTempDirectory().toFile(), "llm", LlmAccess.Settings.serializer())
        with(emitter) {
            TerraformNeed<LlmAccess.Settings>("llm").openai()
        }

        val setting = emitter.settings["llm"]!!.jsonPrimitive.content
        assertEquals("openai://?apiKey=\${var.llm_openai_api_key}", setting)
        assertEquals(listOf("llm_openai_api_key"), emitter.variables.map { it.name })
        val variable = emitter.files["variables"]!!.toJsonObject()["variable"]!!.jsonObject["llm_openai_api_key"]!!.jsonObject
        assertEquals("string", variable["type"]!!.jsonPrimitive.content)
        assertEquals(true, variable["sensitive"]!!.jsonPrimitive.content.toBooleanStrict())

        val applied = access(setting.replace("\${var.llm_openai_api_key}", "sk-test"))
        assertEquals("https://api.openai.com/v1", applied.baseUrl)
        assertEquals("sk-test", applied.apiKey)
    }

    @Test
    fun customBaseUrlSurvivesTheRoundTrip() {
        val emitter = TerraformEmitterAwsTest(createTempDirectory().toFile(), "llm", LlmAccess.Settings.serializer())
        with(emitter) {
            TerraformNeed<LlmAccess.Settings>("llm").openai(baseUrl = "http://localhost:1234/v1")
        }

        val setting = emitter.settings["llm"]!!.jsonPrimitive.content
        assertEquals("openai://http://localhost:1234/v1?apiKey=\${var.llm_openai_api_key}", setting)

        val applied = access(setting.replace("\${var.llm_openai_api_key}", "sk-test"))
        assertEquals("http://localhost:1234/v1", applied.baseUrl)
        assertEquals("sk-test", applied.apiKey)
    }

    @Test
    fun baseUrlWithoutSchemeIsRejected() {
        val emitter = TerraformEmitterAwsTest(createTempDirectory().toFile(), "llm", LlmAccess.Settings.serializer())
        with(emitter) {
            assertFailsWith<IllegalArgumentException> {
                TerraformNeed<LlmAccess.Settings>("llm").openai(baseUrl = "localhost:1234/v1")
            }
        }
    }

    @Test
    fun noBaseUrlUsesDefault() {
        assertEquals("https://api.openai.com/v1", access("openai://?apiKey=k").baseUrl)
    }

    @Test
    fun legacyModelIdAfterSchemeIsIgnored() {
        assertEquals("https://api.openai.com/v1", access("openai://gpt-4o?apiKey=k").baseUrl)
    }

    @Test
    fun baseUrlQueryParameter() {
        assertEquals("http://vllm:8000/v1", access("openai://?apiKey=k&baseUrl=http://vllm:8000/v1/").baseUrl)
    }

    @Test
    fun plannable() {
        assertPlannableAws<LlmAccess.Settings>("testOpenaiVar") { it.openai() }
        assertPlannableAws<LlmAccess.Settings>("testOpenaiCustom") { it.openai(baseUrl = "http://localhost:1234/v1") }
    }
}
