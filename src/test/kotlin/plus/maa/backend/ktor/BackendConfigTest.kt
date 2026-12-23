package plus.maa.backend.ktor

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import plus.maa.backend.service.jwt.JwtService
import java.nio.file.Path
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

class BackendConfigTest {
    @TempDir
    lateinit var directory: Path

    private fun load(text: String): BackendConfig {
        val file = directory.resolve("production config.conf")
        file.writeText(text)
        val cli = commandLineConfig(arrayOf("-config=$file", "-port=9876"))
        return BackendConfig(cli.environment.config)
    }

    private val database = """
        database {
            jdbcUrl = "jdbc:postgresql://localhost/zoot"
            username = postgres
            password = ""
        }
    """.trimIndent()

    @Test
    fun externalHoconBindsDeploymentSettingsAndSecrets() {
        val config = load(
            """
            $database
            database.maximumPoolSize = 5
            database.connectionTimeout = 1500
            flyway { baselineOnMigrate = true, baselineVersion = "3" }
            debug.noSend = true
            valkey {
                url = "rediss://user:pass@localhost:6381/2"
                ssl = true
                timeout = 250
                connectTimeout = 3000
            }
            zoot {
                jwt.secret = "key=="
                jwt.standardTokensFrom = "2030-01-01T00:00:00Z"
                info.title = "Production"
                info.description = ${'$'}{zoot.info.title}" backend"
                info.frontendDomain = "https://example.test"
                taskCron.arkLevel = "0 0 5 * * ?"
                backup.token = "dedicated"
                mail.notification = false
                mails = [
                    { host = first, port = 25, pass = " secret ", starttls = false }
                    { host = second, port = 465, ssl = true }
                ]
            }
            """.trimIndent(),
        )
        assertTrue(config.noSend)
        assertTrue(config.baselineOnMigrate)
        assertEquals("3", config.baselineVersion)
        with(config.hikari) {
            assertEquals("jdbc:postgresql://localhost/zoot", jdbcUrl)
            assertEquals("postgres", username)
            assertEquals("", password)
            assertEquals(5, maximumPoolSize)
            assertEquals(1500, connectionTimeout)
        }
        with(config.valkey) {
            assertEquals("rediss://user:pass@localhost:6381/2", url)
            assertTrue(ssl)
            assertEquals(250, timeout)
            assertEquals(3000, connectTimeout)
        }
        with(config.properties) {
            assertEquals("Production backend", info.description)
            assertEquals("https://example.test", info.frontendDomain)
            assertEquals("key==", jwt.secret)
            assertEquals(Instant.parse("2030-01-01T00:00:00Z"), jwt.standardTokensFrom)
            assertEquals("0 0 5 * * ?", taskCron.arkLevel)
            assertEquals(60, cache.defaultExpire)
            assertEquals("dedicated", backup.token)
            assertFalse(mail.notification)
            assertEquals(listOf(25, 465), mails.map { it.port })
            assertEquals(" secret ", mails.first().pass)
            assertFalse(mails.first().starttls)
        }
    }

    @Test
    fun externalOverridesRetainUnspecifiedDefaultsInTheSameSection() {
        val file = directory.resolve("deploy.conf")
        file.writeText(
            """
            database.jdbcUrl = "jdbc:postgresql://localhost/production"
            database.password = "pass"
            zoot.jwt.secret = "key"
            zoot.info.frontendDomain = "https://test.example.com"
            zoot.backup.branch = "production"
            valkey.port = 6381
            """.trimIndent(),
        )
        val cli = commandLineConfig(arrayOf("-config=$file"))
        assertEquals(8848, cli.engineConfig.connectors.single().port)
        val config = BackendConfig(cli.environment.config)
        assertEquals("postgres", config.hikari.username)
        assertEquals("127.0.0.1", config.valkey.host)
        assertEquals(6381, config.valkey.port)
        assertNull(config.valkey.url)
        assertEquals("production", config.properties.backup.branch)
        assertEquals("https://test.example.com", config.properties.info.frontendDomain)
        assertEquals("pass", config.hikari.password)
        assertEquals("key", config.properties.jwt.secret)
        assertTrue(config.properties.backup.disabled)
        assertEquals("-", config.properties.taskCron.arkLevel)
        assertFalse(config.baselineOnMigrate)
    }

    @Test
    fun rejectsLegacyArgumentsMissingExplicitConfigAndInvalidPortBeforeConnecting() {
        assertFailsWith<IllegalArgumentException> { commandLineConfig(arrayOf("--spring.profiles.active=prod")) }
        assertFailsWith<IllegalArgumentException> { commandLineConfig(arrayOf("-config=$directory/missing.conf")) }
        val file = directory.resolve("invalid.conf")
        file.writeText("ktor.deployment.port = 65536")
        assertFailsWith<IllegalArgumentException> { commandLineConfig(arrayOf("-config=$file")) }
    }

    @Test
    fun rejectsMissingDataSourceAndMissingOrBlankSecrets() {
        assertFailsWith<IllegalArgumentException> { load("database.password = pass") }
        assertFailsWith<IllegalArgumentException> { load("database.jdbcUrl = \"jdbc:postgresql://localhost/zoot\"") }
        assertFailsWith<IllegalArgumentException> { JwtService(load(database).properties) }
        for (secret in listOf("", "  ")) {
            val settings = load("$database\nzoot.jwt.secret = \"$secret\"")
            assertFailsWith<IllegalArgumentException> { JwtService(settings.properties) }
        }
    }

    @Test
    fun invalidValkeyUrlDoesNotExposeCredentials() {
        val config = load("$database\nzoot.jwt.secret = key\nvalkey.url = \"redis://user:private password@localhost\"")
        val invalid = assertFailsWith<IllegalArgumentException> { config.valkey.valkey() }
        assertFalse("private password" in invalid.stackTraceToString())
    }
}
