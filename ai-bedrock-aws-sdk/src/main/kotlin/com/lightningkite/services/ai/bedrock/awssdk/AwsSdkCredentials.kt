package com.lightningkite.services.ai.bedrock.awssdk

import com.lightningkite.services.ai.LlmAccess
import com.lightningkite.services.ai.bedrock.AwsCredentials
import com.lightningkite.services.ai.bedrock.AwsCredentialsProvider
import com.lightningkite.services.ai.bedrock.BedrockLlmAccess
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import software.amazon.awssdk.auth.credentials.AwsSessionCredentials
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider
import software.amazon.awssdk.auth.credentials.ProfileCredentialsProvider
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider as SdkAwsCredentialsProvider

/**
 * Adapt an AWS SDK credential provider to this library's [AwsCredentialsProvider], so the
 * pure-Kotlin [BedrockLlmAccess] signs with whatever the SDK resolves: environment variables,
 * static and `aws login` profiles, `credential_process`, container roles, and EC2 instance
 * metadata, with expiring credentials refreshed. SSO profiles additionally need
 * `software.amazon.awssdk:sso` and `ssooidc` on the classpath, and `role_arn` profiles need
 * `software.amazon.awssdk:sts`; without them the SDK throws when resolving such a profile.
 *
 * The SDK's `resolveCredentials()` can block on files or the network, so it runs on
 * [Dispatchers.IO]. It is invoked once per Bedrock request, so refreshed
 * credentials take effect on the next call.
 *
 * @param provider any AWS SDK credential provider; defaults to [DefaultCredentialsProvider],
 *   which walks the standard AWS credential chain exactly like the AWS CLI and SDKs.
 */
public fun awsSdkCredentials(
    provider: SdkAwsCredentialsProvider = DefaultCredentialsProvider.builder().build(),
): AwsCredentialsProvider = AwsCredentialsProvider {
    withContext(Dispatchers.IO) {
        val resolved = provider.resolveCredentials()
        AwsCredentials(
            accessKeyId = resolved.accessKeyId(),
            secretAccessKey = resolved.secretAccessKey(),
            sessionToken = (resolved as? AwsSessionCredentials)?.sessionToken(),
        )
    }
}

/**
 * Convenience for a single named profile from `~/.aws/credentials` / `~/.aws/config`, resolved
 * with the AWS SDK (so `aws login` and `credential_process` profiles work, unlike the built-in
 * static-only reader in `ai-bedrock`; see [awsSdkCredentials] for SSO and `role_arn`). Equivalent to
 * `awsSdkCredentials(ProfileCredentialsProvider.create(profile))`.
 */
public fun awsSdkProfileCredentials(profile: String): AwsCredentialsProvider =
    awsSdkCredentials(ProfileCredentialsProvider.create(profile))

/**
 * Registers the `bedrock-sdk://` scheme on [LlmAccess.Settings]: a [BedrockLlmAccess] whose credentials
 * come from the AWS SDK (see [awsSdkCredentials]), so no secret ever appears in the URL.  Code that
 * only has a settings URL (e.g. from config) must reference `BedrockSdkLlm` once at startup.
 *
 * URL shape: `bedrock-sdk://?region=<region>[&profile=<profile>][&downloadUrlAttachments=true]`.
 * The URL configures access only; pick the model per call with [com.lightningkite.services.ai.LlmModelId].
 * Anything between `://` and `?` is ignored, so legacy `bedrock-sdk://<model-id>?...` URLs still load.
 *
 * This module has no access class of its own (it builds ai-bedrock's [BedrockLlmAccess]), so the
 * registration lives on this object instead of a companion.
 */
public object BedrockSdkLlm {
    init {
        if (!LlmAccess.Settings.supports("bedrock-sdk")) {
            LlmAccess.Settings.register("bedrock-sdk") { name, url, context ->
                val params = parseUrlParams(url)
                val region = params["region"]
                    ?: System.getenv("AWS_REGION")
                    ?: "us-east-1"
                val provider = params["profile"]
                    ?.let(::awsSdkProfileCredentials)
                    ?: awsSdkCredentials()
                BedrockLlmAccess(
                    name = name,
                    context = context,
                    region = region,
                    credentialsProvider = provider,
                    downloadUrlAttachments = params["downloadUrlAttachments"]?.toBooleanStrictOrNull() ?: false,
                )
            }
        }
    }

    /**
     * Builds `bedrock-sdk://` access settings.
     *
     * @param region AWS region; falls back to `AWS_REGION`, then `us-east-1`.
     * @param profile optional named profile; when null the full default credential chain is used.
     * @param downloadUrlAttachments see [BedrockLlmAccess.downloadUrlAttachments]; it lets prompts make the server fetch
     *   any link (server-side request forgery), so enable it only when attachment URLs come from trusted sources.
     */
    public fun LlmAccess.Settings.Companion.bedrockSdk(
        region: String? = null,
        profile: String? = null,
        downloadUrlAttachments: Boolean = false,
    ): LlmAccess.Settings {
        val params = buildList {
            region?.let { add("region=$it") }
            profile?.let { add("profile=$it") }
            if (downloadUrlAttachments) add("downloadUrlAttachments=true")
        }
        val query = if (params.isEmpty()) "" else "?" + params.joinToString("&")
        return LlmAccess.Settings("bedrock-sdk://$query")
    }
}

/** Parse `?a=b&c=d` query parameters; later duplicates win. Empty map when there's no query. */
private fun parseUrlParams(url: String): Map<String, String> {
    val query = url.substringAfter("?", "")
    if (query.isEmpty()) return emptyMap()
    return query.split("&")
        .mapNotNull { param ->
            val parts = param.split("=", limit = 2)
            if (parts.size == 2) parts[0] to parts[1] else null
        }
        .toMap()
}
