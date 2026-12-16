package plus.maa.backend.service

import io.github.oshai.kotlinlogging.KotlinLogging
import jakarta.mail.Message
import jakarta.mail.Session
import jakarta.mail.Transport
import jakarta.mail.internet.InternetAddress
import jakarta.mail.internet.MimeMessage
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Service
import plus.maa.backend.common.MaaResultException
import plus.maa.backend.common.MaaStatusCode
import plus.maa.backend.common.utils.FreeMarkerUtils
import plus.maa.backend.config.external.MaaCopilotProperties
import plus.maa.backend.repository.RedisCache
import java.security.SecureRandom
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Properties
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.seconds

@Service
class EmailService(
    private val maaCopilotProperties: MaaCopilotProperties,
    @param:Value($$"${debug.email.no-send:false}")
    private val flagNoSend: Boolean = false,
    private val redisCache: RedisCache,
    @param:Qualifier("emailTaskExecutor")
    private val emailTaskExecutor: Executor,
) {
    private val log = KotlinLogging.logger { }
    private val random = SecureRandom()
    private val currentMailIdx = AtomicInteger()
    private val mailAccounts = maaCopilotProperties.mails.map { mail ->
        val props = Properties().apply {
            setProperty("mail.smtp.host", mail.host.ifBlank { "smtp.${InternetAddress(mail.from).address.substringAfter('@')}" })
            setProperty("mail.smtp.port", mail.port.toString())
            setProperty("mail.smtp.auth", mail.pass.isNotBlank().toString())
            setProperty("mail.smtp.ssl.enable", mail.ssl.toString())
            setProperty("mail.smtp.starttls.enable", mail.starttls.toString())
            setProperty("mail.smtp.starttls.required", mail.starttls.toString())
        }
        mail to Session.getInstance(props)
    }
    private val timeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")

    private fun sendHtml(email: String, subject: String, content: String) {
        check(mailAccounts.isNotEmpty()) { "未配置发件邮箱" }
        val (mail, session) = mailAccounts[currentMailIdx.getAndUpdate { (it + 1) % mailAccounts.size }]
        val sender = InternetAddress(mail.from)
        val message = MimeMessage(session).apply {
            setFrom(sender)
            setRecipient(Message.RecipientType.TO, InternetAddress(email))
            setSubject(subject.replace('\r', ' ').replace('\n', ' '), "UTF-8")
            setText(content, "UTF-8", "html")
        }
        Transport.send(message, mail.user.ifBlank { sender.address }, mail.pass.ifBlank { null })
    }

    fun sendVCode(email: String) {
        val timeout = maaCopilotProperties.vcode.expire / 10
        if (!redisCache.setCacheIfAbsent("HasBeenSentVCode:$email", timeout, timeout.seconds)) {
            throw MaaResultException(MaaStatusCode.VERIFICATION_CODE_COOLDOWN, "发送验证码的请求至少需要间隔 $timeout 秒")
        }
        doSendVCode(email)
    }

    private fun doSendVCode(email: String) {
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"
        val vCode = buildString(6) {
            repeat(6) { append(alphabet[random.nextInt(alphabet.length)]) }
        }
        if (flagNoSend) {
            log.warn { "Email not sent, no-send enabled, vcode is $vCode" }
        } else {
            val subject = "Maa Backend Center 验证码"
            val dataModel = mapOf(
                "content" to "mail-vCode.ftlh",
                "obj" to vCode,
            )
            val content = FreeMarkerUtils.parseData("mail-includeHtml.ftlh", dataModel)
            log.info { "try send email to $email" }
            try {
                sendHtml(email, subject, content)
                log.info { "send email to $email successfully" }
            } catch (e: Exception) {
                throw MaaResultException(MaaStatusCode.EMAIL_UNAVAILABLE, cause = e)
            }
        }
        redisCache.setCache("vCodeEmail:$email", vCode, maaCopilotProperties.vcode.expire.seconds)
    }

    fun verifyVCode(email: String, vcode: String) {
        if (!redisCache.removeKVIfEquals("vCodeEmail:$email", vcode.uppercase())) {
            throw MaaResultException(MaaStatusCode.INVALID_VERIFICATION_CODE)
        }
    }

    fun sendCommentNotification(
        receiverEmail: String,
        receiverName: String,
        targetMessage: String,
        replierName: String,
        message: String,
        subLink: String = "",
        timeStr: String = LocalDateTime.now().format(timeFormatter),
    ) = emailTaskExecutor.execute {
        if (!maaCopilotProperties.mail.notification) return@execute
        val limit = 25
        val title = targetMessage.run { if (length > limit) take(limit - 4) + "...." else this }

        val subject = "收到新回复 来自用户@$replierName Re: $title"

        val dataModel = mapOf(
            "content" to "mail-comment-notification.ftlh",
            "authorName" to receiverName,
            "frontendLink" to "${maaCopilotProperties.info.frontendDomain}/${subLink.removePrefix("/")}",
            "reName" to replierName,
            "date" to timeStr,
            "title" to title,
            "reMessage" to message,
        )
        val content = FreeMarkerUtils.parseData("mail-includeHtml.ftlh", dataModel)
        sendHtml(receiverEmail, subject, content)
    }
}
