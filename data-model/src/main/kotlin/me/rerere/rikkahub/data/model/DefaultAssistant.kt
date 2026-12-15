package me.rerere.rikkahub.data.model

import kotlin.uuid.Uuid

/**
 * 内置助手的固定 id。放在数据层是因为 [Conversation] 的默认值要用它，
 * 而 Conversation 比 Settings 更底层（Settings 反过来依赖 Conversation 所在的模块）。
 */
val DEFAULT_ASSISTANT_ID = Uuid.parse("0950e2dc-9bd5-4801-afa3-aa887aa36b4e")
