package com.lightningkite.services.files.clamav

import com.lightningkite.services.SettingContext
import com.lightningkite.services.data.HealthStatus
import com.lightningkite.services.files.*
import com.lightningkite.services.telemetry.*
import kotlinx.coroutines.*
import kotlinx.io.asInputStream
import xyz.capybara.clamav.ClamavClient
import xyz.capybara.clamav.Platform
import xyz.capybara.clamav.commands.scan.result.ScanResult
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/**
 * ClamAV antivirus implementation of the FileScanner abstraction.
 *
 * Provides malware scanning capabilities using ClamAV daemon (clamd) via TCP connection.
 * This scanner requires access to a running ClamAV daemon instance.
 *
 * ## Features
 *
 * - **Virus detection**: Scans files for malware using ClamAV virus definitions
 * - **Stream scanning**: Sends file contents to clamd via network stream (no disk writes)
 * - **Health monitoring**: Validates clamd connectivity via ping
 * - **Platform support**: Works with Unix socket or TCP connections (JVM/UNIX/WINDOWS)
 *
 * ## Supported URL Schemes
 *
 * - `clamav://host:port/platform` - Connect to ClamAV daemon
 *
 * Format: `clamav://[host]:[port]/[UNIX|JVM_PLATFORM|WINDOWS]`
 *
 * ## Configuration Examples
 *
 * ```kotlin
 * // Local ClamAV daemon on default port
 * FileScanner.Settings("clamav://localhost:3310/JVM_PLATFORM")
 *
 * // Production ClamAV on remote host
 * FileScanner.Settings("clamav://clamav.internal:3310/UNIX")
 *
 * // Using helper function
 * FileScanner.Settings.Companion.clamav(host = "localhost", port = 3310, platform = Platform.UNIX)
 * ```
 *
 * ## Implementation Notes
 *
 * - **Requires whole file**: This scanner needs the complete file contents (FileScanner.Requires.Whole)
 * - **Network dependency**: Requires network access to clamd daemon
 * - **Cached client**: ClamAV client is reused across calls; recreated on scan/connection errors.
 * - **Stream processing**: File contents streamed directly to clamd (no temp files)
 * - **Exception on detection**: Throws FileScanException if virus found
 *
 * ## Important Gotchas
 *
 * - **clamd must be running**: Scanner will fail if clamd is not accessible
 * - **Virus definitions**: Ensure clamd has up-to-date virus definitions (via freshclam)
 * - **Max file size**: clamd has default limits (StreamMaxLength, typically 25MB)
 * - **Network timeout**: Health check uses a 5-second timeout; [scan] uses [scanTimeout] (default 30s)
 * - **Platform parameter**: Must match clamd socket configuration (UNIX socket vs TCP)
 * - **No streaming resume**: If scan fails mid-stream, entire file must be rescanned
 *
 * ## ClamAV Daemon Setup
 *
 * You need a running ClamAV daemon. Typical setup:
 * ```bash
 * # Install ClamAV
 * apt-get install clamav-daemon
 *
 * # Update virus definitions
 * freshclam
 *
 * # Start daemon
 * systemctl start clamav-daemon
 *
 * # Configure TCP access in /etc/clamav/clamd.conf
 * TCPSocket 3310
 * TCPAddr 0.0.0.0
 * ```
 *
 * @property name Service name for logging/metrics
 * @property context Service context
 * @property get Factory for creating a fresh ClamAV client (used on first use and after errors)
 * @property scanTimeout Maximum time to wait for a single [scan] call. The underlying clamd client
 * uses a plain blocking socket that cancellation can't abort, and has no timeout unless one is passed
 * to its constructor, so an unresponsive daemon would otherwise wedge the calling coroutine forever;
 * a timeout is treated as a scan failure (fail-closed). Clients made by `get` should also be given a
 * timeout (the `clamav://` settings use this one), so an abandoned call doesn't hold its thread forever.
 */
