package com.lightningkite.services.ai.ollama

import com.lightningkite.services.ai.LlmAccess
import com.lightningkite.services.terraform.TerraformEmitter
import com.lightningkite.services.terraform.TerraformNeed
import kotlinx.serialization.json.JsonPrimitive

/**
 * Configures Ollama access for LLM inference.
 *
 * Ollama is self-hosted and requires no API keys or cloud resources.
 * This simply generates the `ollama://?baseUrl=<url>` settings URL.  Pick the model per call with
 * [com.lightningkite.services.ai.LlmModelId]; these settings are access only.
 *
 * ```kotlin
 * context(emitter) {
 *     need<LlmAccess.Settings>("llm").ollama()
 *
 *     // Or with a remote Ollama server:
 *     need<LlmAccess.Settings>("llm").ollama(baseUrl = "http://ollama.internal:11434")
 * }
 * ```
 *
 * @param baseUrl Ollama server URL. Defaults to `http://localhost:11434`.
 */
context(emitter: TerraformEmitter)
public fun TerraformNeed<LlmAccess.Settings>.ollama(
    baseUrl: String = "http://localhost:11434",
): Unit {
    if (!LlmAccess.Settings.supports("ollama")) {
        throw IllegalArgumentException(
            "The 'ollama' scheme is not registered on LlmAccess.Settings. " +
                "Add the ai-ollama dependency and reference OllamaLlmAccess.Companion."
        )
    }
    emitter.fulfillSetting(name, JsonPrimitive("ollama://?baseUrl=$baseUrl"))
}
