package plus.maa.backend.config

import org.jdbi.v3.cache.caffeine.CaffeineCachePlugin
import org.jdbi.v3.core.Jdbi
import org.jdbi.v3.core.kotlin.KotlinPlugin
import org.jdbi.v3.core.statement.Slf4JSqlLogger
import org.jdbi.v3.postgres.PostgresPlugin
import org.jdbi.v3.sqlobject.SqlObjectPlugin
import javax.sql.DataSource

class JdbiConfig(val dataSource: DataSource) {
    fun jdbi(): Jdbi {
        return Jdbi.create(dataSource)
            .setSqlLogger(Slf4JSqlLogger())
            .installPlugin(SqlObjectPlugin())
            .installPlugin(KotlinPlugin())
            .installPlugin(PostgresPlugin())
            .installPlugin(CaffeineCachePlugin())
    }
}
