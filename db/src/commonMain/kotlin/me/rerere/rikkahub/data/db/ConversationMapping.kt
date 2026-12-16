package me.rerere.rikkahub.data.db

import me.rerere.ai.ui.UIMessage
import me.rerere.rikkahub.data.db.entity.ConversationEntity
import me.rerere.rikkahub.data.db.entity.MessageNodeEntity
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.MessageNode
import me.rerere.rikkahub.utils.JsonInstant
import kotlin.uuid.Uuid

/**
 * 会话与表的互转。
 *
 * 这两段原来在 `app/.../data/repository/ConversationRepository.kt` 里，
 * 搬到这里是因为**桌面端也要读同一张表**：映射规则只能有一份，两处各写一遍迟早漂。
 * 里面没有任何 Android 依赖——用到的全是 `:data-model` 的模型与 `:ai-core` 的消息类型。
 */
fun Conversation.toEntity(): ConversationEntity {
    require(messageNodes.none { node -> node.messages.any { it.hasBase64Part() } }) {
        "会话里还留着 base64 内容，落库前要先转成文件"
    }
    return ConversationEntity(
        id = id.toString(),
        title = title,
        // nodes 现在存在单独的 message_node 表里，这里只留空数组占位
        nodes = "[]",
        createAt = createAt.toEpochMilli(),
        updateAt = updateAt.toEpochMilli(),
        assistantId = assistantId.toString(),
        chatSuggestions = JsonInstant.encodeToString(chatSuggestions),
        isPinned = isPinned,
        customSystemPrompt = customSystemPrompt ?: "",
        modeInjectionIds = JsonInstant.encodeToString(modeInjectionIds),
        lorebookIds = JsonInstant.encodeToString(lorebookIds),
        workspaceCwd = workspaceCwd ?: "",
        folderId = folderId?.toString() ?: "",
        config = config?.let { JsonInstant.encodeToString(it) } ?: "",
    )
}

fun MessageNode.toEntity(conversationId: String, index: Int): MessageNodeEntity = MessageNodeEntity(
    id = id.toString(),
    conversationId = conversationId,
    nodeIndex = index,
    messages = JsonInstant.encodeToString(messages),
    selectIndex = selectIndex,
)

fun MessageNodeEntity.toModel(isFavorite: Boolean = false): MessageNode = MessageNode(
    id = Uuid.parse(id),
    messages = JsonInstant.decodeFromString<List<UIMessage>>(messages),
    selectIndex = selectIndex,
    isFavorite = isFavorite,
)

fun ConversationEntity.toModel(messageNodes: List<MessageNode>): Conversation = Conversation(
    id = Uuid.parse(id),
    title = title,
    messageNodes = messageNodes.filter { it.messages.isNotEmpty() },
    createAt = java.time.Instant.ofEpochMilli(createAt),
    updateAt = java.time.Instant.ofEpochMilli(updateAt),
    assistantId = Uuid.parse(assistantId),
    chatSuggestions = JsonInstant.decodeFromString(chatSuggestions),
    isPinned = isPinned,
    customSystemPrompt = customSystemPrompt.ifEmpty { null },
    modeInjectionIds = JsonInstant.decodeFromString(modeInjectionIds),
    lorebookIds = JsonInstant.decodeFromString(lorebookIds),
    workspaceCwd = workspaceCwd.ifEmpty { null },
    folderId = folderId.ifEmpty { null }?.let { Uuid.parse(it) },
    config = config.ifEmpty { null }?.let { JsonInstant.decodeFromString(it) },
)
