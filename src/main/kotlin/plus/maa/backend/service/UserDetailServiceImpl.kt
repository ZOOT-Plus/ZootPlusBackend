package plus.maa.backend.service

import org.springframework.security.core.GrantedAuthority
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.core.userdetails.UserDetails
import org.springframework.security.core.userdetails.UserDetailsService
import org.springframework.security.core.userdetails.UsernameNotFoundException
import org.springframework.stereotype.Service
import plus.maa.backend.repository.entity.MaaUser
import plus.maa.backend.repository.entity.toMaaUser
import plus.maa.backend.repository.ktorm.UserRepository
import plus.maa.backend.service.model.LoginUser

@Service
class UserDetailServiceImpl(
    private val userRepository: UserRepository,
) : UserDetailsService {
    @Throws(UsernameNotFoundException::class)
    override fun loadUserByUsername(email: String): UserDetails {
        val userEntity = userRepository.findByEmail(email) ?: throw UsernameNotFoundException("用户不存在")
        val user = userEntity.toMaaUser()

        val permissions = collectAuthoritiesFor(user)
        return LoginUser(user, permissions)
    }

    fun collectAuthoritiesFor(user: MaaUser): Collection<GrantedAuthority> {
        val authorities = ArrayList<GrantedAuthority>()
        for (i in 0..user.status) {
            authorities.add(SimpleGrantedAuthority(i.toString()))
        }
        return authorities
    }
}
