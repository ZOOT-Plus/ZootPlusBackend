package plus.maa.backend.repository.ktorm

import org.jdbi.v3.core.Jdbi
import org.jdbi.v3.core.argument.AbstractArgumentFactory
import org.jdbi.v3.core.argument.Argument
import org.jdbi.v3.core.config.ConfigRegistry
import org.jdbi.v3.core.mapper.ColumnMapper
import org.jdbi.v3.core.mapper.ColumnMapperFactory
import org.jdbi.v3.core.statement.StatementContext
import org.jdbi.v3.freemarker.UseFreemarkerEngine
import org.jdbi.v3.sqlobject.config.RegisterArgumentFactory
import org.jdbi.v3.sqlobject.customizer.AllowUnusedBindings
import org.jdbi.v3.sqlobject.customizer.Bind
import org.jdbi.v3.sqlobject.customizer.Define
import org.jdbi.v3.sqlobject.kotlin.BindKotlin
import org.jdbi.v3.sqlobject.kotlin.RegisterKotlinMapper
import org.jdbi.v3.sqlobject.statement.GetGeneratedKeys
import org.jdbi.v3.sqlobject.statement.SqlQuery
import org.jdbi.v3.sqlobject.statement.SqlUpdate
import org.postgresql.util.PGobject
import org.springframework.stereotype.Repository
import plus.maa.backend.common.serialization.defaultJson
import plus.maa.backend.repository.entity.CopilotSetEntity
import java.lang.reflect.ParameterizedType
import java.lang.reflect.WildcardType
import java.sql.ResultSet
import java.sql.Types
import java.util.Optional

class CopilotIdsArgumentFactory : AbstractArgumentFactory<List<Long>>(Types.OTHER) {
    override fun build(value: List<Long>, config: ConfigRegistry): Argument {
        return Argument { position, statement, _ ->
            val pgObject = PGobject().apply {
                type = "json"
                this.value = defaultJson.encodeToString(value)
            }
            statement.setObject(position, pgObject)
        }
    }
}

/** Jdbi 默认把 List<Long> 当作 PostgreSQL 数组，copilot_ids 实际是 JSONB。 */
class CopilotIdsColumnMapper : ColumnMapper<List<Long>> {
    override fun map(rs: ResultSet, columnNumber: Int, ctx: StatementContext): List<Long> {
        val raw = rs.getString(columnNumber) ?: return emptyList()
        return defaultJson.decodeFromString<List<Long>>(raw)
    }
}

/** Kotlin 反射可能返回 List<Long> 或 List<? extends Long>，两种类型都要匹配。 */
class CopilotIdsColumnMapperFactory : ColumnMapperFactory {
    override fun build(type: java.lang.reflect.Type, config: ConfigRegistry): Optional<ColumnMapper<*>> {
        val t = type
        if (t is ParameterizedType && t.rawType == List::class.java) {
            val elementType = t.actualTypeArguments.firstOrNull() ?: return Optional.empty()
            val elementClass = when (elementType) {
                is Class<*> -> elementType
                is WildcardType -> elementType.upperBounds.firstOrNull() as? Class<*>
                else -> null
            }
            if (elementClass == Long::class.javaObjectType) {
                return Optional.of(CopilotIdsColumnMapper())
            }
        }
        return Optional.empty()
    }
}

@RegisterArgumentFactory(CopilotIdsArgumentFactory::class)
interface CopilotSetDao {
    @SqlQuery(
        """
        SELECT id, name, description, copilot_ids, views, hot_score, creator_id,
               create_time, update_time, status, "delete"
        FROM copilot_set
        WHERE id = :id
        """,
    )
    @RegisterKotlinMapper(CopilotSetEntity::class)
    fun findById(id: Long): CopilotSetEntity?

    @SqlUpdate("DELETE FROM copilot_set WHERE id = :id")
    fun deleteById(id: Long): Int

    @SqlQuery("SELECT COUNT(*) FROM copilot_set WHERE id = :id")
    fun existsById(id: Long): Long

