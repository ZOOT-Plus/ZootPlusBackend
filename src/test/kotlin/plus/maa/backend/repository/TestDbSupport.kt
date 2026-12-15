package plus.maa.backend.repository

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres
import org.flywaydb.core.Flyway
import org.jdbi.v3.core.Jdbi
import org.jdbi.v3.core.kotlin.KotlinPlugin
import org.jdbi.v3.postgres.PostgresPlugin
import org.jdbi.v3.sqlobject.SqlObjectPlugin
import org.junit.jupiter.api.BeforeEach
import javax.sql.DataSource

/** 测试共享同一个 PostgreSQL 实例，每例开始前清表并重置序列，不能并行执行。 */
abstract class TestDbSupport {
    protected val jdbi: Jdbi
        get() = sharedJdbi

    protected val dataSource: DataSource
        get() = sharedDataSource

    @BeforeEach
    fun truncateAll() {
        sharedDataSource.connection.use { conn ->
            conn.createStatement().use { stmt ->
                stmt.execute(TRUNCATE_ALL_SQL)
            }
        }
    }

    private companion object {
        private val TRUNCATE_ALL_SQL =
            """
            TRUNCATE TABLE "user", user_follow, site_message, copilot, copilot_operator,
                comments_area, rating, copilot_set, ark_level, recommendation_snapshot
            RESTART IDENTITY CASCADE
            """.trimIndent()

        private val embeddedPostgres: EmbeddedPostgres by lazy {
            EmbeddedPostgres.builder().start().also { postgres ->
                Runtime.getRuntime().addShutdownHook(Thread { postgres.close() })
                migrateSchema(postgres)
            }
        }

        private val sharedDataSource: DataSource by lazy { embeddedPostgres.postgresDatabase }

        private val sharedJdbi: Jdbi by lazy {
            Jdbi.create(sharedDataSource)
                .installPlugin(SqlObjectPlugin())
                .installPlugin(KotlinPlugin())
                .installPlugin(PostgresPlugin())
        }

        private fun migrateSchema(postgres: EmbeddedPostgres) {
            Flyway.configure()
                .dataSource(postgres.postgresDatabase)
                .locations("classpath:db/migration")
                .load()
                .migrate()
            createFtsStandin(postgres)
        }

        /** 内嵌 PostgreSQL 没有 zhparser。simple 替身只验证全文检索 SQL 和参数绑定，不验证中文分词。 */
        private const val FTS_STANDIN_CREATE_SQL = "CREATE TEXT SEARCH CONFIGURATION chinese_zh (COPY = pg_catalog.simple)"

        private fun createFtsStandin(postgres: EmbeddedPostgres) {
            postgres.postgresDatabase.connection.use { conn ->
                conn.createStatement().use { it.execute(FTS_STANDIN_CREATE_SQL) }
            }
        }
    }
}
