package plus.maa.backend.repository

import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.server.testing.testApplication
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.mock.env.MockEnvironment
import plus.maa.backend.config.JdbiConfig
import plus.maa.backend.ktor.configureBackend
import plus.maa.backend.repository.entity.CopilotEntity
import plus.maa.backend.repository.ktorm.CopilotRepository
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertNotNull

class FlywayWiringTest {
    @Test
    fun ktorMigratesEmptyDatabaseAndServesExistingRowsAfterRestart() {
        EmbeddedPostgres.builder().start().use { postgres ->
            val env = MockEnvironment()
                .withProperty("spring.datasource.url", postgres.getJdbcUrl("postgres", "postgres"))
                .withProperty("spring.datasource.username", "postgres")
                .withProperty("spring.datasource.password", "")
                .withProperty("maa-copilot.jwt.secret", "test-key")
            testApplication {
                application { configureBackend(env) }
                startApplication()
            }
            val repo = CopilotRepository(JdbiConfig(postgres.postgresDatabase).jdbi())
            repo.save(CopilotEntity(content = """{"text":"${"x".repeat(3000)}"}"""))
            testApplication {
                application { configureBackend(env) }
                val plain = client.get("/copilot/query")
                assertTrue(plain.bodyAsText().contains("x".repeat(3000)))
                val tag = assertNotNull(plain.headers[HttpHeaders.ETag])
                val compressed = client.get("/copilot/query") { header(HttpHeaders.AcceptEncoding, "gzip") }
                assertEquals("gzip", compressed.headers[HttpHeaders.ContentEncoding])
                assertEquals(tag, compressed.headers[HttpHeaders.ETag])
                val cached = client.get("/copilot/query") {
                    header(HttpHeaders.AcceptEncoding, "gzip")
                    header(HttpHeaders.IfNoneMatch, tag)
                }
                assertEquals(304, cached.status.value)
                assertEquals("", cached.bodyAsText())
            }
        }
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
