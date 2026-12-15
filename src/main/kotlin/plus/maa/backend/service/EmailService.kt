package plus.maa.backend.service

import cn.hutool.extra.mail.MailAccount
import cn.hutool.extra.mail.MailUtil
import io.github.oshai.kotlinlogging.KotlinLogging
import org.apache.commons.lang3.RandomStringUtils
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Service
import plus.maa.backend.common.MaaResultException
import plus.maa.backend.common.MaaStatusCode
import plus.maa.backend.common.utils.FreeMarkerUtils
import plus.maa.backend.config.external.MaaCopilotProperties
import plus.maa.backend.repository.RedisCache
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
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
    private val mails = maaCopilotProperties.mails
    private val currentMailIdx = AtomicInteger()
    private val mailAccounts = mails.map {
        MailAccount()
            .setHost(it.host)
            .setPort(it.port)
            .setFrom(it.from)
            .setUser(it.user)
            .setPass(it.pass)
            .setSslEnable(it.ssl)
            .setStarttlsEnable(it.starttls)
    }
    private val timeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")

    private fun nextMailAccount() = mailAccounts[currentMailIdx.getAndIncrement() % mailAccounts.size]

    fun sendVCode(email: String) {
        val timeout = maaCopilotProperties.vcode.expire / 10
        if (!redisCache.setCacheIfAbsent("HasBeenSentVCode:$email", timeout, timeout.seconds)) {
            throw MaaResultException(MaaStatusCode.VERIFICATION_CODE_COOLDOWN, "发送验证码的请求至少需要间隔 $timeout 秒")
        }
        doSendVCode(email)
    }

    private fun doSendVCode(email: String) {
        val vCode = RandomStringUtils.insecure().next(6, true, true).uppercase(Locale.getDefault())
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
                MailUtil.send(nextMailAccount(), listOf(email), subject, content, true)
                log.info { "send email to $email successfully" }
            } catch (e: Exception) {
                throw MaaResultException(MaaStatusCode.EMAIL_UNAVAILABLE, cause = e)
            }
        }
        redisCache.setCache("vCodeEmail:$email", vCode, maaCopilotProperties.vcode.expire.seconds)
    }

    fun verifyVCode(email: String, vcode: String) {
        if (!redisCache.removeKVIfEquals("vCodeEmail:$email", vcode.uppercase(Locale.getDefault()))) {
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
        MailUtil.send(nextMailAccount(), listOf(receiverEmail), subject, content, true)
    }
}
