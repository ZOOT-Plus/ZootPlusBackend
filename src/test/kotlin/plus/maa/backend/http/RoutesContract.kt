package plus.maa.backend.http

import com.nimbusds.jose.JOSEObjectType
import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.JWSHeader
import com.nimbusds.jose.JWSObject
import com.nimbusds.jose.Payload
import com.nimbusds.jose.crypto.MACSigner
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.spyk
import io.mockk.verify
import io.valkey.commands.JedisCommands
import io.valkey.params.ScanParams
import io.valkey.resps.ScanResult
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import org.junit.jupiter.api.Test
import plus.maa.backend.cache.LocalCaches
import plus.maa.backend.common.serialization.httpJson
import plus.maa.backend.config.external.Jwt
import plus.maa.backend.config.external.MaaCopilotProperties
import plus.maa.backend.controller.request.copilot.CopilotQueriesRequest
import plus.maa.backend.controller.response.copilot.ArkLevelInfo
import plus.maa.backend.repository.CommentsAreaRepository
import plus.maa.backend.repository.CopilotRepository
import plus.maa.backend.repository.CopilotSetRepository
import plus.maa.backend.repository.RatingRepository
import plus.maa.backend.repository.RedisCache
import plus.maa.backend.repository.SiteMessageRepository
import plus.maa.backend.repository.TestDbSupport
import plus.maa.backend.repository.UserModerationRepository
import plus.maa.backend.repository.UserRepository
import plus.maa.backend.repository.entity.ArkLevelEntity
import plus.maa.backend.repository.entity.CopilotEntity
import plus.maa.backend.repository.entity.UserEntity
import plus.maa.backend.service.CommentsAreaService
import plus.maa.backend.service.CopilotService
import plus.maa.backend.service.CopilotSetService
import plus.maa.backend.service.EmailService
import plus.maa.backend.service.RatingService
import plus.maa.backend.service.SiteMessageService
import plus.maa.backend.service.UserModerationService
import plus.maa.backend.service.UserService
import plus.maa.backend.service.follow.UserFollowService
import plus.maa.backend.service.jwt.JwtService
import plus.maa.backend.service.level.ArkLevelService
import plus.maa.backend.service.level.ArkLevelV2Service
import plus.maa.backend.service.level.LevelCachePolicy
import plus.maa.backend.service.level.LevelSnapshot
import plus.maa.backend.service.model.CopilotSetStatus
import plus.maa.backend.service.model.CopilotType
import plus.maa.backend.service.model.UserRole
import plus.maa.backend.service.recommendation.OperatorRecommendationService
import plus.maa.backend.service.recommendation.RecommendationQuery
import plus.maa.backend.service.recommendation.RecommendationResult
import plus.maa.backend.service.recommendation.RecommendationScope
import plus.maa.backend.task.ArkLevelSyncTask
import plus.maa.backend.task.CopilotBackupTask
import java.util.Properties
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

