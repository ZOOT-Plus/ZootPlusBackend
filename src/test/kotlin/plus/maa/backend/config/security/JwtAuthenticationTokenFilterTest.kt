package plus.maa.backend.config.security

import org.junit.jupiter.api.Test
import org.springframework.mock.web.MockFilterChain
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.security.core.context.SecurityContextHolder
import plus.maa.backend.config.external.Jwt
import plus.maa.backend.config.external.MaaCopilotProperties
import plus.maa.backend.service.jwt.JwtService
import kotlin.test.assertEquals
import kotlin.test.assertSame

class JwtAuthenticationTokenFilterTest {
    @Test
    fun validBearerTokenAuthenticatesTheSubjectAndContinuesTheChain() {
        val properties = MaaCopilotProperties(jwt = Jwt(secret = "test-secret".repeat(3)))
        val service = JwtService(properties)
        val token = service.issueAuthToken("42", null, emptyList())
        val helper = AuthenticationHelper()
        val filter = JwtAuthenticationTokenFilter(helper, properties, service)
        val request = MockHttpServletRequest().apply { addHeader(properties.jwt.header, "Bearer ${token.value}") }
        val chain = MockFilterChain()

        try {
            filter.doFilter(request, MockHttpServletResponse(), chain)
            assertEquals("42", helper.requireUserId())
            assertSame(request, chain.request)
        } finally {
            SecurityContextHolder.clearContext()
        }
    }
}
