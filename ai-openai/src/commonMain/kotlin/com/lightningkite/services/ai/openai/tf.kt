package com.lightningkite.services.ai.openai

import com.lightningkite.services.ai.LlmAccess
import com.lightningkite.services.terraform.TerraformEmitter
import com.lightningkite.services.terraform.TerraformNeed
import kotlinx.serialization.json.JsonPrimitive

/**
 * Configures OpenAI-compatible API access, with the API key supplied as a Terraform variable.
 *
 * Works with OpenAI itself and any compatible server (LM Studio, vLLM, Groq,
 * Together, Fireworks, OpenRouter, etc.) via [baseUrl].
 *
 * Declares a sensitive variable named `<need name>_openai_api_key`.  The deployment's secret
 * source provides its value at apply time, so the key never appears in code or generated Terraform.
 *
 * ```kotlin
 * context(emitter) {
 *     need<LlmAccess.Settings>("llm").openai()
 *     // then set `llm_openai_api_key` in the secret source
 * }
 * ```
 *
 * Pick the model per call with [com.lightningkite.services.ai.LlmModelId]; these settings are access only.
 *
 *
 * @param baseUrl Override for the API root (e.g., `"http://localhost:1234/v1"` for LM Studio).
 *   Null uses the default `https://api.openai.com/v1`.
 */
context(emitter: TerraformEmitter)
public fun TerraformNeed<LlmAccess.Settings>.openai(
    baseUrl: String? = null,
): Unit {
    if (!LlmAccess.Settings.supports("openai")) {
        throw IllegalArgumentException(
            "The 'openai' scheme is not registered on LlmAccess.Settings. " +
                "Add the ai-openai dependency and reference OpenAiLlmAccess.Companion."
        )
    }
    // The parser can't tell a scheme-less base URL from a legacy model id, so it would silently ignore it.
    require(baseUrl == null || "://" in baseUrl) { "baseUrl must include its scheme (e.g. https://), got '$baseUrl'" }
    val apiKey = TerraformNeed<String>(
        name = "${name}_openai_api_key",
        instructions = "OpenAI API key for the '$name' setting; create one at https://platform.openai.com/api-keys",
    )
    emitter.variable(apiKey)
    emitter.emit("variables") {
        "variable.${apiKey.name}" {
            "type" - "string"
            "sensitive" - true
        }
    }
    val url = buildString {
        append("openai://")
        if(baseUrl != null) append(baseUrl)
        append("?apiKey=\${var.${apiKey.name}}")
    }
    emitter.fulfillSetting(name, JsonPrimitive(url))
}
