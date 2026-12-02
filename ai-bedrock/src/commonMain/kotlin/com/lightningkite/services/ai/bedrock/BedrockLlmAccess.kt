package com.lightningkite.services.ai.bedrock

import com.lightningkite.services.data.HealthStatus
import com.lightningkite.services.SettingContext
import com.lightningkite.services.ai.LlmAccess
import com.lightningkite.services.ai.LlmAttachment
import com.lightningkite.services.ai.LlmException
import com.lightningkite.services.ai.LlmMessage
import com.lightningkite.services.ai.LlmModelId
import com.lightningkite.services.ai.LlmModelInfo
import com.lightningkite.services.ai.LlmPart
import com.lightningkite.services.ai.LlmPrompt
import com.lightningkite.services.ai.LlmStopReason
import com.lightningkite.services.ai.LlmStreamEvent
import com.lightningkite.services.ai.LlmUsage
import com.lightningkite.services.http.client
import io.ktor.client.HttpClient
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.accept
import io.ktor.client.request.prepareGet
import io.ktor.client.request.preparePost
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.URLProtocol
import io.ktor.http.Url
import io.ktor.http.contentLength
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import io.github.oshai.kotlinlogging.KotlinLogging
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.readAvailable
import io.ktor.utils.io.readBuffer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.JsonObject
import kotlinx.io.readByteArray
import kotlinx.serialization.modules.SerializersModule
import kotlin.io.encoding.Base64
import kotlin.time.Clock

/**
 * [LlmAccess] implementation that talks directly to Amazon Bedrock's Converse API over raw
 * ktor HTTP. AWS SigV4 signing, event-stream parsing, and credential resolution are all
 * implemented in common-platform Kotlin — no AWS SDK, no Koog — so this class works on every
 * target supported by ktor-client-cio: JVM, Android, iOS, macOS, and JS.
 *
 * @property region AWS region the Bedrock endpoint lives in. Determines the URL host and the
 *   signing scope; must match the region where your model access has been granted.
 * @property credentialsProvider supplies credentials for signing, consulted once per request
 *   so refreshable (STS / SSO / assume-role / IMDS) sources can rotate expiring credentials.
 *   Use the [AwsCredentials] secondary constructor for a fixed key pair.
 * @property clock Source of "now" for signatures. Exposed primarily for deterministic tests.
 * @property downloadUrlAttachments when true, each [LlmAttachment.Url] in a prompt is downloaded (https only, no
 *   redirects, at most 25 MB) and sent as bytes, since Bedrock can't fetch links itself; a failed download is sent as
 *   [LlmAttachment.notSentNote]. When false, URL attachments are always sent as that note.
 *   Security: this makes the server fetch whatever link the prompt contains, including links to internal
 *   hosts (server-side request forgery). Enable it only when attachment URLs come from trusted sources.
 * @property httpClient sends the Bedrock requests and the attachment downloads.
 */
