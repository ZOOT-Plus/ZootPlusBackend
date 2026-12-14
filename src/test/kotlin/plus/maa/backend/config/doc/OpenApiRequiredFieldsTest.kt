package plus.maa.backend.config.doc

import io.swagger.v3.core.converter.ModelConverters
import org.springdoc.core.customizers.KotlinxSerializationRequiredPropertyCustomizer
import org.springdoc.core.properties.SpringDocConfigProperties
import org.springdoc.core.providers.ObjectMapperProvider
import plus.maa.backend.controller.request.copilotset.CopilotSetUpdateReq
import plus.maa.backend.controller.response.MaaResult
import plus.maa.backend.controller.response.copilot.ArkLevelInfo
import plus.maa.backend.controller.response.copilot.ArkLevelInfoV2
import plus.maa.backend.controller.response.copilot.CopilotInfo
import kotlin.reflect.jvm.javaType
import kotlin.reflect.typeOf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class OpenApiRequiredFieldsTest {
    private val converters = ModelConverters(true).apply {
        addConverter(KotlinxSerializationRequiredPropertyCustomizer(ObjectMapperProvider(SpringDocConfigProperties())))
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
