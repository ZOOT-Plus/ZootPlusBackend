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
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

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
                            levels, v2, recommendations, levelTask, backup, properties.webhook.levelSyncApiKey, blockingIo,
                        ),
                    )
                }
                test()
            }
        }
    }

    @Test
    fun rootKeepsItsDelayedCamelCaseEnvelope() = withApi {
        startApplication()
        val start = TimeSource.Monotonic.markNow()
        val response = client.get("/")
        assertTrue(start.elapsedNow() >= 1.seconds)
        assertEquals(200, response.status.value)
        assertEquals("""{"statusCode":200,"message":"Maa Copilot Server is Running","data":null}""", response.bodyAsText())
    }

    @Test
    fun metadataRequestsRespectAuthenticationAndSkipBodyEtags() = withApi {
        val head = client.head("/arknights/level")
        assertEquals(200, head.status.value)
        assertEquals("", head.bodyAsText())
        assertEquals(null, head.headers[HttpHeaders.ETag])
        assertEquals("DENY", head.headers["X-Frame-Options"])
        assertEquals("nosniff", head.headers["X-Content-Type-Options"])
        assertEquals("GET,HEAD,OPTIONS", client.options("/version").headers[HttpHeaders.Allow])
        assertEquals(401, client.options("/copilot/upload").status.value)
    }

    @Test
    fun vendorJsonUsesTheSameDecoderAndMultipartIsRejected() = withApi {
        suspend fun send(type: String) = client.post("/user/refresh") {
            contentType(ContentType.parse(type))
            setBody("""{"refresh_token":"bad"}""")
        }.bodyAsText()
        assertEquals("""{"status_code":401}""", send("application/vnd.test+json"))
        assertTrue(send("multipart/form-data").contains(""""status_code":413"""))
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
        assertEquals(403, preflight("HEAD").status.value)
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
