package plus.maa.backend.controller.response.copilot

import kotlinx.serialization.Serializable

/** full 对应完整列表，lite 对应精简列表。 */
@Serializable
data class LevelVersions(
    val full: String,
    val lite: String,
)
