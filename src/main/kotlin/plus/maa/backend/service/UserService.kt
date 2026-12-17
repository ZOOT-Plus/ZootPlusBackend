package plus.maa.backend.service

import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.stereotype.Service
import plus.maa.backend.common.MaaResultException
import plus.maa.backend.common.MaaStatusCode
import plus.maa.backend.controller.request.user.LoginDTO
import plus.maa.backend.controller.request.user.PasswordResetDTO
import plus.maa.backend.controller.request.user.RegisterDTO
import plus.maa.backend.controller.request.user.SendRegistrationTokenDTO
import plus.maa.backend.controller.request.user.UserInfoUpdateDTO
import plus.maa.backend.controller.response.user.MaaLoginRsp
import plus.maa.backend.controller.response.user.MaaUserInfo
import plus.maa.backend.controller.response.user.RelationType
import plus.maa.backend.repository.entity.MaaUser
import plus.maa.backend.repository.entity.UserEntity
import plus.maa.backend.repository.entity.toMaaUser
import plus.maa.backend.repository.ktorm.UserRepository
import plus.maa.backend.service.jwt.JwtExpiredException
import plus.maa.backend.service.jwt.JwtInvalidException
import plus.maa.backend.service.jwt.JwtService
import java.time.Instant
import java.time.temporal.ChronoUnit
import plus.maa.backend.cache.InternalComposeCache as Cache

