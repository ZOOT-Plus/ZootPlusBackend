package plus.maa.backend.ktor

import com.zaxxer.hikari.HikariConfig
import plus.maa.backend.config.ValkeyConfig
import plus.maa.backend.config.external.MaaCopilotProperties
import plus.maa.backend.config.external.Mail
import tools.jackson.databind.JsonNode
import tools.jackson.databind.MapperFeature
import tools.jackson.dataformat.yaml.YAMLMapper
import java.io.InputStream
import java.net.URI
import java.nio.file.Path
import java.time.Duration
import kotlin.io.path.exists
import kotlin.io.path.extension
import kotlin.io.path.inputStream
import kotlin.io.path.isDirectory
import kotlin.io.path.nameWithoutExtension
import kotlin.time.toJavaDuration

class BackendConfig private constructor(values: Settings) {
    val host = values["server.address"] ?: "0.0.0.0"
    val port = values["server.port"]?.toInt() ?: 8848
    val compression = values.boolean("server.compression.enabled", true)
    val properties = values.copilot()
    val noSend = values.boolean("debug.email.no-send", false)
    val flywayEnabled = values.boolean("spring.flyway.enabled", true)
    val baselineOnMigrate = values.boolean("spring.flyway.baseline-on-migrate", false)
    val baselineVersion = values["spring.flyway.baseline-version"] ?: "1"
    val logFile = values["logging.file.name"] ?: "./logs/latest.log"
    val logMaxHistory = values["logging.logback.rollingpolicy.max-history"]?.toInt() ?: 14
    val logCleanHistoryOnStart = values.boolean("logging.logback.rollingpolicy.clean-history-on-start", true)

    init {
        require(port in 0..65535) { "server.port 无效" }
        require(properties.jwt.secret.isNotBlank()) { "maa-copilot.jwt.secret 不能为空" }
    }

    val valkey = ValkeyConfig().apply {
        host = values["spring.data.redis.host"] ?: host
        port = values["spring.data.redis.port"]?.toInt() ?: port
        username = values["spring.data.redis.username"]
        password = values["spring.data.redis.password"]
        database = values["spring.data.redis.database"]?.toInt() ?: database
        url = values["spring.data.redis.url"]?.takeIf(String::isNotBlank)?.let {
            val uri = runCatching { URI(it) }.getOrNull()
            require(uri?.scheme in setOf("redis", "rediss") && uri?.host != null) { "spring.data.redis.url 无效" }
            uri
        }
        ssl.enabled = values.boolean("spring.data.redis.ssl.enabled", ssl.enabled)
        timeout = values["spring.data.redis.timeout"]?.let(::duration) ?: timeout
        connectTimeout = values["spring.data.redis.connect-timeout"]?.let(::duration) ?: connectTimeout
    }

    private val url = requireNotNull(values["spring.datasource.url"]?.takeIf(String::isNotBlank)) {
        "请用外置配置或 --spring.datasource.url 指定数据库"
    }
    private val dbUser = requireNotNull(values["spring.datasource.username"]) { "缺少 spring.datasource.username" }
    private val dbPassword = requireNotNull(values["spring.datasource.password"]) { "缺少 spring.datasource.password" }

    // Hikari 会初始化 SLF4J，等入口设置完日志路径再创建。
    val hikari by lazy {
        HikariConfig().apply {
            jdbcUrl = this@BackendConfig.url
            username = dbUser
            password = dbPassword
            values["spring.datasource.driver-class-name"]?.let { driverClassName = it }
            fun option(name: String) = values["spring.datasource.hikari.$name"]
            option("pool-name")?.let { poolName = it }
            option("maximum-pool-size")?.let { maximumPoolSize = it.toInt() }
            option("minimum-idle")?.let { minimumIdle = it.toInt() }
            option("connection-timeout")?.let { connectionTimeout = duration(it).toMillis() }
            option("idle-timeout")?.let { idleTimeout = duration(it).toMillis() }
            option("validation-timeout")?.let { validationTimeout = duration(it).toMillis() }
            option("keepalive-time")?.let { keepaliveTime = duration(it).toMillis() }
            option("max-lifetime")?.let { maxLifetime = duration(it).toMillis() }
            option("initialization-fail-timeout")?.let { initializationFailTimeout = duration(it).toMillis() }
            option("leak-detection-threshold")?.let { leakDetectionThreshold = duration(it).toMillis() }
        }
    }

