package plus.maa.backend.repository

import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.serialization.json.JsonNull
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

private val log = KotlinLogging.logger { }

internal class GithubBackup(private val github: GithubRepository, private val config: CopilotBackup) {
    data class File(val path: String, val content: String)

    data class Published(val commit: String, val changeCount: Int)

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

    suspend fun publish(files: Map<Long, File?>): Published? {
        val parent = head()
        val base = api<JsonObject>("commits/$parent").getValue("tree").jsonObject.sha
        val existing = readTree(base)
        val changes = buildJsonArray {
            for (path in existing.keys) {
                val name = path.substringAfterLast('/')
                val id = name.removeSuffix(".json").toLongOrNull() ?: continue
                if (name == "$id.json" && id in files && files[id]?.path != path) add(entry(path, null))
            }
            for (file in files.values) {
                if (file == null) continue
                val sha = existing[file.path]
                if (sha == null || sha != blobSha(file.content)) add(entry(file.path, file.content))
            }
        }
        if (changes.isEmpty()) return null

        val tree = api<JsonObject>(
            "trees",
            "POST",
            buildJsonObject {
                put("base_tree", base)
                put("tree", changes)
            },
        ).sha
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
        return Published(commit, changes.size)
    }

    private suspend fun readTree(root: String): Map<String, String> {
        val files = mutableMapOf<String, String>()
        suspend fun visit(sha: String, prefix: String, recursive: Boolean) {
            val result = api<GithubTrees>("trees/$sha" + if (recursive) "?recursive=1" else "")
            if (result.truncated) {
                if (!recursive) throw IOException("GitHub 目录被截断: $sha")
                visit(sha, prefix, false)
                return
            }
            for (item in result.tree) {
                val path = prefix + item.path
                if (item.type == "blob" && item.mode.startsWith("100")) files[path] = item.sha
                if (item.type == "tree" && !recursive) visit(item.sha, "$path/", false)
            }
        }
        visit(root, "", true)
        return files
    }

    private fun entry(path: String, content: String?) = buildJsonObject {
        put("path", path)
        put("mode", "100644")
        put("type", "blob")
        if (content == null) put("sha", JsonNull) else put("content", content)
    }

    private fun blobSha(content: String): String {
        val bytes = content.encodeToByteArray()
        val digest = MessageDigest.getInstance("SHA-1")
        digest.update("blob ${bytes.size}\u0000".encodeToByteArray())
        return digest.digest(bytes).toHexString()
    }
}