    @SqlUpdate(
        """
        INSERT INTO copilot_set (name, description, copilot_ids, views, hot_score, creator_id,
                                 create_time, update_time, status, "delete")
        VALUES (:name, :description, :copilotIds, :views, :hotScore, :creatorId,
                :createTime, :updateTime, :status, :delete)
        """,
    )
    @GetGeneratedKeys("id")
    @AllowUnusedBindings
    fun insert(@BindKotlin entity: CopilotSetEntity): Long

    @SqlUpdate(
        """
        INSERT INTO copilot_set (id, name, description, copilot_ids, views, hot_score, creator_id,
                                 create_time, update_time, status, "delete")
        VALUES (:id, :name, :description, :copilotIds, :views, :hotScore, :creatorId,
                :createTime, :updateTime, :status, :delete)
        """,
    )
    fun insertWithExplicitId(@BindKotlin entity: CopilotSetEntity)

    @SqlUpdate(
        """
        UPDATE copilot_set
        SET name = :name, description = :description, copilot_ids = :copilotIds,
            views = :views, hot_score = :hotScore, creator_id = :creatorId,
            create_time = :createTime, update_time = :updateTime,
            status = :status, "delete" = :delete
        WHERE id = :id
        """,
    )
    fun update(@BindKotlin entity: CopilotSetEntity)

    @SqlUpdate("UPDATE copilot_set SET views = views + 1 WHERE id = :id")
    fun incrViews(id: Long)

    @SqlQuery(
        """
        SELECT id, name, description, copilot_ids, views, hot_score, creator_id,
               create_time, update_time, status, "delete"
        FROM copilot_set
        """,
    )
    @RegisterKotlinMapper(CopilotSetEntity::class)
    fun findAll(): List<CopilotSetEntity>

    @SqlQuery("SELECT COUNT(*) FROM copilot_set")
    fun countAll(): Long

    @SqlQuery("SELECT COUNT(*) FROM copilot_set WHERE \"delete\" = false")
    fun countNotDeleted(): Long

    /** 热度刷新会边翻页边写回，必须固定行序。 */
    @SqlQuery(
        """
        SELECT id, name, description, copilot_ids, views, hot_score, creator_id,
               create_time, update_time, status, "delete"
        FROM copilot_set
        WHERE "delete" = false
        ORDER BY id
        LIMIT :limit OFFSET :offset
        """,
    )
    @RegisterKotlinMapper(CopilotSetEntity::class)
    fun findNotDeletedPage(offset: Int, limit: Int): List<CopilotSetEntity>

    @SqlQuery(
        """
        SELECT cs.id, cs.name, cs.description, cs.copilot_ids, cs.views, cs.hot_score,
               cs.creator_id, cs.create_time, cs.update_time, cs.status, cs."delete"
        FROM copilot_set cs
        WHERE cs."delete" = false
        <#if userId??>
          AND (cs.status = 'PUBLIC' OR cs.creator_id = :userId)
        <#else>
          AND cs.status = 'PUBLIC'
        </#if>
        <#if onlyFollowing>
          AND cs.creator_id IN (SELECT follow_user_id FROM user_follow WHERE user_id = :userId)
        </#if>
        <#if creatorId??>
          AND cs.creator_id = :creatorId
        </#if>
        <#if keyword??>
          AND (cs.name LIKE :keyword OR cs.description LIKE :keyword)
        </#if>
        <#if copilotIds??>
          AND cs.copilot_ids @> :copilotIdsJson::jsonb
        </#if>
        ORDER BY cs.id DESC
        LIMIT :limit OFFSET :offset
        """,
    )
    @UseFreemarkerEngine
    @AllowUnusedBindings
    @RegisterKotlinMapper(CopilotSetEntity::class)
    fun querySets(
        @Define("userId") @Bind("userId") userId: Long?,
        @Define("onlyFollowing") onlyFollowing: Boolean,
        @Define("creatorId") @Bind("creatorId") creatorId: Long?,
        @Define("keyword") @Bind("keyword") keyword: String?,
        @Define("copilotIds") copilotIds: Set<Long>?,
        @Bind("copilotIdsJson") copilotIdsJson: String,
        @Bind("limit") limit: Int,
        @Bind("offset") offset: Int,
    ): List<CopilotSetEntity>

