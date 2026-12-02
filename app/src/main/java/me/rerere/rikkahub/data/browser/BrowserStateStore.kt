package me.rerere.rikkahub.data.browser

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import me.rerere.rikkahub.utils.JsonInstant
import java.io.File

@Serializable
data class BrowserTabState(
    val url: String = "about:blank",
    val title: String = "新标签页",
)

@Serializable
data class BrowserSessionState(
    val tabs: List<BrowserTabState> = listOf(BrowserTabState()),
    val currentIndex: Int = 0,
    val history: List<String> = emptyList(),
    /** bing / google / baidu / duckduckgo */
    val searchEngine: String = "bing",
)

/**
 * 浏览器状态持久化：标签页、当前页、历史、搜索引擎。
 * 退出浏览器页或应用重启后能恢复，不再每次回到空白首页。
 */
class BrowserStateStore(private val context: Context) {

    private val file: File
        get() = File(context.filesDir, "browser_session.json")

    fun load(): BrowserSessionState = runCatching {
        if (!file.isFile) BrowserSessionState()
        else JsonInstant.decodeFromString<BrowserSessionState>(file.readText())
    }.getOrDefault(BrowserSessionState())

    fun save(state: BrowserSessionState) {
        runCatching { file.writeText(JsonInstant.encodeToString(state)) }
    }
}
