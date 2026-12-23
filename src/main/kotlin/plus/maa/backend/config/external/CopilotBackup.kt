package plus.maa.backend.config.external

import kotlinx.serialization.Serializable

@Serializable
data class CopilotBackup(
    var disabled: Boolean = false,
    var branch: String = "main",
    var uri: String = "https://github.com/ZOOT-Plus/zoot-plus-store.git",
    /** Git 提交者姓名 */
    var username: String = "maacopilotbot",
    /** Git 提交者邮箱 */
    var email: String = "copilot@maa.plus",
) {
    var token: String = ""

    internal val repository: String?
        get() = Regex("""(?:git@github\.com:|https://github\.com/)([\w-]+/[\w.-]+)""")
            .matchEntire(uri.removeSuffix(".git"))?.groupValues?.get(1)
}
