package com.lightningkite.services.ai.openai

import com.lightningkite.services.data.HealthStatus
import com.lightningkite.services.SettingContext
import com.lightningkite.services.Untested
import com.lightningkite.services.ai.LlmAccess
import com.lightningkite.services.ai.LlmException
import com.lightningkite.services.ai.LlmModelId
import com.lightningkite.services.ai.LlmModelInfo
import com.lightningkite.services.ai.LlmPrompt
import com.lightningkite.services.ai.LlmStreamEvent
import io.github.oshai.kotlinlogging.KotlinLogging
import com.lightningkite.services.http.client
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.preparePost
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsChannel
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.http.encodeURLParameter
import io.ktor.http.isSuccess
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.LineEnding
import io.ktor.utils.io.readLine
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.io.IOException
import com.lightningkite.services.data.MediaType
import io.ktor.http.decodeURLQueryComponent

private val logger = KotlinLogging.logger("OpenAiLlmAccess")

/**
 * OpenAI Chat Completions implementation of [LlmAccess].
 *
 * Works against the public OpenAI API by default and against any OpenAI-compatible server
 * (LM Studio, vLLM, Groq, Together, Fireworks, etc.) when [baseUrl] is pointed at it.
 *
 * The implementation uses raw ktor HTTP — no OpenAI SDK dependency — so it stays light and
 * matches the service-abstractions project's style of minimal external dependencies.
 */
