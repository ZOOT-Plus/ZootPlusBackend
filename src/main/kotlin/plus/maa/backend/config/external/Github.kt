package plus.maa.backend.config.external

data class Github(
    /** 完整的 Authorization 请求头值，如 Bearer [访问令牌](https://github.com/settings/tokens)。 */
    var token: String = "github_pat_xxx",
    /** 仅用于下载地图原文件，格式为组织或用户/仓库/分支。 */
    var repoAndBranch: String = "MaaAssistantArknights/MaaResource/main",
    /** 相对于仓库根目录的地图路径。 */
    var tilePosPath: String = "resource/Arknights-Tile-Pos",
)
