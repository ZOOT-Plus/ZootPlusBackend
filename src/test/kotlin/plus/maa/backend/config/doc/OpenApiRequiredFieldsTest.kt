package plus.maa.backend.config.doc

import io.swagger.v3.core.converter.ModelConverters
import org.springdoc.core.customizers.KotlinxSerializationRequiredPropertyCustomizer
import org.springdoc.core.properties.SpringDocConfigProperties
import org.springdoc.core.providers.ObjectMapperProvider
import plus.maa.backend.controller.request.copilotset.CopilotSetUpdateReq
import plus.maa.backend.controller.response.MaaResult
import kotlin.reflect.jvm.javaType
import kotlin.reflect.typeOf
import kotlin.test.Test
import kotlin.test.assertEquals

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
}
