package plus.maa.backend.repository

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import plus.maa.backend.common.PageRequest
import plus.maa.backend.repository.TestDbSupport
import plus.maa.backend.repository.entity.SiteMessageEntity
import plus.maa.backend.service.model.SiteMessageType
import java.time.LocalDateTime

class SiteMessageRepositoryTest : TestDbSupport() {
    private val repository = SiteMessageRepository(jdbi)

    private val time = LocalDateTime.of(2025, 3, 1, 12, 0, 0, 123_000_000)

    private fun message(receiver: Long) = SiteMessageEntity(
        receiverId = receiver,
        senderId = 1,
        senderName = "作者",
        type = SiteMessageType.COPILOT_PUBLISHED,
        title = "新作业",
        content = "内容",
        createdAt = time,
    )

    @Test
    fun publicationNotifiesOnlySpecialFollowersOfTheAuthor() {
        insertFollow(10, 1, specialFollow = true)
        insertFollow(11, 1, specialFollow = true)
        insertFollow(12, 1)
        insertFollow(20, 99, specialFollow = true)
        assertEquals(2, repository.insertCopilotPublishedNotifications(1, "作者", 7, "新作业", "内容", time))
        assertEquals(0, repository.insertCopilotPublishedNotifications(2, "other", 8, "title", "content", time))

        val rows = repository.findAll().sortedBy { it.receiverId }
        assertEquals(listOf(10L, 11L), rows.map { it.receiverId })
        rows.forEach { assertEquals(message(it.receiverId).copy(id = it.id, copilotId = 7), it) }
    }

    @Test
    fun inboxPagesOrderByTimeThenIdAndCountOnlyMatchingMessages() {
        val first = repository.insertEntity(message(10))
        val newest = repository.insertEntity(message(10).copy(createdAt = time.plusDays(1), readAt = time.plusDays(2)))
        val last = repository.insertEntity(message(10))
        repository.insertEntity(message(20))
        fun page(index: Int, unreadOnly: Boolean = false) = repository.findByReceiverId(10, unreadOnly, PageRequest(index, 2))

        assertEquals(listOf(newest, last), page(0).items)
        assertEquals(listOf(first), assertSqlCount(1) { page(1) }.items)
        val beyond = assertSqlCount(2) { page(2) }
        assertEquals(3L, beyond.total)
        assertTrue(beyond.items.isEmpty())
        val unread = page(0, unreadOnly = true)
        assertEquals(listOf(last, first), unread.items)
        assertEquals(2L, unread.total)
        assertEquals(unread.total, repository.countUnreadByReceiverId(10))
    }

    @Test
    fun onlyReceiverCanMarkReadAndFirstReadTimeIsPreserved() {
        val id = repository.insertEntity(message(10)).id
        assertFalse(repository.markRead(20, id, time))
        assertTrue(repository.markRead(10, id, time))
        assertFalse(repository.markRead(10, id, time.plusHours(1)))
        assertEquals(time, repository.findById(id)!!.readAt)
    }

    @Test
    fun markAllReadOnlyChangesUnreadMessagesOfThisReceiver() {
        val read = repository.insertEntity(message(10).copy(readAt = time))
        val unread = List(2) { repository.insertEntity(message(10)) }
        repository.insertEntity(message(20))
        val later = time.plusDays(1)

        assertEquals(2, repository.markAllRead(10, later))
        assertEquals(0, repository.markAllRead(10, later))
        unread.forEach { assertEquals(later, repository.findById(it.id)!!.readAt) }
        assertEquals(read, repository.findById(read.id))
        assertEquals(1L, repository.countUnreadByReceiverId(20))
    }

    @Test
    fun savePreservesExplicitIdsAndUpdatesExistingMessages() {
        val explicit = message(10).copy(id = 99)
        repository.save(explicit)
        assertEquals(explicit, repository.findById(99L))
        val generated = repository.save(message(20))
        assertEquals(1L, generated.id)
        val edited = generated.copy(title = "edited", readAt = time, copilotId = 42)
        repository.save(edited)
        assertEquals(edited, repository.findById(generated.id))
        assertEquals(2L, repository.count())
    }
}
