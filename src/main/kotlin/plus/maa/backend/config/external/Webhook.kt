package plus.maa.backend.config.external

import kotlinx.serialization.Serializable

@Serializable
data class Webhook(
    val levelSyncApiKey: String = MISSING,
) {
    companion object {
        const val MISSING = "MISSING"
    }
}
