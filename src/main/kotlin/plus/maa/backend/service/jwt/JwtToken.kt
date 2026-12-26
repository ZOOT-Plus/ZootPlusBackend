package plus.maa.backend.service.jwt

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.time.Instant

class JwtIdentity internal constructor(val subject: String, val jwtId: String?, val authorities: Collection<String>)

@Serializable
internal class JwtClaims(
    val sub: String,
    val typ: String,
    val iat: Long,
    val exp: Long,
    val nbf: Long,
    val jti: String? = null,
    @SerialName("Authorities") val authorities: String? = null,
    val ver: Int? = null,
    @SerialName("iat_ms") val issuedAtMillis: Long? = null,
)

class JwtToken internal constructor(val value: String, internal val claims: JwtClaims) {
    val subject = claims.sub
    val issuedAt: Instant
    val expiresAt: Instant
    val notBefore: Instant

    init {
        when (claims.ver) {
            null -> {
                if (claims.issuedAtMillis != null) throw JwtInvalidException()
                issuedAt = Instant.ofEpochMilli(claims.iat)
                expiresAt = Instant.ofEpochMilli(claims.exp)
                notBefore = Instant.ofEpochMilli(claims.nbf)
            }

            2 -> {
                // 改密时间精确到毫秒，不能把同一秒内签发的新令牌误判为改密前的令牌。
                issuedAt = Instant.ofEpochMilli(claims.issuedAtMillis ?: throw JwtInvalidException())
                if (issuedAt.epochSecond != claims.iat) throw JwtInvalidException()
                expiresAt = Instant.ofEpochSecond(claims.exp)
                notBefore = Instant.ofEpochSecond(claims.nbf)
            }

            else -> throw JwtInvalidException()
        }
    }
}
