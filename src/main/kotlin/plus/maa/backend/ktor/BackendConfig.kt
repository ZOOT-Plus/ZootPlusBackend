package plus.maa.backend.ktor

import com.zaxxer.hikari.HikariConfig
import io.ktor.server.config.ApplicationConfig
import io.ktor.server.config.getAs
import io.ktor.server.config.tryGetString
import io.ktor.server.engine.CommandLineConfig
import plus.maa.backend.config.ValkeyConfig
import plus.maa.backend.config.external.MaaCopilotProperties
import java.io.File
import java.util.Properties

internal fun commandLineConfig(args: Array<String>): CommandLineConfig {
    val (paths, options) = args.partition { it.startsWith("-config=") }
    val file = if (args.isEmpty()) {
        File("application-local.conf")
    } else {
        // Ktor 会忽略不存在的文件，线上配置路径写错时必须停止启动。
        val explicit = paths.singleOrNull()?.substringAfter('=')?.let(::File)
        require(explicit?.extension == "conf" && explicit.isFile) { "请用 -config=路径 指定一个存在的外置 .conf 文件" }
        explicit
    }
    val cli = CommandLineConfig(arrayOf("-config=application.conf", "-config=${file.absolutePath}", *options.toTypedArray()))
    require(cli.engineConfig.connectors.all { it.port in 0..65535 }) { "监听端口无效" }
    return cli
}

class BackendConfig(config: ApplicationConfig) {
    val properties = config.config("zoot").getAs<MaaCopilotProperties>()
    val valkey = config.config("valkey").getAs<ValkeyConfig>()
    val compression = config.tryGetString("compression")?.toBooleanStrict() ?: true
    val apiDocsEnabled = config.tryGetString("apiDocs.enabled")?.toBooleanStrict() ?: true
    val noSend = config.tryGetString("debug.noSend")?.toBooleanStrict() ?: false
    val flywayEnabled = config.tryGetString("flyway.enabled")?.toBooleanStrict() ?: true
    val baselineOnMigrate = config.tryGetString("flyway.baselineOnMigrate")?.toBooleanStrict() ?: false
    val baselineVersion = config.tryGetString("flyway.baselineVersion") ?: "1"

    val hikari = HikariConfig(
        Properties().apply {
            val db = config.config("database")
            for (key in db.keys()) setProperty(key, db.property(key).getString())
        },
    ).apply {
        require(!jdbcUrl.isNullOrBlank()) { "缺少 database.jdbcUrl" }
        require(!username.isNullOrBlank()) { "缺少 database.username" }
        requireNotNull(password) { "缺少 database.password" }
    }
}
