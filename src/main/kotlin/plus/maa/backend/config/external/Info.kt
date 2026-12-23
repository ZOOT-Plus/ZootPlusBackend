package plus.maa.backend.config.external

import kotlinx.serialization.Serializable

@Serializable
data class Info(
    var title: String = "ZOOT Plus Backend API",
    var description: String = "ZOOT Plus Backend API",
    var domain: String = "https://prts.maa.plus",
    var frontendDomain: String = "https://prts.plus",
)
