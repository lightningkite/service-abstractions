# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Project Overview

Service Abstractions is a Kotlin Multiplatform library that provides abstract interfaces for common backend
infrastructure services (databases, caches, file systems, email, SMS, etc.) with multiple implementations. This allows
applications to switch between different service providers (e.g., MongoDB vs PostgreSQL, Redis vs Memcached) via
configuration without code changes.

**Key Dependencies:**

- kotlin-logging
- KotlinX Serialization
- KotlinX Coroutines
- KotlinX DateTime

## Build and Test Commands

### Building

```bash
# Build all modules
./gradlew build

# Build a specific module
./gradlew :database:build
./gradlew :cache:build
```

### Testing

```bash
# Run all tests
./gradlew allTests

# Run JVM tests only (fastest for local development)
./gradlew jvmTest

# Run tests for a specific module
./gradlew :database:jvmTest
./gradlew :cache:jvmTest

# Run specific test class
./gradlew :database-mongodb:jvmTest --tests "MongodbConditionTests"

# Run all verification tasks
./gradlew check
```

### Platform-Specific Tests

```bash
# JavaScript tests
./gradlew jsTest

# iOS tests
./gradlew iosSimulatorArm64Test

# macOS tests
./gradlew macosArm64Test
```

### Publishing (Internal)

```bash
# Publish to local Maven
./gradlew publishToMavenLocal
```

## Architecture Overview

### Settings System

The project uses a **Settings-based configuration pattern** where services are instantiated from serializable
configuration objects:

```kotlin
@Serializable
data class ServerSettings(
    val database: Database.Settings = Database.Settings("mongodb://localhost"),
    val cache: Cache.Settings = Cache.Settings("redis://localhost:6379")
)

// Instantiate services
val context = SettingContext(...)
val db = settings.database("main-db", context)
val cache = settings.cache("app-cache", context)
```

**Key Components:**

- `Setting<T>`: Functional interface that creates service instances
- `SettingContext`: Context object passed to all services during instantiation (contains SerializersModule,
  OpenTelemetry, shared resources)
- `UrlSettingParser`: Registry pattern that maps URL schemes to service factories

### Service Abstraction Pattern

All infrastructure services implement the `Service` interface:

```kotlin
interface Service {
    val name: String
    val context: SettingContext
    suspend fun connect()
    suspend fun disconnect()  // Important for serverless (AWS Lambda, SnapStart)
    val healthCheckFrequency: Duration
    suspend fun healthCheck(): HealthStatus
}
```

### Module Structure