public class BedrockLlmAccess(
    override val name: String,
    override val context: SettingContext,
    public val region: String,
    private val credentialsProvider: AwsCredentialsProvider,
    private val clock: AmzDateClock = AmzDateClock.Default,
    public val downloadUrlAttachments: Boolean = false,
    private val httpClient: HttpClient = client,
) : LlmAccess {

    /**
     * Convenience constructor for a fixed key pair. Equivalent to passing
     * `AwsCredentialsProvider.static(credentials)`. Existing callers that supplied static
     * credentials keep compiling unchanged.
     */
    public constructor(
        name: String,
        context: SettingContext,
        region: String,
        credentials: AwsCredentials,
        clock: AmzDateClock = AmzDateClock.Default,
        downloadUrlAttachments: Boolean = false,
        httpClient: HttpClient = client,
    ) : this(name, context, region, AwsCredentialsProvider.static(credentials), clock, downloadUrlAttachments, httpClient)

    private val module: SerializersModule get() = context.internalSerializersModule

    private val host: String = "bedrock-runtime.$region.amazonaws.com"

    override suspend fun getModels(): List<LlmModelInfo> = KNOWN_MODELS.map { it.copy(id = it.id.copy(access = name)) }

    override suspend fun stream(model: LlmModelId, prompt: LlmPrompt): Flow<LlmStreamEvent> = flow {
        try {
            val sent = if (downloadUrlAttachments) withUrlsDownloaded(model, prompt) else prompt
            val body = BedrockWire.buildRequestBody(model.id, sent, module).toString().encodeToByteArray()
            // Two forms of the path: the wire path keeps the model id's literal ':' (what we
            // actually PUT on the socket), while the signing path percent-encodes it to %3A.
            // AWS recomputes its canonical request by URI-encoding each segment of the path it
            // receives, so a literal ':' on the wire becomes %3A in AWS's canonical request —
            // that is the value we must sign. Encoding the wire path too would risk AWS double-
            // encoding the '%' to %253A, so we deliberately keep the two separate.
            val wirePath = "/model/${model.id}/converse-stream"
            val signingPath = "/model/${encodePathSegment(model.id)}/converse-stream"
            val amzDate = clock.nowAmzDate()
            // Resolved per-request so refreshable providers (STS/SSO/assume-role) can rotate
            // expiring credentials between calls.
            val credentials = credentialsProvider.resolve()

            val signed = SigV4.signHeaders(
                method = "POST",
                host = host,
                path = signingPath,
                query = "",
                headers = mapOf("content-type" to "application/json"),
                body = body,
                credentials = credentials,
                region = region,
                service = "bedrock",
                amzDate = amzDate,
                includeContentSha256Header = true,
            )

            httpClient.preparePost("https://$host$wirePath") {
                contentType(ContentType.Application.Json)
                accept(ContentType("application", "vnd.amazon.eventstream"))
                addSigned(signed)
                setBody(body)
            }.execute { response ->
                if (!response.status.isSuccess()) {
                    val bodyText = response.bodyAsText()
                    val (awsType, awsMessage) = BedrockWire.parseAwsErrorBody(bodyText)
                    throw mapBedrockError(
                        type = awsType,
                        message = awsMessage ?: bodyText.take(500),
                        status = response.status,
                        modelId = model,
                    )
                }
                // Captured so a truncation error can name the HTTP framing (chunked vs fixed
                // length distinguishes a dropped connection from an intentional server close) and
                // the AWS request id (lets the failure be correlated in CloudTrail/Bedrock logs).
                val responseInfo = "status=${response.status.value}, " +
                    "transferEncoding=${response.headers["Transfer-Encoding"]}, " +
                    "contentLength=${response.headers["Content-Length"]}, " +
                    "amznRequestId=${response.headers["x-amzn-RequestId"]}"
                collectBedrockStream(response.bodyAsChannel(), model, responseInfo) { emit(it) }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: LlmException) {
            throw e
        } catch (e: Throwable) {
            // DNS/TCP/TLS/read-timeout and SigV4-signer failures surface here; wrap as Transport so
            // callers can retry without digging through ktor/JDK-specific exception hierarchies.
            throw LlmException.Transport(e.message ?: "Transport failure", e)
        }
    }

    // A public link could redirect to an internal host, so downloads don't follow redirects.
    private val downloadClient: HttpClient = httpClient.config { followRedirects = false }

    private suspend fun withUrlsDownloaded(model: LlmModelId, prompt: LlmPrompt): LlmPrompt {
        val sendable = BedrockWire.mediaTypes(model.id)
        suspend fun downloaded(part: LlmPart.ContentOnly): LlmPart.ContentOnly {
            val attachment = (part as? LlmPart.Attachment)?.attachment as? LlmAttachment.Url ?: return part
            // Not worth fetching what would be sent as a note anyway.
            if (sendable.none { it.accepts(attachment.mediaType) }) return part
            val sent = try {
                check(Url(attachment.url).protocol == URLProtocol.HTTPS) { "only https links are downloaded" }
                downloadClient.prepareGet(attachment.url).execute { response ->
                    check(response.status.isSuccess()) { "the server answered ${response.status}" }
                    val declaredLength = response.contentLength()
                    check(declaredLength == null || declaredLength <= MAX_DOWNLOAD_BYTES) {
                        "Content-Length $declaredLength is over $MAX_DOWNLOAD_BYTES bytes"
                    }
                    val body = response.bodyAsChannel().readBuffer(MAX_DOWNLOAD_BYTES + 1)
                    check(body.size <= MAX_DOWNLOAD_BYTES) { "the body is over $MAX_DOWNLOAD_BYTES bytes" }
                    LlmAttachment.Base64(attachment.mediaType, Base64.encode(body.readByteArray()))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                downloadLogger.warn(e) { "Couldn't download the ${attachment.mediaType} attachment at ${attachment.url}; sending a note instead." }
                attachment
            }
            return LlmPart.Attachment(sent)
        }
        // The system prompt is left alone: Bedrock takes only text there, so its attachments become notes regardless.
        return prompt.copy(
            messages = prompt.messages.map { message ->
                when (message) {
                    is LlmMessage.User -> message.copy(parts = message.parts.map { downloaded(it) })
                    is LlmMessage.ToolResult -> message.copy(parts = message.parts.map { downloaded(it) })
                    is LlmMessage.Agent -> message.copy(parts = message.parts.map { if (it is LlmPart.ContentOnly) downloaded(it) else it })
                }
            },
        )
    }

    private fun HttpRequestBuilder.addSigned(signed: Map<String, String>) {
        for ((k, v) in signed) headers.append(k, v)
    }

    override suspend fun healthCheck(): HealthStatus {
        // No cheap read-only Bedrock endpoint is reachable via our SigV4 code without extra
        // IAM permissions the caller may not have. Return OK so the service starts; real
        // errors surface when the first call is made. If the region was nonsense we already
        // would have failed at URL-parse time.
        return HealthStatus(HealthStatus.Level.OK)
    }

    /**
     * Registers the `bedrock://` scheme on [LlmAccess.Settings].  Code that only has a settings URL
     * (e.g. from config) must reference `BedrockLlmAccess.Companion` once at startup.
     *
     * The URL configures access only (credentials, region); pick the model per call with [LlmModelId].
     *
     * - `bedrock://?region=us-west-2` — credentials come from the default chain
     *   (env vars `AWS_ACCESS_KEY_ID` / `AWS_SECRET_ACCESS_KEY` / `AWS_SESSION_TOKEN`).
     * - `bedrock://<accessKeyId>:<secretKey>@?region=us-west-2` — static credentials
     *   baked into the URL. Both fields support `${ENV_VAR}` expansion.
     * - `bedrock://<profileName>@?region=us-west-2` — reads `~/.aws/credentials` for
     *   the named profile (JVM only; other targets throw).
     *
     * If `region` is not given, `AWS_REGION` is consulted, then `us-east-1` as a last resort.
     * Add `downloadUrlAttachments=true` to the query to enable [BedrockLlmAccess.downloadUrlAttachments].
     *
     * A legacy `bedrock://<model-id>?...` URL (optionally prefixed with credentials) still loads;
     * the model id is ignored.
     */
    public companion object {
        public const val SERVICE_NAME: String = "bedrock"

        init {
            // Registering the same scheme twice throws, which would be fatal if classloading
            // reached us from multiple paths (tests + live code).
            if (!LlmAccess.Settings.supports("bedrock")) {
                LlmAccess.Settings.register("bedrock") { name, url, context ->
                    val params = parseUrlParams(url)
                    val region = params["region"]?.let(::resolveEnvVars)
                        ?: getEnv("AWS_REGION")
                        ?: "us-east-1"
                    BedrockLlmAccess(
                        name = name,
                        context = context,
                        region = region,
                        credentialsProvider = parseAuthority(url.substringAfter("://", "").substringBefore("?")),
                        downloadUrlAttachments = params["downloadUrlAttachments"]?.toBooleanStrictOrNull() ?: false,
                    )
                }
            }
        }

        /**
         * Split the URL authority ("userinfo@model-id", "userinfo@" or just "model-id"/"") into a
         * credentials provider. The model id portion, if present, is ignored.
         *
         * Credentials for the static/env/profile shapes are resolved eagerly here (so a bad URL fails
         * fast at settings-instantiation) and wrapped as a non-refreshing static provider. Refreshable
         * providers are the domain of the JVM-only `ai-bedrock-aws-sdk` module.
         */
        private fun parseAuthority(authority: String): AwsCredentialsProvider {
            val credentials = if (authority.contains("@")) {
                val userInfo = authority.substringBefore("@")
                if (userInfo.contains(":")) {
                    val accessKey = resolveEnvVars(userInfo.substringBefore(":"))
                    val secretKey = resolveEnvVars(userInfo.substringAfter(":"))
                    AwsCredentials(accessKey, secretKey)
                } else {
                    loadProfileCredentials(userInfo)
                }
            } else {
                resolveDefaultChain()
            }
            return AwsCredentialsProvider.static(credentials)
        }

        /**
         * Builds `bedrock://` access settings.  Pick the model per call with [LlmModelId].
         *
         * @param region AWS region to send requests to; must be where your model access is granted.
         * @param accessKeyId when non-null, embedded in the URL as static credentials. Use the
         *   `${VAR_NAME}` syntax inside to pull from the environment.
         * @param secretAccessKey paired with [accessKeyId] — mandatory when [accessKeyId] is set.
         * @param profile alternative to static creds: reference a profile from `~/.aws/credentials`
         *   (JVM only).
         * @param downloadUrlAttachments see [BedrockLlmAccess.downloadUrlAttachments]; it lets prompts make the server fetch
         *   any link (server-side request forgery), so enable it only when attachment URLs come from trusted sources.
         */
        public fun LlmAccess.Settings.Companion.bedrock(
            region: String? = null,
            accessKeyId: String? = null,
            secretAccessKey: String? = null,
            profile: String? = null,
            downloadUrlAttachments: Boolean = false,
        ): LlmAccess.Settings {
            require(accessKeyId == null || profile == null) {
                "Specify either (accessKeyId, secretAccessKey) or profile — not both."
            }
            require((accessKeyId == null) == (secretAccessKey == null)) {
                "accessKeyId and secretAccessKey must be provided together."
            }
            val authority = when {
                accessKeyId != null -> "$accessKeyId:$secretAccessKey@"
                profile != null -> "$profile@"
                else -> ""
            }
            val params = buildList {
                region?.let { add("region=$it") }
                if (downloadUrlAttachments) add("downloadUrlAttachments=true")
            }
            val query = if (params.isEmpty()) "" else "?" + params.joinToString("&")
            return LlmAccess.Settings("bedrock://$authority$query")
        }

        /**
         * Locally-curated Bedrock model list used by [getModels]. Prices are USD per million
         * tokens; Claude is listed by its `global.` inference profile, which is invocable in every
         * region and priced like Anthropic's own API (regional profiles cost 10% more).
         * [LlmModelInfo.roughIntelligenceRanking] is subjective and will rot — refresh whenever
         * this list is updated.
         *
         * The full Bedrock catalogue is large and regional; we include the Claude, Nova, and
         * Llama models most users of this library actually pick. [LlmModelInfo.supportedMediaTypes] is what the wire sends.
         */
        public val KNOWN_MODELS: List<LlmModelInfo> = listOf(
            LlmModelInfo(
                id = LlmModelId("global.anthropic.claude-fable-5-1"),
                name = "Claude Fable 5.1",
                description = "Anthropic's most capable widely released model; the hardest reasoning and long-horizon agent work.",
                usdPerMillionInputTokens = 10.0,
                usdPerMillionOutputTokens = 50.0,
                usdPerMillionCacheWriteTokens = 12.5,
                usdPerMillionCacheReadTokens = 0.25,
                roughIntelligenceRanking = 1.0,
                supportsToolCalling = true,
                supportsReasoning = true,
                maxContextTokens = 1_000_000,
                maxOutputTokens = 128_000,
            ),
            LlmModelInfo(
                id = LlmModelId("global.anthropic.claude-fable-5"),
                name = "Claude Fable 5",
                description = "Previous Fable; same tier and price as Fable 5.1.",
                usdPerMillionInputTokens = 10.0,
                usdPerMillionOutputTokens = 50.0,
                usdPerMillionCacheWriteTokens = 12.5,
                usdPerMillionCacheReadTokens = 1.0,
                roughIntelligenceRanking = 0.98,
                supportsToolCalling = true,
                supportsReasoning = true,
                maxContextTokens = 1_000_000,
                maxOutputTokens = 128_000,
            ),
            LlmModelInfo(
                id = LlmModelId("global.anthropic.claude-opus-5-5"),
                name = "Claude Opus 5.5",
                description = "Current Opus; strong reasoning, coding and agent work below Fable's price.",
                usdPerMillionInputTokens = 4.0,
                usdPerMillionOutputTokens = 20.0,
                usdPerMillionCacheWriteTokens = 5.0,
                usdPerMillionCacheReadTokens = 0.20,
                roughIntelligenceRanking = 0.97,
                supportsToolCalling = true,
                supportsReasoning = true,
                maxContextTokens = 1_000_000,
                maxOutputTokens = 128_000,
            ),
            LlmModelInfo(
                id = LlmModelId("global.anthropic.claude-opus-5"),
                name = "Claude Opus 5",
                description = "Previous Opus.",
                usdPerMillionInputTokens = 5.0,
                usdPerMillionOutputTokens = 25.0,
                usdPerMillionCacheWriteTokens = 6.25,
                usdPerMillionCacheReadTokens = 0.50,
                roughIntelligenceRanking = 0.95,
                supportsToolCalling = true,
                supportsReasoning = true,
                maxContextTokens = 1_000_000,
                maxOutputTokens = 128_000,
            ),
            LlmModelInfo(
                id = LlmModelId("global.anthropic.claude-opus-4-8"),
                name = "Claude Opus 4.8",
                description = "Older Opus.",
                usdPerMillionInputTokens = 5.0,
                usdPerMillionOutputTokens = 25.0,
                usdPerMillionCacheWriteTokens = 6.25,
                usdPerMillionCacheReadTokens = 0.50,
                roughIntelligenceRanking = 0.92,
                supportsToolCalling = true,
                supportsReasoning = true,
                maxContextTokens = 1_000_000,
                maxOutputTokens = 128_000,
            ),
            LlmModelInfo(
                id = LlmModelId("global.anthropic.claude-opus-4-7"),
                name = "Claude Opus 4.7",
                description = "Older Opus.",
                usdPerMillionInputTokens = 5.0,
                usdPerMillionOutputTokens = 25.0,
                usdPerMillionCacheWriteTokens = 6.25,
                usdPerMillionCacheReadTokens = 0.50,
                roughIntelligenceRanking = 0.91,
                supportsToolCalling = true,
                supportsReasoning = true,
                maxContextTokens = 1_000_000,
                maxOutputTokens = 128_000,
            ),
            LlmModelInfo(
                id = LlmModelId("global.anthropic.claude-opus-4-6-v1"),
                name = "Claude Opus 4.6",
                description = "Older Opus.",
                usdPerMillionInputTokens = 5.0,
                usdPerMillionOutputTokens = 25.0,
                usdPerMillionCacheWriteTokens = 6.25,
                usdPerMillionCacheReadTokens = 0.50,
                roughIntelligenceRanking = 0.90,
                supportsToolCalling = true,
                supportsReasoning = true,
                maxContextTokens = 1_000_000,
                maxOutputTokens = 128_000,
            ),
            LlmModelInfo(
                id = LlmModelId("global.anthropic.claude-opus-4-5-20251101-v1:0"),
                name = "Claude Opus 4.5",
                description = "Older Opus; thinks to a token budget.",
                usdPerMillionInputTokens = 5.0,
                usdPerMillionOutputTokens = 25.0,
                usdPerMillionCacheWriteTokens = 6.25,
                usdPerMillionCacheReadTokens = 0.50,
                roughIntelligenceRanking = 0.88,
                supportsToolCalling = true,
                supportsReasoning = true,
            ),
            LlmModelInfo(
                id = LlmModelId("global.anthropic.claude-sonnet-5-5"),
                name = "Claude Sonnet 5.5",
                description = "Current Sonnet; fast and capable for everyday coding, agent and business work.",
                usdPerMillionInputTokens = 2.0,
                usdPerMillionOutputTokens = 10.0,
                usdPerMillionCacheWriteTokens = 2.5,
                usdPerMillionCacheReadTokens = 0.10,
                roughIntelligenceRanking = 0.93,
                supportsToolCalling = true,
                supportsReasoning = true,
                maxContextTokens = 1_000_000,
                maxOutputTokens = 128_000,
            ),
            LlmModelInfo(
                id = LlmModelId("global.anthropic.claude-sonnet-5"),
                name = "Claude Sonnet 5",
                description = "Previous Sonnet.",
                usdPerMillionInputTokens = 2.0,
                usdPerMillionOutputTokens = 10.0,
                usdPerMillionCacheWriteTokens = 2.5,
                usdPerMillionCacheReadTokens = 0.20,
                roughIntelligenceRanking = 0.90,
                supportsToolCalling = true,
                supportsReasoning = true,
                maxContextTokens = 1_000_000,
                maxOutputTokens = 128_000,
            ),
            LlmModelInfo(
                id = LlmModelId("global.anthropic.claude-sonnet-4-6"),
                name = "Claude Sonnet 4.6",
                description = "Older Sonnet.",
                usdPerMillionInputTokens = 3.0,
                usdPerMillionOutputTokens = 15.0,
                usdPerMillionCacheWriteTokens = 3.75,
                usdPerMillionCacheReadTokens = 0.30,
                roughIntelligenceRanking = 0.87,
                supportsToolCalling = true,
                supportsReasoning = true,
                maxContextTokens = 1_000_000,
                maxOutputTokens = 128_000,
            ),
            LlmModelInfo(
                id = LlmModelId("global.anthropic.claude-sonnet-4-5-20250929-v1:0"),
                name = "Claude Sonnet 4.5",
                description = "Deprecated; retires 2026-11-30.",
                usdPerMillionInputTokens = 3.0,
                usdPerMillionOutputTokens = 15.0,
                usdPerMillionCacheWriteTokens = 3.75,
                usdPerMillionCacheReadTokens = 0.30,
                roughIntelligenceRanking = 0.85,
                supportsToolCalling = true,
                supportsReasoning = true,
                maxContextTokens = 200_000,
            ),
            LlmModelInfo(
                id = LlmModelId("global.anthropic.claude-haiku-5-5"),
                name = "Claude Haiku 5.5",
                description = "Current Haiku; fast and very cheap. Prices are for prompts up to 100K tokens; longer prompts cost 5x.",
                usdPerMillionInputTokens = 0.10,
                usdPerMillionOutputTokens = 0.50,
                usdPerMillionCacheWriteTokens = 0.125,
                usdPerMillionCacheReadTokens = 0.01,
                roughIntelligenceRanking = 0.85,
                supportsToolCalling = true,
                supportsReasoning = true,
                maxContextTokens = 1_000_000,
                maxOutputTokens = 128_000,
            ),
            LlmModelInfo(
                id = LlmModelId("global.anthropic.claude-haiku-4-5-20251001-v1:0"),
                name = "Claude Haiku 4.5",
                description = "Previous Haiku; thinks to a token budget.",
                usdPerMillionInputTokens = 1.0,
                usdPerMillionOutputTokens = 5.0,
                usdPerMillionCacheWriteTokens = 1.25,
                usdPerMillionCacheReadTokens = 0.10,
                roughIntelligenceRanking = 0.75,
                supportsToolCalling = true,
                supportsReasoning = true,
                maxContextTokens = 200_000,
                maxOutputTokens = 64_000,
            ),
            LlmModelInfo(
                id = LlmModelId("amazon.nova-pro-v1:0"),
                name = "Amazon Nova Pro",
                description = "Amazon's top-tier Nova model; good balance of capability and price.",
                usdPerMillionInputTokens = 0.80,
                usdPerMillionOutputTokens = 3.20,
                roughIntelligenceRanking = 0.80,
                supportsToolCalling = true,
                maxContextTokens = 300_000,
                maxOutputTokens = 10_000,
            ),
            LlmModelInfo(
                id = LlmModelId("amazon.nova-lite-v1:0"),
                name = "Amazon Nova Lite",
                description = "Amazon Nova at a lower price tier.",
                usdPerMillionInputTokens = 0.06,
                usdPerMillionOutputTokens = 0.24,
                roughIntelligenceRanking = 0.65,
                supportsToolCalling = true,
                maxContextTokens = 300_000,
                maxOutputTokens = 5120,
            ),
            LlmModelInfo(
                id = LlmModelId("amazon.nova-micro-v1:0"),
                name = "Amazon Nova Micro",
                description = "Cheapest Nova; for short, high-volume calls.",
                usdPerMillionInputTokens = 0.035,
                usdPerMillionOutputTokens = 0.14,
                roughIntelligenceRanking = 0.50,
                supportsToolCalling = true,
                maxContextTokens = 128_000,
                maxOutputTokens = 5120,
            ),
            LlmModelInfo(
                id = LlmModelId("meta.llama4-maverick-v1:0"),
                name = "Meta Llama 4 Maverick",
                description = "Meta's flagship open-weight MoE model (402B).",
                usdPerMillionInputTokens = 0.50,
                usdPerMillionOutputTokens = 0.77,
                roughIntelligenceRanking = 0.90,
                supportsToolCalling = true,
                maxContextTokens = 1_000_000,
                maxOutputTokens = 32_768,
            ),
            LlmModelInfo(
                id = LlmModelId("meta.llama4-scout-v1:0"),
                name = "Meta Llama 4 Scout",
                description = "Meta's lightweight MoE model (109B) with 10M context.",
                usdPerMillionInputTokens = 0.27,
                usdPerMillionOutputTokens = 0.36,
                roughIntelligenceRanking = 0.75,
                supportsToolCalling = true,
                maxContextTokens = 10_000_000,
                maxOutputTokens = 32_768,
            ),
            LlmModelInfo(
                id = LlmModelId("meta.llama3-3-70b-instruct-v1:0"),
                name = "Meta Llama 3.3 70B",
                description = "Legacy mid-size Llama 3 on Bedrock.",
                usdPerMillionInputTokens = 0.72,
                usdPerMillionOutputTokens = 0.72,
                roughIntelligenceRanking = 0.70,
                supportsToolCalling = true,
                maxContextTokens = 128_000,
                maxOutputTokens = 4_096,
            ),
        ).map { it.copy(supportedMediaTypes = BedrockWire.mediaTypes(it.id.id)) }

        /**
         * [claude], a `global.` Claude profile from [KNOWN_MODELS], as the profile that keeps requests inside
         * [geography], e.g. for data residency. Regional profiles cost 10% more than global ones.
         * Not every model has a profile in every geography; Bedrock rejects the call if this one doesn't.
         */
        public fun regionalClaude(claude: LlmModelInfo, geography: BedrockGeography): LlmModelInfo {
            val globalId = claude.id.id
            require(globalId.startsWith("global.anthropic.")) { "Not a global Claude profile: $globalId" }
            val premium = 1.1
            return claude.copy(
                id = claude.id.copy(id = geography.prefix + globalId.removePrefix("global")),
                name = "${claude.name} (${geography.name})",
                usdPerMillionInputTokens = claude.usdPerMillionInputTokens * premium,
                usdPerMillionOutputTokens = claude.usdPerMillionOutputTokens * premium,
                usdPerMillionCacheWriteTokens = claude.usdPerMillionCacheWriteTokens?.times(premium),
                usdPerMillionCacheReadTokens = claude.usdPerMillionCacheReadTokens?.times(premium),
            )
        }
    }
}

/** A Bedrock cross-region inference geography, by the prefix its profile ids start with. */
public enum class BedrockGeography(public val prefix: String) {
    US("us"),
    EU("eu"),
    APAC("apac"),
    AU("au"),
    JP("jp"),
}

private val bedrockStreamLogger = KotlinLogging.logger("BedrockStream")

private val downloadLogger = KotlinLogging.logger("BedrockAttachmentDownload")

private const val MAX_DOWNLOAD_BYTES = 25 * 1024 * 1024

private const val BEDROCK_STREAM_CHUNK_SIZE = 8192

/**
 * Read a Bedrock ConverseStream response to completion and — critically — **fail if it was
 * truncated**. A well-formed ConverseStream always ends with a `messageStop` frame followed by a
 * `metadata` frame (the latter sets [BedrockStreamState.finished] and carries token usage).
 * Reaching end-of-stream without it means the connection was cut mid-response (commonly the HTTP
 * request timeout firing on a long generation). We throw [LlmException.Transport] rather than
 * fabricating a clean `Finished` over truncated content, which would silently hand callers a
 * partial answer with a bogus EndTurn/zero-usage result.
 *
 * Top-level and internal so the offline test suite can drive it against a canned
 * [ByteReadChannel] — including deliberately truncated byte sequences — with no network.
 */
internal suspend fun collectBedrockStream(
    channel: ByteReadChannel,
    model: LlmModelId?,
    responseInfo: String? = null,
    emit: suspend (LlmStreamEvent) -> Unit,
) {
    val state = BedrockStreamState()
    consumeBedrockEventStream(channel, state, model, emit)
    if (!state.finished) {
        // Two shapes to distinguish, both reported below:
        //  - trailingBytesBuffered > 0 → the connection was cut *inside* a frame (a hard mid-frame
        //    TCP truncation: dropped connection, proxy, or a socket/idle timeout).
        //  - trailingBytesBuffered == 0 → the body ended *cleanly between* frames without the
        //    terminal metadata frame (server closed early / sent no usage — not a client timeout).
        val cutShape =
            if (state.trailingBytesBuffered > 0) "cut mid-frame (${state.trailingBytesBuffered} trailing bytes buffered)"
            else "clean EOF between frames (no partial frame buffered)"
        throw LlmException.Transport(
            "Bedrock stream ended before its terminal metadata frame — the response was " +
                "truncated. Diagnostics: framesSeen=${state.framesSeen}, " +
                "lastEventType=${state.lastEventType}, bytesRead=${state.bytesRead}, $cutShape; " +
                "last stopReason=${state.stopReason}, partial usage " +
                "in=${state.inputTokens}/out=${state.outputTokens}" +
                (responseInfo?.let { "; response: $it" } ?: "") + ".",
        )
    }
}

/**
 * Pull bytes off [channel], feed them through [EventStreamParser], and dispatch each decoded
 * frame to [handleBedrockEvent]. Returns when the channel is exhausted or a terminal frame is
 * seen; completeness is enforced by the caller ([collectBedrockStream]).
 */
internal suspend fun consumeBedrockEventStream(
    channel: ByteReadChannel,
    state: BedrockStreamState,
    model: LlmModelId?,
    emit: suspend (LlmStreamEvent) -> Unit,
) {
    val parser = EventStreamParser()
    val chunk = ByteArray(BEDROCK_STREAM_CHUNK_SIZE)
    while (!channel.isClosedForRead) {
        val n = channel.readAvailable(chunk, 0, chunk.size)
        if (n <= 0) continue
        state.bytesRead += n
        parser.feed(chunk.copyOfRange(0, n))
        for (msg in parser.drain()) {
            state.framesSeen++
            state.lastEventType = msg.headers[":event-type"] ?: state.lastEventType
            bedrockStreamLogger.debug {
                "frame ${state.framesSeen} type=${state.lastEventType} " +
                    "msgType=${msg.headers[":message-type"]} payload=${msg.payload.decodeToString().take(180)}"
            }
            if (handleBedrockEvent(msg, state, model, emit)) return
        }
    }
    // Channel closed — dispatch anything still buffered (a final metadata frame flushed just
    // before the connection closed).
    for (msg in parser.drain()) {
        state.framesSeen++
        state.lastEventType = msg.headers[":event-type"] ?: state.lastEventType
        if (handleBedrockEvent(msg, state, model, emit)) return
    }
    // Anything still buffered here is an incomplete frame the connection was cut in the middle of.
    state.trailingBytesBuffered = parser.pending
}

/**
 * Dispatch a single decoded ConverseStream frame. Returns true once the stream has produced
 * its [LlmStreamEvent.Finished] frame and the caller should stop reading.
 *
 * Kept as a top-level internal so the test suite can feed it synthetic messages without an
 * HTTP client in the loop.
 */
internal suspend fun handleBedrockEvent(
    msg: EventStreamMessage,
    state: BedrockStreamState,
    model: LlmModelId? = null,
    emit: suspend (LlmStreamEvent) -> Unit,
): Boolean {
    val eventType = msg.headers[":event-type"] ?: return false
    val messageType = msg.headers[":message-type"]

    // Exceptions come through with :message-type=exception. Surface as a typed LlmException
    // so callers can branch on the subtype instead of parsing free-form messages. The
    // :exception-type header (when present) is the authoritative AWS error classifier.
    if (messageType == "exception") {
        val payloadText = msg.payload.decodeToString()
        val exceptionType = msg.headers[":exception-type"] ?: eventType
        val (bodyType, awsMessage) = BedrockWire.parseAwsErrorBody(payloadText)
        throw mapBedrockError(
            type = exceptionType.ifEmpty { bodyType },
            message = awsMessage ?: payloadText.take(500),
            modelId = model,
        )
    }

    val payload = runCatching {
        BedrockWire.jsonCodec.parseToJsonElement(msg.payload.decodeToString()) as? JsonObject
    }.getOrNull() ?: run {
        // Swallow (don't throw) so one malformed frame doesn't kill the whole stream, but log
        // so operators can spot protocol drift or a corrupted payload.
        bedrockStreamLogger.warn {
            "Dropping Bedrock stream frame with unparseable payload (event=$eventType): " +
                    msg.payload.decodeToString().take(200)
        }
        return false
    }

    return when (eventType) {
        "messageStart" -> false  // Role-only; nothing to emit.

        "contentBlockStart" -> {
            val index = payload.int("contentBlockIndex") ?: return false
            val start = payload.obj("start") ?: return false
            val toolUse = start.obj("toolUse")
            if (toolUse != null) {
                val id = toolUse.str("toolUseId") ?: return false
                val name = toolUse.str("name") ?: return false
                state.toolsInFlight[index] = ToolCallInProgress(id = id, name = name)
            }
            false
        }

        "contentBlockDelta" -> {
            val index = payload.int("contentBlockIndex") ?: return false
            val delta = payload.obj("delta") ?: return false
            val text = delta.str("text")
            if (text != null && text.isNotEmpty()) {
                emit(LlmStreamEvent.TextDelta(text))
            }
            val toolUseDelta = delta.obj("toolUse")
            if (toolUseDelta != null) {
                val fragment = toolUseDelta.str("input") ?: ""
                state.toolsInFlight[index]?.argsJson?.append(fragment)
            }
            // A reasoningContent delta is one of `text`, `signature` (once, ending a block), or `redactedContent`
            // (a whole redacted block).
            val reasoningDelta = delta.obj("reasoningContent")
            if (reasoningDelta != null) {
                val reasoningText = reasoningDelta.str("text")
                if (reasoningText != null && reasoningText.isNotEmpty()) {
                    emit(LlmStreamEvent.ReasoningDelta(reasoningText))
                }
                reasoningDelta.str("signature")?.let { emit(LlmStreamEvent.ReasoningDelta("", signature = it)) }
                reasoningDelta.str("redactedContent")?.let { emit(LlmStreamEvent.ReasoningDelta("", redactedData = it)) }
            }
            false
        }

        "contentBlockStop" -> {
            val index = payload.int("contentBlockIndex") ?: return false
            state.toolsInFlight.remove(index)?.let { call ->
                val args = call.argsJson.toString().ifEmpty { "{}" }
                emit(LlmStreamEvent.ToolCallEmitted(id = call.id, name = call.name, inputJson = args))
            }
            false
        }

        "messageStop" -> {
            state.stopReason = BedrockWire.parseStopReason(payload.str("stopReason"))
            false
        }

        "metadata" -> {
            payload.obj("usage")?.let { usage ->
                usage.int("inputTokens")?.let { state.inputTokens = it }
                usage.int("outputTokens")?.let { state.outputTokens = it }
                // Prompt-caching tokens are only reported by newer models (Claude 3.5 Sonnet,
                // Nova) on cache hits — absent on older models and cache misses.
                usage.int("cacheReadInputTokens")?.let { state.cacheReadTokens = it }
                usage.int("cacheWriteInputTokens")?.let { state.cacheWriteTokens = it }
            }
            state.finished = true
            emit(
                LlmStreamEvent.Finished(
                    stopReason = state.stopReason,
                    usage = state.usage(),
                ),
            )
            true
        }

        else -> false
    }
}

/**
 * URL-encode a single path segment per AWS's canonical URI rules: only RFC 3986 unreserved
 * characters (`A-Z a-z 0-9 - . _ ~`) pass through; everything else — including `:`, which
 * appears in every Bedrock model id's `:0` version suffix — is %-encoded in uppercase hex.
 *
 * The `:` MUST be encoded here: Bedrock is a normal (non-S3) SigV4 service, so AWS rebuilds
 * its canonical request by URI-encoding each path segment, turning `amazon.nova-lite-v1:0`
 * into `amazon.nova-lite-v1%3A0`. Signing the literal `:` produces a canonical request that
 * disagrees with AWS's and the signature is rejected. This value is used for signing only;
 * the wire URL keeps the literal `:` (see [BedrockLlmAccess.stream]).
 *
 * Uppercase hex digits are required by RFC 3986 percent-encoding (§2.1 recommends uppercase
 * for normalization); this is intentionally different from [sha256Hex], which uses lowercase
 * because AWS's canonical-request format specifies lowercase for the payload hash. Please do
 * not "unify" these — mismatching the case breaks SigV4 signatures.
 *
 * Known limitation: this handles plain Bedrock model ids like
 * `anthropic.claude-sonnet-4-5-20250929-v1:0` but NOT ARN-style inference-profile ids such as
 * `arn:aws:bedrock:us-east-1:123:inference-profile/us.anthropic.claude-…`. The `/` inside an
 * ARN would be percent-encoded here and Bedrock would reject the URL. Supporting inference
 * profiles requires a richer path construction and is left for future work.
 */
internal fun encodePathSegment(segment: String): String {
    val sb = StringBuilder(segment.length)
    for (b in segment.encodeToByteArray()) {
        val c = b.toInt().toChar()
        when {
            c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9' ||
                    c == '-' || c == '.' || c == '_' || c == '~' -> sb.append(c)
            else -> {
                sb.append('%')
                sb.append(HEX_UP[(b.toInt() ushr 4) and 0x0f])
                sb.append(HEX_UP[b.toInt() and 0x0f])
            }
        }
    }
    return sb.toString()
}

private val HEX_UP = "0123456789ABCDEF".toCharArray()

/**
 * Abstraction over "what time is it?" so tests can pin the timestamp used in SigV4
 * signatures (AWS test vectors require an exact `20150830T123600Z`-style value).
 */
public interface AmzDateClock {
    /** Return the current wall-clock timestamp formatted as `YYYYMMDDTHHMMSSZ`. */
    public fun nowAmzDate(): String

    public companion object {
        /**
         * Default clock: uses [Clock.System] and formats in UTC. Available on all KMP targets
         * via kotlinx-datetime.
         */
        public val Default: AmzDateClock = object : AmzDateClock {
            override fun nowAmzDate(): String {
                val now = Clock.System.now()
                val parts = now.toLocalDateTime(TimeZone.UTC)
                return buildString {
                    append(parts.year.toString().padStart(4, '0'))
                    append((parts.month.ordinal + 1).toString().padStart(2, '0'))
                    append(parts.day.toString().padStart(2, '0'))
                    append('T')
                    append(parts.hour.toString().padStart(2, '0'))
                    append(parts.minute.toString().padStart(2, '0'))
                    append(parts.second.toString().padStart(2, '0'))
                    append('Z')
                }
            }
        }
    }
}

/**
 * Parse URL query parameters into a map. Later duplicates win, matching the other LLM
 * provider adapters.
 */
private fun parseUrlParams(url: String): Map<String, String> {
    val queryString = url.substringAfter("?", "")
    if (queryString.isEmpty()) return emptyMap()
    return queryString.split("&")
        .mapNotNull { param ->
            val parts = param.split("=", limit = 2)
            if (parts.size == 2) parts[0] to parts[1] else null
        }
        .toMap()
}
