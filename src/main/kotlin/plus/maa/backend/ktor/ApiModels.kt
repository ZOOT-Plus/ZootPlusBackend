package plus.maa.backend.ktor

import io.swagger.v3.oas.annotations.media.Schema
import jakarta.validation.constraints.Email
import jakarta.validation.constraints.Max
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.NotEmpty
import jakarta.validation.constraints.NotNull
import jakarta.validation.constraints.Pattern
import jakarta.validation.constraints.Positive
import jakarta.validation.constraints.PositiveOrZero
import jakarta.validation.constraints.Size
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNamingStrategy
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.time.Instant
import java.time.LocalDateTime
import kotlin.reflect.KType
import kotlin.reflect.KTypeParameter
import kotlin.reflect.full.createType
import kotlin.reflect.full.findAnnotation
import kotlin.reflect.full.memberProperties
import kotlin.reflect.full.primaryConstructor
import kotlin.reflect.full.superclasses
import kotlin.reflect.full.withNullability
import kotlin.reflect.jvm.javaField
import kotlin.reflect.jvm.javaGetter
import kotlin.reflect.jvm.jvmErasure
import kotlin.reflect.typeOf

internal class ApiModels {
    private val components = linkedMapOf<String, JsonObject>()
    val schemas: Map<String, JsonObject> get() = components

    fun schema(type: KType): JsonObject = buildJsonObject { describe(type) }

    private fun JsonObjectBuilder.describe(type: KType, meta: Schema? = null) {
        val klass = type.jvmErasure
        fun typed(kind: String, format: String? = null) {
            if (type.isMarkedNullable) put("type", Json.encodeToJsonElement(listOf(kind, "null"))) else put("type", kind)
            if (format != null) put("format", format)
        }

        when (klass) {
            Unit::class -> Unit

            String::class -> typed("string")

            Boolean::class -> typed("boolean")

            Int::class -> typed("integer", "int32")

            Long::class -> typed("integer", "int64")

            Double::class -> typed("number", "double")

            Instant::class, LocalDateTime::class -> typed("string", "date-time")

            List::class -> {
                typed("array")
                // 旧契约只保留列表本身的可空性。
                put("items", schema(type.arguments.single().type!!.withNullability(false)))
            }

            Map::class -> {
                typed("object")
                put("additionalProperties", schema(type.arguments.last().type!!))
            }

            else -> if (klass.java.isEnum && meta?.enumAsRef != true) {
                typed("string")
                metadata(klass.findAnnotation<Schema>())
                put("enum", Json.encodeToJsonElement(klass.java.enumConstants.map { (it as Enum<*>).name }))
            } else {
                val name = register(type)
                val variants = klass.sealedSubclasses.sortedBy { it.simpleName }
                when {
                    variants.isNotEmpty() -> put("oneOf", JsonArray(variants.map { ref(it.simpleName!!) }))
                    type.isMarkedNullable -> put("oneOf", JsonArray(listOf(ref(name), buildJsonObject { put("type", "null") })))
                    else -> put("\$ref", "#/components/schemas/$name")
                }
            }
        }
        metadata(meta)
    }

    private fun register(type: KType): String {
        val name = type.componentName()
        if (name !in components) {
            // 父类的 discriminator 和子类的 allOf 互相引用。
            components[name] = JsonObject(emptyMap())
            components[name] = if (type.jvmErasure.java.isEnum) schema(type.withNullability(false)) else model(type)
        }
        return name
    }

