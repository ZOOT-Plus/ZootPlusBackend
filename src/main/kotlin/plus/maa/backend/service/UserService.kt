package plus.maa.backend.service

import at.favre.lib.crypto.bcrypt.BCrypt
import at.favre.lib.crypto.bcrypt.LongPasswordStrategies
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
import plus.maa.backend.service.jwt.JwtToken
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.concurrent.Semaphore
import plus.maa.backend.cache.InternalComposeCache as Cache

class UserService(
    private val userRepository: UserRepository,
    private val emailService: EmailService,
    private val jwtService: JwtService,
) {
    fun login(loginDTO: LoginDTO): MaaLoginRsp {
        val user = userRepository.findByEmail(loginDTO.email)
        if (user == null || !Passwords.matches(loginDTO.password, user.password)) {
            throw MaaResultException(MaaStatusCode.INVALID_CREDENTIALS)
        }
        if (user.status == 0) {
            throw MaaResultException(MaaStatusCode.MAA_USER_NOT_ENABLED)
        }
        return loginResponse(user)
    }

    private fun loginResponse(user: UserEntity, recentRefreshToken: JwtToken? = null): MaaLoginRsp {
        val subject = user.userId.toString()
        val authToken = jwtService.issueAuthToken(subject, null, (0..user.status).map(Int::toString))
        val refreshToken = recentRefreshToken ?: jwtService.issueRefreshToken(subject, null)

        return MaaLoginRsp(
            authToken.value,
            authToken.expiresAt,
            authToken.notBefore,
            refreshToken.value,
            refreshToken.expiresAt,
            refreshToken.notBefore,
            MaaUserInfo(user),
        )
    }

    // BCrypt 限制 UTF-8 字节数，字符数校验无法覆盖多字节密码。必须在消费验证码之前检查。
    private fun validateNewPassword(password: String) {
        if (password.encodeToByteArray().size > 72) throw MaaResultException(MaaStatusCode.PASSWORD_TOO_LONG)
    }

    fun modifyPassword(userId: Long, rawPassword: String, originPassword: String?) {
        val userEntity = userRepository.findById(userId) ?: return
        if (originPassword.isNullOrEmpty()) throw MaaResultException(MaaStatusCode.ORIGINAL_PASSWORD_REQUIRED)
        if (!Passwords.matches(originPassword, userEntity.password)) {
            throw MaaResultException(MaaStatusCode.ORIGINAL_PASSWORD_INCORRECT)
        }
        if (ChronoUnit.MINUTES.between(userEntity.pwdUpdateTime, Instant.now()) < 10L) {
            throw MaaResultException(MaaStatusCode.PASSWORD_CHANGE_COOLDOWN)
        }
        validateNewPassword(rawPassword)
        savePassword(userEntity, rawPassword)
    }

    private fun savePassword(userEntity: UserEntity, rawPassword: String) {
        userEntity.password = Passwords.encode(rawPassword)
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

        val maaUser = MaaUser(
            userName = userName,
            email = registerDTO.email,
            password = Passwords.encode(registerDTO.password),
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
            val user = userRepository.findById(userId) ?: throw MaaResultException(MaaStatusCode.INVALID_REFRESH_TOKEN)
            if (old.issuedAt.isBefore(user.pwdUpdateTime)) {
                throw MaaResultException(MaaStatusCode.INVALID_REFRESH_TOKEN, "invalid token")
            }

            return loginResponse(user, old.takeIf { ChronoUnit.MINUTES.between(it.issuedAt, Instant.now()) < 5 })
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

private object Passwords {
    private val permits = Semaphore(2, true)
    private val hasher = BCrypt.withDefaults()
    private val format = Regex("""[$]2[aby]?[$](0[4-9]|[12]\d|3[01])[$][./0-9A-Za-z]{53}""")

    // 旧版只在设置新密码时拒绝超长输入，校验已有密码仍按前 72 字节匹配。
    private val truncate = LongPasswordStrategies.truncate(BCrypt.Version.VERSION_2A)
    private val verifier = BCrypt.verifyer(null, truncate)
    private val legacyVerifier = BCrypt.verifyer(BCrypt.Version.VERSION_2Y_NO_NULL_TERMINATOR, truncate)

    fun encode(password: String): String = bounded { hasher.hashToString(10, password.toCharArray()) }

    fun matches(password: String, hash: String): Boolean {
        if (password.isEmpty() || !format.matches(hash)) return false
        return bounded {
            // Spring 也接受不追加 NUL 的 $2$；Favre 解析时要求带修订字母。
            if (hash.startsWith("\$2\$")) {
                legacyVerifier.verify(password.toCharArray(), hash.replaceFirst("\$2\$", "\$2y\$")).verified
            } else {
                verifier.verify(password.toCharArray(), hash).verified
            }
        }
    }

    private inline fun <T> bounded(action: () -> T): T {
        permits.acquire()
        try {
            return action()
        } finally {
            permits.release()
        }
    }
}
