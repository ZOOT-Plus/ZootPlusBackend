package plus.maa.backend.repository

import com.github.benmanes.caffeine.cache.Cache
import com.github.benmanes.caffeine.cache.Caffeine
import io.github.oshai.kotlinlogging.KotlinLogging
import org.jdbi.v3.core.Jdbi
import org.jdbi.v3.core.kotlin.withHandleUnchecked
import org.jdbi.v3.core.statement.Query
import org.jdbi.v3.core.statement.Update
import org.jdbi.v3.sqlobject.config.KeyColumn
import org.jdbi.v3.sqlobject.config.ValueColumn
import org.jdbi.v3.sqlobject.customizer.AllowUnusedBindings
import org.jdbi.v3.sqlobject.customizer.Bind
import org.jdbi.v3.sqlobject.kotlin.BindKotlin
import org.jdbi.v3.sqlobject.statement.GetGeneratedKeys
import org.jdbi.v3.sqlobject.statement.SqlBatch
import org.jdbi.v3.sqlobject.statement.SqlQuery
import org.jdbi.v3.sqlobject.statement.SqlUpdate
import plus.maa.backend.common.PageRequest
import plus.maa.backend.repository.entity.CopilotEntity
import plus.maa.backend.repository.entity.OperatorEntity
import plus.maa.backend.service.model.CommentStatus
import plus.maa.backend.service.model.CopilotSetStatus
import plus.maa.backend.service.model.CopilotType
import plus.maa.backend.service.recommendation.RecommendationInput
import java.time.LocalDateTime

class CopilotRepository(private val jdbi: Jdbi) {
    private val log = KotlinLogging.logger { }

    private val dao: CopilotDao = jdbi.onDemand(CopilotDao::class.java)

    /** 首次探测后缓存结果，补建分词配置后须重启才能切回全文检索。 */
    private val documentSearchAvailable: Boolean by lazy {
        jdbi.withHandle<Boolean, Exception> { h ->
            h.createQuery(CopilotDocumentSearch.AVAILABLE_SQL).mapTo(Boolean::class.java).one()
        }.also { available ->
            if (!available) {
                log.warn {
                    "数据库缺少 ${CopilotDocumentSearch.CONFIG} 配置（无 zhparser），文档检索降级为 LIKE 子串匹配；补建后需重启实例"
                }
            }
        }
    }

    // 弱键按对象身份比较。同一作业的并发编辑各用自己的快照，实体回收后快照也可释放。
    private val snapshots: Cache<CopilotEntity, CopilotEntity> = Caffeine.newBuilder()
        .weakKeys()
        .build()

    fun getNotDeletedQuery(): List<CopilotEntity> = queryEntities(
        "SELECT * FROM copilot WHERE \"delete\" = FALSE",
    )

    /** 先分页，再从点赞部分索引反向取每份作业的最近一次点赞。 */
    internal fun findPublicRecommendationPage(afterId: Long, limit: Int): List<RecommendationInput> = jdbi.withHandleUnchecked { handle ->
        handle.createQuery(
            """
                SELECT c.*, (
                    SELECT rate_time FROM rating
                    WHERE type = 'COPILOT' AND rating = 'LIKE' AND key = CAST(c.copilot_id AS text)
                    ORDER BY rate_time DESC LIMIT 1
                ) AS latest_positive_at
                FROM (
                    SELECT copilot_id, type, stage_name, title, content, first_upload_time, views, like_count, dislike_count
                    FROM copilot
                    WHERE "delete" = FALSE AND status = 'PUBLIC' AND type = 'PRTS' AND copilot_id > :afterId
                    ORDER BY copilot_id LIMIT :limit
                ) c
                ORDER BY c.copilot_id
            """.trimIndent(),
        )
            .bind("afterId", afterId)
            .bind("limit", limit)
            .map { row ->
                RecommendationInput(
                    row.getRow(CopilotEntity::class.java),
                    row.getColumn("latest_positive_at", LocalDateTime::class.java),
                )
            }
            .list()
    }

