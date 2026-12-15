package me.rerere.rikkahub.data.db

import androidx.room.useReaderConnection
import kotlinx.coroutines.runBlocking
import me.rerere.rikkahub.data.db.entity.ConversationEntity
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 桌面端能否真的开库、写库、再打开。
 *
 * 这不是"能不能编译"的测试，是"同一个 schema 在 JVM 上真的能跑"的测试：
 * 断言 user_version 是 34（与安卓的库版本一致）、中文能原样存回、关掉再开数据还在。
 */
class DesktopDatabaseTest {
    private val dir: File = Files.createTempDirectory("rikka-desktop-db").toFile()
    private val path = File(dir, "rikka_hub.db").absolutePath

    @AfterTest
    fun tearDown() {
        dir.deleteRecursively()
    }

    private fun conversation(id: String, title: String) = ConversationEntity(
        id = id,
        assistantId = "0950e2dc-9bd5-4801-afa3-aa887aa36b4e",
        title = title,
        nodes = "[]",
        createAt = 1_760_000_000_000,
        updateAt = 1_760_000_000_000,
        chatSuggestions = "[]",
        isPinned = false,
    )

    @Test
    fun `创建库并写入中文会话`() = runBlocking {
        val db = DesktopDatabase.open(path)
        try {
            db.conversationDao().insert(conversation("c1", "写一个 KMP 桌面端"))

            val loaded = db.conversationDao().getConversationById("c1")
            assertEquals("写一个 KMP 桌面端", loaded?.title)
            assertTrue(File(path).exists(), "数据库文件应该落在给定路径")
        } finally {
            db.close()
        }
    }

    @Test
    fun `库版本与安卓一致`() = runBlocking {
        val db = DesktopDatabase.open(path)
        try {
            val version = db.useReaderConnection { transactor ->
                transactor.usePrepared("PRAGMA user_version") { st ->
                    st.step()
                    st.getInt(0)
                }
            }
            assertEquals(34, version, "桌面库必须是 v34，才能与安卓的库互通")
        } finally {
            db.close()
        }
    }

    @Test
    fun `schema 身份哈希与安卓的库一致`() = runBlocking {
        val db = DesktopDatabase.open(path)
        try {
            val hash = db.useReaderConnection { transactor ->
                transactor.usePrepared("SELECT identity_hash FROM room_master_table WHERE id = 42") { st ->
                    st.step()
                    st.getText(0)
                }
            }
            // 这个值来自 db/schemas/34.json，也是安卓上 v34 库文件里 room_master_table 的值。
            // 只要它一致，桌面和安卓打开的就是同一个 schema，而不是"看起来像"。
            assertEquals("4c94f9b43fb6614c97afcc5e53648650", hash)
        } finally {
            db.close()
        }
    }

    @Test
    fun `关掉再打开数据还在`() = runBlocking {
        val first = DesktopDatabase.open(path)
        try {
            first.conversationDao().insert(conversation("c2", "第二次打开"))
        } finally {
            first.close()
        }

        val second = DesktopDatabase.open(path)
        try {
            assertEquals("第二次打开", second.conversationDao().getConversationById("c2")?.title)
        } finally {
            second.close()
        }
    }
}
