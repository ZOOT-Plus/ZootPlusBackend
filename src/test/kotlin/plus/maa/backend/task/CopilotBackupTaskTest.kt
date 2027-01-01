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
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import plus.maa.backend.common.serialization.httpJson
import plus.maa.backend.config.external.CopilotBackup
import plus.maa.backend.repository.ArkLevelRepository
import plus.maa.backend.repository.CopilotRepository
import plus.maa.backend.repository.CopilotRepository.BackupRow
import plus.maa.backend.repository.GithubRepository
import plus.maa.backend.repository.entity.ArkLevelEntity
import plus.maa.backend.task.CopilotBackupTask.Start
import plus.maa.backend.task.CopilotBackupTask.State
import java.io.IOException
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit.SECONDS
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CopilotBackupTaskTest {
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    private val github = GithubRepository(httpJson, "http://127.0.0.1:${server.address.port}")
    private val repository = mockk<CopilotRepository>()
    private val levels = mockk<ArkLevelRepository> { every { findAll() } returns emptyList() }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val blockingIo = Executors.newVirtualThreadPerTaskExecutor().asCoroutineDispatcher()
    private fun task(disabled: Boolean = false) = CopilotBackupTask(
        CopilotBackup(disabled = disabled, token = "backup-only", username = "custom-bot", email = "bot@example.com"),
        repository,
        levels,
        github,
        scope,
        blockingIo,
    )
    private val task = task()
    private val requests = ConcurrentLinkedQueue<Pair<String, String>>()
    private val treeTimeout = 422 to """
        {"message":"Sorry, your request timed out.  It's likely that your input was too large to process.  Consider building the tree incrementally, or building the commits you need in a local clone of the repository and then pushing them to GitHub.","documentation_url":"https://docs.github.com/rest/git/trees#create-a-tree","status":"422"}
    """.trimIndent()

    private fun serve(
        tree: String,
        patchStatus: Int = 200,
        newHead: String = "next",
        truncated: Boolean = false,
        treeErrors: Map<Int, Pair<Int, String>> = emptyMap(),
        incomplete: Boolean = false,
    ) {
        var head = "parent"
        var trees = 0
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

                    "GET trees/root" ->
                        """{"sha":"root","url":"","tree":[{"type":"tree","mode":"040000","sha":"dir","path":"旧"}],"truncated":$incomplete}"""

                    "GET trees/dir?recursive=1" -> """{"sha":"dir","url":"","tree":[$tree]}"""

                    "POST trees" -> {
                        trees++
                        val error = treeErrors[trees]
                        status = error?.first ?: 200
                        error?.second ?: """{"sha":"updated-$trees"}"""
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

    private fun given(vararg rows: BackupRow) {
        every { repository.findBackupPage(0, any(), any()) } returns rows.toList()
    }

    private fun body(key: String) = Json.parseToJsonElement(requests.single { it.first == key }.second).jsonObject

    private fun treeRequests() = requests.filter { it.first == "POST trees" }.map { Json.parseToJsonElement(it.second).jsonObject }

    @Test
    fun concurrentTriggersShareOneSlotAndFailureAllowsRetry() = runBlocking {
        serve("")
        assertFalse(task(disabled = true).backupCopilots())
        assertEquals(Start.DISABLED, task(disabled = true).startFullBackup())
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        every { repository.findBackupPage(0, any(), any()) } answers {
            check(Thread.currentThread().isVirtual)
            entered.countDown()
            check(release.await(5, SECONDS))
            error("simulated query failure")
        }
        assertTrue(task.backupCopilots())
        try {
            assertTrue(entered.await(5, SECONDS))
            assertFalse(task.backupCopilots())
            assertEquals(Start.BUSY, task.startFullBackup())
            assertEquals(CopilotBackupTask.BackupStatus(State.RUNNING, false), task.status)
        } finally {
            release.countDown()
        }
        scope.coroutineContext.job.children.toList().joinAll()
        assertEquals(State.FAILED, task.status.state)
        given()
        assertEquals(Start.ACCEPTED, task.startFullBackup())
        scope.coroutineContext.job.children.toList().joinAll()
        assertEquals(State.SUCCEEDED, task.status.state)
        assertTrue(task.status.full)
        verify(exactly = 1) { repository.findBackupPage(0, isNull(), any()) }
        verify(exactly = 1) { repository.findBackupPage(0, isNull(inverse = true), any()) }
        scope.coroutineContext.job.cancelAndJoin()
        assertFalse(task.backupCopilots())
    }

    @Test
    fun rateLimitStopsBeforeCommit() = runBlocking {
        given(BackupRow(1, "", null), BackupRow(2, "", null))
        serve(blob("旧/1.json") + "," + blob("旧/2.json"), treeErrors = mapOf(1 to (429 to "{}")))
        assertFailsWith<IOException> { task.runBackup() }
        assertEquals(listOf("POST trees"), requests.map { it.first }.filterNot { it.startsWith("GET ") })
    }

    @Test
    fun pureDeletionUsesCompleteTreeAndChecksUncertainPush() = runBlocking {
        given(BackupRow(1, "", null), BackupRow(2, "", null))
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
    fun noWriteForIdenticalUtf8OrOlderFiles() = runBlocking {
        given(BackupRow(1, "known", "原文"))
        every { levels.findAll() } returns listOf(ArkLevelEntity(stageId = "known", catOne = "甲", catTwo = "", catThree = "乙"))
        serve(blob("甲/乙/1.json", "67db7767b762e8f704ac52842ac262fcd1fdfbc8") + "," + blob("旧/2.json") + "," + blob("旧/3.json"))
        task.runBackup()
        assertTrue(requests.all { it.first.startsWith("GET ") })
    }

    @Test
    fun movePreservesContentAndDoesNotForceAfterConflict() = runBlocking {
        given(BackupRow(1, "known", " { } "))
        every { levels.findAll() } returns listOf(ArkLevelEntity(stageId = "known", catOne = "甲", catTwo = "乙", catThree = "丙"))
        serve(blob("旧/1.json"), patchStatus = 422, newHead = "other")
        assertFailsWith<IOException> { task.runBackup() }
        val changes = body("POST trees").getValue("tree").jsonArray
        assertEquals(2, changes.size)
        assertEquals(Json.parseToJsonElement("""{"path":"甲/乙/丙/1.json","type":"blob","mode":"100644","content":" { } "}"""), changes.last())
        assertEquals(1, requests.count { it.first.startsWith("PATCH ") })
        assertEquals("GET ref/heads/main", requests.last().first)
    }

    @Test
    fun fullBackupPreservesMissingIdsAndCleansEveryOldPathForKnownIds() = runBlocking {
        val sha = "67db7767b762e8f704ac52842ac262fcd1fdfbc8"
        serve(
            listOf(
                blob("旧/1.json", sha), blob("重复/1.json"), blob("旧/2.json"), blob("重复/2.json"),
                blob("旧/3.json"), blob("旧/999.json"), blob("副本/999.json"), blob("README.md"), blob("4.txt"),
            ).joinToString(","),
        )
        every { levels.findAll() } returns listOf(ArkLevelEntity(stageId = "wk_toxic_5", catOne = "资源收集", catThree = "AP-5"))
        given(BackupRow(1, "wk_toxic_5", "原文"), BackupRow(2, "", null), BackupRow(3, "../unknown", " { } "))
        val result = task.runBackup(full = true)
        assertEquals(CopilotBackupTask.BackupStatus(State.SUCCEEDED, true, 3, 2, 5, 1, 1, "next"), result)
        val changes = body("POST trees").getValue("tree").jsonArray.map { it.jsonObject }
        val moved = changes.single { it["path"] == JsonPrimitive("资源收集/AP-5/1.json") }
        assertEquals(JsonPrimitive(sha), moved["sha"])
        assertNull(moved["content"])
        assertEquals(JsonPrimitive(" { } "), changes.single { it["path"] == JsonPrimitive("未分类/3.json") }["content"])
        assertFalse(changes.any { it["path"].toString().contains("999") })
    }

    @Test
    fun paginatedScanChainsTreesButPublishesOneCommit() = runBlocking {
        serve((1..40959).joinToString(",") { blob("旧/$it.json") }, truncated = true)
        every { repository.findBackupPage(any(), null, 500) } answers {
            val first = firstArg<Long>() + 1
            (first..minOf(first + 499, 1001)).map { BackupRow(it, "", null) }
        }
        val result = task.runBackup(full = true)
        assertEquals(CopilotBackupTask.BackupStatus(State.SUCCEEDED, true, 1001, 0, 1001, 0, 39958, "next"), result)
        val batches = treeRequests()
        assertEquals(listOf(200, 200, 200, 200, 200, 1), batches.map { it.getValue("tree").jsonArray.size })
        assertEquals(JsonPrimitive("root"), batches.first()["base_tree"])
        assertEquals(JsonPrimitive("updated-5"), batches.last()["base_tree"])
        assertEquals(JsonPrimitive("updated-6"), body("POST commits")["tree"])
        assertEquals(1, requests.count { it.first == "PATCH refs/heads/main" })
        verify(exactly = 1) { levels.findAll() }
    }

    @Test
    fun treeTimeoutRetriesOnlyPendingChangesAndKeepsTheSmallerLimit() = runBlocking {
        serve("", treeErrors = mapOf(2 to treeTimeout, 3 to treeTimeout))
        val ids = 1L..490L
        given(*ids.map { BackupRow(it, "", "作业$it") }.toTypedArray())
        val result = task.runBackup(full = true)
        assertEquals(490, result.written)
        val batches = treeRequests()
        assertEquals(listOf(200, 200, 100, 50, 50, 50, 50, 50, 40), batches.map { it.getValue("tree").jsonArray.size })
        assertEquals(
            listOf("root", "updated-1", "updated-1", "updated-1", "updated-4", "updated-5", "updated-6", "updated-7", "updated-8"),
            batches.map { it.getValue("base_tree").jsonPrimitive.content },
        )
        val applied = batches.filterIndexed { index, _ -> index !in 1..2 }.flatMap { it.getValue("tree").jsonArray }
        assertEquals(ids.map { "未分类/$it.json" }, applied.map { it.jsonObject.getValue("path").jsonPrimitive.content })
        assertEquals(JsonPrimitive("updated-9"), body("POST commits")["tree"])
        assertEquals(1, requests.count { it.first == "PATCH refs/heads/main" })
    }

    @Test
    fun singleEntryTimeoutAfterPartialSuccessStopsWithoutCommitting() = runBlocking {
        serve("", treeErrors = mapOf(1 to (413 to "Payload Too Large"), 3 to treeTimeout))
        given(BackupRow(1, "", "{}"), BackupRow(2, "", "{}"))
        val error = assertFailsWith<IOException> { task.runBackup(full = true) }
        assertTrue(error.message.orEmpty().contains("request timed out"))
        assertEquals(listOf(2, 1, 1), treeRequests().map { it.getValue("tree").jsonArray.size })
        assertEquals(List(3) { "POST trees" }, requests.map { it.first }.filterNot { it.startsWith("GET ") })
    }

    @Test
    fun unrelatedTreeValidationErrorIsNotRetried() = runBlocking {
        serve("", treeErrors = mapOf(1 to (422 to """{"message":"Validation Failed"}""")))
        given(BackupRow(1, "", "{}"), BackupRow(2, "", "{}"))
        assertFailsWith<IOException> { task.runBackup() }
        assertEquals(listOf("POST trees"), requests.map { it.first }.filterNot { it.startsWith("GET ") })
    }

    @Test
    fun byteLimitSplitsMultibyteContentAndLaterFailureNeverMovesTheBranch() = runBlocking {
        serve("", treeErrors = mapOf(2 to (429 to "{}")))
        val content = "原".repeat(100000)
        given(*(1L..15L).map { BackupRow(it, "unknown", content) }.toTypedArray())
        assertFailsWith<IOException> { task.runBackup(full = true) }
        assertEquals(listOf("POST trees", "POST trees"), requests.map { it.first }.filterNot { it.startsWith("GET ") })
    }

    @Test
    fun incompleteNonrecursiveTreeFailsClosed() = runBlocking {
        serve("", truncated = true, incomplete = true)
        given(BackupRow(1, "unknown", "{}"))
        assertFailsWith<IOException> { task.runBackup(full = true) }
        assertTrue(requests.all { it.first.startsWith("GET ") })
    }

    @Test
    fun `stage aliases are deterministic and unsafe paths or ambiguous names fall back`() {
        val level = ArkLevelEntity(
            stageId = "wk_toxic_5",
            levelId = "obt/weekly/level_weekly_toxic_5",
            catOne = "资源收集",
            catTwo = "粉碎防御",
            catThree = "AP-5",
        )
        val hard = level.copy(stageId = "wk_toxic_5#f#", catThree = "AP-5（突袭）")
        val other = level.copy(stageId = "other", levelId = "other", catTwo = "其他", catThree = "AP-6")
        val paths = CopilotBackupPaths(
            listOf(hard, level, other, other.copy(stageId = "unsafe", catTwo = "../escape"))
                .map { it.copy(name = "重复名称") },
        )
        assertEquals("资源收集/粉碎防御/AP-5（突袭）", paths.directory("wk_toxic_5#f#"))
        for (key in listOf(" wk_toxic_5 ", "AP-5", level.levelId!!)) {
            assertEquals("资源收集/粉碎防御/AP-5", paths.directory(key))
        }
        assertEquals("资源收集/其他/AP-6", paths.directory("other"))
        for (key in listOf("", "%", "重复名称", "unsafe", "../../x")) assertNull(paths.directory(key))
    }
}
