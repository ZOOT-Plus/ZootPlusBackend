package plus.maa.backend.ktor

import io.ktor.openapi.JsonSchema
import io.ktor.openapi.JsonType
import io.ktor.openapi.Parameters
import io.ktor.openapi.ReferenceOr
import io.ktor.openapi.jsonSchema
import io.ktor.server.routing.Route
import io.ktor.server.routing.openapi.describe
import io.ktor.util.AttributeKey
import io.ktor.utils.io.ExperimentalKtorApi
import plus.maa.backend.controller.response.MaaResult
import plus.maa.backend.service.model.CommentStatus
import kotlin.reflect.KType
import kotlin.reflect.typeOf

internal data class Endpoint(val id: String, val result: KType?, val body: KType?, val bodyDescription: String?, val jwt: Boolean?)
internal val endpointKey = AttributeKey<Endpoint>("endpoint")

@OptIn(ExperimentalKtorApi::class)
internal inline fun <reified T> Route.doc(
    id: String,
    title: String?,
    responseText: String = "OK",
    status: Int? = null,
    description: String? = null,
    body: KType? = null,
    bodyDescription: String? = null,
    notFound: Boolean = false,
    jwt: Boolean? = null,
    result: KType? = typeOf<MaaResult<T>>(),
    crossinline params: Parameters.Builder.() -> Unit = {},
): Route {
    attributes.put(endpointKey, Endpoint(id, result, body, bodyDescription, jwt))
    return describe {
        operationId = id
        summary = title
        this.description = description
        parameters { params() }
        responses {
            if (status == null) default { this.description = responseText } else response(status) { this.description = responseText }
            if (notFound) response(404) { this.description = "Not Found" }
        }
    }
}

internal val longSchema = JsonSchema(type = JsonType.INTEGER, format = "int64")
internal inline fun <reified T> Parameters.Builder.param(
    name: String,
    required: Boolean = false,
    max: Int? = null,
    description: String? = null,
) {
    query(name) {
        this.required = required
        this.description = description
        schema = when (T::class) {
            CommentStatus::class -> inference.jsonSchema<CommentStatus>()
            String::class -> JsonSchema(type = JsonType.STRING)
            Long::class -> longSchema
            Boolean::class -> JsonSchema(type = JsonType.BOOLEAN)
            Int::class -> JsonSchema(type = JsonType.INTEGER, format = "int32", maximum = max?.toDouble())
            List::class -> JsonSchema(type = JsonType.ARRAY, items = ReferenceOr.value(longSchema))
            else -> error("Unsupported query type: ${T::class}")
        }
    }
}

internal fun Parameters.Builder.pathId(name: String = "id", text: String? = null) {
    path(name) {
        description = text
        required = true
        schema = longSchema
    }
}

internal fun Parameters.Builder.statusParams() {
    param<Long>("id", required = true)
    param<Boolean>("status", required = true)
}
