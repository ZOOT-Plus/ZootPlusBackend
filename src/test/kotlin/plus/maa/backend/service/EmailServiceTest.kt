package plus.maa.backend.service

import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.slot
import io.mockk.verify
import jakarta.mail.Message
import jakarta.mail.MessagingException
import jakarta.mail.Transport
import jakarta.mail.internet.MimeMessage
import org.junit.jupiter.api.Test
import plus.maa.backend.common.MaaResultException
import plus.maa.backend.common.MaaStatusCode
import plus.maa.backend.config.external.MaaCopilotProperties
import plus.maa.backend.config.external.Mail
import plus.maa.backend.repository.RedisCache
import java.io.ByteArrayOutputStream
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class EmailServiceTest {
    private val email = "reader@example.org"
    private val properties = MaaCopilotProperties().apply {
        vcode.expire = 600
        mails = listOf(
            Mail("smtp.example.org", 587, "one@example.org", "one", "first", starttls = true),
            Mail("", 465, "two@example.net", "", "second", starttls = false, ssl = true),
        )
    }
    private val cache = mockk<RedisCache> {
        every { setCacheString("HasBeenSentVCode:$email", "60", 60.seconds, true) } returns true
    }
    private val tasks = mutableListOf<Runnable>()
    private val service = EmailService(properties, false, cache) { tasks.add(it) }

    @Test
    fun `verification sends the cached code immediately and queued replies rotate SMTP accounts`() = mockkStatic(Transport::class) {
        val sent = mutableListOf<MimeMessage>()
        every { Transport.send(any<Message>(), any<String>(), any<String>()) } answers {
            val message = firstArg<Message>()
            val bytes = ByteArrayOutputStream().also { message.writeTo(it) }
            sent += MimeMessage(message.session, bytes.toByteArray().inputStream())
        }
        val stored = slot<String>()
        every { cache.setCacheString("vCodeEmail:$email", capture(stored), 600.seconds, false) } returns true

        service.sendVCode(email)
        service.sendCommentNotification(email, "读者", "原文", "作者", "新回复内容")
        val verification = sent.single()
        val code = stored.captured.removeSurrounding("\"")
        assertTrue(code.matches(Regex("[A-Z0-9]{6}")))
        assertEquals("one@example.org", verification.from.single().toString())
        assertEquals(email, verification.allRecipients.single().toString())
        assertEquals("true", verification.session.getProperty("mail.smtp.starttls.required"))
        assertEquals("Maa Backend Center 验证码", verification.subject)
        assertTrue(verification.isMimeType("text/html"))
        assertContains(verification.content as String, code)
        every { cache.removeKVIfEquals("vCodeEmail:$email", code) } returns true
        service.verifyVCode(email, code.lowercase())

        tasks.single().run()
        val reply = sent[1]
        verify { Transport.send(any<Message>(), "two@example.net", "second") }
        assertEquals("two@example.net", reply.from.single().toString())
        assertEquals("smtp.example.net", reply.session.getProperty("mail.smtp.host"))
        assertEquals("true", reply.session.getProperty("mail.smtp.ssl.enable"))
        assertEquals("收到新回复 来自用户@作者 Re: 原文", reply.subject)
        assertContains(reply.content as String, "新回复内容")
    }

    @Test
    fun `SMTP failure does not cache an undelivered code`() = mockkStatic(Transport::class) {
        every { Transport.send(any<Message>(), "one", "first") } throws MessagingException("unavailable")
        val failure = assertFailsWith<MaaResultException> { service.sendVCode(email) }
        assertEquals(MaaStatusCode.EMAIL_UNAVAILABLE, failure.status)
        verify(exactly = 0) { cache.setCacheString("vCodeEmail:$email", any(), any(), false) }
    }
}
