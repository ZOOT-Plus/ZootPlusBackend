package plus.maa.backend.repository.ktorm

import org.jdbi.v3.core.Jdbi
import org.jdbi.v3.core.kotlin.mapTo
import org.jdbi.v3.core.kotlin.withHandleUnchecked
import org.jdbi.v3.sqlobject.customizer.AllowUnusedBindings
import org.jdbi.v3.sqlobject.customizer.Bind
import org.jdbi.v3.sqlobject.kotlin.BindKotlin
import org.jdbi.v3.sqlobject.statement.GetGeneratedKeys
import org.jdbi.v3.sqlobject.statement.SqlQuery
import org.jdbi.v3.sqlobject.statement.SqlUpdate
import org.springframework.stereotype.Repository
import plus.maa.backend.common.Page
import plus.maa.backend.common.PageRequest
import plus.maa.backend.repository.entity.CommentsAreaEntity
import java.time.LocalDateTime

interface CommentsAreaDao {
    @SqlUpdate(
        """
        INSERT INTO comments_area (copilot_id, from_comment_id, uploader_id, message, like_count,
                                   dislike_count, upload_time, topping, "delete", delete_time,
                                   main_comment_id, notification)
        VALUES (:copilotId, :fromCommentId, :uploaderId, :message, :likeCount,
                :dislikeCount, :uploadTime, :topping, :delete, :deleteTime,
                :mainCommentId, :notification)
        """,
    )
    @GetGeneratedKeys("id")
    @AllowUnusedBindings
    fun insert(@BindKotlin entity: CommentsAreaEntity): Long

    @SqlUpdate(
        """
        INSERT INTO comments_area (id, copilot_id, from_comment_id, uploader_id, message, like_count,
                                   dislike_count, upload_time, topping, "delete", delete_time,
                                   main_comment_id, notification)
        VALUES (:id, :copilotId, :fromCommentId, :uploaderId, :message, :likeCount,
                :dislikeCount, :uploadTime, :topping, :delete, :deleteTime,
                :mainCommentId, :notification)
        """,
    )
    fun insertWithExplicitId(@BindKotlin entity: CommentsAreaEntity)

    @SqlUpdate(
        """
        UPDATE comments_area SET
            copilot_id = :copilotId,
            from_comment_id = :fromCommentId,
            uploader_id = :uploaderId,
            message = :message,
            like_count = :likeCount,
            dislike_count = :dislikeCount,
            upload_time = :uploadTime,
            topping = :topping,
            "delete" = :delete,
            delete_time = :deleteTime,
            main_comment_id = :mainCommentId,
            notification = :notification
        WHERE id = :id
        """,
    )
    fun update(@BindKotlin entity: CommentsAreaEntity): Int

    @SqlUpdate(
        """
        UPDATE comments_area SET like_count = GREATEST(like_count + :likes, 0),
            dislike_count = GREATEST(dislike_count + :dislikes, 0)
        WHERE id = :id
        """,
    )
    fun adjustRating(@Bind("id") id: Long, @Bind("likes") likes: Long, @Bind("dislikes") dislikes: Long)

    @SqlUpdate("""UPDATE comments_area SET "delete" = TRUE, delete_time = :now WHERE id = :id""")
    fun softDelete(@Bind("id") id: Long, @Bind("now") now: LocalDateTime)

    @SqlUpdate("UPDATE comments_area SET topping = :topping WHERE id = :id")
    fun updateTopping(@Bind("id") id: Long, @Bind("topping") topping: Boolean)

    @SqlUpdate("UPDATE comments_area SET notification = :enabled WHERE id = :id")
    fun updateNotification(@Bind("id") id: Long, @Bind("enabled") enabled: Boolean)

    @SqlQuery("SELECT EXISTS(SELECT 1 FROM comments_area WHERE id = :id)")
    fun existsById(@Bind("id") id: Long): Boolean

    @SqlUpdate("DELETE FROM comments_area WHERE id = :id")
    fun deleteById(@Bind("id") id: Long): Int

    @SqlUpdate(
        """
        UPDATE comments_area
        SET "delete" = :delete, delete_time = :deleteTime
        WHERE main_comment_id = :mainCommentId
        """,
    )
    fun softDeleteByMainCommentId(
        @Bind("mainCommentId") mainCommentId: Long,
        @Bind("delete") delete: Boolean,
        @Bind("deleteTime") deleteTime: LocalDateTime?,
    ): Int

    @SqlQuery("SELECT COUNT(*) FROM comments_area")
    fun count(): Long

    @SqlQuery("SELECT COUNT(*) FROM comments_area WHERE copilot_id = :copilotId AND \"delete\" = :delete")
    fun countByCopilotId(@Bind("copilotId") copilotId: Long, @Bind("delete") delete: Boolean): Long
}

