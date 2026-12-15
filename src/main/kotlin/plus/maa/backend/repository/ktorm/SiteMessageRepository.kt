package plus.maa.backend.repository.ktorm

import org.jdbi.v3.core.Jdbi
import org.jdbi.v3.sqlobject.customizer.AllowUnusedBindings
import org.jdbi.v3.sqlobject.customizer.Bind
import org.jdbi.v3.sqlobject.kotlin.BindKotlin
import org.jdbi.v3.sqlobject.statement.GetGeneratedKeys
import org.jdbi.v3.sqlobject.statement.SqlQuery
import org.jdbi.v3.sqlobject.statement.SqlUpdate
import org.springframework.data.domain.Page
import org.springframework.data.domain.PageImpl
import org.springframework.data.domain.Pageable
import org.springframework.stereotype.Repository
import plus.maa.backend.repository.entity.SiteMessageEntity
import java.time.LocalDateTime

interface SiteMessageDao {
    @SqlUpdate(
        """
        INSERT INTO site_message (receiver_id, sender_id, sender_name, type, title, content, copilot_id, read_at, created_at)
        VALUES (:receiverId, :senderId, :senderName, :type, :title, :content, :copilotId, :readAt, :createdAt)
        """,
    )
    @GetGeneratedKeys("id")
    @AllowUnusedBindings
    fun insert(@BindKotlin entity: SiteMessageEntity): Long

    @SqlUpdate(
        """
        INSERT INTO site_message (id, receiver_id, sender_id, sender_name, type, title, content, copilot_id, read_at, created_at)
        VALUES (:id, :receiverId, :senderId, :senderName, :type, :title, :content, :copilotId, :readAt, :createdAt)
        """,
    )
    fun insertWithExplicitId(@BindKotlin entity: SiteMessageEntity)

    /** 在数据库内批量通知，避免把全部特别关注者加载到应用内存。 */
    @SqlUpdate(
        """
        INSERT INTO site_message
          (receiver_id, sender_id, sender_name, type, title, content, copilot_id, read_at, created_at)
        SELECT uf.user_id, :senderId, :senderName, 'COPILOT_PUBLISHED', :title, :content, :copilotId, NULL, :createdAt
        FROM user_follow uf
        WHERE uf.follow_user_id = :senderId AND uf.special_follow = TRUE
        """,
    )
    fun insertCopilotPublishedNotifications(
        @Bind("senderId") senderId: Long,
        @Bind("senderName") senderName: String,
        @Bind("copilotId") copilotId: Long,
        @Bind("title") title: String,
        @Bind("content") content: String,
        @Bind("createdAt") createdAt: LocalDateTime,
    ): Int

    @SqlUpdate(
        """
        UPDATE site_message SET read_at = :readAt
        WHERE id = :id AND receiver_id = :receiverId AND read_at IS NULL
        """,
    )
    fun markRead(@Bind("receiverId") receiverId: Long, @Bind("id") id: Long, @Bind("readAt") readAt: LocalDateTime): Int

    @SqlUpdate(
        """
        UPDATE site_message SET read_at = :readAt
        WHERE receiver_id = :receiverId AND read_at IS NULL
        """,
    )
    fun markAllRead(@Bind("receiverId") receiverId: Long, @Bind("readAt") readAt: LocalDateTime): Int

    @SqlQuery(
        """
        SELECT id, receiver_id, sender_id, sender_name, type, title, content, copilot_id, read_at, created_at
        FROM site_message
        WHERE id = :id
        """,
    )
    fun findById(@Bind("id") id: Long): SiteMessageEntity?

    @SqlQuery("SELECT EXISTS(SELECT 1 FROM site_message WHERE id = :id)")
    fun existsById(@Bind("id") id: Long): Boolean

    @SqlUpdate("DELETE FROM site_message WHERE id = :id")
    fun deleteById(@Bind("id") id: Long): Int

    @SqlQuery("SELECT COUNT(*) FROM site_message")
    fun count(): Long

