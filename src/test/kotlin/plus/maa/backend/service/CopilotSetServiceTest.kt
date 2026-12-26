package plus.maa.backend.service

import io.mockk.mockk
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import plus.maa.backend.common.MaaResultException
import plus.maa.backend.common.MaaStatusCode
import plus.maa.backend.controller.request.copilotset.CopilotSetModCopilotsReq
import plus.maa.backend.controller.request.copilotset.CopilotSetQuery
import plus.maa.backend.controller.request.copilotset.CopilotSetUpdateReq
import plus.maa.backend.repository.CopilotSetRepository
import plus.maa.backend.repository.TestDbSupport
import plus.maa.backend.repository.entity.CopilotSetEntity
import java.time.LocalDateTime
import java.util.concurrent.Callable
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit.SECONDS
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class CopilotSetServiceTest : TestDbSupport() {
    private val now = LocalDateTime.of(2025, 1, 1, 12, 0)
    private val set = CopilotSetEntity(id = 1, creatorId = 7, createTime = now, updateTime = now, copilotIds = listOf(2, 1))
    private val repository = CopilotSetRepository(jdbi)
    private val service = CopilotSetService(repository, mockk(), mockk(), Runnable::run)

    @BeforeEach
    fun insertSet() {
        repository.save(set)
    }

    @Test
    fun onlyTheCreatorCanChangeOrDeleteASet() {
        val edit = assertFailsWith<MaaResultException> {
            service.addCopilotIds(CopilotSetModCopilotsReq(1, mutableListOf(3)), 8)
        }
        val delete = assertFailsWith<MaaResultException> { service.delete(1, 8) }
        assertEquals(MaaStatusCode.COPILOT_SET_DENIED, edit.status)
        assertEquals("您不是该作业集的创建者，无权修改该作业集", edit.message)
        assertEquals(MaaStatusCode.COPILOT_SET_DENIED, delete.status)
        assertEquals("您不是该作业集的创建者，无权删除该作业集", delete.message)
        assertEquals(set, repository.findById(1L))
        val missing = assertFailsWith<MaaResultException> { service.delete(2, 7) }
        assertEquals(MaaStatusCode.COPILOT_SET_NOT_FOUND, missing.status)
    }

    @Test
    fun limitAppliesAfterDeduplicationInInsertionOrder() {
        service.addCopilotIds(CopilotSetModCopilotsReq(1, (1L..1000L).toMutableList()), 7)
        val ids = repository.findById(1L)!!.copilotIds
        assertEquals(1000, ids.size)
        assertEquals(listOf(2L, 1L, 3L), ids.take(3))
        val limit = assertFailsWith<MaaResultException> {
            service.addCopilotIds(CopilotSetModCopilotsReq(1, mutableListOf(1001)), 7)
        }
        assertEquals(MaaStatusCode.COPILOT_SET_LIMIT, limit.status)
        service.removeCopilotIds(CopilotSetModCopilotsReq(1, mutableListOf(2, 2)), 7)
        assertEquals(ids.drop(1), repository.findById(1L)!!.copilotIds)
    }

    @Test
    fun concurrentEditsPreserveMembersViewsAndSoftDeletion() {
        val edits = listOf<() -> Unit>(
            { service.addCopilotIds(CopilotSetModCopilotsReq(1, mutableListOf(3)), 7) },
            { service.addCopilotIds(CopilotSetModCopilotsReq(1, mutableListOf(4)), 7) },
            { service.removeCopilotIds(CopilotSetModCopilotsReq(1, mutableListOf(2)), 7) },
            { service.update(CopilotSetUpdateReq(1, "edited", null, null, null), 7) },
            { service.delete(1, 7) },
            { repository.incrViews(1) },
        )
        val start = CyclicBarrier(edits.size)
        Executors.newFixedThreadPool(edits.size).use { pool ->
            val tasks = edits.map { edit ->
                Callable {
                    start.await(5, SECONDS)
                    edit()
                }
            }
            pool.invokeAll(tasks).forEach { it.get() }
        }
        val saved = repository.findById(1L)!!
        assertEquals(listOf(1L, 3L, 4L), saved.copilotIds.sorted())
        assertEquals("edited", saved.name)
        assertEquals(1L, saved.views)
        assertTrue(saved.delete)
    }

    @Test
    fun nonPositivePageOrLimitIsABusinessError() {
        for (value in listOf(0, Int.MIN_VALUE)) {
            for (query in listOf(CopilotSetQuery(page = value), CopilotSetQuery(limit = value))) {
                val error = assertFailsWith<MaaResultException> { service.query(query, null) }
                assertEquals(400, error.status.code)
            }
        }
    }
}
