package plus.maa.backend.repository

import org.jdbi.v3.core.Jdbi
import org.jdbi.v3.core.kotlin.mapTo
import org.jdbi.v3.core.kotlin.withHandleUnchecked
import org.jdbi.v3.sqlobject.customizer.AllowUnusedBindings
import org.jdbi.v3.sqlobject.customizer.Bind
import org.jdbi.v3.sqlobject.kotlin.BindKotlin
import org.jdbi.v3.sqlobject.statement.GetGeneratedKeys
import org.jdbi.v3.sqlobject.statement.SqlQuery
import org.jdbi.v3.sqlobject.statement.SqlUpdate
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

class CommentsAreaRepository(
    private val jdbi: Jdbi,
) {
    private val dao: CommentsAreaDao = jdbi.onDemand(CommentsAreaDao::class.java)

    private fun mainCommentPredicate(exists: Boolean): String = if (exists) "main_comment_id IS NOT NULL" else "main_comment_id IS NULL"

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

    fun countByCopilotIds(copilotIds: Collection<Long>): Map<Long, Long> {
        if (copilotIds.isEmpty()) return emptyMap()
        return jdbi.withHandleUnchecked { handle ->
            handle.createQuery(
                """
                SELECT copilot_id, COUNT(*) AS comment_count
                FROM comments_area
                WHERE copilot_id IN (<copilotIds>) AND "delete" = FALSE
                GROUP BY copilot_id
                """.trimIndent(),
            )
                .bindList("copilotIds", copilotIds)
                .map { row, _ -> row.getLong("copilot_id") to row.getLong("comment_count") }
                .list().toMap()
        }
    }

    fun findByMainCommentId(ids: List<Long>): List<CommentsAreaEntity> {
        if (ids.isEmpty()) return emptyList()
        return jdbi.withHandleUnchecked { handle ->
            handle.createQuery(
                """
                SELECT id, copilot_id, from_comment_id, uploader_id, message, like_count,
                       dislike_count, upload_time, topping, "delete", delete_time,
                       main_comment_id, notification
                FROM comments_area
                WHERE main_comment_id IN (<ids>)
                """.trimIndent(),
            )
                .bindList("ids", ids)
                .mapTo<CommentsAreaEntity>()
                .list()
        }
    }

    fun countByCopilotId(copilotId: Long, delete: Boolean): Long = dao.countByCopilotId(copilotId, delete)

    fun findById(id: Long): CommentsAreaEntity? {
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
                .bind("id", id)
                .mapTo<CommentsAreaEntity>()
                .findFirst()
                .orElse(null)
        }
    }

    fun deleteById(id: Long): Boolean = dao.deleteById(id) > 0

    fun softDelete(id: Long, now: LocalDateTime) = dao.softDelete(id, now)

    fun updateTopping(id: Long, topping: Boolean) = dao.updateTopping(id, topping)

    fun updateNotification(id: Long, enabled: Boolean) = dao.updateNotification(id, enabled)

    fun softDeleteByMainCommentId(mainCommentId: Long, deleteTime: LocalDateTime): Int =
        dao.softDeleteByMainCommentId(mainCommentId, true, deleteTime)

    fun existsById(id: Long): Boolean = dao.existsById(id)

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
