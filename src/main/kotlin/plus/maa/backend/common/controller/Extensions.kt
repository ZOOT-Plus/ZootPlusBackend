package plus.maa.backend.common.controller

import plus.maa.backend.common.Page

fun <T : Any> Page<T>.toDto() = PagedDTO(hasNext, request.index + 1, total, items)
