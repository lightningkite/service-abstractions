package com.lightningkite.services.email.mailgun

import com.lightningkite.services.*
import com.lightningkite.services.data.*
import com.lightningkite.services.telemetry.*
import com.lightningkite.services.email.*
import io.ktor.client.*
import io.ktor.client.engine.mock.*
import kotlinx.coroutines.test.runTest
import kotlin.test.*

/** Keeps every attribute recorded on a span. */
private class RecordingTelemetry : TelemetryBackend by TelemetryBackend.Noop {
    val recorded = mutableListOf<TelemetryAttributes>()
    override suspend fun <T> span(
        owner: Namespaced,
        opName: String,
        attributes: TelemetryAttributes,
        dimensions: Set<TelemetryKey<*>>,
        action: suspend (TelemetryTrace) -> T,
    ): T {
        recorded += attributes
        return action(object : TelemetryTrace {
            override fun enrich(attributes: TelemetryAttributes) { recorded += attributes }
            override fun isLoggable(level: LogLevel): Boolean = false
            override fun log(level: LogLevel, message: String, attributes: TelemetryAttributes) {}
        })
    }
}

class MailgunTelemetryTest {
    @Test
    fun spansHoldRecipientDomainsOnly() = runTest {
        val telemetry = RecordingTelemetry()
        val context = TestSettingContext()
        val service = MailgunEmailService(
            name = "test",
            context = object : SettingContext by context {
                override val telemetryBackend: TelemetryBackend get() = telemetry
            },
            key = "key",
            domain = "example.com",
            baseClient = HttpClient(MockEngine { respondOk() }),
        )
        val email = Email(
            subject = "Private subject",
            to = listOf(EmailAddressWithName("person@example.org")),
            cc = listOf(EmailAddressWithName("copied@example.net")),
            plainText = "Hi",
        )

        service.send(email)
        service.sendBulk(email, listOf(EmailPersonalization()))

        val attributes = telemetry.recorded.flatMap { it.map.entries }.associate { it.key.name to it.value }
        assertEquals("example.org", attributes["email.to"])
        assertEquals("example.net", attributes["email.cc"])
        assertFalse(attributes.values.any { "Private subject" in it.toString() }, attributes.toString())
    }
}
