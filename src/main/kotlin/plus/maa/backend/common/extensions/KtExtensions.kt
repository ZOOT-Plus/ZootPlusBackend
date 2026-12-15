package plus.maa.backend.common.extensions

inline fun <T> T?.requireNotNull(lazyMessage: () -> Any): T = requireNotNull(this, lazyMessage)

fun meetAll(vararg cond: Boolean) = cond.all { it }
