package plus.maa.backend.repository

import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.server.config.ConfigLoader
import io.ktor.server.testing.testApplication
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import plus.maa.backend.config.JdbiConfig
import plus.maa.backend.ktor.configureBackend
import plus.maa.backend.repository.CopilotRepository
import plus.maa.backend.repository.entity.CopilotEntity
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.appendText
import kotlin.io.path.writeText
import kotlin.test.assertNotNull

class FlywayWiringTest {
    @Test
    fun ktorMigratesEmptyDatabaseAndServesExistingRowsAfterRestart(@TempDir directory: Path) {
        EmbeddedPostgres.builder().start().use { postgres ->
            val file = directory.resolve("test.conf")
            file.writeText(
                """
                database {
                    jdbcUrl = "${postgres.getJdbcUrl("postgres", "postgres")}"
                    username = postgres
                    password = ""
                }
                valkey.port = 1
                zoot.jwt.secret = test-key
                """.trimIndent(),
            )
            testApplication {
                environment { config = ConfigLoader.load(file.toString()) }
                application { configureBackend() }
                val spec = Json.parseToJsonElement(client.get("/v3/api-docs").bodyAsText()).jsonObject
                val paths = spec.getValue("paths").jsonObject
                fun security(path: String, method: String) =
                    paths.getValue(path).jsonObject.getValue(method).jsonObject["security"]?.jsonArray?.map { it.jsonObject.keys }?.toSet()
                val jwt = setOf("Jwt")
                assertEquals(null, security("/user/login", "post"))
                assertEquals(setOf(jwt), security("/user/batch", "get"))
                assertEquals(setOf(jwt), security("/copilot/ban", "get"))
                assertEquals(setOf(jwt, emptySet()), security("/comments/query", "get"))
                assertEquals(setOf(jwt, emptySet()), security("/comments/rating", "post"))
                val schemas = spec.getValue("components").jsonObject.getValue("schemas").jsonObject
                fun required(name: String) =
                    schemas.getValue(name).jsonObject.getValue("required").jsonArray.map { it.jsonPrimitive.content }
                assertEquals(listOf("id"), required("CopilotSetUpdateReq"))
                assertEquals(listOf("status_code"), required("MaaResultString"))
                assertTrue("rating_type" in required("CommentsInfo"))
                assertTrue("rating_type" in required("SubCommentsInfo"))
                assertTrue(required("ArkLevelInfo").containsAll(listOf("width", "height")))
                assertTrue(required("ArkLevelInfoV2").none { it == "width" || it == "height" })
                val upload = schemas.getValue("CopilotCUDRequest").jsonObject
                assertEquals(listOf("content", "id", "status", "type"), upload.getValue("properties").jsonObject.keys.toList())
                val discriminator = upload.getValue("discriminator").jsonObject
                assertEquals("type", discriminator.getValue("propertyName").jsonPrimitive.content)
                assertEquals(
                    mapOf("PRTS" to "#/components/schemas/PrtsCUDRequest", "VIDEO" to "#/components/schemas/VideoCUDRequest"),
                    discriminator.getValue("mapping").jsonObject.mapValues { it.value.jsonPrimitive.content },
                )
                assertTrue(required("CopilotInfo").containsAll(listOf("like", "dislike", "rating_level", "rating_ratio", "status")))
                assertTrue(client.get("/scalar").bodyAsText().contains("/v3/api-docs"))
                assertEquals(200, client.get("/scalar/scalar.js").status.value)
            }
            val repo = CopilotRepository(JdbiConfig(postgres.postgresDatabase).jdbi())
            repo.save(CopilotEntity(content = """{"text":"${"x".repeat(3000)}"}"""))
            file.appendText("\napiDocs.enabled = false")
            testApplication {
                environment { config = ConfigLoader.load(file.toString()) }
                application { configureBackend() }
                for (path in listOf("/scalar", "/scalar/scalar.js", "/v3/api-docs")) {
                    assertEquals(404, client.get(path).status.value, path)
                }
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
