package plus.maa.backend.common

class MaaResultException(
    val status: MaaStatusCode,
    message: String? = status.message,
    cause: Throwable? = null,
) : RuntimeException(message, cause)
