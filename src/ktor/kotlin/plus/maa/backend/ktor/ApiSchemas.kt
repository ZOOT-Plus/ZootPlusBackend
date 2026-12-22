package plus.maa.backend.ktor

import io.ktor.http.ContentType
import io.ktor.openapi.JsonSchema
import io.ktor.openapi.JsonSchemaDiscriminator
import io.ktor.openapi.JsonType
import io.ktor.openapi.KotlinxSerializerJsonSchemaInference
import io.ktor.openapi.Parameters
import io.ktor.openapi.ReferenceOr
import io.ktor.openapi.Response
import io.ktor.openapi.jsonSchema
import io.swagger.v3.oas.annotations.media.Schema
import jakarta.validation.constraints.Max
import kotlinx.serialization.SerialName
import plus.maa.backend.common.serialization.defaultJson
import plus.maa.backend.controller.request.copilot.CopilotCUDRequest
import plus.maa.backend.controller.request.copilot.CopilotQueriesRequest
import plus.maa.backend.controller.request.copilot.PrtsCUDRequest
import plus.maa.backend.controller.request.copilot.VideoCUDRequest
import plus.maa.backend.controller.response.MaaResult
import kotlin.reflect.KClass
import kotlin.reflect.KType
import kotlin.reflect.full.findAnnotation
import kotlin.reflect.full.memberProperties
import kotlin.reflect.typeOf

private val inference = KotlinxSerializerJsonSchemaInference(defaultJson.serializersModule) {
    when (it.serialName) {
        "Instant", "LocalDateTime" -> "date-time"
        else -> null
    }
}

internal inline fun <reified T : Any> Response.Builder.result(message: String) {
    description = message
    ContentType.Any {
        schema = inference.jsonSchema<MaaResult<T>>().withMetadata(typeOf<MaaResult<T>>()).copy(title = "MaaResult${T::class.simpleName}")
    }
}

// kotlinx 描述符不含 JVM 数值宽度和 DTO 上显式声明的 Swagger 必填字段。
private fun JsonSchema.withMetadata(type: KType): JsonSchema {
    val klass = type.classifier as KClass<*>
    val format = when (klass) {
        Int::class -> "int32"
        Long::class -> "int64"
        Double::class -> "double"
        else -> format
    }
    val fields = klass.java.declaredFields.associateBy { it.name }
    val required = required.orEmpty().toMutableSet()
    val props = properties?.mapValues { (name, ref) ->
        val field = fields.getValue(name)
        val annotation = field.getAnnotation(Schema::class.java)
        if (annotation?.requiredMode == Schema.RequiredMode.REQUIRED) required.add(name)
        val child = if (klass == MaaResult::class && name == "data") {
            type.arguments.single().type!!
        } else {
            klass.memberProperties.single { it.name == name }.returnType
        }
        ref.mapValue { it.withMetadata(child) }
    }
    return copy(
        title = title?.let { klass.simpleName },
        description = klass.findAnnotation<Schema>()?.description ?: description,
        format = format,
        properties = props,
        required = required.sorted().ifEmpty { null },
        items = items?.mapValue { it.withMetadata(type.arguments.single().type!!) },
    )
}

// 查询串的可选参数和数组元素都不声明 JSON null。
private fun JsonSchema.queryType(): JsonSchema = copy(
    type = (type as? JsonSchema.SchemaType.AnyOf)?.types?.single { it != JsonType.NULL } ?: type,
    items = items?.mapValue { it.queryType() },
)

internal fun Parameters.Builder.copilotQueryParameters() {
    val schema = inference.jsonSchema<CopilotQueriesRequest>().withMetadata(typeOf<CopilotQueriesRequest>())
    for ((name, ref) in schema.properties.orEmpty()) {
        val property = checkNotNull(ref.valueOrNull())
        val max = CopilotQueriesRequest::class.java.getDeclaredField(name).getAnnotation(Max::class.java)
        query(name) {
            this.schema = property.queryType().copy(maximum = max?.value?.toDouble())
        }
    }
}

private val uploads = listOf(PrtsCUDRequest::class, VideoCUDRequest::class)

internal fun copilotUploadSchema() = JsonSchema(oneOf = uploads.map { ReferenceOr.schema(it.simpleName!!) })

internal fun uploadComponents(): Map<String, JsonSchema> {
    val base = CopilotCUDRequest::class
    val status = CopilotCUDRequest::status.getter.findAnnotation<Schema>()!!.description
    val props = inference.jsonSchema<PrtsCUDRequest>().withMetadata(typeOf<PrtsCUDRequest>()).properties!!.toMutableMap()
    props["status"] = props.getValue("status").mapValue { it.copy(description = status) }
    val discriminator = uploads.associate {
        it.findAnnotation<SerialName>()!!.value to ReferenceOr.schema(it.simpleName!!).ref
    }
    val common = JsonSchema(
        type = JsonType.OBJECT,
        description = base.findAnnotation<Schema>()!!.description,
        discriminator = JsonSchemaDiscriminator("type", discriminator),
        properties = props + ("type" to ReferenceOr.value(JsonSchema(type = JsonType.STRING))),
        required = listOf("type"),
    )
    val content = ReferenceOr.value(JsonSchema(type = JsonType.STRING, minLength = 1))
    val child = JsonSchema(
        allOf = listOf(
            ReferenceOr.schema(base.simpleName!!),
            ReferenceOr.value(JsonSchema(type = JsonType.OBJECT, properties = props + ("content" to content))),
        ),
        required = listOf("content"),
    )
    return uploads.associate { it.simpleName!! to child } + (base.simpleName!! to common)
}
