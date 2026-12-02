package com.lightningkite.services.ai.bedrock

import com.lightningkite.services.ai.LlmAccess
import com.lightningkite.services.terraform.AwsPolicyStatement
import com.lightningkite.services.terraform.TerraformEmitterAws
import com.lightningkite.services.terraform.TerraformNeed
import com.lightningkite.services.terraform.TerraformProviderImport
import kotlinx.serialization.json.JsonPrimitive

/**
 * Regional prefixes indicating a cross-region inference profile.
 * Model IDs starting with these (e.g., "us.", "eu.") use the inference-profile
 * ARN format instead of foundation-model ARN format.
 */
private val inferenceProfilePrefixes = listOf("global.", "us.", "eu.", "ap.", "us-", "eu-", "ap-")

internal fun isInferenceProfile(modelId: String): Boolean =
    inferenceProfilePrefixes.any { modelId.startsWith(it) }

/**
 * Strips the regional prefix from an inference profile model ID.
 * E.g., "us.anthropic.claude-haiku-4-5-20251001-v1:0" -> "anthropic.claude-haiku-4-5-20251001-v1:0"
 */
internal fun getBaseModelId(modelId: String): String {
    for (prefix in inferenceProfilePrefixes) {
        if (modelId.startsWith(prefix)) return modelId.removePrefix(prefix)
    }
    return modelId
}

/**
 * Generates correct ARN(s) for a Bedrock model for IAM policies.
 *
 * - Foundation models: single ARN `arn:aws:bedrock:{region}::foundation-model/{modelId}`
 * - Inference profiles: two ARNs — one for the profile itself and one for the underlying
 *   foundation model with wildcard region (Bedrock routes internally). A global profile (`global.`) also needs the
 *   region-less foundation-model ARN, which is how Bedrock authorizes routing to any region.
 */
internal fun bedrockModelArns(modelId: String, region: String): List<String> =
    if (isInferenceProfile(modelId)) {
        val baseModelId = getBaseModelId(modelId)
        listOfNotNull(
            "arn:aws:bedrock:${region}:*:inference-profile/${modelId}",
            "arn:aws:bedrock:*::foundation-model/${baseModelId}",
            if (modelId.startsWith("global.")) "arn:aws:bedrock:::foundation-model/${baseModelId}" else null,
        )
    } else {
        listOf("arn:aws:bedrock:${region}::foundation-model/${modelId}")
    }

/**
 * Configures AWS Bedrock access for LLM inference.
 *
 * Bedrock is a fully managed service — this emits the `bedrock://?region=<region>` connection URL
 * and adds IAM policy statements for `InvokeModel` / `InvokeModelWithResponseStream` on [models].
 * The URL configures access only; pick the model per call with [com.lightningkite.services.ai.LlmModelId].
 *
 * **Model access must be manually enabled in the AWS Bedrock Console** before deployment;
 * this cannot be automated via Terraform.
 *
 * @param models Bedrock model IDs the deployment may invoke, used only to scope the IAM policy
 *   (e.g., `"anthropic.claude-sonnet-4-5-20250929-v1:0"`, `"amazon.nova-pro-v1:0"`,
 *   `"global.anthropic.claude-haiku-4-5-20251001-v1:0"` for inference profiles).
 * @param region AWS region. Defaults to emitter's applicationRegion.
 *
 * ```kotlin
 * context(emitter) {
 *     need<LlmAccess.Settings>("llm").awsBedrock(
 *         models = listOf("anthropic.claude-sonnet-4-5-20250929-v1:0", "amazon.nova-pro-v1:0")
 *     )
 * }
 * ```
 */
context(emitter: TerraformEmitterAws)
public fun TerraformNeed<LlmAccess.Settings>.awsBedrock(
    models: List<String>,
    region: String = emitter.applicationRegion,
): Unit {
    if (!LlmAccess.Settings.supports("bedrock")) {
        throw IllegalArgumentException(
            "The 'bedrock' scheme is not registered on LlmAccess.Settings. " +
                "Add the ai-bedrock dependency and reference BedrockLlmAccess.Companion."
        )
    }
    require(models.isNotEmpty()) {
        "awsBedrock needs at least one model id to grant InvokeModel on; an empty list would make an IAM statement with no resources."
    }

    emitter.fulfillSetting(name, JsonPrimitive("bedrock://?region=$region"))
    setOf(TerraformProviderImport.aws).forEach { emitter.require(it) }

    emitter.policyStatements += AwsPolicyStatement(
        action = listOf(
            "bedrock:InvokeModel",
            "bedrock:InvokeModelWithResponseStream"
        ),
        resource = models.flatMap { bedrockModelArns(it, region) }
    )
}
