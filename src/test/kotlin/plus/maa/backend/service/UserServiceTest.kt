package plus.maa.backend.service

import io.mockk.every
import io.mockk.mockk
import io.mockk.spyk
import io.mockk.verify
import org.junit.jupiter.api.Test
import plus.maa.backend.cache.LocalCaches
import plus.maa.backend.common.MaaResultException
import plus.maa.backend.common.MaaStatusCode
import plus.maa.backend.config.external.Jwt
import plus.maa.backend.config.external.MaaCopilotProperties
import plus.maa.backend.controller.request.user.LoginDTO
import plus.maa.backend.controller.request.user.PasswordResetDTO
import plus.maa.backend.controller.request.user.RegisterDTO
import plus.maa.backend.controller.request.user.UserInfoUpdateDTO
import plus.maa.backend.repository.TestDbSupport
import plus.maa.backend.repository.UserRepository
import plus.maa.backend.repository.entity.UserEntity
import plus.maa.backend.service.jwt.JwtService
import plus.maa.backend.service.model.UserRole
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class UserServiceTest : TestDbSupport() {
    private val users = UserRepository(jdbi)
    private val mail = mockk<EmailService>(relaxUnitFun = true)
    private val jwt = JwtService(MaaCopilotProperties(jwt = Jwt(secret = "test-key")))
    private val service = UserService(users, mail, jwt, LocalCaches())
    private val email = "test@example.org"

    // Spring Security 7.2 BCryptPasswordEncoder 默认参数生成。
    private val oldHash = "\$2a\$10\$abDIAEjwwwAAuqv8hZIeseJnZwTyr7GamZj.RfLR.yl6h4FEknv3G"
    private val oldHash72 = "\$2a\$10\$a.ptF/NjqbS1so3beNNSGegiDWkhuR1tjNOJe80QnILw9myBacxcy"

    @Test
    fun legacyPasswordAuthenticatesBeforeCheckingAccountStatus() {
        val user = users.insertEntity(UserEntity(email = email, password = oldHash, activated = false, pwdUpdateTime = Instant.EPOCH))
        val login = LoginDTO(email, "Spring-兼容密码")
        val wrong = assertFailsWith<MaaResultException> { service.login(login.copy(password = "wrong")) }
        assertEquals(MaaStatusCode.INVALID_CREDENTIALS, wrong.status)
        val disabled = assertFailsWith<MaaResultException> { service.login(login) }
        assertEquals(MaaStatusCode.MAA_USER_NOT_ENABLED, disabled.status)

        users.save(user.copy(activated = true, role = UserRole.ADMIN))
        val response = service.login(login)
        assertEquals(listOf("ADMIN"), jwt.verifyIdentity(response.token).authorities.toList())
        users.save(user.copy(activated = true, role = UserRole.USER))
        val refreshed = service.refreshToken(response.refreshToken)
        assertEquals(listOf("USER"), jwt.verifyIdentity(refreshed.token).authorities.toList())
    }

    @Test
    fun loginAcceptsOriginalBcryptWithoutRevisionLetter() {
        val hash = "\$2\$04\$abDIAEjwwwAAuqv8hZIese3Araq6dckKtJnx1zxY.Fkmb1120cy2."
        val user = users.insertEntity(UserEntity(email = email, password = hash, activated = true, pwdUpdateTime = Instant.EPOCH))
        assertEquals(user.userId.toString(), service.login(LoginDTO(email, "Spring-兼容密码")).userInfo.id)
    }

    @Test
    fun legacyVerificationTruncatesButNewPasswordsKeepAll72Bytes() {
        val user = users.insertEntity(UserEntity(email = email, password = oldHash72, activated = true, pwdUpdateTime = Instant.EPOCH))
        val old = "测".repeat(24)
        val password = "测".repeat(23) + "浌" // 与原密码仅第 72 个字节不同。
        val tooLong = assertFailsWith<MaaResultException> { service.modifyPassword(user.userId, password + "a", old) }
        assertEquals(MaaStatusCode.PASSWORD_TOO_LONG, tooLong.status)
        service.modifyPassword(user.userId, password, old + "a")
        assertTrue(users.findById(user.userId)!!.password.startsWith("\$2a\$10\$"))
        assertEquals(user.userId.toString(), service.login(LoginDTO(email, password)).userInfo.id)
        val wrong = assertFailsWith<MaaResultException> { service.login(LoginDTO(email, old)) }
        assertEquals(MaaStatusCode.INVALID_CREDENTIALS, wrong.status)
    }

    @Test
    fun renamePreservesConcurrentPasswordReset() {
        val user = users.insertEntity(UserEntity(email = email, pwdUpdateTime = Instant.EPOCH))
        val resetAt = Instant.parse("2025-01-01T00:00:00Z")
        val renaming = spyk(users)
        every { renaming.existsByUserName("renamed") } answers {
            users.updatePassword(user.userId, oldHash, resetAt)
            callOriginal()
        }

        UserService(renaming, mail, jwt, LocalCaches()).updateUserInfo(user.userId, UserInfoUpdateDTO("renamed"))
        assertEquals(user.copy(userName = "renamed", password = oldHash, pwdUpdateTime = resetAt), users.findById(user.userId))
    }

    @Test
    fun passwordResetPreservesConcurrentRename() {
        val user = users.insertEntity(UserEntity(email = email, activated = true, pwdUpdateTime = Instant.EPOCH))
        val resetting = spyk(users)
        every { resetting.findByEmail(email) } answers {
            callOriginal().also { service.updateUserInfo(user.userId, UserInfoUpdateDTO("renamed")) }
        }

        UserService(resetting, mail, jwt, LocalCaches()).modifyPasswordByActiveCode(PasswordResetDTO(email, "ABC123", "new-password"))
        assertEquals("renamed", service.login(LoginDTO(email, "new-password")).userInfo.userName)
        assertTrue(users.findById(user.userId)!!.pwdUpdateTime > Instant.EPOCH)
    }

    @Test
    fun oversizedPasswordsAreRejectedBeforeConsumingCodes() {
        val password = "测".repeat(24) + "a"
        val registration = assertFailsWith<MaaResultException> { service.register(RegisterDTO(email, "test", password, "ABC123")) }
        val reset = assertFailsWith<MaaResultException> { service.modifyPasswordByActiveCode(PasswordResetDTO(email, "ABC123", password)) }
        assertEquals(MaaStatusCode.PASSWORD_TOO_LONG, registration.status)
        assertEquals(MaaStatusCode.PASSWORD_TOO_LONG, reset.status)
        verify(exactly = 0) { mail.verifyVCode(any(), any()) }
    }
}