    fun countNotDeleted(): Long = jdbi.withHandle<Long, Exception> { h ->
        h.createQuery("SELECT COUNT(*) FROM copilot WHERE \"delete\" = FALSE")
            .mapTo(Long::class.java)
            .one()
    }

    fun findScorePage(fromId: Long, limit: Int): List<CopilotScoreRow> = dao.findScorePage(fromId, limit)

    fun findScoreInputs(ids: List<Long>): List<CopilotScoreRow> = if (ids.isEmpty()) emptyList() else dao.findScoreInputs(ids.toLongArray())

    fun findHotScores(ids: Collection<Long>): Map<Long, Double> = if (ids.isEmpty()) emptyMap() else dao.findHotScores(ids.toLongArray())

    fun findNotDeletedCopilotId(copilotId: Long): CopilotEntity? = queryEntity(
        "SELECT * FROM copilot WHERE copilot_id = ? AND \"delete\" = FALSE LIMIT 1",
        copilotId,
    )

    fun existsNotDeleted(copilotId: Long): Boolean = dao.existsNotDeleted(copilotId)

    fun allPublicNotDeleted(ids: List<Long>): Boolean = ids.isEmpty() || jdbi.withHandle<Boolean, Exception> { h ->
        h.createQuery("""SELECT COUNT(*) FROM copilot WHERE "delete" = FALSE AND status = 'PUBLIC' AND copilot_id = ANY(:ids)""")
            .bind("ids", ids.distinct().toLongArray())
            .mapTo(Long::class.java).one() == ids.distinct().size.toLong()
    }

    /** 包含已软删除的作业。 */
    fun findById(copilotId: Long): CopilotEntity? = queryEntity(
        "SELECT * FROM copilot WHERE copilot_id = ?",
        copilotId,
    )

    fun existsById(copilotId: Long): Boolean = jdbi.withHandle<Boolean, Exception> { h ->
        h.createQuery("SELECT EXISTS(SELECT 1 FROM copilot WHERE copilot_id = ?)")
            .bind(0, copilotId)
            .mapTo(Boolean::class.java)
            .one()
    }

    /** 仅公开且未删除的作业读取正文；其余只用 ID 清理归档（含 delete 为 NULL）。 */
    internal data class BackupRow(val copilotId: Long, val stageName: String, val content: String?)

    internal fun findBackupPage(afterId: Long, since: LocalDateTime?, limit: Int): List<BackupRow> = jdbi.withHandleUnchecked { handle ->
        handle.createQuery(
            """
            SELECT copilot_id, stage_name, CASE WHEN status = 'PUBLIC' AND "delete" = FALSE THEN content END AS content
            FROM copilot
            WHERE copilot_id > :afterId
                AND (CAST(:since AS timestamp) IS NULL OR upload_time >= :since OR delete_time >= :since OR moderation_updated_at >= :since)
            ORDER BY copilot_id LIMIT :limit
            """.trimIndent(),
        )
            .bind("afterId", afterId)
            .bindByType("since", since, LocalDateTime::class.java)
            .bind("limit", limit)
            .mapTo(BackupRow::class.java)
            .list()
    }

    fun insertEntity(copilot: CopilotEntity, operators: List<String> = emptyList(), verifyUploader: Boolean = false): CopilotEntity {
        var id = copilot.copilotId
        jdbi.useTransaction<Exception> { handle ->
            if (verifyUploader) handle.requireActiveUploader(copilot.uploaderId)
            val writer = handle.attach(CopilotDao::class.java)
            if (id == 0L) {
                id = writer.insert(copilot)
            } else {
                writer.insertWithId(copilot)
            }
            writer.insertOperators(id, operators)
        }
        copilot.copilotId = id
        remember(copilot)
        return copilot
    }

