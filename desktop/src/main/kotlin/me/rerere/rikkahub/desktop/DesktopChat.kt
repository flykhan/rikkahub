package me.rerere.rikkahub.desktop

import kotlinx.coroutines.flow.Flow
import me.rerere.ai.agent.AgentEvent
import me.rerere.ai.agent.AgentFinishReason
import me.rerere.ai.agent.AgentHooks
import me.rerere.ai.agent.AgentRequest
import me.rerere.ai.agent.StepRequest
import me.rerere.ai.agent.runAgent
import me.rerere.ai.core.MessageRole
import me.rerere.ai.provider.AccountCredentialProvider
import me.rerere.ai.provider.ProviderManager
import me.rerere.ai.provider.TextGenerationParams
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.ai.ui.isEmptyInputMessage
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.findProvider
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.getAssistantOf
import me.rerere.rikkahub.data.model.getChatModelOf
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/**
 * 桌面端的"发一条消息"。
 *
 * 这一层刻意很薄：消息拼装、上下文裁剪、模板/正则/记忆这些 transformers 都还在 `:app` 里没搬过来，
 * 所以这里只做最直白的一件事——系统提示词 + 全部历史丢给 `runAgent`，把模型回的流式内容交给 UI。
 * 好处是模型列表、协议差异、SSE 解析、重试、工具循环全部走 `:ai` 里被手机端验证过多年的那份实现。
 */
class DesktopChat(
    private val providerManager: ProviderManager = defaultProviderManager(),
) {

    /**
     * 发一条用户消息，返回这次运行的事件流。
     *
     * 调用方负责取消（取消时最后一个 `MessageUpdated` 就是已经收到的内容）。
     */
    fun send(
        conversation: Conversation,
        settings: Settings,
        text: String,
    ): Flow<AgentEvent> {
        val assistant = settings.getAssistantOf(conversation)
        val model = settings.getChatModelOf(conversation)
            ?: error("这个会话没有可用的模型，请先在设置里挑一个")
        val providerSetting = model.findProvider(settings.providers)
            ?: error("模型 ${model.displayName} 已经不在任何提供商里了")

        val userMessage = UIMessage(
            role = MessageRole.USER,
            parts = listOf(UIMessagePart.Text(text)),
            modelId = model.id,
        )
        val history = conversation.currentMessages() + userMessage
        check(!history.flatMap { it.parts }.isEmptyInputMessage()) { "消息是空的" }

        val provider = providerManager.getProviderByType(providerSetting)
        val request = AgentRequest(
            provider = provider,
            providerSetting = providerSetting,
            messages = history,
            tools = emptyList(), // 工具要 ChatToolFactory，属于 P7
            stream = assistant.streamOutput,
            maxSteps = 1, // 没有工具，一步就能收尾
        )

        return runAgent(
            request = request,
            hooks = object : AgentHooks {
                override suspend fun prepareStep(messages: List<UIMessage>): StepRequest {
                    val systemPrompt = assistant.systemPrompt.trim()
                    val withSystem = if (systemPrompt.isEmpty()) {
                        messages
                    } else {
                        listOf(
                            UIMessage(
                                role = MessageRole.SYSTEM,
                                parts = listOf(UIMessagePart.Text(systemPrompt)),
                            )
                        ) + messages
                    }
                    return StepRequest(
                        messages = withSystem,
                        params = TextGenerationParams(
                            model = model,
                            temperature = assistant.temperature,
                            topP = assistant.topP,
                            maxTokens = assistant.maxTokens,
                            customHeaders = assistant.customHeaders + model.customHeaders,
                            customBody = assistant.customBodies + model.customBodies,
                        ),
                    )
                }

                override suspend fun shouldPause(message: UIMessage): Boolean = false
            }
        )
    }

    companion object {
        /** 桌面端没有登录态，ChatGPT/Grok 这类要账号的 provider 会直接抛未登录 */
        private val noCredentials = AccountCredentialProvider { _, _ ->
            error("桌面端暂不支持需要账号登录的提供商，请用 API Key")
        }

        fun defaultProviderManager(): ProviderManager = ProviderManager(
            client = OkHttpClient.Builder()
                .connectTimeout(30, TimeUnit.SECONDS)
                .readTimeout(5, TimeUnit.MINUTES)
                .writeTimeout(5, TimeUnit.MINUTES)
                .build(),
            cacheDir = null,
            accountCredentials = noCredentials,
        )
    }
}

/** 当前分支上选中的那条消息链 */
private fun Conversation.currentMessages(): List<UIMessage> = messageNodes.mapNotNull { node ->
    node.messages.getOrNull(node.selectIndex)
}

/** 给 UI 用的一句话总结 */
fun AgentFinishReason.describe(): String = when (this) {
    AgentFinishReason.Completed -> "完成"
    is AgentFinishReason.AwaitingApproval -> "等待审批"
    AgentFinishReason.Paused -> "已暂停"
    AgentFinishReason.StepLimitReached -> "达到步数上限"
}
