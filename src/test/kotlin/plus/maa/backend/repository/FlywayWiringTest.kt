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
        val autoConfiguration = Class.forName("org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration")

        assertEquals("org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration", autoConfiguration.name)
    }

    @Test
    fun migrationFilesAreVersionedSequentiallyFromOne() {
        val migrations = migrationFileNames(Path.of("src/main/resources/db/migration"))
        assertTrue(migrations.isNotEmpty(), "迁移目录不应为空")

        assertEquals(
            (1..migrations.size).toList(),
            migrationVersions(migrations),
            "版本号应为从 1 开始的连续整数，实际 $migrations",
        )
        assertEquals(
            migrations.size,
            migrations.map { it.substringAfter("__") }.distinct().size,
            "迁移描述不得重复，实际 $migrations",
        )
    }

    @Test
    fun migrationOrderingHandlesDoubleDigitVersions() {
        // Flyway 按版本号数值排序，按文件名字典序会把 V10 排在 V2 前。
        val dir = Files.createTempDirectory("flyway-migrations").also { tmp ->
            listOf("V1__init.sql", "V2__add_column.sql", "V10__tenth.sql").forEach { name ->
                Files.createFile(tmp.resolve(name))
            }
        }
        try {
            val migrations = migrationFileNames(dir)

            assertEquals(
                listOf("V10__tenth.sql", "V1__init.sql", "V2__add_column.sql"),
                migrations.sorted(),
                "前提：文件名字典序确实把 V10 排在 V1/V2 之前（否则本测试失去意义）",
            )
            assertEquals(listOf(1, 2, 10), migrationVersions(migrations), "版本号必须按数值排序，不能按文件名")
        } finally {
            Files.walk(dir).sorted(Comparator.reverseOrder()).forEach(Files::delete)
        }
    }

    private fun migrationFileNames(dir: Path): List<String> = Files.list(dir).use { stream ->
        stream.map { it.fileName.toString() }
            .filter { it.startsWith("V") && it.endsWith(".sql") }
            .toList()
    }

    private fun migrationVersions(migrations: List<String>): List<Int?> = migrations
        .map { it.substringAfter("V").substringBefore("__").toIntOrNull() }
        .sortedBy { it }

    @Test
    fun updatedAtMigrationDoesNotDefaultTheColumn() {
        // 迁移注释本身提到了 default now()，只检查 SQL 语句。
        val sql = Files.readString(Path.of("src/main/resources/db/migration/V2__add_ark_level_updated_at.sql"))
            .lines()
            .joinToString("\n") { it.substringBefore("--") }

        assertTrue(
            sql.contains("add column if not exists updated_at timestamp(3)"),
            "updated_at 应为可空列且不带默认值，实际 SQL：$sql",
        )
        assertTrue(
            !sql.contains("default", ignoreCase = true),
            "不得给 updated_at 加默认值：存量行必须保持 NULL 以被回填识别，实际 SQL：$sql",
        )
    }
}
