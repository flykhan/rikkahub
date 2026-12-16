package me.rerere.rikkahub.desktop

import me.rerere.rikkahub.data.db.entity.ConversationEntity
import java.util.UUID

/** 造一条最小可用的会话记录；nodes 为空数组是合法的（没有消息的会话） */
object ConversationEntityFixture {
    fun newEntity(
        title: String = "桌面第一条会话",
        assistantId: String = "0950e2dc-9bd5-4801-afa3-aa887aa36b4e",
        now: Long = 1_765_843_200_000L,
    ): ConversationEntity = ConversationEntity(
        id = UUID.randomUUID().toString(),
        assistantId = assistantId,
        title = title,
        nodes = "[]",
        createAt = now,
        updateAt = now,
        chatSuggestions = "[]",
        isPinned = false,
    )
}
