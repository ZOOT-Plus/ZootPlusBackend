package plus.maa.backend.service

import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Test
import plus.maa.backend.common.MaaResultException
import plus.maa.backend.common.MaaStatusCode
import plus.maa.backend.controller.request.copilotset.CopilotSetModCopilotsReq
import plus.maa.backend.repository.entity.CopilotSetEntity
import plus.maa.backend.repository.ktorm.CopilotSetRepository
import java.time.LocalDateTime
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class CopilotSetServiceTest {
    private val now = LocalDateTime.now()
    private val set = CopilotSetEntity(id = 1, creatorId = 7, createTime = now, updateTime = now, copilotIds = listOf(2, 1))
    private val repository = mockk<CopilotSetRepository> {
        every { findById(1L) } returns set
        every { updateEntity(any()) } answers { firstArg() }
    }
    private val service = CopilotSetService(repository, mockk(), mockk(), Runnable::run)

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
        verify(exactly = 0) { repository.updateEntity(any()) }
    }

    @Test
    fun limitAppliesAfterDeduplicationInInsertionOrder() {
        service.addCopilotIds(CopilotSetModCopilotsReq(1, (1L..1000L).toMutableList()), 7)
        assertEquals(1000, set.copilotIds.size)
        assertEquals(listOf(2L, 1L, 3L), set.copilotIds.take(3))
        val limit = assertFailsWith<MaaResultException> {
            service.addCopilotIds(CopilotSetModCopilotsReq(1, mutableListOf(1001)), 7)
        }
        assertEquals(MaaStatusCode.COPILOT_SET_LIMIT, limit.status)
        service.removeCopilotIds(CopilotSetModCopilotsReq(1, mutableListOf(2, 2)), 7)
        assertEquals(listOf(1L, 3L), set.copilotIds.take(2))
        verify(exactly = 2) { repository.updateEntity(any()) }
    }
}
