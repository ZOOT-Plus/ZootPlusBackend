package plus.maa.backend.ktor

import io.ktor.server.routing.RoutingRoot
import io.ktor.server.routing.getAllRoutes
import io.ktor.server.routing.openapi.mapToPathItemsAndSchema
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import plus.maa.backend.config.external.MaaCopilotProperties

private val tags = linkedMapOf(
    "System" to "系统管理接口",
    "SiteMessage" to "站内信接口",
    "CopilotController" to "作业本体管理接口",
    "ArkLevelController" to "关卡数据管理接口",
    "CopilotSet" to "作业集相关接口",
    "CopilotUser" to "用户管理",
    "CommentArea" to "评论区管理接口",
    "UserFollow" to "用户关注管理接口",
)

internal fun RoutingRoot.apiSpec(properties: MaaCopilotProperties, version: String, origin: String = "http://localhost:8848"): String {
    val routes = getAllRoutes().filter { it.attributes.contains(endpointKey) }
    val endpoints = routes.associate { it.attributes[endpointKey].let { endpoint -> endpoint.id to endpoint } }
    val (paths, _) = routes.asSequence().mapToPathItemsAndSchema()
    val models = ApiModels()
    val operations = paths.mapValues { (_, item) ->
        JsonObject(
            Json.encodeToJsonElement(item).jsonObject.mapValues { (_, op) ->
                val id = op.jsonObject.getValue("operationId").jsonPrimitive.content
                op.jsonObject.withTypes(endpoints.getValue(id), models)
            },
        )
    }
    check(operations.values.sumOf { it.size } == routes.size && endpoints.size == routes.size)
    val header = properties.jwt.header
    return buildJsonObject {
        put("openapi", "3.1.0")
        putJsonObject("info") {
            put("title", properties.info.title)
            put("description", properties.info.description)
            put("version", version)
            putJsonObject("license") {
                put("name", "GNU Affero General Public License v3.0")
                put("url", "https://www.gnu.org/licenses/agpl-3.0.html")
            }
        }
        putJsonObject("externalDocs") {
            put("description", "GitHub repo")
            put("url", "https://github.com/ZOOT-Plus/ZootPlusBackend")
        }
        putJsonArray("servers") {
            add(
                buildJsonObject {
                    put("url", origin)
                    put("description", "Generated server url")
                },
            )
        }
        putJsonArray("tags") {
            for ((name, description) in tags) {
                add(
                    buildJsonObject {
                        put("name", name)
                        put("description", description)
                    },
                )
            }
        }
        put("paths", JsonObject(operations))
        putJsonObject("components") {
            put("schemas", JsonObject(models.schemas))
            putJsonObject("securitySchemes") {
                putJsonObject("Jwt") {
                    put("type", "http")
                    put("description", "JWT Authorization header using the Bearer scheme. Raw head example: \"$header: Bearer {token}\"")
                    put("name", header)
                    put("in", "header")
                    put("scheme", "bearer")
                }
                putJsonObject("API_Key") {
                    put("type", "apiKey")
                    put("description", "X-API-Key: your API Key")
                    put("name", "X-API-Key")
                    put("in", "header")
                }
            }
        }
    }.toString()
}

private fun JsonObject.withTypes(endpoint: Endpoint, models: ApiModels): JsonObject {
    val operation = toMutableMap()
    operation.remove("summary", JsonPrimitive(""))
    if (endpoint.jwt == false || operation["security"]?.jsonArray?.any { it.jsonObject.isEmpty() } == true) {
        operation.remove("security")
    }
    if (endpoint.jwt == true) operation["security"] = JsonArray(listOf(buildJsonObject { putJsonArray("Jwt") {} }))
    operation["parameters"]?.let { parameters ->
        operation["parameters"] = JsonArray(
            parameters.jsonArray.map {
                JsonObject(mapOf("required" to JsonPrimitive(false)) + it.jsonObject)
            },
        )
    }
    endpoint.body?.let { type ->
        operation["requestBody"] = buildJsonObject {
            endpoint.bodyDescription?.let { put("description", it) }
            put("required", true)
            putJsonObject("content") {
                putJsonObject("application/json") { put("schema", models.schema(type)) }
            }
        }
    }
    endpoint.result?.let { type ->
        operation["responses"] = JsonObject(
            getValue("responses").jsonObject.mapValues { (code, response) ->
                if (code == "404") {
                    response
                } else {
                    val content = buildJsonObject { putJsonObject("*/*") { put("schema", models.schema(type)) } }
                    JsonObject(response.jsonObject + ("content" to content))
                }
            },
        )
    }
    return JsonObject(operation)
}
