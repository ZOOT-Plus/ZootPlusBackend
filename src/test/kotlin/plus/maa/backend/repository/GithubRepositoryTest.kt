package plus.maa.backend.repository

import org.junit.jupiter.api.Test
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.mock.http.client.reactive.MockClientHttpRequest
import org.springframework.mock.http.client.reactive.MockClientHttpResponse
import plus.maa.backend.config.HttpInterfaceConfig
import reactor.core.publisher.Mono
import kotlin.test.assertEquals

class GithubRepositoryTest {
    private fun repository(path: String, body: String) = HttpInterfaceConfig().buildGithubRepository { method, uri, write ->
        assertEquals(HttpMethod.GET, method)
        assertEquals("https://api.github.com/repos/MaaAssistantArknights/MaaAssistantArknights/$path", uri.toString())
        val request = MockClientHttpRequest(method, uri)
        write.apply(request).then(
            Mono.fromSupplier {
                assertEquals("Bearer test", request.headers.getFirst("Authorization"))
                MockClientHttpResponse(HttpStatus.OK).apply {
                    headers.contentType = MediaType.APPLICATION_JSON
                    setBody(body)
                }
            },
        )
    }

    @Test
    fun testGetTrees() {
        val repo =
            repository(
                "git/trees/root",
                """{"sha":"root","url":"url","tree":[{"path":"resource","mode":"040000","type":"tree","sha":"dir","url":"url"}]}""",
            )
        assertEquals("resource", repo.getTrees("Bearer test", "root").tree.single().path)
    }

    @Test
    fun testGetCommits() {
        val repo = repository("commits", """[{"sha":"latest"}]""")
        assertEquals("latest", repo.getCommits("Bearer test").single().sha)
    }

    @Test
    fun testGetContents() {
        val repo =
            repository(
                "contents/resource",
                """
                [{"name":"stages.json","path":"resource/stages.json","sha":"abc","size":42,"type":"file",
                  "download_url":"https://example.org/stages.json","html_url":"html","git_url":"git"}]
                """.trimIndent(),
            )
        assertEquals("https://example.org/stages.json", repo.getContents("Bearer test", "resource").single().downloadUrl)
    }
}
