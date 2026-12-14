package plus.maa.backend.common.utils.converter

import plus.maa.backend.controller.response.copilotset.CopilotSetListRes
import plus.maa.backend.controller.response.copilotset.CopilotSetRes
import plus.maa.backend.repository.entity.CopilotSetEntity

fun CopilotSetEntity.toListRes(creator: String) = CopilotSetListRes(
    id = id,
    name = name,
    description = description,
    creatorId = creatorId.toString(),
    creator = creator,
    status = status,
    createTime = createTime,
    updateTime = updateTime,
    copilotIds = copilotIds,
)

fun CopilotSetEntity.toDetailRes(creator: String) = CopilotSetRes(
    id = id,
    name = name,
    description = description,
    copilotIds = copilotIds,
    creatorId = creatorId.toString(),
    creator = creator,
    createTime = createTime,
    updateTime = updateTime,
    status = status,
)