    @SqlQuery(
        """
        SELECT id, receiver_id, sender_id, sender_name, type, title, content, copilot_id, read_at, created_at
        FROM site_message
        """,
    )
    fun findAll(): List<SiteMessageEntity>

    @SqlQuery("SELECT COUNT(*) FROM site_message WHERE receiver_id = :receiverId AND read_at IS NULL")
    fun countUnreadByReceiverId(@Bind("receiverId") receiverId: Long): Long

    @SqlUpdate(
        """
        UPDATE site_message SET
            receiver_id = :receiverId,
            sender_id = :senderId,
            sender_name = :senderName,
            type = :type,
            title = :title,
            content = :content,
            copilot_id = :copilotId,
            read_at = :readAt,
            created_at = :createdAt
        WHERE id = :id
        """,
    )
    fun update(@BindKotlin entity: SiteMessageEntity): Int
}

@Repository
class SiteMessageRepository(
    private val jdbi: Jdbi,
) {
    private val dao: SiteMessageDao = jdbi.onDemand(SiteMessageDao::class.java)

    fun insertCopilotPublishedNotifications(
        senderId: Long,
        senderName: String,
        copilotId: Long,
        title: String,
        content: String,
        createdAt: LocalDateTime,
    ): Int = dao.insertCopilotPublishedNotifications(senderId, senderName, copilotId, title, content, createdAt)

    fun findByReceiverId(receiverId: Long, unreadOnly: Boolean, pageable: Pageable): Page<SiteMessageEntity> {
        val unreadClause = if (unreadOnly) " AND read_at IS NULL" else ""
        return jdbi.withHandle<Page<SiteMessageEntity>, Exception> { handle ->
            val total = handle.createQuery(
                "SELECT COUNT(*) FROM site_message WHERE receiver_id = :receiverId$unreadClause",
            )
                .bind("receiverId", receiverId)
                .mapTo(Long::class.java)
                .one()
            val data = handle.createQuery(
                """
                SELECT id, receiver_id, sender_id, sender_name, type, title, content, copilot_id, read_at, created_at
                FROM site_message
                WHERE receiver_id = :receiverId$unreadClause
                ORDER BY created_at DESC, id DESC
                LIMIT :limit OFFSET :offset
                """.trimIndent(),
            )
                .bind("receiverId", receiverId)
                .bind("limit", pageable.pageSize)
                .bind("offset", pageable.offset)
                .mapTo(SiteMessageEntity::class.java)
                .list()
            PageImpl(data, pageable, total)
        }
    }

    fun countUnreadByReceiverId(receiverId: Long): Long = dao.countUnreadByReceiverId(receiverId)

    /** 已读时返回 false（幂等语义），read_at 不被覆盖。 */
    fun markRead(receiverId: Long, id: Long, readAt: LocalDateTime): Boolean = dao.markRead(receiverId, id, readAt) > 0

    fun markAllRead(receiverId: Long, readAt: LocalDateTime): Int = dao.markAllRead(receiverId, readAt)

    fun findById(id: Any): SiteMessageEntity? = dao.findById(id as Long)

    fun deleteById(id: Any): Boolean = dao.deleteById(id as Long) > 0

    fun existsById(id: Any): Boolean = dao.existsById(id as Long)

    fun count(): Long = dao.count()

    fun findAll(): List<SiteMessageEntity> = dao.findAll()

    fun insertEntity(entity: SiteMessageEntity): SiteMessageEntity {
        if (entity.id == 0L) {
            entity.id = dao.insert(entity)
        } else {
            dao.insertWithExplicitId(entity)
        }
        return entity
    }

    fun updateEntity(entity: SiteMessageEntity): SiteMessageEntity {
        dao.update(entity)
        return entity
    }

    fun save(entity: SiteMessageEntity): SiteMessageEntity =
        if (entity.id == 0L || !existsById(entity.id)) insertEntity(entity) else updateEntity(entity)
}
