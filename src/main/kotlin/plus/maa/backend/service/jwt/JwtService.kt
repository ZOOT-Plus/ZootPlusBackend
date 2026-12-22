package plus.maa.backend.service.jwt

import com.nimbusds.jose.JOSEObjectType
import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.JWSHeader
import com.nimbusds.jose.JWSObject
import com.nimbusds.jose.Payload
import com.nimbusds.jose.crypto.MACSigner
import com.nimbusds.jose.crypto.MACVerifier
import kotlinx.serialization.json.Json
import org.springframework.security.core.GrantedAuthority
import org.springframework.stereotype.Service
import plus.maa.backend.config.external.MaaCopilotProperties
import java.time.Instant

@Service
class JwtService(properties: MaaCopilotProperties) {
    private val config = properties.jwt
    private val header = JWSHeader.Builder(JWSAlgorithm.HS256).type(JOSEObjectType.JWT).build()
    private val signer: MACSigner
    private val verifier: MACVerifier

    init {
        require(config.secret.isNotBlank()) { "maa-copilot.jwt.secret 不能为空" }
        val secret = config.secret.toByteArray()
        // HMAC 对短密钥本就会补零，补至 Nimbus 要求的长度不改变旧签名。
        val key = if (secret.size < 32) secret.copyOf(32) else secret
        signer = MACSigner(key)
        verifier = MACVerifier(key)
    }

    fun issueAuthToken(subject: String, jwtId: String?, authorities: Collection<GrantedAuthority>): JwtToken =
        issue(subject, jwtId, "auth", config.expire, authorities.joinToString(",") { requireNotNull(it.authority) })

    fun issueRefreshToken(subject: String, jwtId: String?): JwtToken = issue(subject, jwtId, "refresh", config.refreshExpire)

    private fun issue(subject: String, jwtId: String?, type: String, ttl: Long, authorities: String? = null): JwtToken {
        val now = Instant.now()
        val standard = config.standardTokensFrom?.let { now >= it } == true
        val issued = if (standard) now.epochSecond else now.toEpochMilli()
        val expires = now.plusSeconds(ttl)
        val claims = JwtClaims(
            sub = subject,
            typ = type,
            iat = issued,
            exp = if (standard) expires.epochSecond else expires.toEpochMilli(),
            nbf = issued,
            jti = jwtId,
            authorities = authorities,
            ver = if (standard) 2 else null,
            issuedAtMillis = if (standard) now.toEpochMilli() else null,
        )
        val jws = JWSObject(header, Payload(Json.encodeToString(claims)))
        jws.sign(signer)
        return JwtToken(jws.serialize(), claims)
    }

    fun verifyAndParseAuthToken(authToken: String): JwtAuthToken = JwtAuthToken(verifyIdentity(authToken))

    fun verifyIdentity(authToken: String): JwtIdentity {
        val claims = verify(authToken, "auth", config.expire).claims
        val raw = claims.authorities ?: throw JwtInvalidException()
        val authorities = if (raw.isEmpty()) emptySet() else raw.split(',').toSet()
        if (authorities.any(String::isBlank)) throw JwtInvalidException()
        return JwtIdentity(claims.sub, claims.jti, authorities)
    }

    fun verifyAndParseRefreshToken(refreshToken: String): JwtToken = verify(refreshToken, "refresh", config.refreshExpire)

    private fun verify(value: String, type: String, ttl: Long): JwtToken {
        val token = parseVerified(value)
        val claims = token.claims
        if (claims.typ != type || token.subject.isBlank()) throw JwtInvalidException()
        if (claims.ver == null && config.standardTokensFrom?.let { token.issuedAt >= it } == true) throw JwtInvalidException()
        if (token.expiresAt <= token.issuedAt || token.expiresAt > token.issuedAt.plusSeconds(ttl)) throw JwtInvalidException()

        val now = Instant.now()
        if (now >= token.expiresAt) throw JwtExpiredException("expired")
        if (now < token.notBefore || now < token.issuedAt) throw JwtExpiredException("haven't take effect")
        return token
    }

    private fun parseVerified(value: String): JwtToken = try {
        val jws = JWSObject.parse(value)
        val header = jws.header
        require(header.algorithm == JWSAlgorithm.HS256 && header.type == JOSEObjectType.JWT)
        require(header.isBase64URLEncodePayload && jws.verify(verifier))
        JwtToken(value, Json.decodeFromString<JwtClaims>(jws.payload.toString()))
    } catch (_: Exception) {
        throw JwtInvalidException()
    }
}
