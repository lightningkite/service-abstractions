package com.lightningkite.services.subscription.stripe

import com.lightningkite.services.telemetry.TelemetryAttributes
import com.lightningkite.services.telemetry.TelemetryKey
import com.lightningkite.services.telemetry.TelemetryTrace
import com.lightningkite.services.SettingContext
import com.lightningkite.services.data.HealthStatus
import com.lightningkite.services.data.TypedData
import com.lightningkite.services.database.HasId
import com.lightningkite.services.database.SecurityException
import com.lightningkite.services.telemetry.telemetryTrace
import com.lightningkite.services.subscription.*
import com.lightningkite.services.subscription.Customer
import com.lightningkite.services.subscription.Subscription
import com.lightningkite.services.webhooksubservice.HttpAdapter
import com.lightningkite.services.webhooksubservice.WebhookAdapter
import com.stripe.Stripe
import com.stripe.exception.InvalidRequestException
import com.stripe.model.*
import com.stripe.model.checkout.Session
import com.stripe.net.Webhook
import com.stripe.param.*
import com.stripe.param.checkout.SessionCreateParams
import kotlinx.serialization.Serializable
import kotlin.time.Instant

/**
 * Stripe implementation of SubscriptionService.
 *
 * This implementation uses the Stripe Java SDK to interact with the Stripe API
 * for managing subscriptions, customers, and handling webhooks.
 *
 * ## URL Scheme
 *
 * - `stripe://apiKey@webhookSecret` - Full configuration with static webhook secret
 * - `stripe://apiKey` - API key only, requires database for dynamic webhook creation
 *
 * ## Configuration Examples
 *
 * ```kotlin
 * // Static webhook secret (manual setup)
 * SubscriptionService.Settings("stripe://sk_test_xxx@whsec_xxx")
 *
 * // Dynamic webhook creation (automatic setup with database)
 * SubscriptionService.Settings("stripe://sk_test_xxx")
 * // Then call: service.onEvent(database).configureWebhook(webhookUrl)
 * ```
 *
 * ## Webhook Modes
 *
 * ### Static Mode (webhook secret in URL or env var)
 * - Webhook must be configured manually in Stripe Dashboard
 * - Webhook secret provided at service creation time
 * - No database required
 *
 * ### Dynamic Mode (database provided to onEvent)
 * - Webhook is created automatically via Stripe API
 * - Secret is stored in database for persistence across restarts
 * - Fully automated webhook setup
 *
 * ## Stripe Dashboard Setup (Static Mode)
 *
 * 1. Create products and prices in the Stripe Dashboard
 * 2. Configure the Customer Portal settings
 * 3. Set up webhook endpoint for your server
 * 4. Subscribe to these webhook events:
 *    - `checkout.session.completed`
 *    - `customer.subscription.created`
 *    - `customer.subscription.updated`
 *    - `customer.subscription.deleted`
 *    - `invoice.payment_succeeded`
 *    - `invoice.payment_failed`
 *
 * @property name Service name for logging
 * @property context Service context
 * @property apiKey Stripe API key (starts with sk_test_ or sk_live_)
 * @property staticWebhookSecret Optional static webhook signing secret (starts with whsec_)
 */
