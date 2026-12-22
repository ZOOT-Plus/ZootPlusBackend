package plus.maa.backend.service.jwt

import org.springframework.security.authentication.AbstractAuthenticationToken
import org.springframework.security.core.authority.SimpleGrantedAuthority

class JwtAuthToken internal constructor(identity: JwtIdentity) :
    AbstractAuthenticationToken(identity.authorities.map(::SimpleGrantedAuthority)) {
    val subject = identity.subject
    val jwtId = identity.jwtId

    init {
        isAuthenticated = true
    }

    override fun getCredentials(): String? = jwtId

    override fun getPrincipal(): String = subject
}
