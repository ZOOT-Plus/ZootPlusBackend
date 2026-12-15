package plus.maa.backend.repository.entity.github

import kotlinx.serialization.Serializable

@Serializable
data class GithubCommit(
    val sha: String,
)
