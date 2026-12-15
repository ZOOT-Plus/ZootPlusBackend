package plus.maa.backend.repository.entity.github

import kotlinx.serialization.Serializable

@Serializable
data class GithubContent(
    val name: String,
    val path: String,
    val sha: String,
    // 文件大小（字节）。
    val size: Long,
    val type: String,
    val downloadUrl: String?,
    val htmlUrl: String,
    val gitUrl: String,
) {
    val isFile: Boolean
        get() = type == "file"
}
