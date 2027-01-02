package plus.maa.backend.service.jwt

import com.nimbusds.jose.JOSEObjectType
import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.JWSHeader
import com.nimbusds.jose.JWSObject
import com.nimbusds.jose.Payload
import com.nimbusds.jose.crypto.MACSigner
import com.nimbusds.jwt.SignedJWT
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import plus.maa.backend.cache.LocalCaches
import plus.maa.backend.common.MaaResultException
import plus.maa.backend.common.MaaStatusCode
import plus.maa.backend.config.external.Jwt
import plus.maa.backend.config.external.MaaCopilotProperties
import plus.maa.backend.repository.UserRepository
import plus.maa.backend.repository.entity.UserEntity
import plus.maa.backend.service.UserService
import plus.maa.backend.service.model.UserRole
import java.time.Instant
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.time.toKotlinInstant

class JwtServiceTest {
    private val key = "0123456789abcdef".repeat(4)
    private val service = serviceFrom(null)

    private fun serviceFrom(cutover: Instant?) =
        JwtService(MaaCopilotProperties(jwt = Jwt(secret = key, standardTokensFrom = cutover?.toKotlinInstant())))

    private fun signed(json: String, algorithm: JWSAlgorithm = JWSAlgorithm.HS256): String {
        val jws = JWSObject(JWSHeader.Builder(algorithm).type(JOSEObjectType.JWT).build(), Payload(json))
        jws.sign(MACSigner(key))
        return jws.serialize()
    }

