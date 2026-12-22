package plus.maa.backend.ktor

import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import org.springframework.boot.context.properties.bind.Bindable
import org.springframework.boot.context.properties.bind.Binder
import org.springframework.boot.env.YamlPropertySourceLoader
import org.springframework.boot.info.BuildProperties
import org.springframework.core.env.StandardEnvironment
import org.springframework.core.io.ClassPathResource
import plus.maa.backend.config.external.MaaCopilotProperties
import java.io.File

fun main(args: Array<String>) {
    val env = StandardEnvironment()
    YamlPropertySourceLoader().load("template", ClassPathResource("application-template.yml")).forEach(env.propertySources::addLast)
    val properties = MaaCopilotProperties()
    Binder.get(env).bind("maa-copilot", Bindable.ofInstance(properties))
    val build = BuildProperties(buildInfo("META-INF/build-info.properties", "build."))
    val server = embeddedServer(CIO, port = 0) {}
    try {
        val routes = server.application.registerRoutes(properties.jwt.header)
        val output = File(args.single())
        output.parentFile.mkdirs()
        output.writeText(routes.apiSpec(properties, checkNotNull(build.version)))
    } finally {
        server.stop()
    }
}
