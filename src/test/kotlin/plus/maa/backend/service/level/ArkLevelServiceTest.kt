package plus.maa.backend.service.level

import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.springframework.context.ApplicationEventPublisher
import org.springframework.data.redis.core.ValueOperations
import org.springframework.http.HttpStatus
import org.springframework.test.util.ReflectionTestUtils
import org.springframework.web.reactive.function.client.ClientResponse
import org.springframework.web.reactive.function.client.WebClient
import plus.maa.backend.common.serialization.defaultJson
import plus.maa.backend.common.utils.converter.ArkLevelEntityConverter
import plus.maa.backend.config.external.MaaCopilotProperties
import plus.maa.backend.repository.GithubRepository
import plus.maa.backend.repository.RedisCache
import plus.maa.backend.repository.TestDbSupport
import plus.maa.backend.repository.entity.ArkLevelEntity
import plus.maa.backend.repository.entity.github.GithubCommit
import plus.maa.backend.repository.entity.github.GithubContent
import plus.maa.backend.repository.entity.github.GithubTree
import plus.maa.backend.repository.entity.github.GithubTrees
import plus.maa.backend.repository.ktorm.ArkLevelRepository
import reactor.core.publisher.Mono
import java.time.LocalDateTime
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class ArkLevelServiceTest : TestDbSupport() {
    private val levels = ArkLevelRepository(jdbi)
    private val github = mockk<GithubRepository>()
    private val events = mockk<ApplicationEventPublisher>(relaxed = true)
    private val stored = mutableMapOf<String, String>()
    private val values = mockk<ValueOperations<String, String>>().also { ops ->
        every { ops[any()] } answers { stored[firstArg()] }
        every { ops.set(any(), any()) } answers { stored[firstArg()] = secondArg() }
    }
    private val cache = RedisCache(60, mockk { every { opsForValue() } returns values })
    private val service = ArkLevelService(
        MaaCopilotProperties(),
        github,
        cache,
        levels,
        defaultJson,
        ArkLevelEntityConverter(),
        events,
    )

    private val files = mutableMapOf(
        "stage_table.json" to """{"stages":{}}""",
        "zone_table.json" to """{"zones":{}}""",
        "activity_table.json" to """{"zoneToActivity":{},"basicInfo":{}}""",
        "climb_tower_table.json" to """{"towers":{}}""",
        "crisis_v2_table.json" to """{"seasonInfoDataMap":{}}""",
        "character_table.json" to "{}",
        "uniequip_table.json" to """{"equipDict":{}}""",
    )

    init {
        val client = WebClient.builder().exchangeFunction { request ->
            val body = files.getValue(request.url().path.substringAfterLast('/'))
            Mono.just(ClientResponse.create(HttpStatus.OK).body(body).build())
        }.build()
        ReflectionTestUtils.setField(service, "webClient", client)
    }

    private fun prepareSync(vararg extra: GithubTree) {
        fun tree(sha: String, path: String, next: String, type: String = "tree") =
            GithubTrees(sha, "", listOf(GithubTree(path, "", type, next, null)))

        every { github.getCommits(any()) } returns listOf(GithubCommit("root"))
        every { github.getTrees(any(), "root") } returns tree("root", "resource", "dir")
        every { github.getTrees(any(), "dir") } returns tree("dir", "Arknights-Tile-Pos", "tiles")
        val tiles = listOf(GithubTree("camp.json", "", "blob", "new-sha", null)) + extra
        every { github.getTrees(any(), "tiles") } returns GithubTrees("tiles", "", tiles)
        files["camp.json"] = """{"levelId":"obt/campaign/level_camp_02","stageId":"camp_02","code":"炎国","name":"龙门外环"}"""
    }

    @Test
    fun testSyncLevel() = runTest {
        prepareSync()
        service.syncLevelData()
        service.syncLevelData()

        assertEquals("new-sha", levels.findByStageId("camp_02")?.sha)
        assertEquals("root", cache.getCache<String>("level:commit"))
        verify(exactly = 1) { github.getTrees(any(), "root") }
    }

    @Test
    fun partialSyncInvalidatesSnapshotsAndRetriesFailedTiles() = runTest {
        prepareSync(GithubTree("retry.json", "", "blob", "retry-sha", null))
        files["retry.json"] = "invalid"
        service.syncLevelData()

        assertEquals("new-sha", levels.findByStageId("camp_02")?.sha)
        verify { events.publishEvent(ArkLevelsSyncedEvent) }
        assertNull(cache.getCache<String>("level:commit"))

        files["retry.json"] = files.getValue("camp.json").replace("camp_02", "camp_03")
        service.syncLevelData()
        assertEquals("retry-sha", levels.findByStageId("camp_03")?.sha)
        assertEquals("root", cache.getCache<String>("level:commit"))
    }

    @Test
    fun cancelledSyncDoesNotAdvanceCommit() = runTest {
        prepareSync()
        every { github.getTrees(any(), "root") } throws CancellationException()
        assertFailsWith<CancellationException> { service.syncLevelData() }
        assertNull(cache.getCache<String>("level:commit"))
    }

    @Test
    fun testUpdateActivitiesOpenStatus() = runTest {
        levels.insertEntity(ArkLevelEntity(stageId = "act5d0_01", catOne = ArkLevelType.ACTIVITIES.display, isOpen = false))
        every { github.getContents(any(), "resource") } returns listOf(
            GithubContent("stages.json", "resource/stages.json", "sha", 42, "file", "https://example.org/stages.json", "", ""),
        )
        files["stages.json"] = """[{"code":"CB-EX8","stageId":"act5d0_ex08"}]"""

        service.updateActivitiesOpenStatus()

        assertEquals(true, levels.findByStageId("act5d0_01")?.isOpen)
    }

    @Test
    fun testUpdateCrisisV2OpenStatus() = runTest {
        levels.insertEntity(ArkLevelEntity(stageId = "crisis_v2_1_01", catOne = ArkLevelType.RUNE.display, isOpen = true))
        files["crisis_v2_table.json"] = """
            {"seasonInfoDataMap":{"season_crisis_v2_1_01":{"seasonId":"season_crisis_v2_1_01","name":"test","startTs":0,"endTs":86400}}}
        """.trimIndent()

        service.updateCrisisV2OpenStatus()

        val level = levels.findByStageId("crisis_v2_1_01")
        assertEquals(false, level?.isOpen)
        assertEquals(LocalDateTime.of(1970, 1, 2, 0, 0), level?.closeTime)
    }
}
