package me.rerere.rikkahub.data.browser

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 内置浏览器 → 对话 的一次性交接通道。
 *
 * 浏览器里点「让 AI 处理此页」时把页面内容放进这里，然后退回对话；
 * ChatPage 收到后直接把内容发出去，用户不需要复制粘贴。
 * 用 StateFlow 而不是 Channel，是因为退回对话时页面可能刚重新进入组合，
 * 重放一次才能保证不丢这次交接。
 */
object BrowserAiHandoff {
    /** 正文最多带这么多字符，避免一次塞爆 context */
    const val MAX_TEXT_CHARS = 8000

    data class Payload(
        val url: String,
        val title: String,
        val text: String,
        /** 页面上的链接，正文抓不全时 AI 还能顺着链接继续看 */
        val links: List<String> = emptyList(),
    ) {
        /** 交给 AI 的消息正文 */
        fun toMessage(): String = buildString {
            appendLine("请处理这个网页：")
            if (title.isNotBlank()) appendLine("标题：$title")
            appendLine("网址：$url")
            if (text.isBlank()) {
                appendLine()
                appendLine("（正文没抓到，可能是空页或还没渲染完；需要的话用 browser 工具重新打开这个地址读取）")
            } else {
                appendLine()
                appendLine("页面正文：")
                append(text)
            }
            if (links.isNotEmpty()) {
                appendLine()
                appendLine("页面链接：")
                links.forEach { appendLine("- $it") }
            }
        }
    }

    private val _pending = MutableStateFlow<Payload?>(null)
    val pending: StateFlow<Payload?> = _pending.asStateFlow()

    fun offer(payload: Payload) {
        _pending.value = payload
    }

    /** 取走待处理的交接；只清掉自己读到的那一份，避免和后续交接打架 */
    fun consume(payload: Payload): Boolean = _pending.compareAndSet(payload, null)

    fun clear() {
        _pending.value = null
    }
}