package plus.maa.backend.repository.entity

import plus.maa.backend.controller.response.user.MaaUserInfo

fun UserEntity.toMaaUserInfo(): MaaUserInfo = MaaUserInfo(this)
