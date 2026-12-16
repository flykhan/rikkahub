package me.rerere.rikkahub.data.db

import kotlinx.coroutines.flow.Flow
import kotlin.uuid.Uuid
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.MessageNode

/**
 * 读会话：桌面与手机共用。
 *
 * 只做"取出来"这件事——写入与流式更新仍在 `ChatService`/`ConversationRepository` 里，
 * 那两个都还没跨平台（绑着 Scope、通知、协程宿主）。
 */
class ConversationStore(private val database: AppDatabase) {

    fun observeAll(): Flow<List<me.rerere.rikkahub.data.db.entity.ConversationEntity>> =
        database.conversationDao().getAll()

    /**
     * 分页取节点，单页太大时跳过而不是整会话失败。
     *
     * 跳过是有代价的（那一页消息读不出来），但拉黑比让一个 20MB 的会话打不开强；
     * 这个行为是从安卓那边原样继承的，别改成"失败即报错"。
     */
    suspend fun loadNodes(conversationId: String): List<MessageNode> {
        // 不开事务：KMP 版 Room 没有 withTransaction（room-ktx 没 common 变体），
        // 而这里只读——每次 DAO 调用自带事务，读到的快照最多差一页，对只读展示够用。
        val favoriteNodeIds = database.favoriteDao()
            .getFavoriteNodeIdsOfConversation(conversationId)
            .mapNotNull { runCatching { Uuid.parse(it) }.getOrNull() }
            .toSet()

        val nodes = mutableListOf<MessageNode>()
        var offset = 0
        val pageSize = 64
        while (true) {
            val page = runCatching {
                database.messageNodeDao().getNodesOfConversationPaged(conversationId, pageSize, offset)
            }.getOrNull()
            if (page.isNullOrEmpty()) break
            page.forEach { entity ->
                nodes += entity.toModel(isFavorite = favoriteNodeIds.contains(Uuid.parse(entity.id)))
            }
            offset += page.size
        }
        return nodes
    }

    suspend fun load(conversationId: String): Conversation? {
        val entity = database.conversationDao().getConversationById(conversationId) ?: return null
        return entity.toModel(loadNodes(conversationId))
    }
}