public class ClamAvFileScanner(
    override val name: String,
    override val context: SettingContext,
    private val get: () -> ClamavClient,
    private val scanTimeout: Duration = 30.seconds,
) : FileScanner {

    /** Cached client instance. Recreated on ScannerException or connection error. */
    @Volatile
    private var cachedClient: ClamavClient? = null

    private fun client(): ClamavClient = cachedClient ?: get().also { cachedClient = it }

    private fun invalidateClient() {
        cachedClient = null
    }

    /** Runs client calls outside the calling coroutine, so a call that won't return can be abandoned. */
    private val blockingCalls = CoroutineScope(Dispatchers.IO)

    public companion object {

        private val contentTypeKey = TelemetryKey.OfString("content_type")
        private val resultsKey = TelemetryKey.OfString("clamav.result")
        private val virusesKey = TelemetryKey.OfString("clamav.viruses")

        public fun FileScanner.Settings.Companion.clamav(
            host: String = "localhost",
            port: Int = 3310,
            platform: Platform = Platform.UNIX,
            scanTimeout: Duration = 30.seconds,
        ): FileScanner.Settings =
            FileScanner.Settings("clamav://$host:$port/$platform?timeoutSeconds=${scanTimeout.inWholeSeconds}")

        init {
            FileScanner.Settings.register("clamav") { name, url, context ->
                Regex("""clamav://(?<host>[^:/]+):?(?<port>[0-9]+)?/(?<platform>[^/?]+)?(\?(?<params>.*))?""").matchEntire(
                    url
                )
                    ?.let { match ->
                        val host = match.groups.get("host")!!.value
                        val port = match.groups.get("port")?.value?.toInt() ?: 3310
                        val platform =
                            match.groups.get("platform")?.value?.let { Platform.valueOf(it) } ?: Platform.JVM_PLATFORM
                        val timeoutSeconds = match.groups.get("params")?.value
                            ?.split("&")
                            ?.map { it.substringBefore('=') to it.substringAfter('=', "") }
                            ?.firstOrNull { it.first == "timeoutSeconds" }
                            ?.second?.toLongOrNull()
                        val scanTimeout = timeoutSeconds?.seconds ?: 30.seconds
                        // The client's own timeout bounds its connect and every read (0 = none).
                        val clientTimeoutMillis = scanTimeout.inWholeMilliseconds
                            .coerceIn(0, Int.MAX_VALUE.toLong()).toInt()
                        ClamAvFileScanner(
                            name,
                            context,
                            get = { ClamavClient(host, port, platform, clientTimeoutMillis) },
                            scanTimeout = scanTimeout,
                        )
                    }
                    ?: throw IllegalStateException("Invalid ClamAV. It must follow the pattern: clamav://host[:port]/[UNIX or WINDOWS]")
            }
        }
    }

    override suspend fun scan(file: ExternalFile): Unit = telemetryTrace(
        "scan",
    ) { span ->
        val startedAt = TimeSource.Monotonic.markNow()

        val result = file.get()?.use { item ->
            span.enrich(contentTypeKey to item.mediaType.toString())
            val client = client()
            val source = item.data.source()
            // The clamav-client does its I/O on a plain blocking java.net.Socket, which neither a
            // coroutine cancellation nor a thread interrupt can abort. So the call runs detached from
            // this coroutine, and scan() only waits for it: withTimeout can always abandon the await,
            // even when the call itself is stuck. An abandoned call keeps its IO thread until the
            // client's own socket timeout (set from scanTimeout by the clamav:// settings) ends it.
            val scanning = blockingCalls.async { client.scan(source.asInputStream()) }
            try {
                withTimeout(scanTimeout) { scanning.await() }
            } catch (e: Exception) {
                scanning.cancel()
                // Invalidate the cached client - clamd may still be mid-response on that connection.
                invalidateClient()
                // A timeout can also surface as the client's own socket timeout, wrapped in its
                // CommunicationException, just as scanTimeout runs out. So the elapsed time, not only
                // the exception type, identifies a timeout.
                if (e is TimeoutCancellationException || startedAt.elapsedNow() >= scanTimeout) {
                    // Fail-closed: a scanner that can't be reached within the timeout must never be
                    // treated as "file is clean". FileScanException makes this an unambiguous scan
                    // failure rather than something mistakable for routine coroutine cancellation.
                    throw FileScanException("ClamAV scan timed out after $scanTimeout", e)
                }
                throw e
            }
        } ?: throw FileScanException("File does not exist")

        when (result) {
            ScanResult.OK -> {
                span.enrich(resultsKey to "OK")
            }

            is ScanResult.VirusFound -> {
                val viruses = result.foundViruses.keys.joinToString()
                span.enrich(
                    resultsKey to "VirusFound",
                    virusesKey to viruses
                )
                // Throwing marks the trace's outcome as an error automatically.
                throw FileScanException("File seems to contain malicious content; $viruses")
            }
        }
    }

    override suspend fun healthCheck(): HealthStatus {
        return withContext(Dispatchers.IO) {
            if (get().isReachable(5_000)) HealthStatus(HealthStatus.Level.OK)
            else HealthStatus(HealthStatus.Level.ERROR, additionalMessage = "Service not reachable")
        }
    }
}
