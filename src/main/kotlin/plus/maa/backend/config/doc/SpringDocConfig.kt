package plus.maa.backend.config.doc

import io.swagger.v3.oas.models.Components
import io.swagger.v3.oas.models.ExternalDocumentation
import io.swagger.v3.oas.models.OpenAPI
import io.swagger.v3.oas.models.info.Info
import io.swagger.v3.oas.models.info.License
import io.swagger.v3.oas.models.media.JsonSchema
import io.swagger.v3.oas.models.media.Schema
import io.swagger.v3.oas.models.security.SecurityScheme
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.JsonNamingStrategy
import kotlinx.serialization.json.JsonObject
import org.springdoc.core.customizers.OpenApiCustomizer
import org.springdoc.core.customizers.OperationCustomizer
import org.springframework.boot.info.BuildProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import plus.maa.backend.config.external.MaaCopilotProperties

@Configuration
class SpringDocConfig(
    properties: MaaCopilotProperties,
    private val buildProperties: BuildProperties,
) {
    private val info = properties.info
    private val jwt = properties.jwt

    // SpringDoc leaves decimal @Schema allowableValues as strings on query parameters.
    @Bean
    fun numericQueryEnums(): OperationCustomizer = OperationCustomizer { operation, _ ->
        operation.parameters.orEmpty().forEach { parameter ->
            val schema = parameter.schema as? JsonSchema ?: return@forEach
            if (parameter.`in` == "query" && schema.types?.contains("number") == true) {
                schema.`enum` = schema.`enum`?.map { if (it is String) it.toBigDecimal() else it }
            }
        }
        operation
    }

    @Bean
    fun emergencyLogistics(): OpenAPI = OpenAPI().apply {
        info(
            Info().apply {
                title(this@SpringDocConfig.info.title)
                description(this@SpringDocConfig.info.description)
                version(buildProperties.version)
                license(
                    License().apply {
                        name("GNU Affero General Public License v3.0")
                        url("https://www.gnu.org/licenses/agpl-3.0.html")
                    },
                )
            },
        )
        externalDocs(
            ExternalDocumentation().apply {
                description("GitHub repo")
                url("https://github.com/ZOOT-Plus/ZootPlusBackend")
            },
        )
        components(
            Components().apply {
                addSecuritySchemes(
                    SECURITY_SCHEME_JWT,
                    SecurityScheme().apply {
                        type(SecurityScheme.Type.HTTP)
                        scheme("bearer")
                        `in`(SecurityScheme.In.HEADER)
                        name(jwt.header)
                        val s =
                            "JWT Authorization header using the Bearer scheme. Raw head example: " +
                                "\"${jwt.header}: Bearer {token}\""
                        description(s)
                    },
                )
                addSecuritySchemes(
                    SECURITY_SCHEME_API_KEY,
                    SecurityScheme().apply {
                        type(SecurityScheme.Type.APIKEY)
                        name("X-API-Key")
                        `in`(SecurityScheme.In.HEADER)
                        description("X-API-Key: your API Key")
                    },
                )
            },
        )
    }

    // MaaResult<Nothing> otherwise makes typescript-fetch import a nonexistent Null model.
    @Bean
    fun removeMaaResultNullData(): OpenApiCustomizer = OpenApiCustomizer { api ->
        val schemas = api.components?.schemas ?: return@OpenApiCustomizer
        schemas["MaaResult"]?.properties?.remove("data")
    }

    // SpringDoc sees Jackson names, but kotlinx.serialization sends snake_case.
    @Bean
    fun enforceSnakeCasePropertyNaming(): OpenApiCustomizer = OpenApiCustomizer { api ->
        val schemas = api.components?.schemas ?: return@OpenApiCustomizer
        schemas.forEach { (_, schema) ->
            renamePropertiesToSnakeCase(schema)
        }
    }

    // Without a mapping, generators use class names instead of the wire values PRTS and VIDEO.
    @Bean
    fun addCopilotCudDiscriminatorMapping(): OpenApiCustomizer = OpenApiCustomizer { api ->
        val base = api.components?.schemas?.get("CopilotCUDRequest") ?: return@OpenApiCustomizer
        val disc = base.discriminator ?: return@OpenApiCustomizer
        if (disc.mapping.isNullOrEmpty()) {
            disc.mapping = linkedMapOf(
                "PRTS" to "#/components/schemas/PrtsCUDRequest",
                "VIDEO" to "#/components/schemas/VideoCUDRequest",
            )
        }
    }

    companion object {
        const val SECURITY_SCHEME_JWT: String = "Jwt"
        const val SECURITY_SCHEME_API_KEY: String = "API_Key"

        @OptIn(ExperimentalSerializationApi::class)
        private fun snakeCase(name: String) = JsonNamingStrategy.SnakeCase.serialNameForJson(JsonObject.serializer().descriptor, 0, name)

        private fun renamePropertiesToSnakeCase(schema: Schema<*>) {
            schema.properties?.let { props ->
                val renamed = LinkedHashMap<String, Schema<*>>()
                props.forEach { (name, propSchema) ->
                    renamed[snakeCase(name)] = propSchema
                    renamePropertiesToSnakeCase(propSchema)
                }
                schema.properties = renamed
            }

            schema.required?.let { required ->
                schema.required = required.map(::snakeCase)
            }

            schema.items?.let { renamePropertiesToSnakeCase(it) }

            schema.oneOf?.forEach { renamePropertiesToSnakeCase(it) }
            schema.anyOf?.forEach { renamePropertiesToSnakeCase(it) }
            schema.allOf?.forEach { renamePropertiesToSnakeCase(it) }
        }
    }
}
