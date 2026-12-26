package plus.maa.backend.config.external

import kotlinx.serialization.Serializable

@Serializable
data class TaskCron(
    val arkLevel: String = "-",
    val copilotUpdate: String = "-",
)
