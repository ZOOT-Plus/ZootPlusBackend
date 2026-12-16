package plus.maa.backend.config.external

import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.stereotype.Component

@Component
@ConfigurationProperties("maa-copilot")
data class MaaCopilotProperties(
    var jwt: Jwt = Jwt(),
    var github: Github = Github(),
    var info: Info = Info(),
    var vcode: Vcode = Vcode(),
    var cache: Cache = Cache(),
    var taskCron: TaskCron = TaskCron(),
    var backup: CopilotBackup = CopilotBackup(),
    var mail: MailConfig = MailConfig(),
    var mails: List<Mail> = emptyList(),
    var sensitiveWord: SensitiveWord = SensitiveWord(),
    var copilot: Copilot = Copilot(),
    var webhook: Webhook = Webhook(),
)