public class OpenAiLlmAccess(
    override val name: String,
    override val context: SettingContext,
    /** Base URL without trailing slash. `https://api.openai.com/v1` for the public API. */
    public val baseUrl: String,
    public val apiKey: String,
    /** Optional OpenAI organization ID, sent as the `OpenAI-Organization` header. */
    public val organization: String? = null,
    private val httpClient: HttpClient = client,
) : LlmAccess {

    override suspend fun getModels(): List<LlmModelInfo> {
        val response = try {
            httpClient.get("$baseUrl/models") { authHeaders() }
        } catch (e: LlmException) {
            throw e
        } catch (e: IOException) {
            throw LlmException.Transport(e.message ?: "Transport failure", e)
        }
        if (!response.status.isSuccess()) {
            throw mapOpenAiError(response.status, response.bodyAsText(), response)
        }
        val body = openAiJson.decodeFromString(ModelListResponse.serializer(), response.bodyAsText())
        return body.data.map { entry ->
            val catalogEntry = OpenAiModelCatalog.lookup(entry.id)
            LlmModelInfo(
                id = LlmModelId(id = entry.id, access = name),
                name = catalogEntry?.displayName ?: entry.id,
                description = catalogEntry?.description,
                usdPerMillionInputTokens = catalogEntry?.inputPrice ?: 0.0,
                usdPerMillionOutputTokens = catalogEntry?.outputPrice ?: 0.0,
                usdPerMillionCacheReadTokens = catalogEntry?.cacheReadPrice,
                // OpenAI caches automatically at no surcharge, so a cache write costs plain input.
                usdPerMillionCacheWriteTokens = catalogEntry?.inputPrice,
                roughIntelligenceRanking = catalogEntry?.ranking ?: 0.5,
                supportsToolCalling = catalogEntry?.supportsToolCalling ?: true,
                supportedMediaTypes = OpenAiModelCatalog.supportedMediaTypes(entry.id),
                supportsImageOutput = catalogEntry?.supportsImageOutput ?: false,
                supportsAudioOutput = catalogEntry?.supportsAudioOutput ?: false,
                supportsReasoning = catalogEntry?.supportsReasoning ?: false,
                maxContextTokens = catalogEntry?.maxContextTokens,
                maxOutputTokens = catalogEntry?.maxOutputTokens,
            )
        }
    }

    override suspend fun stream(model: LlmModelId, prompt: LlmPrompt): Flow<LlmStreamEvent> = flow {
        val body = buildRequestBody(
            model = model.id,
            prompt = prompt,
            stream = true,
            module = context.internalSerializersModule,
            supportedMediaTypes = OpenAiModelCatalog.supportedMediaTypes(model.id),
        )
        try {
            httpClient.preparePost("$baseUrl/chat/completions") {
                authHeaders()
                contentType(ContentType.Application.Json)
                setBody(body.toString())
            }.execute { response ->
                if (!response.status.isSuccess()) {
                    throw mapOpenAiError(
                        status = response.status,
                        body = response.bodyAsText(),
                        response = response,
                        modelId = model,
                    )
                }
                val parser = OpenAiStreamParser(prompt.stopSequences)
                // OpenAI SSE events are `data: {json}\n\n` with a `data: [DONE]\n\n` terminator.
                // We only care about `data:` lines and parse one JSON object per line. Reading via
                // the non-blocking ByteReadChannel (rather than a blocking InputStream) keeps the
                // coroutine dispatcher free while the network waits.
                val channel: ByteReadChannel = response.bodyAsChannel()
                while (!channel.isClosedForRead) {
                    val raw = channel.readLine(LineEnding.Lenient) ?: break
                    val line = raw.trimEnd('\r')
                    if (line.isEmpty()) continue
                    if (!line.startsWith("data:")) continue
                    val payload = line.removePrefix("data:").trimStart()
                    if (payload == "[DONE]") break
                    parser.consume(payload).forEach { emit(it) }
                }
                parser.drain().forEach { emit(it) }
            }
        } catch (e: LlmException) {
            throw e
        } catch (e: IOException) {
            // DNS/TCP/TLS/read-timeout failures all reach us as IOException subclasses; surface
            // them as Transport so callers can retry without digging through ktor internals.
            throw LlmException.Transport(e.message ?: "Transport failure", e)
        }
    }

    /**
     * Lightweight health check: hits `GET /models`. This both exercises auth and confirms
     * basic reachability. Counted as OK on any 2xx response.
     */
    override suspend fun healthCheck(): HealthStatus = try {
        val response = httpClient.get("$baseUrl/models") { authHeaders() }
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

    /**
     * Registers the `openai://` scheme on [LlmAccess.Settings], and builds settings for OpenAI
     * and every major OpenAI-compatible provider.  Code that only has a settings URL (e.g. from
     * config) must reference `OpenAiLlmAccess.Companion` once at startup.
     *
     * URL format:
     * ```
     * openai://[<base url>]?apiKey=<key>&organization=<org>
     * ```
     *
     * This scheme configures *access* only (credentials, endpoint) — it is not tied to any one
     * model. Which model to use for a given call is a [LlmModelId] passed to [LlmAccess.stream],
     * not part of this URL.
     *
     * The base URL goes right after `openai://` and defaults to `https://api.openai.com/v1`.
     * Set it to target any OpenAI-compatible server — **LM Studio** (`http://localhost:1234/v1`),
     * **vLLM**, **Groq**, **Together**, **Fireworks**, **OpenRouter**, etc. Whatever speaks the
     * `/chat/completions` API shape works unchanged.  A `baseUrl=<url>` query parameter is also
     * accepted.  Anything after `openai://` that doesn't itself contain `://` is ignored, so legacy
     * `openai://<model-id>?...` URLs still load, with the default base URL.
     *
     * Parameters:
     * - `apiKey` — API key. Supports `${ENV_VAR}` substitution. If omitted, falls back to the
     *   `OPENAI_API_KEY` environment variable.
     * - `organization` — Optional `OpenAI-Organization` header value for routing under a specific
     *   OpenAI org.
     *
     * Examples:
     * ```
     * openai://?apiKey=${OPENAI_API_KEY}
     * openai://http://localhost:1234/v1?apiKey=not-needed   # LM Studio
     * openai://http://vllm:8000/v1?apiKey=xxx
     * ```
     *
     * ### LM Studio compatibility
     *
     * `apiKey` can be any non-empty string — LM Studio does not validate it. The model you pass
     * to `stream`/`inference` must be **LOADED** in LM Studio (not merely installed); use the UI
     * to load before sending requests. The same advice applies to vLLM, Ollama's OpenAI-compat
     * shim at port 11434/v1, and any other OpenAI-compat server.
     *
     * ### Caching
     *
     * OpenAI-compatible APIs generally **ignore** explicit `cacheBoundary` flags.
     * OpenAI itself auto-caches prompts >1024 tokens; other providers vary.
     * For guaranteed prompt-caching control, use Anthropic or Bedrock directly.
     */
    public companion object {
        init {
            LlmAccess.Settings.register("openai") { name, url, context ->
                val params = parseUrlParams(url)
                val apiKey = params["apiKey"]?.let(::resolveEnvVars)
                    ?: getEnv("OPENAI_API_KEY")
                    ?: throw IllegalArgumentException(
                        "OpenAI API key not provided in URL 'apiKey' param or OPENAI_API_KEY env var"
                    )
                val baseUrl = url.substringAfter("://").substringBefore("?", "").takeIf { "://" in it }
                    ?: params["baseUrl"]?.let(::resolveEnvVars)?.trimEnd('/')
                    ?: "https://api.openai.com/v1"
                val organization = params["organization"]?.let(::resolveEnvVars)
                OpenAiLlmAccess(
                    name = name,
                    context = context,
                    baseUrl = baseUrl,
                    apiKey = apiKey,
                    organization = organization,
                )
            }
        }

        private fun buildOpenAiUrl(
            apiKey: String?,
            baseUrl: String?,
            extraParams: Map<String, String> = emptyMap(),
        ): LlmAccess.Settings {
            // The parser can't tell a scheme-less base URL from a legacy model id, so it would silently ignore it.
            require(baseUrl == null || "://" in baseUrl) { "baseUrl must include its scheme (e.g. https://), got '$baseUrl'" }
            fun encode(value: String): String = value.encodeURLParameter(spaceToPlus = true)
            val parts = buildList {
                apiKey?.let { add("apiKey=${encode(it)}") }
                extraParams.forEach { (k, v) -> add("${encode(k)}=${encode(v)}") }
            }
            val query = if (parts.isEmpty()) "" else "?" + parts.joinToString("&")
            return LlmAccess.Settings("openai://${baseUrl ?: ""}$query")
        }

        /**
         * Direct OpenAI API access.
         *
         * ```
         * LlmAccess.Settings.openai()   // uses OPENAI_API_KEY env var
         * LlmAccess.Settings.openai(apiKey = "\${MY_KEY}")
         * ```
         *
         * @param apiKey API key. Supports `${ENV_VAR}` syntax. Falls back to `OPENAI_API_KEY`.
         * @param organization Optional `OpenAI-Organization` header value.
         */
        public fun LlmAccess.Settings.Companion.openai(
            apiKey: String? = null,
            organization: String? = null,
        ): LlmAccess.Settings = buildOpenAiUrl(
            apiKey = apiKey,
            baseUrl = null,
            extraParams = buildMap { organization?.let { put("organization", it) } },
        )

        /**
         * [OpenRouter](https://openrouter.ai) — unified API for 200+ models from every major provider.
         *
         * ```
         * LlmAccess.Settings.openRouter()
         * LlmAccess.Settings.openRouter(apiKey = "\${OPENROUTER_API_KEY}")
         * ```
         *
         * @param apiKey Falls back to `OPENROUTER_API_KEY` env var.
         */
        public fun LlmAccess.Settings.Companion.openRouter(
            apiKey: String? = null,
        ): LlmAccess.Settings = buildOpenAiUrl(
            apiKey = apiKey ?: "\${OPENROUTER_API_KEY}",
            baseUrl = "https://openrouter.ai/api/v1",
        )

        /**
         * [Groq](https://groq.com) — ultra-fast LPU inference.
         *
         * ```
         * LlmAccess.Settings.groq()
         * ```
         *
         * @param apiKey Falls back to `GROQ_API_KEY` env var.
         */
        public fun LlmAccess.Settings.Companion.groq(
            apiKey: String? = null,
        ): LlmAccess.Settings = buildOpenAiUrl(
            apiKey = apiKey ?: "\${GROQ_API_KEY}",
            baseUrl = "https://api.groq.com/openai/v1",
        )

        /**
         * [Together AI](https://together.ai) — large catalogue of open-source models.
         *
         * ```
         * LlmAccess.Settings.togetherAi()
         * ```
         *
         * @param apiKey Falls back to `TOGETHER_API_KEY` env var.
         */
        public fun LlmAccess.Settings.Companion.togetherAi(
            apiKey: String? = null,
        ): LlmAccess.Settings = buildOpenAiUrl(
            apiKey = apiKey ?: "\${TOGETHER_API_KEY}",
            baseUrl = "https://api.together.xyz/v1",
        )

        /**
         * [Fireworks AI](https://fireworks.ai) — fast inference for open models.
         *
         * ```
         * LlmAccess.Settings.fireworks()
         * ```
         *
         * @param apiKey Falls back to `FIREWORKS_API_KEY` env var.
         */
        public fun LlmAccess.Settings.Companion.fireworks(
            apiKey: String? = null,
        ): LlmAccess.Settings = buildOpenAiUrl(
            apiKey = apiKey ?: "\${FIREWORKS_API_KEY}",
            baseUrl = "https://api.fireworks.ai/inference/v1",
        )

        /**
         * [Perplexity](https://docs.perplexity.ai) — search-augmented generation.
         *
         * ```
         * LlmAccess.Settings.perplexity()
         * ```
         *
         * @param apiKey Falls back to `PERPLEXITY_API_KEY` env var.
         */
        public fun LlmAccess.Settings.Companion.perplexity(
            apiKey: String? = null,
        ): LlmAccess.Settings = buildOpenAiUrl(
            apiKey = apiKey ?: "\${PERPLEXITY_API_KEY}",
            baseUrl = "https://api.perplexity.ai",
        )

        /**
         * [DeepSeek](https://platform.deepseek.com) — high-capability reasoning models.
         *
         * ```
         * LlmAccess.Settings.deepSeek()
         * ```
         *
         * @param apiKey Falls back to `DEEPSEEK_API_KEY` env var.
         */
        public fun LlmAccess.Settings.Companion.deepSeek(
            apiKey: String? = null,
        ): LlmAccess.Settings = buildOpenAiUrl(
            apiKey = apiKey ?: "\${DEEPSEEK_API_KEY}",
            baseUrl = "https://api.deepseek.com/v1",
        )

        /**
         * [Mistral AI](https://docs.mistral.ai) — European frontier models.
         *
         * ```
         * LlmAccess.Settings.mistral()
         * ```
         *
         * @param apiKey Falls back to `MISTRAL_API_KEY` env var.
         */
        public fun LlmAccess.Settings.Companion.mistral(
            apiKey: String? = null,
        ): LlmAccess.Settings = buildOpenAiUrl(
            apiKey = apiKey ?: "\${MISTRAL_API_KEY}",
            baseUrl = "https://api.mistral.ai/v1",
        )

        /**
         * [xAI](https://docs.x.ai) — Grok models.
         *
         * ```
         * LlmAccess.Settings.xai()
         * ```
         *
         * @param apiKey Falls back to `XAI_API_KEY` env var.
         */
        public fun LlmAccess.Settings.Companion.xai(
            apiKey: String? = null,
        ): LlmAccess.Settings = buildOpenAiUrl(
            apiKey = apiKey ?: "\${XAI_API_KEY}",
            baseUrl = "https://api.x.ai/v1",
        )

        /**
         * [Cerebras](https://inference.cerebras.ai) — wafer-scale inference, extremely fast.
         *
         * ```
         * LlmAccess.Settings.cerebras()
         * ```
         *
         * @param apiKey Falls back to `CEREBRAS_API_KEY` env var.
         */
        public fun LlmAccess.Settings.Companion.cerebras(
            apiKey: String? = null,
        ): LlmAccess.Settings = buildOpenAiUrl(
            apiKey = apiKey ?: "\${CEREBRAS_API_KEY}",
            baseUrl = "https://api.cerebras.ai/v1",
        )

        /**
         * [NVIDIA NIM](https://build.nvidia.com) — GPU-optimised inference for open models.
         *
         * ```
         * LlmAccess.Settings.nvidiaNim()
         * ```
         *
         * @param apiKey Falls back to `NVIDIA_API_KEY` env var.
         */
        public fun LlmAccess.Settings.Companion.nvidiaNim(
            apiKey: String? = null,
        ): LlmAccess.Settings = buildOpenAiUrl(
            apiKey = apiKey ?: "\${NVIDIA_API_KEY}",
            baseUrl = "https://integrate.api.nvidia.com/v1",
        )

        /**
         * [SambaNova](https://cloud.sambanova.ai) — RDU-accelerated inference.
         *
         * ```
         * LlmAccess.Settings.sambaNova()
         * ```
         *
         * @param apiKey Falls back to `SAMBANOVA_API_KEY` env var.
         */
        public fun LlmAccess.Settings.Companion.sambaNova(
            apiKey: String? = null,
        ): LlmAccess.Settings = buildOpenAiUrl(
            apiKey = apiKey ?: "\${SAMBANOVA_API_KEY}",
            baseUrl = "https://api.sambanova.ai/v1",
        )

        /**
         * [Google Gemini](https://ai.google.dev) via its OpenAI-compatible endpoint.
         *
         * ```
         * LlmAccess.Settings.geminiOpenAi()
         * ```
         *
         * @param apiKey Falls back to `GEMINI_API_KEY` env var.
         */
        public fun LlmAccess.Settings.Companion.geminiOpenAi(
            apiKey: String? = null,
        ): LlmAccess.Settings = buildOpenAiUrl(
            apiKey = apiKey ?: "\${GEMINI_API_KEY}",
            baseUrl = "https://generativelanguage.googleapis.com/v1beta/openai",
        )

        /**
         * [Azure OpenAI](https://learn.microsoft.com/azure/ai-foundry/openai/api-version-lifecycle) through its
         * OpenAI-compatible v1 API, `https://<resource>.openai.azure.com/openai/v1`.  Pass your deployment name
         * as the per-call [LlmModelId].  The key is sent as `Authorization: Bearer`, which the v1 API accepts for
         * keys (it's what OpenAI's own SDKs send there), so no Azure-specific `api-key` header is needed.
         *
         * ```
         * LlmAccess.Settings.azureOpenAi(resourceName = "my-resource", apiKey = "\${AZURE_OPENAI_API_KEY}")
         * ```
         *
         * @param resourceName Azure resource name from your deployment.
         * @param apiKey Falls back to `AZURE_OPENAI_API_KEY` env var.
         */
        @Untested
        public fun LlmAccess.Settings.Companion.azureOpenAi(
            resourceName: String,
            apiKey: String? = null,
        ): LlmAccess.Settings = buildOpenAiUrl(
            apiKey = apiKey ?: "\${AZURE_OPENAI_API_KEY}",
            baseUrl = "https://$resourceName.openai.azure.com/openai/v1",
        )

        /**
         * [Cohere](https://docs.cohere.com) — Command R models via OpenAI-compatible endpoint.
         *
         * ```
         * LlmAccess.Settings.cohere()
         * ```
         *
         * @param apiKey Falls back to `COHERE_API_KEY` env var.
         */
        public fun LlmAccess.Settings.Companion.cohere(
            apiKey: String? = null,
        ): LlmAccess.Settings = buildOpenAiUrl(
            apiKey = apiKey ?: "\${COHERE_API_KEY}",
            baseUrl = "https://api.cohere.ai/compatibility/v1",
        )

        /**
         * [Databricks](https://docs.databricks.com/aws/en/machine-learning/model-serving/) — models served
         * from your Databricks workspace via OpenAI-compatible endpoint.
         *
         * ```
         * LlmAccess.Settings.databricks(
         *     workspaceUrl = "https://my-workspace.cloud.databricks.com",
         * )
         * ```
         *
         * @param workspaceUrl Full URL of your Databricks workspace (e.g. `https://xxx.cloud.databricks.com`).
         * @param apiKey Falls back to `DATABRICKS_TOKEN` env var.
         */
        public fun LlmAccess.Settings.Companion.databricks(
            workspaceUrl: String,
            apiKey: String? = null,
        ): LlmAccess.Settings = buildOpenAiUrl(
            apiKey = apiKey ?: "\${DATABRICKS_TOKEN}",
            baseUrl = "${workspaceUrl.trimEnd('/')}/serving-endpoints",
        )

        /**
         * [Lepton AI](https://lepton.ai) — serverless inference.
         *
         * ```
         * LlmAccess.Settings.leptonAi()
         * ```
         *
         * @param apiKey Falls back to `LEPTON_API_KEY` env var.
         */
        public fun LlmAccess.Settings.Companion.leptonAi(
            apiKey: String? = null,
        ): LlmAccess.Settings = buildOpenAiUrl(
            apiKey = apiKey ?: "\${LEPTON_API_KEY}",
            baseUrl = "https://api.lepton.ai/v1",
        )

        /**
         * [OVHcloud AI Endpoints](https://endpoints.ai.cloud.ovh.net) — EU-hosted models.
         *
         * ```
         * LlmAccess.Settings.ovhcloud()
         * ```
         *
         * @param apiKey Falls back to `OVH_AI_ENDPOINTS_ACCESS_TOKEN` env var.
         */
        public fun LlmAccess.Settings.Companion.ovhcloud(
            apiKey: String? = null,
        ): LlmAccess.Settings = buildOpenAiUrl(
            apiKey = apiKey ?: "\${OVH_AI_ENDPOINTS_ACCESS_TOKEN}",
            baseUrl = "https://api.ai.cloud.ovh.net/v1",
        )

        /**
         * [LM Studio](https://lmstudio.ai) — local model server.
         *
         * ```
         * LlmAccess.Settings.lmStudio()
         * LlmAccess.Settings.lmStudio(port = 1234)
         * ```
         *
         * LM Studio doesn't validate API keys; any non-empty string works. The model must be
         * **loaded** in the LM Studio UI before sending requests.
         *
         * @param host Hostname. Defaults to `localhost`.
         * @param port Port. Defaults to `1234`.
         */
        public fun LlmAccess.Settings.Companion.lmStudio(
            host: String = "localhost",
            port: Int = 1234,
        ): LlmAccess.Settings = buildOpenAiUrl(
            apiKey = "lm-studio",
            baseUrl = "http://$host:$port/v1",
        )

        /**
         * [Ollama](https://ollama.com) via its OpenAI-compatible endpoint.
         *
         * ```
         * LlmAccess.Settings.ollamaOpenAi()
         * LlmAccess.Settings.ollamaOpenAi(port = 11434)
         * ```
         *
         * Ollama does not require an API key.
         *
         * @param host Hostname. Defaults to `localhost`.
         * @param port Port. Defaults to `11434`.
         */
        public fun LlmAccess.Settings.Companion.ollamaOpenAi(
            host: String = "localhost",
            port: Int = 11434,
        ): LlmAccess.Settings = buildOpenAiUrl(
            apiKey = "ollama",
            baseUrl = "http://$host:$port/v1",
        )

        /**
         * [vLLM](https://github.com/vllm-project/vllm) — high-throughput local inference server.
         *
         * ```
         * LlmAccess.Settings.vllm()
         * ```
         *
         * @param host Hostname. Defaults to `localhost`.
         * @param port Port. Defaults to `8000`.
         * @param apiKey Optional; vLLM supports optional API-key auth.
         */
        public fun LlmAccess.Settings.Companion.vllm(
            host: String = "localhost",
            port: Int = 8000,
            apiKey: String? = null,
        ): LlmAccess.Settings = buildOpenAiUrl(
            apiKey = apiKey ?: "vllm",
            baseUrl = "http://$host:$port/v1",
        )

        /**
         * Any server that speaks the OpenAI `/chat/completions` API.
         *
         * Use this when a provider isn't listed above, or for self-hosted deployments
         * behind a custom URL.
         *
         * ```
         * LlmAccess.Settings.openAiCompatible(
         *     baseUrl = "https://my-server.example.com/v1",
         *     apiKey = "\${MY_API_KEY}",
         * )
         * ```
         *
         * @param baseUrl API root URL (should end before `/chat/completions`).
         * @param apiKey API key for authentication. Pass null only if the server requires none.
         */
        public fun LlmAccess.Settings.Companion.openAiCompatible(
            baseUrl: String,
            apiKey: String? = null,
        ): LlmAccess.Settings = buildOpenAiUrl(
            apiKey = apiKey,
            baseUrl = baseUrl,
        )
    }
}

/**
 * Split a URL's query string into a map, URL-decoding both keys and values.
 *
 * Without decoding, query values containing `%`, `+`, `&`, or `=` (which can legally appear
 * in API keys and base URLs) would be corrupted silently.
 */
internal fun parseUrlParams(url: String): Map<String, String> {
    val queryString = url.substringAfter("?", "")
    if (queryString.isEmpty()) return emptyMap()
    return queryString.split("&")
        .mapNotNull { param ->
            val parts = param.split("=", limit = 2)
            if (parts.size == 2) {
                parts[0].decodeURLQueryComponent(plusIsSpace = true) to parts[1].decodeURLQueryComponent(plusIsSpace = true)
            } else {
                null
            }
        }
        .toMap()
}

/** Replaces `${VAR}` tokens with `getEnv("VAR")`; throws if the env var is unset. */
internal fun resolveEnvVars(value: String): String {
    val envVarPattern = """\$\{([^}]+)\}""".toRegex()
    return envVarPattern.replace(value) { m ->
        val name = m.groupValues[1]
        getEnv(name)
            ?: throw IllegalArgumentException("Environment variable \$$name not set")
    }
}

/**
 * Known OpenAI models with local metadata (display name, pricing, rough ranking). Used to augment
 * the bare `/v1/models` list with information the API doesn't expose.
 *
 * Prices are USD per **million** tokens: input, cached input, output. OpenAI has no cache-write charge.
 * These are inherently stale — refresh when models change.
 * Sources: https://openai.com/api/pricing/ and https://developers.openai.com/api/docs/models as of 2026-10.
 * Responses-only models (`-pro`, `-deep-research`, `gpt-5.6-cyber`) are left out: this client speaks Chat Completions.
 *
 * Lookup is **longest-prefix** against the OpenAI model id: `gpt-4o-2024-11-20` matches `gpt-4o`,
 * and `gpt-4o-mini-2024-07-18` matches `gpt-4o-mini` rather than `gpt-4o`.
 */
internal object OpenAiModelCatalog {
    internal data class Entry(
        val idPrefix: String,
        val displayName: String,
        val description: String?,
        val inputPrice: Double,
        val cacheReadPrice: Double,
        val outputPrice: Double,
        val ranking: Double,
        val supportsToolCalling: Boolean = true,
        val supportedMediaTypes: List<MediaType>,
        val supportsImageOutput: Boolean = false,
        val supportsAudioOutput: Boolean = false,
        val supportsReasoning: Boolean = false,
        val maxContextTokens: Int? = null,
        val maxOutputTokens: Int? = null,
    )

    // Chat Completions reads PNG, JPEG, WEBP and non-animated GIF images, and PDFs on vision models.
    private val imagesAndPdf = listOf(
        MediaType.Image.PNG,
        MediaType.Image.JPEG,
        MediaType.Image.WebP,
        MediaType.Image.GIF,
        MediaType.Application.Pdf,
    )

    private val entries: List<Entry> = listOf(
        Entry("gpt-6-astra", "GPT-6 Astra", "Top GPT-6 tier.", 10.00, 1.00, 50.00, 0.99, supportedMediaTypes = imagesAndPdf, supportsReasoning = true, maxContextTokens = 1_050_000, maxOutputTokens = 128_000),
        Entry("gpt-6.1-sol", "GPT-6.1 Sol", "Flagship GPT-6.1.", 2.00, 0.10, 10.00, 0.97, supportedMediaTypes = imagesAndPdf, supportsReasoning = true, maxContextTokens = 1_050_000, maxOutputTokens = 128_000),
        Entry("gpt-6.1-terra", "GPT-6.1 Terra", "Mid-tier GPT-6.1.", 1.00, 0.05, 5.00, 0.9, supportedMediaTypes = imagesAndPdf, supportsReasoning = true, maxContextTokens = 1_050_000, maxOutputTokens = 128_000),
        Entry("gpt-6-sol", "GPT-6 Sol", "Flagship GPT-6.", 2.00, 0.20, 10.00, 0.96, supportedMediaTypes = imagesAndPdf, supportsReasoning = true, maxContextTokens = 1_050_000, maxOutputTokens = 128_000),
        Entry("gpt-6-luna", "GPT-6 Luna", "Smallest GPT-6; ultra-cheap.", 0.10, 0.01, 0.50, 0.75, supportedMediaTypes = imagesAndPdf, supportsReasoning = true, maxContextTokens = 1_050_000, maxOutputTokens = 128_000),
        // `gpt-5.6` is an alias of `gpt-5.6-sol`; without this entry it would fall through to `gpt-5`.
        Entry("gpt-5.6", "GPT-5.6 Sol", "Flagship GPT-5.6.", 4.00, 0.40, 20.00, 0.96, supportedMediaTypes = imagesAndPdf, supportsReasoning = true, maxContextTokens = 1_050_000, maxOutputTokens = 128_000),
        Entry("gpt-5.6-sol", "GPT-5.6 Sol", "Flagship GPT-5.6.", 4.00, 0.40, 20.00, 0.96, supportedMediaTypes = imagesAndPdf, supportsReasoning = true, maxContextTokens = 1_050_000, maxOutputTokens = 128_000),
        Entry("gpt-5.6-terra", "GPT-5.6 Terra", "Mid-tier GPT-5.6.", 2.00, 0.20, 12.00, 0.88, supportedMediaTypes = imagesAndPdf, supportsReasoning = true, maxContextTokens = 1_050_000, maxOutputTokens = 128_000),
        Entry("gpt-5.6-luna", "GPT-5.6 Luna", "Smallest GPT-5.6.", 0.20, 0.02, 1.20, 0.72, supportedMediaTypes = imagesAndPdf, supportsReasoning = true, maxContextTokens = 1_050_000, maxOutputTokens = 128_000),
        Entry("gpt-5.5", "GPT-5.5", "GPT-5.5 flagship.", 5.00, 0.50, 30.00, 0.96, supportedMediaTypes = imagesAndPdf, supportsReasoning = true, maxContextTokens = 1_050_000, maxOutputTokens = 128_000),
        Entry("gpt-5.4", "GPT-5.4", "GPT-5.4 flagship.", 2.50, 0.25, 15.00, 0.95, supportedMediaTypes = imagesAndPdf, supportsReasoning = true, maxContextTokens = 1_050_000, maxOutputTokens = 128_000),
        Entry("gpt-5.4-mini", "GPT-5.4 Mini", "Mid-tier GPT-5.4.", 0.75, 0.075, 4.50, 0.8, supportedMediaTypes = imagesAndPdf, supportsReasoning = true, maxContextTokens = 400_000, maxOutputTokens = 128_000),
        Entry("gpt-5.4-nano", "GPT-5.4 Nano", "Smallest GPT-5.4. Deprecated; shuts down 2027-04-01.", 0.20, 0.02, 1.25, 0.6, supportedMediaTypes = imagesAndPdf, supportsReasoning = true, maxContextTokens = 400_000, maxOutputTokens = 128_000),
        Entry("gpt-5.2", "GPT-5.2", "Previous flagship.", 1.75, 0.175, 14.00, 0.93, supportedMediaTypes = imagesAndPdf, supportsReasoning = true, maxContextTokens = 400_000, maxOutputTokens = 128_000),
        Entry("gpt-5.1", "GPT-5.1", "Deprecated; shuts down 2027-04-01.", 1.25, 0.125, 10.00, 0.92, supportedMediaTypes = imagesAndPdf, supportsReasoning = true, maxContextTokens = 400_000, maxOutputTokens = 128_000),
        Entry("gpt-5", "GPT-5", "Deprecated; shuts down 2026-12-11.", 1.25, 0.125, 10.00, 0.9, supportedMediaTypes = imagesAndPdf, supportsReasoning = true, maxContextTokens = 400_000, maxOutputTokens = 128_000),
        Entry("gpt-5-mini", "GPT-5 Mini", "Deprecated; shuts down 2026-12-11.", 0.25, 0.025, 2.00, 0.8, supportedMediaTypes = imagesAndPdf, supportsReasoning = true, maxContextTokens = 400_000, maxOutputTokens = 128_000),
        Entry("gpt-5-nano", "GPT-5 Nano", "Deprecated; shuts down 2026-12-11.", 0.05, 0.005, 0.40, 0.6, supportedMediaTypes = imagesAndPdf, supportsReasoning = true, maxContextTokens = 400_000, maxOutputTokens = 128_000),
        Entry("gpt-4.1", "GPT-4.1", "Deprecated; shuts down 2027-01-14.", 2.00, 0.50, 8.00, 0.85, supportedMediaTypes = imagesAndPdf, maxContextTokens = 1_047_576, maxOutputTokens = 32_768),
        Entry("gpt-4.1-mini", "GPT-4.1 Mini", "Deprecated; shuts down 2027-01-14.", 0.40, 0.10, 1.60, 0.75, supportedMediaTypes = imagesAndPdf, maxContextTokens = 1_047_576, maxOutputTokens = 32_768),
        Entry("gpt-4o", "GPT-4o", "Deprecated; shuts down 2027-01-14.", 2.50, 1.25, 10.00, 0.85, supportedMediaTypes = imagesAndPdf, maxContextTokens = 128_000, maxOutputTokens = 16_384),
        Entry("gpt-4o-mini", "GPT-4o Mini", "Deprecated; shuts down 2027-01-14.", 0.15, 0.075, 0.60, 0.65, supportedMediaTypes = imagesAndPdf, maxContextTokens = 128_000, maxOutputTokens = 16_384),
        Entry("o3", "o3", "Reasoning model. Deprecated; shuts down 2026-12-11.", 2.00, 0.50, 8.00, 0.9, supportedMediaTypes = imagesAndPdf, supportsReasoning = true, maxContextTokens = 200_000, maxOutputTokens = 100_000),
    )

    fun lookup(modelId: String): Entry? =
        entries.filter { modelId.startsWith(it.idPrefix) }.maxByOrNull { it.idPrefix.length }

    /** Models outside the catalog (LM Studio, vLLM, OpenRouter, …) are assumed to read images only. */
    fun supportedMediaTypes(modelId: String): List<MediaType> =
        lookup(modelId)?.supportedMediaTypes ?: listOf(MediaType.Image.Any)
}