abstract class RoutesContract : TestDbSupport() {
    protected val properties = MaaCopilotProperties(jwt = Jwt(secret = "test-key"))
    protected val jwt = JwtService(properties)
    protected val version = "2.1.1-local"
    protected val git = Properties().apply {
        setProperty("git.branch", "test")
        setProperty("git.commit.id", "abc1234def")
        setProperty("git.commit.id.abbrev", "abc1234")
        setProperty("git.commit.time", "2025-01-01T18:00:00+0000")
    }
    private val expiredToken = JWSObject(
        JWSHeader.Builder(JWSAlgorithm.HS256).type(JOSEObjectType.JWT).build(),
        Payload("""{"typ":"auth","sub":"7","iat":1000,"nbf":1000,"exp":2000,"Authorities":"0,1"}"""),
    ).apply { sign(MACSigner(properties.jwt.secret.toByteArray().copyOf(32))) }.serialize()
    private val repo = CopilotRepository(jdbi)
    protected val levels = mockk<ArkLevelService> {
        every { arkLevelInfos } returns emptyList()
        every { findByLevelIdFuzzy(any()) } returns null
        every { queryLevelInfosByKeyword(any()) } returns emptyList()
        every { queryLevelInfosByKeyword("match") } returns listOf(ArkLevelInfo("s1", "s1", "", "", "", ""))
    }
    private val full = "1".repeat(32)
    private val lite = "2".repeat(32)
    protected val v2 = mockk<ArkLevelV2Service> {
        val rows = listOf(ArkLevelEntity(width = 3, height = 5))
        every { snapshot(false) } returns LevelSnapshot(full, rows)
        every { snapshot(true) } returns LevelSnapshot(lite, rows)
    }
    protected val recommendations = mockk<OperatorRecommendationService> {
        coEvery { recommend(any()) } returns
            RecommendationResult("2026-07-10T12:00:00", 3, 0, 0, 0, emptyList(), emptyList(), emptyList(), emptyList())
    }
    protected val levelTask = mockk<ArkLevelSyncTask>(relaxed = true)
    protected val backup = mockk<CopilotBackupTask>()
    protected var apiKey: String? = null
    protected var webhookKey = properties.webhook.levelSyncApiKey
    private val cache = mutableMapOf<String, String>()
    private val valkey = mockk<JedisCommands>(relaxed = true) {
        // SCAN terminates, deliberately preserve cached lists to exercise deletion checks.
        every { scan(any<String>(), any<ScanParams>()) } returns ScanResult("0", emptyList())
        every { this@mockk.get(any<String>()) } answers { cache[firstArg()] }
        every { set(any<String>(), any<String>(), any()) } answers {
            cache[firstArg()] = secondArg()
            "OK"
        }
    }
    protected val userRepo = UserRepository(jdbi)
    protected val email = spyk(EmailService(properties, true, RedisCache(60, valkey)) { }) {
        every { verifyVCode(any(), any()) } answers { Unit }
        every { sendVCode(any()) } answers { Unit }
        every { sendCommentNotification(any(), any(), any(), any(), any(), any(), any()) } answers { Unit }
    }
    protected val localCaches = LocalCaches()
    protected val users = UserService(userRepo, email, jwt, localCaches)
    protected val moderation = UserModerationService(UserModerationRepository(jdbi), localCaches, RedisCache(60, valkey))
    protected val sets = CopilotSetService(CopilotSetRepository(jdbi), RedisCache(60, valkey), users, Runnable::run)
    private val ratings = RatingService(RatingRepository(jdbi))
    protected val messages = SiteMessageService(SiteMessageRepository(jdbi), userRepo)
    protected val follows = UserFollowService(userRepo)
    protected val comments =
        CommentsAreaService(CommentsAreaRepository(jdbi), ratings, repo, users, email, mockk(relaxed = true), localCaches)
    protected val service = CopilotService(
        repo, ratings, httpJson, levels, RedisCache(60, valkey),
        users, localCaches, CommentsAreaRepository(jdbi), properties,
        mockk(relaxed = true) { every { json } returns httpJson }, mockk(relaxed = true), Runnable::run,
    )

    protected data class Response(val status: Int, val body: String, val etag: String?, val cacheControl: String?) {
        fun check(http: Int = 200, code: Int = 200): JsonObject {
            assertEquals(http, status, body)
            val result = Json.parseToJsonElement(body).jsonObject
            assertEquals(JsonPrimitive(code), result["status_code"], body)
            if (code == 200) {
                assertEquals(setOf("status_code", "data"), result.keys)
            } else {
                assertEquals(setOf("status_code", "message"), result.keys)
            }
            return result
        }

        fun ids() = check().getValue("data").jsonObject.getValue("data").jsonArray.map { it.jsonObject.getValue("id").jsonPrimitive.long }
    }

    protected fun interface Http {
        suspend fun send(path: String, token: String?, body: String?, etag: String?): Response
    }

    protected abstract fun routes(test: suspend Http.() -> Unit)
    private suspend fun Http.query(params: String, token: String? = null, etag: String? = null) =
        send("/copilot/query?$params", token, null, etag)
    private suspend fun Http.upload(body: String, token: String?) = send("/copilot/upload", token, body, null)
    private fun token(id: Long, status: Int = 1): String {
        if (!userRepo.existsById(id)) {
            userRepo.insertEntity(
                UserEntity(userId = id, email = "fixture$id@example.org", activated = true, pwdUpdateTime = java.time.Instant.EPOCH),
            )
        }
        // Legacy numeric claims are intentionally accepted for activated accounts, but
        // carry no authority over the current account role.
        if (status == 0) return jwt.issueAuthToken("99999", null, listOf("0")).value
        return jwt.issueAuthToken(id.toString(), null, (0..status).map(Int::toString)).value
    }

    @Test
    fun routingErrorsDoNotInvalidateTokens() = routes {
        send("/missing", null, null, null).check(404, 404)
        send("/missing", token(7), null, null).check(404, 404)
        send("/copilot/upload", null, null, null).check(405, 405)
        send("/copilot/query", null, "{}", null).check(405, 405)
    }

