package plus.maa.backend.ktor

import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import io.ktor.server.routing.getAllRoutes
import io.ktor.server.routing.openapi.mapToPathItemsAndSchema
import io.swagger.v3.core.util.Json31
import io.swagger.v3.oas.models.Paths
import io.swagger.v3.oas.models.media.Schema
import io.swagger.v3.oas.models.servers.Server
import io.swagger.v3.oas.models.tags.Tag
import kotlinx.serialization.json.Json
import org.springframework.boot.context.properties.bind.Bindable
import org.springframework.boot.context.properties.bind.Binder
import org.springframework.boot.env.YamlPropertySourceLoader
import org.springframework.boot.info.BuildProperties
import org.springframework.core.env.StandardEnvironment
import org.springframework.core.io.ClassPathResource
import plus.maa.backend.config.doc.SpringDocConfig
import plus.maa.backend.config.external.MaaCopilotProperties
import java.io.File

fun main(args: Array<String>) {
    val env = StandardEnvironment()
    YamlPropertySourceLoader().load("template", ClassPathResource("application-template.yml")).forEach(env.propertySources::addLast)
    val properties = MaaCopilotProperties()
    Binder.get(env).bind("maa-copilot", Bindable.ofInstance(properties))
    val build = BuildProperties(buildInfo("META-INF/build-info.properties", "build."))
    val config = SpringDocConfig(properties, build)
    val api = config.emergencyLogistics().openapi("3.1.0")
        .addServersItem(Server().url("http://localhost:8848").description("Generated server url"))
        .addTagsItem(Tag().name("System").description("系统管理接口"))
        .addTagsItem(Tag().name("CopilotController").description("作业本体管理接口"))

    val server = embeddedServer(CIO, port = 0) {}
    val (paths, schemas) = try {
        server.application.registerRoutes(properties.jwt.header).getAllRoutes().asSequence().mapToPathItemsAndSchema()
    } finally {
        server.stop()
    }
    val mapper = Json31.mapper()
    api.paths = mapper.readValue(Json.encodeToString(paths), Paths::class.java)
    for (operation in api.paths.values.flatMap { it.readOperations() }) {
        if (operation.security.orEmpty().any { it.isEmpty() }) operation.security = null
        operation.parameters.orEmpty().forEach {
            it.required = it.required ?: false
            val schema = it.schema
            if (schema?.types?.contains("integer") == true) schema.maximum = schema.maximum?.setScale(0)
        }
    }
    for ((name, schema) in schemas + uploadComponents()) {
        api.components.addSchemas(name, mapper.readValue(Json.encodeToString(schema.copy(title = null)), Schema::class.java))
    }
    config.enforceSnakeCasePropertyNaming().customise(api)
    val output = File(args.single())
    output.parentFile.mkdirs()
    mapper.writeValue(output, api)
}
