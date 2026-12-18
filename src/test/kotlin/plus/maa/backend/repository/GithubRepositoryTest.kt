package plus.maa.backend.repository

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import plus.maa.backend.config.SerializationConfig
import plus.maa.backend.config.external.Github
import java.io.IOException
import java.net.InetSocketAddress
import java.net.http.HttpTimeoutException
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class GithubRepositoryTest {
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    private val base = "http://127.0.0.1:${server.address.port}"
    private val json = SerializationConfig().kotlinJson()
    private val repo = GithubRepository(json, base)

    @Volatile
    private lateinit var request: HttpExchange

    private fun respond(body: String, status: Int = 200) {
        server.createContext("/") { exchange ->
            request = exchange
            exchange.use {
                it.sendResponseHeaders(status, 0)
                it.responseBody.write(body.encodeToByteArray())
            }
        }
        server.start()
    }

    @AfterEach
    fun stop() {
        server.stop(0)
        repo.close()
    }

    @Test
    fun testGetTrees() = runBlocking<Unit> {
        respond("""{"sha":"root","url":"url","tree":[{"path":"resource","mode":"040000","type":"tree","sha":"dir","url":"url"}]}""")
        assertEquals("resource", repo.getTrees("Bearer test", "root").tree.single().path)
        assertEquals("GET", request.requestMethod)
        assertEquals("/repos/MaaAssistantArknights/MaaAssistantArknights/git/trees/root", request.requestURI.path)
        assertEquals("Bearer test", request.requestHeaders.getFirst("Authorization"))
        assertEquals("application/vnd.github+json", request.requestHeaders.getFirst("Accept"))
        assertEquals("2022-11-28", request.requestHeaders.getFirst("X-GitHub-Api-Version"))
    }

    @Test
    fun truncatedTreeIsNotACompleteSnapshot() = runBlocking<Unit> {
        respond("""{"sha":"root","url":"url","tree":[],"truncated":true}""")
        assertFailsWith<IOException> { repo.getTrees("Bearer test", "root") }
    }

    @Test
    fun defaultAndBlankTokensOmitAuthorization() = runBlocking<Unit> {
        respond("[]")
        for (token in listOf(Github().token, "   ")) {
            repo.getCommits(token)
            assertNull(request.requestHeaders.getFirst("Authorization"))
        }
    }

    @Test
    fun testGetCommits() = runBlocking<Unit> {
        respond("""[{"sha":"latest","extra":true}]""")
        assertEquals("latest", repo.getCommits("Bearer test").single().sha)
        assertEquals("/repos/MaaAssistantArknights/MaaAssistantArknights/commits", request.requestURI.path)
        repo.getCommitsOfPath("Bearer test", "one/a +#&", "2026-06-25T14:30:00Z")
        assertEquals("path=one%2Fa%20%2B%23%26&until=2026-06-25T14%3A30%3A00Z", request.requestURI.rawQuery)
    }

    @Test
    fun testGetContents() = runBlocking<Unit> {
        respond(
            """
            [{"name":"stages.json","path":"resource/stages.json","sha":"abc","size":42,"type":"file",
              "download_url":"https://example.org/stages.json","html_url":"html","git_url":"git"}]
            """.trimIndent(),
        )
        assertEquals("https://example.org/stages.json", repo.getContents("Bearer test", "resource").single().downloadUrl)
        assertEquals("/repos/MaaAssistantArknights/MaaAssistantArknights/contents/resource", request.requestURI.path)
    }

    @Test
    fun rawFilesHaveNoApiCredentialsAndEnforceLimitWhileReading() = runBlocking<Unit> {
        respond("中文")
        assertContentEquals("中文".encodeToByteArray(), repo.getRaw("$base/file", 6))
        assertNull(request.requestHeaders.getFirst("Authorization"))
        assertFailsWith<IOException> { repo.getRaw("$base/file", 5) }
    }

    @Test
    fun preservesGitHubErrorBeforeDecoding() = runBlocking<Unit> {
        val body = """{"message":"Token lifetime exceeds 366 days","status":"403"}"""
        respond(body, 403)
        val error = assertFailsWith<IOException> { repo.getCommits("Bearer test") }
        assertEquals("GitHub HTTP 403 GET /repos/MaaAssistantArknights/MaaAssistantArknights/commits: $body", error.message)
    }

    @Test
    fun stalledBodyTimesOutAfterHeaders() = runBlocking<Unit> {
        val done = CountDownLatch(1)
        server.createContext("/") { exchange ->
            exchange.use {
                it.sendResponseHeaders(200, 0)
                it.responseBody.flush()
                done.await(5, TimeUnit.SECONDS)
            }
        }
        server.start()
        GithubRepository(json, base, Duration.ofMillis(500)).use { client ->
            try {
                assertFailsWith<HttpTimeoutException> { client.getRaw("$base/file", 100) }
            } finally {
                done.countDown()
            }
        }
    }
}
