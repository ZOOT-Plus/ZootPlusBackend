package plus.maa.backend.repository

import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import plus.maa.backend.common.Constants.ME
import plus.maa.backend.controller.request.copilotset.CopilotSetQuery
import plus.maa.backend.repository.TestDbSupport
import plus.maa.backend.repository.entity.CopilotSetEntity
import plus.maa.backend.service.CopilotSetService
import plus.maa.backend.service.model.CopilotSetStatus
import java.time.LocalDateTime

class CopilotSetRepositoryTest : TestDbSupport() {
    private val repository = CopilotSetRepository(jdbi)
    private val service by lazy {
        CopilotSetService(
            repository,
            mockk(),
            mockk {
                every { userNames(any()) } returns emptyMap()
            },
            Runnable::run,
        )
    }
    private val time = LocalDateTime.of(2025, 1, 1, 12, 0)
    private val collection = CopilotSetEntity(
        name = "测试作业集",
        description = "活动",
        creatorId = 10,
        createTime = time,
        updateTime = time.plusHours(1),
    )

    @Test
    fun savePreservesExplicitIdsAndUpdatesJsonbInOrder() {
        val explicit = collection.copy(id = 42, status = CopilotSetStatus.PRIVATE, views = 3, hotScore = 1.5)
        repository.save(explicit)
        assertEquals(explicit, repository.findById(42L))
        val generated = repository.save(collection.copy(copilotIds = listOf(3, 1, Long.MAX_VALUE)))
        assertEquals(1L, generated.id)
        assertEquals(generated, repository.findById(generated.id))

        val edited = generated.copy(name = "edited", copilotIds = listOf(2, 1), updateTime = time.plusDays(1))
        repository.save(edited)
        assertEquals(edited, repository.findById(generated.id))
        assertNull(repository.findById(999L))
    }

    @Test
    fun privateSetsAreOnlyVisibleToTheirCreatorAndDeletedSetsAreHidden() {
        val visible = repository.insertEntity(collection.copy())
        val mine = repository.insertEntity(collection.copy(status = CopilotSetStatus.PRIVATE))
        repository.insertEntity(collection.copy(creatorId = 20, status = CopilotSetStatus.PRIVATE))
        repository.insertEntity(collection.copy(delete = true))

        fun ids(query: CopilotSetQuery, user: Long?) = service.query(query, user).data.map { it.id }
        assertEquals(listOf(visible.id), ids(CopilotSetQuery(onlyFollowing = true), null))
        assertEquals(listOf(mine.id, visible.id), ids(CopilotSetQuery(), 10))
        assertEquals(listOf(mine.id, visible.id), ids(CopilotSetQuery(creatorId = ME), 10))
        assertTrue(ids(CopilotSetQuery(creatorId = ME), null).isEmpty())
        assertTrue(ids(CopilotSetQuery(creatorId = "invalid"), 10).isEmpty())
        assertEquals(listOf(visible.id), ids(CopilotSetQuery(creatorId = "10"), 20))
    }

    @Test
    fun followingAndCreatorFiltersCombineWithKeywordAndJsonContainment() {
        val match = repository.insertEntity(collection.copy(name = "关卡1-7", copilotIds = listOf(3, 2, 1)))
        repository.insertEntity(collection.copy(name = "关卡1-7", copilotIds = listOf(2)))
        repository.insertEntity(collection.copy(name = "其他", copilotIds = listOf(1, 2)))
        val other = repository.insertEntity(collection.copy(creatorId = 20, description = "关卡1x7", copilotIds = listOf(1, 2)))
        repository.insertEntity(other.copy(id = 0, creatorId = 30))
        insertFollow(1, 10)
        insertFollow(1, 20, specialFollow = true)

        val query = CopilotSetQuery(onlyFollowing = true, keyword = "1_7", copilotIds = listOf(1, 2, 1))
        val result = service.query(query, 1)
        assertEquals(listOf(other.id, match.id), result.data.map { it.id })
        assertEquals(2L, result.total)
        val byCreator = query.copy(creatorId = "10", keyword = "关%7", limit = 1)
        assertEquals(match.id, service.query(byCreator, 1).data.single().id)
        val pastLast = service.query(byCreator.copy(page = 2), 1)
        assertTrue(pastLast.data.isEmpty())
        assertEquals(1L, pastLast.total)
        assertTrue(service.query(query, 2).data.isEmpty())
        repository.updateEntity(match.copy(copilotIds = emptyList()))
        assertEquals(other.id, service.query(query, 1).data.single().id)
    }

    @Test
    fun pagesOrderByDescendingIdAndStopAtAnExactlyFullLastPage() {
        val ids = List(4) { repository.insertEntity(collection.copy()).id }
        repository.insertEntity(collection.copy(delete = true))
        fun page(number: Int) = service.query(CopilotSetQuery(page = number, limit = 2, copilotIds = emptyList()), null)

        val first = page(1)
        assertEquals(4L, first.total)
        assertEquals(2, first.page)
        assertTrue(first.hasNext)
        assertEquals(ids.reversed().take(2), first.data.map { it.id })
        val last = page(2)
        assertEquals(ids.reversed().takeLast(2), last.data.map { it.id })
        assertFalse(last.hasNext)
        val shortLast = assertSqlCount(1) { service.query(CopilotSetQuery(page = 2, limit = 3), null) }
        assertEquals(ids.first(), shortLast.data.single().id)
        assertEquals(4L, shortLast.total)
        assertEquals(2, shortLast.page)
        assertFalse(shortLast.hasNext)
        val beyond = page(Int.MAX_VALUE)
        assertTrue(beyond.data.isEmpty())
        assertFalse(beyond.hasNext)
        assertEquals(2, beyond.page)
        assertEquals(4L, beyond.total)
    }

    @Test
    fun scoreRefreshUsesAnInclusiveIdCursorAndSkipsDeletedSetsEvenOnWrite() {
        val first = repository.insertEntity(collection.copy(status = CopilotSetStatus.PRIVATE))
        val deleted = repository.insertEntity(collection.copy(delete = true))
        val last = repository.save(collection.copy(id = Long.MAX_VALUE))

        assertEquals(first.id, repository.findScorePage(first.id, 1).single().id)
        assertEquals(last.id, repository.findScorePage(first.id + 1, 1).single().id)
        repository.batchUpdateHotScores(mapOf(first.id to 10.0, deleted.id to 15.0, last.id to 20.0))
        repeat(2) { repository.incrViews(first.id) }
        assertEquals(first.copy(hotScore = 10.0, views = 2), repository.findById(first.id))
        assertEquals(last.copy(hotScore = 20.0), repository.findById(last.id))
        assertEquals(deleted, repository.findById(deleted.id))
    }
}
