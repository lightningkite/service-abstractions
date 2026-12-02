package com.lightningkite.services.ai.ollama

import com.lightningkite.services.ai.LlmAccess
import com.lightningkite.services.terraform.TerraformNeed
import com.lightningkite.services.test.TerraformEmitterAwsTest
import com.lightningkite.services.test.assertPlannableAws
import kotlinx.serialization.json.jsonPrimitive
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals

class TfTest {
    init {
        OllamaLlmAccess.Companion
    }

    private fun emitter() = TerraformEmitterAwsTest(createTempDirectory().toFile(), "llm", LlmAccess.Settings.serializer())

    @Test
    fun settingHasNoModel() {
        val emitter = emitter()
        with(emitter) { TerraformNeed<LlmAccess.Settings>("llm").ollama() }
        assertEquals("ollama://?baseUrl=http://localhost:11434", emitter.settings["llm"]!!.jsonPrimitive.content)
    }

    @Test
    fun customBaseUrl() {
        val emitter = emitter()
        with(emitter) { TerraformNeed<LlmAccess.Settings>("llm").ollama(baseUrl = "http://ollama.internal:11434") }
        assertEquals("ollama://?baseUrl=http://ollama.internal:11434", emitter.settings["llm"]!!.jsonPrimitive.content)
    }

    @Test
    fun testOllamaDefault() {
        assertPlannableAws<LlmAccess.Settings>("testOllamaDefault") {
            it.ollama()
        }
    }

    @Test
    fun testOllamaCustomBaseUrl() {
        assertPlannableAws<LlmAccess.Settings>("testOllamaCustom") {
            it.ollama(baseUrl = "http://ollama.internal:11434")
        }
    }
}
