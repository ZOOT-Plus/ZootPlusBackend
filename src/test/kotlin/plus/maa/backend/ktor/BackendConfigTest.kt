package plus.maa.backend.ktor

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.net.URI
import java.nio.file.Path
import java.time.Duration
import java.time.Instant
import kotlin.io.path.createDirectory
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class BackendConfigTest {
    @TempDir
    lateinit var directory: Path

    private fun load(vararg args: String, env: Map<String, String> = emptyMap()) = BackendConfig.load(args, env, directory)

    @Test
    fun productionProfileOverridesExternalBaseThenEnvironmentAndCommandLineWin() {
        directory.resolve("application.yml").writeText(
            $$"""
            server.port: 9000
            spring.datasource:
              url: jdbc:postgresql://${DB_HOST:localhost}:${DB_PORT:5432}/zoot
              username: ${USERNAME:postgres}
              password: ${SPRING_DATASOURCE_PASSWORD:}
              hikari:
                maximum-pool-size: 4
                connection-timeout: 1500ms
            maa-copilot:
              jwt.secret: ${IGNORED}
              info.title: Base
              mails: [{host: old}, {host: removed}]
            """.trimIndent(),
        )
        directory.resolve("application-prod.yml").writeText(
            $$"""
            server.port: 9001
            spring:
              flyway:
                baseline-on-migrate: true
                baseline-version: 3
              datasource.hikari.minimum-idle: 1
            maa-copilot:
              info:
                title: Production
                description: ${maa-copilot.info.title} backend
                frontend-domain: https://example.test
              jwt.standard-tokens-from: "2030-01-01T00:00:00Z"
              task-cron.ark-level: "0 0 5 * * ?"
              backup.token: ${BACKUP_TOKEN:}
              mail.notification: false
              mails:
                - host: smtp.example.test
                  pass: ${MAIL_PASSWORD}
                  starttls: false
            """.trimIndent(),
        )
        val env = mapOf(
            "SPRING_PROFILES_ACTIVE" to "dev",
            "SERVER_PORT" to "9002",
            "DB_HOST" to "127.0.0.1",
            "SPRING_DATASOURCE_HIKARI_MAXIMUMPOOLSIZE" to "5",
            "MAACOPILOT_JWT_SECRET" to "env",
            "MAA_COPILOT_CACHE_DEFAULT_EXPIRE" to "90",
            "MAIL_PASSWORD" to " secret ",
            "DEBUG_EMAIL_NO_SEND" to "TRUE",
        )
        val config = load("--spring.profiles.active=prod", "--server.port=8080", "--maa-copilot.jwt.secret=cli==", env = env)
        assertEquals(8080, config.port)
        assertTrue(config.noSend)
        assertTrue(config.baselineOnMigrate)
        assertEquals("3", config.baselineVersion)
        with(config.hikari) {
            assertEquals("jdbc:postgresql://127.0.0.1:5432/zoot", jdbcUrl)
            assertEquals("postgres", username)
            assertEquals("", password)
            assertEquals(5, maximumPoolSize)
            assertEquals(1, minimumIdle)
            assertEquals(1500, connectionTimeout)
        }
        with(config.properties) {
            assertEquals("Production", info.title)
            assertEquals("Production backend", info.description)
            assertEquals("https://example.test", info.frontendDomain)
            assertEquals("cli==", jwt.secret)
            assertEquals(Instant.parse("2030-01-01T00:00:00Z"), jwt.standardTokensFrom)
            assertEquals("0 0 5 * * ?", taskCron.arkLevel)
            assertEquals(90, cache.defaultExpire)
            assertEquals("", backup.token)
            assertFalse(mail.notification)
            assertEquals(" secret ", mails.single().pass)
            assertFalse(mails.single().starttls)
        }
    }

    @Test
    fun explicitFileReplacesDefaultLocationsAndKeepsRedisUrlTlsAndTimeouts() {
        directory.resolve("application.yml").writeText("server.port: 9999")
        val file = directory.resolve("isolated config.yml")
        file.writeText(
            $$"""
            spring:
              datasource:
                url: ${DB_URL:jdbc:postgresql://localhost/zoot}
                username: postgres
                password: ""
                driver-class-name: org.postgresql.Driver
              data.redis:
                host: localhost
                port: 6380
                ssl.enabled: true
                timeout: 250ms
                connect-timeout: 3000
                database: 4
                password: " local "
            maa-copilot.jwt.secret: key
            """.trimIndent(),
        )
        val url = "rediss://user:pass@localhost:6381/2"
        val config = load("--spring.config.location=${file.toUri()}", env = mapOf("SPRING_DATA_REDIS_URL" to url))
        assertEquals(8848, config.port)
        assertEquals("jdbc:postgresql://localhost/zoot", config.hikari.jdbcUrl)
        assertEquals("org.postgresql.Driver", config.hikari.driverClassName)
        with(config.valkey) {
            assertEquals(URI(url), this.url)
            assertEquals("localhost", host)
            assertEquals(6380, port)
            assertEquals(4, database)
            assertEquals(" local ", password)
            assertTrue(ssl.enabled)
            assertEquals(Duration.ofMillis(250), timeout)
            assertEquals(Duration.ofSeconds(3), connectTimeout)
        }
    }

    @Test
    fun environmentCanSelectProfileUnderConfigDirectory() {
        directory.resolve("config").createDirectory().resolve("application-prod.yaml").writeText(
            """
            server.address: 127.0.0.1
            logging.file.name: custom.log
            spring.data.redis.timeout: PT1S
            """.trimIndent(),
        )
        val config = load(
            env = mapOf(
                "SPRING_PROFILES_ACTIVE" to "prod",
                "SPRING_DATASOURCE_URL" to "jdbc:postgresql://localhost/zoot",
                "SPRING_DATASOURCE_USERNAME" to "user",
                "SPRING_DATASOURCE_PASSWORD" to "pass",
                "MAACOPILOT_JWT_SECRET" to "key",
            ),
        )
        assertEquals("127.0.0.1", config.host)
        assertEquals("custom.log", config.logFile)
        assertEquals(600L, config.properties.vcode.expire)
        assertEquals(60L, config.properties.cache.defaultExpire)
        assertEquals(Duration.ofSeconds(1), config.valkey.timeout)
        assertEquals("key", config.properties.jwt.secret)
    }

    @Test
    fun neverFallsBackToClasspathOrUsesUnresolvedSecrets() {
        val missing = assertFailsWith<IllegalArgumentException> { load("--spring.profiles.active=typo", "--maa-copilot.jwt.secret=key") }
        assertTrue("spring.datasource.url" in missing.message.orEmpty())
        assertFailsWith<IllegalArgumentException> { load("--spring.config.location=classpath:application.yml") }
        assertFailsWith<IllegalArgumentException> { load("--spring.config.location=file:missing.yml") }
        val db = arrayOf(
            "--spring.datasource.url=jdbc:postgresql://localhost/test",
            "--spring.datasource.username=user",
            "--spring.datasource.password=",
        )
        assertFailsWith<IllegalArgumentException> { load(*db) }
        for (secret in listOf("", "  ")) {
            assertFailsWith<IllegalArgumentException> { load(*db, "--maa-copilot.jwt.secret=$secret") }
        }
        assertFailsWith<IllegalStateException> { load(*db, $$"--maa-copilot.jwt.secret=${MISSING_JWT_SECRET}") }
        val invalid = assertFailsWith<IllegalArgumentException> {
            load(*db, "--maa-copilot.jwt.secret=key", "--spring.data.redis.url=redis://user:private password@localhost")
        }
        assertFalse("private password" in invalid.stackTraceToString())
    }

    @Test
    fun offlineTemplateBindsOnlyCopilotSettings() {
        val properties = BackendConfig.templateProperties()
        assertEquals("ZOOT Plus Backend API", properties.info.title)
        assertEquals("https://prts.plus", properties.info.frontendDomain)
        assertTrue(properties.backup.disabled)
        assertEquals(60, properties.cache.defaultExpire)
        assertEquals(listOf(25, 465), properties.mails.map { it.port })
    }
}
