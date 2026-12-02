package com.lightningkite.services.embedding.bedrock

import com.lightningkite.services.data.HealthStatus
import com.lightningkite.services.SettingContext
import com.lightningkite.services.database.Embedding
import com.lightningkite.services.embedding.EmbeddingException
import com.lightningkite.services.embedding.EmbeddingModelId
import com.lightningkite.services.embedding.EmbeddingModelInfo
import com.lightningkite.services.embedding.EmbeddingResult
import com.lightningkite.services.embedding.EmbeddingService
import com.lightningkite.services.embedding.EmbeddingUsage
import com.lightningkite.services.http.client
import io.github.oshai.kotlinlogging.KotlinLogging
import io.ktor.client.HttpClient
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.accept
import io.ktor.client.request.preparePost
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import kotlinx.coroutines.CancellationException
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Clock

private val logger = KotlinLogging.logger("BedrockEmbeddingService")

/**
 * [EmbeddingService] implementation that talks directly to Amazon Bedrock's invoke
 * endpoint over raw ktor HTTP with AWS SigV4 signing.
 *
 * Supports both Amazon Titan and Cohere embedding model families:
 * - Titan models: one text per request (internally loops for batches)
 * - Cohere models: native batch support
 *
 * @property region AWS region the Bedrock endpoint lives in.
 * @property credentialsProvider supplies credentials for signing, consulted once per request so refreshable sources can
 *   rotate expiring credentials. Use the [AwsCredentials] secondary constructor for a fixed key pair.
 * @property dimensions Vector length for models that let you choose one (Titan V2, Cohere Embed v4); null uses the
 *   model's default. Setting it for a model with a fixed length is an error.
 * @property httpClient sends the Bedrock requests.
 */
