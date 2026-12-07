package plus.maa.backend.controller.response

import io.swagger.v3.oas.annotations.media.Schema
import kotlinx.serialization.Serializable

/**
 * @author AnselYuki
 */
@Serializable
data class MaaResult<out T>(
    val statusCode: Int,
    @field:Schema(requiredMode = Schema.RequiredMode.NOT_REQUIRED)
    val message: String?,
    @field:Schema(requiredMode = Schema.RequiredMode.NOT_REQUIRED)
    val data: T?,
) {
    companion object {
        fun <T> success(data: T): MaaResult<T> = success(null, data)

        fun success(): MaaResult<Unit> = success(null, Unit)

        fun <T> success(msg: String?, data: T?): MaaResult<T> = MaaResult(200, msg, data)

        fun fail(code: Int, msg: String?): MaaResult<Nothing> = MaaResult(code, msg, null)
    }
}
