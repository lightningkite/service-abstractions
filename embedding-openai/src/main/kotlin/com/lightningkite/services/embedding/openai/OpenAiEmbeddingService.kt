package com.lightningkite.services.embedding.openai

import com.lightningkite.services.data.HealthStatus
import com.lightningkite.services.SettingContext
import com.lightningkite.services.database.Embedding
import com.lightningkite.services.embedding.EmbeddingException
import com.lightningkite.services.embedding.EmbeddingModelId
import com.lightningkite.services.embedding.EmbeddingModelInfo
import com.lightningkite.services.embedding.EmbeddingResult
import com.lightningkite.services.embedding.EmbeddingService
import com.lightningkite.services.embedding.EmbeddingUsage
import io.github.oshai.kotlinlogging.KotlinLogging
import com.lightningkite.services.http.client
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import java.io.IOException
import java.net.URLDecoder

private val logger = KotlinLogging.logger("OpenAiEmbeddingService")

/**
 * OpenAI Embeddings API implementation of [EmbeddingService].
 *
 * Works against the public OpenAI API by default and against any OpenAI-compatible
 * server when [baseUrl] is pointed at it.
 */
public class OpenAiEmbeddingService(
    override val name: String,
    override val context: SettingContext,
    /** Base URL without trailing slash. `https://api.openai.com/v1` for the public API. */
    public val baseUrl: String,
    public val apiKey: String,
    /** Optional OpenAI organization ID, sent as the `OpenAI-Organization` header. */
    public val organization: String? = null,
    /** Optional output dimension override for v3 models that support truncation. */
    public val dimensions: Int? = null,
) : EmbeddingService {

    /**
     * Registers the `openai://` scheme on [EmbeddingService.Settings].  Code that only has a settings URL
     * (e.g. from config) must reference `OpenAiEmbeddingService.Companion` once at startup.
     *
     * URL format:
     * ```
     * openai://<model-id>?apiKey=<key>&baseUrl=<url>&organization=<org>&dimensions=<n>
     * ```
     *
     * Parameters:
     * - `apiKey` — API key. Supports `${ENV_VAR}` substitution. Falls back to `OPENAI_API_KEY` env var.
     * - `baseUrl` — Optional API root override. Defaults to `https://api.openai.com/v1`.
     * - `organization` — Optional `OpenAI-Organization` header value.
     * - `dimensions` — Optional output dimension override for v3 models that support truncation.
     *
     * Examples:
     * ```
     * openai://text-embedding-3-small?apiKey=${OPENAI_API_KEY}
     * openai://text-embedding-3-large?apiKey=${OPENAI_API_KEY}&dimensions=256
     * ```
     */
    public companion object {
        init {
            if (!EmbeddingService.Settings.supports("openai")) {
                EmbeddingService.Settings.register("openai") { name, url, context ->
                    val params = parseUrlParams(url)
                    val modelName = url.substringAfter("://", "").substringBefore("?")
                    require(modelName.isNotBlank()) {
                        "openai:// URL must include a model id: openai://<model>?apiKey=..."
                    }
                    val apiKey = params["apiKey"]?.let(::resolveEnvVars)
                        ?: System.getenv("OPENAI_API_KEY")
                        ?: throw IllegalArgumentException(
                            "OpenAI API key not provided in URL 'apiKey' param or OPENAI_API_KEY env var"
                        )
                    val baseUrl = params["baseUrl"]?.let(::resolveEnvVars)?.trimEnd('/')
                        ?: "https://api.openai.com/v1"
                    val organization = params["organization"]?.let(::resolveEnvVars)
                    val dimensions = params["dimensions"]?.toIntOrNull()
                    OpenAiEmbeddingService(
                        name = name,
                        context = context,
                        baseUrl = baseUrl,
                        apiKey = apiKey,
                        organization = organization,
                        dimensions = dimensions,
                    )
                }
            }
        }
    }

    override suspend fun getModels(): List<EmbeddingModelInfo> {
        return OpenAiEmbeddingModelCatalog.allModels(name).map { info ->
            // If dimensions override is set and matches this model, reflect it
            if (dimensions != null && info.id.id == name) {
                info.copy(dimensions = dimensions)
            } else {
                info
            }
        }
    }

    override suspend fun embed(texts: List<String>, model: EmbeddingModelId): EmbeddingResult {
        if (texts.isEmpty()) {
            return EmbeddingResult(embeddings = emptyList(), usage = EmbeddingUsage(inputTokens = 0))
        }

        // OpenAI limits batch size to 2048 inputs per request
        val maxBatchSize = 2048
        if (texts.size > maxBatchSize) {
            return embedBatched(texts, model, maxBatchSize)
        }

        return embedSingle(texts, model)
    }

    private suspend fun embedSingle(texts: List<String>, model: EmbeddingModelId): EmbeddingResult {
        val request = EmbeddingRequest(
            model = model.id,
            input = texts,
            dimensions = dimensions,
        )
        val response = try {
            client.post("$baseUrl/embeddings") {
                authHeaders()
                contentType(ContentType.Application.Json)
                setBody(openAiEmbeddingJson.encodeToString(EmbeddingRequest.serializer(), request))
            }
        } catch (e: EmbeddingException) {
            throw e
        } catch (e: IOException) {
            throw EmbeddingException.Transport(e.message ?: "Transport failure", e)
        }

        if (!response.status.isSuccess()) {
            throw mapOpenAiEmbeddingError(
                status = response.status,
                body = response.bodyAsText(),
                response = response,
                modelId = model,
            )
        }

        val body = openAiEmbeddingJson.decodeFromString(EmbeddingResponse.serializer(), response.bodyAsText())

        // OpenAI returns embeddings sorted by index; sort to be safe
        val sorted = body.data.sortedBy { it.index }
        val embeddings = sorted.map { data ->
            Embedding(FloatArray(data.embedding.size) { data.embedding[it] })
        }

        return EmbeddingResult(
            embeddings = embeddings,
            usage = EmbeddingUsage(inputTokens = body.usage.promptTokens),
        )
    }

    private suspend fun embedBatched(texts: List<String>, model: EmbeddingModelId, batchSize: Int): EmbeddingResult {
        val allEmbeddings = mutableListOf<Embedding>()
        var totalTokens = 0

        for (chunk in texts.chunked(batchSize)) {
            val result = embedSingle(chunk, model)
            allEmbeddings.addAll(result.embeddings)
            totalTokens += result.usage.inputTokens
        }

        return EmbeddingResult(
            embeddings = allEmbeddings,
            usage = EmbeddingUsage(inputTokens = totalTokens),
        )
    }

    override suspend fun healthCheck(): HealthStatus = try {
        val response = client.get("$baseUrl/models") { authHeaders() }
        if (response.status.isSuccess()) {
            HealthStatus(HealthStatus.Level.OK)
        } else {
            HealthStatus(HealthStatus.Level.ERROR, additionalMessage = "HTTP ${response.status}")
        }
    } catch (e: Exception) {
        HealthStatus(HealthStatus.Level.ERROR, additionalMessage = e.message)
    }

    private fun io.ktor.client.request.HttpRequestBuilder.authHeaders() {
        header("Authorization", "Bearer $apiKey")
        organization?.let { header("OpenAI-Organization", it) }
    }
}

