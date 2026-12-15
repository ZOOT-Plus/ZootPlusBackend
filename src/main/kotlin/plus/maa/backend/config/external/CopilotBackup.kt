package plus.maa.backend.config.external

data class CopilotBackup(
    var disabled: Boolean = false,
    var dir: String = "/home/dove/copilotBak",
    var uri: String = "git@github.com:dragove/maa-copilot-store.git",
    /** Git 提交者姓名 */
    var username: String = "dragove",
    /** Git 提交者邮箱 */
    var email: String = "dragove@qq.com",
)
