package plus.maa.backend.repository

import org.jdbi.v3.core.Handle
import org.jdbi.v3.core.Jdbi
import plus.maa.backend.common.MaaResultException
import plus.maa.backend.common.MaaStatusCode
import plus.maa.backend.repository.entity.UserEntity
import plus.maa.backend.service.model.UserRole
import java.time.LocalDateTime

internal data class ModerationResult(val banId: Long, val copilots: Int, val sets: Int)

/** 与封禁锁同一用户行，以免已通过 JWT 检查的上传在封禁事务后插入。 */
internal fun Handle.requireActiveUploader(userId: Long) {
    val active = createQuery(
        """SELECT activated AND ban_id IS NULL FROM "user" WHERE user_id = :id FOR SHARE""",
    ).bind("id", userId).mapTo(Boolean::class.java).findOne().orElse(false)
    if (!active) throw MaaResultException(MaaStatusCode.MAA_USER_NOT_ENABLED)
}

class UserModerationRepository(private val jdbi: Jdbi) {
    internal fun ban(actor: Long, target: Long, reason: String): ModerationResult =
        jdbi.inTransaction<ModerationResult, Exception> { handle ->
            val user = handle.lockUsers(actor, target)
            if (user.banId != null) throw MaaResultException(MaaStatusCode.USER_ALREADY_BANNED)

            val now = LocalDateTime.now()
            val id = handle.createUpdate(
                """
            INSERT INTO user_ban (user_id, banned_by, reason, banned_at)
            VALUES (:target, :actor, :reason, :now)
            """,
            ).bind("target", target).bind("actor", actor).bind("reason", reason).bind("now", now)
                .executeAndReturnGeneratedKeys("id").mapTo(Long::class.java).one()
            handle.execute("""UPDATE "user" SET ban_id = ? WHERE user_id = ?""", id, target)
            val copilots = handle.execute(
                """
            WITH changed AS (
                UPDATE copilot SET "delete" = TRUE, delete_time = ?, moderation_updated_at = ?, ban_id = ?
                WHERE uploader_id = ? AND "delete" = FALSE RETURNING copilot_id
            )
            INSERT INTO user_ban_item (ban_id, kind, target_id) SELECT ?, 'COPILOT', copilot_id FROM changed
            """,
                now,
                now,
                id,
                target,
                id,
            )
            val sets = handle.execute(
                """
            WITH changed AS (
                UPDATE copilot_set SET "delete" = TRUE, ban_id = ?
                WHERE creator_id = ? AND "delete" = FALSE RETURNING id
            )
            INSERT INTO user_ban_item (ban_id, kind, target_id) SELECT ?, 'SET', id FROM changed
            """,
                id,
                target,
                id,
            )
            ModerationResult(id, copilots, sets)
        }

    internal fun unban(actor: Long, target: Long): ModerationResult = jdbi.inTransaction<ModerationResult, Exception> { handle ->
        val user = handle.lockUsers(actor, target)
        val id = user.banId ?: throw MaaResultException(MaaStatusCode.USER_NOT_BANNED)
        val now = LocalDateTime.now()
        // 保留原上传时间；独立时间戳让增量备份重新导出恢复作业，不污染删除时间。
        val copilots = handle.execute(
            """UPDATE copilot SET "delete" = FALSE, delete_time = NULL, moderation_updated_at = ?, ban_id = NULL WHERE ban_id = ? AND "delete" = TRUE""",
            now,
            id,
        )
        val sets = handle.execute(
            """UPDATE copilot_set SET "delete" = FALSE, ban_id = NULL WHERE ban_id = ? AND "delete" = TRUE""",
            id,
        )
        handle.execute("""UPDATE "user" SET ban_id = NULL WHERE user_id = ?""", target)
        handle.execute("UPDATE user_ban SET unbanned_by = ?, unbanned_at = ? WHERE id = ?", actor, now, id)
        ModerationResult(id, copilots, sets)
    }

    private fun Handle.lockUsers(actor: Long, target: Long): UserEntity {
        // 固定锁顺序。即使将来支持角色变更，管理员身份也必须在事务中重新核验。
        val rows = createQuery(
            """SELECT * FROM "user" WHERE user_id IN (:actor, :target) ORDER BY user_id FOR UPDATE""",
        ).bind("actor", actor).bind("target", target).mapTo(UserEntity::class.java).list().associateBy { it.userId }
        val admin = rows[actor]
        if (admin == null || admin.role != UserRole.ADMIN || !admin.activated || admin.banId != null) {
            throw MaaResultException(MaaStatusCode.MAA_PERMISSION_DENIED)
        }
        val user = rows[target] ?: throw MaaResultException(MaaStatusCode.MAA_USER_NOT_FOUND)
        if (user.role == UserRole.ADMIN) throw MaaResultException(MaaStatusCode.MAA_PERMISSION_DENIED)
        return user
    }
}
