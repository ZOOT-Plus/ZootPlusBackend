package plus.maa.backend.controller

import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.springframework.http.HttpHeaders
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import plus.maa.backend.controller.response.MaaResult
import plus.maa.backend.controller.response.copilot.LevelVersions
import plus.maa.backend.repository.entity.ArkLevelEntity
import plus.maa.backend.service.level.ArkLevelService
import plus.maa.backend.service.level.ArkLevelV2Service
import plus.maa.backend.service.level.LevelCachePolicy
import plus.maa.backend.service.level.LevelSnapshot

class ArkLevelControllerV2Test {
    private val v1Service = mockk<ArkLevelService>(relaxed = true)

    private val fullVersion = "11111111111111111111111111111111"
    private val liteVersion = "22222222222222222222222222222222"

    private fun row(levelId: String) = ArkLevelEntity(
        levelId = levelId,
        stageId = "st-1",
        catOne = "活动关卡",
        catTwo = "活动",
        catThree = "C-1",
        name = "关卡",
        width = 1,
        height = 1,
        updatedAt = null,
    )

    private val v2Service = mockk<ArkLevelV2Service> {
        every { snapshot(false) } returns LevelSnapshot(fullVersion, listOf(row("full")))
        every { snapshot(true) } returns LevelSnapshot(liteVersion, listOf(row("lite")))
    }

    /** 必须显式设置 GET，否则 checkNotModified 不写 ETag，条件命中也可能返回 412。 */
    private fun getRequest(rawQuery: String? = null) = MockHttpServletRequest("GET", "/arknights/level/v2").apply {
        queryString = rawQuery
    }

    private var response = MockHttpServletResponse()

    private fun call(
        v: String? = null,
        lite: Boolean = false,
        withSize: Boolean = false,
        rawQuery: String? = null,
        ifNoneMatch: String? = null,
    ): MockHttpServletResponse {
        response = MockHttpServletResponse()
        val request = getRequest(rawQuery).apply {
            ifNoneMatch?.let { addHeader(HttpHeaders.IF_NONE_MATCH, it) }
        }
        ArkLevelController(v1Service, v2Service, request, response).getLevelsV2(v, lite, withSize)
        return response
    }

    private fun callVersion(): Pair<MockHttpServletResponse, MaaResult<LevelVersions>> {
        response = MockHttpServletResponse()
        val result = ArkLevelController(v1Service, v2Service, getRequest(), response).getLevelVersions()
        return response to result
    }

    @Test
    fun canonicalHitGetsImmutableAndWeakEtag() {
        val response = call(v = fullVersion, rawQuery = "v=$fullVersion")

        assertEquals(LevelCachePolicy.IMMUTABLE, response.getHeader(HttpHeaders.CACHE_CONTROL))
        assertEquals("W/\"$fullVersion\"", response.getHeader(HttpHeaders.ETAG))
    }

    @Test
    fun eachVariantGetsItsOwnVersionAndCacheKeyForm() {
        val lite = call(v = liteVersion, lite = true, rawQuery = "v=$liteVersion&lite=true")
        val sized = call(v = fullVersion, withSize = true, rawQuery = "v=$fullVersion&withSize=true")

        assertEquals(LevelCachePolicy.IMMUTABLE, lite.getHeader(HttpHeaders.CACHE_CONTROL))
        assertEquals("W/\"$liteVersion\"", lite.getHeader(HttpHeaders.ETAG))
        assertEquals(LevelCachePolicy.IMMUTABLE, sized.getHeader(HttpHeaders.CACHE_CONTROL))
        assertEquals(
            "W/\"$fullVersion\"",
            sized.getHeader(HttpHeaders.ETAG),
            "withSize 不改变行集合，应与 no-size 共用版本号",
        )
    }

    @Test
    fun nonCanonicalQueryStringsGetShortCacheEvenWhenTheVersionMatches() {
        listOf(
            "lite=$fullVersion" to false,
            "v=$fullVersion&lite=false" to false,
            "v=$fullVersion&lite=1" to true,
            "lite=true&v=$fullVersion" to true,
            "v=$fullVersion&withSize=true&lite=true" to true,
        ).forEach { (query, lite) ->
            val response = call(v = fullVersion, lite = lite, rawQuery = query)
            assertEquals(
                LevelCachePolicy.SHORT,
                response.getHeader(HttpHeaders.CACHE_CONTROL),
                "非规范查询串不应进入 immutable 通道：$query",
            )
        }
    }

