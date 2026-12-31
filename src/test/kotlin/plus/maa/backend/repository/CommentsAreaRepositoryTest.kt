package plus.maa.backend.repository

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import plus.maa.backend.common.PageRequest
import plus.maa.backend.repository.TestDbSupport
import plus.maa.backend.repository.entity.CommentsAreaEntity
import java.time.LocalDateTime

class CommentsAreaRepositoryTest : TestDbSupport() {
    private val repository = CommentsAreaRepository(jdbi)

    private val time = LocalDateTime.of(2025, 1, 1, 12, 0)

    private fun insert(copilotId: Long = 1, parent: Long? = null, deleted: Boolean = false) =
        repository.insertEntity(CommentsAreaEntity(copilotId = copilotId, mainCommentId = parent, delete = deleted, uploadTime = time))

    @Test
    fun savePreservesExplicitIdsAndUpdatesTheSameComment() {
        val comment = CommentsAreaEntity(id = 5, copilotId = 1, uploaderId = 2, message = "hello", uploadTime = time)
        repository.save(comment)
        assertEquals(comment, repository.findById(5L))
        assertEquals(1L, insert().id)

        comment.message = "edited"
        comment.notification = true
        repository.save(comment)
        assertEquals(comment, repository.findById(5L))
        assertEquals(2L, repository.count())
    }

    @Test
    fun repliesIncludeDeletedCommentsAndCanBeFetchedForMultipleThreads() {
        val first = insert()
        val second = insert()
        val reply = insert(parent = first.id)
        val deleted = insert(parent = first.id, deleted = true)
        val other = insert(parent = second.id)

        assertEquals(setOf(reply, deleted), repository.findByMainCommentId(listOf(first.id)).toSet())
        assertEquals(setOf(reply, deleted, other), repository.findByMainCommentId(listOf(first.id, second.id)).toSet())
        assertTrue(repository.findByMainCommentId(emptyList()).isEmpty())
    }

    @Test
    fun softDeleteOnlyChangesDeletionFieldsWithinTheThread() {
        val main = insert()
        val reply = repository.insertEntity(
            CommentsAreaEntity(
                copilotId = 1, mainCommentId = main.id, fromCommentId = main.id, uploaderId = 2, message = "reply",
                uploadTime = time, likeCount = 5, dislikeCount = 1, topping = true, notification = true,
            ),
        )
        val other = insert(parent = insert().id)
        val deletedAt = time.plusDays(1)

        assertEquals(1, repository.softDeleteByMainCommentId(main.id, deletedAt))
        assertEquals(reply.copy(delete = true, deleteTime = deletedAt), repository.findById(reply.id))
        assertEquals(main, repository.findById(main.id))
        assertEquals(other, repository.findById(other.id))
    }

    @Test
    fun commentCountsIncludeRepliesButExcludeDeletedComments() {
        val first = insert()
        insert(parent = first.id)
        insert(deleted = true)
        insert(2)
        insert(2, deleted = true)
        insert(3)

        assertEquals(mapOf(1L to 2L, 2L to 1L), repository.countByCopilotIds(listOf(1, 2, 4)))
        assertTrue(repository.countByCopilotIds(emptyList()).isEmpty())
        assertEquals(1L, repository.countByCopilotId(1, true))
        assertEquals(2L, repository.countByCopilotId(1, false))
    }

    @Test
    fun pagesSeparateMainCommentsFromRepliesAndKeepTheFilteredTotal() {
        val first = insert()
        val reply = insert(parent = first.id)
        val deleted = insert(deleted = true)
        insert(parent = first.id, deleted = true)
        val last = insert()
        insert(2)
        fun page(index: Int = 0, replies: Boolean = false, deleted: Boolean = false) =
            repository.findByCopilotIdAndDeleteAndMainCommentIdExists(1, deleted, replies, PageRequest(index, 1))

        val short = assertSqlCount(1) {
            repository.findByCopilotIdAndDeleteAndMainCommentIdExists(1, false, false, PageRequest(0, 50))
        }
        assertEquals(listOf(first, last), short.items)
        assertEquals(2L, short.total)
        assertEquals(listOf(first), assertSqlCount(2) { page() }.items)
        assertEquals(listOf(last), page(1).items)
        val beyond = page(2)
        assertTrue(beyond.items.isEmpty())
        assertEquals(2L, beyond.total)
        assertEquals(listOf(reply), page(replies = true).items)
        assertEquals(listOf(deleted), page(deleted = true).items)
    }
}
