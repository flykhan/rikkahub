package me.rerere.rikkahub.data.browser

import android.content.Context
import java.util.concurrent.ConcurrentHashMap

/**
 * 按会话隔离的浏览器实例池。
 *
 * 每个对话最多一个 WebView，避免不同对话互相串页；关掉对话或应用退出时统一释放。
 */
class BrowserSessionManager(private val appContext: Context) {

    private val sessions = ConcurrentHashMap<String, BrowserSession>()

    /** 同一个 key 复用同一个页面，[key] 一般用对话 ID */
    fun session(key: String): BrowserSession = sessions.getOrPut(key) {
        BrowserSession(appContext)
    }

    fun hasSession(key: String): Boolean = sessions.containsKey(key)

    fun close(key: String) {
        sessions.remove(key)?.close()
    }

    fun closeAll() {
        sessions.values.forEach { it.close() }
        sessions.clear()
    }

    companion object {
        /** 每个对话最多同时开的页面数（当前实现为 1，保留扩展位） */
        const val MAX_TABS_PER_SESSION = 1
    }
}