package plus.maa.backend.config.external

import kotlinx.serialization.Serializable

@Serializable
data class MaaCopilotProperties(
    val jwt: Jwt = Jwt(),
    val github: Github = Github(),
    val info: Info = Info(),
    val vcode: Vcode = Vcode(),
    val cache: Cache = Cache(),
    val taskCron: TaskCron = TaskCron(),
    val backup: CopilotBackup = CopilotBackup(),
    val mail: MailConfig = MailConfig(),
    val mails: List<Mail> = emptyList(),
    val sensitiveWord: SensitiveWord = SensitiveWord(),
    val copilot: Copilot = Copilot(),
    val webhook: Webhook = Webhook(),
)
