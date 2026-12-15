package plus.maa.backend.repository.ktorm

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import plus.maa.backend.repository.TestDbSupport
import java.time.LocalDateTime

class LocalDateTimeArgumentFactoryTest : TestDbSupport() {
    @Test
    fun builtInFactoryBindsLocalDateTimeMillisecondPrecision() {
        val ts = LocalDateTime.of(2025, 1, 2, 3, 4, 5, 678_000_000)
        insertFollow(1L, 2L, ts)

        val back = selectUpdatedAt(1L, 2L)
        assertEquals(ts, back, "内置工厂应能将 LocalDateTime 绑定到 timestamp(3) 列并正确读回")
    }

    /** PostgreSQL 的 timestamp(3) 会舍入到毫秒，而非截断。 */
    @Test
    fun builtInFactoryRoundsSubMillisByColumnPrecision() {
        val ts = LocalDateTime.of(2025, 1, 2, 3, 4, 5, 678_901_234)
        insertFollow(1L, 2L, ts)

        val back = selectUpdatedAt(1L, 2L)
        assertEquals(ts.withNano(679_000_000), back, "timestamp(3) 列应将纳秒四舍五入到毫秒")
    }

    @Test
    fun builtInFactoryBindsNullLocalDateTime() {
        jdbi.useHandle<Exception> { handle ->
            handle.createUpdate(
                """
                INSERT INTO site_message (receiver_id, sender_id, sender_name, type, title, content, read_at, created_at)
                VALUES (:receiverId, :senderId, :senderName, :type, :title, :content, :readAt, :createdAt)
                """.trimIndent(),
            )
                .bind("receiverId", 1L)
                .bind("senderId", 2L)
                .bind("senderName", "sys")
                .bind("type", "SYSTEM")
                .bind("title", "t")
                .bind("content", "c")
                .bind("readAt", null as LocalDateTime?)
                .bind("createdAt", LocalDateTime.of(2025, 1, 1, 0, 0, 0))
                .execute()
        }
        val readAt = jdbi.withHandle<LocalDateTime?, Exception> { handle ->
            handle.createQuery("SELECT read_at FROM site_message WHERE receiver_id = :id")
                .bind("id", 1L)
                .mapTo(LocalDateTime::class.java)
                .findFirst()
                .orElse(null)
        }
        assertEquals(null, readAt, "内置工厂应将 null LocalDateTime 绑定为 SQL NULL")
    }

    private fun insertFollow(userId: Long, followUserId: Long, updatedAt: LocalDateTime) {
        jdbi.useHandle<Exception> { handle ->
            handle.createUpdate(
                """
                INSERT INTO user_follow (user_id, follow_user_id, special_follow, updated_at)
                VALUES (:userId, :followUserId, false, :updatedAt)
                """.trimIndent(),
            )
                .bind("userId", userId)
                .bind("followUserId", followUserId)
                .bind("updatedAt", updatedAt)
                .execute()
        }
    }

    private fun selectUpdatedAt(userId: Long, followUserId: Long): LocalDateTime = jdbi.withHandle<LocalDateTime, Exception> { handle ->
        handle.createQuery("SELECT updated_at FROM user_follow WHERE user_id = :userId AND follow_user_id = :followUserId")
            .bind("userId", userId)
            .bind("followUserId", followUserId)
            .mapTo(LocalDateTime::class.java)
            .one()
    }
}