    /** 只更新相对上次读写快照发生变化的列；快照缺失时更新全部非主键列。 */
    fun updateEntity(copilot: CopilotEntity): CopilotEntity {
        val snapshot = snapshots.getIfPresent(copilot)
        if (snapshot == null) {
            dao.updateAll(copilot)
        } else {
            val sets = mutableListOf<String>()
            val values = mutableListOf<Any?>()
            for ((column, getter) in COLUMNS) {
                val value = getter(copilot)
                if (value != getter(snapshot)) {
                    sets += "$column = ?"
                    values += value
                }
            }
            if (sets.isNotEmpty()) {
                jdbi.useHandle<Exception> { h ->
                    h.createUpdate("UPDATE copilot SET ${sets.joinToString(", ")} WHERE copilot_id = ?")
                        .bindAll(values)
                        .bind(values.size, copilot.copilotId)
                        .execute()
                }
            }
        }
        remember(copilot)
        return copilot
    }

    /** 与 updateEntity 不同，save 更新时写入所有非主键列。 */
    fun save(entity: CopilotEntity): CopilotEntity {
        return if (entity.copilotId == 0L || !existsById(entity.copilotId)) {
            insertEntity(entity)
        } else {
            dao.updateAll(entity)
            remember(entity)
            entity
        }
    }

    fun findById(id: String): CopilotEntity? = findById(id.toLong())

    fun findAll(): List<CopilotEntity> = queryEntities("SELECT * FROM copilot")

    fun count(): Long = jdbi.withHandle<Long, Exception> { h ->
        h.createQuery("SELECT COUNT(*) FROM copilot")
            .mapTo(Long::class.java)
            .one()
    }

    fun softDelete(id: Long) = dao.softDelete(id, LocalDateTime.now())

    fun updateNotification(id: Long, enabled: Boolean) = dao.updateNotification(id, enabled)

    fun updateCommentStatus(id: Long, status: CommentStatus) = dao.updateCommentStatus(id, status)

    fun updateContent(
        id: Long,
        stageName: String,
        content: String,
        title: String?,
        details: String?,
        status: CopilotSetStatus?,
        operators: List<String>,
    ) {
        val visibility = if (status == null) "" else ", status = :status"
        jdbi.useTransaction<Exception> { handle ->
            val update = handle.createUpdate(
                """
                UPDATE copilot SET stage_name = :stageName, content = :content, upload_time = :now,
                    title = COALESCE(:title, title), details = COALESCE(:details, details)$visibility
                WHERE copilot_id = :id
                """,
            )
                .bind("id", id)
                .bind("stageName", stageName)
                .bind("content", content)
                .bind("now", LocalDateTime.now())
                .bind("title", title)
                .bind("details", details)
            if (status != null) update.bind("status", status)
            update.execute()
            handle.execute("DELETE FROM copilot_operator WHERE copilot_id = ?", id)
            handle.attach(CopilotDao::class.java).insertOperators(id, operators)
        }
    }

    fun incrViews(id: Long) {
        jdbi.useHandle<Exception> { h ->
            h.createUpdate("UPDATE copilot SET views = views + 1 WHERE copilot_id = ?")
                .bind(0, id)
                .execute()
        }
    }

    private fun CopilotDao.insertOperators(copilotId: Long, names: List<String>) {
        if (names.isNotEmpty()) {
            batchInsertOperators(names.map { OperatorEntity(copilotId = copilotId, name = it) })
        }
    }

