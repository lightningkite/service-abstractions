package com.lightningkite.services.phonecall.twilio

import com.lightningkite.services.*
import com.lightningkite.services.data.*
import com.lightningkite.services.telemetry.*
import com.lightningkite.services.phonecall.*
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

class TwilioTelemetryTest {
    @Test
    fun pressedDigitsAreCountedNotRecorded() = runTest {
        val telemetry = RecordingTelemetry()
        val context = TestSettingContext()
        val service = TwilioPhoneCallService(
            name = "test",
            context = object : SettingContext by context {
                override val telemetryBackend: TelemetryBackend get() = telemetry
            },
            account = "AC1234567890",
            authToken = "authtoken123",
            defaultFrom = "+15551234567",
        )
        val url = "https://example.com/dtmf"
        service.setWebhookUrlsForTesting(dtmfCallbackUrl = url)
        val params = mapOf("CallSid" to "CA123", "Digits" to "4111222")

        val event = service.onDtmf.parse(
            queryParameters = emptyList(),
            headers = mapOf("X-Twilio-Signature" to listOf(service.computeSignature(url, params))),
            body = TypedData(Data.Text("CallSid=CA123&Digits=4111222"), MediaType.Application.FormUrlEncoded),
        )

        assertEquals("4111222", event.digits)
        val attributes = telemetry.recorded.flatMap { it.map.entries }.associate { it.key.name to it.value }
        assertFalse(attributes.values.any { "4111222" in it.toString() }, attributes.toString())
        assertEquals(7L, attributes["phonecall.dtmf.count"])
    }
}
