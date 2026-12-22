package com.lightningkite.services.email.javasmtp

import com.lightningkite.services.telemetry.TelemetryAttributes
import com.lightningkite.services.telemetry.TelemetryKey
import com.lightningkite.services.telemetry.TelemetryKeys
import com.lightningkite.services.SettingContext
import com.lightningkite.services.data.MediaType
import com.lightningkite.services.data.TypedData
import com.lightningkite.services.email.*
import com.lightningkite.services.telemetry.telemetryTrace
import jakarta.activation.DataHandler
import jakarta.mail.*
import jakarta.mail.internet.*
import jakarta.mail.util.ByteArrayDataSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.*

/**
 * SMTP email implementation using Jakarta Mail (JavaMail) for sending emails.
 *
 * Provides production-ready email sending with support for:
 * - **SMTP authentication**: Username/password authentication
 * - **TLS/SSL encryption**: Automatic configuration based on port (465 SSL, 587 STARTTLS)
 * - **Bulk sending**: Efficient batch operations with persistent connections
 * - **HTML + Plain text**: Multipart alternative format for client compatibility
 * - **Attachments**: Full MIME attachment support (inline and regular)
 * - **Custom headers**: Support for reply-to, CC, BCC, and custom headers
 *
 * ## Supported URL Schemes
 *
 * - `smtp://host:port` - Unauthenticated SMTP (rare)
 * - `smtp://username:password@host:port?fromEmail=...&fromLabel=...` - Authenticated SMTP
 *
 * Format: `smtp://[username]:[password]@[host]:[port]?[params]`
 *
 * Query parameters:
 * - `fromEmail` (required): Default sender email address
 * - `fromLabel` (optional): Default sender display name (defaults to context.projectName)
 * - `insecure` (optional, default `false`): Explicit opt-out of TLS. TLS is required by default —
 *   implicit SSL on port 465, STARTTLS on every other port — regardless of the port number, since
 *   inferring security from the port silently sent credentials in cleartext on non-standard ports
 *   (e.g. Mailtrap's 2525). Only set `insecure=true` for a trusted loopback/internal relay.
 *
 * ## Configuration Examples
 *
 * ```kotlin
 * // Gmail SMTP
 * EmailService.Settings("smtp://myuser@gmail.com:app-password@smtp.gmail.com:587?fromEmail=noreply@example.com&fromLabel=My App")
 *
 * // SendGrid SMTP
 * EmailService.Settings("smtp://apikey:SG.xxx@smtp.sendgrid.net:587?fromEmail=support@example.com")
 *
 * // Office 365
 * EmailService.Settings("smtp://user@company.com:password@smtp.office365.com:587?fromEmail=noreply@company.com")
 *
 * // Using helper function
 * EmailService.Settings.Companion.smtp(
 *     username = "apikey",
 *     password = "SG.xxx",
 *     host = "smtp.sendgrid.net",
 *     port = "587",
 *     fromEmail = "support@example.com",
 *     fromLabel = "Support Team"
 * )
 * ```
 *
 * ## Implementation Notes
 *
 * - **TLS required by default**: Implicit SSL on port 465, STARTTLS on every other port — opt out
 *   explicitly with `?insecure=true` on the URL, never inferred from the port alone
 * - **Multipart emails**: Always sends both HTML and plain text alternatives
 * - **Attachment handling**: Closes attachment streams after sending (important for memory)
 * - **Bulk optimization**: Reuses SMTP connection for bulk sends (faster than individual)
 * - **Session caching**: Jakarta Mail session created once and reused
 *
 * ## Important Gotchas
 *
 * - **Gmail requires app passwords**: Regular passwords don't work with 2FA enabled
 * - **Port 25 often blocked**: Use 587 (STARTTLS) or 465 (SSL) instead
 * - **Attachment memory**: Attachments are loaded into memory; beware of large files
 * - **sendBulk reuses connection**: More efficient but connection failures affect entire batch
 * - **HTML rendering**: Different email clients render HTML differently (test thoroughly)
 * - **From address**: Some providers (Gmail, SendGrid) restrict from addresses to verified domains
 * - **Rate limiting**: SMTP servers may rate limit; consider queuing for high volumes
 *
 * ## Common SMTP Providers
 *
 * | Provider | Host | Port | Notes |
 * |----------|------|------|-------|
 * | Gmail | smtp.gmail.com | 587 | Requires app password |
 * | SendGrid | smtp.sendgrid.net | 587 | Username is always "apikey" |
 * | Mailgun | smtp.mailgun.org | 587 | Region-specific hosts |
 * | Office 365 | smtp.office365.com | 587 | Requires modern auth |
 * | AWS SES | email-smtp.region.amazonaws.com | 587 | Requires SMTP credentials |
 *
 * @property name Service name for logging/metrics
 * @property context Service context
 * @property hostName SMTP server hostname
 * @property port SMTP server port (465 for SSL, 587 for STARTTLS, 25 for plain)
 * @property username SMTP authentication username (null for no auth)
 * @property password SMTP authentication password (null for no auth)
 * @property from Default sender address and name
 * @property requireTls If true (the default), TLS is required — implicit SSL on port 465,
 * STARTTLS on every other port. Set to false only for a trusted loopback/internal relay; this is
 * an explicit opt-out, not inferred from the port number.
 */
