package plus.maa.backend.service

import at.favre.lib.crypto.bcrypt.BCrypt
import at.favre.lib.crypto.bcrypt.LongPasswordStrategies
import plus.maa.backend.cache.LocalCaches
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
import plus.maa.backend.repository.UserRepository
import plus.maa.backend.repository.UserWithRelation
import plus.maa.backend.repository.entity.UserEntity
import plus.maa.backend.service.follow.relationType
import plus.maa.backend.service.jwt.JwtExpiredException
import plus.maa.backend.service.jwt.JwtIdentity
import plus.maa.backend.service.jwt.JwtInvalidException
import plus.maa.backend.service.jwt.JwtService
import plus.maa.backend.service.jwt.JwtToken
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.concurrent.Semaphore

internal const val UNKNOWN_USER_NAME = "未知用户"

class UserService(
    private val userRepository: UserRepository,
    private val emailService: EmailService,
    private val jwtService: JwtService,
    private val caches: LocalCaches,
) {
    fun login(loginDTO: LoginDTO): MaaLoginRsp {
        val user = userRepository.findByEmail(loginDTO.email)
        if (user == null || !Passwords.matches(loginDTO.password, user.password)) {
            throw MaaResultException(MaaStatusCode.INVALID_CREDENTIALS)
        }
        requireActive(user)
        return loginResponse(user)
    }

    // JWT 的角色不是授权依据；每次识别身份时读取账户的当前状态与角色。
    fun currentIdentity(identity: JwtIdentity): JwtIdentity? {
        val user = userRepository.findAuthState(identity.subject.toLongOrNull() ?: return null) ?: return null
        if (!user.activated || user.banId != null) return null
        return JwtIdentity(identity.subject, identity.jwtId, listOf(user.role.name))
    }

    fun isBanned(userId: Long): Boolean = userRepository.findAuthState(userId)?.banId != null

    private fun requireActive(user: UserEntity) {
        if (!user.activated || user.banId != null) throw MaaResultException(MaaStatusCode.MAA_USER_NOT_ENABLED)
    }

    private fun loginResponse(user: UserEntity, recentRefreshToken: JwtToken? = null): MaaLoginRsp {
        val subject = user.userId.toString()
        val authToken = jwtService.issueAuthToken(subject, null, listOf(user.role.name))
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
        savePassword(userId, rawPassword)
    }

    private fun savePassword(userId: Long, rawPassword: String) {
        userRepository.updatePassword(userId, Passwords.encode(rawPassword), Instant.now())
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

        val user = UserEntity(
            userName = userName,
            email = registerDTO.email,
            password = Passwords.encode(registerDTO.password),
            activated = true,
            pwdUpdateTime = Instant.now(),
        )
        val registered = userRepository.register(user)
        caches.userNames.invalidate(registered.userId)
        return MaaUserInfo(registered)
    }

    fun updateUserInfo(userId: Long, updateDTO: UserInfoUpdateDTO) {
        val userEntity = userRepository.findById(userId) ?: return
        val newName = updateDTO.userName.trim()
        if (newName == userEntity.userName) {
            return
        }
        validateUserName(newName)
        userRepository.updateUserName(userId, newName)
        caches.userNames.invalidate(userId)
    }

    fun refreshToken(token: String): MaaLoginRsp {
        try {
            val old = jwtService.verifyAndParseRefreshToken(token)

            val userId = old.subject.toLongOrNull() ?: throw MaaResultException(MaaStatusCode.INVALID_REFRESH_TOKEN)
            val user = userRepository.findById(userId) ?: throw MaaResultException(MaaStatusCode.INVALID_REFRESH_TOKEN)
            requireActive(user)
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
        savePassword(userEntity.userId, passwordResetDTO.password)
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

    fun userName(id: Long): String = caches.userNames.get(id) { userRepository.findById(it)?.userName ?: UNKNOWN_USER_NAME }

    fun userNames(ids: List<Long>): Map<Long, String> = caches.userNames.getAll(ids) { missing ->
        userRepository.findAllById(missing).associate { it.userId to it.userName }
    }

    fun usersById(ids: Iterable<Long>): Map<Long, UserEntity> = userRepository.findAllById(ids).associateBy { it.userId }

    fun getProfile(userId: Long): MaaUserInfo = userRepository.findById(userId)?.let(::MaaUserInfo)
        ?: throw MaaResultException(MaaStatusCode.USER_PROFILE_NOT_FOUND)

    fun search(userName: String, offset: Int, limit: Int): List<UserEntity> {
        return userRepository.searchByUserName(userName, offset, limit)
    }

    fun getWithRelation(targetId: Long, currentUserId: Long?): MaaUserInfo {
        if (currentUserId == null) return getProfile(targetId)
        if (currentUserId == targetId) return getProfile(targetId).copy(relation = RelationType.SELF)
        return userRepository.findWithRelations(currentUserId, listOf(targetId)).singleOrNull()?.toProfile(currentUserId)
            ?: throw MaaResultException(MaaStatusCode.USER_PROFILE_NOT_FOUND)
    }

    fun getBatchUserInfos(ids: List<Long>, currentUserId: Long?): List<MaaUserInfo> {
        if (ids.isEmpty()) return emptyList()
        if (currentUserId == null) {
            val users = usersById(ids)
            return ids.mapNotNull { users[it]?.let(::MaaUserInfo) }
        }
        val users = userRepository.findWithRelations(currentUserId, ids).associateBy { it.user.userId }
        return ids.mapNotNull { users[it]?.toProfile(currentUserId) }
    }

    private fun UserWithRelation.toProfile(currentUserId: Long) = MaaUserInfo(user).copy(
        relation = relationType(following, followedBy, self = user.userId == currentUserId),
        specialFollow = specialFollow,
    )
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