    /** 集合条件为空时不限制结果。 */
    fun queryCopilots(req: CopilotQueryRequest): Pair<List<CopilotEntity>, Long> {
        val conds = mutableListOf<String>()
        val args = mutableListOf<Any?>()

        fun add(expr: String, vararg values: Any?) {
            conds += expr
            values.forEach { args += it }
        }

        fun addIn(column: String, values: List<*>) {
            if (values.isNotEmpty()) {
                add("$column IN (${placeholders(values)})", *values.toTypedArray())
            }
        }

        fun addOperatorSubquery(names: List<String>, not: Boolean) {
            if (names.isNotEmpty()) {
                val op = if (not) "NOT IN" else "IN"
                add(
                    "copilot_id $op (SELECT copilot_id FROM copilot_operator WHERE name IN (${placeholders(names)}))",
                    *names.toTypedArray(),
                )
            }
        }

        conds += "\"delete\" = FALSE"
        req.type?.let { add("type = ?", it.name) }
        req.status?.let { add("status = ?", it.name) }
        req.stageNameKeyword?.let { add("stage_name LIKE ?", it) }
        req.stageNames?.let { addIn("stage_name", it) }
        req.documentKeyword?.takeIf { it.isNotBlank() }?.let { keyword ->
            if (documentSearchAvailable) {
                add(CopilotDocumentSearch.QUERY_CONDITION, keyword)
            } else {
                val pattern = likeContainsPattern(keyword)
                add(CopilotDocumentSearch.FALLBACK_CONDITION, pattern, pattern)
            }
        }
        req.inUserIds?.let { addIn("uploader_id", it) }
        req.inCopilotIds?.let { addIn("copilot_id", it) }
        req.onlyFollowingUserId?.let {
            add("uploader_id IN (SELECT follow_user_id FROM user_follow WHERE user_id = ?)", it)
        }
        req.includeOps?.let { addOperatorSubquery(it, not = false) }
        req.notIncludeOps?.let { addOperatorSubquery(it, not = true) }

        val where = conds.joinToString(" AND ")
        val orderColumn = when (req.orderBy) {
            "hot" -> "hot_score"
            "views" -> "views"
            else -> "copilot_id"
        }
        val order = "ORDER BY $orderColumn ${if (req.desc) "DESC" else "ASC"}, copilot_id ${if (req.desc) "DESC" else "ASC"}"
        val page = PageRequest(req.page - 1, req.limit)

        return jdbi.withHandle<Pair<List<CopilotEntity>, Long>, Exception> { h ->
            val rows = h.createQuery("SELECT * FROM copilot WHERE $where $order LIMIT ? OFFSET ?")
                .bindAll(args)
                .bind(args.size, req.limit)
                .bind(args.size + 1, page.offset)
                .mapTo(CopilotEntity::class.java)
                .list()
            val total = page.totalFor(rows.size) {
                if (req.page == 1 && rows.size == req.inCopilotIds?.size) return@totalFor rows.size.toLong()
                h.createQuery("SELECT COUNT(*) FROM copilot WHERE $where")
                    .bindAll(args)
                    .mapTo(Long::class.java)
                    .one()
            }
            rows.forEach { remember(it) }
            rows to total
        }
    }

    fun batchUpdateHotScores(scores: Map<Long, Double>) {
        if (scores.isEmpty()) return
        dao.batchUpdateHotScores(scores.map { (copilotId, hotScore) -> HotScoreUpdate(copilotId, hotScore) })
    }

    private companion object ColumnMap {
        val COLUMNS: List<Pair<String, (CopilotEntity) -> Any?>> = listOf(
            "type" to { it.type },
            "stage_name" to { it.stageName },
            "uploader_id" to { it.uploaderId },
            "views" to { it.views },
            "rating_level" to { it.ratingLevel },
            "rating_ratio" to { it.ratingRatio },
            "like_count" to { it.likeCount },
            "dislike_count" to { it.dislikeCount },
            "hot_score" to { it.hotScore },
            "title" to { it.title },
            "details" to { it.details },
            "first_upload_time" to { it.firstUploadTime },
            "upload_time" to { it.uploadTime },
            "content" to { it.content },
            "status" to { it.status },
            "comment_status" to { it.commentStatus },
            "\"delete\"" to { it.delete },
            "delete_time" to { it.deleteTime },
            "notification" to { it.notification },
        )
    }

