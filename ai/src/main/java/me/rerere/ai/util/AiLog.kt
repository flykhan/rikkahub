package me.rerere.ai.util

/**
 * `:ai` 是纯 JVM 模块（桌面端也要吃这份字节码），不能直接调 `android.util.Log`。
 *
 * 默认输出到 stdout；安卓侧在 `RikkaHubApp` 里把 [sink] 换成 Logcat，
 * 桌面侧什么都不用做——终端里看得见就够。
 */
object AiLog {
    @Volatile
    var sink: (priority: Int, tag: String, message: String, throwable: Throwable?) -> Unit =
        { _, tag, message, throwable ->
            println("[$tag] $message")
            throwable?.printStackTrace()
        }

    /** 请求体日志开关；安卓侧按 `BuildConfig.DEBUG` 赋值，桌面默认关（请求体可能几十 MB）。 */
    @Volatile
    var requestLoggingEnabled: Boolean = false

    fun i(tag: String, message: String) = sink(4, tag, message, null)
    fun d(tag: String, message: String) = sink(3, tag, message, null)
    fun w(tag: String, message: String, throwable: Throwable? = null) = sink(5, tag, message, throwable)
    fun e(tag: String, message: String, throwable: Throwable? = null) = sink(6, tag, message, throwable)
}
