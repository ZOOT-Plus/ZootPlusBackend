package plus.maa.backend.repository

import org.junit.jupiter.api.Test
import plus.maa.backend.common.MaaResultException
import plus.maa.backend.common.MaaStatusCode
import plus.maa.backend.repository.entity.CopilotEntity
import plus.maa.backend.repository.entity.UserEntity
import plus.maa.backend.service.model.UserRole
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class UserModerationRepositoryTest : TestDbSupport() {
    @Test
    fun legacyActivationValuesDoNotGrantAdmin() {
        // A separate schema contains the minimal pre-V7 structure and real legacy rows.
        jdbi.useTransaction<Exception> { h ->
            h.execute("CREATE SCHEMA moderation_migration_test")
            h.execute("SET LOCAL search_path TO moderation_migration_test")
            h.execute("""CREATE TABLE "user" (user_id bigint PRIMARY KEY, status integer NOT NULL)""")
            h.execute("CREATE TABLE copilot (copilot_id bigint PRIMARY KEY)")
            h.execute("CREATE TABLE copilot_set (id bigint PRIMARY KEY)")
            h.execute("""INSERT INTO "user" VALUES (1, 0), (2, 1), (3, 2)""")
            h.execute(checkNotNull(javaClass.getResource("/db/migration/V7__user_role_and_moderation.sql")).readText())
            val roles = h.createQuery("""SELECT role FROM "user" ORDER BY user_id""").mapTo(String::class.java).list()
            val active = h.createQuery("""SELECT activated FROM "user" ORDER BY user_id""").mapTo(Boolean::class.java).list()
            assertEquals(listOf("USER", "USER", "USER"), roles)
            assertEquals(listOf(false, true, true), active)
            h.execute("DROP SCHEMA moderation_migration_test CASCADE")
        }
    }

    @Test
    fun uploadCannotInsertAfterBanAndRestoredCopilotAppearsInIncrementalBackup() {
        val users = UserRepository(jdbi)
        val repo = CopilotRepository(jdbi)
        val moderation = UserModerationRepository(jdbi)
        val admin = users.insertEntity(
            UserEntity(email = "admin@example.org", activated = true, role = UserRole.ADMIN, pwdUpdateTime = java.time.Instant.EPOCH),
        )
        val author = users.insertEntity(UserEntity(email = "user@example.org", activated = true, pwdUpdateTime = java.time.Instant.EPOCH))
        val oldTime = java.time.LocalDateTime.of(2020, 1, 1, 0, 0)
        val row = repo.insertEntity(CopilotEntity(uploaderId = author.userId, content = "{}", uploadTime = oldTime), verifyUploader = true)
        val since = java.time.LocalDateTime.now().minusMinutes(1)
        moderation.ban(admin.userId, author.userId, "spam")
        val error = assertFailsWith<MaaResultException> {
            repo.insertEntity(CopilotEntity(uploaderId = author.userId, content = "{}"), verifyUploader = true)
        }
        assertEquals(MaaStatusCode.MAA_USER_NOT_ENABLED, error.status)
        assertEquals(null, repo.findBackupPage(0, since, 10).single().content)
        moderation.unban(admin.userId, author.userId)
        val restored = repo.findById(row.copilotId)!!
        assertEquals(oldTime, restored.uploadTime)
        assertEquals(null, restored.deleteTime)
        assertEquals("{}", repo.findBackupPage(0, since, 10).single().content)
    }
}