    private fun placeholders(values: List<*>): String = values.joinToString(", ") { "?" }

    private fun queryEntity(sql: String, vararg args: Any?): CopilotEntity? = jdbi.withHandle<CopilotEntity?, Exception> { h ->
        h.createQuery(sql)
            .bindAll(args.toList())
            .mapTo(CopilotEntity::class.java)
            .findOne()
            .orElse(null)
    }?.also { remember(it) }

    private fun queryEntities(sql: String, vararg args: Any?): List<CopilotEntity> = jdbi.withHandle<List<CopilotEntity>, Exception> { h ->
        h.createQuery(sql)
            .bindAll(args.toList())
            .mapTo(CopilotEntity::class.java)
            .list()
    }.also { rows -> rows.forEach { remember(it) } }

    private fun remember(copilot: CopilotEntity) {
        snapshots.put(copilot, copilot.copy())
    }

    private fun Query.bindAll(args: List<Any?>): Query {
        args.forEachIndexed { index, value -> bind(index, value) }
        return this
    }
}

private fun Update.bindAll(args: List<Any?>): Update {
    args.forEachIndexed { index, value -> bind(index, value) }
    return this
}

data class CopilotQueryRequest(
    val type: CopilotType? = null,
    val status: CopilotSetStatus? = null,
    /** 直接作为 LIKE 模式，不自动添加 %。 */
    val stageNameKeyword: String? = null,
    val stageNames: List<String>? = null,
    val documentKeyword: String? = null,
    val inUserIds: List<Long>? = null,
    val inCopilotIds: List<Long>? = null,
    val onlyFollowingUserId: Long? = null,
    val includeOps: List<String>? = null,
    val notIncludeOps: List<String>? = null,
    /** 仅 hot 和 views 使用专用排序，其他值按作业 ID 排序。 */
    val orderBy: String = "id",
    val desc: Boolean = true,
    val page: Int = 1,
    val limit: Int = 10,
)

data class CopilotScoreRow(
    val copilotId: Long,
    val stageName: String,
    val views: Long,
    // V1 允许上传时间为空，沿用 CopilotEntity 的默认值。
    val uploadTime: LocalDateTime = LocalDateTime.now(),
    val firstUploadTime: LocalDateTime = LocalDateTime.now(),
    val hotScore: Double,
)

data class HotScoreUpdate(
    val copilotId: Long,
    val hotScore: Double,
)

private const val SCORE_INPUTS = """
    SELECT copilot_id, stage_name, views, upload_time, first_upload_time, hot_score
    FROM copilot WHERE "delete" = FALSE
"""

interface CopilotDao {
    @SqlQuery("$SCORE_INPUTS AND copilot_id >= :fromId ORDER BY copilot_id LIMIT :limit")
    fun findScorePage(@Bind("fromId") fromId: Long, @Bind("limit") limit: Int): List<CopilotScoreRow>

    @SqlQuery("$SCORE_INPUTS AND copilot_id = ANY(:ids)")
    fun findScoreInputs(@Bind("ids") ids: LongArray): List<CopilotScoreRow>

    @SqlQuery("""SELECT copilot_id, hot_score FROM copilot WHERE "delete" = FALSE AND copilot_id = ANY(:ids)""")
    @KeyColumn("copilot_id")
    @ValueColumn("hot_score")
    fun findHotScores(@Bind("ids") ids: LongArray): Map<Long, Double>

    @SqlQuery("""SELECT EXISTS (SELECT 1 FROM copilot WHERE copilot_id = :id AND "delete" = FALSE)""")
    fun existsNotDeleted(@Bind("id") id: Long): Boolean

    @SqlUpdate("""UPDATE copilot SET "delete" = TRUE, delete_time = :now WHERE copilot_id = :id AND "delete" = FALSE""")
    fun softDelete(@Bind("id") id: Long, @Bind("now") now: LocalDateTime)

