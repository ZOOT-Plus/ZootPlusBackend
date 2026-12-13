package plus.maa.openapi

import org.springdoc.core.configuration.SpringDocConfiguration
import org.springdoc.core.configuration.SpringDocJavadocConfiguration
import org.springdoc.core.configuration.SpringDocKotlinConfiguration
import org.springdoc.core.configuration.SpringDocKotlinxConfiguration
import org.springdoc.core.configuration.SpringDocSecurityConfiguration
import org.springdoc.core.properties.SpringDocConfigProperties
import org.springdoc.webmvc.core.configuration.SpringDocWebMvcConfiguration
import org.springframework.boot.autoconfigure.ImportAutoConfiguration
import org.springframework.boot.autoconfigure.info.ProjectInfoAutoConfiguration
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.boot.env.YamlPropertySourceLoader
import org.springframework.context.annotation.AnnotatedBeanDefinitionReader
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider
import org.springframework.context.annotation.Import
import org.springframework.core.io.ClassPathResource
import org.springframework.core.type.filter.AnnotationTypeFilter
import org.springframework.mock.web.MockServletContext
import org.springframework.objenesis.SpringObjenesis
import org.springframework.stereotype.Controller
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import org.springframework.web.context.support.GenericWebApplicationContext
import org.springframework.web.servlet.config.annotation.EnableWebMvc
import plus.maa.backend.config.SerializationConfig
import plus.maa.backend.config.doc.SpringDocConfig
import plus.maa.backend.config.external.MaaCopilotProperties
import plus.maa.backend.handler.GlobalExceptionHandler
import java.io.File

@EnableWebMvc
@EnableConfigurationProperties(MaaCopilotProperties::class)
@Import(SpringDocConfig::class, SerializationConfig::class, GlobalExceptionHandler::class)
@ImportAutoConfiguration(
    ProjectInfoAutoConfiguration::class,
    SpringDocConfiguration::class,
    SpringDocConfigProperties::class,
    SpringDocJavadocConfiguration::class,
    SpringDocKotlinConfiguration::class,
    SpringDocKotlinxConfiguration::class,
    SpringDocSecurityConfiguration::class,
    SpringDocWebMvcConfiguration::class,
)
private class OpenApiConfig

fun main(args: Array<String>) {
    GenericWebApplicationContext(MockServletContext()).use { context ->
        val sources = context.environment.propertySources
        YamlPropertySourceLoader().load("template", ClassPathResource("application-template.yml")).forEach(sources::addLast)
        AnnotatedBeanDefinitionReader(context).register(OpenApiConfig::class.java)

        // SpringDoc inspects controller metadata but never calls the endpoints or their services.
        val instances = SpringObjenesis()
        val scanner = ClassPathScanningCandidateComponentProvider(false)
        scanner.addIncludeFilter(AnnotationTypeFilter(Controller::class.java))
        for (bean in scanner.findCandidateComponents("plus.maa.backend")) {
            val type = Class.forName(bean.beanClassName!!)
            context.beanFactory.registerSingleton(type.name, instances.newInstance(type))
        }
        context.refresh()

        val mvc = MockMvcBuilders.webAppContextSetup(context).build()
        val response = mvc.perform(get("http://localhost:8848/v3/api-docs")).andReturn().response
        check(response.status == 200) { "OpenAPI returned HTTP ${response.status}" }
        val output = File(args.single())
        output.parentFile.mkdirs()
        output.writeBytes(response.contentAsByteArray)
    }
}
