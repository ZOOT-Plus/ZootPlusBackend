package plus.maa.backend.ktor

import io.ktor.http.ContentType
import io.ktor.server.http.content.staticResources
import io.ktor.server.response.respondText
import io.ktor.server.routing.RoutingRoot
import io.ktor.server.routing.get
import kotlinx.coroutines.withContext
import plus.maa.backend.config.external.MaaCopilotProperties

internal fun RoutingRoot.apiDocs(properties: MaaCopilotProperties, version: String) {
    val base = "META-INF/resources/webjars/scalar"
    val index = lazy {
        checkNotNull(javaClass.classLoader.getResourceAsStream("$base/index.html")).bufferedReader().use { it.readText() }
            .replace("__PAGE_TITLE__", "Scalar API Reference")
            .replace("__JS_BUNDLE_URL__", "/scalar/scalar.js")
            .replace("__CONFIGURATION__", """{"url":"/v3/api-docs"}""")
    }
    get("/scalar") { call.respondText(index.value, ContentType.Text.Html) }
    staticResources("/scalar", base)
    val spec by lazy { apiSpec(properties, version, "/") }
    get("/v3/api-docs") {
        call.respondText(withContext(call.services.blockingIo) { spec }, ContentType.Application.Json)
    }
}
