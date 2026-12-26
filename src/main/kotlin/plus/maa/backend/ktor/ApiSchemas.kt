package plus.maa.backend.ktor

import io.ktor.openapi.JsonSchema
import io.ktor.openapi.JsonType
import io.ktor.openapi.KotlinxSerializerJsonSchemaInference
import io.ktor.openapi.Parameters
import io.ktor.openapi.jsonSchema
import io.swagger.v3.oas.annotations.media.Schema
import jakarta.validation.constraints.Max
import plus.maa.backend.common.serialization.defaultJson
import plus.maa.backend.controller.request.copilot.CopilotQueriesRequest
import kotlin.reflect.KType
import kotlin.reflect.full.findAnnotation
import kotlin.reflect.full.memberProperties
import kotlin.reflect.jvm.javaField
import kotlin.reflect.jvm.jvmErasure

internal val inference = KotlinxSerializerJsonSchemaInference(defaultJson.serializersModule)

// 查询串的可选参数和数组元素都不声明 JSON null。
private fun JsonSchema.queryType(field: KType): JsonSchema = copy(
    type = (type as? JsonSchema.SchemaType.AnyOf)?.types?.single { it != JsonType.NULL } ?: type,
    description = field.jvmErasure.findAnnotation<Schema>()?.description ?: description,
    format = when (field.jvmErasure) {
        Int::class -> "int32"
        Long::class -> "int64"
        else -> format
    },
    items = items?.mapValue { it.queryType(field.arguments.single().type!!) },
)

internal fun Parameters.Builder.copilotQueryParameters() {
    val schema = inference.jsonSchema<CopilotQueriesRequest>()
    val fields = CopilotQueriesRequest::class.memberProperties.associateBy { it.name }
    for ((name, ref) in schema.properties.orEmpty()) {
        val field = fields.getValue(name)
        val max = field.javaField?.getAnnotation(Max::class.java)
        query(name) {
            this.schema = checkNotNull(ref.valueOrNull()).queryType(field.returnType).copy(maximum = max?.value?.toDouble())
        }
    }
}