- **basis/**: Core interfaces (`Setting`, `Service`, `SettingContext`, `HealthStatus`)
- **should-be-standard-library/**: Utility functions that should be in Kotlin stdlib
- **data/**: Common data types and utilities
- **database-shared/**: Shared types for database abstraction (`Condition`, `Modification`, `SortPart`)
- **telemetry-shared/**: Client-safe telemetry types: the upload format (`TelemetryBatch`, `RecordedSpan`/`RecordedLog`/`RecordedError`) and `TelemetryAttributes`/`TelemetryKey`/`TelemetryKeys`/`LogLevel`. No server concepts; `basis` re-exports it.

#### Database Modules

- **database/**: Abstract `Database` and `Table` interfaces, `InMemoryDatabase` implementation, and vector search: `VectorDatabase`/`VectorIndex`, kept apart from the searched models: entries are only an ID and an embedding, and searches don't filter. `InMemoryDatabase` (`ram`), `JsonFileDatabase` (`json-files`), `MongoDatabase` (`mongodb`, `mongodb+srv`: Atlas) and `PostgresDatabase` (`postgresql`: pgvector) implement it; `vectorIndexed`/`rebuild` keep an index in step with the rows of a table matching a condition. `Table` has no vector search.
- **database-processor/**: KSP code generator for type-safe database queries
- **database-mongodb/**: MongoDB implementation
- **database-postgres/**: PostgreSQL implementation (uses Exposed ORM)
- **database-jsonfile/**: JSON file-based database (for testing/development)
- **database-sqlite/**: Local SQLite database on every platform (`native://`), via `androidx.sqlite`; conditions and modifications translate to SQL. JVM tests run here; Apple tests need `xcrun`, and Android needs a device.
- **database-mapformat/**: Flattens models into columns and child-table rows; shared by `database-sql`, `database-postgres`, and `database-sqlite`
- **database-test/**: Shared test suite used by all database implementations (`VectorIndexTests` for vector databases)

#### Cache Modules

- **cache/**: Abstract `Cache` interface, in-memory MapCache
- **cache-redis/**: Redis implementation
- **cache-memcached/**: Memcached implementation
- **cache-dynamodb/**: AWS DynamoDB implementation
- **cache-test/**: Shared test suite

#### Other Service Modules

- **files/**: File system abstraction (`ExternalFileSystem`, `ExternalFile`, `ExternalPath`; local `KotlinxIoExternalFileSystem`)
- **files-s3/**: S3 implementation. `?domain=` serves through CloudFront on a custom host; private buckets there use CloudFront signed URLs (`cloudFrontKeyId`, `cloudFrontPrivateKey`) since S3 presigned URLs only work on the S3 host. `awsS3Bucket(customDomain = S3CustomDomain(...))` emits the distribution, certificate, DNS, cache policy and key pair
- **files-azure-blob/**: Azure Blob Storage implementation (`azure-blob://<account>[:<key>]@<container>`; no key = managed identity). Tests need `scripts/azurite.sh` running.
- **files-tika/**: `FileScanner` that checks content against the claimed media type using Apache Tika's magic database (`tika://`, optional `?unknownTypes=allow|block`, `allowedUnknownTypes=`); JVM-only, no native dependencies
- **files-client/**: HTTP client for file systems
- **files-test/**: Shared test suite
- **email/**: Email service abstraction
- **email-javasmtp/**: SMTP implementation
- **sms/**: SMS service abstraction
- **sms-twilio/**: Twilio implementation
- **geocoding/**: Geocoding abstraction (forward, reverse, autocomplete sessions + resolve) plus caching and rate-limiting decorators
- **geocoding-local/**: Offline US geocoding from a bundled public-domain Census Gazetteer extract; no key, no network
- **geocoding-stadia/**: Stadia Maps (hosted Pelias) implementation
- **geocoding-google/**: Google Maps Platform implementation (Places API (New) for autocomplete sessions)
- **geocoding-aws/**: Amazon Location Service (Places v2) implementation, IAM auth
- **geocoding-azure/**: Azure Maps Search implementation (subscription key or Entra ID); resolve re-geocodes the suggested address, since Azure has no place IDs
- **geocoding-nominatim/**: OpenStreetMap Nominatim implementation, self-throttling to its usage policy
- **pubsub/**: Pub/sub messaging abstraction
- **notifications/**: Push notification abstraction
- **notifications-fcm/**: Firebase Cloud Messaging implementation

#### Observability

- **otel-jvm/**: OpenTelemetry integration for JVM
- **telemetry-sentry/**: `TelemetryBackend` wrapper that also sends `reportException`s to Sentry: `sentry://<key>@<host>/<projectId>/<wrapped telemetry URL>` (the DSN with `https` swapped for `sentry`, then e.g. `otlp-grpc://localhost:4317`)

### Database Abstraction in Detail

The database abstraction provides **type-safe queries** via KSP code generation:

**Model Definition:**

```kotlin
@Queryable
data class User(
    override val _id: UUID = UUID.random(),
    @Index(unique = true) val email: String,
    val age: Int,
    val friends: List<UUID>
) : HasId<UUID>
```

**Generated Code:**
The KSP processor generates an optic (`Lens`/`Optic` from `com.lightningkite.services.database.optics`) for each field, enabling type-safe queries:

```kotlin
// Type-safe queries using generated paths
val adults = userTable.find(
    condition = User.path.age greaterThan 18
)

// Type-safe updates
userTable.updateOne(
    condition = User.path.email eq "john@example.com",
    modification = modification { it.age assign 25 }
)

// Aggregations
val countByAge = userTable.groupCount(groupBy = User.path.age)
```

### Testing Pattern

Service implementations use a **shared test suite pattern**:

1. Abstract test classes in `-test` modules (e.g., `database-test/`) define comprehensive test suites
2. Implementation modules extend these tests with their specific service instance:

```kotlin
// In database-mongodb module
class MongodbConditionTests : ConditionTests() {
    override val database: Database = mongoClient
}
```

This ensures all implementations satisfy the same contract.

## Development Workflow

### Working with Database Models

1. Define your model with `@Queryable`
2. Run `./gradlew :database:kspCommonMainKotlinMetadata` to generate field paths
3. Use generated paths for type-safe queries

### Adding a New Service Implementation

1. Create a new module (e.g., `cache-newcache`)
2. Add dependency on the abstraction module (e.g., `:cache`)
3. Implement the service interface
4. Register URL schemes in the companion object init block
5. Add tests extending the shared test suite from `-test` module

### Testing with Real Services

Many tests require real service instances (MongoDB, Redis, etc.). URL schemes with `-test` suffix (e.g.,
`mongodb-test://`) often start ephemeral instances for testing.

## Important Patterns

### URL-Based Configuration

Services use URL strings for configuration. Common schemes:

- `ram` or `ram://` - In-memory implementation
- `mongodb://...` - MongoDB
- `postgresql://...` - PostgreSQL
- `redis://...` - Redis
- `file://path` - Local file system
- `s3://bucket/prefix` - AWS S3

### Serverless Awareness

Services support `disconnect()`/`connect()` for serverless environments (AWS Lambda, SnapStart) where long-lived
connections aren't guaranteed.

### Serialization

All services use `context.internalSerializersModule` for consistent serialization. Custom types must be registered in
the SerializersModule.

### Explicit API Mode

Most modules use `explicitApi()`, requiring public visibility modifiers and return types.

## Multiplatform Targets

- **JVM**: Full support (Java 8+)
- **Android**: API 21+ (uses desugaring for newer APIs)
- **JS**: Browser target
- **iOS**: iosX64, iosArm64, iosSimulatorArm64
- **macOS**: macosX64, macosArm64

Note: Not all service implementations support all platforms. Database implementations are typically JVM-only.