    @Test
    fun userRegistrationLoginRefreshAndProfile() = routes {
        val account = """"email":"test@example.org","password":"八个字符的密码！""""
        val body = """{$account,"user_name":"test_user","registration_token":"ABC123"}"""
        val id = send("/user/register", null, body, null).check().getValue("data").jsonObject.getValue("id").jsonPrimitive.content
        verify(exactly = 1) { email.verifyVCode("test@example.org", "ABC123") }
        assertEquals("test_user", userRepo.findById(id.toLong())?.userName)
        val login = send("/user/login", "invalid", "{$account}", null)
        assertEquals(200, login.status)
        val result = Json.parseToJsonElement(login.body).jsonObject
        assertEquals(JsonPrimitive("登陆成功"), result["message"])
        val session = result.getValue("data").jsonObject
        val auth = session.getValue("token").jsonPrimitive.content
        val refresh = session.getValue("refresh_token").jsonPrimitive.content
        val update = """{"user_name":"another_name"}"""
        send("/user/update/info", auth, update, null).check()
        val me = send("/user/me", auth, null, null).check().getValue("data").jsonObject
        assertEquals(JsonPrimitive("another_name"), me["user_name"])
        val info = send("/user/info?userId=$id", auth, null, null).check().getValue("data").jsonObject
        assertEquals(JsonPrimitive("SELF"), info["relation"])
        val batch = send("/user/batch?ids=$id,999,$id", auth, null, null).check()
        assertEquals(listOf(info, info), batch.getValue("data").jsonArray.toList())
        assertEquals(1, send("/user/search?userName=another", null, null, null).check().getValue("data").jsonArray.size)
        val renewed = send("/user/refresh", auth, """{"refresh_token":"$refresh"}""", null).check()
        assertEquals(JsonPrimitive(refresh), renewed.getValue("data").jsonObject["refresh_token"])
        send("/user/me", refresh, null, null).check(401, 401)
        send("/user/sendRegistrationToken", null, """{"email":"test@example.org"}""", null).check(code = 10004)
        send("/user/password/reset_request", auth, """{"email":"test@example.org"}""", null).check()
        verify { email.sendVCode("test@example.org") }
        send(
            "/user/password/reset",
            null,
            """{"email":"test@example.org","active_code":"ABC123","password":"next-password"}""",
            null,
        ).check()
        send("/user/refresh", null, """{"refresh_token":"$refresh"}""", null).check(code = 401)
        send("/user/login", null, "{$account}", null).check(code = 401)
        send("/user/update/password", auth, """{"original_password":"bad","new_password":"12345678"}""", null).check(code = 400)
    }

    @Test
    fun userGuardsBeforeBindingAndVerification() = routes {
        for (path in listOf("login", "register", "sendRegistrationToken")) {
            send("/user/$path", token(7), "broken", null).check(403, 403)
        }
        send("/user/update/info", null, "broken", null).check(401, 401)
        send("/user/batch?ids=1", null, null, null).check(401, 401)
        send("/user/me", jwt.issueAuthToken("99999", null, listOf("1")).value, null, null).check(403, 403)
        send("/user/info", null, null, null).check(code = 400)
        send("/user/info?userId=a", null, null, null).check(code = 400)
        send("/user/info?userId=99999", null, null, null).check(code = 404)
        send("/user/search?userName=abc&size=51", null, null, null).check(code = 400)
        send("/user/batch?ids=1,", token(7), null, null).check(code = 400)
        val ids = (1..51).joinToString(",")
        send("/user/batch?ids=$ids", token(7), null, null).check(code = 400)
        val body = """{"user_name":"test_user","email":"test@example.org","password":"${"测".repeat(25)}","registration_token":"ABC123"}"""
        val failure = send("/user/register", null, body, null).check(code = 400)
        assertEquals(JsonPrimitive("password cannot be more than 72 bytes"), failure["message"])
        verify(exactly = 0) { email.verifyVCode(any(), any()) }
        assertEquals(1L, userRepo.count())
        val invalid = send("/user/refresh", null, """{"refresh_token":"invalid"}""", null)
        assertEquals(200, invalid.status)
        assertEquals("""{"status_code":401}""", invalid.body)
    }

