package me.rerere.rikkahub.data.db.fts

import kotlinx.coroutines.runBlocking
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.db.DesktopDatabase
import me.rerere.rikkahub.data.db.entity.ConversationEntity
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.MessageNode
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.uuid.Uuid

/**
 * 桌面端的全文搜索能不能用。
 *
 * 这条链路是这次移植里唯一"换了个实现"的领域能力：安卓的 `simple` 分词器来自
 * `libsimple.so`，桌面上没有，桌面改用 FTS5 内置的 `unicode61` + `snippet()`。
 * 所以必须证明：中文能按字索引、能搜出来、能给出高亮片段。
 */
class DesktopFtsTest {
    private val dir: File = Files.createTempDirectory("rikka-desktop-fts").toFile()
    private val path: File = File(dir, "rikka_hub.db")

    @AfterTest
    fun tearDown() {
        dir.deleteRecursively()
    }

    private fun message(text: String) = UIMessage(
        role = MessageRole.ASSISTANT,
        parts = listOf(UIMessagePart.Text(text)),
    )

    private fun conversation(title: String, vararg texts: String): Conversation = Conversation(
        id = Uuid.random(),
        assistantId = Uuid.parse("0950e2dc-9bd5-4801-afa3-aa887aa36b4e"),
        title = title,
        messageNodes = texts.map { MessageNode(messages = listOf(message(it))) },
    )

    private suspend fun Conversation.save(db: me.rerere.rikkahub.data.db.AppDatabase) {
        db.conversationDao().insert(
            ConversationEntity(
                id = id.toString(),
                assistantId = assistantId.toString(),
                title = title,
                nodes = "[]",
                createAt = updateAt.toEpochMilli(),
                updateAt = updateAt.toEpochMilli(),
                chatSuggestions = "[]",
                isPinned = false,
            )
        )
    }

    private suspend fun Conversation.persist(db: me.rerere.rikkahub.data.db.AppDatabase, fts: MessageFtsManager) {
        save(db)
        fts.indexConversation(this)
    }

    @Test
    fun `中文消息能被搜出来，并给出高亮片段`() = runBlocking {
        val db = DesktopDatabase.open(path.absolutePath)
        try {
            val fts = MessageFtsManager(DesktopFtsDriver(db), TrigramFtsDialect)
            fts.ensureTables()

            val conversation = conversation(
                title = "桌面端移植",
                "我们把 RikkaHub 的领域层搬到了 JVM 上，中文搜索仍然可用。",
                "第二句话里提到香蕉和苹果，用于测试多片段。",
            )
            conversation.persist(db, fts)

            val hits = fts.search("中文搜索")
            assertEquals(1, hits.size, "应该只命中第一条消息")
            assertEquals(conversation.messageNodes.first().messages.first().id.toString(), hits.single().messageId)
            assertEquals("桌面端移植", hits.single().title)
            assertTrue(hits.single().snippet.contains("中文搜索"), "片段应包含关键词本身：${hits.single().snippet}")
            assertTrue(hits.single().snippet.contains("["), "片段应带高亮标记：${hits.single().snippet}")
        } finally {
            db.close()
        }
    }

    @Test
    fun `重新索引不会留下重复行`() = runBlocking {
        val db = DesktopDatabase.open(path.absolutePath)
        try {
            val fts = MessageFtsManager(DesktopFtsDriver(db), TrigramFtsDialect)
            fts.ensureTables()

            val conversation = conversation(title = "重复索引", "同一句话被索引两次不应该变成两条结果。")
            conversation.save(db)
            repeat(3) { fts.indexConversation(conversation) }

            assertEquals(1, fts.search("索引两次").size)
        } finally {
            db.close()
        }
    }

    @Test
    fun `删掉会话后搜不到它`() = runBlocking {
        val db = DesktopDatabase.open(path.absolutePath)
        try {
            val fts = MessageFtsManager(DesktopFtsDriver(db), TrigramFtsDialect)
            fts.ensureTables()

            val conversation = conversation(title = "临时会话", "这段文字在删除之后不应该再出现在搜索结果里。")
            conversation.persist(db, fts)
            assertEquals(1, fts.search("删除之后").size)

            fts.deleteConversation(conversation.id.toString())
            assertEquals(0, fts.search("删除之后").size)
        } finally {
            db.close()
        }
    }
}
