package plus.maa.backend.repository

import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import plus.maa.backend.config.external.CopilotBackup
import plus.maa.backend.repository.entity.github.GithubTrees
import java.io.IOException
import java.security.MessageDigest
import java.time.LocalDate
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

private val log = KotlinLogging.logger { }

internal class GithubBackup(private val github: GithubRepository, private val config: CopilotBackup) {
    data class File(val path: String, val content: String)

    data class Published(val commit: String?, val written: Int, val removed: Int, val remainingIds: Int)

    private data class Blob(val path: String, val sha: String)

    private val repository = requireNotNull(config.repository)
    private val branch = config.branch.split('/').joinToString("/") { GithubRepository.encode(it) }

    private suspend inline fun <reified T> api(path: String, method: String = "GET", body: JsonObject? = null): T {
        val bytes = body?.toString()?.encodeToByteArray()
        if (path == "trees" && bytes != null) {
            val count = body.getValue("tree").jsonArray.size
            log.info { "创建 Git Tree：$count 项变更，请求体 ${bytes.size} 字节" }
        }
        return github.request("Bearer ${config.token}", repository, "git/$path", method, bytes)
    }

    private val JsonObject.sha get() = getValue("sha").jsonPrimitive.content

    private suspend fun head() = api<JsonObject>("ref/heads/$branch").getValue("object").jsonObject.sha

    /** 先固定父提交，再按 ID 消费数据库页。只有全部变更成功，才创建一次提交并非强制更新分支。 */
    suspend fun publish(files: Flow<Pair<Long, File?>>): Published {
        val parent = head()
        val base = api<JsonObject>("commits/$parent").getValue("tree").jsonObject.sha
        val existing = readTree(base)
        val batch = TreeBatch(base)
        var written = 0
        var removed = 0
        files.collect { (id, file) ->
            val old = existing.remove(id).orEmpty()
            for (blob in old) {
                if (blob.path != file?.path) {
                    batch.add(entry(blob.path, null))
                    removed++
                }
            }
            if (file != null) {
                val sha = blobSha(file.content)
                if (old.none { it.path == file.path && it.sha == sha }) {
                    // 只移动路径时直接引用已有 blob，不重复传输正文。
                    val reuse = old.any { it.sha == sha }
                    batch.add(if (reuse) entry(file.path, null, sha) else entry(file.path, file.content))
                    written++
                }
            }
        }
        batch.flush()
        val commit = if (batch.tree == base) null else commit(parent, batch.tree)
        // 全量时剩余 ID 均为数据库缺行的孤本，不对其做任何更改。
        return Published(commit, written, removed, existing.size)
    }

    /** 限制每批已编码的条目大小和数量。中途失败只留下未被引用的 tree，不会发布部分备份。 */
    private inner class TreeBatch(var tree: String) {
        private val entries = mutableListOf<JsonObject>()
        private var bytes = 0
        private var limit = MAX_BATCH_ENTRIES
        private var lastAttempt: TimeMark? = null

        suspend fun add(item: JsonObject) {
            val size = item.toString().encodeToByteArray().size + 1
            require(size <= MAX_BATCH_BYTES) { "单个作业超过 Git Tree 批次上限" }
            if (entries.size >= limit || bytes + size > MAX_BATCH_BYTES) flush()
            entries.add(item)
            bytes += size
        }

        suspend fun flush() {
            var offset = 0
            while (offset < entries.size) {
                val count = minOf(limit, entries.size - offset)
                val body = buildJsonObject {
                    put("base_tree", tree)
                    put("tree", JsonArray(entries.subList(offset, offset + count)))
                }
                // 连续建树至少间隔一秒，避免小批量写入过快触发 GitHub 二级限流。
                lastAttempt?.let { delay(1.seconds - it.elapsedNow()) }
                lastAttempt = TimeSource.Monotonic.markNow()
                try {
                    tree = api<JsonObject>("trees", "POST", body).sha
                    offset += count
                } catch (e: GithubHttpException) {
                    // 只拆分未成功的部分，沿用上一棵成功的树。普通 422 是校验错误，不能重试。
                    val timedOut = e.status == 422 && e.detail.contains("request timed out", ignoreCase = true)
                    if (count == 1 || (e.status != 413 && !timedOut)) throw e
                    limit = (count + 1) / 2
                    log.warn { "创建 Git Tree 失败（HTTP ${e.status}），本轮从 $count 项降至每批最多 $limit 项后重试" }
                }
            }
            entries.clear()
            bytes = 0
        }
    }

    private suspend fun commit(parent: String, tree: String): String {
        val identity = buildJsonObject {
            put("name", config.username)
            put("email", config.email)
        }
        val commit = api<JsonObject>(
            "commits",
            "POST",
            buildJsonObject {
                put("message", LocalDate.now().toString())
                put("tree", tree)
                put("parents", buildJsonArray { add(parent) })
                put("author", identity)
                put("committer", identity)
            },
        ).sha
        try {
            api<JsonObject>(
                "refs/heads/$branch",
                "PATCH",
                buildJsonObject {
                    put("sha", commit)
                    put("force", false)
                },
            )
        } catch (e: IOException) {
            // 更新可能已生效但响应丢失；分支已分叉时不重放写入。
            if (head() != commit) throw e
        }
        return commit
    }

    private suspend fun readTree(root: String): MutableMap<Long, MutableList<Blob>> {
        val files = mutableMapOf<Long, MutableList<Blob>>()
        suspend fun visit(sha: String, prefix: String, recursive: Boolean) {
            val result = api<GithubTrees>("trees/$sha" + if (recursive) "?recursive=1" else "")
            if (result.truncated) {
                if (!recursive) throw IOException("GitHub 目录被截断: $sha")
                visit(sha, prefix, false)
                return
            }
            for (item in result.tree) {
                val path = prefix + item.path
                if (item.type == "tree" && !recursive) visit(item.sha, "$path/", true)
                if (item.type != "blob" || !item.mode.startsWith("100")) continue
                val name = path.substringAfterLast('/')
                val id = name.removeSuffix(".json").toLongOrNull() ?: continue
                if (name == "$id.json") files.getOrPut(id) { mutableListOf() }.add(Blob(path, item.sha))
            }
        }
        visit(root, "", true)
        return files
    }

    private fun entry(path: String, content: String?, sha: String? = null) = buildJsonObject {
        put("path", path)
        put("mode", "100644")
        put("type", "blob")
        if (content == null) put("sha", sha) else put("content", content)
    }

    private fun blobSha(content: String): String {
        val bytes = content.encodeToByteArray()
        val digest = MessageDigest.getInstance("SHA-1")
        digest.update("blob ${bytes.size}\u0000".encodeToByteArray())
        return digest.digest(bytes).toHexString()
    }

    private companion object {
        const val MAX_BATCH_BYTES = 4 * 1024 * 1024
        const val MAX_BATCH_ENTRIES = 200
    }
}
