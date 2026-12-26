package plus.maa.backend.config.external

import kotlinx.serialization.Serializable

@Serializable
class CopilotBackup(
    val disabled: Boolean = false,
    val branch: String = "main",
    val uri: String = "https://github.com/ZOOT-Plus/zoot-plus-store.git",
    /** Git 提交者姓名 */
    val username: String = "maacopilotbot",
    /** Git 提交者邮箱 */
    val email: String = "copilot@maa.plus",
    val token: String = "",
) {
    internal val repository: String?
        get() = Regex("""(?:git@github\.com:|https://github\.com/)([\w-]+/[\w.-]+)""")
            .matchEntire(uri.removeSuffix(".git"))?.groupValues?.get(1)
}
