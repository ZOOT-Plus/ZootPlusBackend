package plus.maa.backend.handler

import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.jupiter.api.Test
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.security.access.AccessDeniedException
import org.springframework.security.authentication.InsufficientAuthenticationException
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import plus.maa.backend.common.MaaStatusCode
import plus.maa.backend.config.SerializationConfig
import plus.maa.backend.config.external.MaaCopilotProperties
import plus.maa.backend.config.security.SecurityErrorHandler
import plus.maa.backend.controller.CopilotController
import plus.maa.backend.controller.UserController
import plus.maa.backend.controller.UserFollowController
import plus.maa.backend.controller.WebhookController
import plus.maa.backend.repository.RedisCache
import plus.maa.backend.repository.entity.UserEntity
import plus.maa.backend.repository.ktorm.UserRepository
import plus.maa.backend.service.EmailService
import plus.maa.backend.service.UserService
import plus.maa.backend.service.jwt.JwtInvalidException
import plus.maa.backend.service.jwt.JwtService
import plus.maa.backend.task.CopilotBackupTask
import java.time.Instant
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class ErrorContractTest {
    private val json = SerializationConfig().kotlinJson()
    private val users = mockk<UserRepository>()
    private val jwt = mockk<JwtService>()
    private val backup = mockk<CopilotBackupTask>()
    private val properties = MaaCopilotProperties().apply {
        webhook.levelSyncApiKey = "test"
        vcode.expire = 600
    }
    private val cache = mockk<RedisCache>()
    private val email = EmailService(properties, false, cache, mockk())
    private val encoder = BCryptPasswordEncoder(4)
    private val service = UserService(users, email, encoder, mockk(), jwt)
    private val mvc = MockMvcBuilders.standaloneSetup(
        UserController(service, email, mockk(relaxed = true)),
        UserFollowController(mockk(), mockk()),
        CopilotController(mockk(), mockk(), MockHttpServletResponse(), mockk()),
        WebhookController(properties, mockk(), backup),
    ).setControllerAdvice(GlobalExceptionHandler())
        .setMessageConverters(SerializationConfig().kotlinSerializationHttpMessageConverter(json))
        .build()

    private fun MockHttpServletResponse.assertError(http: Int, code: Int, message: String?) {
        assertEquals(http, status)
        val expected = buildJsonObject {
            put("status_code", code)
            if (message != null) put("message", message)
        }
        assertEquals(expected, json.parseToJsonElement(contentAsString))
    }

    @Test
    fun `numeric rating returns a request error without exposing decoding details`() {
        mvc.perform(
            post("/copilot/rating").contentType(MediaType.APPLICATION_JSON).content("""{"id":1,"rating":1}"""),
        ).andReturn().response.assertError(200, 400, "请求体格式错误")
    }

    @Test
    fun `MVC keeps the business code and omits absent fields`() {
        every { users.findByEmail("test@example.org") } returns UserEntity()
        mvc.perform(
            post("/user/sendRegistrationToken").contentType(MediaType.APPLICATION_JSON).content("""{"email":"test@example.org"}"""),
        ).andReturn().response.assertError(200, 10004, "用户已存在")

        every { jwt.verifyAndParseRefreshToken(any()) } throws JwtInvalidException()
        mvc.perform(
            post("/user/refresh").contentType(MediaType.APPLICATION_JSON).content("""{"refresh_token":"invalid"}"""),
        ).andReturn().response.assertError(200, 401, null)
    }

    @Test
    fun `login failure and verification cooldown are not HTTP authentication errors`() {
        every { users.findByEmail(any()) } returns null
        mvc.perform(
            post("/user/login").contentType(MediaType.APPLICATION_JSON).content("""{"email":"test@example.org","password":"wrong"}"""),
        ).andReturn().response.assertError(200, 401, "用户不存在或者密码错误")

        every { cache.setCacheString(any(), any(), any(), true) } returns false
        mvc.perform(
            post("/user/sendRegistrationToken").contentType(MediaType.APPLICATION_JSON).content("""{"email":"test@example.org"}"""),
        ).andReturn().response.assertError(200, 403, "发送验证码的请求至少需要间隔 60 秒")
    }

    @Test
    fun `new passwords over 72 UTF-8 bytes fail before consuming the verification code`() {
        val user = UserEntity(password = encoder.encode("original")!!, pwdUpdateTime = Instant.EPOCH)
        every { users.findById(any()) } returns user
        every { users.findByEmail(any()) } returns user
        every { users.existsByUserName(any()) } returns false
        val password = "测".repeat(25)
        val requests = mapOf(
            "/user/register" to """{"user_name":"user1","email":"test@example.org","password":"$password","registration_token":"ABC123"}""",
            "/user/password/reset" to """{"email":"test@example.org","password":"$password","active_code":"ABC123"}""",
            "/user/update/password" to """{"original_password":"original","new_password":"$password"}""",
        )
        for ((path, body) in requests) {
            mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(body)).andReturn().response
                .assertError(200, 400, "password cannot be more than 72 bytes")
        }
        verify(exactly = 0) { cache.removeKVIfEquals(any(), any()) }
        verify(exactly = 0) { users.save(any()) }
    }

    @Test
    fun `a 72 byte password reaches code verification`() {
        every { users.existsByUserName(any()) } returns false
        every { cache.removeKVIfEquals("vCodeEmail:test@example.org", "ABC123") } returns false
        val password = "测".repeat(24)
        val body = """{"user_name":"user1","email":"test@example.org","password":"$password","registration_token":"ABC123"}"""
        mvc.perform(post("/user/register").contentType(MediaType.APPLICATION_JSON).content(body)).andReturn().response
            .assertError(200, 401, "验证码错误")
    }

    @Test
    fun `schema errors retain the location of malformed copilot content`() {
        val response = mvc.perform(post("/copilot/upload").contentType(MediaType.APPLICATION_JSON).content("""{"content":"{\n!"}"""))
            .andExpect(status().isOk).andReturn().response
        val body = json.parseToJsonElement(response.contentAsString).jsonObject
        assertEquals(JsonPrimitive(400), body["status_code"])
        assertContains(body.getValue("message").jsonPrimitive.content, "第 2 行 第 ")
        assertFalse("data" in body)
    }

    @Test
    fun `invalid page size remains a client error but unexpected failures hide their details`() {
        mvc.perform(get("/follow/fansList").param("size", "0")).andReturn().response
            .assertError(200, 400, "Page size must not be less than one")
        for (error in listOf(IllegalStateException("private detail"), IllegalArgumentException("private detail"))) {
            every { users.findById(9L) } throws error
            mvc.perform(get("/user/info").param("userId", "9")).andReturn().response.assertError(200, 500, "服务器内部错误")
        }
    }

    @Test
    fun `legacy status exceptions keep their formatted messages and HTTP 200`() {
        every { users.findById(9L) } returns null
        mvc.perform(get("/user/info").param("userId", "9")).andReturn().response.assertError(200, 404, "404 NOT_FOUND")
        every { backup.backupCopilots() } returns false
        mvc.perform(post("/webhook/copilots/sync").header("X-API-Key", "test")).andReturn().response
            .assertError(200, 409, "409 CONFLICT \"Copilot backup unavailable or already running\"")
    }

    @Test
    fun `HTTP mapping distinguishes business errors that share a legacy code`() {
        assertEquals(HttpStatus.FORBIDDEN, MaaStatusCode.ACCESS_DENIED.httpStatus)
        assertEquals(HttpStatus.TOO_MANY_REQUESTS, MaaStatusCode.VERIFICATION_CODE_COOLDOWN.httpStatus)
        assertEquals(HttpStatus.CONFLICT, MaaStatusCode.MAA_USER_EXISTS.httpStatus)
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, MaaStatusCode.EMAIL_UNAVAILABLE.httpStatus)
    }

    @Test
    fun `security writes HTTP 401 and 403 as well as body codes`() {
        val errors = SecurityErrorHandler(json)
        val request = MockHttpServletRequest()
        val unauthorized = MockHttpServletResponse()
        errors.commence(request, unauthorized, InsufficientAuthenticationException("Login required"))
        unauthorized.assertError(401, 401, "Login required")
        val forbidden = MockHttpServletResponse()
        errors.handle(request, forbidden, AccessDeniedException("private detail"))
        forbidden.assertError(403, 403, "权限不足")
    }
}
