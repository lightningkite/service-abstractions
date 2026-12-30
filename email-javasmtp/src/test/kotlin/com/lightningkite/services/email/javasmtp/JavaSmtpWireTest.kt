package com.lightningkite.services.email.javasmtp

import com.lightningkite.services.TestSettingContext
import com.lightningkite.services.data.Data
import com.lightningkite.services.data.MediaType
import com.lightningkite.services.data.TypedData
import com.lightningkite.services.email.Email
import com.lightningkite.services.email.EmailAddressWithName
import com.lightningkite.services.email.EmailPersonalization
import com.lightningkite.services.email.EmailService
import com.lightningkite.services.email.javasmtp.JavaSmtpEmailService.Companion.smtp
import jakarta.mail.BodyPart
import jakarta.mail.MessagingException
import jakarta.mail.Multipart
import jakarta.mail.SendFailedException
import jakarta.mail.Session
import jakarta.mail.internet.InternetAddress
import jakarta.mail.internet.MimeMessage
import kotlinx.coroutines.runBlocking
import kotlinx.io.Buffer
import kotlinx.io.writeString
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Properties
import kotlin.concurrent.thread
import kotlin.test.*

/** Checks what actually reaches an SMTP server. */
class JavaSmtpWireTest {
    /** Refuses recipients at `rejected.example.com`, and hangs up on ones at `busy.example.com`. */
    private class FakeSmtpServer : AutoCloseable {
        class Received(val sender: String, val recipients: List<String>, val message: MimeMessage)

        private val socket = ServerSocket(0, 10, InetAddress.getLoopbackAddress())
        val port: Int get() = socket.localPort
        val received = mutableListOf<Received>()
        var onHangUp: () -> Unit = {}

        init {
            thread(isDaemon = true) {
                while (!socket.isClosed) {
                    val connection = try { socket.accept() } catch (_: java.net.SocketException) { break }
                    connection.use(::converse)
                }
            }
        }

        private fun converse(connection: Socket) {
            val input = connection.getInputStream().bufferedReader(Charsets.ISO_8859_1)
            fun reply(line: String) = connection.getOutputStream().write("$line\r\n".toByteArray())
            var sender = ""
            val recipients = mutableListOf<String>()
            reply("220 localhost")
            while (true) {
                val line = input.readLine() ?: return
                val address = line.substringAfter('<', "").substringBefore('>')
                when (line.substringBefore(' ').substringBefore(':').uppercase()) {
                    "MAIL" -> { sender = address; recipients.clear(); reply("250 OK") }
                    "RCPT" ->
                        if (address.endsWith("@rejected.example.com")) reply("550 No such user")
                        else if (address.endsWith("@busy.example.com")) { reply("421 Too many messages"); onHangUp(); return }
                        else { recipients.add(address); reply("250 OK") }
                    "DATA" -> {
                        reply("354 Go ahead")
                        val content = generateSequence { input.readLine() }.takeWhile { it != "." }
                            .joinToString("\r\n") { it.removePrefix(".") }
                        received += Received(
                            sender, recipients.toList(),
                            MimeMessage(Session.getInstance(Properties()), content.byteInputStream(Charsets.ISO_8859_1))
                        )
                        reply("250 OK")
                    }
                    "QUIT" -> { reply("221 Bye"); return }
                    else -> reply("250 OK")
                }
            }
        }

        override fun close() = socket.close()
    }

    private val server = FakeSmtpServer()
    private val service = JavaSmtpEmailService(
        name = "email",
        context = TestSettingContext(),
        hostName = "127.0.0.1",
        port = server.port,
        username = null,
        password = null,
        from = EmailAddressWithName("default@example.com", "Default"),
        requireTls = false,
    )

    @AfterTest
    fun stop() = server.close()

    private fun email(to: String, from: String? = null, attachments: List<Email.Attachment> = listOf()) = Email(
        subject = "Subject",
        from = from?.let { EmailAddressWithName(it) },
        to = listOf(EmailAddressWithName(to)),
        plainText = "Hello",
        attachments = attachments,
    )

    private fun MimeMessage.attachments(): List<BodyPart> =
        (content as Multipart).let { parts -> (1 until parts.count).map { parts.getBodyPart(it) } }

