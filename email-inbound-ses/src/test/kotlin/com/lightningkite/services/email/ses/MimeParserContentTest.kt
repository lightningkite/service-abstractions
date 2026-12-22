package com.lightningkite.services.email.ses

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

class MimeParserContentTest {
    private fun message(vararg parts: String) = MimeParser.parseRawMime(
        (listOf("MIME-Version: 1.0", "Content-Type: multipart/mixed; boundary=x", "") +
                parts.flatMap { listOf("--x") + it.trimIndent().lines() } + "--x--")
            .joinToString("\r\n").toByteArray(Charsets.ISO_8859_1)
    )

    private val body = """
        Content-Type: text/plain; charset=UTF-8

        See attached
    """

    @Test
    fun attachmentNamesAreDecoded() {
        val message = message(
            body,
            """
                Content-Type: application/pdf; name="=?UTF-8?B?UsOpc3Vtw6kucGRm?="
                Content-Disposition: attachment; filename="=?UTF-8?B?UsOpc3Vtw6kucGRm?="

                x
            """,
            """
                Content-Type: application/pdf
                Content-Disposition: attachment; filename*=UTF-8''R%C3%A9sum%C3%A9.pdf

                x
            """,
            """
                Content-Type: application/pdf
                Content-Disposition: attachment; filename="=?x-not-a-charset?B?YWJj?="

                x
            """,
        )
        assertEquals(listOf("Résumé.pdf", "Résumé.pdf", "=?x-not-a-charset?B?YWJj?="), MimeParser.extractAttachments(message).map { it.filename })
    }

    @Test
    fun textAttachmentsKeepTheirOriginalBytes() = runTest {
        val message = message(
            body,
            """
                Content-Type: text/plain; charset=ISO-8859-1
                Content-Disposition: attachment; filename=a.csv
                Content-Transfer-Encoding: base64

                Y2Fm6Q==
            """,
        )
        assertContentEquals(
            "café".toByteArray(Charsets.ISO_8859_1),
            MimeParser.extractAttachments(message).single().content!!.bytes()
        )
    }

    @Test
    fun unknownCharsetDoesNotLoseTheEmail() = runTest {
        val message = message(
            """
                Content-Type: text/plain; charset=x-not-a-charset

                Hello
            """,
            """
                Content-Type: text/csv; charset=x-not-a-charset
                Content-Disposition: attachment; filename=a.csv

                1,2
            """,
        )
        assertEquals("Hello", MimeParser.extractPlainText(message)?.trim())
        assertEquals("1,2", MimeParser.extractAttachments(message).single().content!!.text().trim())
    }

    @Test
    fun textAttachmentIsNotTheBody() {
        val message = message(
            """
                Content-Type: text/plain; charset=UTF-8
                Content-Disposition: attachment; filename=log.txt

                log line
            """,
            body,
        )
        assertEquals("See attached", MimeParser.extractPlainText(message)?.trim())
    }
}
