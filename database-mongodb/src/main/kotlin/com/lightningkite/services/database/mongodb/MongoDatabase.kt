package com.lightningkite.services.database.mongodb

import com.lightningkite.services.telemetry.MetricUnit
import com.lightningkite.services.SettingContext
import com.lightningkite.services.data.HealthStatus
import com.lightningkite.services.database.*
import com.lightningkite.services.telemetry.telemetryGauge
import com.mongodb.*
import com.mongodb.event.*
import com.mongodb.kotlin.client.coroutine.MongoClient
import com.mongodb.kotlin.client.coroutine.MongoCollection
import kotlinx.serialization.KSerializer
import org.bson.BsonDocument
import org.bson.UuidRepresentation
import java.io.File
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import kotlin.math.roundToInt

/**
 * MongoDB implementation of the Database abstraction.
 *
 * Provides native MongoDB query translation for Condition/Modification DSL with:
 * - **Efficient queries**: Translates type-safe queries to native MongoDB aggregation pipeline
 * - **Index support**: Respects @Index annotations for performance
 * - **Atlas Search**: Optional full-text search via MongoDB Atlas Search
 * - **Connection pooling**: Configurable pool sizes (serverless-aware)
 *
 * ## Supported URL Schemes
 *
 * - `mongodb://host:port/dbName` - Standard MongoDB connection
 * - `mongodb+srv://host/dbName` - MongoDB Atlas (SRV records)
 * - `mongodb+srv://host/dbName?atlasSearch=true` - With Atlas Search enabled
 * - `mongodb-test://?version=7.0` - Ephemeral test instance (specific version)
 * - `mongodb-file://path/to/folder` - Embedded MongoDB (development only)
 *
 * ## Configuration Examples
 *
 * ```kotlin
 * // Production Atlas
 * Database.Settings("mongodb+srv://user:pass@cluster.mongodb.net/mydb?retryWrites=true")
 *
 * // Local development
 * Database.Settings("mongodb://localhost:27017/dev")
 *
 * // Testing with ephemeral instance
 * Database.Settings("mongodb-test://?version=7.0")
 *
 * // Embedded for CI/local dev
 * Database.Settings("mongodb-file:///tmp/mongo-data")
 * ```
 *
 * ## Performance Considerations
 *
 * - **Serverless**: Connection pool automatically sized for AWS Lambda/serverless (4 connections)
 * - **Atlas Search**: Requires atlas Search indexes configured in Atlas UI
 * - **Indexes**: Ensure @Index annotations match your query patterns
 * - **Aggregation**: Complex queries use aggregation pipeline (efficient for large datasets)
 *
 * @property name Service name for logging/metrics
 * @property databaseName MongoDB database name
 * @property atlasSearch Enable Atlas Search for full-text queries (requires Atlas)
 * @property clientSettings MongoDB client configuration
 * @property context Service context with serializers and observability
 */
