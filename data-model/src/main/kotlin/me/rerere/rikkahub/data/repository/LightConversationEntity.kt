package me.rerere.rikkahub.data.repository

/**
 * 会话列表分页用的轻量投影，不加载 message_node，只够列表页显示。
 */
data class LightConversationEntity(
    val id: String,
    val assistantId: String,
    val title: String,
    val isPinned: Boolean,
    val createAt: Long,
    val updateAt: Long,
    val folderId: String = "",
)
