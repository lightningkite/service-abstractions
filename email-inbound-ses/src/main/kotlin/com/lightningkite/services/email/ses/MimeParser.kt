package com.lightningkite.services.email.ses

import com.lightningkite.services.data.*
import com.lightningkite.services.email.EmailAddressWithName
import com.lightningkite.services.email.ReceivedAttachment
import jakarta.mail.*
import jakarta.mail.internet.InternetAddress
import jakarta.mail.internet.MimeMessage
import jakarta.mail.internet.MimeUtility
import java.io.ByteArrayInputStream
import java.io.UnsupportedEncodingException
import java.util.*

/**
 * Utilities for parsing MIME messages using Jakarta Mail.
 */
internal object MimeParser {

    // Shared session — Session.getInstance with an empty Properties is stateless and safe to reuse.
    private val session = Session.getInstance(Properties())

    // Real mail clients never nest MIME parts more than a handful of levels deep. Inbound MIME is
    // fully attacker-controlled (anyone can send an email), and SES's payload size cap does nothing
    // to bound nesting depth — a few hundred KB of empty multipart wrappers is enough to blow the
    // JVM stack via unbounded recursion. Fail fast well before that point.
    private const val MAX_MIME_DEPTH = 30

    /**
     * Parse a raw MIME message into a MimeMessage object.
     */
    fun parseRawMime(rawContent: ByteArray): MimeMessage = MimeMessage(session, ByteArrayInputStream(rawContent))

    /**
     * Extract plain text body from a MIME message.
     */
    fun extractPlainText(message: MimeMessage): String? {
        return extractTextPart(message, "text/plain")
    }

    /**
     * Extract HTML body from a MIME message.
     */
    fun extractHtml(message: MimeMessage): String? {
        return extractTextPart(message, "text/html")
    }

    /**
     * Extract a text part with the specified content type.
     */
    private fun extractTextPart(part: Part, contentType: String, depth: Int = 0): String? {
        if (depth > MAX_MIME_DEPTH) throw IllegalArgumentException(
            "MIME message nesting exceeds maximum depth of $MAX_MIME_DEPTH; refusing to parse further"
        )

        if (part.isMimeType(contentType)) {
            if (Part.ATTACHMENT.equals(part.disposition, ignoreCase = true)) return null
            return try {
                part.content as? String
            } catch (e: UnsupportedEncodingException) {
                part.inputStream.readBytes().decodeToString()
            }
        }

        val content = if (part.isMimeType("multipart/*")) part.content else null
        if (content is Multipart) {
            for (i in 0 until content.count) {
                val subPart = content.getBodyPart(i)
                val text = extractTextPart(subPart, contentType, depth + 1)
                if (text != null) return text
            }
        }

        return null
    }

    /**
     * Extract all attachments from a MIME message.
     */
    fun extractAttachments(message: MimeMessage): List<ReceivedAttachment> {
        val attachments = mutableListOf<ReceivedAttachment>()
        extractAttachmentsFromPart(message, attachments)
        return attachments
    }

    private fun extractAttachmentsFromPart(part: Part, attachments: MutableList<ReceivedAttachment>, depth: Int = 0) {
        if (depth > MAX_MIME_DEPTH) throw IllegalArgumentException(
            "MIME message nesting exceeds maximum depth of $MAX_MIME_DEPTH; refusing to parse further"
        )

        val content = if (part.isMimeType("multipart/*")) part.content else null
        if (content is Multipart) {
            for (i in 0 until content.count) {
                extractAttachmentsFromPart(content.getBodyPart(i), attachments, depth + 1)
            }
        } else {
            val disposition = part.disposition
            if (Part.ATTACHMENT.equals(disposition, ignoreCase = true) ||
                Part.INLINE.equals(disposition, ignoreCase = true) ||
                part.fileName != null
            ) {

                val filename = part.fileName?.let {
                    try {
                        MimeUtility.decodeText(it)
                    } catch (e: UnsupportedEncodingException) {
                        it
                    }
                } ?: "attachment_${attachments.size}"
                val contentType = MediaType(part.contentType.substringBefore(';').trim())
                val contentId = part.getHeader("Content-ID")?.firstOrNull()?.trim('<', '>')

                val data = part.inputStream.readBytes()

                attachments.add(
                    ReceivedAttachment(
                        filename = filename,
                        contentType = contentType,
                        size = data.size.toLong(),
                        contentId = contentId,
                        content = Data.Bytes(data),
                        contentUrl = null
                    )
                )
            }
        }
    }

    /**
     * Parse email addresses from Jakarta Mail Address array.
     */
    fun parseAddresses(addresses: Array<Address>?): List<EmailAddressWithName> {
        return addresses?.mapNotNull { address ->
            when (address) {
                is InternetAddress -> {
                    val email = address.address
                    val name = address.personal
                    try {
                        EmailAddressWithName(email.toEmailAddress(), name)
                    } catch (e: Exception) {
                        // Invalid email address, skip
                        null
                    }
                }

                else -> null
            }
        } ?: emptyList()
    }

    /**
     * Parse a single email address from a string.
     */
    fun parseEmailAddress(addressString: String?): EmailAddressWithName? {
        if (addressString.isNullOrBlank()) return null

        return try {
            val address = InternetAddress(addressString)
            val email = address.address
            val name = address.personal
            EmailAddressWithName(email.toEmailAddress(), name)
        } catch (e: Exception) {
            // Try parsing as plain email
            try {
                EmailAddressWithName(addressString.trim().toEmailAddress())
            } catch (e2: Exception) {
                null
            }
        }
    }

    /**
     * Parse multiple email addresses from a string array.
     */
    fun parseEmailAddresses(addresses: List<String>?): List<EmailAddressWithName> {
        return addresses?.mapNotNull { parseEmailAddress(it) } ?: emptyList()
    }

    /**
     * Extract all headers from a MIME message.
     */
    fun extractHeaders(message: MimeMessage): Map<String, List<String>> {
        val headers = mutableMapOf<String, MutableList<String>>()

        val headerEnum = message.allHeaders
        while (headerEnum.hasMoreElements()) {
            val header = headerEnum.nextElement()
            headers.getOrPut(header.name) { mutableListOf() }.add(header.value)
        }

        return headers
    }

    /**
     * Get the In-Reply-To header.
     */
    fun getInReplyTo(message: MimeMessage): String? {
        return message.getHeader("In-Reply-To")?.firstOrNull()?.trim('<', '>')
    }

    /**
     * Get the References header as a list of message IDs.
     */
    fun getReferences(message: MimeMessage): List<String> {
        val referencesHeader = message.getHeader("References")?.firstOrNull() ?: return emptyList()
        return referencesHeader.split(Regex("\\s+"))
            .map { it.trim('<', '>') }
            .filter { it.isNotBlank() }
    }
}
