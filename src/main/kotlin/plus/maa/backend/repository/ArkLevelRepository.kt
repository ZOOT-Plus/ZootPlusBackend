package plus.maa.backend.repository

import org.jdbi.v3.core.Jdbi
import org.jdbi.v3.core.kotlin.mapTo
import org.jdbi.v3.core.kotlin.withHandleUnchecked
import org.jdbi.v3.sqlobject.customizer.AllowUnusedBindings
import org.jdbi.v3.sqlobject.kotlin.BindKotlin
import org.jdbi.v3.sqlobject.statement.GetGeneratedKeys
import org.jdbi.v3.sqlobject.statement.SqlBatch
import org.jdbi.v3.sqlobject.statement.SqlUpdate
import plus.maa.backend.repository.entity.ArkLevelEntity
import java.time.LocalDateTime

/** id 为 0 时生成并回填主键；显式 ID 不推进序列。 */
class ArkLevelRepository(
    private val jdbi: Jdbi,
) {
    interface ArkLevelDao {
        @SqlUpdate(
            """
            INSERT INTO ark_level (level_id, stage_id, sha, cat_one, cat_two, cat_three, name, width, height, is_open, close_time, updated_at)
            VALUES (:levelId, :stageId, :sha, :catOne, :catTwo, :catThree, :name, :width, :height, :isOpen, :closeTime, :updatedAt)
            """,
        )
        @GetGeneratedKeys("id")
        @AllowUnusedBindings
        fun insert(@BindKotlin entity: ArkLevelEntity): Long

        @SqlUpdate(
            """
            INSERT INTO ark_level (id, level_id, stage_id, sha, cat_one, cat_two, cat_three, name, width, height, is_open, close_time, updated_at)
            VALUES (:id, :levelId, :stageId, :sha, :catOne, :catTwo, :catThree, :name, :width, :height, :isOpen, :closeTime, :updatedAt)
            """,
        )
        @GetGeneratedKeys("id")
        fun insertWithId(@BindKotlin entity: ArkLevelEntity): Long

        /** 冲突时保留原同步时间，避免旧关卡重新进入 lite 窗口。 */
        @SqlBatch(
            """
            INSERT INTO ark_level (id, level_id, stage_id, sha, cat_one, cat_two, cat_three, name, width, height, is_open, close_time, updated_at)
            VALUES (COALESCE(NULLIF(:id, 0), nextval(pg_get_serial_sequence('ark_level', 'id'))),
                    :levelId, :stageId, :sha, :catOne, :catTwo, :catThree, :name, :width, :height, :isOpen, :closeTime, :updatedAt)
            ON CONFLICT (id) DO UPDATE SET
                level_id = EXCLUDED.level_id,
                stage_id = EXCLUDED.stage_id,
                sha = EXCLUDED.sha,
                cat_one = EXCLUDED.cat_one,
                cat_two = EXCLUDED.cat_two,
                cat_three = EXCLUDED.cat_three,
                name = EXCLUDED.name,
                width = EXCLUDED.width,
                height = EXCLUDED.height,
                is_open = EXCLUDED.is_open,
                close_time = EXCLUDED.close_time
            """,
        )
        @GetGeneratedKeys("id")
        fun saveAll(@BindKotlin entities: List<ArkLevelEntity>): List<Long>

        @SqlBatch(
            """
            UPDATE ark_level SET is_open = :isOpen, close_time = :closeTime
            WHERE id = :id
              AND (is_open, close_time) IS DISTINCT FROM (:isOpen, CAST(:closeTime AS timestamp(3)))
            """,
        )
        @AllowUnusedBindings
        fun updateOpenStatus(@BindKotlin rows: List<OpenStatusRow>): IntArray
    }

    data class ShaProjection(val sha: String)

    data class OpenStatusRow(
        val id: Long,
        val stageId: String?,
        var isOpen: Boolean?,
        var closeTime: LocalDateTime?,
    )

    private val dao: ArkLevelDao = jdbi.onDemand(ArkLevelDao::class.java)

    fun findByStageId(stageId: String): ArkLevelEntity? {
        return jdbi.withHandleUnchecked { handle ->
            handle.createQuery("SELECT * FROM ark_level WHERE stage_id = :stageId LIMIT 1")
                .bind("stageId", stageId)
                .mapTo<ArkLevelEntity>()
                .findFirst()
                .orElse(null)
        }
    }

    fun findAllByStageIds(stageIds: List<String>): List<ArkLevelEntity> {
        if (stageIds.isEmpty()) {
            return emptyList()
        }
        val placeholders = stageIds.mapIndexed { index, _ -> ":s$index" }.joinToString(", ")
        return jdbi.withHandleUnchecked { handle ->
            handle.createQuery("SELECT * FROM ark_level WHERE stage_id IN ($placeholders)")
                .also { query -> stageIds.forEachIndexed { index, value -> query.bind("s$index", value) } }
                .mapTo<ArkLevelEntity>()
                .list()
        }
    }

    fun findByLevelId(levelId: String): ArkLevelEntity? {
        return jdbi.withHandleUnchecked { handle ->
            handle.createQuery("SELECT * FROM ark_level WHERE level_id = :levelId LIMIT 1")
                .bind("levelId", levelId)
                .mapTo<ArkLevelEntity>()
                .findFirst()
                .orElse(null)
        }
    }

    fun findAllOpenLevels(): List<ArkLevelEntity> {
        return jdbi.withHandleUnchecked { handle ->
            handle.createQuery("SELECT * FROM ark_level WHERE is_open = TRUE")
                .mapTo<ArkLevelEntity>()
                .list()
        }
    }

    fun insertEntity(entity: ArkLevelEntity): ArkLevelEntity {
        val generatedId = if (entity.id == 0L) {
            dao.insert(entity)
        } else {
            dao.insertWithId(entity)
        }
        entity.id = generatedId
        return entity
    }

    fun findById(id: Long): ArkLevelEntity? {
        return jdbi.withHandleUnchecked { handle ->
            handle.createQuery("SELECT * FROM ark_level WHERE id = :id LIMIT 1")
                .bind("id", id)
                .mapTo<ArkLevelEntity>()
                .findFirst()
                .orElse(null)
        }
    }

    fun deleteById(id: Long): Boolean {
        val deleted = jdbi.withHandleUnchecked { handle ->
            handle.createUpdate("DELETE FROM ark_level WHERE id = :id")
                .bind("id", id)
                .execute()
        }
        return deleted > 0
    }

    fun existsById(id: Long): Boolean {
        return jdbi.withHandleUnchecked { handle ->
            handle.createQuery("SELECT COUNT(*) FROM ark_level WHERE id = :id")
                .bind("id", id)
                .mapTo(Long::class.java)
                .one() > 0L
        }
    }

    fun save(entity: ArkLevelEntity): ArkLevelEntity {
        saveAll(listOf(entity))
        return entity
    }

    fun findByLevelIdFuzzy(levelId: String): List<ArkLevelEntity> {
        // 保留 LIKE 通配符 % 和 _。
        return jdbi.withHandleUnchecked { handle ->
            handle.createQuery("SELECT * FROM ark_level WHERE level_id LIKE :levelId")
                .bind("levelId", "%$levelId%")
                .mapTo<ArkLevelEntity>()
                .list()
        }
    }

    fun queryLevelByKeyword(keyword: String): List<ArkLevelEntity> {
        val pattern = "%$keyword%"
        return jdbi.withHandleUnchecked { handle ->
            handle.createQuery(
                """
                SELECT * FROM ark_level
                WHERE name LIKE :name OR level_id LIKE :levelId OR stage_id LIKE :stageId
                """.trimIndent(),
            )
                .bind("name", pattern)
                .bind("levelId", pattern)
                .bind("stageId", pattern)
                .mapTo<ArkLevelEntity>()
                .list()
        }
    }

    fun findAllShaBy(): List<ShaProjection> {
        return jdbi.withHandleUnchecked { handle ->
            handle.createQuery("SELECT sha FROM ark_level")
                .mapTo(ShaProjection::class.java)
                .list()
        }
    }

    fun hasUnknownOpenStatus(catOne: String): Boolean = jdbi.withHandleUnchecked { handle ->
        handle.createQuery("SELECT EXISTS (SELECT 1 FROM ark_level WHERE cat_one = :catOne AND is_open IS NULL)")
            .bind("catOne", catOne)
            .mapTo<Boolean>()
            .one()
    }

    fun findOpenStatusPage(catOne: String, afterId: Long?, limit: Int): List<OpenStatusRow> = jdbi.withHandleUnchecked { handle ->
        handle.createQuery(
            """
                SELECT id, stage_id, is_open, close_time FROM ark_level
                WHERE cat_one = :catOne AND (CAST(:afterId AS bigint) IS NULL OR id > :afterId)
                ORDER BY id LIMIT :limit
            """.trimIndent(),
        )
            .bind("catOne", catOne)
            .bind("afterId", afterId)
            .bind("limit", limit)
            .mapTo<OpenStatusRow>()
            .list()
    }

    fun updateOpenStatus(rows: List<OpenStatusRow>): Int = if (rows.isEmpty()) 0 else dao.updateOpenStatus(rows).sum()

    fun saveAll(entities: List<ArkLevelEntity>) {
        if (entities.isEmpty()) return
        val keys = dao.saveAll(entities)
        entities.forEachIndexed { i, entity -> entity.id = keys[i] }
    }

    fun countBlankCatTwoByCatOne(catOne: String): Long {
        return jdbi.withHandleUnchecked { handle ->
            handle.createQuery(
                "SELECT COUNT(*) FROM ark_level WHERE cat_one = :catOne AND (cat_two IS NULL OR cat_two = '')",
            )
                .bind("catOne", catOne)
                .mapTo(Long::class.java)
                .one()
        }
    }

    /** 只有活动关卡的 cat_three 可作为原始地图编号，其他解析器可能改写它。 */
    fun findAllBlankCatTwoByCatOne(catOne: String): List<ArkLevelEntity> {
        return jdbi.withHandleUnchecked { handle ->
            handle.createQuery(
                """
                SELECT * FROM ark_level
                WHERE cat_one = :catOne AND (cat_two IS NULL OR cat_two = '')
                ORDER BY id
                """.trimIndent(),
            )
                .bind("catOne", catOne)
                .mapTo<ArkLevelEntity>()
                .list()
        }
    }

    /** 只填仍为空的名称，避免覆盖并发回填的结果或回退开放状态。 */
    fun updateCatTwoByIds(updates: List<Pair<Long, String>>): Int {
        if (updates.isEmpty()) return 0
        return jdbi.withHandleUnchecked { handle ->
            val batch = handle.prepareBatch(
                """
                UPDATE ark_level SET cat_two = :catTwo
                WHERE id = :id AND (cat_two IS NULL OR cat_two = '')
                """.trimIndent(),
            )
            updates.forEach { (id, catTwo) ->
                batch.bind("catTwo", catTwo).bind("id", id).add()
            }
            batch.execute().sum()
        }
    }

    /** 版本摘要依赖行序，排序不稳定会让未变化的快照产生新版本。 */
    fun findAllOrdered(): List<ArkLevelEntity> {
        return jdbi.withHandleUnchecked { handle ->
            handle.createQuery("SELECT * FROM ark_level ORDER BY stage_id, id")
                .mapTo<ArkLevelEntity>()
                .list()
        }
    }

    /** lite 也要包含新主线关卡，不能只筛选活动关卡。 */
    fun findAllUpdatedSince(since: LocalDateTime): List<ArkLevelEntity> {
        return jdbi.withHandleUnchecked { handle ->
            handle.createQuery(
                """
                SELECT * FROM ark_level
                WHERE updated_at >= :since
                ORDER BY stage_id, id
                """.trimIndent(),
            )
                .bind("since", since)
                .mapTo<ArkLevelEntity>()
                .list()
        }
    }

    fun countNullUpdatedAt(): Long {
        return jdbi.withHandleUnchecked { handle ->
            handle.createQuery("SELECT COUNT(*) FROM ark_level WHERE updated_at IS NULL")
                .mapTo(Long::class.java)
                .one()
        }
    }

    fun findAllNullUpdatedAt(): List<ArkLevelEntity> {
        return jdbi.withHandleUnchecked { handle ->
            handle.createQuery("SELECT * FROM ark_level WHERE updated_at IS NULL ORDER BY id")
                .mapTo<ArkLevelEntity>()
                .list()
        }
    }

    /** 只回填仍为 NULL 的行，避免覆盖并发写入的同步时间。 */
    fun updateUpdatedAtByIds(updates: List<Pair<Long, LocalDateTime>>): Int {
        if (updates.isEmpty()) return 0
        return jdbi.withHandleUnchecked { handle ->
            val batch = handle.prepareBatch(
                """
                UPDATE ark_level SET updated_at = :updatedAt
                WHERE id = :id AND updated_at IS NULL
                """.trimIndent(),
            )
            updates.forEach { (id, updatedAt) ->
                batch.bind("updatedAt", updatedAt).bind("id", id).add()
            }
            batch.execute().sum()
        }
    }

    fun findAll(): List<ArkLevelEntity> {
        return jdbi.withHandleUnchecked { handle ->
            handle.createQuery("SELECT * FROM ark_level")
                .mapTo<ArkLevelEntity>()
                .list()
        }
    }

    fun count(): Long {
        return jdbi.withHandleUnchecked { handle ->
            handle.createQuery("SELECT COUNT(*) FROM ark_level")
                .mapTo(Long::class.java)
                .one()
        }
    }
}