    @Test
    fun administratorBanBlocksExistingTokensAndContentAndRestoresOnlyAffectedRows() = routes {
        val author = token(7)
        val other = token(8)
        val fakeAdmin = jwt.issueAuthToken("8", null, listOf("ADMIN")).value
        val admin = userRepo.insertEntity(
            UserEntity(
                userId = 9,
                email = "admin@example.org",
                activated = true,
                role = UserRole.ADMIN,
                pwdUpdateTime = java.time.Instant.EPOCH,
            ),
        )
        val adminToken = jwt.issueAuthToken(admin.userId.toString(), null, listOf("1")).value
        val refresh = jwt.issueRefreshToken("7", null).value
        val job = repo.insertEntity(CopilotEntity(uploaderId = 7, content = "{}")).copilotId
        val old = repo.insertEntity(CopilotEntity(uploaderId = 7, content = "{}", delete = true)).copilotId
        val unrelated = repo.insertEntity(CopilotEntity(uploaderId = 8, content = "{}")).copilotId
        val set = send("/set/create", author, """{"name":"test","copilot_ids":[$job],"status":"PUBLIC"}""", null).check().getValue("data")
        val oldSet = send("/set/create", author, """{"name":"old","copilot_ids":[$old],"status":"PUBLIC"}""", null).check().getValue("data")
        send("/set/delete", author, """{"id":$oldSet}""", null).check()
        send("/copilot/get/$job", null, null, null).check()
        query("orderBy=hot").check()
        val path = "/admin/users/7/ban"
        val reason = """{"reason":"spam"}"""
        send(path, fakeAdmin, reason, null).check(403, 403)
        send(path, other, reason, null).check(403, 403)
        send("/admin/users/9/ban", adminToken, reason, null).check(code = 403)
        val banned = send(path, adminToken, reason, null).check().getValue("data").jsonObject
        assertEquals(JsonPrimitive(1), banned["copilots"])
        assertEquals(JsonPrimitive(1), banned["sets"])
        assertEquals(true, userRepo.findById(7)!!.activated)
        assertNotNull(userRepo.findById(7)!!.banId)
        send("/user/me", author, null, null).check(403, 403)
        send("/user/refresh", null, """{"refresh_token":"$refresh"}""", null).check(code = 10003)
        send("/set/create", author, """{"name":"blocked","copilot_ids":[],"status":"PUBLIC"}""", null).check(403, 403)
        send("/copilot/get/$job", null, null, null).check(code = 404)
        send("/set/get?id=$set", null, null, null).check(code = 400)
        send("/set/get?id=$oldSet", null, null, null).check(code = 400)
        assertEquals(listOf(unrelated), query("orderBy=hot").ids())
        assertEquals(emptyList(), send("/set/query", null, "{}", null).ids())

        send("/admin/users/7/unban", adminToken, "{}", null).check()
        assertEquals(null, userRepo.findById(7)!!.banId)
        assertEquals(false, repo.findById(job)!!.delete)
        assertEquals(null, repo.findById(job)!!.deleteTime)
        assertEquals(true, repo.findById(old)!!.delete)
        send("/set/get?id=$set", null, null, null).check()
        send("/set/get?id=$oldSet", null, null, null).check()
        assertEquals(listOf(set.toString().toLong()), send("/set/query", author, """{"creator_id":"me"}""", null).ids())
        val audit = jdbi.withHandle<Int, Exception> { h ->
            h.createQuery("SELECT count(*) FROM user_ban_item").mapTo(Int::class.java).one()
        }
        assertEquals(2, audit)
    }

    @Test
    fun versionUsesBuildMetadataAndBeijingTime() = routes {
        val response = send("/version", null, null, null)
        assertEquals("no-store", response.cacheControl)
        val data = response.check().getValue("data").jsonObject
        assertEquals(JsonPrimitive(properties.info.title), data["title"])
        assertEquals(JsonPrimitive(properties.info.description), data["description"])
        assertEquals(JsonPrimitive(version), data["version"])
        assertEquals(
            Json.parseToJsonElement(
                """{"branch":"test","commit_id":"abc1234def","short_commit_id":"abc1234","commit_time":"2025-01-02T02:00:00"}""",
            ),
            data["git"],
        )
    }

    @Test
    fun querySeparatesPrivateAndFollowingResultsByPrincipal() = routes {
        for (id in 7L..8L) {
            repo.save(CopilotEntity(uploaderId = id, content = "{}"))
            repo.save(CopilotEntity(uploaderId = id, content = "{}", status = CopilotSetStatus.PRIVATE))
        }
        insertFollow(7, 8)
        val mine = "uploaderId=me&status=PRIVATE"
        assertEquals(listOf(3L, 1L), query(mine, "broken").ids())
        assertEquals(listOf(3L, 1L), query(mine, expiredToken).ids())
        assertEquals(listOf(1L), query("uploader_id=7&status=PRIVATE", token(8)).ids())
        assertEquals(listOf(3L), query("onlyFollowing=true", token(7)).ids())
        assertEquals(listOf(3L, 1L), query("only_following=true", token(7)).ids())
        coroutineScope {
            listOf(7L, 8L).map { id -> async { query(mine, token(id)).ids() } }.awaitAll().let {
                assertEquals(listOf(listOf(2L), listOf(4L)), it)
            }
        }
    }

    @Test
    fun queryBindsAliasesListsAndDefaultsBeforeCaching() = routes {
        repeat(4) { repo.save(CopilotEntity(stageName = "s$it", content = "{}", hotScore = -it.toDouble())) }
        assertEquals(listOf(1L, 3L), query("copilot_ids=1,3&desc=0").ids())
        assertEquals(listOf(3L, 1L), query("copilotIds=1&copilotIds=3&copilot_ids=2").ids())
        assertEquals(listOf(2L), query("levelKeyword=match&level_keyword=other").ids())
        assertEquals(listOf(2L), query("level_keyword=match").ids())
        val first = query("order_by=hot&limit=1")
        assertEquals(listOf(1L), first.ids())
        val key = "home:hot:${CopilotQueriesRequest(limit = 1, orderBy = "hot").hashCode()}"
        assertTrue(key in cache)
        assertEquals("private, max-age=3, must-revalidate", first.cacheControl)
        val tag = assertNotNull(first.etag)
        assertTrue(tag.startsWith("W/\""))
        repo.save(CopilotEntity(content = "{}", hotScore = 5.0))
        val cached = query("order_by=id&orderBy=hot&limit=1", etag = tag)
        assertEquals(304, cached.status)
        assertEquals("", cached.body)
        assertEquals(tag, cached.etag)
        assertEquals(listOf(3L), query("order_by=hot&limit=1&page=4").ids())
        verify(exactly = 2) { valkey.get(any<String>()) }
    }

