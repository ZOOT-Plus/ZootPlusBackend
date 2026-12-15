package plus.maa.backend.config.accesslimit

import io.github.oshai.kotlinlogging.KotlinLogging
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.http.HttpStatus
import org.springframework.web.method.HandlerMethod
import org.springframework.web.servlet.HandlerInterceptor
import plus.maa.backend.common.utils.IpUtil
import plus.maa.backend.controller.response.MaaResult.Companion.fail
import plus.maa.backend.service.DataTransferService
import java.time.Duration

class AccessLimitInterceptor(
    private val stringRedisTemplate: StringRedisTemplate,
    private val dataTransferService: DataTransferService,
) : HandlerInterceptor {
    private val log = KotlinLogging.logger { }

    @Throws(Exception::class)
    override fun preHandle(request: HttpServletRequest, response: HttpServletResponse, handler: Any): Boolean {
        val ann = (handler as? HandlerMethod)?.method?.getAnnotation(AccessLimit::class.java) ?: return true
        val key = IpUtil.getIpAddr(request) + request.requestURI

        val count = stringRedisTemplate.opsForValue()[key]?.toInt() ?: 0
        if (count < ann.times) {
            stringRedisTemplate.opsForValue().set(
                key,
                (count + 1).toString(),
                Duration.ofSeconds(ann.second.toLong()),
            )
        } else {
            log.info { "$key 请求过于频繁" }
            val result = fail(HttpStatus.TOO_MANY_REQUESTS.value(), "请求过于频繁")
            dataTransferService.writeJson(response, result, HttpStatus.TOO_MANY_REQUESTS.value())
            return false
        }

        return true
    }
}
