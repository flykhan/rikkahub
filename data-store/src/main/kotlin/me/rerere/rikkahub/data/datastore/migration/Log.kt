package me.rerere.rikkahub.data.datastore.migration

/**
 * 迁移代码不要 android.util.Log —— 它在桌面上不存在，而这层是两端共用的。
 * 目前只有一处 error 级别的日志，输出到 stderr 足够；真要接日志系统再换。
 */
internal object Log {
    fun e(tag: String, message: String, throwable: Throwable? = null) {
        System.err.println("[$tag] $message")
        throwable?.printStackTrace()
    }
}
