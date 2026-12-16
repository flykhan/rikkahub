package me.rerere.rikkahub.desktop

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import me.rerere.ai.ui.UIMessagePart
import me.rerere.workspace.WorkspaceArchiveMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * 桌面壳的冒烟测试：一个数据目录里同时放库和设置，能开、能读、能写。
 *
 * 这就是 P4 的第一条验收——不碰 UI，先把"桌面端能不能把跨平台模块装起来"钉死。
 */
class DesktopDataTest {

    private fun newDir(): File = Files.createTempDirectory("rikkahub-desktop").toFile()

    @Test
    fun `opens an empty data directory and reports a fresh database`() = runBlocking {
        val dir = newDir()
        val data = DesktopData.open(dir)

        assertEquals(emptyList<Any>(), data.conversationList())
        println("数据目录内容: " + dir.walkTopDown().joinToString { it.path.removePrefix(dir.path) })
        assertTrue("库文件要落在数据目录里", File(dir, "rikka_hub.db").isFile)

        val settings = data.currentSettings()
        assertEquals("sakura", settings.themeId)
        assertTrue(settings.assistants.isNotEmpty())

        data.close()
    }

    @Test
    fun `writes and reads conversations back through the shared dao`() = runBlocking {
        val dir = newDir()
        val data = DesktopData.open(dir)
        val entity = ConversationEntityFixture.newEntity()

        data.database.conversationDao().insert(entity)

        val conversations = data.conversationList()
        assertEquals(1, conversations.size)
        assertEquals("桌面第一条会话", conversations.single().title)
        assertTrue(data.summary().contains("会话数：1"))

        data.close()
    }

    @Test
    fun `reopening the same directory keeps the data`() = runBlocking {
        val dir = newDir()
        DesktopData.open(dir).use { data ->
            data.database.conversationDao().insert(ConversationEntityFixture.newEntity())
        }

        DesktopData.open(dir).use { reopened ->
            assertEquals(1, reopened.conversationList().size)
        }
    }

    @Test
    fun `settings survive a restart and keep the key names stable`() = runBlocking {
        val dir = newDir()
        val first = DesktopData.open(dir)
        val assistants = first.currentSettings().assistants
        first.saveSettings(first.currentSettings().copy(themeId = "midnight"))
        first.close()

        val second = DesktopData.open(dir)
        val reopened = second.currentSettings()
        assertEquals("midnight", reopened.themeId)
        assertEquals(assistants.map { it.id }, reopened.assistants.map { it.id })
        second.close()
    }

    @Test
    fun `reads a conversation back as model objects with its nodes`() = runBlocking {
        val dir = newDir()
        DesktopData.open(dir).use { data ->
            data.seedDemoConversations()

            val summaries = data.conversations.observeAll().first()
            assertEquals(2, summaries.size)

            val first = data.conversations.load(summaries.first().id)
            assertNotNull(first)
            assertEquals("桌面端第一次开窗", first!!.title)
            assertEquals(4, first.messageNodes.size)

            val texts = first.messageNodes.map { node ->
                node.messages.single().parts.filterIsInstance<UIMessagePart.Text>().single().text
            }
            assertTrue(texts.first().contains("这个版本能读我手机上的对话吗"))
            assertTrue(texts[1].contains("identity_hash"))
        }
    }

    @Test
    fun `exports a workspace archive on the host file system`() = runBlocking {
        val dir = newDir()
        DesktopData.open(dir).use { data ->
            data.workspaceDir().resolve("README.md").writeText("# 桌面工作区\n")

            val full = data.exportWorkspace(WorkspaceArchiveMode.FULL)
            assertTrue(full.stderr, full.ok)
            assertTrue(full.bytes > 0)
            assertNotNull(full.sha256)
            // 产物拷到 exports/ 下给用户看，文件区里那份只是中间物
            assertTrue(full.archivePath!!.endsWith(".tar.gz"))
            assertTrue(full.archivePath!!.contains("exports"))

            // 换一种模式再导一次：上一轮的产物必须先被删掉，否则会把旧的当本次结果
            val private = data.exportWorkspace(WorkspaceArchiveMode.PRIVATE)
            assertTrue(private.stderr, private.ok)
            assertNotEquals(full.archivePath, private.archivePath)
            assertFalse(File(dir, "exports/.stage/workspace").exists())
            // 工作区的文件没有被"清理 staging"顺手删掉
            assertTrue(data.workspaceDir().resolve("README.md").readText().contains("桌面工作区"))
        }
    }
}
