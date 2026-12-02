package com.lightningkite.services.ai.anthropic

import com.lightningkite.services.ai.LlmAccess
import com.lightningkite.services.terraform.TerraformEmitter
import com.lightningkite.services.terraform.TerraformNeed
import kotlinx.serialization.json.JsonPrimitive

/**
 * Configures Anthropic API access, with the API key supplied as a Terraform variable.
 *
 * Declares a sensitive variable named `<need name>_anthropic_api_key`.  The deployment's secret
 * source provides its value at apply time, so the key never appears in code or generated Terraform.
 *
 * ```kotlin
 * context(emitter) {
 *     need<LlmAccess.Settings>("llm").anthropic()
 *     // then set `llm_anthropic_api_key` in the secret source
 * }
 * ```
 *
 * Pick the model per call with [com.lightningkite.services.ai.LlmModelId]; these settings are access only.
 */
context(emitter: TerraformEmitter)
public fun TerraformNeed<LlmAccess.Settings>.anthropic(): Unit {
    if (!LlmAccess.Settings.supports("anthropic")) {
        throw IllegalArgumentException(
            "The 'anthropic' scheme is not registered on LlmAccess.Settings. " +
                "Add the ai-anthropic dependency and reference AnthropicLlmAccess.Companion."
        )
    }
    val apiKey = TerraformNeed<String>(
        name = "${name}_anthropic_api_key",
        instructions = "Anthropic API key for the '$name' setting; create one at https://console.anthropic.com/settings/keys",
    )
    emitter.variable(apiKey)
    emitter.emit("variables") {
        "variable.${apiKey.name}" {
            "type" - "string"
            "sensitive" - true
        }
    }
    emitter.fulfillSetting(name, JsonPrimitive("anthropic://?apiKey=\${var.${apiKey.name}}"))
}
