package me.rerere.rikkahub.data.db

import kotlinx.coroutines.flow.Flow
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.MessageNode
import kotlin.uuid.Uuid

/**
 * 会话的读写入口：桌面与手机共用。
 *
 * 读一直在这里；写只补了桌面用得到的最小一组——[replaceNodes] 按整条消息链覆盖。
 * 手机端的增量写（[me.rerere.rikkahub.data.model.editMessage] 那类）仍在 `ChatService`/`ConversationRepository`，
 * 那两个绑着 Scope、通知、协程宿主，还没跨平台。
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

    /**
     * 整条消息链覆盖写。
     *
     * 桌面端一次只发一条消息、加一个节点，用整链覆盖最省事也最不容易错位：
     * 先删该会话已有的节点行，再按顺序重新插入——节点序号是数组下标，改一条不该让后面的全部错位。
     * 没有用事务包住，两步之间崩溃会留下"会话行存在、节点缺失"，读取时会显示空会话，
     * 但不会读到错乱的消息（比节点半新半旧安全）。
     */
    suspend fun replaceNodes(conversation: Conversation) {
        val entity = conversation.toEntity()
        // 新会话先插、老会话才更新：message_node 有外键，先插节点会直接 FOREIGN KEY constraint failed
        if (database.conversationDao().existsById(entity.id)) {
            database.conversationDao().update(entity)
        } else {
            database.conversationDao().insert(entity)
        }
        database.messageNodeDao().deleteByConversation(conversation.id.toString())
        if (conversation.messageNodes.isNotEmpty()) {
            database.messageNodeDao().insertAll(
                conversation.messageNodes.mapIndexed { index, node ->
                    node.toEntity(conversation.id.toString(), index)
                }
            )
        }
    }
}
