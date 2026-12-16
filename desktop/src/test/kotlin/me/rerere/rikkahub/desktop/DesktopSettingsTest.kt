package me.rerere.rikkahub.desktop

import kotlinx.coroutines.runBlocking
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ProviderSetting
import me.rerere.rikkahub.data.datastore.findProvider
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.DEFAULT_ASSISTANT_ID
import me.rerere.rikkahub.data.model.getChatModelOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 设置屏要保证的三件事：改完能存住、重开还在、存下的东西能被发消息那条链路用上。
 *
 * 最后一条是关键——界面上填好 API Key 与模型，`getChatModelOf` + `findProvider` 得真的
 * 反查到那个 provider，否则点发送还是会报"没有配置模型"。
 */
class DesktopSettingsTest {

    private fun tempDir(): File = kotlin.io.path.createTempDirectory("rikkahub-settings-test").toFile()

    @Test
    fun `保存提供商与模型后重开数据目录还在`() = runBlocking {
        val dir = tempDir()
        try {
            val model = Model(modelId = "gpt-4o-mini", displayName = "小模型")
            val provider = ProviderSetting.OpenAI(
                name = "我的中转",
                apiKey = "sk-test-123",
                baseUrl = "https://example.com/v1",
                models = listOf(model),
            )

            DesktopData.open(dir).use { data ->
                val settings = data.currentSettings()
                data.saveSettings(
                    settings.copy(
                        providers = settings.providers + provider,
                        chatModelId = model.id,
                    )
                )
            }

            DesktopData.open(dir).use { data ->
                val reloaded = data.currentSettings()
                val saved = reloaded.providers.firstOrNull { it.name == "我的中转" }
                assertNotNull("提供商应该存住了", saved)
                assertTrue("类型要保持 OpenAI 兼容", saved is ProviderSetting.OpenAI)
                assertEquals("sk-test-123", (saved as ProviderSetting.OpenAI).apiKey)
                assertEquals("https://example.com/v1", saved.baseUrl)
                assertEquals(listOf("gpt-4o-mini"), saved.models.map { it.modelId })
                assertEquals(model.id, reloaded.chatModelId)

                // 发消息那条链路真的能用上这份设置
                val conversation = Conversation(assistantId = DEFAULT_ASSISTANT_ID, messageNodes = emptyList())
                val chatModel = reloaded.getChatModelOf(conversation)
                assertNotNull("应该解析出聊天模型", chatModel)
                val resolved = chatModel!!.findProvider(reloaded.providers)
                assertEquals("我的中转", resolved?.name)
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `删掉提供商之后默认模型不再解析到它`() = runBlocking {
        val dir = tempDir()
        try {
            val model = Model(modelId = "temp-model", displayName = "临时")
            val provider = ProviderSetting.Claude(name = "临时", apiKey = "k", models = listOf(model))
            val conversation = Conversation(assistantId = DEFAULT_ASSISTANT_ID, messageNodes = emptyList())

            DesktopData.open(dir).use { data ->
                val settings = data.currentSettings()
                data.saveSettings(settings.copy(providers = listOf(provider), chatModelId = model.id))
                assertNotNull(
                    "刚存进去时应该能解析",
                    data.currentSettings().getChatModelOf(conversation),
                )

                val before = data.currentSettings()
                data.saveSettings(before.copy(providers = emptyList()))
                assertEquals(
                    "提供商删光之后就不该再解析出模型",
                    null,
                    data.currentSettings().getChatModelOf(conversation),
                )
            }
        } finally {
            dir.deleteRecursively()
        }
    }
}
