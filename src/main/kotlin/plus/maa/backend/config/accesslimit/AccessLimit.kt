package plus.maa.backend.config.accesslimit

import java.lang.annotation.Inherited

/** 同一 IP 对同一路径最多连续请求 [times] 次，每次放行后重新计时 [second] 秒。 */
@Inherited
@MustBeDocumented
@Target(
    AnnotationTarget.FIELD,
    AnnotationTarget.CLASS,
    AnnotationTarget.FUNCTION,
    AnnotationTarget.PROPERTY_GETTER,
    AnnotationTarget.PROPERTY_SETTER,
)
@Retention(
    AnnotationRetention.RUNTIME,
)
annotation class AccessLimit(
    val times: Int = 3,
    val second: Int = 10,
)
