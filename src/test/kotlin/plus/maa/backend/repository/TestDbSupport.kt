package plus.maa.backend.repository

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres
import org.flywaydb.core.Flyway
import org.jdbi.v3.core.Jdbi
import org.jdbi.v3.core.kotlin.KotlinPlugin
import org.jdbi.v3.core.statement.SqlLogger
import org.jdbi.v3.core.statement.StatementContext
import org.jdbi.v3.postgres.PostgresPlugin
import org.jdbi.v3.sqlobject.SqlObjectPlugin
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import java.time.LocalDateTime

/** 测试共享同一个 PostgreSQL 实例，每例开始前清表并重置序列，不能并行执行。 */
abstract class TestDbSupport {
    protected val jdbi: Jdbi
        get() = sharedJdbi

    @BeforeEach
    fun truncateAll() {
        jdbi.useHandle<Exception> { it.execute(TRUNCATE_ALL_SQL) }
    }

    protected fun <T> assertSqlCount(expected: Int, action: () -> T): T = jdbi.withHandle<T, Exception> { handle ->
        var count = 0
        handle.setSqlLogger(
            object : SqlLogger {
                override fun logBeforeExecution(context: StatementContext) {
                    count++
                }
            },
        )
        action().also { assertEquals(expected, count) }
    }

    protected fun insertFollow(
        userId: Long,
        followUserId: Long,
        specialFollow: Boolean = false,
        updatedAt: LocalDateTime = LocalDateTime.of(2025, 1, 1, 0, 0),
    ) {
        jdbi.useHandle<Exception> {
            it.execute(
                "INSERT INTO user_follow (user_id, follow_user_id, special_follow, updated_at) VALUES (?, ?, ?, ?)",
                userId,
                followUserId,
                specialFollow,
                updatedAt,
            )
        }
    }

    private companion object {
        private val TRUNCATE_ALL_SQL =
            """
            TRUNCATE TABLE "user", user_follow, site_message, copilot, copilot_operator,
                comments_area, rating, copilot_set, ark_level, recommendation_snapshot, user_ban, user_ban_item
            RESTART IDENTITY CASCADE
            """.trimIndent()

        private val sharedJdbi: Jdbi by lazy {
            val postgres = EmbeddedPostgres.builder().start()
            Runtime.getRuntime().addShutdownHook(Thread { postgres.close() })
            Flyway.configure()
                .dataSource(postgres.postgresDatabase)
                .locations("classpath:db/migration")
                .load()
                .migrate()
            val db = Jdbi.create(postgres.postgresDatabase)
                .installPlugin(SqlObjectPlugin())
                .installPlugin(KotlinPlugin())
                .installPlugin(PostgresPlugin())
            // 内嵌 PostgreSQL 没有 zhparser，simple 只能验证检索 SQL 和参数绑定。
            db.useHandle<Exception> { it.execute("CREATE TEXT SEARCH CONFIGURATION chinese_zh (COPY = pg_catalog.simple)") }
            db
        }
    }
}
