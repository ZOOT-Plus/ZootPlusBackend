package plus.maa.backend.config.security

import org.springframework.http.HttpStatus
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.Authentication
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.stereotype.Component
import org.springframework.web.context.request.RequestContextHolder
import org.springframework.web.context.request.ServletRequestAttributes
import org.springframework.web.server.ResponseStatusException
import plus.maa.backend.common.utils.IpUtil
import plus.maa.backend.service.jwt.JwtAuthToken
import plus.maa.backend.service.model.LoginUser
import kotlin.properties.ReadOnlyProperty

@Component
class AuthenticationHelper {
    fun setAuthentication(authentication: Authentication?) {
        SecurityContextHolder.getContext().authentication = authentication
    }

    @Throws(ResponseStatusException::class)
    fun requireUserId(): String = obtainUserId() ?: throw ResponseStatusException(HttpStatus.UNAUTHORIZED)

    val userId by readonly {
        requireUserId().toLong()
    }

    fun <T> readonly(block: () -> T): ReadOnlyProperty<Any?, T> = ReadOnlyProperty { _, _ -> block() }

    fun obtainUserId(): String? {
        val auth = SecurityContextHolder.getContext().authentication ?: return null
        if (auth is UsernamePasswordAuthenticationToken) {
            val user = auth.principal as? LoginUser
            return user?.userId
        } else if (auth is JwtAuthToken) {
            return auth.subject
        }
        return null
    }

    /** 匿名访问时依赖当前 HTTP 请求，在请求上下文外会抛出 [IllegalStateException]。 */
    fun obtainUserIdOrIpAddress(): String {
        val id = obtainUserId()
        if (id != null) return id

        val request = (RequestContextHolder.getRequestAttributes() as? ServletRequestAttributes)?.request
        return IpUtil.getIpAddr(checkNotNull(request).remoteAddr, request::getHeader)
    }
}
