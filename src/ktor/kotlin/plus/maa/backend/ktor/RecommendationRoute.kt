package plus.maa.backend.ktor

import io.ktor.http.HttpHeaders
import io.ktor.openapi.GenericElement
import io.ktor.openapi.JsonSchema
import io.ktor.openapi.JsonType
import io.ktor.server.response.header
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import kotlinx.serialization.serializer
import plus.maa.backend.service.recommendation.RecommendationQuery
import plus.maa.backend.service.recommendation.RecommendationResult
import plus.maa.backend.service.recommendation.RecommendationScope

internal fun Route.recommendationRoute() {
    get("recommendations") {
        val params = call.request.queryValues()
        fun value(name: String) = params[name]?.first()
        val defaults = RecommendationQuery()
        val query = defaults.copy(
            days = params["days"]?.intValue() ?: defaults.days,
            scope = value("scope")?.enumValue<RecommendationScope>() ?: defaults.scope,
            stageId = value("stageId"),
            category = value("category"),
            activity = value("activity"),
            minOperationCount = params["minOperationCount"]?.intValue() ?: defaults.minOperationCount,
            includeClosed = value("includeClosed")?.booleanValue() ?: defaults.includeClosed,
            includeAlternatives = value("includeAlternatives")?.booleanValue() ?: defaults.includeAlternatives,
            includeUncertain = value("includeUncertain")?.booleanValue() ?: defaults.includeUncertain,
            coverage = value("coverage")?.let {
                it.toDoubleOrNull() ?: conversionFailure("double", "For input string: \"$it\"")
            } ?: defaults.coverage,
        )
        call.validate(query)
        call.response.header(HttpHeaders.CacheControl, "no-store")
        call.success { recommendations.recommend(query) }
    }.doc<RecommendationResult>("recommendations", "基于公开自动作业推荐干员养成", status = 200) {
        query("days") { schema = JsonSchema(type = JsonType.INTEGER, format = "int32", enum = options(0, 90, 180, 365)) }
        query("scope") {
            schema = JsonSchema(type = JsonType.STRING, enum = options(*RecommendationScope.entries.map { it.name }.toTypedArray()))
        }
        for (name in listOf("stageId", "category", "activity")) {
            query(name) { schema = JsonSchema(type = JsonType.STRING, minLength = 0, maxLength = 200) }
        }
        query("minOperationCount") { schema = JsonSchema(type = JsonType.INTEGER, format = "int32", enum = options(1, 5, 10)) }
        param<Boolean>("includeClosed")
        param<Boolean>("includeAlternatives")
        param<Boolean>("includeUncertain")
        query("coverage") { schema = JsonSchema(type = JsonType.NUMBER, format = "double", enum = options(0.6, 0.8, 0.9)) }
    }
}

private inline fun <reified T> options(vararg values: T) = values.map { GenericElement.encodeToElement(serializer<T>(), it) }
