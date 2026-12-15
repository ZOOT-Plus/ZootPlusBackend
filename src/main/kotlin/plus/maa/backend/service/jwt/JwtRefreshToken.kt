package plus.maa.backend.service.jwt

import java.time.Instant

class JwtRefreshToken : JwtToken {
    constructor(token: String, key: ByteArray) : super(token, TYPE, key)

    constructor(
        sub: String,
        jti: String?,
        iat: Instant,
        exp: Instant,
        nbf: Instant,
        key: ByteArray,
    ) : super(sub, jti, iat, exp, nbf, TYPE, key)

    companion object {
        const val TYPE: String = "refresh"
    }
}