    @Test
    fun queryIncludesTheLastIdOfAFrontendBatchOrFullSet() = routes {
        repo.save(CopilotEntity(content = "{}"))
        val batch = (100 downTo 1).joinToString("&") { "copilotIds=$it" }
        val fullSet = (1000 downTo 1).joinToString(",")
        assertEquals(listOf(1L), query("page=1&limit=100&desc=true&$batch").ids())
        assertEquals(listOf(1L), query("page=1&limit=50&copilotIds=$fullSet").ids())
    }

    @Test
    fun invalidQueryIsNotAServerError() = routes {
        for (params in listOf(
            "limit=",
            "limit=0x2",
            "copilotIds=",
            "copilotIds=1,",
            "page=bad",
            "type=prts",
            "status=bad",
            "desc=bad",
            "copilotIds=1&copilotIds=bad",
        )) {
            val response = query(params)
            val error = response.check(200, 400)
            assertContains(error.getValue("message").jsonPrimitive.content, "参数校验错误:")
            assertEquals("no-store", response.cacheControl)
            assertEquals(null, response.etag)
        }
    }

    @Test
    fun serializationErrorsAreNotCached() = routes {
        repo.save(CopilotEntity(content = "{}", hotScore = Double.NaN))
        val response = query("copilotIds=1")
        response.check(code = 500)
        assertEquals("no-store", response.cacheControl)
        assertEquals(null, response.etag)
    }

    @Test
    fun failedQueriesCannotBeReusedByConditionalRequests() = routes {
        every { levels.queryLevelInfosByKeyword("fail") } throws IllegalStateException()
        every { levels.arkLevelInfos } throws IllegalStateException()
        every { v2.snapshot(any()) } throws IllegalStateException()
        for (path in listOf("/copilot/query?levelKeyword=fail", "/arknights/level", "/arknights/level/v2", "/arknights/level/v2/version")) {
            val response = send(path, null, null, "W/\"$full\"")
            response.check(code = 500)
            assertEquals("no-store", response.cacheControl)
            assertEquals(null, response.etag)
        }
    }

    private val common = """"stage_name":"1-7","doc":{"title":"test","details":"test"}"""
    private val prts = """{$common,"minimum_required":"v6.0.0","opers":[{"name":"能天使"}]}"""
    private val video = """{$common,"video_url":"https://www.bilibili.com/video/test"}"""

    @Test
    fun uploadChecksAuthorityBeforeParsingAndNeverWritesRejectedRequests() = routes {
        for (bad in listOf(null, "bad", expiredToken, jwt.issueRefreshToken("7", null).value)) {
            val error = upload("{", bad).check(401, 401)
            assertEquals(JsonPrimitive("请先登录"), error["message"])
        }
        assertEquals(JsonPrimitive("权限不足"), upload("{", token(7, 0)).check(403, 403)["message"])
        assertEquals(JsonPrimitive("请求体格式错误"), upload("{", token(7)).check(200, 400)["message"])
        // 空内容同时违反 NotBlank 和 JSON Schema，校验器不保证顺序。
        val missing = upload("{}", token(7)).check(200, 400)
        assertContains(
            setOf("参数校验错误: 作业内容必填", "参数校验错误: unknown found, object expected"),
            missing.getValue("message").jsonPrimitive.content,
        )
        val malformed = upload("""{"content":"{\n!"}""", token(7)).check(200, 400)
        assertContains(malformed.getValue("message").jsonPrimitive.content, Regex("第 2 行 第 [0-9]+ 列"))
        upload(
            buildJsonObject {
                put("type", "VIDEO")
                put("content", prts)
            }.toString(),
            token(7),
        ).check(200, 400)
        upload(buildJsonObject { put("content", video) }.toString(), token(7)).check(200, 400)
        assertEquals(0L, repo.countNotDeleted())
        assertTrue(operators().isEmpty())
    }

    @Test
    fun uploadPersistsBothTypesAndOperatorsWithGeneratedIds() = routes {
        for ((i, type) in listOf(null, JsonNull, JsonPrimitive("VIDEO")).withIndex()) {
            val body = buildJsonObject {
                if (type != null) put("type", type)
                put("content", if (i == 2) video else prts)
                put("unknown", true)
            }
            val id = upload(body.toString(), token(7, 2)).check().getValue("data").jsonPrimitive.long
            assertEquals(i + 1L, id)
            val row = assertNotNull(repo.findById(id))
            assertEquals(7L, row.uploaderId)
            assertEquals(if (i == 2) CopilotType.VIDEO else CopilotType.PRTS, row.type)
        }
        assertEquals(listOf(1L, 2L), operators())
    }