public class BedrockEmbeddingService(
    override val name: String,
    override val context: SettingContext,
    public val region: String,
    public val credentialsProvider: AwsCredentialsProvider,
    public val dimensions: Int? = null,
    private val httpClient: HttpClient = client,
) : EmbeddingService {

    public constructor(
        name: String,
        context: SettingContext,
        region: String,
        credentials: AwsCredentials,
        dimensions: Int? = null,
        httpClient: HttpClient = client,
    ) : this(name, context, region, AwsCredentialsProvider.static(credentials), dimensions, httpClient)

    private val host: String = "bedrock-runtime.$region.amazonaws.com"

    override suspend fun getModels(): List<EmbeddingModelInfo> =
        KNOWN_MODELS.map { it.copy(id = it.id.copy(access = name)) }

    override suspend fun embed(texts: List<String>, model: EmbeddingModelId): EmbeddingResult {
        if (texts.isEmpty()) {
            return EmbeddingResult(embeddings = emptyList(), usage = EmbeddingUsage(inputTokens = 0))
        }

        return try {
            val modelId = model.id
            // Cross-region inference profiles prefix the id (us.cohere.embed-v4:0), and an ARN wraps it further.
            when {
                "cohere." in modelId -> embedCohere(texts, modelId)
                else -> embedTitan(texts, modelId)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: EmbeddingException) {
            throw e
        } catch (e: Throwable) {
            throw EmbeddingException.Transport(e.message ?: "Transport failure", e)
        }
    }

    /**
     * Embed using a Titan model. Titan only accepts one text per request, so we loop
     * over each input and aggregate the results.
     */
    private suspend fun embedTitan(texts: List<String>, modelId: String): EmbeddingResult {
        val allEmbeddings = mutableListOf<Embedding>()
        var totalTokens = 0

        val v2 = modelId.contains("v2")
        require(v2 || dimensions == null) { "$modelId has a fixed vector length; dimensions must not be set" }
        for (text in texts) {
            val body = if (v2)
                buildTitanV2RequestBody(text, dimensions)
            else
                buildTitanV1RequestBody(text)

            val responseBody = invokeModel(modelId, body)
            val parsed = parseTitanResponse(responseBody)

            allEmbeddings.add(Embedding(FloatArray(parsed.embedding.size) { parsed.embedding[it] }))
            totalTokens += parsed.inputTextTokenCount
        }

        return EmbeddingResult(
            embeddings = allEmbeddings,
            usage = EmbeddingUsage(inputTokens = totalTokens),
        )
    }

    /**
     * Embed using a Cohere model. Cohere natively supports batching.
     */
    private suspend fun embedCohere(texts: List<String>, modelId: String): EmbeddingResult {
        // Cohere on Bedrock supports up to 2048 texts per request in practice,
        // but we use a conservative batch size.
        val maxBatchSize = 96
        if (texts.size > maxBatchSize) {
            val allEmbeddings = mutableListOf<Embedding>()
            for (chunk in texts.chunked(maxBatchSize)) {
                val result = embedCohereSingle(chunk, modelId)
                allEmbeddings.addAll(result)
            }
            return EmbeddingResult(
                embeddings = allEmbeddings,
                // Cohere on Bedrock does not report token counts
                usage = EmbeddingUsage(inputTokens = 0),
            )
        }
        val embeddings = embedCohereSingle(texts, modelId)
        return EmbeddingResult(
            embeddings = embeddings,
            usage = EmbeddingUsage(inputTokens = 0),
        )
    }

    private suspend fun embedCohereSingle(texts: List<String>, modelId: String): List<Embedding> {
        val v4 = "cohere.embed-v4" in modelId
        require(v4 || dimensions == null) { "$modelId has a fixed vector length; dimensions must not be set" }
        val body = if (v4) buildCohereV4RequestBody(texts, dimensions) else buildCohereRequestBody(texts)
        val responseBody = invokeModel(modelId, body)
        val parsed = parseCohereResponse(responseBody)
        return parsed.embeddings.map { row ->
            Embedding(FloatArray(row.size) { row[it] })
        }
    }

    /**
     * Send a signed POST to `POST /model/{modelId}/invoke` and return the response body.
     */
    private suspend fun invokeModel(modelId: String, jsonBody: String): String {
        val bodyBytes = jsonBody.encodeToByteArray()
        // Wire path keeps the model id's literal ':'; the signing path percent-encodes it to
        // %3A to match AWS's canonical request (Bedrock is a non-S3 SigV4 service, so AWS
        // URI-encodes each path segment before signing). Encoding the wire path too would risk
        // AWS double-encoding the '%'. See encodePathSegment / BedrockLlmAccess for the full
        // reasoning.
        val wirePath = "/model/$modelId/invoke"
        val signingPath = "/model/${encodePathSegment(modelId)}/invoke"
        val amzDate = nowAmzDate()

        val signed = SigV4.signHeaders(
            method = "POST",
            host = host,
            path = signingPath,
            query = "",
            headers = mapOf("content-type" to "application/json"),
            body = bodyBytes,
            credentials = credentialsProvider.resolve(),
            region = region,
            service = "bedrock",
            amzDate = amzDate,
            includeContentSha256Header = true,
        )

        val response = httpClient.preparePost("https://$host$wirePath") {
            contentType(ContentType.Application.Json)
            accept(ContentType.Application.Json)
            addSigned(signed)
            setBody(bodyBytes)
        }.execute { response ->
            if (!response.status.isSuccess()) {
                val bodyText = response.bodyAsText()
                val (awsType, awsMessage) = parseAwsErrorBody(bodyText)
                throw mapBedrockEmbeddingError(
                    type = awsType,
                    message = awsMessage ?: bodyText.take(500),
                    status = response.status,
                    modelId = EmbeddingModelId(modelId),
                )
            }
            response.bodyAsText()
        }

        return response
    }

    private fun HttpRequestBuilder.addSigned(signed: Map<String, String>) {
        for ((k, v) in signed) headers.append(k, v)
    }

    override suspend fun healthCheck(): HealthStatus {
        // No cheap read-only Bedrock endpoint without extra IAM permissions.
        // Return OK; real errors surface on first embed call.
        return HealthStatus(HealthStatus.Level.OK)
    }

    /**
     * Registers the `bedrock://` scheme on [EmbeddingService.Settings].  Code that only has a settings URL
     * (e.g. from config) must reference `BedrockEmbeddingService.Companion` once at startup.
     *
     * Supported URL formats:
     * - `bedrock://<model-id>?region=us-west-2` -- credentials from default chain
     * - `bedrock://<accessKeyId>:<secretKey>@<model-id>?region=us-west-2` -- static credentials
     * - `bedrock://<profileName>@<model-id>?region=us-west-2` -- named profile (JVM only)
     *
     * If `region` is not given, `AWS_REGION` env var is consulted, then `us-east-1` as fallback.
     * `&dimensions=1024` picks the vector length for models that offer a choice (Titan V2, Cohere Embed v4).
     */
    public companion object {
        init {
            if (!EmbeddingService.Settings.supports("bedrock")) {
                EmbeddingService.Settings.register("bedrock") { name, url, context ->
                    val params = parseUrlParams(url)
                    val region = params["region"]?.let(::resolveEnvVars)
                        ?: getEnv("AWS_REGION")
                        ?: "us-east-1"

                    val authority = url.substringAfter("://", "").substringBefore("?")
                    val (credentials, modelId) = parseAuthority(authority)

                    if (modelId.isEmpty()) {
                        throw IllegalArgumentException(
                            "Bedrock embedding URL must include a model id: " +
                                "bedrock://<model-id>[?region=...] or " +
                                "bedrock://<key>:<secret>@<model-id> or " +
                                "bedrock://<profile>@<model-id>",
                        )
                    }

                    BedrockEmbeddingService(
                        name = name,
                        context = context,
                        region = region,
                        credentials = credentials,
                        dimensions = params["dimensions"]?.toInt(),
                    )
                }
            }
        }

        /** Split the URL authority into credentials and the model id part. */
        private fun parseAuthority(authority: String): Pair<AwsCredentials, String> {
            return if (authority.contains("@")) {
                val userInfo = authority.substringBefore("@")
                val modelId = authority.substringAfter("@")
                if (userInfo.contains(":")) {
                    val accessKey = resolveEnvVars(userInfo.substringBefore(":"))
                    val secretKey = resolveEnvVars(userInfo.substringAfter(":"))
                    AwsCredentials(accessKey, secretKey) to modelId
                } else {
                    loadProfileCredentials(userInfo) to modelId
                }
            } else {
                resolveDefaultChain() to authority
            }
        }

        /**
         * Builds `bedrock://<model-id>` embedding settings.
         *
         * @param modelId Bedrock embedding model id.
         * @param region AWS region; falls back to `AWS_REGION`, then `us-east-1`.
         * @param accessKeyId when non-null, embedded in the URL as static credentials, paired with [secretAccessKey].
         * @param profile alternative to static creds: a profile from `~/.aws/credentials` (JVM only).
         */
        public fun EmbeddingService.Settings.Companion.bedrock(
            modelId: String,
            region: String? = null,
            accessKeyId: String? = null,
            secretAccessKey: String? = null,
            profile: String? = null,
        ): EmbeddingService.Settings {
            require(accessKeyId == null || profile == null) {
                "Specify either (accessKeyId, secretAccessKey) or profile -- not both."
            }
            require((accessKeyId == null) == (secretAccessKey == null)) {
                "accessKeyId and secretAccessKey must be provided together."
            }
            val authority = when {
                accessKeyId != null -> "$accessKeyId:$secretAccessKey@$modelId"
                profile != null -> "$profile@$modelId"
                else -> modelId
            }
            val query = region?.let { "?region=$it" } ?: ""
            return EmbeddingService.Settings("bedrock://$authority$query")
        }

        /**
         * Known Bedrock embedding models with metadata.
         *
         * Prices are USD per million tokens per AWS public pricing.
         */
        public val KNOWN_MODELS: List<EmbeddingModelInfo> = listOf(
            EmbeddingModelInfo(
                id = EmbeddingModelId("amazon.titan-embed-text-v2:0"),
                name = "Amazon Titan Text Embeddings V2",
                description = "Amazon's latest text embedding model with configurable dimensions.",
                dimensions = 1024,
                maxInputTokens = 8192,
                usdPerMillionTokens = 0.02,
            ),
            EmbeddingModelInfo(
                id = EmbeddingModelId("amazon.titan-embed-text-v1"),
                name = "Amazon Titan Text Embeddings V1",
                description = "Amazon's first-generation text embedding model.",
                dimensions = 1536,
                maxInputTokens = 8192,
                usdPerMillionTokens = 0.10,
            ),
            EmbeddingModelInfo(
                id = EmbeddingModelId("amazon.titan-embed-image-v1"),
                name = "Amazon Titan Multimodal Embeddings",
                description = "Multimodal embedding model supporting text and images.",
                dimensions = 1024,
                maxInputTokens = 128,
                usdPerMillionTokens = 0.80,
            ),
            EmbeddingModelInfo(
                id = EmbeddingModelId("cohere.embed-english-v3"),
                name = "Cohere Embed English V3",
                description = "Cohere's English-only embedding model with batch support.",
                dimensions = 1024,
                maxInputTokens = 512,
                usdPerMillionTokens = 0.10,
            ),
            EmbeddingModelInfo(
                id = EmbeddingModelId("cohere.embed-multilingual-v3"),
                name = "Cohere Embed Multilingual V3",
                description = "Cohere's multilingual embedding model with batch support.",
                dimensions = 1024,
                maxInputTokens = 512,
                usdPerMillionTokens = 0.10,
            ),
            EmbeddingModelInfo(
                // Most regions reach it only through an inference profile: us., eu., or global.cohere.embed-v4:0.
                id = EmbeddingModelId("cohere.embed-v4:0"),
                name = "Cohere Embed v4",
                description = "Cohere's multilingual, multimodal embedding model with a 128K-token context and selectable dimensions (256, 512, 1024, 1536).",
                dimensions = 1536,
                maxInputTokens = 128_000,
                usdPerMillionTokens = 0.12,
            ),
        )
    }
}

/**
 * URL-encode a single path segment per AWS canonical URI rules: only RFC 3986 unreserved
 * chars (`A-Z a-z 0-9 - . _ ~`) pass through; everything else — including `:`, present in
 * every Bedrock model id's `:0` version suffix — is %-encoded. The `:` MUST be encoded: AWS
 * rebuilds its canonical request by URI-encoding each segment (`v2:0` → `v2%3A0`), so signing
 * the literal `:` yields a mismatched signature. Used for signing only; the wire URL keeps the
 * literal `:`.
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
 * Return the current wall-clock timestamp formatted as `YYYYMMDDTHHMMSSZ` for SigV4.
 */
internal fun nowAmzDate(): String {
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

/**
 * Parse URL query parameters into a map.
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