@Service
class UserService(
    private val userRepository: UserRepository,
    private val emailService: EmailService,
    private val passwordEncoder: PasswordEncoder,
    private val userDetailService: UserDetailServiceImpl,
    private val jwtService: JwtService,
) {
    fun login(loginDTO: LoginDTO): MaaLoginRsp {
        val user = userRepository.findByEmail(loginDTO.email)
        if (user == null || !passwordEncoder.matches(loginDTO.password, user.password)) {
            throw MaaResultException(MaaStatusCode.INVALID_CREDENTIALS)
        }
        if (user.status == 0) {
            throw MaaResultException(MaaStatusCode.MAA_USER_NOT_ENABLED)
        }

        val maaUser = user.toMaaUser()
        val authorities = userDetailService.collectAuthoritiesFor(maaUser)
        val authToken = jwtService.issueAuthToken(user.userId.toString(), null, authorities)
        val refreshToken = jwtService.issueRefreshToken(user.userId.toString(), null)

        return MaaLoginRsp(
            authToken.value,
            authToken.expiresAt,
            authToken.notBefore,
            refreshToken.value,
            refreshToken.expiresAt,
            refreshToken.notBefore,
            MaaUserInfo(maaUser),
        )
    }

    // BCrypt 限制 UTF-8 字节数，字符数校验无法覆盖多字节密码。必须在消费验证码之前检查。
    private fun validateNewPassword(password: String) {
        if (password.encodeToByteArray().size > 72) throw MaaResultException(MaaStatusCode.PASSWORD_TOO_LONG)
    }

    fun modifyPassword(userId: Long, rawPassword: String, originPassword: String?) {
        val userEntity = userRepository.findById(userId) ?: return
        if (originPassword.isNullOrEmpty()) throw MaaResultException(MaaStatusCode.ORIGINAL_PASSWORD_REQUIRED)
        if (!passwordEncoder.matches(originPassword, userEntity.password)) {
            throw MaaResultException(MaaStatusCode.ORIGINAL_PASSWORD_INCORRECT)
        }
        if (ChronoUnit.MINUTES.between(userEntity.pwdUpdateTime, Instant.now()) < 10L) {
            throw MaaResultException(MaaStatusCode.PASSWORD_CHANGE_COOLDOWN)
        }
        validateNewPassword(rawPassword)
        savePassword(userEntity, rawPassword)
    }

    private fun savePassword(userEntity: UserEntity, rawPassword: String) {
        userEntity.password = passwordEncoder.encode(rawPassword)!!
        userEntity.pwdUpdateTime = Instant.now()
        userRepository.save(userEntity)
        Cache.invalidateMaaUserById(userEntity.userId.toString())
    }

    private fun validateUserName(name: String) {
        if (name.length !in 4..24) throw MaaResultException(MaaStatusCode.INVALID_USERNAME)
        if (userRepository.existsByUserName(name)) throw MaaResultException(MaaStatusCode.USERNAME_TAKEN)
    }

    fun register(registerDTO: RegisterDTO): MaaUserInfo {
        val userName = registerDTO.userName.trim()
        validateUserName(userName)
        validateNewPassword(registerDTO.password)

        emailService.verifyVCode(registerDTO.email, registerDTO.registrationToken)

        val encoded = passwordEncoder.encode(registerDTO.password)!!

        val maaUser = MaaUser(
            userName = userName,
            email = registerDTO.email,
            password = encoded,
            status = 1,
            pwdUpdateTime = Instant.now(),
        )
        return MaaUserInfo(userRepository.register(maaUser)).also {
            Cache.invalidateMaaUserById(it.id)
        }
    }

    fun updateUserInfo(userId: Long, updateDTO: UserInfoUpdateDTO) {
        val userEntity = userRepository.findById(userId) ?: return
        val newName = updateDTO.userName.trim()
        if (newName == userEntity.userName) {
            return
        }
        validateUserName(newName)
        userEntity.userName = newName
        userRepository.save(userEntity)
        Cache.invalidateMaaUserById(userId.toString())
    }

    fun refreshToken(token: String): MaaLoginRsp {
        try {
            val old = jwtService.verifyAndParseRefreshToken(token)

            val userId = old.subject.toLongOrNull() ?: throw MaaResultException(MaaStatusCode.INVALID_REFRESH_TOKEN)
            val userEntity = userRepository.findById(userId) ?: throw MaaResultException(MaaStatusCode.INVALID_REFRESH_TOKEN)
            val user = userEntity.toMaaUser()
            if (old.issuedAt.isBefore(user.pwdUpdateTime)) {
                throw MaaResultException(MaaStatusCode.INVALID_REFRESH_TOKEN, "invalid token")
            }

            val refreshToken = if (ChronoUnit.MINUTES.between(old.issuedAt, Instant.now()) < 5) {
                old
            } else {
                jwtService.issueRefreshToken(userId.toString(), null)
            }
            val authorities = userDetailService.collectAuthoritiesFor(user)
            val authToken = jwtService.issueAuthToken(userId.toString(), null, authorities)

            return MaaLoginRsp(
                authToken.value,
                authToken.expiresAt,
                authToken.notBefore,
                refreshToken.value,
                refreshToken.expiresAt,
                refreshToken.notBefore,
                MaaUserInfo(user),
            )
        } catch (e: JwtInvalidException) {
            throw MaaResultException(MaaStatusCode.INVALID_REFRESH_TOKEN, cause = e)
        } catch (e: JwtExpiredException) {
            throw MaaResultException(MaaStatusCode.EXPIRED_REFRESH_TOKEN, e.message, e)
        }
    }

    fun modifyPasswordByActiveCode(passwordResetDTO: PasswordResetDTO) {
        validateNewPassword(passwordResetDTO.password)
        emailService.verifyVCode(passwordResetDTO.email, passwordResetDTO.activeCode)
        val userEntity = userRepository.findByEmail(passwordResetDTO.email)
            ?: throw MaaResultException(MaaStatusCode.MAA_USER_NOT_FOUND)
        savePassword(userEntity, passwordResetDTO.password)
    }

    fun checkUserExistByEmail(email: String) {
        if (null == userRepository.findByEmail(email)) {
            throw MaaResultException(MaaStatusCode.MAA_USER_NOT_FOUND)
        }
    }

    fun sendRegistrationToken(regDTO: SendRegistrationTokenDTO) {
        if (userRepository.findByEmail(regDTO.email) != null) throw MaaResultException(MaaStatusCode.MAA_USER_EXISTS)
        emailService.sendVCode(regDTO.email)
    }

    fun findByUserIdOrDefault(id: Long) = userRepository.findById(id) ?: UserEntity.UNKNOWN

    fun findByUserIdOrDefaultInCache(id: Long): UserEntity {
        return Cache.getMaaUserCache(id.toString()) { findByUserIdOrDefault(id) }
    }

    fun findByUsersId(ids: Iterable<Long>): UserDict {
        return userRepository.findAllById(ids).map { it.toMaaUser() }.let { UserDict(it) }
    }

    class UserDict(users: List<MaaUser>) {
        private val userMap = users.associateBy { it.userId!! }
        operator fun get(id: Long): MaaUser? = userMap[id.toString()]
        fun getOrDefault(id: Long) = get(id) ?: MaaUser.UNKNOWN
    }

    fun get(userId: Long): MaaUserInfo? = userRepository.findById(userId)?.run(::MaaUserInfo)

    fun search(userName: String, offset: Int, limit: Int): List<UserEntity> {
        return userRepository.searchByUserName(userName, offset, limit)
    }

    fun getMe(userId: Long): MaaUserInfo {
        val userEntity = userRepository.findById(userId)
            ?: throw MaaResultException(MaaStatusCode.USER_PROFILE_NOT_FOUND)
        return MaaUserInfo(userEntity)
    }

    fun getWithRelation(targetId: Long, currentUserId: Long?): MaaUserInfo {
        val userEntity = userRepository.findById(targetId)
            ?: throw MaaResultException(MaaStatusCode.USER_PROFILE_NOT_FOUND)
        val base = MaaUserInfo(userEntity)
        if (currentUserId == null) return base
        val relation = resolveRelation(currentUserId, targetId)
        return base.copy(
            relation = relation,
            specialFollow = currentUserId != targetId && userRepository.isSpecialFollowing(currentUserId, targetId),
        )
    }

    fun getBatchUserInfos(ids: List<Long>, currentUserId: Long?): List<MaaUserInfo> {
        if (ids.isEmpty()) return emptyList()
        val users = userRepository.findAllById(ids)
        val userMap = users.associateBy { it.userId }
        if (currentUserId == null) {
            return ids.mapNotNull { userMap[it] }.map { MaaUserInfo(it) }
        }
        val iFollowIds = userRepository.getFollowedTargetIds(currentUserId, ids)
        val theyFollowMeIds = userRepository.getFollowerTargetIds(ids, currentUserId)
        val specialFollowIds = userRepository.getSpecialFollowedTargetIds(currentUserId, ids)
        return ids.mapNotNull { userMap[it] }.map { user ->
            val uid = user.userId
            val iFollow = uid in iFollowIds
            val theyFollow = uid in theyFollowMeIds
            val relation = when {
                uid == currentUserId -> RelationType.SELF
                iFollow && theyFollow -> RelationType.MUTUAL
                iFollow -> RelationType.FOLLOWING
                theyFollow -> RelationType.FOLLOWED_BY
                else -> RelationType.NONE
            }
            MaaUserInfo(user).copy(
                relation = relation,
                specialFollow = uid in specialFollowIds,
            )
        }
    }

    private fun resolveRelation(currentUserId: Long, targetUserId: Long): RelationType {
        if (currentUserId == targetUserId) return RelationType.SELF
        val iFollow = userRepository.isFollowing(currentUserId, targetUserId)
        val theyFollow = userRepository.isFollowing(targetUserId, currentUserId)
        return when {
            iFollow && theyFollow -> RelationType.MUTUAL
            iFollow -> RelationType.FOLLOWING
            theyFollow -> RelationType.FOLLOWED_BY
            else -> RelationType.NONE
        }
    }

    @Suppress("unused")
    private fun isAllChinese(input: String): Boolean {
        return input.all { it in '\u4e00'..'\u9fa5' }
    }
}