public class JavaSmtpEmailService(
    override val name: String,
    override val context: SettingContext,
    public val hostName: String,
    public val port: Int,
    public val username: String?,
    password: String?,
    public val from: EmailAddressWithName,
    public val requireTls: Boolean = true,
) : EmailService {

    public companion object {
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

        public fun EmailService.Settings.Companion.smtp(
            username: String,
            password: String,
            host: String,
            port: String,
            fromEmail: String,
            fromLabel: String? = null,
            insecure: Boolean = false,
        ): EmailService.Settings =
            EmailService.Settings("smtp://$username:$password@$host:$port?fromEmail=$fromEmail" +
                    (if (fromLabel != null) "&fromLabel=$fromLabel" else "") +
                    (if (insecure) "&insecure=true" else ""))

        init {
            EmailService.Settings.register("smtp") { name, url, context ->
                Regex("""smtp://(?:(?<username>[^:]+):(?<password>.+)@)?(?<host>[^:@]+):(?<port>[0-9]+)(?:\?(?<params>.*))?""")
                    .matchEntire(url)
                    ?.let { match ->
                        val port = match.groups["port"]!!.value.toInt()
                        val params = parseParameterString(match.groups["params"]?.value ?: "")
                        JavaSmtpEmailService(
                            name = name,
                            context = context,
                            hostName = match.groups["host"]!!.value,
                            port = port,
                            username = match.groups["username"]?.value,
                            password = match.groups["password"]?.value,
                            from = EmailAddressWithName(
                                value = params["fromEmail"]!!.first(),
                                label = params["fromLabel"]?.first() ?: context.projectName,
                            ),
                            // Explicit opt-out only — omitting the param must never silently downgrade to
                            // no TLS, so this reads "insecure=true" and defaults to false (TLS required).
                            requireTls = params["insecure"]?.first() != "true",
                        )
                    }
                    ?: throw IllegalStateException("Invalid SMTP URL. The URL should match the pattern: smtp://[username]:[password]@[host]:[port]?[params]\nAvailable params are: fromEmail, fromLabel, insecure")

            }
        }
    }

    public val session: Session = Session.getInstance(
        Properties().apply {
            username?.let { username ->
                put("mail.smtp.user", username)
            }
            put("mail.smtp.host", hostName)
            put("mail.smtp.port", port)
            put("mail.smtp.auth", username != null && password != null)
            // Port 465 is implicit SSL; every other port (when TLS is required) uses STARTTLS.
            // Setting both flags true simultaneously is invalid/conflicting session config, not
            // "extra secure" -- exactly one of the two mechanisms may be active at a time.
            val useImplicitSsl = requireTls && port == 465
            val useStartTls = requireTls && port != 465
            put("mail.smtp.ssl.enable", useImplicitSsl.toString())
            put("mail.smtp.starttls.enable", useStartTls.toString())
            put("mail.smtp.starttls.required", useStartTls.toString())
        },
        if (username != null && password != null)
            object : Authenticator() {
                override fun getPasswordAuthentication(): PasswordAuthentication = PasswordAuthentication(
                    username,
                    password
                )
            }
        else
            null
    )

    override suspend fun send(email: Email) {
        if (email.to.isEmpty() && email.cc.isEmpty() && email.bcc.isEmpty()) return

        telemetryTrace("send", attributes = TelemetryAttributes {
            put(TelemetryKey.OfString("email.operation"), "send")
            put(TelemetryKey.OfString("email.system"), "smtp")
            put(TelemetryKeys.Messaging.system, "smtp")
            put(TelemetryKey.OfString("email.smtp.host"), hostName)
            put(TelemetryKey.OfLong("email.smtp.port"), port.toLong())
            put(TelemetryKey.OfString("email.from"), email.from?.value?.toString() ?: from.value.toString())
            put(TelemetryKey.OfString("email.to"), email.to.joinToString(", ") { it.value.toString() })
            put(TelemetryKey.OfString("email.subject"), email.subject)
            if (email.cc.isNotEmpty()) {
                put(TelemetryKey.OfString("email.cc"), email.cc.joinToString(", ") { it.value.toString() })
            }
            if (email.attachments.isNotEmpty()) {
                put(TelemetryKey.OfLong("email.attachments.count"), email.attachments.size.toLong())
            }
        }) { _ ->
            val message = email.copy(from = email.from ?: from).toJavaX(session)
            try {
                withContext(Dispatchers.IO) {
                    Transport.send(message)
                }
            } finally {
                email.attachments.forEach { it.typedData.data.close() }
            }
        }
    }

    override suspend fun sendBulk(template: Email, personalizations: List<EmailPersonalization>) {
        if (personalizations.isEmpty()) return

        telemetryTrace("sendBulk", attributes = TelemetryAttributes {
            put(TelemetryKey.OfString("email.operation"), "sendBulk")
            put(TelemetryKey.OfString("email.system"), "smtp")
            put(TelemetryKeys.Messaging.system, "smtp")
            put(TelemetryKey.OfString("email.smtp.host"), hostName)
            put(TelemetryKey.OfLong("email.smtp.port"), port.toLong())
            put(TelemetryKey.OfString("email.from"), template.from?.value?.toString() ?: from.value.toString())
            put(TelemetryKey.OfString("email.subject"), template.subject)
            put(TelemetryKey.OfLong("email.personalizations.count"), personalizations.size.toLong())
        }) { _ ->
            // Every email needs the attachments, but some data can only be read once.
            val reusable = template.copy(
                from = template.from ?: from,
                attachments = template.attachments.map {
                    it.copy(typedData = TypedData.bytes(it.typedData.data.bytes(), it.typedData.mediaType))
                }
            )
            sendOverOneConnection(personalizations.map { it(reusable) })
        }
    }

    override suspend fun sendBulk(emails: Collection<Email>) {
        if (emails.isEmpty()) return

        telemetryTrace("sendBulk", attributes = TelemetryAttributes {
            put(TelemetryKey.OfString("email.operation"), "sendBulk")
            put(TelemetryKey.OfString("email.system"), "smtp")
            put(TelemetryKeys.Messaging.system, "smtp")
            put(TelemetryKey.OfString("email.smtp.host"), hostName)
            put(TelemetryKey.OfLong("email.smtp.port"), port.toLong())
            put(TelemetryKey.OfString("email.from"), from.value.toString())
            put(TelemetryKey.OfLong("email.count"), emails.size.toLong())
        }) { _ ->
            sendOverOneConnection(emails.map { it.copy(from = it.from ?: from) })
        }
    }

    /** A refused email doesn't stop the ones after it.  The refusals are thrown once every email has been tried. */
    private suspend fun sendOverOneConnection(emails: List<Email>) {
        val messages = emails.map { email ->
            email.toJavaX(session).also { it.saveChanges() }.also { email.attachments.forEach { it.typedData.data.close() } }
        }
        val refusals = mutableListOf<SendFailedException>()
        withContext(Dispatchers.IO) {
            session.transport
                .also { it.connect() }
                .use { transport ->
                    messages.forEach { message ->
                        val recipients = message.allRecipients ?: return@forEach
                        try {
                            transport.sendMessage(message, recipients)
                        } catch (e: SendFailedException) {
                            refusals.add(e)
                            // Some servers hang up after refusing, e.g. when they are rate limiting.
                            if (!transport.isConnected) try {
                                transport.connect()
                            } catch (connectionError: MessagingException) {
                                refusals.forEach(connectionError::addSuppressed)
                                throw connectionError
                            }
                        }
                    }
                }
        }
        refusals.firstOrNull()?.let { first ->
            refusals.drop(1).forEach(first::addSuppressed)
            throw first
        }
    }

    // Attachment data.bytes() and MIME assembly are blocking — run on IO dispatcher.
    private suspend fun Email.toJavaX(session: Session = Session.getDefaultInstance(Properties(), null)): Message =
        withContext(kotlinx.coroutines.Dispatchers.IO) {
            val email = this@toJavaX
            MimeMessage(session).apply {
                subject = email.subject
                email.from?.let { setFrom(InternetAddress(it.value.toString(), it.label)) }
                email.to.map { InternetAddress(it.value.toString(), it.label) }
                    .also { setRecipients(Message.RecipientType.TO, it.toTypedArray()) }
                email.cc.map { InternetAddress(it.value.toString(), it.label) }
                    .also { setRecipients(Message.RecipientType.CC, it.toTypedArray()) }
                email.bcc.map { InternetAddress(it.value.toString(), it.label) }
                    .also { setRecipients(Message.RecipientType.BCC, it.toTypedArray()) }

                email.customHeaders.entries.forEach {
                    addHeader(it.key, it.value.joinToString(","))
                }

                setContent(MimeMultipart("mixed").apply {
                    addBodyPart(MimeBodyPart().apply {
                        setContent(MimeMultipart("alternative").apply {
                            addBodyPart(MimeBodyPart().apply {
                                dataHandler = DataHandler(ByteArrayDataSource(plainText, MediaType.Text.Plain.toString()))
                            })
                            addBodyPart(MimeBodyPart().apply {
                                dataHandler = DataHandler(ByteArrayDataSource(html, MediaType.Text.Html.toString()))
                            })
                        })
                    })
                    // fixed Content-Disposition and added Content-ID for inline/CID support
                    for (attachment in email.attachments) {
                        addBodyPart(MimeBodyPart().apply {
                            disposition = if (attachment.inline) Part.INLINE else Part.ATTACHMENT
                            fileName = attachment.filename
                            if (attachment.inline) {
                                addHeader("Content-ID", "<${attachment.filename}>")
                            }
                            dataHandler = DataHandler(
                                ByteArrayDataSource(
                                    attachment.typedData.data.bytes(),
                                    attachment.typedData.mediaType.toString()
                                )
                            )
                        })
                    }
                })
            }
        }

}