@Repository
class CommentsAreaRepository(
    private val jdbi: Jdbi,
) {
    private val dao: CommentsAreaDao = jdbi.onDemand(CommentsAreaDao::class.java)

    private fun mainCommentPredicate(exists: Boolean): String = if (exists) "main_comment_id IS NOT NULL" else "main_comment_id IS NULL"

    fun findByMainCommentId(commentsId: Long): List<CommentsAreaEntity> {
        return jdbi.withHandleUnchecked { handle ->
            handle.createQuery(
                """
                SELECT id, copilot_id, from_comment_id, uploader_id, message, like_count,
                       dislike_count, upload_time, topping, "delete", delete_time,
                       main_comment_id, notification
                FROM comments_area
                WHERE main_comment_id = :mainCommentId
                """.trimIndent(),
            )
                .bind("mainCommentId", commentsId)
                .mapTo<CommentsAreaEntity>()
                .list()
        }
    }

    /** exists 为 true 时查回复，为 false 时查主评论。 */
    fun findByCopilotIdAndDeleteAndMainCommentIdExists(
        copilotId: Long,
        delete: Boolean,
        exists: Boolean,
        request: PageRequest,
    ): Page<CommentsAreaEntity> {
        val predicate = mainCommentPredicate(exists)
        return jdbi.withHandleUnchecked { handle ->
            val total = handle.createQuery(
                """
                SELECT COUNT(*) FROM comments_area
                WHERE copilot_id = :copilotId AND "delete" = :delete AND $predicate
                """.trimIndent(),
            )
                .bind("copilotId", copilotId)
                .bind("delete", delete)
                .mapTo(Long::class.java)
                .one()
            val content = handle.createQuery(
                """
                SELECT id, copilot_id, from_comment_id, uploader_id, message, like_count,
                       dislike_count, upload_time, topping, "delete", delete_time,
                       main_comment_id, notification
                FROM comments_area
                WHERE copilot_id = :copilotId AND "delete" = :delete AND $predicate
                ORDER BY id
                LIMIT :limit OFFSET :offset
                """.trimIndent(),
            )
                .bind("copilotId", copilotId)
                .bind("delete", delete)
                .bind("limit", request.size)
                .bind("offset", request.offset)
                .mapTo<CommentsAreaEntity>()
                .list()
            Page(content, total, request)
        }
    }

    fun findByCopilotId(copilotIds: Collection<Long>, delete: Boolean): List<CommentsAreaEntity> {
        if (copilotIds.isEmpty()) {
            return emptyList()
        }
        val placeholders = copilotIds.indices.joinToString(", ") { ":id$it" }
        return jdbi.withHandleUnchecked { handle ->
            handle.createQuery(
                """
                SELECT id, copilot_id, from_comment_id, uploader_id, message, like_count,
                       dislike_count, upload_time, topping, "delete", delete_time,
                       main_comment_id, notification
                FROM comments_area
                WHERE copilot_id IN ($placeholders) AND "delete" = :delete
                """.trimIndent(),
            )
                .also { query -> copilotIds.forEachIndexed { index, value -> query.bind("id$index", value) } }
                .bind("delete", delete)
                .mapTo<CommentsAreaEntity>()
                .list()
        }
    }

    fun findByMainCommentId(ids: List<Long>): List<CommentsAreaEntity> {
        if (ids.isEmpty()) {
            return emptyList()
        }
        val placeholders = ids.indices.joinToString(", ") { ":id$it" }
        return jdbi.withHandleUnchecked { handle ->
            handle.createQuery(
                """
                SELECT id, copilot_id, from_comment_id, uploader_id, message, like_count,
                       dislike_count, upload_time, topping, "delete", delete_time,
                       main_comment_id, notification
                FROM comments_area
                WHERE main_comment_id IN ($placeholders)
                """.trimIndent(),
            )
                .also { query -> ids.forEachIndexed { index, value -> query.bind("id$index", value) } }
                .mapTo<CommentsAreaEntity>()
                .list()
        }
    }

    fun countByCopilotId(copilotId: Long, delete: Boolean): Long = dao.countByCopilotId(copilotId, delete)

    fun findById(id: Any): CommentsAreaEntity? {
        return jdbi.withHandleUnchecked { handle ->
            handle.createQuery(
                """
                SELECT id, copilot_id, from_comment_id, uploader_id, message, like_count,
                       dislike_count, upload_time, topping, "delete", delete_time,
                       main_comment_id, notification
                FROM comments_area
                WHERE id = :id
                """.trimIndent(),
            )
                .bind("id", id as Long)
                .mapTo<CommentsAreaEntity>()
                .findFirst()
                .orElse(null)
        }
    }

    fun deleteById(id: Any): Boolean = dao.deleteById(id as Long) > 0

    fun softDelete(id: Long, now: LocalDateTime) = dao.softDelete(id, now)

    fun updateTopping(id: Long, topping: Boolean) = dao.updateTopping(id, topping)

    fun updateNotification(id: Long, enabled: Boolean) = dao.updateNotification(id, enabled)

    fun softDeleteByMainCommentId(mainCommentId: Long, deleteTime: LocalDateTime): Int =
        dao.softDeleteByMainCommentId(mainCommentId, true, deleteTime)

    fun existsById(id: Any): Boolean = dao.existsById(id as Long)

    fun findAll(): List<CommentsAreaEntity> {
        return jdbi.withHandleUnchecked { handle ->
            handle.createQuery(
                """
                SELECT id, copilot_id, from_comment_id, uploader_id, message, like_count,
                       dislike_count, upload_time, topping, "delete", delete_time,
                       main_comment_id, notification
                FROM comments_area
                """.trimIndent(),
            )
                .mapTo<CommentsAreaEntity>()
                .list()
        }
    }

    fun count(): Long = dao.count()

    /** 插入后原地回填主键，调用方会直接读取 entity.id。 */
    fun insertEntity(entity: CommentsAreaEntity): CommentsAreaEntity {
        if (entity.id == 0L) {
            entity.id = dao.insert(entity)
        } else {
            dao.insertWithExplicitId(entity)
        }
        return entity
    }

    fun updateEntity(entity: CommentsAreaEntity): CommentsAreaEntity {
        dao.update(entity)
        return entity
    }

    fun save(entity: CommentsAreaEntity): CommentsAreaEntity =
        if (entity.id == 0L || !existsById(entity.id)) insertEntity(entity) else updateEntity(entity)
}
