package plus.maa.backend.repository

import org.jdbi.v3.core.Jdbi
import org.jdbi.v3.sqlobject.config.KeyColumn
import org.jdbi.v3.sqlobject.config.ValueColumn
import org.jdbi.v3.sqlobject.customizer.AllowUnusedBindings
import org.jdbi.v3.sqlobject.customizer.Bind
import org.jdbi.v3.sqlobject.customizer.BindList
import org.jdbi.v3.sqlobject.kotlin.BindKotlin
import org.jdbi.v3.sqlobject.kotlin.RegisterKotlinMapper
import org.jdbi.v3.sqlobject.statement.GetGeneratedKeys
import org.jdbi.v3.sqlobject.statement.SqlQuery
import org.jdbi.v3.sqlobject.statement.SqlUpdate
import plus.maa.backend.repository.entity.RatingEntity
import plus.maa.backend.repository.entity.RatingTarget
import plus.maa.backend.service.model.RatingCount
import plus.maa.backend.service.model.RatingType
import java.time.LocalDateTime

class RatingRepository(
    private val jdbi: Jdbi,
) {
    private val dao: RatingDao = jdbi.onDemand(RatingDao::class.java)

    /** 个人评分发生变化时，只把本次赞踩增量计入目标作业或评论。 */
    fun rate(type: RatingTarget, id: Long, userId: String, rating: RatingType): Boolean {
        var changed = false
        jdbi.useTransaction<Exception> { handle ->
            val previous = handle.attach(RatingDao::class.java)
                .upsertRating(type, id.toString(), userId, rating, LocalDateTime.now()) ?: return@useTransaction
            if (previous == rating) return@useTransaction

            val likes = rating.countLike() - previous.countLike()
            val dislikes = rating.countDislike() - previous.countDislike()
            when (type) {
                RatingTarget.COPILOT -> handle.attach(CopilotDao::class.java).adjustRating(id, likes, dislikes)
                RatingTarget.COMMENT -> handle.attach(CommentsAreaDao::class.java).adjustRating(id, likes, dislikes)
            }
            changed = true
        }
        return changed
    }

    fun findByTypeAndKeyAndUserId(type: RatingTarget, key: String, userId: String): RatingEntity? =
        dao.findByTypeAndKeyAndUserId(type, key, userId)?.attachSnapshot()

    fun findCommentRatings(userId: String, commentIds: List<Long>): Map<Long, RatingType> {
        if (commentIds.isEmpty()) return emptyMap()
        return dao.findCommentRatings(userId, commentIds.map(Long::toString).toTypedArray())
    }

    fun getRatingCountAfter(after: LocalDateTime): List<RatingCount> = dao.getRatingCountAfter(after)

    fun getAllRatingCount(): List<RatingCount> = dao.getAllRatingCount()

    fun countByTypeKeyInRatingAfter(
        type: RatingTarget,
        keys: Collection<String>,
        rating: RatingType,
        startTime: LocalDateTime,
    ): List<RatingCount> {
        if (keys.isEmpty()) return emptyList()
        return dao.countByTypeKeyInRatingAfter(type, keys, rating, startTime)
    }

    /** 最近点赞只作为近期使用的证据，不代表实际执行记录。 */
    fun latestPositiveCopilotTimes(keys: List<String>): Map<String, LocalDateTime> {
        if (keys.isEmpty()) return emptyMap()
        return jdbi.withHandle<Map<String, LocalDateTime>, Exception> { handle ->
            handle.createQuery(
                "SELECT key, MAX(rate_time) AS latest FROM rating WHERE type = 'COPILOT' AND rating = 'LIKE' AND key IN (<keys>) GROUP BY key",
            )
                .bindList("keys", keys)
                .map { row, _ -> row.getString("key") to row.getTimestamp("latest").toLocalDateTime() }
                .list().toMap()
        }
    }

    fun findById(id: Long): RatingEntity? = dao.findById(id)?.attachSnapshot()

    fun deleteById(id: Long): Boolean = dao.deleteById(id) > 0

    fun existsById(id: Long): Boolean = dao.existsById(id) > 0

    fun count(): Long = dao.count()

    fun findAll(): List<RatingEntity> = dao.findAll().onEach { it.attachSnapshot() }

    fun insertEntity(entity: RatingEntity): RatingEntity {
        entity.id = if (entity.id == 0L) dao.insert(entity) else dao.insertWithExplicitId(entity)
        entity.refreshSnapshot()
        return entity
    }

    /** 并发首次评分可能命中唯一约束。忽略插入冲突后重读，保证双方拿到同一条记录的 ID。 */
    fun insertOrGet(entity: RatingEntity): RatingEntity {
        dao.insertOnConflictDoNothing(entity)
        return dao.findByTypeAndKeyAndUserId(entity.type, entity.key, entity.userId)
            ?.attachSnapshot()
            ?: error(
                "rating 行应在 INSERT ON CONFLICT 后存在: type=${entity.type}, key=${entity.key}, user_id=${entity.userId}",
            )
    }

    /** 有快照时只更新变更列，否则更新全部非主键列。 */
    fun updateEntity(entity: RatingEntity): RatingEntity {
        val dirty = entity.dirtyColumns()
        if (dirty.isEmpty()) return entity
        jdbi.useHandle<Exception> { handle ->
            val setClause = dirty.joinToString(", ") { "$it = :$it" }
            val update = handle
                .createUpdate("UPDATE rating SET $setClause WHERE id = :id")
                .bind("id", entity.id)
            for (column in dirty) {
                update.bind(column, entity.columnValue(column))
            }
            update.execute()
        }
        entity.refreshSnapshot()
        return entity
    }

    fun save(entity: RatingEntity): RatingEntity =
        if (entity.id == 0L || !existsById(entity.id)) insertEntity(entity) else updateEntity(entity)

    private fun RatingEntity.columnValue(column: String): Any? = when (column) {
        "type" -> type.name
        "key" -> key
        "user_id" -> userId
        "rating" -> rating.name
        "rate_time" -> rateTime
        else -> error("Unknown rating column: $column")
    }
}