    @Test
    fun copilotWritesRequireAuthorityAndOwnership() = routes {
        val owner = token(7)
        val other = token(8)
        val edit = buildJsonObject {
            put("id", 1)
            put("content", prts)
        }.toString()
        for (path in listOf("update", "delete")) {
            send("/copilot/$path", token(7, 0), "bad", null).check(403, 403)
        }
        send("/copilot/ban?copilotId=1&status=DISABLED", null, null, null).check(code = 401)
        send("/copilot/status?id=1&status=0", null, null, null).check(401, 401)
        send("/copilot/get/1", null, null, null).check(code = 404)
        repo.save(CopilotEntity(uploaderId = 7, content = "{}"))
        send("/copilot/update", other, edit, null).check(code = 400)
        assertTrue(operators().isEmpty())
        send("/copilot/update", owner, edit, null).check()
        assertEquals(listOf(1L), operators())
        send("/copilot/get/1", null, null, null).check()
        send("/copilot/ban?copilotId=1&status=DISABLED", owner, null, null).check()
        send("/copilot/status?id=1&status=1", owner, null, null).check()
        val row = assertNotNull(repo.findById(1))
        assertTrue(row.notification)
        assertEquals("DISABLED", row.commentStatus.name)
        send("/copilot/rating", null, """{"id":1,"rating":"bad"}""", null).check(code = 400)
        for (who in listOf(null, null, other)) send("/copilot/rating", who, """{"id":1,"rating":"Like"}""", null).check()
        assertEquals(2L, repo.findById(1)?.likeCount)
        send("/copilot/delete", other, """{"id":1}""", null).check(code = 400)
        assertEquals(1L, repo.countNotDeleted())
        send("/copilot/delete", owner, """{"id":1}""", null).check()
        assertEquals(0L, repo.countNotDeleted())
    }

    @Test
    fun setVisibilityAndOwnedWrites() = routes {
        val owner = token(7)
        val body = """{"name":"set","copilot_ids":[4,2],"status":"PRIVATE"}"""
        send("/set/create", null, body, null).check(401, 401)
        val id = send("/set/create", owner, body, null).check().getValue("data")
        val change = """{"id":$id,"copilot_ids":[2,3]}"""
        assertEquals(emptyList(), send("/set/query", null, "{}", null).ids())
        assertEquals(listOf(1L), send("/set/query", owner, """{"creator_id":"me"}""", null).ids())
        send("/set/remove", token(8), change, null).check(code = 400)
        send("/set/add", owner, change, null).check()
        val detail = send("/set/get?id=$id", owner, null, null).check().getValue("data").jsonObject
        assertEquals(Json.parseToJsonElement("[4,2,3]"), detail["copilot_ids"])
        send("/set/remove", owner, change, null).check()
        send("/set/update", owner, """{"id":$id,"status":"PUBLIC"}""", null).check()
        assertEquals(listOf(1L), send("/set/query", null, """{"limit":51}""", null).ids())
        send("/set/query", null, """{"limit":0}""", null).check(code = 400)
        val updated = send("/set/get?id=$id", null, null, null).check().getValue("data").jsonObject
        assertEquals(Json.parseToJsonElement("[4]"), updated["copilot_ids"])
        send("/set/delete", owner, """{"id":$id}""", null).check()
        assertEquals(emptyList(), send("/set/query", owner, "{}", null).ids())
    }

    @Test
    fun commentVisibilityAndRoles() = routes {
        repo.save(CopilotEntity(uploaderId = 7, content = "{}"))
        val body = """{"copilot_id":1,"message":"comment"}"""
        val id = """{"comment_id":1}"""
        val author = token(7)
        val reader = token(8)
        send("/comments/add", null, body, null).check(401, 401)
        send("/comments/add", token(8, 0), body, null).check(403, 403)
        send("/comments/add", reader, body, null).check()
        send("/comments/status?id=1&status=false", reader, null, null).check()
        send("/comments/status?id=1&status=true", author, null, null).check(code = 400)
        send("/comments/topping", reader, id, null).check(code = 400)
        send("/comments/topping", author, id, null).check()
        send("/comments/rating", null, """{"comment_id":1,"rating":"Like"}""", null).check()
        send("/comments/query?copilot_id=1", null, null, null).check(code = 400)
        val query = "/comments/query?copilotId=1&limit=51&justSeeId=1"
        val entry = send(query, null, null, null).check().getValue("data").jsonObject.getValue("data").jsonArray.single().jsonObject
        assertEquals(JsonPrimitive(true), entry["topping"])
        assertEquals(JsonPrimitive(1), entry["like"])
        send("/comments/delete", token(9), id, null).check(code = 400)
        send("/comments/delete", author, id, null).check()
        assertEquals(emptyList(), send(query, null, null, null).ids())
    }

