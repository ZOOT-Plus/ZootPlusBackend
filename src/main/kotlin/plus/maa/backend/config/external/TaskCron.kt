package plus.maa.backend.config.external

import kotlinx.serialization.Serializable

@Serializable
data class TaskCron(
    var arkLevel: String = "-",
    var copilotUpdate: String = "-",
)