    @Test
    fun `short secrets preserve legacy HMAC signatures`() {
        val secret = "legacy-secret"
        val jwt = JwtService(MaaCopilotProperties(jwt = Jwt(secret = secret)))
        val token = jwt.issueRefreshToken("42", null).value
        val input = token.substringBeforeLast('.')
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(secret.toByteArray(), mac.algorithm))
        val signature = Base64.getUrlEncoder().withoutPadding().encodeToString(mac.doFinal(input.toByteArray()))
        assertEquals("$input.$signature", token)
        assertEquals("42", jwt.verifyAndParseRefreshToken(token).subject)
    }

    @Test
    fun `missing secret is rejected`() {
        assertThrows<IllegalArgumentException> { JwtService(MaaCopilotProperties()) }
    }

    @Test
    fun authTokenPreservesIdentityAndDistinctAuthoritiesInOrder() {
        val roles = listOf("USER", "ADMIN", "USER")
        val token = service.issueAuthToken("user", "id", roles)
        val parsed = service.verifyIdentity(token.value)
        assertEquals("user", parsed.subject)
        assertEquals("id", parsed.jwtId)
        assertEquals(listOf("USER", "ADMIN"), parsed.authorities.toList())
    }

    @Test
    fun wrongTypeParseShouldFail() {
        val authToken = service.issueAuthToken("some user id", null, emptyList())
        assertThrows<JwtInvalidException> {
            service.verifyAndParseRefreshToken(authToken.value)
        }
        val refreshToken = service.issueRefreshToken("some user id", null)
        assertThrows<JwtInvalidException> {
            service.verifyIdentity(refreshToken.value)
        }
    }

    @Test
    fun `rolling upgrade reads both formats and signs seconds only after cutover`() {
        val old = service.issueRefreshToken("42", null)
        val raw = JWSObject.parse(old.value).payload.toJSONObject()
        assertEquals(old.issuedAt.toEpochMilli(), raw["iat"])
        assertFalse("ver" in raw)

        val upgraded = serviceFrom(old.issuedAt.plusMillis(1))
        assertEquals(old.value, upgraded.verifyAndParseRefreshToken(old.value).value)
        assertThrows<JwtInvalidException> { serviceFrom(old.issuedAt).verifyAndParseRefreshToken(old.value) }

        val token = serviceFrom(Instant.EPOCH).issueRefreshToken("42", null)
        val claims = SignedJWT.parse(token.value).jwtClaimsSet
        assertEquals(2, claims.getIntegerClaim("ver"))
        assertEquals(token.issuedAt.epochSecond, claims.issueTime.toInstant().epochSecond)
        assertEquals(token.expiresAt, claims.expirationTime.toInstant())
        assertEquals(token.notBefore, claims.notBeforeTime.toInstant())
        assertEquals(token.issuedAt, service.verifyAndParseRefreshToken(token.value).issuedAt)
    }

    @Test
    fun `only signed HS256 tokens with valid claims are accepted`() {
        val now = System.currentTimeMillis()
        val claims = """{"typ":"auth","sub":"42","iat":$now,"nbf":$now,"exp":${now + 60000},"Authorities":"0,1"}"""
        assertEquals(listOf("0", "1"), service.verifyIdentity(signed(claims)).authorities.toList())
        val wrongKey = JwtService(MaaCopilotProperties(jwt = Jwt(secret = key.reversed())))
        assertThrows<JwtInvalidException> { wrongKey.verifyIdentity(signed(claims)) }
        for (invalid in listOf(
            "not-a-token",
            signed(claims, JWSAlgorithm.HS512),
            signed(claims.replace("0,1", "0,,1")),
            signed(claims.dropLast(1) + ""","ver":3}"""),
            signed(claims.dropLast(1) + ""","ver":2,"iat_ms":$now}"""),
        )) {
            assertThrows<JwtInvalidException> { service.verifyIdentity(invalid) }
        }
    }

    @Test
    fun `expired and future legacy tokens are rejected as time errors`() {
        val now = System.currentTimeMillis()
        val expired = signed("""{"typ":"refresh","sub":"42","iat":${now - 5000},"nbf":${now - 5000},"exp":$now}""")
        val future = signed("""{"typ":"refresh","sub":"42","iat":$now,"nbf":${now + 30000},"exp":${now + 60000}}""")
        assertThrows<JwtExpiredException> { service.verifyAndParseRefreshToken(expired) }
        assertThrows<JwtExpiredException> { service.verifyAndParseRefreshToken(future) }
    }

    @Test
    fun `refresh distinguishes password changes within the same second and reuses a recent token`() {
        val jwt = serviceFrom(Instant.EPOCH)
        val seconds = Instant.now().epochSecond - 10
        val millis = seconds * 1000 + 500
        val token = signed(
            """{"typ":"refresh","ver":2,"sub":"42","iat":$seconds,"iat_ms":$millis,"nbf":$seconds,"exp":${seconds + 600}}""",
        )
        val users = mockk<UserRepository>()
        val user = UserEntity(userId = 42, activated = true, pwdUpdateTime = Instant.ofEpochMilli(millis - 1))
        every { users.findById(42L) } returns user
        val userService = UserService(users, mockk(), jwt, LocalCaches())
        val response = userService.refreshToken(token)
        assertEquals(token, response.refreshToken)
        assertEquals("42", jwt.verifyIdentity(response.token).subject)
        user.pwdUpdateTime = Instant.ofEpochMilli(millis + 1)
        val error = assertThrows<MaaResultException> { userService.refreshToken(token) }
        assertEquals(MaaStatusCode.INVALID_REFRESH_TOKEN, error.status)
    }

    @Test
    fun `refresh rotates a five minute old token and signs the current authorities`() {
        val issued = System.currentTimeMillis() - 300_000
        val old = signed("""{"typ":"refresh","sub":"42","iat":$issued,"nbf":$issued,"exp":${issued + 600_000}}""")
        val users = mockk<UserRepository>()
        every { users.findById(42L) } returns UserEntity(userId = 42, activated = true, role = UserRole.ADMIN)

        val response = UserService(users, mockk(), service, LocalCaches()).refreshToken(old)
        assertNotEquals(old, response.refreshToken)
        assertEquals("42", service.verifyAndParseRefreshToken(response.refreshToken).subject)
        assertEquals(listOf("ADMIN"), service.verifyIdentity(response.token).authorities.toList())
    }
}