interface RatingDao {
    // PostgreSQL 18 的 OLD 返回本次写入前的评分。重复评分跳过更新，保留原评分时间。
    @SqlQuery(
        """
        INSERT INTO rating (type, key, user_id, rating, rate_time)
        VALUES (:type, :key, :userId, :rating, :rateTime)
        ON CONFLICT (type, key, user_id) DO UPDATE
        SET rating = EXCLUDED.rating, rate_time = EXCLUDED.rate_time
        WHERE rating.rating <> EXCLUDED.rating
        RETURNING COALESCE(OLD.rating, 'NONE')
        """,
    )
    fun upsertRating(
        @Bind("type") type: RatingTarget,
        @Bind("key") key: String,
        @Bind("userId") userId: String,
        @Bind("rating") rating: RatingType,
        @Bind("rateTime") rateTime: LocalDateTime,
    ): RatingType?

    @SqlQuery(
        """
        SELECT id, type, key, user_id, rating, rate_time
        FROM rating
        WHERE type = :type AND key = :key AND user_id = :userId
        LIMIT 1
        """,
    )
    @RegisterKotlinMapper(RatingEntity::class)
    fun findByTypeAndKeyAndUserId(
        @Bind("type") type: RatingTarget,
        @Bind("key") key: String,
        @Bind("userId") userId: String,
    ): RatingEntity?

    @SqlQuery("SELECT key, rating FROM rating WHERE type = 'COMMENT' AND user_id = :userId AND key = ANY(:keys)")
    @KeyColumn("key")
    @ValueColumn("rating")
    fun findCommentRatings(@Bind("userId") userId: String, @Bind("keys") keys: Array<String>): Map<Long, RatingType>

    @SqlQuery(
        """
        SELECT key, COUNT(id) AS count
        FROM rating
        WHERE rate_time > :after
        GROUP BY key
        """,
    )
    @RegisterKotlinMapper(RatingCount::class)
    fun getRatingCountAfter(@Bind("after") after: LocalDateTime): List<RatingCount>

    @SqlQuery(
        """
        SELECT key, COUNT(id) AS count
        FROM rating
        GROUP BY key
        """,
    )
    @RegisterKotlinMapper(RatingCount::class)
    fun getAllRatingCount(): List<RatingCount>

    @SqlQuery(
        """
        SELECT key, COUNT(id) AS count
        FROM rating
        WHERE type = :type AND key IN (<keys>) AND rating = :rating AND rate_time >= :startTime
        GROUP BY key
        """,
    )
    @RegisterKotlinMapper(RatingCount::class)
    fun countByTypeKeyInRatingAfter(
        @Bind("type") type: RatingTarget,
        @BindList("keys") keys: Collection<String>,
        @Bind("rating") rating: RatingType,
        @Bind("startTime") startTime: LocalDateTime,
    ): List<RatingCount>

    @SqlQuery(
        """
        SELECT id, type, key, user_id, rating, rate_time
        FROM rating
        WHERE id = :id
        """,
    )
    @RegisterKotlinMapper(RatingEntity::class)
    fun findById(@Bind("id") id: Long): RatingEntity?

    @SqlUpdate("DELETE FROM rating WHERE id = :id")
    fun deleteById(@Bind("id") id: Long): Int

    @SqlQuery("SELECT COUNT(*) FROM rating WHERE id = :id")
    fun existsById(@Bind("id") id: Long): Long

    @SqlQuery("SELECT COUNT(*) FROM rating")
    fun count(): Long

    @SqlQuery(
        """
        SELECT id, type, key, user_id, rating, rate_time
        FROM rating
        """,
    )
    @RegisterKotlinMapper(RatingEntity::class)
    fun findAll(): List<RatingEntity>

    @SqlUpdate(
        """
        INSERT INTO rating (type, key, user_id, rating, rate_time)
        VALUES (:type, :key, :userId, :rating, :rateTime)
        """,
    )
    @GetGeneratedKeys("id")
    @AllowUnusedBindings
    fun insert(@BindKotlin entity: RatingEntity): Long

    @SqlUpdate(
        """
        INSERT INTO rating (type, key, user_id, rating, rate_time)
        VALUES (:type, :key, :userId, :rating, :rateTime)
        ON CONFLICT (type, key, user_id) DO NOTHING
        """,
    )
    @AllowUnusedBindings
    fun insertOnConflictDoNothing(@BindKotlin entity: RatingEntity): Int

    @SqlUpdate(
        """
        INSERT INTO rating (id, type, key, user_id, rating, rate_time)
        VALUES (:id, :type, :key, :userId, :rating, :rateTime)
        """,
    )
    @GetGeneratedKeys("id")
    @AllowUnusedBindings
    fun insertWithExplicitId(@BindKotlin entity: RatingEntity): Long
}
