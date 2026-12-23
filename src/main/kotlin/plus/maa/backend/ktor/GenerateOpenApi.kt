package plus.maa.backend.ktor

import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import plus.maa.backend.config.external.MaaCopilotProperties
import java.io.File

fun main(args: Array<String>) {
    val properties = MaaCopilotProperties()
    val version = buildInfo("META-INF/build-info.properties", "build.").getProperty("version")
    val server = embeddedServer(CIO, port = 0) {}
    try {
        val routes = server.application.registerRoutes(properties.jwt.header)
        val output = File(args.single())
        output.parentFile.mkdirs()
        output.writeText(routes.apiSpec(properties, checkNotNull(version)))
    } finally {
        server.stop()
    }
}
