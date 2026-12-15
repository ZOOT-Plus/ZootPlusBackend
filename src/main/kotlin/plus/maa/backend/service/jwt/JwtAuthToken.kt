package plus.maa.backend.service.jwt

import org.springframework.security.core.Authentication
import org.springframework.security.core.GrantedAuthority
import org.springframework.security.core.authority.SimpleGrantedAuthority
import java.time.Instant

class JwtAuthToken : JwtToken, Authentication {
    private var authenticated = false

    constructor(jwt: String, key: ByteArray) : super(jwt, TYPE, key)

    constructor(
        sub: String,
        jti: String?,
        iat: Instant,
        exp: Instant,
        nbf: Instant,
        authorities: Collection<GrantedAuthority>,
        key: ByteArray,
    ) : super(sub, jti, iat, exp, nbf, TYPE, key) {
        this.authorities = authorities
    }

    override fun getAuthorities(): Collection<GrantedAuthority> {
        val authorityStrings = jwt.payloads.getStr(CLAIM_AUTHORITIES)
        if (authorityStrings.isNullOrEmpty()) return emptyList()
        return authorityStrings.split(',').distinct().map(::SimpleGrantedAuthority)
    }

    fun setAuthorities(authorities: Collection<GrantedAuthority>) {
        jwt.setPayload(CLAIM_AUTHORITIES, authorities.joinToString(",") { it.authority.toString() })
    }

    override fun getCredentials(): Any = jwtId!!

    override fun getDetails(): Any? = null

    override fun getPrincipal(): Any = subject

    override fun isAuthenticated(): Boolean = this.authenticated

    @Throws(IllegalArgumentException::class)
    override fun setAuthenticated(isAuthenticated: Boolean) {
        this.authenticated = isAuthenticated
    }

    override fun getName(): String = subject

    companion object {
        const val TYPE: String = "auth"
        private const val CLAIM_AUTHORITIES = "Authorities"
    }
}
