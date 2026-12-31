package plus.maa.backend.task

import io.mockk.every
import io.mockk.mockk
import io.mockk.spyk
import io.mockk.verify
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import plus.maa.backend.repository.CopilotRepository
import plus.maa.backend.repository.CopilotSetRepository
import plus.maa.backend.repository.TestDbSupport
import plus.maa.backend.repository.entity.CopilotEntity
import plus.maa.backend.repository.entity.CopilotSetEntity
import plus.maa.backend.service.model.CopilotSetStatus
import java.time.LocalDateTime
import kotlin.math.ln
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class CopilotSetScoreRefreshTaskTest : TestDbSupport() {
    private val sets = CopilotSetRepository(jdbi)
    private val yesterday = LocalDateTime.now().minusDays(1)
    private val collection = CopilotSetEntity(createTime = yesterday, updateTime = yesterday)

    @Test
    fun sharedScoresAreFetchedOncePerPageAndUnchangedScoresAreNotWritten() = runTest {
        val copilots = CopilotRepository(jdbi)
        val hot = copilots.insertEntity(CopilotEntity(hotScore = 84.0, status = CopilotSetStatus.PRIVATE)).copilotId
        val cold = List(20) { copilots.insertEntity(CopilotEntity()).copilotId }
        val deleted = copilots.insertEntity(CopilotEntity(hotScore = 1000.0, delete = true)).copilotId
        val removed = listOf(deleted, Long.MAX_VALUE)
        val mixed = sets.insertEntity(
            collection.copy(
                copilotIds = cold + hot + hot + removed,
                views = 200,
                createTime = yesterday.minusWeeks(1),
                status = CopilotSetStatus.PRIVATE,
            ),
        )
        val shared = sets.insertEntity(collection.copy(copilotIds = listOf(hot)))
        val empty = sets.insertEntity(collection.copy())
        val missing = sets.insertEntity(collection.copy(copilotIds = removed))
        val ignored = sets.insertEntity(collection.copy(copilotIds = listOf(999), delete = true))
        val reads = spyk(copilots)
        val writes = spyk(sets)
        val task = CopilotSetScoreRefreshTask(writes, reads)

        task.refresh()

        fun score(set: CopilotSetEntity) = sets.findById(set.id)!!.hotScore
        // 21 份有效作业的均值是 4，数量加成封顶为 2，浏览量系数与周数均为 2。
        assertEquals(ln(8.0) + 0.008 + 5.0 / ln(3.0), score(mixed), 1e-12)
        val base = 5.0 / ln(2.0)
        assertEquals(ln(8.4) + 0.0084 + base, score(shared), 1e-12)
        assertEquals(base, score(empty))
        assertEquals(base, score(missing))
        assertEquals(0.0, score(ignored))

        val ids = mixed.copilotIds.toSet()
        verify(exactly = 1) { reads.findHotScores(any()) }
        verify { reads.findHotScores(match { it.size == ids.size && it.containsAll(ids) }) }

        task.refresh()
        verify(exactly = 1) { writes.batchUpdateHotScores(any()) }
    }

    @Test
    fun failedLookupSkipsOnlyItsPageAndAnEmptySetNeedsNoLookup() = runTest {
        jdbi.useHandle<Exception> {
            it.execute(
                """
                INSERT INTO copilot_set (id, name, copilot_ids, creator_id, create_time, update_time)
                SELECT i * 3, 'set', '[1]'::jsonb, 1, now(), now() FROM generate_series(1, 1000) AS i
                """.trimIndent(),
            )
        }
        val last = sets.save(collection.copy(id = Long.MAX_VALUE))
        val copilots = mockk<CopilotRepository> {
            every { findHotScores(any()) } throws IllegalStateException("lookup failed")
        }

        CopilotSetScoreRefreshTask(sets, copilots).refresh()

        verify(exactly = 1) { copilots.findHotScores(any()) }
        assertEquals(0.0, sets.findById(3000)!!.hotScore)
        assertEquals(5.0 / ln(2.0), sets.findById(last.id)!!.hotScore)
    }

    @Test
    fun cancellationIsNotHandledAsAPageFailure() = runTest {
        sets.insertEntity(collection.copy(copilotIds = listOf(1)))
        val copilots = mockk<CopilotRepository> {
            every { findHotScores(any()) } throws CancellationException()
        }

        assertFailsWith<CancellationException> { CopilotSetScoreRefreshTask(sets, copilots).refresh() }
    }
}
