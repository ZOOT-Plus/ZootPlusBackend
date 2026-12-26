package plus.maa.backend.config.external

import kotlinx.serialization.Serializable

@Serializable
data class Info(
    val title: String = "ZOOT Plus Backend API",
    val description: String = "ZOOT Plus Backend API",
    val frontendDomain: String = "https://prts.plus",
)
