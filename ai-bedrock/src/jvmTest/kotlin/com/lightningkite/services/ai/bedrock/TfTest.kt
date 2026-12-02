package com.lightningkite.services.ai.bedrock

import com.lightningkite.services.ai.LlmAccess
import com.lightningkite.services.terraform.TerraformNeed
import com.lightningkite.services.test.TerraformEmitterAwsTest
import com.lightningkite.services.test.assertPlannableAws
import kotlinx.serialization.json.jsonPrimitive
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class TfTest {
    init {
        BedrockLlmAccess.Companion
    }

    private fun emitter() = TerraformEmitterAwsTest(createTempDirectory().toFile(), "llm", LlmAccess.Settings.serializer())

    @Test
    fun testAwsBedrockFoundationModel() {
        assertPlannableAws<LlmAccess.Settings>("testAwsBedrockFoundation") {
            it.awsBedrock(models = listOf("anthropic.claude-sonnet-4-5-20250929-v1:0"))
        }
    }

    @Test
    fun testAwsBedrockInferenceProfile() {
        assertPlannableAws<LlmAccess.Settings>("testAwsBedrockInference") {
            it.awsBedrock(models = listOf("us.anthropic.claude-haiku-4-5"))
        }
    }

    @Test
    fun settingHasRegionOnly() {
        val emitter = emitter()
        with(emitter) {
            TerraformNeed<LlmAccess.Settings>("llm").awsBedrock(models = listOf("amazon.nova-pro-v1:0"), region = "eu-west-1")
        }
        assertEquals("bedrock://?region=eu-west-1", emitter.settings["llm"]!!.jsonPrimitive.content)
    }

    @Test
    fun policyCoversEveryModel() {
        val emitter = emitter()
        with(emitter) {
            TerraformNeed<LlmAccess.Settings>("llm").awsBedrock(
                models = listOf("amazon.nova-pro-v1:0", "global.anthropic.claude-haiku-5-5"),
                region = "us-west-2",
            )
        }
        assertEquals(
            listOf(
                "arn:aws:bedrock:us-west-2::foundation-model/amazon.nova-pro-v1:0",
                "arn:aws:bedrock:us-west-2:*:inference-profile/global.anthropic.claude-haiku-5-5",
                "arn:aws:bedrock:*::foundation-model/anthropic.claude-haiku-5-5",
                "arn:aws:bedrock:::foundation-model/anthropic.claude-haiku-5-5",
            ),
            emitter.policyStatements.single().resource,
        )
    }

    @Test
    fun emptyModelListThrows() {
        with(emitter()) {
            assertFailsWith<IllegalArgumentException> {
                TerraformNeed<LlmAccess.Settings>("llm").awsBedrock(models = emptyList())
            }
        }
    }

    @Test
    fun globalInferenceProfileArns() {
        assertEquals(
            listOf(
                "arn:aws:bedrock:us-west-2:*:inference-profile/global.anthropic.claude-haiku-5-5",
                "arn:aws:bedrock:*::foundation-model/anthropic.claude-haiku-5-5",
                "arn:aws:bedrock:::foundation-model/anthropic.claude-haiku-5-5",
            ),
            bedrockModelArns("global.anthropic.claude-haiku-5-5", "us-west-2"),
        )
    }
}
