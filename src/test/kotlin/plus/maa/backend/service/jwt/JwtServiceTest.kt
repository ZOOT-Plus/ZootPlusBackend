package plus.maa.backend.service.jwt

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.security.core.authority.SimpleGrantedAuthority
import plus.maa.backend.config.external.Jwt
import plus.maa.backend.config.external.MaaCopilotProperties
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class JwtServiceTest {
    private val service = JwtService(MaaCopilotProperties(jwt = Jwt(secret = "test-secret")))

    @Test
    fun authTokenPreservesIdentityAndDistinctAuthoritiesInOrder() {
        val roles = listOf("USER", "ADMIN", "USER").map(::SimpleGrantedAuthority)
        val token = service.issueAuthToken("user", "id", roles)
        val parsed = service.verifyAndParseAuthToken(token.value)
        assertEquals("user", parsed.subject)
        assertEquals("id", parsed.jwtId)
        assertTrue(parsed.isAuthenticated)
        assertEquals(listOf("USER", "ADMIN"), parsed.authorities.map { it.authority })
    }

    @Test
    fun wrongTypeParseShouldFail() {
        val authToken = service.issueAuthToken("some user id", null, emptyList())
        assertThrows<JwtInvalidException> {
            service.verifyAndParseRefreshToken(authToken.value)
        }
        val refreshToken = service.issueRefreshToken("some user id", null)
        assertThrows<JwtInvalidException> {
            service.verifyAndParseAuthToken(refreshToken.value)
        }
    }
}
