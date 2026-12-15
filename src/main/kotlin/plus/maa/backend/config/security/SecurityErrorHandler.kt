package plus.maa.backend.config.security

import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import kotlinx.serialization.json.Json
import org.springframework.security.access.AccessDeniedException
import org.springframework.security.core.AuthenticationException
import org.springframework.security.web.AuthenticationEntryPoint
import org.springframework.security.web.access.AccessDeniedHandler
import org.springframework.stereotype.Component
import plus.maa.backend.common.MaaStatusCode
import plus.maa.backend.handler.httpStatus
import plus.maa.backend.handler.legacyFailure

@Component
class SecurityErrorHandler(private val json: Json) : AuthenticationEntryPoint, AccessDeniedHandler {
    override fun commence(request: HttpServletRequest, response: HttpServletResponse, authException: AuthenticationException) {
        response.writeError(MaaStatusCode.AUTHENTICATION_REQUIRED, authException.message)
    }

    override fun handle(request: HttpServletRequest, response: HttpServletResponse, accessDeniedException: AccessDeniedException) {
        response.writeError(MaaStatusCode.ACCESS_DENIED)
    }

    private fun HttpServletResponse.writeError(error: MaaStatusCode, message: String? = error.message) {
        status = error.httpStatus.value()
        contentType = "application/json"
        characterEncoding = "UTF-8"
        writer.write(json.encodeToString(error.legacyFailure(message)))
    }
}
