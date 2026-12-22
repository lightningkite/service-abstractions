package com.lightningkite.services.cache.redis

import com.lightningkite.services.telemetry.TelemetryAttributes
import com.lightningkite.services.SettingContext
import com.lightningkite.services.cache.Cache
import com.lightningkite.services.data.HealthStatus
import com.lightningkite.services.telemetry.telemetryTrace
import io.lettuce.core.RedisClient
import io.lettuce.core.RedisNoScriptException
import io.lettuce.core.ScriptOutputType
import io.lettuce.core.SetArgs
import io.lettuce.core.api.reactive.RedisReactiveCommands
import kotlinx.coroutines.reactive.*
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import java.util.concurrent.atomic.AtomicReference
import kotlin.time.Duration

/**
 * Redis implementation of the Cache abstraction using Lettuce (reactive client).
 *
 * Provides distributed caching with:
 * - **Atomic operations**: True CAS via Lua scripts
 * - **TTL support**: Native Redis expiration
 * - **High performance**: Reactive/non-blocking via Lettuce
 * - **Cluster support**: Works with Redis Cluster
 * - **Persistence options**: RDB/AOF configurable on Redis server
 *
 * ## Supported URL Schemes
 *
 * Standard Redis URLs (Lettuce format):
 * - `redis://localhost:6379` - Local Redis
 * - `redis://localhost:6379/0` - Specific database number
 * - `redis://user:password@host:6379` - Authenticated
 * - `rediss://host:6379` - TLS/SSL connection
 * - `redis-sentinel://host1:26379,host2:26379/mymaster` - Sentinel setup
 *
 * ## Configuration Examples
 *
 * ```kotlin
 * // Local development
 * Cache.Settings("redis://localhost:6379")
 *
 * // Production with auth
 * Cache.Settings("redis://user:pass@cache.example.com:6379")
 *
 * // ElastiCache/Redis Cloud
 * Cache.Settings("redis://my-cluster.cache.amazonaws.com:6379")
 *
 * // With TLS
 * Cache.Settings("rediss://secure-cache.example.com:6380")
 * ```
 *
 * ## Implementation Notes
 *
 * - **Serialization**: Values stored as JSON strings
 * - **Compare-and-set**: Lua script for true atomicity (not WATCH/MULTI)
 * - **Reactive**: Uses Lettuce reactive API for non-blocking operations
 * - **Connection pooling**: Managed by Lettuce client
 *
 * @property name Service name for logging/metrics
 * @property makeLettuceClient Lazy factory for the Lettuce Redis client. Building it lazily and
 *   re-invoking it on reconnect is what lets [disconnect] actually release the client's Netty event
 *   loop and connection without permanently bricking the cache.
 * @property context Service context with serializers
 */
