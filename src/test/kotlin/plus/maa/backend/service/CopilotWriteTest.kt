package plus.maa.backend.service

import io.mockk.every
import io.mockk.mockk
import io.mockk.spyk
import io.mockk.verify
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import plus.maa.backend.common.MaaResultException
import plus.maa.backend.common.MaaStatusCode
import plus.maa.backend.config.SerializationConfig
import plus.maa.backend.controller.request.copilot.CopilotRatingReq
import plus.maa.backend.controller.request.copilot.PrtsCUDRequest
import plus.maa.backend.repository.entity.CopilotEntity
import plus.maa.backend.repository.entity.Rating
import plus.maa.backend.repository.entity.RatingEntity
import plus.maa.backend.repository.ktorm.CopilotRepository
import plus.maa.backend.service.level.ArkLevelService
import plus.maa.backend.service.model.CommentStatus
import plus.maa.backend.service.model.CopilotSetStatus
import plus.maa.backend.service.model.RatingType
import java.time.LocalDateTime

class CopilotWriteTest {
    private val repository = mockk<CopilotRepository>(relaxed = true)
    private val ratings = spyk(RatingService(mockk()))
    private val levels = mockk<ArkLevelService>(relaxed = true)
    private val row = CopilotEntity(copilotId = 1, uploaderId = 7)
    private val service = CopilotService(
        repository, ratings, SerializationConfig().kotlinJson(), levels, mockk(relaxed = true), mockk(relaxed = true),
        mockk(relaxed = true), mockk(relaxed = true), mockk(), mockk(relaxed = true),
        mockk(relaxed = true),
    )

    init {
        every { levels.findByLevelIdFuzzy(any()) } returns null
        every { repository.findNotDeletedCopilotId(1) } returns row
        every { repository.updateEntity(any()) } answers { firstArg() }
    }

    private val like = RatingEntity(
        type = Rating.KeyType.COPILOT,
        key = "1",
        userId = "7",
        rating = RatingType.LIKE,
        rateTime = LocalDateTime.now(),
    )
    private val request = PrtsCUDRequest(content = """{"stage_name":"s1","minimum_required":"v4.0.0","opers":[],"actions":[]}""", id = 1)

    @Test
    fun repeatedRatingSkipsWritesButStillRejectsDeletedCopilots() {
        every { ratings.rateCopilot(1, "7", RatingType.LIKE) } returns (like to like)
        val rating = CopilotRatingReq(1, "Like")
        service.rates("7", rating)
        every { repository.findNotDeletedCopilotId(1) } returns null
        val error = assertThrows(MaaResultException::class.java) { service.rates("7", rating) }
        assertEquals(MaaStatusCode.COPILOT_NOT_FOUND, error.status)
        verify(exactly = 1) { ratings.rateCopilot(1, "7", RatingType.LIKE) }
        verify(exactly = 0) { repository.updateEntity(any()) }
    }

    @Test
    fun changedRatingPersistsCounts() {
        every { ratings.rateCopilot(1, "7", RatingType.LIKE) } returns (like.copy(rating = RatingType.NONE) to like)
        service.rates("7", CopilotRatingReq(1, "Like"))
        assertEquals(1L, row.likeCount)
        verify(exactly = 1) { repository.updateEntity(row) }
    }

    @Test
    fun `notification and comment switches persist their changes`() {
        service.notificationStatus(7, 1, true)
        service.commentStatus(7, 1, CommentStatus.DISABLED)
        assertEquals(true, row.notification)
        assertEquals(CommentStatus.DISABLED, row.commentStatus)
        verify(exactly = 2) { repository.updateEntity(row) }
    }

    @Test
    fun `uploads and public edits persist their changes`() {
        every { repository.insertEntity(any()) } answers {
            firstArg<CopilotEntity>().apply { copilotId = 2 }
        }
        assertEquals(2L, service.upload(7, request))
        service.update(7, request)
        assertEquals("s1", row.stageName)
        assertEquals(request.content, row.content)
        verify(exactly = 1) { repository.updateEntity(row) }
    }

    @Test
    fun `restricting public operation visibility persists the private status`() {
        service.update(7, request.copy(status = CopilotSetStatus.PRIVATE))
        verify(exactly = 1) { repository.updateEntity(row) }
        assertEquals(CopilotSetStatus.PRIVATE, row.status)
    }

    @Test
    fun `deleting a public automatic operation persists the deletion`() {
        service.delete(7, 1)
        verify(exactly = 1) { repository.updateEntity(row) }
        assertEquals(true, row.delete)
    }
}