    private fun model(type: KType): JsonObject = buildJsonObject {
        val klass = type.jvmErasure
        val parent = klass.superclasses.firstOrNull { it.isSealed }
        val inherited = parent?.memberProperties.orEmpty().associateBy { it.name }
        val parameters = klass.primaryConstructor?.parameters.orEmpty().associateBy { it.name }
        val methods = klass.java.declaredMethods
        val fields = klass.memberProperties.sortedBy { parameters[it.name]?.index ?: methods.indexOf(it.javaGetter) }
        val required = sortedSetOf<String>()
        val properties = buildJsonObject {
            for (property in fields) {
                val name = property.name
                val fieldType = property.returnType.resolve(type) ?: continue
                val annotations = property.javaField?.annotations.orEmpty()
                val meta = annotations.filterIsInstance<Schema>().firstOrNull()
                    ?: property.getter.findAnnotation<Schema>() ?: inherited[name]?.getter?.findAnnotation<Schema>()
                val mandatory = when (meta?.requiredMode) {
                    Schema.RequiredMode.REQUIRED -> true
                    Schema.RequiredMode.NOT_REQUIRED -> false
                    else -> parameters[name]?.isOptional == false || annotations.any { it is NotNull || it is NotBlank || it is NotEmpty }
                }
                if (mandatory) required.add(name)

                val key = snakeCase(name)
                val field = buildJsonObject {
                    describe(fieldType, meta)
                    constraints(annotations, fieldType)
                }
                // 旧文档把 isRead 构造参数和布尔 getter 识别为两个属性。
                if (fieldType.jvmErasure == Boolean::class && key.startsWith("is_")) {
                    put(key, JsonObject(field + ("writeOnly" to JsonPrimitive(true))))
                    put(key.removePrefix("is_"), field)
                } else {
                    put(key, field)
                }
            }
            if (klass.isSealed) {
                put("type", schema(typeOf<String>()))
                required.add("type")
            }
        }

        fun JsonObjectBuilder.body() {
            put("type", "object")
            metadata(klass.findAnnotation<Schema>())
            put("properties", properties)
        }
        if (parent == null) {
            body()
        } else {
            put("allOf", JsonArray(listOf(ref(register(parent.createType())), buildJsonObject { body() })))
        }
        if (klass.isSealed) {
            putJsonObject("discriminator") {
                put("propertyName", "type")
                putJsonObject("mapping") {
                    for (variant in klass.sealedSubclasses) {
                        val tag = variant.findAnnotation<SerialName>()!!.value
                        put(tag, "#/components/schemas/${register(variant.createType())}")
                    }
                }
            }
        }
        if (required.isNotEmpty()) put("required", Json.encodeToJsonElement(required.map(::snakeCase)))
    }

    private fun JsonObjectBuilder.metadata(schema: Schema?) {
        if (schema == null) return
        if (schema.title.isNotEmpty()) put("title", schema.title)
        if (schema.description.isNotEmpty()) put("description", schema.description)
    }

    private fun JsonObjectBuilder.constraints(annotations: Array<out Annotation>, type: KType) {
        val size = annotations.filterIsInstance<Size>().firstOrNull()
        val suffix = if (type.jvmErasure == String::class) "Length" else "Items"
        if (size != null) {
            put("min$suffix", size.min)
            put("max$suffix", size.max)
        } else if (annotations.any { it is NotBlank || it is NotEmpty }) {
            put("min$suffix", 1)
        }
        for (annotation in annotations) {
            when (annotation) {
                is Email -> put("format", "email")
                is Max -> put("maximum", annotation.value)
                is Positive -> put("exclusiveMinimum", 0)
                is PositiveOrZero -> put("minimum", 0)
                is Pattern -> put("pattern", annotation.regexp)
                else -> annotation.annotationClass.findAnnotation<Pattern>()?.let { put("pattern", it.regexp) }
            }
        }
    }

    private fun KType.resolve(owner: KType): KType? {
        val parameter = classifier
        if (parameter is KTypeParameter) {
            // MaaResult<*> 的星投影表示根接口没有 data。
            val actual = owner.arguments[owner.jvmErasure.typeParameters.indexOf(parameter)].type ?: return null
            return if (isMarkedNullable) actual.withNullability(true) else actual
        }
        if (arguments.isEmpty() || owner.arguments.isEmpty()) return this
        val args = arguments.map { it.copy(type = it.type?.resolve(owner) ?: return null) }
        return jvmErasure.createType(args, isMarkedNullable)
    }

    private fun KType.componentName(): String =
        jvmErasure.javaObjectType.simpleName + arguments.joinToString("") { it.type?.componentName().orEmpty() }

    private fun ref(name: String) = buildJsonObject { put("\$ref", "#/components/schemas/$name") }

    @OptIn(ExperimentalSerializationApi::class)
    private fun snakeCase(name: String) = JsonNamingStrategy.SnakeCase.serialNameForJson(JsonObject.serializer().descriptor, 0, name)
}