    @SqlQuery(
        """
        SELECT COUNT(*) FROM copilot_set cs
        WHERE cs."delete" = false
        <#if userId??>
          AND (cs.status = 'PUBLIC' OR cs.creator_id = :userId)
        <#else>
          AND cs.status = 'PUBLIC'
        </#if>
        <#if onlyFollowing>
          AND cs.creator_id IN (SELECT follow_user_id FROM user_follow WHERE user_id = :userId)
        </#if>
        <#if creatorId??>
          AND cs.creator_id = :creatorId
        </#if>
        <#if keyword??>
          AND (cs.name LIKE :keyword OR cs.description LIKE :keyword)
        </#if>
        <#if copilotIds??>
          AND cs.copilot_ids @> :copilotIdsJson::jsonb
        </#if>
        """,
    )
    @UseFreemarkerEngine
    @AllowUnusedBindings
    fun countSets(
        @Define("userId") @Bind("userId") userId: Long?,
        @Define("onlyFollowing") onlyFollowing: Boolean,
        @Define("creatorId") @Bind("creatorId") creatorId: Long?,
        @Define("keyword") @Bind("keyword") keyword: String?,
        @Define("copilotIds") copilotIds: Set<Long>?,
        @Bind("copilotIdsJson") copilotIdsJson: String,
    ): Long
}

@Repository
class CopilotSetRepository(
    private val jdbi: Jdbi,
) {
    init {
        jdbi.registerColumnMapper(CopilotIdsColumnMapperFactory())
    }

    private val dao: CopilotSetDao = jdbi.onDemand(CopilotSetDao::class.java)

    fun findById(id: Any): CopilotSetEntity? = dao.findById(id as Long)

    fun deleteById(id: Any): Boolean = dao.deleteById(id as Long) > 0

    fun existsById(id: Any): Boolean = dao.existsById(id as Long) > 0

    /** 创建作业集后，调用方直接读取回填的 entity.id。 */
    fun insertEntity(entity: CopilotSetEntity): CopilotSetEntity {
        entity.id = dao.insert(entity)
        return entity
    }

    fun updateEntity(entity: CopilotSetEntity): CopilotSetEntity {
        dao.update(entity)
        return entity
    }

    fun findByIdAsOptional(id: Long): Optional<CopilotSetEntity> {
        return findById(id)?.let { Optional.of(it) } ?: Optional.empty()
    }

    fun save(entity: CopilotSetEntity): CopilotSetEntity {
        return if (isNewEntity(entity)) {
            if (entity.id == 0L) {
                insertEntity(entity)
            } else {
                dao.insertWithExplicitId(entity)
                entity
            }
        } else {
            updateEntity(entity)
        }
    }

    fun incrViews(id: Long) {
        dao.incrViews(id)
    }

    fun findAll(): List<CopilotSetEntity> = dao.findAll()

    fun count(): Long = dao.countAll()

    fun countNotDeleted(): Long = dao.countNotDeleted()

    fun findNotDeletedPage(offset: Int, limit: Int): List<CopilotSetEntity> = dao.findNotDeletedPage(offset, limit)

    fun batchUpdateHotScores(scoreMap: Map<Long, Double>) {
        if (scoreMap.isEmpty()) return
        jdbi.useHandle<Exception> { handle ->
            val batch = handle.prepareBatch("UPDATE copilot_set SET hot_score = :score WHERE id = :id")
            scoreMap.forEach { (id, score) ->
                batch.bind("id", id).bind("score", score).add()
            }
            batch.execute()
        }
    }

    fun querySets(
        userId: Long?,
        onlyFollowing: Boolean,
        creatorId: Long?,
        keyword: String?,
        copilotIds: Set<Long>?,
        offset: Int,
        limit: Int,
    ): Pair<List<CopilotSetEntity>, Long> {
        val copilotIdsJson = copilotIds?.let { defaultJson.encodeToString(it) } ?: ""
        val sets = dao.querySets(userId, onlyFollowing, creatorId, keyword, copilotIds, copilotIdsJson, limit, offset)
        val total = dao.countSets(userId, onlyFollowing, creatorId, keyword, copilotIds, copilotIdsJson)
        return sets to total
    }

    private fun isNewEntity(entity: CopilotSetEntity): Boolean {
        return entity.id == 0L || !existsById(entity.id)
    }
}