    @Test
    fun commentRatingsBelongToTheViewerAndCanBeCleared() = routes {
        repo.save(CopilotEntity(uploaderId = 7, content = "{}"))
        val author = token(7)
        val reader = token(8)
        send("/comments/add", author, """{"copilot_id":1,"message":"main"}""", null).check()
        send("/comments/add", reader, """{"copilot_id":1,"from_comment_id":1,"message":"reply"}""", null).check()

        suspend fun vote(viewer: String?, id: Int, rating: String) {
            send("/comments/rating", viewer, """{"comment_id":$id,"rating":"$rating"}""", null).check()
        }

        suspend fun checkVotes(viewer: String?, main: Int, reply: Int, filter: String = "") {
            val response = send("/comments/query?copilotId=1$filter", viewer, null, null)
            assertEquals("no-store", response.cacheControl)
            val thread = response.check().getValue("data").jsonObject.getValue("data").jsonArray.single().jsonObject
            val child = thread.getValue("sub_comments_infos").jsonArray.single().jsonObject
            assertEquals(JsonPrimitive(main), thread["rating_type"])
            assertEquals(JsonPrimitive(reply), child["rating_type"])
        }

        checkVotes(reader, 0, 0)
        vote(reader, 1, "Like")
        vote(reader, 2, "Dislike")
        vote(author, 1, "Dislike")
        vote(null, 2, "Like")
        checkVotes(reader, 1, 2)
        checkVotes(author, 2, 0, "&justSeeId=1")
        checkVotes(null, 0, 1)
        checkVotes(expiredToken, 0, 1)
        vote(reader, 1, "None")
        vote(reader, 2, "Like")
        checkVotes(reader, 0, 1)
        vote(null, 2, "None")
        checkVotes(null, 0, 0)
        send("/comments/delete", reader, """{"comment_id":2}""", null).check()
        checkVotes(reader, 0, 0)
    }

    @Test
    fun specialFollowNotifiesOnlyRecipientAndReadIsIdempotent() = routes {
        for (id in 7L..8L) {
            userRepo.save(UserEntity(id, "user$id", "$id@example.org", activated = true, pwdUpdateTime = java.time.Instant.EPOCH))
        }
        val fan = token(7)
        val creator = token(8)
        send("/follow/fansList", null, null, null).check(401, 401)
        send("/follow/fansList?size=0", fan, null, null).check(code = 400)
        send("/follow/follow/8", fan, "", null).check()
        send("/follow/special/8?status=1", fan, "", null).check()
        val status = send("/follow/status/8", fan, null, null).check().getValue("data").jsonObject
        assertEquals(JsonPrimitive(true), status["special_follow"])
        assertEquals(listOf(8L), send("/follow/followingList", fan, null, null).ids())
        assertEquals(listOf(7L), send("/follow/fansList", creator, null, null).ids())
        assertEquals(1, messages.notifyCopilotPublished(8, 1, "title"))
        val path = "/message/list?unread_only=true"
        assertEquals(emptyList(), send(path, creator, null, null).ids())
        val message = send(path, fan, null, null).ids().single()
        val count = send("/message/unreadCount", fan, null, null).check().getValue("data").jsonObject
        assertEquals(JsonPrimitive(1), count["unread_count"])
        assertEquals(JsonPrimitive(false), send("/message/read/$message", creator, "", null).check()["data"])
        assertEquals(JsonPrimitive(true), send("/message/read/$message", fan, "", null).check()["data"])
        assertEquals(emptyList(), send(path, fan, null, null).ids())
        assertEquals(JsonPrimitive(0), send("/message/readAll", fan, "", null).check()["data"])
        send("/follow/unfollow/8", fan, "", null).check()
        assertEquals(emptyList(), send("/follow/followingList", fan, null, null).ids())
    }

    @Test
    fun levelsUseCanonicalVersionsDimensionsAndWeakEtags() = routes {
        val path = "/arknights/level"
        val first = send(path, null, null, null)
        first.check()
        assertEquals("private, no-cache", first.cacheControl)
        assertEquals(304, send(path, null, null, assertNotNull(first.etag)).status)
        val versions = send("$path/v2/version", null, null, null)
        assertEquals(LevelCachePolicy.SHORT, versions.cacheControl)
        assertEquals(null, versions.etag)
        assertEquals(Json.parseToJsonElement("""{"full":"$full","lite":"$lite"}"""), versions.check()["data"])
        val current = send("$path/v2?v=$full", null, null, null)
        assertEquals(LevelCachePolicy.IMMUTABLE, current.cacheControl)
        assertEquals("W/\"$full\"", current.etag)
        fun Response.level() = check().getValue("data").jsonObject.getValue("levels").jsonArray.single().jsonObject
        assertTrue("width" !in current.level())
        val canonical = "$path/v2?v=$lite&lite=true&withSize=true"
        val sized = send(canonical, null, null, null)
        assertEquals(JsonPrimitive(3), sized.level()["width"])
        assertEquals(JsonPrimitive(5), sized.level()["height"])
        assertEquals(LevelCachePolicy.IMMUTABLE, sized.cacheControl)
        assertEquals("W/\"$lite\"", sized.etag)
        val hit = send(canonical, null, null, sized.etag)
        assertEquals(304, hit.status)
        assertEquals("", hit.body)
        assertEquals(LevelCachePolicy.IMMUTABLE, hit.cacheControl)
        assertEquals(LevelCachePolicy.SHORT, send("$path/v2?lite=true&v=$lite", null, null, null).cacheControl)
        assertEquals(LevelCachePolicy.SHORT, send("$path/v2?v=$lite", null, null, sized.etag).cacheControl)
    }