    @Test
    fun staleOrMissingVersionGetsShortCache() {
        listOf(
            call(rawQuery = null),
            call(v = "a".repeat(32), rawQuery = "v=${"a".repeat(32)}"),
            call(v = "not-a-md5", rawQuery = "v=not-a-md5"),
        ).forEach { response ->
            assertEquals(
                LevelCachePolicy.SHORT,
                response.getHeader(HttpHeaders.CACHE_CONTROL),
                "版本号缺失/不等/非法时必须是短缓存（自愈路径）",
            )
        }
    }

    @Test
    fun versionProbeReturnsBothVariantsAndShortCacheHeader() {
        val (response, result) = callVersion()

        assertEquals(LevelCachePolicy.SHORT, response.getHeader(HttpHeaders.CACHE_CONTROL), "探测端点只给短缓存")
        assertNull(response.getHeader(HttpHeaders.ETAG), "探测端点无需 ETag")
        val versions = result.data
        assertNotNull(versions)
        assertEquals(fullVersion, versions!!.full)
        assertEquals(liteVersion, versions.lite, "两个变体各自独立版本号")
    }

    @Test
    fun matchingIfNoneMatchYields304WithNoBody() {
        response = MockHttpServletResponse()
        val request = getRequest("v=$fullVersion").apply { addHeader(HttpHeaders.IF_NONE_MATCH, "W/\"$fullVersion\"") }
        val result = ArkLevelController(v1Service, v2Service, request, response).getLevelsV2(fullVersion, false, false)

        assertNull(result, "命中条件请求时不返回响应体")
        assertEquals(304, response.status)
        assertEquals("W/\"$fullVersion\"", response.getHeader(HttpHeaders.ETAG), "304 也应带回 ETag")
        assertEquals(LevelCachePolicy.IMMUTABLE, response.getHeader(HttpHeaders.CACHE_CONTROL), "304 仍带缓存头")
    }

    @Test
    fun staleIfNoneMatchStillReturnsCurrentData() {
        response = MockHttpServletResponse()
        val request = getRequest("v=$fullVersion").apply { addHeader(HttpHeaders.IF_NONE_MATCH, "W/\"${"0".repeat(32)}\"") }
        val result = ArkLevelController(v1Service, v2Service, request, response).getLevelsV2(fullVersion, false, false)

        assertNotNull(result, "旧 ETag 不应命中 304")
        assertEquals(fullVersion, result!!.data?.version)
        assertEquals(200, response.status)
    }

    @Test
    fun conditionalRequestNeverFiresWhenETagIsAbsent() {
        val response = call(v = fullVersion, rawQuery = "v=$fullVersion")

        assertEquals(200, response.status)
        assertEquals("W/\"$fullVersion\"", response.getHeader(HttpHeaders.ETAG))
    }

    @Test
    fun bodyCarriesVersionSoClientCanUpdateWithoutReadingCustomHeaders() {
        // 版本号放在响应体中，避免跨域客户端依赖未暴露的自定义响应头。
        response = MockHttpServletResponse()
        val result = ArkLevelController(v1Service, v2Service, getRequest(), response)
            .getLevelsV2(null, lite = false, withSize = false)!!

        assertEquals(fullVersion, result.data?.version, "响应体应带回版本号")
        assertEquals(200, result.statusCode)
        assertEquals(listOf("full"), result.data?.levels?.map { it.levelId })
    }

    @Test
    fun v1EndpointIsDelegatedToUnchangedServiceAndSetsNoCacheHeaders() {
        every { v1Service.arkLevelInfos } returns emptyList()
        response = MockHttpServletResponse()
        val result = ArkLevelController(v1Service, v2Service, getRequest(), response).getLevels()

        assertEquals(200, result.statusCode)
        assertEquals(emptyList<Any>(), result.data)
        assertNull(response.getHeader(HttpHeaders.CACHE_CONTROL), "v1 端点不应由控制器设置缓存头")
    }
}
