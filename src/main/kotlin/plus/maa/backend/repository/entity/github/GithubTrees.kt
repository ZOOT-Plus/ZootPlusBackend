package plus.maa.backend.repository.entity.github

import kotlinx.serialization.Serializable

@Serializable
class GithubTrees(
    val sha: String,
    val url: String,
    val tree: List<GithubTree>,
    val truncated: Boolean = false,
)