public class RedisCache(
    override val name: String,
    public val makeLettuceClient: () -> RedisClient,
    override val context: SettingContext,
) : Cache {
    public val json: Json = Json { this.serializersModule = context.internalSerializersModule }

    public companion object {
        public fun Cache.Settings.Companion.redis(url: String): Cache.Settings = Cache.Settings("redis://$url")

        // Lua script: atomic INCRBY + PEXPIRE or PERSIST.
        // KEYS[1] = key, ARGV[1] = delta, ARGV[2] = ttl ms (or "" for no expiration)
        internal const val LUA_ADD: String = """
local v = redis.call('INCRBY', KEYS[1], ARGV[1])
if ARGV[2] ~= '' then
    redis.call('PEXPIRE', KEYS[1], ARGV[2])
else
    redis.call('PERSIST', KEYS[1])
end
return v
"""

        // Lua scripts for compareAndSet — defined here so the SHA can be cached per-class.
        internal const val LUA_CAS_INSERT: String = """
if redis.call('EXISTS', KEYS[1]) == 0 then
    if ARGV[2] ~= '' then
        redis.call('PSETEX', KEYS[1], ARGV[2], ARGV[1])
    else
        redis.call('SET', KEYS[1], ARGV[1])
    end
    return 1
else
    return 0
end
"""

        internal const val LUA_CAS_DELETE: String = """
local current = redis.call('GET', KEYS[1])
if current == ARGV[1] then
    redis.call('DEL', KEYS[1])
    return 1
else
    return 0
end
"""

        internal const val LUA_CAS_UPDATE: String = """
local current = redis.call('GET', KEYS[1])
if current == ARGV[1] then
    if ARGV[3] ~= '' then
        redis.call('PSETEX', KEYS[1], ARGV[3], ARGV[2])
    else
        redis.call('SET', KEYS[1], ARGV[2])
    end
    return 1
else
    return 0
end
"""

        init {
            Cache.Settings.register("redis") { name, url, context ->
                RedisCache(name, { RedisClient.create(url) }, context)
            }
            Cache.Settings.register("rediss") { name, url, context ->
                RedisCache(name, { RedisClient.create(url) }, context)
            }
        }
    }

    // Cached SHAs for each Lua script — null means not yet loaded.
    private val shaAdd = AtomicReference<String?>(null)
    private val shaCasInsert = AtomicReference<String?>(null)
    private val shaCasDelete = AtomicReference<String?>(null)
    private val shaCasUpdate = AtomicReference<String?>(null)

    /**
     * Calls EVALSHA for [src]; on NOSCRIPT reloads the script and retries once.
     * This avoids a round-trip SCRIPT LOAD on every call after the first successful load.
     */
    private suspend fun <T> eval(
        shaRef: AtomicReference<String?>,
        src: String,
        outputType: ScriptOutputType,
        keys: Array<String>,
        vararg args: String,
    ): T? {
        // Load script if SHA not cached yet.
        val sha = shaRef.get() ?: lettuceConnection.scriptLoad(src).awaitFirst().also { shaRef.set(it) }
        return try {
            lettuceConnection.evalsha<T>(sha, outputType, keys, *args).awaitFirstOrNull()
        } catch (e: RedisNoScriptException) {
            // Script was flushed from Redis; reload and retry once.
            val newSha = lettuceConnection.scriptLoad(src).awaitFirst()
            shaRef.set(newSha)
            lettuceConnection.evalsha<T>(newSha, outputType, keys, *args).awaitFirstOrNull()
        }
    }

    // `var`s (rather than plain `val`s) so `disconnect()` can tear down the built client/connection
    // and let the next access rebuild fresh ones from `makeLettuceClient` — see `disconnect()`.
    private var _lettuceClient = lazy(makeLettuceClient)
    public val lettuceClient: RedisClient get() = _lettuceClient.value

    private var _statefulConnection = lazy { lettuceClient.connect() }
    public val lettuceConnection: RedisReactiveCommands<String, String>
        get() = _statefulConnection.value.commands(RedisReactiveCommands.factory())

    /** Establishes the underlying Redis connection. Optional — every operation does this lazily. */
    override suspend fun connect() {
        lettuceConnection
    }

    /**
     * Closes the underlying Redis connection and shuts down the Lettuce client, releasing its Netty
     * event loop. Idempotent: repeated calls, or calling it without ever having connected, are a
     * no-op beyond the first.
     *
     * A subsequent [connect] (or any operation) rebuilds both from [makeLettuceClient], so this does
     * not permanently disable the cache — see the `_lettuceClient`/`_statefulConnection` vars above.
     */
    override suspend fun disconnect() {
        if (_statefulConnection.isInitialized()) _statefulConnection.value.close()
        if (_lettuceClient.isInitialized()) _lettuceClient.value.shutdown()
        _statefulConnection = lazy { lettuceClient.connect() }
        _lettuceClient = lazy(makeLettuceClient)
    }

    // Static, low-cardinality span attributes shared by every operation. The cache key is hashed so a
    // high-cardinality value never reaches telemetry.
    private fun spanAttributes(key: String): TelemetryAttributes = TelemetryAttributes {
        put(Cache.TelemetryKeys.system, "redis")
        put(Cache.TelemetryKeys.key, context.telemetrySanitization.hashCacheKey(key))
    }

    override suspend fun <T> get(key: String, serializer: KSerializer<T>): T? {
        return telemetryTrace("get", attributes = spanAttributes(key), dimensions = setOf(Cache.TelemetryKeys.hit)) { span ->
            val raw = lettuceConnection.get(key).awaitFirstOrNull()
            span.enrich(TelemetryAttributes { put(Cache.TelemetryKeys.hit, raw != null) })
            raw?.let { json.decodeFromString(serializer, it) }
        }
    }

    override suspend fun <T> set(key: String, value: T, serializer: KSerializer<T>, timeToLive: Duration?): Unit =
        telemetryTrace("set", attributes = spanAttributes(key)) {
            lettuceConnection.set(
                key,
                json.encodeToString(serializer, value),
                SetArgs().let { timeToLive?.inWholeMilliseconds?.let { t -> it.px(t) } ?: it }
            ).collect {}
        }

    override suspend fun <T> setIfNotExists(
        key: String,
        value: T,
        serializer: KSerializer<T>,
        timeToLive: Duration?,
    ): Boolean = telemetryTrace("setIfNotExists", attributes = spanAttributes(key)) { span ->
        // Atomic SET key value NX PX ttl — avoids the non-atomic setnx+pexpire race.
        val args = SetArgs.Builder.nx().let { a ->
            timeToLive?.inWholeMilliseconds?.let { a.px(it) } ?: a
        }
        val result = lettuceConnection.set(key, json.encodeToString(serializer, value), args)
            .awaitFirstOrNull() != null
        span.enrich(TelemetryAttributes { put(Cache.TelemetryKeys.added, result) })
        result
    }

    override suspend fun add(key: String, value: Long, timeToLive: Duration?): Long =
        telemetryTrace("add", attributes = spanAttributes(key)) {
            // Lua script performs INCRBY + PEXPIRE atomically to avoid the race where
            // another caller modifies TTL between our INCRBY and PEXPIRE calls.
            val ttlArg = timeToLive?.inWholeMilliseconds?.toString() ?: ""
            eval<Long>(shaAdd, LUA_ADD, ScriptOutputType.INTEGER, arrayOf(key), value.toString(), ttlArg) ?: 0L
        }

    override suspend fun remove(key: String): Unit =
        telemetryTrace("remove", attributes = spanAttributes(key)) {
            lettuceConnection.del(key).collect { }
        }

    override suspend fun <T> getAndRemove(key: String, serializer: KSerializer<T>): T? =
        telemetryTrace("getAndDelete", attributes = spanAttributes(key), dimensions = setOf(Cache.TelemetryKeys.hit)) { span ->
            val raw = lettuceConnection.getdel(key).awaitFirstOrNull()
            span.enrich(TelemetryAttributes { put(Cache.TelemetryKeys.hit, raw != null) })
            raw?.let { json.decodeFromString(serializer, it) }
        }

    override suspend fun <T> compareAndSet(
        key: String,
        serializer: KSerializer<T>,
        expected: T?,
        new: T?,
        timeToLive: Duration?,
    ): Boolean {
        if (expected == null && new == null) return true

        return telemetryTrace("compareAndSet", attributes = spanAttributes(key)) {
            val expectedJson = expected?.let { json.encodeToString(serializer, it) }
            val newJson = new?.let { json.encodeToString(serializer, it) }
            val ttlArg = timeToLive?.inWholeMilliseconds?.toString() ?: ""

            val result: Long? = when {
                expected == null -> eval(
                    shaCasInsert, LUA_CAS_INSERT, ScriptOutputType.INTEGER, arrayOf(key),
                    newJson!!, ttlArg,
                )
                new == null -> eval(
                    shaCasDelete, LUA_CAS_DELETE, ScriptOutputType.INTEGER, arrayOf(key),
                    expectedJson!!,
                )
                else -> eval(
                    shaCasUpdate, LUA_CAS_UPDATE, ScriptOutputType.INTEGER, arrayOf(key),
                    expectedJson!!, newJson!!, ttlArg,
                )
            }
            result == 1L
        }
    }

    /**
     * Verifies Redis connectivity and credentials with a non-mutating PING.
     *
     * Overrides the abstraction's write-then-read default: PING exercises the full connection
     * (including AUTH on authenticated/TLS URLs) without leaving a stray key in the keyspace, and a
     * healthy server replies `PONG`.
     */
    override suspend fun healthCheck(): HealthStatus =
        try {
            val reply = telemetryTrace("ping") {
                lettuceConnection.ping().awaitFirstOrNull()
            }
            if (reply == "PONG") HealthStatus(HealthStatus.Level.OK)
            else HealthStatus(HealthStatus.Level.ERROR, additionalMessage = "Unexpected PING reply: $reply")
        } catch (e: Exception) {
            HealthStatus(HealthStatus.Level.ERROR, additionalMessage = e.message)
        }
}