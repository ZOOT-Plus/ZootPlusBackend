package plus.maa.backend.service.level

import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.spyk
import io.mockk.verify
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import plus.maa.backend.common.utils.converter.ArkLevelEntityConverter
import plus.maa.backend.config.external.MaaCopilotProperties
import plus.maa.backend.repository.ArkLevelRepository
import plus.maa.backend.repository.CopilotRepository
import plus.maa.backend.repository.RecommendationSnapshotRepository
import plus.maa.backend.repository.TestDbSupport
import plus.maa.backend.repository.entity.ArkLevelEntity
import plus.maa.backend.repository.entity.CopilotEntity
import plus.maa.backend.repository.entity.gamedata.ArkCharacter
import plus.maa.backend.service.recommendation.OperatorRecommendationService
import plus.maa.backend.service.recommendation.RecommendationQuery
import java.time.LocalDateTime
import kotlin.test.assertFailsWith

class ArkLevelOpenStatusTest : TestDbSupport() {
    private val levels = ArkLevelRepository(jdbi)
    private val copilot = CopilotRepository(jdbi)
    private val v2 = mockk<ArkLevelV2Service>(relaxed = true)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val recommendations = OperatorRecommendationService(
        copilot,
        levels,
        mockk<ArkLevelService> {
            coEvery { gameData() } returns ArkGameDataHolder(
                emptyMap(),
                emptyMap(),
                emptyMap(),
                mapOf("angel" to ArkCharacter("能天使", "SNIPER", 5).apply { id = "char_103_angel" }),
                emptyMap(),
                emptyMap(),
            )
        },
        RecommendationSnapshotRepository(jdbi),
        scope,
        Dispatchers.IO,
    )

    @AfterEach
    fun stop() = scope.cancel()

    private fun service(repository: ArkLevelRepository = levels) = ArkLevelService(
        properties = MaaCopilotProperties(),
        githubRepo = mockk(),
        redisCache = mockk(),
        arkLevelRepo = repository,
        arkLevelEntityConverter = ArkLevelEntityConverter(),
        blockingIo = Dispatchers.IO,
        onLevelsSynced = v2::onArkLevelsChanged,
    )

    private suspend fun refreshRecommendations() {
        jdbi.useHandle<Exception> {
            it.execute("UPDATE recommendation_snapshot SET generated_at = generated_at - INTERVAL '1 day'")
        }
        recommendations.rebuild().await()
    }

    @Test
    fun `activity and crisis status changes wait for the daily snapshot refresh`() = runTest {
        val service = service()
        listOf(ArkLevelType.ACTIVITIES to "activities", ArkLevelType.RUNE to "rune").forEachIndexed { index, (type, path) ->
            val stageId = "s$index"
            levels.insertEntity(ArkLevelEntity(stageId = stageId, levelId = "$path/$stageId", catOne = type.display, isOpen = false))
            copilot.insertEntity(
                CopilotEntity(
                    stageName = stageId,
                    firstUploadTime = LocalDateTime.now().minusDays(10),
                    likeCount = 90,
                    dislikeCount = 10,
                    content = """{"stage_name":"$stageId","opers":[{"name":"能天使","skill":3}]}""",
                ),
            )
            refreshRecommendations()
            val query = RecommendationQuery(stageId = stageId)
            val closed = recommendations.recommend(query)
            assertTrue(closed.recommendations.isEmpty())
            service.updateLevelsOfTypeInBatch(type) { it.isOpen = true }
            assertSame(closed, recommendations.recommend(query))
            refreshRecommendations()
            val open = recommendations.recommend(query)
            assertEquals(1, open.recommendations.size)
            service.updateLevelsOfTypeInBatch(type) { it.isOpen = false }
            assertSame(open, recommendations.recommend(query))
            refreshRecommendations()
            assertTrue(recommendations.recommend(query).recommendations.isEmpty())
        }
        verify(exactly = 0) { v2.onArkLevelsChanged() }
    }

    @Test
    fun `unchanged pages preserve concurrent edits and do not hide later close time changes`() = runTest {
        val type = ArkLevelType.ACTIVITIES
        val closedAt = LocalDateTime.of(2025, 1, 1, 0, 0)
        val first = levels.insertEntity(ArkLevelEntity(catOne = type.display, isOpen = false, closeTime = closedAt))
        val second = levels.insertEntity(ArkLevelEntity(catOne = type.display, isOpen = false))

        service().updateLevelsOfTypeInBatch(type, batchSize = 1) { row ->
            if (row.id == first.id) levels.save(first.copy(isOpen = true, closeTime = null))
            row.closeTime = closedAt
        }

        assertTrue(levels.findById(first.id)!!.isOpen!!)
        assertEquals(closedAt, levels.findById(second.id)!!.closeTime)
    }

    @Test
    fun `completed pages remain persisted if a later page fails`() = runTest {
        val first = levels.insertEntity(ArkLevelEntity(catOne = ArkLevelType.ACTIVITIES.display, isOpen = false))
        val second = levels.insertEntity(ArkLevelEntity(catOne = ArkLevelType.ACTIVITIES.display, isOpen = false))
        val repository = spyk(levels)
        every { repository.updateOpenStatus(match { rows -> rows.any { it.id == second.id } }) } throws
            IllegalStateException("write failed")
        assertFailsWith<IllegalStateException> {
            service(repository).updateLevelsOfTypeInBatch(ArkLevelType.ACTIVITIES, batchSize = 1) { it.isOpen = true }
        }
        assertTrue(levels.findById(first.id)!!.isOpen!!)
        assertFalse(levels.findById(second.id)!!.isOpen!!)
        verify(exactly = 0) { v2.onArkLevelsChanged() }
    }
}
