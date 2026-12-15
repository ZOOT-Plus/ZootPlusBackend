package plus.maa.backend.config

import org.jdbi.v3.cache.caffeine.CaffeineCachePlugin
import org.jdbi.v3.core.Jdbi
import org.jdbi.v3.core.kotlin.KotlinPlugin
import org.jdbi.v3.core.statement.Slf4JSqlLogger
import org.jdbi.v3.postgres.PostgresPlugin
import org.jdbi.v3.sqlobject.SqlObjectPlugin
import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import javax.sql.DataSource

/** Spring Boot 不会自动识别 Jdbi 对 Flyway 的依赖，必须显式指定初始化顺序。 */
@Configuration
class JdbiConfig(val dataSource: DataSource) {
    @Bean
    @DependsOnDatabaseInitialization
    fun jdbi(): Jdbi {
        return Jdbi.create(dataSource)
            .setSqlLogger(Slf4JSqlLogger())
            .installPlugin(SqlObjectPlugin())
            .installPlugin(KotlinPlugin())
            .installPlugin(PostgresPlugin())
            .installPlugin(CaffeineCachePlugin())
    }
}