public class MongoDatabase(
    override val name: String,
    public val databaseName: String,
    public val atlasSearch: Boolean = false,
    public val supportsCollation: Boolean = true,
    /** False for servers like DocumentDB that apply only the first array filter a list element matches. */
    public val supportsOverlappingArrayFilters: Boolean = true,
    public val clientSettings: MongoClientSettings,
    override val context: SettingContext,
) : Database, VectorDatabase {

    public companion object {
        private val isServerless: Boolean by lazy {
            System.getenv("FUNCTIONS_WORKER_RUNTIME") != null || System.getenv("AWS_EXECUTION_ENV") != null
        }

        private fun parseParameterString(params: String): Map<String, List<String>> = params
            .takeIf { it.isNotBlank() }
            ?.split("&")
            ?.filter { it.isNotBlank() }
            ?.map {
                it.substringBefore('=') to it.substringAfter('=', "")
            }
            ?.groupBy { it.first }
            ?.mapValues { it.value.map { it.second } }
            ?: emptyMap()

        public fun Database.Settings.Companion.mongoDb(connectionString: String): Database.Settings =
            Database.Settings(connectionString)

        public fun Database.Settings.Companion.mongoDbTest(version: String? = null): Database.Settings =
            Database.Settings("mongodb-test://?version=$version")

        public fun Database.Settings.Companion.mongoDbFile(
            folder: String,
            port: Int? = null,
            databaseName: String? = null,
        ): Database.Settings =
            Database.Settings("mongodb-file://$folder?port=$port&databaseName=$databaseName")

        /**
         * Builds client settings from a connection string, transparently trusting the Amazon RDS CA when the
         * target is Amazon DocumentDB with TLS. DocumentDB's server certificate is signed by a private Amazon
         * RDS CA that is not in the JVM default truststore, so `tls=true` would otherwise fail the handshake.
         * Scoped to `*.docdb.amazonaws.com` hosts so real MongoDB / Atlas TLS (which use public CAs) is untouched.
         */
        private fun clientSettingsForConnection(connectionString: String): MongoClientSettings {
            val cs = ConnectionString(connectionString)
            val builder = MongoClientSettings.builder()
                // Default retryWrites=false for DocumentDB compatibility; the connection string can override
                // this with retryWrites=true for real MongoDB.
                .retryWrites(false)
                .applyConnectionString(cs)
            if (cs.sslEnabled == true && cs.hosts.any { it.contains(".docdb.amazonaws.com") }) {
                builder.applyToSslSettings { it.context(documentDbSslContext) }
            }
            return builder.build()
        }

        /** TLS context that trusts the embedded Amazon RDS CA bundle, for connecting to DocumentDB. */
        private val documentDbSslContext: SSLContext by lazy {
            val certs = MongoDatabase::class.java.getResourceAsStream("/rds-global-bundle.pem")
                ?.use { CertificateFactory.getInstance("X.509").generateCertificates(it) }
                ?: error("rds-global-bundle.pem resource is missing from the database-mongodb jar")
            val keyStore = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
                load(null, null)
                certs.forEachIndexed { i, cert -> setCertificateEntry("rds-ca-$i", cert) }
            }
            val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
                .apply { init(keyStore) }
            SSLContext.getInstance("TLS").apply { init(null, tmf.trustManagers, null) }
        }

        init {
            Database.Settings.register("mongodb") { name, url, context ->
                Regex("""mongodb://.*/(?<databaseName>[^?]+)(?:\?.*)?""")
                    .matchEntire(url)
                    ?.let { match ->
                        val atlasSearch = url.contains("atlasSearch=true")
                        val withoutAtlasSearch =
                            url.replace("?atlasSearch=true&", "?")
                                .replace("&atlasSearch=true", "")
                                .replace("?atlasSearch=true", "")
                        MongoDatabase(
                            name = name,
                            databaseName = match.groups["databaseName"]!!.value,
                            clientSettings = clientSettingsForConnection(withoutAtlasSearch),
                            atlasSearch = atlasSearch,
                            context = context
                        )
                    }
                    ?: throw IllegalStateException("Invalid mongodb URL. The URL should match the pattern: mongodb://[credentials and host information]/[databaseName]?[params]")
            }
            Database.Settings.register("mongodb+srv") { name, url, context ->
                Regex("""mongodb\+srv://.*/(?<databaseName>[^?]+)(?:\?.*)?""")
                    .matchEntire(url)
                    ?.let { match ->
                        val atlasSearch = url.contains("atlasSearch=true")
                        val withoutAtlasSearch =
                            url.replace("?atlasSearch=true", "").replace("&atlasSearch=true", "")
                        MongoDatabase(
                            name = name,
                            databaseName = match.groups["databaseName"]!!.value,
                            clientSettings = clientSettingsForConnection(withoutAtlasSearch),
                            atlasSearch = atlasSearch,
                            context = context
                        )
                    }
                    ?: throw IllegalStateException("Invalid mongodb URL. The URL should match the pattern: mongodb+srv://[credentials and host information]/[databaseName]?[params]")
            }
            Database.Settings.register("mongodb-test") { name, url, context ->
                Regex("""mongodb-test(?:://(?:\?(?<params>.*))?)?""")
                    .matchEntire(url)
                    ?.let { match ->
                        val params: Map<String, List<String>>? = match.groups["params"]?.value?.let { params ->
                            parseParameterString(params)
                        }
                        MongoDatabase(
                            name = name,
                            databaseName = "default",
                            clientSettings = testMongo(
                                version = (params?.get("version") ?: params?.get("mongoVersion"))?.firstOrNull()
                            ),
                            atlasSearch = false,
                            context = context
                        )
                    }
                    ?: throw IllegalStateException("Invalid mongodb-test URL. The URL should match the pattern: mongodb-test://?[params]\nAvailable params are: version")
            }
            Database.Settings.register("mongodb-file") { name, url, context ->
                Regex("""mongodb-file://(?<folder>[^?]+)(?:\?(?<params>.*))?""")
                    .matchEntire(url)
                    ?.let { match ->
                        val folder = match.groups["folder"]!!.value
                        val params: Map<String, List<String>>? = match.groups["params"]?.value?.let { params ->
                            parseParameterString(params)
                        }
                        MongoDatabase(
                            name = name,
                            databaseName = params?.get("databaseName")?.firstOrNull() ?: "default",
                            clientSettings = embeddedMongo(
                                databaseFolder = File(folder),
                                port = params?.get("port")?.firstOrNull()?.toIntOrNull(),
                                version = (params?.get("version") ?: params?.get("mongoVersion"))?.firstOrNull(),
                            ),
                            atlasSearch = false,
                            context = context
                        )
                    }
                    ?: throw IllegalStateException("Invalid mongodb-file URL. The URL should match the pattern: mongodb-file://[FolderPath]?[params]\nAvailable params are: databaseName, version, port")
            }
            // Only Atlas, or MongoDB 8.2+ with mongot, runs $vectorSearch, so the embedded schemes aren't offered.
            for (scheme in listOf("mongodb", "mongodb+srv")) VectorDatabase.Settings.register(scheme) { name, url, context ->
                Database.Settings.parse(name, url, context) as MongoDatabase
            }
        }
    }

    private val active = AtomicInteger(0)
    private val poolSize by lazy { if (isServerless) 4 else 100 }
    public val listener: ConnectionPoolListener = object : ConnectionPoolListener {
        // connectionCheckedOut = a connection was taken from the pool for use -> now in-use.
        override fun connectionCheckedOut(event: ConnectionCheckedOutEvent) {
            active.incrementAndGet()
        }

        // connectionCheckedIn = a connection was returned to the pool -> no longer in-use.
        override fun connectionCheckedIn(event: ConnectionCheckedInEvent) {
            active.decrementAndGet()
        }
    }

    // Point-in-time gauge of in-use connections, sampled by the exporter from [active].
    // Held in a field so it is not garbage-collected (the SDK keeps only a weak reference).
    private val poolActiveGauge: AutoCloseable =
        telemetryGauge("mongodb.pool.active", MetricUnit.Occurrences) { active.get().toLong() }

    // You might be asking, "WHY?  WHY IS THIS SO COMPLICATED?"
    // Well, we have to be able to fully disconnect and reconnect existing Mongo databases in order to support AWS's
    // SnapStart feature effectively.  As such, we have to destroy and reproduce all the connections on demand.
    private val makeClientWithListener = {
        active.set(0)
        MongoClient.create(
            MongoClientSettings.builder(clientSettings)
                .uuidRepresentation(UuidRepresentation.STANDARD)
                .applyToConnectionPoolSettings {
                    it.maxSize(poolSize)
                    // Register the pool listener so [active] reflects in-use connections for the gauge/health check.
                    it.addConnectionPoolListener(listener)
                    if (isServerless) {
                        it.maxConnectionIdleTime(15, TimeUnit.SECONDS)
                        it.maxConnectionLifeTime(1L, TimeUnit.MINUTES)
                    }
                }
                .build())
    }
    private var client = lazy(makeClientWithListener)
    private var databaseLazy = lazy { client.value.getDatabase(databaseName) }
    public val database: com.mongodb.kotlin.client.coroutine.MongoDatabase get() = databaseLazy.value
    private var coroutineCollections =
        ConcurrentHashMap<Pair<KSerializer<*>, String>, Lazy<MongoCollection<BsonDocument>>>()

    override suspend fun disconnect() {
        if (client.isInitialized()) client.value.close()
        client = lazy(makeClientWithListener)
        databaseLazy = lazy { client.value.getDatabase(databaseName) }
        coroutineCollections = ConcurrentHashMap()
    }

    override suspend fun connect() {
        // KEEP THIS AROUND.
        // This initializes the database call at startup.
        healthCheck()
    }

    private val poolHealth: HealthStatus
        get() = when (val amount = active.get() / poolSize.toFloat()) {
            in 0f..<0.7f -> HealthStatus(HealthStatus.Level.OK)
            in 0.7f..<0.95f -> HealthStatus(
                HealthStatus.Level.WARNING,
                additionalMessage = "Connection utilization: ${amount.times(100).roundToInt()}%"
            )

            in 0.95f..<1f -> HealthStatus(
                HealthStatus.Level.URGENT,
                additionalMessage = "Connection utilization: ${amount.times(100).roundToInt()}%"
            )

            else -> HealthStatus(
                HealthStatus.Level.ERROR,
                additionalMessage = "Connection utilization: ${amount.times(100).roundToInt()}%"
            )
        }

    override suspend fun healthCheck(): HealthStatus {
        return listOf(super.healthCheck(), poolHealth).maxBy { it.level }
    }

    private val collections = ConcurrentHashMap<DatabaseTableDefinition<*>, Lazy<MongoTable<*>>>()

    override suspend fun <T : Any> prepare(tableDef: DatabaseTableDefinition<T>): Table<T> {
        val table = table(tableDef)
        table.prepare()
        return table
    }

    @Suppress("UNCHECKED_CAST")
    override fun <T : Any> table(tableDef: DatabaseTableDefinition<T>): MongoTable<T> {
        val serializer = tableDef.serializer
        val name = tableDef.name
        return (collections.getOrPut(tableDef) {
            lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
                MongoTable(
                    name = this.name,
                    serializer = serializer,
                    atlasSearch = atlasSearch,
                    supportsCollation = supportsCollation,
                    supportsOverlappingArrayFilters = supportsOverlappingArrayFilters,
                    access = object : MongoCollectionAccess {
                        override suspend fun <T> wholeDb(action: suspend com.mongodb.kotlin.client.coroutine.MongoDatabase.() -> T): T {
                            return action(databaseLazy.value)
                        }

                        override suspend fun <T> run(action: suspend MongoCollection<BsonDocument>.() -> T): T =
                            run2(action, 0)

                        suspend fun <T> run2(action: suspend MongoCollection<BsonDocument>.() -> T, tries: Int = 0): T {
                            val it = (coroutineCollections.getOrPut(serializer to name) {
                                lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
                                    databaseLazy.value.getCollection(name, BsonDocument::class.java)
                                }
                            } as Lazy<MongoCollection<BsonDocument>>).value
                            try {
                                return action(it)
                            } catch (e: MongoBulkWriteException) {
                                if (e.writeErrors.all { ErrorCategory.fromErrorCode(it.code) == ErrorCategory.DUPLICATE_KEY })
                                    throw UniqueViolationException(
                                        cause = e,
                                        table = it.namespace.collectionName
                                    )
                                else throw e
                            } catch (e: MongoException) {
                                // The driver replaces lost connections itself.  Don't call disconnect() here: it closes the
                                // client other operations are using.  A cleared pool means another operation lost its
                                // connection while this one waited for one.
                                if (tries < 2 && (e is MongoSocketException || e is MongoConnectionPoolClearedException))
                                    return run2(action, tries + 1)
                                if (ErrorCategory.fromErrorCode(e.code) == ErrorCategory.DUPLICATE_KEY)
                                    throw UniqueViolationException(
                                        cause = e,
                                        table = it.namespace.collectionName
                                    )
                                else throw e
                            } catch (e: Exception) {
                                throw e
                            }
                        }
                    },
                    context = context
                )
            }
        } as Lazy<MongoTable<T>>).value
    }

    override fun <ID : Comparable<ID>> index(definition: VectorIndexDefinition<ID>): VectorIndex<ID> = mongoIndex(definition)

    private fun <ID : Comparable<ID>> mongoIndex(definition: VectorIndexDefinition<ID>): MongoVectorIndex<ID> = MongoVectorIndex(
        table(DatabaseTableDefinition(VectorIndexEntry.serializer(definition.idSerializer), definition.storageName)),
        definition.space,
    )

    override suspend fun <ID : Comparable<ID>> prepare(definition: VectorIndexDefinition<ID>): VectorIndex<ID> =
        mongoIndex(definition).also { it.prepareSearchIndex() }
}