    @Test
    fun nonAsciiTextSurvives() = runBlocking {
        service.send(
            Email(
                subject = "Réservation 確認",
                from = EmailAddressWithName("sender@example.com", "José 山田"),
                to = listOf(EmailAddressWithName("a@example.com", "Zoë, Büro")),
                plainText = "Grüße 👋",
            )
        )
        val message = server.received.single().message
        assertEquals("Réservation 確認", message.subject)
        assertEquals("José 山田", (message.from.single() as InternetAddress).personal)
        assertEquals("Zoë, Büro", (message.allRecipients.single() as InternetAddress).personal)
        val alternatives = (message.content as Multipart).getBodyPart(0).content as Multipart
        assertEquals("Grüße 👋", alternatives.getBodyPart(0).content)
    }

    @Test
    fun attachmentNamesSurvive() = runBlocking {
        val names = listOf("invoice.pdf", "Rechnung März 確認.pdf", "say \"hi\".pdf")
        service.send(email("a@example.com", attachments = names.map {
            Email.Attachment(inline = false, filename = it, typedData = TypedData.text("content", MediaType.Application.Pdf))
        }))
        val attachments = server.received.single().message.attachments()
        assertEquals(names, attachments.map { it.fileName })
        assertEquals(names.map { "attachment" }, attachments.map { it.disposition })
        assertTrue(attachments.all { header -> header.getHeader("Content-Disposition").single().all { it.code < 128 } })
    }

    @Test
    fun inlineImageKeepsItsContentId() = runBlocking {
        service.send(email("a@example.com", attachments = listOf(
            Email.Attachment(inline = true, filename = "logo.png", typedData = TypedData.bytes(byteArrayOf(1, 2, 3), MediaType.Image.PNG))
        )))
        val image = server.received.single().message.attachments().single()
        assertEquals("inline", image.disposition)
        assertEquals("logo.png", image.fileName)
        assertEquals("<logo.png>", image.getHeader("Content-ID").single())
        assertContentEquals(byteArrayOf(1, 2, 3), image.inputStream.readBytes())
    }

    @Test
    fun sendBulkKeepsEachEmailsSender() = runBlocking {
        service.sendBulk(listOf(email("a@example.com", from = "own@example.com"), email("b@example.com")))
        assertEquals(listOf("own@example.com", "default@example.com"), server.received.map { it.sender })
        assertEquals(
            listOf("own@example.com", "default@example.com"),
            server.received.map { (it.message.from.single() as InternetAddress).address }
        )
    }

    @Test
    fun sendBulkRepeatsSingleUseAttachments() = runBlocking {
        val file = TypedData(Data.Source(Buffer().apply { writeString("content") }), MediaType.Application.Pdf)
        service.sendBulk(
            email("unused@example.com", attachments = listOf(Email.Attachment(inline = false, filename = "a.pdf", typedData = file))),
            listOf("a@example.com", "b@example.com").map { EmailPersonalization(to = listOf(EmailAddressWithName(it))) },
        )
        assertEquals(
            listOf("content", "content"),
            server.received.map { it.message.attachments().single().inputStream.readBytes().decodeToString() }
        )
    }

    @Test
    fun sendBulkReachesEveryoneDespiteARejectedRecipient() = runBlocking {
        val recipients = listOf("a@example.com", "no@rejected.example.com", "b@example.com")
        assertFailsWith<SendFailedException> { service.sendBulk(recipients.map { email(it) }) }
        assertEquals(listOf("a@example.com", "b@example.com"), server.received.flatMap { it.recipients })

        server.received.clear()
        assertFailsWith<SendFailedException> {
            service.sendBulk(email("unused@example.com"), recipients.map { EmailPersonalization(to = listOf(EmailAddressWithName(it))) })
        }
        assertEquals(listOf("a@example.com", "b@example.com"), server.received.flatMap { it.recipients })
    }

    @Test
    fun settingsWithoutALabelUseTheProjectName() {
        val context = TestSettingContext()
        val service = EmailService.Settings.smtp("user", "password", "localhost", "587", "a@example.com")("email", context) as JavaSmtpEmailService
        assertEquals(context.projectName, service.from.label)
    }

    @Test
    fun sendBulkReconnectsWhenTheServerHangsUp() = runBlocking {
        val recipients = listOf("a@example.com", "no@busy.example.com", "b@example.com")
        assertFailsWith<SendFailedException> { service.sendBulk(recipients.map { email(it) }) }
        assertEquals(listOf("a@example.com", "b@example.com"), server.received.flatMap { it.recipients })
    }

    @Test
    fun sendBulkReportsRefusalsWhenItCannotReconnect() = runBlocking {
        server.onHangUp = server::close
        val error = assertFailsWith<MessagingException> {
            service.sendBulk(listOf("no@rejected.example.com", "no@busy.example.com", "b@example.com").map { email(it) })
        }
        assertEquals(2, error.suppressed.count { it is SendFailedException })
    }
}
