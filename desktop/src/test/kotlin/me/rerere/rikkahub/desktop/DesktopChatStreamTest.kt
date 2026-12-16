package me.rerere.rikkahub.desktop

import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import me.rerere.ai.agent.AgentEvent
import me.rerere.ai.core.MessageRole
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.DEFAULT_ASSISTANT_ID
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/**
 * 发一条消息的端到端验证：起一个只会 SSE 的假服务器，走真实的 provider 实现。
 *
 * 这里不 mock `Provider`——`runAgent` → `OpenAIProvider` → HTTP → SSE 解析 → `UIMessage` 全都真跑，
 * 只有"对面是谁"换成了本机 127.0.0.1。这样在 CI 上不需要 key、不需要网络，也能证明流式与收尾是对的。
 */
class DesktopChatStreamTest {

    private lateinit var server: FakeOpenAiServer
    private lateinit var tempDir: File

    @Before
    fun setUp() {
        server = FakeOpenAiServer(
            chunks = listOf("你", "好", "，", "我", "是", "桌", "面", "版", "。")
        )
        server.start()
        tempDir = kotlin.io.path.createTempDirectory("rikkahub-chat-test").toFile()
    }

    @After
    fun tearDown() {
        server.stop()
        tempDir.deleteRecursively()
    }

    @Test
    fun `发送一条消息会收到流式片段并最终落库`() = runBlocking {
        val model = Model(modelId = "test-model", displayName = "测试模型")
        val provider = ProviderSetting.OpenAI(
            name = "本机",
            models = listOf(model),
            apiKey = "test-key",
            baseUrl = "http://127.0.0.1:${server.port}",
        )
        val settings = Settings(
            providers = listOf(provider),
            chatModelId = model.id,
            assistants = Settings().assistants.map {
                if (it.id == DEFAULT_ASSISTANT_ID) it.copy(chatModelId = model.id, systemPrompt = "你是测试助手") else it
            },
        )
        val conversation = Conversation(
            assistantId = DEFAULT_ASSISTANT_ID,
            messageNodes = emptyList(),
        )

        DesktopData.open(tempDir).use { data ->
            val base = data.appendUserMessage(conversation, "在吗")
            assertEquals(1, base.messageNodes.size)

            val events = withTimeout(30_000) { data.sendMessage(base, settings, "在吗").toList() }
            val finished = events.filterIsInstance<AgentEvent.Finished>().single()
            val streamed = events.filterIsInstance<AgentEvent.MessageUpdated>()
                .map { message ->
                    message.message.parts.filterIsInstance<UIMessagePart.Text>().joinToString(
                        ""
                    ) { it.text }
                }
            // 至少收到两次更新，且最后一次是完整正文——说明确实是流式拼起来的
            assertTrue("应该收到多段流式更新，实际 ${streamed.size} 次", streamed.size >= 2)
            assertEquals("你好，我是桌面版。", streamed.last())

            val saved = data.saveAssistantMessage(base, finished.message)
            assertEquals(2, saved.messageNodes.size)

            // 重新开一次库，确认真的写进去了（不是只活在内存里）
            val reloaded = data.conversations.load(conversation.id.toString())
            assertEquals(2, reloaded!!.messageNodes.size)
            val assistantMessage = reloaded.messageNodes[1].messages.single()
            assertEquals(MessageRole.ASSISTANT, assistantMessage.role)
            assertEquals(
                "你好，我是桌面版。",
                assistantMessage.parts.filterIsInstance<UIMessagePart.Text>().joinToString("") { it.text }
            )
            // 系统提示词真的发出去了
            assertEquals("你是测试助手", server.lastSystemPrompt)
        }
    }

    @Test
    fun `模型不存在时给出能看懂的错误`() = runBlocking {
        val settings = Settings(providers = emptyList())
        val conversation = Conversation(assistantId = DEFAULT_ASSISTANT_ID, messageNodes = emptyList())
        DesktopData.open(tempDir).use { data ->
            val error = runCatching { data.sendMessage(conversation, settings, "在吗").toList() }
                .exceptionOrNull()
            assertTrue("应该抛错，实际 $error", error != null)
            assertTrue(
                "错误信息要能看懂：${error?.message}",
                error?.message?.contains("模型") == true
            )
        }
    }

    /** MockWebServer：把整段 SSE 当响应体发出去，解析路径和真实流式完全一致。 */
    private class FakeOpenAiServer(private val chunks: List<String>) {
        private val server = mockwebserver3.MockWebServer()

        val port: Int get() = server.port

        @Volatile
        var lastSystemPrompt: String? = null
            private set

        fun start() {
            server.start()
            server.dispatcher = object : mockwebserver3.Dispatcher() {
                override fun dispatch(request: mockwebserver3.RecordedRequest): mockwebserver3.MockResponse {
                    val body = request.body?.utf8() ?: ""
                    lastSystemPrompt = Regex("\"role\":\\s*\"system\",\\s*\"content\":\\s*\"([^\"]*)\"")
                        .find(body)
                        ?.groupValues?.get(1)
                    return mockwebserver3.MockResponse.Builder()
                        .setHeader("Content-Type", "text/event-stream")
                        .body(sseBody(chunks))
                        .build()
                }
            }
        }

        fun stop() {
            runCatching { server.close() }
        }

        private fun sseBody(chunks: List<String>): String = buildString {
            chunks.forEach { chunk ->
                append(
                    """data: {"id":"chatcmpl-test","object":"chat.completion.chunk","created":1,"model":"test-model","choices":[{"index":0,"delta":{"content":"$chunk"},"finish_reason":null}]}"""
                )
                append("\n\n")
            }
            append(
                """data: {"id":"chatcmpl-test","object":"chat.completion.chunk","created":1,"model":"test-model","choices":[{"index":0,"delta":{},"finish_reason":"stop"}]}"""
            )
            append("\n\n")
            append("data: [DONE]\n\n")
        }
    }
}
