package com.lightningkite.services.embedding.ollama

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
import io.ktor.client.plugins.timeout
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlin.time.Duration.Companion.minutes

private val logger = KotlinLogging.logger("OllamaEmbeddingService")

/**
 * [EmbeddingService] implementation talking to a local (or remote) Ollama server
 * via its `/api/embed` endpoint.
 *
 * Construction parameters map to the `ollama://<model>?...` URL scheme -- see
 * [Companion] for URL parsing.
 *
 * @param name Service instance name (for logs / telemetry).
 * @param baseUrl Ollama HTTP base URL, e.g. "http://localhost:11434".
 * @param context [SettingContext] for serializer resolution and telemetry.
 */
public class OllamaEmbeddingService(
    override val name: String,
    public val baseUrl: String,
    override val context: SettingContext,
) : EmbeddingService {

    /**
     * Registers the `ollama://` scheme on [EmbeddingService.Settings].  Code that only has a settings URL
     * (e.g. from config) must reference `OllamaEmbeddingService.Companion` once at startup.
     *
     * URL format:
     * ```
     * ollama://<model>?baseUrl=http://localhost:11434&autoStart=false&autoPull=false
     * ```
     *
     * Parameters:
     * - `baseUrl` — Ollama HTTP base URL. Defaults to `http://localhost:11434`. Supports `${VAR}` env-var refs.
     * - `autoStart` — If true, starts a local `ollama serve` process when the server is not running.
     * - `autoPull` — If true, pulls the named model when it is not installed locally.
     *
     * Examples:
     * ```
     * ollama://nomic-embed-text
     * ollama://nomic-embed-text?baseUrl=${OLLAMA_BASE_URL}&autoPull=true
     * ```
     */
    public companion object {
        init {
            EmbeddingService.Settings.register("ollama") { name, url, context ->
                val params = parseUrlParams(url)
                val model = url.substringAfter("://", "").substringBefore("?").trim()
                if (model.isEmpty()) {
                    throw IllegalArgumentException("Ollama embedding URL is missing a model: $url")
                }
                val baseUrl = params["baseUrl"]?.let(::resolveEnvVars) ?: "http://localhost:11434"
                val autoStart = params["autoStart"]?.toBooleanStrictOrNull() ?: false
                val autoPull = params["autoPull"]?.toBooleanStrictOrNull() ?: false

                if (autoStart || autoPull) {
                    val manager = OllamaEmbeddingManager(baseUrl)
                    try {
                        runBlocking {
                            manager.ensureReady(
                                model = model,
                                startServer = autoStart,
                                pullModel = autoPull,
                            )
                        }
                    } finally {
                        manager.close()
                    }
                }

                OllamaEmbeddingService(
                    name = name,
                    baseUrl = baseUrl,
                    context = context,
                )
            }
        }
    }

    override suspend fun healthCheck(): HealthStatus = try {
        val r = client.get("$baseUrl/api/tags")
        if (r.status.isSuccess()) HealthStatus(HealthStatus.Level.OK)
        else HealthStatus(HealthStatus.Level.ERROR, additionalMessage = "HTTP ${r.status}")
    } catch (e: Exception) {
        HealthStatus(HealthStatus.Level.ERROR, additionalMessage = e.message)
    }

    override suspend fun getModels(): List<EmbeddingModelInfo> = wrapTransport {
        val response = client.get("$baseUrl/api/tags")
        if (!response.status.isSuccess()) {
            throw mapOllamaEmbeddingError(response.status, response.bodyAsText(), response)
        }
        val tags: OllamaTagsResponse = ollamaEmbeddingJson.decodeFromString(
            OllamaTagsResponse.serializer(),
            response.bodyAsText(),
        )
        tags.models.map { entry ->
            EmbeddingModelInfo(
                id = EmbeddingModelId(id = entry.name, access = this.name),
                name = entry.name,
                description = entry.details?.parameter_size?.let { "Ollama $it model" },
                // Ollama does not report embedding dimensions in /api/tags; null = unknown.
                dimensions = null,
                maxInputTokens = null,
                // Local inference is free.
                usdPerMillionTokens = 0.0,
            )
        }
    }

    override suspend fun embed(texts: List<String>, model: EmbeddingModelId): EmbeddingResult {
        if (texts.isEmpty()) {
            return EmbeddingResult(embeddings = emptyList(), usage = EmbeddingUsage(inputTokens = 0))
        }

        return wrapTransport {
            val request = OllamaEmbedRequest(
                model = model.id,
                input = texts,
            )

            val response = client.post("$baseUrl/api/embed") {
                contentType(ContentType.Application.Json)
                setBody(ollamaEmbeddingJson.encodeToString(OllamaEmbedRequest.serializer(), request))
                // Ollama sends nothing while it loads a model, which can take minutes.
                timeout { socketTimeoutMillis = 10.minutes.inWholeMilliseconds }
            }

            if (!response.status.isSuccess()) {
                throw mapOllamaEmbeddingError(
                    status = response.status,
                    body = response.bodyAsText(),
                    response = response,
                    modelId = model,
                )
            }

            val body = ollamaEmbeddingJson.decodeFromString(
                OllamaEmbedResponse.serializer(),
                response.bodyAsText(),
            )

            val embeddings = body.embeddings.map { doubles ->
                Embedding(FloatArray(doubles.size) { doubles[it].toFloat() })
            }

            EmbeddingResult(
                embeddings = embeddings,
                usage = EmbeddingUsage(inputTokens = body.promptEvalCount),
            )
        }
    }

    /**
     * Wraps [block], letting [EmbeddingException] and [CancellationException] pass through
     * unchanged but wrapping other throwables as [EmbeddingException.Transport]. DNS /
     * connection-refused / socket errors are the dominant failure mode for Ollama since
     * it is typically local.
     */
    private inline fun <T> wrapTransport(block: () -> T): T = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: EmbeddingException) {
        throw e
    } catch (e: Throwable) {
        throw EmbeddingException.Transport("Could not reach Ollama at $baseUrl", e)
    }
}

/** Parse `?key=value&key=value` query params from a URL fragment. */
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

/** Expand `${VAR}` references against [System.getenv]. */
private fun resolveEnvVars(value: String): String {
    val pattern = Regex("""\$\{([^}]+)\}""")
    return pattern.replace(value) { match ->
        System.getenv(match.groupValues[1]) ?: match.value
    }
}
