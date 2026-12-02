package com.lightningkite.services.ai.anthropic

import com.lightningkite.services.TestSettingContext
import com.lightningkite.services.ai.LlmAccess
import com.lightningkite.services.terraform.TerraformNeed
import com.lightningkite.services.test.TerraformEmitterAwsTest
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals

class TfTest {
    init {
        AnthropicLlmAccess.Companion
    }

    private fun access(url: String) = LlmAccess.Settings(url)("test", TestSettingContext()) as AnthropicLlmAccess

    @Test
    fun apiKeyComesFromSensitiveVariable() {
        val emitter = TerraformEmitterAwsTest(createTempDirectory().toFile(), "llm", LlmAccess.Settings.serializer())
        with(emitter) {
            TerraformNeed<LlmAccess.Settings>("llm").anthropic()
        }

        val setting = emitter.settings["llm"]!!.jsonPrimitive.content
        assertEquals("anthropic://?apiKey=\${var.llm_anthropic_api_key}", setting)
        assertEquals(listOf("llm_anthropic_api_key"), emitter.variables.map { it.name })
        val variable = emitter.files["variables"]!!.toJsonObject()["variable"]!!.jsonObject["llm_anthropic_api_key"]!!.jsonObject
        assertEquals("string", variable["type"]!!.jsonPrimitive.content)
        assertEquals(true, variable["sensitive"]!!.jsonPrimitive.content.toBooleanStrict())

        val applied = access(setting.replace("\${var.llm_anthropic_api_key}", "sk-test"))
        assertEquals(AnthropicLlmAccess.DEFAULT_BASE_URL, applied.baseUrl)
    }

    @Test
    fun noBaseUrlUsesDefault() {
        assertEquals(AnthropicLlmAccess.DEFAULT_BASE_URL, access("anthropic://?apiKey=k").baseUrl)
    }

    @Test
    fun baseUrlAfterScheme() {
        assertEquals("https://gateway.example/anthropic", access("anthropic://https://gateway.example/anthropic?apiKey=k").baseUrl)
    }

    @Test
    fun legacyModelIdAfterSchemeIsIgnored() {
        assertEquals(AnthropicLlmAccess.DEFAULT_BASE_URL, access("anthropic://claude-sonnet-4-5?apiKey=k").baseUrl)
    }

    @Test
    fun baseUrlQueryParameter() {
        assertEquals("https://gateway.example", access("anthropic://?apiKey=k&baseUrl=https://gateway.example/").baseUrl)
    }
}