    companion object {
        fun load(args: Array<out String>, env: Map<String, String> = System.getenv(), directory: Path = Path.of(".")): BackendConfig {
            val settings = Settings()
            env.forEach(settings::set)
            for (name in System.getProperties().stringPropertyNames()) settings[name] = System.getProperty(name)
            for (arg in args) {
                if (arg.startsWith("--")) settings[arg.substringBefore('=').removePrefix("--")] = arg.substringAfter('=', "")
            }
            settings.readExternal(directory)
            return BackendConfig(settings)
        }

        fun templateProperties(): MaaCopilotProperties {
            val settings = Settings()
            checkNotNull(BackendConfig::class.java.getResourceAsStream("/application-template.yml")).use(settings::read)
            return settings.copilot()
        }
    }
}

private val yaml = YAMLMapper.builder().enable(MapperFeature.ACCEPT_CASE_INSENSITIVE_PROPERTIES).build()

private fun duration(text: String): Duration = text.toLongOrNull()?.let(Duration::ofMillis)
    ?: kotlin.time.Duration.parse(text).toJavaDuration()

// 外置 YAML 的连字符、驼峰键和 Spring 风格的环境变量共用同一查找键。
private fun key(name: String) = name.filterNot { it in "-_.[]" }.lowercase()

private val placeholder = Regex($$"""\$\{([^{}:]+)(?::([^{}]*))?}""")

private class Settings {
    private val variables = mutableMapOf<String, String>()
    private val overrides = mutableMapOf<String, String>()
    private val files = mutableMapOf<String, String>()

    operator fun set(name: String, value: String) {
        variables[name] = value
        overrides[key(name)] = value
    }

    fun readExternal(directory: Path) {
        // 运行时不回退到 classpath 的 application.yml，避免 Flyway 误连开发库。
        val location = get("spring.config.location")?.let {
            require(it.startsWith("file:")) { "spring.config.location 只支持外置 file: 路径" }
            directory.resolve(URI(it).schemeSpecificPart).also { path -> require(path.exists()) { "配置路径不存在: $path" } }
        }
        val base = if (location != null && !location.isDirectory()) {
            listOf(location)
        } else {
            val directories = location?.let(::listOf) ?: listOf(directory, directory.resolve("config"))
            directories.flatMap { listOf(it.resolve("application.yaml"), it.resolve("application.yml")) }
        }

        fun load(path: Path) {
            if (path.exists()) path.inputStream().use(::read)
        }
        base.forEach(::load)
        for (profile in get("spring.profiles.active").orEmpty().split(',').map(String::trim).filter(String::isNotEmpty)) {
            require(profile.matches(Regex("[a-zA-Z0-9_-]+"))) { "spring.profiles.active 无效" }
            for (path in base) load(path.resolveSibling("${path.nameWithoutExtension}-$profile.${path.extension}"))
        }
    }

    fun read(input: InputStream) {
        fun add(name: String, node: JsonNode) {
            when {
                node.isObject -> node.properties().forEach { (field, value) -> add("$name.$field", value) }

                node.isArray -> {
                    files.keys.removeIf { it.startsWith(key(name)) }
                    node.forEachIndexed { i, value -> add("$name[$i]", value) }
                }

                else -> files[key(name)] = if (node.isNull) "" else node.asString()
            }
        }
        add("", yaml.readTree(input))
    }

    operator fun get(name: String): String? {
        fun raw(key: String) = overrides[key] ?: files[key]
        var value = raw(key(name)) ?: return null
        repeat(16) {
            if (!placeholder.containsMatchIn(value)) return value
            value = placeholder.replace(value) { match ->
                val ref = match.groupValues[1]
                // 环境变量占位符按原名查找，避免 USERNAME 误读 JVM 的 user.name。
                val replacement = if ('.' in ref) raw(key(ref)) else variables[ref]
                replacement ?: match.groups[2]?.value ?: error("配置 $name 缺少占位符 $ref")
            }
        }
        error("配置 $name 的占位符嵌套过深或存在循环")
    }

    fun boolean(name: String, default: Boolean) = get(name)?.lowercase()?.toBooleanStrict() ?: default

    private fun section(name: String): Map<String, String> {
        val prefix = key(name)
        return (files.keys + overrides.keys).filter { it.startsWith(prefix) }
            .associate { it.removePrefix(prefix) to checkNotNull(get(it)) }
    }

    fun copilot() = MaaCopilotProperties().apply {
        fun bind(name: String, target: Any) = yaml.updateValue(target, section("maa-copilot.$name"))
        bind("jwt", jwt)
        bind("github", github)
        bind("info", info)
        bind("vcode", vcode)
        bind("cache", cache)
        bind("task-cron", taskCron)
        bind("backup", backup)
        bind("mail", mail)
        bind("sensitive-word", sensitiveWord)
        bind("copilot", copilot)
        bind("webhook", webhook)
        mails = buildList {
            while (true) {
                val mail = section("maa-copilot.mails[$size]")
                if (mail.isEmpty()) break
                add(yaml.updateValue(Mail(), mail))
            }
        }
    }
}
