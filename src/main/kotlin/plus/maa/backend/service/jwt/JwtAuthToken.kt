package plus.maa.backend.service.jwt

import org.springframework.security.authentication.AbstractAuthenticationToken
import org.springframework.security.core.authority.SimpleGrantedAuthority

class JwtAuthToken internal constructor(claims: JwtClaims) : AbstractAuthenticationToken(parseAuthorities(claims.authorities)) {
    val subject = claims.sub
    val jwtId = claims.jti

    init {
        isAuthenticated = true
    }

    override fun getCredentials(): String? = jwtId

    override fun getPrincipal(): String = subject
}

private fun parseAuthorities(value: String?): List<SimpleGrantedAuthority> {
    if (value == null) throw JwtInvalidException()
    if (value.isEmpty()) return emptyList()
    return value.split(',').distinct().map {
        if (it.isBlank()) throw JwtInvalidException()
        SimpleGrantedAuthority(it)
    }
}
