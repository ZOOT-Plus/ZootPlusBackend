package plus.maa.backend.repository

import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.future.await
import kotlinx.coroutines.launch
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import plus.maa.backend.common.serialization.defaultJson
import plus.maa.backend.repository.entity.github.GithubCommit
import plus.maa.backend.repository.entity.github.GithubContent
import plus.maa.backend.repository.entity.github.GithubTrees
import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse.BodySubscriber
import java.net.http.HttpResponse.BodySubscribers
import java.net.http.HttpTimeoutException
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.time.Duration
import java.util.concurrent.atomic.AtomicLong
import kotlin.time.Duration.Companion.nanoseconds

internal class GithubHttpException(val status: Int, endpoint: String, val detail: String) :
    IOException("GitHub HTTP $status $endpoint" + if (detail.isEmpty()) "" else ": $detail")

@OptIn(ExperimentalSerializationApi::class)
class GithubRepository(
    private val json: Json,
    private val apiBase: String = "https://api.github.com",
    private val timeout: Duration = Duration.ofSeconds(30),
) : AutoCloseable {
    private val client = HttpClient.newBuilder().connectTimeout(timeout).build()

    override fun close() = client.close()

    suspend fun getTrees(token: String, sha: String): GithubTrees {
        val result = api<GithubTrees>(token, "git/trees/${encode(sha)}")
        if (result.truncated) throw IOException("GitHub 目录被截断: $sha")
        return result
    }

    suspend fun getCommits(token: String): List<GithubCommit> = api(token, "commits")

    suspend fun getCommitsOfPath(token: String, path: String, until: String): List<GithubCommit> =
        api(token, "commits?path=${encode(path)}&until=${encode(until)}")

    suspend fun getContents(token: String, path: String): List<GithubContent> =
        api(token, "contents/" + path.split('/').joinToString("/", transform = ::encode))

    private suspend inline fun <reified T> api(token: String, path: String): T =
        request(token, "MaaAssistantArknights/MaaAssistantArknights", path)

    internal suspend inline fun <reified T> request(
        token: String,
        repository: String,
        path: String,
        method: String = "GET",
        body: ByteArray? = null,
    ): T {
        val uri = URI.create("$apiBase/repos/$repository/$path")
        val request = HttpRequest.newBuilder(uri)
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2022-11-28")
        if (token.isNotBlank()) request.header("Authorization", token)
        if (body != null) {
            request.header("Content-Type", "application/json")
                .method(method, HttpRequest.BodyPublishers.ofByteArray(body))
        }
        return json.decodeFromStream(send(request.build(), 20L * 1024 * 1024).inputStream())
    }

    // 原始游戏文件用 camelCase，不继承 GitHub API 的 snake_case 和鉴权头。
    internal suspend inline fun <reified T> getRawJson(url: String, maxBytes: Long): T =
        defaultJson.decodeFromStream(getRaw(url, maxBytes).inputStream())

    internal suspend fun getRaw(url: String, maxBytes: Long): ByteArray = send(HttpRequest.newBuilder(URI.create(url)).build(), maxBytes)

    private suspend fun send(request: HttpRequest, maxBytes: Long): ByteArray = coroutineScope {
        val endpoint = "${request.method()} ${request.uri().rawPath}"
        // JDK 25 的请求超时只管到响应头；大文件持续有数据时不应被 30 秒总时限截断。
        val lastRead = AtomicLong(System.nanoTime())
        val timer = launch {
            var remaining = timeout.toNanos()
            while (remaining > 0) {
                delay(remaining.nanoseconds)
                remaining = timeout.toNanos() - (System.nanoTime() - lastRead.get())
            }
            throw HttpTimeoutException("GitHub 响应超时 $endpoint")
        }
        val response = try {
            client.sendAsync(request) { info ->
                lastRead.set(System.nanoTime())
                val success = info.statusCode() in 200..299
                val body = if (success) BodySubscribers.limiting(BodySubscribers.ofByteArray(), maxBytes) else BodySubscribers.ofByteArray()
                object : BodySubscriber<ByteArray> by body {
                    private var remaining = MAX_ERROR_BYTES + 1

                    override fun onNext(item: List<ByteBuffer>) {
                        lastRead.set(System.nanoTime())
                        if (success) return body.onNext(item)
                        if (remaining == 0) return
                        body.onNext(
                            item.map { buffer ->
                                val size = minOf(buffer.remaining(), remaining)
                                remaining -= size
                                buffer.slice(buffer.position(), size)
                            },
                        )
                    }
                }
            }.await()
        } catch (e: IOException) {
            throw IOException("GitHub $endpoint", e)
        } finally {
            timer.cancel()
        }
        val bytes = response.body()
        if (response.statusCode() !in 200..299) {
            val detail = bytes.decodeToString(endIndex = minOf(bytes.size, MAX_ERROR_BYTES)).trim()
            val suffix = if (bytes.size > MAX_ERROR_BYTES) "…" else ""
            throw GithubHttpException(response.statusCode(), endpoint, detail + suffix)
        }
        bytes
    }

    companion object {
        private const val MAX_ERROR_BYTES = 4096

        internal fun encode(value: String) = URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20")
    }
}
