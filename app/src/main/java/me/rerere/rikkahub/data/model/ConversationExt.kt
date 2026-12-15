package me.rerere.rikkahub.data.model

import android.net.Uri
import androidx.core.net.toUri
import me.rerere.ai.provider.Model
import me.rerere.ai.ui.ModelSnapshot
import me.rerere.ai.ui.UIMessage
import me.rerere.rikkahub.data.datastore.Settings
import kotlin.uuid.Uuid

/**
 * Conversation 的数据部分在 :data-model 里（桌面也要用），这里只留必须在 Android 侧的两件事：
 * 把本地附件地址变成 Uri、把设置里的模型补成消息快照。
 */

fun Conversation.withFiles(): List<Uri> =
    messageNodes
        .flatMap { node -> node.messages.flatMap { it.parts } }
        .localFileUrls()
        .map { it.toUri() }

/**
 * 给还没有模型快照的消息补上快照，没有可补的消息时原样返回。
 *
 * 在保存会话时调用：新生成的消息由此带上快照，引入快照之前的旧消息也在会话下次保存时补齐。
 * 模型已经被删除的旧消息无从补起，保持原样。
 */
fun Conversation.fillModelSnapshots(settings: Settings): Conversation {
    val models = settings.providers.flatMap { it.models }.associateBy { it.id }
    val nodes = messageNodes.map { node ->
        val messages = node.messages.map { it.fillModelSnapshot(models) }
        if (messages == node.messages) node else node.copy(messages = messages)
    }
    return if (nodes == messageNodes) this else copy(messageNodes = nodes)
}

private fun UIMessage.fillModelSnapshot(models: Map<Uuid, Model>): UIMessage {
    if (modelSnapshot != null) return this
    val model = modelId?.let(models::get) ?: return this
    return copy(modelSnapshot = ModelSnapshot(modelId = model.modelId, displayName = model.displayName))
}
