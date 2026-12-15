package plus.maa.backend.service

import io.github.oshai.kotlinlogging.KotlinLogging
import org.springframework.dao.DuplicateKeyException
import org.springframework.http.HttpStatus
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.stereotype.Service
import org.springframework.web.server.ResponseStatusException
import plus.maa.backend.common.MaaStatusCode
import plus.maa.backend.controller.request.user.LoginDTO
import plus.maa.backend.controller.request.user.PasswordResetDTO
import plus.maa.backend.controller.request.user.RegisterDTO
import plus.maa.backend.controller.request.user.SendRegistrationTokenDTO
import plus.maa.backend.controller.request.user.UserInfoUpdateDTO
import plus.maa.backend.controller.response.MaaResultException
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
    private val log = KotlinLogging.logger { }

    fun login(loginDTO: LoginDTO): MaaLoginRsp {
        val user = userRepository.findByEmail(loginDTO.email)
        if (user == null || !passwordEncoder.matches(loginDTO.password, user.password)) {
            throw MaaResultException(401, "用户不存在或者密码错误")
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

    fun modifyPassword(userId: Long, rawPassword: String, originPassword: String? = null, verifyOriginPassword: Boolean = true) {
        val userEntity = userRepository.findById(userId) ?: return
        val maaUser = userEntity.toMaaUser()
        if (verifyOriginPassword) {
            check(!originPassword.isNullOrEmpty()) {
                "请输入原密码"
            }
            check(passwordEncoder.matches(originPassword, maaUser.password)) {
                "原密码错误"
            }
            check(ChronoUnit.MINUTES.between(maaUser.pwdUpdateTime, Instant.now()) >= 10L) {
                "密码修改过于频繁"
            }
        }
        userEntity.password = passwordEncoder.encode(rawPassword)!!
        userEntity.pwdUpdateTime = Instant.now()
        userRepository.save(userEntity)
        Cache.invalidateMaaUserById(userId.toString())
    }

    fun register(registerDTO: RegisterDTO): MaaUserInfo {
        val userName = registerDTO.userName.trim()
        check(userName.length in 4..24) { "用户名长度应在4-24位之间" }
        check(!userRepository.existsByUserName(userName)) {
            "用户名已存在，请重新取个名字吧"
        }

        emailService.verifyVCode(registerDTO.email, registerDTO.registrationToken)

        val encoded = passwordEncoder.encode(registerDTO.password)!!

        val maaUser = MaaUser(
            userName = userName,
            email = registerDTO.email,
            password = encoded,
            status = 1,
            pwdUpdateTime = Instant.now(),
        )
        return try {
            val entity = userRepository.createFromMaaUser(maaUser)
            userRepository.save(entity)
            MaaUserInfo(entity).also {
                Cache.invalidateMaaUserById(it.id)
            }
        } catch (_: DuplicateKeyException) {
            throw MaaResultException(MaaStatusCode.MAA_USER_EXISTS)
        }
    }

    fun updateUserInfo(userId: Long, updateDTO: UserInfoUpdateDTO) {
        val userEntity = userRepository.findById(userId) ?: return
        val newName = updateDTO.userName.trim()
        if (newName == userEntity.userName) {
            return
        }
        check(newName.length in 4..24) { "用户名长度应在4-24位之间" }
        check(!userRepository.existsByUserName(newName)) {
            "用户名已存在，请重新取个名字吧"
        }
        userEntity.userName = newName
        userRepository.save(userEntity)
        Cache.invalidateMaaUserById(userId.toString())
    }

    fun refreshToken(token: String): MaaLoginRsp {
        try {
            val old = jwtService.verifyAndParseRefreshToken(token)

            val userId = old.subject.toLongOrNull() ?: throw NoSuchElementException()
            val userEntity = userRepository.findById(userId) ?: throw NoSuchElementException()
            val user = userEntity.toMaaUser()
            if (old.issuedAt.isBefore(user.pwdUpdateTime)) {
                throw MaaResultException(401, "invalid token")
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
            throw MaaResultException(401, e.message)
        } catch (e: JwtExpiredException) {
            throw MaaResultException(401, e.message)
        } catch (e: NoSuchElementException) {
            throw MaaResultException(401, e.message)
        }
    }

    fun modifyPasswordByActiveCode(passwordResetDTO: PasswordResetDTO) {
        emailService.verifyVCode(passwordResetDTO.email, passwordResetDTO.activeCode)
        val userEntity = userRepository.findByEmail(passwordResetDTO.email)
        modifyPassword(userEntity!!.userId, passwordResetDTO.password, verifyOriginPassword = false)
    }

    fun checkUserExistByEmail(email: String) {
        if (null == userRepository.findByEmail(email)) {
            throw MaaResultException(MaaStatusCode.MAA_USER_NOT_FOUND)
        }
    }

    fun sendRegistrationToken(regDTO: SendRegistrationTokenDTO) {
        val userEntity = userRepository.findByEmail(regDTO.email)
        if (userEntity != null) {
            log.info { "send registration token: user exists for email: ${regDTO.email}" }
            throw MaaResultException(MaaStatusCode.MAA_USER_EXISTS)
        }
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
            ?: throw ResponseStatusException(HttpStatus.NOT_FOUND)
        return MaaUserInfo(userEntity)
    }

    fun getWithRelation(targetId: Long, currentUserId: Long?): MaaUserInfo {
        val userEntity = userRepository.findById(targetId)
            ?: throw ResponseStatusException(HttpStatus.NOT_FOUND)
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
