package plus.maa.backend.common.utils.converter

import org.junit.jupiter.api.Test
import plus.maa.backend.controller.response.copilot.ArkLevelInfo
import plus.maa.backend.repository.entity.ArkLevelEntity
import plus.maa.backend.repository.entity.CopilotSetEntity
import java.time.LocalDateTime
import kotlin.test.assertEquals

class ResponseMappingTest {
    @Test
    fun `missing level text becomes empty strings without losing dimensions`() {
        val level = ArkLevelEntity(width = 8, height = 5)
        assertEquals(ArkLevelInfo("", "", "", "", "", "", 8, 5), level.toArkLevelInfo())
    }

    @Test
    fun `list and detail expose creator IDs as decimal strings and retain copilot order`() {
        val now = LocalDateTime.now()
        val set = CopilotSetEntity(creatorId = 42, copilotIds = listOf(3, 1), createTime = now, updateTime = now)
        val list = set.toListRes("Alice")
        val detail = set.toDetailRes("Alice")

        assertEquals("42", list.creatorId)
        assertEquals("42", detail.creatorId)
        assertEquals(set.copilotIds, list.copilotIds)
        assertEquals(set.copilotIds, detail.copilotIds)
    }
}