    @SqlUpdate("UPDATE copilot SET notification = :enabled WHERE copilot_id = :id")
    fun updateNotification(@Bind("id") id: Long, @Bind("enabled") enabled: Boolean)

    @SqlUpdate("UPDATE copilot SET comment_status = :status WHERE copilot_id = :id")
    fun updateCommentStatus(@Bind("id") id: Long, @Bind("status") status: CommentStatus)

    // 直接对数据库里的当前计数加减，避免并发评分时用旧值覆盖新值。
    @SqlUpdate(
        """
        UPDATE copilot SET (like_count, dislike_count, rating_level, rating_ratio) = (
            SELECT likes, dislikes, ratio * 10, ratio
            FROM (
                SELECT likes, dislikes, COALESCE(ROUND(CAST(likes AS numeric) / NULLIF(likes + dislikes, 0), 1), 0) AS ratio
                FROM (VALUES (GREATEST(like_count + :likes, 0), GREATEST(dislike_count + :dislikes, 0))) AS counts(likes, dislikes)
            ) AS score
        ) WHERE copilot_id = :id
        """,
    )
    fun adjustRating(@Bind("id") id: Long, @Bind("likes") likes: Long, @Bind("dislikes") dislikes: Long)

    @SqlUpdate(
        """
        INSERT INTO copilot (type, stage_name, uploader_id, views, rating_level, rating_ratio,
            like_count, dislike_count, hot_score, title, details, first_upload_time, upload_time,
            content, status, comment_status, "delete", delete_time, notification)
        VALUES (:type, :stageName, :uploaderId, :views, :ratingLevel, :ratingRatio,
            :likeCount, :dislikeCount, :hotScore, :title, :details, :firstUploadTime, :uploadTime,
            :content, :status, :commentStatus, :delete, :deleteTime, :notification)
        """,
    )
    @GetGeneratedKeys("copilot_id")
    @AllowUnusedBindings
    fun insert(@BindKotlin copilot: CopilotEntity): Long

    @SqlUpdate(
        """
        INSERT INTO copilot (copilot_id, type, stage_name, uploader_id, views, rating_level, rating_ratio,
            like_count, dislike_count, hot_score, title, details, first_upload_time, upload_time,
            content, status, comment_status, "delete", delete_time, notification)
        VALUES (:copilotId, :type, :stageName, :uploaderId, :views, :ratingLevel, :ratingRatio,
            :likeCount, :dislikeCount, :hotScore, :title, :details, :firstUploadTime, :uploadTime,
            :content, :status, :commentStatus, :delete, :deleteTime, :notification)
        """,
    )
    fun insertWithId(@BindKotlin copilot: CopilotEntity): Int

    @SqlUpdate(
        """
        UPDATE copilot SET type = :type, stage_name = :stageName, uploader_id = :uploaderId,
            views = :views, rating_level = :ratingLevel, rating_ratio = :ratingRatio,
            like_count = :likeCount, dislike_count = :dislikeCount, hot_score = :hotScore,
            title = :title, details = :details, first_upload_time = :firstUploadTime,
            upload_time = :uploadTime, content = :content, status = :status,
            comment_status = :commentStatus, "delete" = :delete, delete_time = :deleteTime,
            notification = :notification
        WHERE copilot_id = :copilotId
        """,
    )
    fun updateAll(@BindKotlin copilot: CopilotEntity): Int

    @SqlBatch(
        "INSERT INTO copilot_operator (copilot_id, name) VALUES (:copilotId, :name)",
    )
    fun batchInsertOperators(@BindKotlin operators: List<OperatorEntity>): IntArray

    @SqlBatch(
        """UPDATE copilot SET hot_score = :hotScore WHERE copilot_id = :copilotId AND "delete" = FALSE""",
    )
    fun batchUpdateHotScores(@BindKotlin items: List<HotScoreUpdate>): IntArray
}
