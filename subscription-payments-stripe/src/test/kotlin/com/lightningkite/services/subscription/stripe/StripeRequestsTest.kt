package com.lightningkite.services.subscription.stripe

import com.lightningkite.services.TestSettingContext
import com.lightningkite.services.data.Data
import com.lightningkite.services.data.MediaType
import com.lightningkite.services.data.TypedData
import com.lightningkite.services.subscription.*
import com.stripe.Stripe
import com.stripe.net.Webhook
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.test.runTest
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URLDecoder
import kotlin.test.*

/** Checks requests against a local stand-in for Stripe's API, and correctly signed webhook events. */
class StripeRequestsTest {
    private val requests = mutableListOf<Pair<String, Map<String, String>>>()
    private var respond: (path: String, params: Map<String, String>) -> String = { _, _ -> "{}" }
    private val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0).apply {
        createContext("/") { exchange ->
            val form = exchange.requestURI.rawQuery ?: exchange.requestBody.readBytes().decodeToString()
            val params = form.split('&').filter { it.isNotEmpty() }.associate {
                URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('='), "UTF-8")
            }
            requests += exchange.requestURI.path to params
            val response = respond(exchange.requestURI.path, params).toByteArray()
            exchange.sendResponseHeaders(200, response.size.toLong())
            exchange.responseBody.use { it.write(response) }
        }
        start()
    }
    private val service = StripeSubscriptionService("test", TestSettingContext(), "sk_test_abc123", "whsec_test")

    @BeforeTest
    fun useFake() = Stripe.overrideApiBase("http://127.0.0.1:${server.address.port}")

    @AfterTest
    fun stop() {
        Stripe.overrideApiBase(Stripe.LIVE_API_BASE)
        server.stop(0)
    }

    private val checkout = CheckoutSessionRequest(
        priceId = SubscriptionPriceId("price_1"),
        successUrl = "https://example.com/success",
        cancelUrl = "https://example.com/cancel",
    )

    /** Stripe accepts `customer_creation` in payment and setup mode only; subscriptions always create a customer. */
    @Test
    fun checkoutWithoutACustomerLeavesCreatingOneToStripe() = runTest {
        respond = { _, _ -> """{"id":"cs_1","object":"checkout.session","url":"https://checkout.example.com"}""" }
        service.checkoutUrl(checkout.copy(customerEmail = "a@example.com"))
        val params = requests.single().second
        assertEquals("subscription", params["mode"])
        assertEquals("a@example.com", params["customer_email"])
        assertNull(params["customer_creation"])
    }

    @Test
    fun checkoutStoresMetadataWithTheSubscription() = runTest {
        respond = { _, _ -> """{"id":"cs_1","object":"checkout.session","url":"https://checkout.example.com"}""" }
        service.checkoutUrl(checkout.copy(metadata = mapOf("org" to "7"), trialPeriodDays = 14))
        val params = requests.single().second
        assertEquals("7", params["metadata[org]"])
        assertEquals("7", params["subscription_data[metadata][org]"])
        assertEquals("14", params["subscription_data[trial_period_days]"])
    }

    @Test
    fun getSubscriptionsReadsEveryPage() = runTest {
        respond = { _, params ->
            val first = if (params["starting_after"] == null) 1 else 11
            val data = (first..minOf(first + 9, 12)).joinToString(",") {
                """{"id":"sub_$it","object":"subscription","customer":"cus_1","status":"active"}"""
            }
            """{"object":"list","url":"/v1/subscriptions","has_more":${first == 1},"data":[$data]}"""
        }
        val subscriptions = service.getSubscriptions(SubscriptionCustomerId("cus_1"))
        assertEquals((1..12).map { "sub_$it" }, subscriptions.map { it.id.value })
        assertEquals(listOf("cus_1", "cus_1"), requests.map { it.second["customer"] })
    }

    private suspend fun receive(type: String, data: String): SubscriptionEvent? {
        val payload = """{"id":"evt_1","object":"event","api_version":"${Stripe.API_VERSION}","type":"$type","data":{"object":$data}}"""
        val timestamp = System.currentTimeMillis() / 1000
        val signature = Webhook.Util.computeHmacSha256("whsec_test", "$timestamp.$payload")
        return service.onEvent.parse(
            queryParameters = emptyList(),
            headers = mapOf("Stripe-Signature" to listOf("t=$timestamp,v1=$signature")),
            body = TypedData(Data.Text(payload), MediaType.Application.Json),
        )
    }

    @Test
    fun subscriptionInvoiceIsReported() = runTest {
        val event = receive(
            "invoice.payment_succeeded",
            """{"id":"in_1","object":"invoice","customer":"cus_1","amount_paid":500,"currency":"usd",
                "parent":{"type":"subscription_details","subscription_details":{"subscription":"sub_1"}}}"""
        )
        assertEquals("sub_1", assertIs<SubscriptionEvent.PaymentSucceeded>(event).subscriptionId.value)
    }

    @Test
    fun invoiceOutsideASubscriptionIsIgnored() = runTest {
        for (type in listOf("invoice.payment_succeeded", "invoice.payment_failed")) assertNull(
            receive(type, """{"id":"in_1","object":"invoice","customer":"cus_1","amount_paid":500,"amount_due":500,"currency":"usd","parent":null}""")
        )
    }

    @Test
    fun oneTimeCheckoutIsIgnored() = runTest {
        assertNull(receive("checkout.session.completed", """{"id":"cs_1","object":"checkout.session","mode":"payment","customer":null}"""))
    }
}
