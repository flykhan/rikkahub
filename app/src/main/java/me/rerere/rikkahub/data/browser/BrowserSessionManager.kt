package me.rerere.rikkahub.data.browser

import android.content.Context

/**
 * 应用级浏览器实例。
 *
 * 只有一份 WebView：浏览器页（用户看的）和 browser 工具（AI 操作的）用的是同一个实例，
 * 所以页面、登录态、表单、滚动位置天然一致，不再出现「你看到的是这页、AI 说的是那页」。
 *
 * 需要多标签时在 UI 层管理（切换标签 = 同一实例 loadUrl），不再按对话建多个隐藏 WebView。
 */
class BrowserSessionManager(private val appContext: Context) {

    private val session = BrowserSession(appContext)

    fun session(): BrowserSession = session

    fun closeAll() {
        session.close()
    }
}