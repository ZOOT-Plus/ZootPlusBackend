package plus.maa.backend.controller

import io.mockk.every
import io.mockk.mockk
import kotlinx.serialization.json.encodeToJsonElement
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.springframework.http.HttpHeaders
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import plus.maa.backend.config.SerializationConfig
import plus.maa.backend.repository.entity.ArkLevelEntity
import plus.maa.backend.service.level.ArkLevelService
import plus.maa.backend.service.level.ArkLevelV2Service
import plus.maa.backend.service.level.LevelCachePolicy
import plus.maa.backend.service.level.LevelSnapshot

class ArkLevelControllerV2Test {
    private val full = "1".repeat(32)
    private val lite = "2".repeat(32)
    private val json = SerializationConfig().kotlinJson()
    private val v1 = mockk<ArkLevelService>()
    private val v2 = mockk<ArkLevelV2Service> {
        every { snapshot(false) } returns LevelSnapshot(full, listOf(ArkLevelEntity(levelId = "a", width = 12, height = 8)))
        every { snapshot(true) } returns LevelSnapshot(lite, listOf(ArkLevelEntity(levelId = "b", width = 9, height = 6)))
    }
    private val request = MockHttpServletRequest("GET", "/arknights/level/v2")
    private val response = MockHttpServletResponse()
    private val controller = ArkLevelController(v1, v2, request, response)

    @Test
    fun canonicalRequestReturnsWeakEtagAndOmitsDimensions() {
        request.queryString = "v=$full"
        val result = controller.getLevelsV2(full, lite = false, withSize = false)
        assertEquals(200, response.status)
        assertEquals(LevelCachePolicy.IMMUTABLE, response.getHeader(HttpHeaders.CACHE_CONTROL))
        assertEquals("W/\"$full\"", response.getHeader(HttpHeaders.ETAG))
        val expected = json.parseToJsonElement(
            """
            {"status_code":200,"data":{"version":"$full","levels":[
              {"level_id":"a","stage_id":"","cat_one":"","cat_two":"","cat_three":"","name":""}
            ]}}
            """,
        )
        assertEquals(expected, json.encodeToJsonElement(result))
    }

    @Test
    fun sizedLiteRequestUsesTheLiteVersionAndIncludesBothDimensions() {
        request.queryString = "v=$lite&lite=true&withSize=true"
        val result = controller.getLevelsV2(lite, lite = true, withSize = true)
        assertEquals(LevelCachePolicy.IMMUTABLE, response.getHeader(HttpHeaders.CACHE_CONTROL))
        assertEquals("W/\"$lite\"", response.getHeader(HttpHeaders.ETAG))
        val expected = json.parseToJsonElement(
            """
            {"status_code":200,"data":{"version":"$lite","levels":[
              {"level_id":"b","stage_id":"","cat_one":"","cat_two":"","cat_three":"","name":"","width":9,"height":6}
            ]}}
            """,
        )
        assertEquals(expected, json.encodeToJsonElement(result))
    }

    @Test
    fun matchingIfNoneMatchReturns304WithHeadersAndNoBody() {
        request.queryString = "v=$full"
        request.addHeader(HttpHeaders.IF_NONE_MATCH, "W/\"$full\"")
        assertNull(controller.getLevelsV2(full, lite = false, withSize = false))
        assertEquals(304, response.status)
        assertEquals("W/\"$full\"", response.getHeader(HttpHeaders.ETAG))
        assertEquals(LevelCachePolicy.IMMUTABLE, response.getHeader(HttpHeaders.CACHE_CONTROL))
    }

    @Test
    fun staleVersionAndEtagReturnCurrentDataWithShortCache() {
        request.queryString = "v=$lite"
        request.addHeader(HttpHeaders.IF_NONE_MATCH, "W/\"$lite\"")
        val result = controller.getLevelsV2(lite, lite = false, withSize = false)
        assertEquals(200, response.status)
        assertEquals(full, result?.data?.version)
        assertEquals(LevelCachePolicy.SHORT, response.getHeader(HttpHeaders.CACHE_CONTROL))
    }

    @Test
    fun versionProbeReturnsBothVariantsWithShortCacheAndNoEtag() {
        val result = controller.getLevelVersions()
        assertEquals(LevelCachePolicy.SHORT, response.getHeader(HttpHeaders.CACHE_CONTROL))
        assertNull(response.getHeader(HttpHeaders.ETAG))
        val expected = json.parseToJsonElement("""{"status_code":200,"data":{"full":"$full","lite":"$lite"}}""")
        assertEquals(expected, json.encodeToJsonElement(result))
    }

    @Test
    fun v1SetsNoVersionedCacheHeaders() {
        every { v1.arkLevelInfos } returns emptyList()
        assertEquals(emptyList<Any>(), controller.getLevels().data)
        assertNull(response.getHeader(HttpHeaders.CACHE_CONTROL))
        assertNull(response.getHeader(HttpHeaders.ETAG))
    }
}