public class StripeSubscriptionService(
    override val name: String,
    override val context: SettingContext,
    private val apiKey: String,
    private val staticWebhookSecret: String,
) : SubscriptionService {

    init {
        // TODO: global apiKey limits multiple service instances
        Stripe.apiKey = apiKey
    }

    override suspend fun createCustomer(
        email: String,
        name: String?,
        metadata: Map<String, String>,
    ): SubscriptionCustomerId = telemetryTrace(
        "create_customer",
        attributes = TelemetryAttributes {
            put(TelemetryKey.OfString("subscription.operation"), "create_customer")
            put(TelemetryKey.OfString("subscription.customer_email"), email)
            put(TelemetryKey.OfString("subscription.provider"), "stripe")
        }
    ) { span ->
        val params = CustomerCreateParams.builder()
            .setEmail(email)
            .apply {
                name?.let { setName(it) }
                metadata.forEach { (k, v) -> putMetadata(k, v) }
            }
            .build()

        val customer = com.stripe.model.Customer.create(params)
        val customerId = SubscriptionCustomerId(customer.id)

        span.enrich(TelemetryAttributes { put(TelemetryKey.OfString("subscription.customer_id"), customerId.value) })

        customerId
    }

    override suspend fun getCustomer(customerId: SubscriptionCustomerId): Customer? = telemetryTrace(
        "get_customer",
        attributes = TelemetryAttributes {
            put(TelemetryKey.OfString("subscription.operation"), "get_customer")
            put(TelemetryKey.OfString("subscription.customer_id"), customerId.value)
            put(TelemetryKey.OfString("subscription.provider"), "stripe")
        }
    ) { span ->
        try {
            val stripeCustomer = com.stripe.model.Customer.retrieve(customerId.value)
            if (stripeCustomer.deleted == true) {
                span.enrich(TelemetryAttributes { put(TelemetryKey.OfBoolean("subscription.customer_found"), false) })
                return@telemetryTrace null
            }

            span.enrich(TelemetryAttributes { put(TelemetryKey.OfBoolean("subscription.customer_found"), true) })

            Customer(
                id = SubscriptionCustomerId(stripeCustomer.id),
                email = stripeCustomer.email,
                name = stripeCustomer.name,
                metadata = stripeCustomer.metadata ?: emptyMap(),
                defaultPaymentMethodId = stripeCustomer.invoiceSettings?.defaultPaymentMethod
            )
        } catch (e: InvalidRequestException) {
            if (e.statusCode == 404) {
                span.enrich(TelemetryAttributes { put(TelemetryKey.OfBoolean("subscription.customer_found"), false) })
                null
            } else {
                throw e
            }
        }
    }

    override suspend fun checkoutUrl(request: CheckoutSessionRequest): String = telemetryTrace(
        "create_checkout_session",
        attributes = TelemetryAttributes {
            put(TelemetryKey.OfString("subscription.operation"), "create_checkout_session")
            put(TelemetryKey.OfString("subscription.price_id"), request.priceId.value)
            put(TelemetryKey.OfLong("subscription.quantity"), request.quantity.toLong())
            put(TelemetryKey.OfString("subscription.provider"), "stripe")
            request.customerId?.let { put(TelemetryKey.OfString("subscription.customer_id"), it.value) }
            request.trialPeriodDays?.let { put(TelemetryKey.OfLong("subscription.trial_period_days"), it.toLong()) }
        }
    ) { span ->
        val paramsBuilder = SessionCreateParams.builder()
            .setMode(SessionCreateParams.Mode.SUBSCRIPTION)
            .setSuccessUrl(request.successUrl)
            .setCancelUrl(request.cancelUrl)
            .addLineItem(
                SessionCreateParams.LineItem.builder()
                    .setPrice(request.priceId.value)
                    .setQuantity(request.quantity.toLong())
                    .build()
            )

        // Without a customer, subscription mode always creates one
        val customerId = request.customerId
        if (customerId != null) {
            paramsBuilder.setCustomer(customerId.value)
        } else {
            request.customerEmail?.let { paramsBuilder.setCustomerEmail(it) }
        }

        paramsBuilder.setSubscriptionData(
            SessionCreateParams.SubscriptionData.builder()
                .putAllMetadata(request.metadata)
                .apply { request.trialPeriodDays?.let { setTrialPeriodDays(it.toLong()) } }
                .build()
        )

        // Promo codes
        if (request.allowPromotionCodes) {
            paramsBuilder.setAllowPromotionCodes(true)
        }

        // Metadata of the session itself, which the checkout.session.completed event carries
        request.metadata.forEach { (k, v) -> paramsBuilder.putMetadata(k, v) }

        val session = Session.create(paramsBuilder.build())

        span.enrich(TelemetryAttributes { put(TelemetryKey.OfString("subscription.checkout_session_id"), session.id) })

        session.url
    }

    override suspend fun manageSubscriptionUrl(subscriptionId: SubscriptionId, returnUrl: String): String = telemetryTrace(
        "create_billing_portal_session",
        attributes = TelemetryAttributes {
            put(TelemetryKey.OfString("subscription.operation"), "create_billing_portal_session")
            put(TelemetryKey.OfString("subscription.subscription_id"), subscriptionId.value)
            put(TelemetryKey.OfString("subscription.provider"), "stripe")
        }
    ) { span ->
        val sub = getSubscription(subscriptionId)
            ?: throw IllegalArgumentException("Subscription not found: ${subscriptionId.value}")

        span.enrich(TelemetryAttributes { put(TelemetryKey.OfString("subscription.customer_id"), sub.customerId.value) })

        val params = com.stripe.param.billingportal.SessionCreateParams.builder()
            .setCustomer(sub.customerId.value)
            .setReturnUrl(returnUrl)
            .build()

        val session = com.stripe.model.billingportal.Session.create(params)

        span.enrich(TelemetryAttributes { put(TelemetryKey.OfString("subscription.portal_session_id"), session.id) })

        session.url
    }

    override suspend fun getSubscription(subscriptionId: SubscriptionId): Subscription? = telemetryTrace(
        "get_subscription",
        attributes = TelemetryAttributes {
            put(TelemetryKey.OfString("subscription.operation"), "get_subscription")
            put(TelemetryKey.OfString("subscription.subscription_id"), subscriptionId.value)
            put(TelemetryKey.OfString("subscription.provider"), "stripe")
        }
    ) { span ->
        try {
            val stripeSub = com.stripe.model.Subscription.retrieve(subscriptionId.value)
            val subscription = stripeSub.toSubscription()

            span.enrich(TelemetryAttributes {
                put(TelemetryKey.OfString("subscription.status"), subscription.status.name)
                put(TelemetryKey.OfString("subscription.customer_id"), subscription.customerId.value)
            })

            subscription
        } catch (e: InvalidRequestException) {
            if (e.statusCode == 404) {
                span.enrich(TelemetryAttributes { put(TelemetryKey.OfBoolean("subscription.found"), false) })
                null
            } else {
                throw e
            }
        }
    }

    override suspend fun getSubscriptions(customerId: SubscriptionCustomerId): List<Subscription> = telemetryTrace(
        "list_subscriptions",
        attributes = TelemetryAttributes {
            put(TelemetryKey.OfString("subscription.operation"), "list_subscriptions")
            put(TelemetryKey.OfString("subscription.customer_id"), customerId.value)
            put(TelemetryKey.OfString("subscription.provider"), "stripe")
        }
    ) { span ->
        val params = SubscriptionListParams.builder()
            .setCustomer(customerId.value)
            .setLimit(100)
            .build()

        val subscriptions = com.stripe.model.Subscription.list(params).autoPagingIterable().map { it.toSubscription() }

        span.enrich(TelemetryAttributes { put(TelemetryKey.OfLong("subscription.count"), subscriptions.size.toLong()) })

        subscriptions
    }

    override suspend fun cancelSubscription(subscriptionId: SubscriptionId, immediately: Boolean): Subscription =
        telemetryTrace(
            "cancel_subscription",
            attributes = TelemetryAttributes {
                put(TelemetryKey.OfString("subscription.operation"), "cancel_subscription")
                put(TelemetryKey.OfString("subscription.subscription_id"), subscriptionId.value)
                put(TelemetryKey.OfBoolean("subscription.cancel_immediately"), immediately)
                put(TelemetryKey.OfString("subscription.provider"), "stripe")
            }
        ) { span ->
            val subscription = com.stripe.model.Subscription.retrieve(subscriptionId.value)

            span.enrich(TelemetryAttributes { put(TelemetryKey.OfString("subscription.customer_id"), subscription.customer) })

            val result = if (immediately) {
                subscription.cancel().toSubscription()
            } else {
                subscription.update(
                    SubscriptionUpdateParams.builder()
                        .setCancelAtPeriodEnd(true)
                        .build()
                ).toSubscription()
            }

            span.enrich(TelemetryAttributes { put(TelemetryKey.OfString("subscription.status"), result.status.name) })

            result
        }

    // Note: Stripe does support pausing via pause_collection, but it's less common
    // We leave the default UnsupportedOperationException for now

    override val onEvent: WebhookAdapter<SubscriptionEvent?> = object : WebhookAdapter<SubscriptionEvent?> {
        override suspend fun configureWebhook(httpUrl: String) {
            val params = WebhookEndpointListParams.builder()
                .setLimit(100)
                .build()

            val webhooks = WebhookEndpoint.list(params)
            val existing = webhooks.data.find { it.url == httpUrl && it.status == "enabled" }
            if (existing == null) throw IllegalArgumentException("Webhook not found: $httpUrl")
        }

        /**
         * Parses an incoming Stripe webhook event.
         *
         * **Note**: [body] is a single-use [TypedData] — do not call [TypedData.text] more than once.
         */
        override suspend fun parse(
            queryParameters: List<Pair<String, String>>,
            headers: Map<String, List<String>>,
            body: TypedData,
        ): SubscriptionEvent? = telemetryTrace(
            "webhook.parse",
            attributes = TelemetryAttributes {
                put(TelemetryKey.OfString("subscription.operation"), "webhook_parse")
                put(TelemetryKey.OfString("subscription.provider"), "stripe")
            }
        ) { span -> parseInternal(span, headers, body) }

        private suspend fun parseInternal(
            span: TelemetryTrace,
            headers: Map<String, List<String>>,
            body: TypedData,
        ): SubscriptionEvent? {
            val payload = body.text()

            // Get signature header (case-insensitive lookup)
            val sigHeader = headers.entries
                .firstOrNull { it.key.equals("stripe-signature", ignoreCase = true) }
                ?.value?.joinToString(",")
                ?: throw IllegalArgumentException("Missing Stripe-Signature header")

            val secret = staticWebhookSecret

            // Verify webhook signature
            val event: Event = try {
                Webhook.constructEvent(payload, sigHeader, secret)
            } catch (e: Exception) {
                throw SecurityException("Invalid webhook signature: ${e.message}")
            }

            span.enrich(TelemetryAttributes {
                put(TelemetryKey.OfString("webhook.event_id"), event.id)
                put(TelemetryKey.OfString("webhook.event_type"), event.type)
            })

            val result = parseEvent(event)

            span.enrich(TelemetryAttributes { put(TelemetryKey.OfBoolean("webhook.parsed"), result != null) })

            return result
        }

        private fun parseEvent(event: Event): SubscriptionEvent? {
            // Try automatic deserialization first, fall back to manual if API version mismatch
            val dataObject: StripeObject = event.dataObjectDeserializer.`object`.orElse(null)
                ?: throw IllegalArgumentException("Unable to deserialize Stripe event data. event.dataObjectDeserializer: ${event.dataObjectDeserializer}, json: ${event.data}")

            return when (event.type) {
                // TODO: String constants?  What is this, Javascript?  Replace with constants
                "checkout.session.completed" -> {
                    val session = dataObject as Session
                    SubscriptionEvent.CheckoutCompleted(
                        providerEventId = event.id,
                        sessionId = CheckoutSessionId(session.id),
                        customerId = SubscriptionCustomerId(session.customer ?: return null),
                        subscriptionId = session.subscription?.let { SubscriptionId(it) },
                        metadata = session.metadata ?: emptyMap()
                    )
                }

                "customer.subscription.created" -> {
                    val sub = dataObject as com.stripe.model.Subscription
                    SubscriptionEvent.SubscriptionCreated(
                        providerEventId = event.id,
                        subscription = sub.toSubscription()
                    )
                }

                "customer.subscription.updated" -> {
                    val sub = dataObject as com.stripe.model.Subscription
                    val previousAttributes = event.data.previousAttributes
                        ?.mapValues { it.value?.toString() ?: "" }
                        ?: emptyMap()
                    SubscriptionEvent.SubscriptionUpdated(
                        providerEventId = event.id,
                        subscription = sub.toSubscription(),
                        previousAttributes = previousAttributes
                    )
                }

                "customer.subscription.deleted" -> {
                    val sub = dataObject as com.stripe.model.Subscription
                    SubscriptionEvent.SubscriptionDeleted(
                        providerEventId = event.id,
                        subscription = sub.toSubscription()
                    )
                }

                "customer.subscription.paused" -> {
                    val sub = dataObject as com.stripe.model.Subscription
                    SubscriptionEvent.SubscriptionPaused(
                        providerEventId = event.id,
                        subscription = sub.toSubscription()
                    )
                }

                "customer.subscription.resumed" -> {
                    val sub = dataObject as com.stripe.model.Subscription
                    SubscriptionEvent.SubscriptionResumed(
                        providerEventId = event.id,
                        subscription = sub.toSubscription()
                    )
                }

                "invoice.payment_succeeded" -> {
                    val invoice = dataObject as Invoice
                    SubscriptionEvent.PaymentSucceeded(
                        providerEventId = event.id,
                        subscriptionId = SubscriptionId(
                            invoice.parent?.subscriptionDetails?.subscription ?: return null
                        ),
                        customerId = SubscriptionCustomerId(invoice.customer),
                        amountCents = invoice.amountPaid,
                        currency = invoice.currency
                    )
                }

                "invoice.payment_failed" -> {
                    val invoice = dataObject as Invoice
                    SubscriptionEvent.PaymentFailed(
                        providerEventId = event.id,
                        subscriptionId = SubscriptionId(
                            invoice.parent?.subscriptionDetails?.subscription ?: return null
                        ),
                        customerId = SubscriptionCustomerId(invoice.customer),
                        amountCents = invoice.amountDue,
                        currency = invoice.currency,
                        failureMessage = invoice.lastFinalizationError?.message
                    )
                }

                else -> throw IllegalArgumentException("Unhandled Stripe event type: ${event.type}")
            }
        }

        override suspend fun pull(): Set<SubscriptionEvent?> = emptySet()

        override suspend fun render(output: Unit): HttpAdapter.HttpResponseLike {
            // Stripe expects 200 OK with empty body
            return HttpAdapter.HttpResponseLike(200, emptyMap(), null)
        }
    }

    override suspend fun healthCheck(): HealthStatus {
        return try {
            // Simple API call to verify credentials work
            com.stripe.model.Balance.retrieve()
            HealthStatus(HealthStatus.Level.OK, additionalMessage = "Stripe API connected")
        } catch (e: Exception) {
            HealthStatus(HealthStatus.Level.ERROR, additionalMessage = "Stripe API error: ${e.message}")
        }
    }

    private fun com.stripe.model.Subscription.toSubscription(): Subscription {
        return Subscription(
            id = SubscriptionId(this.id),
            customerId = SubscriptionCustomerId(this.customer),
            status = when (this.status) {
                "active" -> SubscriptionStatus.ACTIVE
                "trialing" -> SubscriptionStatus.TRIALING
                "past_due" -> SubscriptionStatus.PAST_DUE
                "canceled" -> SubscriptionStatus.CANCELED
                "unpaid" -> SubscriptionStatus.UNPAID
                "incomplete" -> SubscriptionStatus.INCOMPLETE
                "incomplete_expired" -> SubscriptionStatus.INCOMPLETE_EXPIRED
                "paused" -> SubscriptionStatus.PAUSED
                else -> SubscriptionStatus.ACTIVE
            },
            priceId = SubscriptionPriceId(this.items?.data?.firstOrNull()?.price?.id ?: ""),
            quantity = this.items?.data?.firstOrNull()?.quantity?.toInt() ?: 1,
            currentPeriodStart = Instant.fromEpochSeconds(this.items?.data?.firstOrNull()?.currentPeriodStart ?: 0L),
            currentPeriodEnd = Instant.fromEpochSeconds(this.items?.data?.firstOrNull()?.currentPeriodEnd ?: 0L),
            cancelAtPeriodEnd = this.cancelAtPeriodEnd ?: false,
            canceledAt = this.canceledAt?.let { Instant.fromEpochSeconds(it) },
            trialStart = this.trialStart?.let { Instant.fromEpochSeconds(it) },
            trialEnd = this.trialEnd?.let { Instant.fromEpochSeconds(it) },
            metadata = this.metadata ?: emptyMap()
        )
    }

    public companion object {
        /**
         * Creates a Stripe settings URL with static webhook secret.
         *
         * @param apiKey Stripe API key (sk_test_xxx or sk_live_xxx)
         * @param webhookSecret Webhook signing secret (whsec_xxx)
         */
        public fun SubscriptionService.Settings.Companion.stripe(
            apiKey: String,
            webhookSecret: String,
        ): SubscriptionService.Settings = SubscriptionService.Settings("stripe://$apiKey@$webhookSecret")

        init {
            SubscriptionService.Settings.register("stripe") { name, url, context ->
                // Parse: stripe://apiKey@webhookSecret or stripe://apiKey
                val regex = Regex("""stripe://([^@]+)(?:@(.+))?""")
                val match = regex.matchEntire(url)
                    ?: throw IllegalArgumentException(
                        "Invalid Stripe URL. Expected format: stripe://apiKey@webhookSecret or stripe://apiKey"
                    )

                val apiKey = match.groupValues[1]
                val webhookSecret = match.groupValues[2].takeIf { it.isNotBlank() }
                    ?: System.getenv("STRIPE_WEBHOOK_SECRET")
                    ?: throw IllegalArgumentException("Missing STRIPE_WEBHOOK_SECRET environment variable")

                StripeSubscriptionService(name, context, apiKey, webhookSecret)
            }
        }
    }

    @Serializable
    public data class WebhookSecret(
        override val _id: String,
        val secret: String,
        val providerWebhookId: String,
        val createdAt: Instant,
    ) : HasId<String>
}