/**
 * Known OpenAI embedding models with metadata (dimensions, pricing).
 *
 * Prices are USD per **million** tokens.
 * Sources: https://openai.com/api/pricing/ as of 2025-10.
 */
private object OpenAiEmbeddingModelCatalog {
    internal data class Entry(
        val idPrefix: String,
        val displayName: String,
        val description: String?,
        val dimensions: Int,
        val maxInputTokens: Int,
        val usdPerMillionTokens: Double,
    )

    private val entries: List<Entry> = listOf(
        Entry("text-embedding-3-large", "Text Embedding 3 Large", "Most capable OpenAI embedding model", 3072, 8191, 0.13),
        Entry("text-embedding-3-small", "Text Embedding 3 Small", "Efficient OpenAI embedding model", 1536, 8191, 0.02),
        Entry("text-embedding-ada-002", "Ada v2", "Legacy OpenAI embedding model", 1536, 8191, 0.10),
    )

    fun lookup(modelId: String): Entry? =
        entries.filter { modelId.startsWith(it.idPrefix) }.maxByOrNull { it.idPrefix.length }

    fun allModels(accessName: String): List<EmbeddingModelInfo> = entries.map { entry ->
        EmbeddingModelInfo(
            id = EmbeddingModelId(id = entry.idPrefix, access = accessName),
            name = entry.displayName,
            description = entry.description,
            dimensions = entry.dimensions,
            maxInputTokens = entry.maxInputTokens,
            usdPerMillionTokens = entry.usdPerMillionTokens,
        )
    }
}

private fun parseUrlParams(url: String): Map<String, String> {
    val queryString = url.substringAfter("?", "")
    if (queryString.isEmpty()) return emptyMap()
    return queryString.split("&")
        .mapNotNull { param ->
            val parts = param.split("=", limit = 2)
            if (parts.size == 2) {
                URLDecoder.decode(parts[0], "UTF-8") to URLDecoder.decode(parts[1], "UTF-8")
            } else {
                null
            }
        }
        .toMap()
}

/** Replaces `${VAR}` tokens with `System.getenv("VAR")`; throws if the env var is unset. */
private fun resolveEnvVars(value: String): String {
    val envVarPattern = """\$\{([^}]+)\}""".toRegex()
    return envVarPattern.replace(value) { m ->
        val name = m.groupValues[1]
        System.getenv(name)
            ?: throw IllegalArgumentException("Environment variable \$$name not set")
    }
}
