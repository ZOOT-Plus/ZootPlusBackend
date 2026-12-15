package plus.maa.backend.repository

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path

/** Spring Boot 4 将 Flyway 自动配置拆到独立模块，仅有 flyway-core 不会触发启动迁移。 */
class FlywayWiringTest {
    @Test
    fun flywayAutoConfigurationIsOnClasspath() {
        Class.forName("org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration")
    }

    @Test
    fun migrationVersionsAreSequentialFromOne() {
        val versions = Files.list(Path.of("src/main/resources/db/migration")).use { files ->
            files.map { it.fileName.toString() }
                .filter { it.startsWith("V") && it.endsWith(".sql") }
                .map { it.substringAfter("V").substringBefore("__").toInt() }
                .sorted()
                .toList()
        }
        assertTrue(versions.isNotEmpty())
        assertEquals((1..versions.size).toList(), versions)
    }
}
