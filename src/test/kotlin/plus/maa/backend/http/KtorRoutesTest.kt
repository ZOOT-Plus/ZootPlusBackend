package plus.maa.backend.http

import io.ktor.client.request.get
import io.ktor.client.request.head
import io.ktor.client.request.header
import io.ktor.client.request.options
import io.ktor.client.request.post
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.contentType
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.asCoroutineDispatcher
import org.junit.jupiter.api.Test
import plus.maa.backend.controller.response.MaaSystemInfo
import plus.maa.backend.ktor.Services
import plus.maa.backend.ktor.installApi
import java.util.concurrent.Executors
import kotlin.test.assertEquals

class KtorRoutesTest : RoutesContract() {
    private fun withApi(test: suspend ApplicationTestBuilder.() -> Unit) {
        Executors.newVirtualThreadPerTaskExecutor().asCoroutineDispatcher().use { blockingIo ->
            testApplication {
                application {
                    val info = properties.info
                    val system = MaaSystemInfo(info.title, info.description, version, git)
                    installApi(
                        properties.jwt.header,
                        Services(
                            system, jwt, service, users, email, sets, comments, follows, messages,
                            levels, v2, recommendations, levelTask, backup, webhookKey, blockingIo, localCaches, moderation,
                        ),
                    )
                }
                test()
            }
        }
    }

    @Test
    fun rootUsesTheApiEnvelope() = withApi {
        val response = client.get("/")
        assertEquals(200, response.status.value)
        assertEquals("""{"status_code":200,"message":"Maa Copilot Server is Running"}""", response.bodyAsText())
    }

    @Test
    fun headSkipsBodyEtagsAndKeepsSecurityHeaders() = withApi {
        val head = client.head("/arknights/level")
        assertEquals(200, head.status.value)
        assertEquals("", head.bodyAsText())
        assertEquals(null, head.headers[HttpHeaders.ETag])
        assertEquals("DENY", head.headers["X-Frame-Options"])
        assertEquals("nosniff", head.headers["X-Content-Type-Options"])
    }

    @Test
    fun unsupportedBodiesReturnBusinessErrors() = withApi {
        for (type in listOf(ContentType.Text.Plain, ContentType.MultiPart.FormData)) {
            val response = client.post("/user/refresh") {
                contentType(type)
                setBody("""{"refresh_token":"bad"}""")
            }
            Response(response.status.value, response.bodyAsText(), null, null).check(code = 400)
        }
    }

    @Test
    fun corsChecksUploadPreflightBeforeAuthentication() = withApi {
        val origin = "http://127.0.0.1:3000"
        suspend fun preflight(method: String) = client.options("/copilot/upload") {
            header(HttpHeaders.Origin, origin)
            header(HttpHeaders.AccessControlRequestMethod, method)
            header(HttpHeaders.AccessControlRequestHeaders, "content-type,authorization")
        }
        val response = preflight("POST")
        assertEquals(200, response.status.value)
        assertEquals(origin, response.headers[HttpHeaders.AccessControlAllowOrigin])
        assertEquals("true", response.headers[HttpHeaders.AccessControlAllowCredentials])
        assertEquals("3600", response.headers[HttpHeaders.AccessControlMaxAge])
        val headers = response.headers[HttpHeaders.AccessControlAllowHeaders]?.lowercase()?.split(", ")?.sorted()
        assertEquals(listOf("authorization", "content-type"), headers)
        assertEquals(403, preflight("TRACE").status.value)
    }

    override fun routes(test: suspend Http.() -> Unit) = withApi {
        val http = Http { path, token, body, etag ->
            val response = client.request(path) {
                if (body != null) {
                    method = HttpMethod.Post
                    contentType(ContentType.Application.Json)
                    setBody(body)
                }
                apiKey?.let { header("X-API-Key", it) }
                if (token != null) header(HttpHeaders.Authorization, "Bearer $token")
                if (etag != null) header(HttpHeaders.IfNoneMatch, etag)
            }
            Response(
                response.status.value,
                response.bodyAsText(),
                response.headers[HttpHeaders.ETag],
                response.headers[HttpHeaders.CacheControl],
            )
        }
        http.test()
    }
}
