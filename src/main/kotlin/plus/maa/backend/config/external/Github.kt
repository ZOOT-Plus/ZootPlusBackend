package plus.maa.backend.config.external

import kotlinx.serialization.Serializable

@Serializable
data class Github(
    /** 完整的 Authorization 请求头值，留空时匿名访问。 */
    val token: String = "",
    /** 仅用于下载地图原文件，格式为组织或用户/仓库/分支。 */
    val repoAndBranch: String = "MaaAssistantArknights/MaaResource/main",
    /** 相对于仓库根目录的地图路径。 */
    val tilePosPath: String = "resource/Arknights-Tile-Pos",
)
