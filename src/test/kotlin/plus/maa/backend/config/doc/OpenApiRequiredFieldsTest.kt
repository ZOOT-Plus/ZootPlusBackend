package plus.maa.backend.config.doc

import io.swagger.v3.core.converter.ModelConverters
import io.swagger.v3.oas.models.Components
import io.swagger.v3.oas.models.OpenAPI
import io.swagger.v3.oas.models.media.Schema
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import org.springdoc.core.customizers.KotlinxSerializationRequiredPropertyCustomizer
import org.springdoc.core.properties.SpringDocConfigProperties
import org.springdoc.core.providers.ObjectMapperProvider
import org.springframework.boot.info.BuildProperties
import plus.maa.backend.config.SerializationConfig
import plus.maa.backend.config.external.MaaCopilotProperties
import plus.maa.backend.controller.request.copilotset.CopilotSetUpdateReq
import plus.maa.backend.controller.response.MaaResult
import plus.maa.backend.controller.response.copilot.ArkLevelInfo
import plus.maa.backend.controller.response.copilot.ArkLevelInfoV2
import plus.maa.backend.controller.response.copilot.CopilotInfo
import java.util.Properties
import kotlin.reflect.jvm.javaType
import kotlin.reflect.typeOf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class OpenApiRequiredFieldsTest {
    private val converters = ModelConverters(true).apply {
        addConverter(KotlinxSerializationRequiredPropertyCustomizer(ObjectMapperProvider(SpringDocConfigProperties())))
    }

    @Serializable
    private data class Names(val videoURL2Path: String, val userID: String)

    @Test
    fun `properties and required names match JSON for acronyms and digits`() {
        val schema = Schema<Any>()
        for (name in listOf("videoURL2Path", "userID")) {
            schema.addProperty(name, Schema<String>())
            schema.addRequiredItem(name)
        }
        val api = OpenAPI().components(Components().addSchemas("Names", schema))
        val config = SpringDocConfig(MaaCopilotProperties(), BuildProperties(Properties()))
        config.enforceSnakeCasePropertyNaming().customise(api)
        val names = SerializationConfig().kotlinJson().encodeToJsonElement(Names("url", "42")).jsonObject.keys
        assertEquals(names, schema.properties.keys)
        assertEquals(names, schema.required.toSet())
    }

    @Test
    fun `copilot set updates only require an id`() {
        val schema = converters.readAllAsResolvedSchema(CopilotSetUpdateReq::class.java).schema
        assertEquals(listOf("id"), schema.required)
    }

    @Test
    fun `response envelopes only require a status code`() {
        val schema = converters.readAllAsResolvedSchema(typeOf<MaaResult<String>>().javaType).schema
        assertEquals(listOf("statusCode"), schema.required)
    }

    @Test
    fun `level dimensions are required only in v1`() {
        val v1 = converters.readAllAsResolvedSchema(ArkLevelInfo::class.java).schema
        val v2 = converters.readAllAsResolvedSchema(ArkLevelInfoV2::class.java).schema
        val dimensions = setOf("width", "height")
        assertTrue(v1.required.containsAll(dimensions))
        assertTrue(v2.required.none { it in dimensions })
    }

    @Test
    fun `copilot ratings and visibility are required even at their defaults`() {
        val schema = converters.readAllAsResolvedSchema(CopilotInfo::class.java).schema
        assertTrue(schema.required.containsAll(listOf("like", "dislike", "ratingLevel", "ratingRatio", "status")))
    }
}