    @Test
    fun recommendationsUsePresetsAndNeverCache() = routes {
        val path = "/copilot/recommendations"
        for (invalid in listOf(
            "days=91",
            "scope=bad",
            "coverage=NaN",
            "coverage=0.7",
            "minOperationCount=2",
            "stageId=${"a".repeat(201)}",
        )) {
            send("$path?$invalid", null, null, null).check(code = 400)
        }
        coVerify(exactly = 0) { recommendations.recommend(any()) }
        val result = send(path, null, null, null)
        assertEquals("no-store", result.cacheControl)
        assertEquals(JsonPrimitive(3), result.check().getValue("data").jsonObject["algorithm_version"])
        coVerify { recommendations.recommend(RecommendationQuery()) }
        send("$path?scope=HISTORY&days=0&coverage=0.9", null, null, null).check()
        coVerify { recommendations.recommend(RecommendationQuery(scope = RecommendationScope.HISTORY, days = 0, coverage = 0.9)) }
    }

    @Test
    fun disabledWebhookDoesNotStartBackup() = routes {
        send("/webhook/copilots/sync", null, "", null).check(code = 404)
        send("/webhook/copilots/backup/full", null, "", null).check(code = 404)
        send("/webhook/copilots/backup/status", null, null, null).check(code = 404)
        verify(exactly = 0) { backup.backupCopilots() }
        verify(exactly = 0) { backup.startFullBackup() }
        verify(exactly = 0) { backup.status }
    }

    @Test
    fun fullBackupAndStatusRequireTheWebhookKeyAndShareTheSameTask() {
        webhookKey = "secret"
        routes {
            val full = "/webhook/copilots/backup/full"
            val status = "/webhook/copilots/backup/status"
            for (key in listOf(null, "wrong")) {
                apiKey = key
                send(full, token(7), "", null).check(code = 401)
                send(status, token(7), null, null).check(code = 401)
            }
            verify(exactly = 0) { backup.startFullBackup() }
            verify(exactly = 0) { backup.status }
            apiKey = webhookKey
            every { backup.startFullBackup() } returnsMany listOf(
                CopilotBackupTask.Start.DISABLED,
                CopilotBackupTask.Start.BUSY,
                CopilotBackupTask.Start.ACCEPTED,
            )
            for (expected in listOf(503, 409, 202)) {
                val response = send(full, null, "", null)
                assertEquals(expected, response.status)
                assertEquals("", response.body)
            }
            every { backup.status } returns CopilotBackupTask.BackupStatus(CopilotBackupTask.State.SUCCEEDED, true, preservedOrphans = 352)
            val response = send(status, null, null, null)
            assertEquals("no-store", response.cacheControl)
            val data = response.check().getValue("data").jsonObject
            assertEquals(JsonPrimitive("SUCCEEDED"), data["state"])
            assertEquals(JsonPrimitive(true), data["full"])
            assertEquals(JsonPrimitive(352), data["preserved_orphans"])
        }
    }

    @Test
    fun webhookChecksKeyBeforeScheduling() {
        webhookKey = "test"
        routes {
            val path = "/webhook/copilots/sync"
            apiKey = "wrong"
            send(path, token(7), "", null).check(code = 401)
            verify(exactly = 0) { backup.backupCopilots() }
            apiKey = "test"
            every { backup.backupCopilots() } returnsMany listOf(false, true)
            send(path, null, "", null).check(code = 409)
            val accepted = send(path, null, "", null)
            assertEquals(202, accepted.status)
            assertEquals("", accepted.body)
            for (suffix in listOf("sync", "open-status/sync")) {
                val res = send("/webhook/levels/$suffix", null, "", null)
                assertEquals(200, res.status)
                assertEquals("", res.body)
            }
            verify(exactly = 1) { levelTask.syncArkLevels() }
            verify(exactly = 1) { levelTask.updateOpenStatus() }
        }
    }

    private fun operators() = jdbi.withHandle<List<Long>, Exception> {
        it.createQuery("SELECT copilot_id FROM copilot_operator WHERE name = '能天使' ORDER BY copilot_id").mapTo(Long::class.java).list()
    }
}
