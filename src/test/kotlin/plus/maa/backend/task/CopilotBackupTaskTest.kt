package plus.maa.backend.task

import com.sun.net.httpserver.HttpServer
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import plus.maa.backend.common.serialization.httpJson
import plus.maa.backend.config.external.MaaCopilotProperties
import plus.maa.backend.repository.GithubRepository
import plus.maa.backend.repository.entity.ArkLevel
import plus.maa.backend.repository.entity.CopilotEntity
import plus.maa.backend.repository.ktorm.CopilotRepository
import plus.maa.backend.service.level.ArkLevelService
import plus.maa.backend.service.model.CopilotSetStatus
import java.io.IOException
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit.SECONDS
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CopilotBackupTaskTest {
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    private val github = GithubRepository(httpJson, "http://127.0.0.1:${server.address.port}")
    private val config = MaaCopilotProperties().apply { backup.token = "backup-only" }
    private val repository = mockk<CopilotRepository>()
    private val levels = mockk<ArkLevelService>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val blockingIo = Executors.newVirtualThreadPerTaskExecutor().asCoroutineDispatcher()
    private val task = CopilotBackupTask(config, repository, levels, github, scope, blockingIo)
    private val requests = ConcurrentLinkedQueue<Pair<String, String>>()

    private fun serve(tree: String, patchStatus: Int = 200, newHead: String = "next", truncated: Boolean = false, treeStatus: Int = 200) {
        var head = "parent"
        server.createContext("/repos/ZOOT-Plus/zoot-plus-store/git/") { exchange ->
            exchange.use {
                val path = it.requestURI.toString().substringAfter("/git/")
                val key = "${it.requestMethod} $path"
                requests.add(key to it.requestBody.bufferedReader().readText())
                var status = 200
                val response = when (key) {
                    "GET ref/heads/main" -> """{"object":{"sha":"$head"}}"""

                    "GET commits/parent" -> """{"tree":{"sha":"root"}}"""

                    "GET trees/root?recursive=1" -> """{"sha":"root","url":"","tree":[$tree],"truncated":$truncated}"""

                    "GET trees/root" -> """{"sha":"root","url":"","tree":[{"type":"tree","mode":"040000","sha":"dir","path":"旧"}]}"""

                    "GET trees/dir" -> """{"sha":"dir","url":"","tree":[$tree]}"""

                    "POST trees" -> {
                        status = treeStatus
                        """{"sha":"updated"}"""
                    }

                    "POST commits" -> """{"sha":"next"}"""

                    "PATCH refs/heads/main" -> {
                        status = patchStatus
                        head = newHead
                        "{}"
                    }

                    else -> {
                        status = 404
                        "{}"
                    }
                }
                if (it.requestHeaders.getFirst("Authorization") != "Bearer backup-only") status = 401
                it.sendResponseHeaders(status, 0)
                it.responseBody.write(response.encodeToByteArray())
            }
        }
        server.start()
    }

    @AfterEach
    fun stop() {
        runBlocking { scope.coroutineContext.job.cancelAndJoin() }
        blockingIo.close()
        server.stop(0)
        github.close()
    }

    private fun blob(path: String, sha: String = "old") = """{"type":"blob","mode":"100644","sha":"$sha","path":"$path"}"""

    private fun given(vararg rows: CopilotEntity) {
        every { repository.findAllByUploadTimeAfterOrDeleteTimeAfter(any(), any()) } returns rows.toList()
    }

    private fun body(key: String) = Json.parseToJsonElement(requests.single { it.first == key }.second).jsonObject

    @Test
    fun concurrentTriggersShareOneSlotAndFailureAllowsRetry() = runBlocking {
        config.backup.disabled = true
        assertFalse(task.backupCopilots())
        config.backup.disabled = false
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        every { repository.findAllByUploadTimeAfterOrDeleteTimeAfter(any(), any()) } answers {
            check(Thread.currentThread().isVirtual)
            entered.countDown()
            check(release.await(5, SECONDS))
            error("simulated query failure")
        }
        assertTrue(task.backupCopilots())
        try {
            assertTrue(entered.await(5, SECONDS))
            assertFalse(task.backupCopilots())
        } finally {
            release.countDown()
        }
        scope.coroutineContext.job.children.toList().joinAll()
        given()
        assertTrue(task.backupCopilots())
        scope.coroutineContext.job.children.toList().joinAll()
        verify(exactly = 2) { repository.findAllByUploadTimeAfterOrDeleteTimeAfter(any(), any()) }
        scope.coroutineContext.job.cancelAndJoin()
        assertFalse(task.backupCopilots())
    }

    @Test
    fun rateLimitStopsBeforeCommit() = runBlocking {
        given(CopilotEntity(1, delete = true))
        serve(blob("旧/1.json"), treeStatus = 429)
        assertFailsWith<IOException> { task.runBackup() }
        assertEquals(listOf("POST trees"), requests.map { it.first }.filterNot { it.startsWith("GET ") })
    }

    @Test
    fun pureDeletionUsesCompleteTreeAndChecksUncertainPush() = runBlocking {
        config.backup.username = "custom-bot"
        config.backup.email = "bot@example.com"
        given(CopilotEntity(1, delete = true), CopilotEntity(2, status = CopilotSetStatus.PRIVATE))
        serve(blob("1.json") + "," + blob("2.json"), patchStatus = 502, truncated = true)
        task.runBackup()
        assertEquals(
            Json.parseToJsonElement(
                """{"base_tree":"root","tree":[
                {"mode":"100644","type":"blob","path":"旧/1.json","sha":null},
                {"mode":"100644","type":"blob","path":"旧/2.json","sha":null}
            ]}""",
            ),
            body("POST trees"),
        )
        val commit = body("POST commits")
        val identity = Json.parseToJsonElement("""{"name":"custom-bot","email":"bot@example.com"}""")
        assertEquals(identity, commit["author"])
        assertEquals(identity, commit["committer"])
        assertEquals(Json.parseToJsonElement("""["parent"]"""), commit["parents"])
        assertEquals(Json.parseToJsonElement("""{"sha":"next","force":false}"""), body("PATCH refs/heads/main"))
        assertEquals("GET ref/heads/main", requests.last().first)
    }

    @Test
    fun noWriteForIdenticalUtf8MissingLevelOrOlderFiles() = runBlocking {
        given(CopilotEntity(1, stageName = "known", content = "原文"), CopilotEntity(2))
        every { levels.findByLevelIdFuzzy("known") } returns ArkLevel(catOne = "甲", catTwo = "", catThree = "乙")
        every { levels.findByLevelIdFuzzy("") } returns null
        serve(blob("甲/乙/1.json", "67db7767b762e8f704ac52842ac262fcd1fdfbc8") + "," + blob("旧/2.json") + "," + blob("旧/3.json"))
        task.runBackup()
        assertTrue(requests.all { it.first.startsWith("GET ") })
    }

    @Test
    fun movePreservesContentAndDoesNotForceAfterConflict() = runBlocking {
        given(CopilotEntity(1, content = " { } "))
        every { levels.findByLevelIdFuzzy("") } returns ArkLevel(catOne = "甲", catTwo = "乙", catThree = "丙")
        serve(blob("旧/1.json"), patchStatus = 422, newHead = "other")
        assertFailsWith<IOException> { task.runBackup() }
        val changes = body("POST trees").getValue("tree").jsonArray
        assertEquals(2, changes.size)
        assertEquals(Json.parseToJsonElement("""{"path":"甲/乙/丙/1.json","type":"blob","mode":"100644","content":" { } "}"""), changes.last())
        assertEquals(1, requests.count { it.first.startsWith("PATCH ") })
        assertEquals("GET ref/heads/main", requests.last().first)
    }
}
