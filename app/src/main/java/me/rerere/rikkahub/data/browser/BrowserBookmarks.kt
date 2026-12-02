package me.rerere.rikkahub.data.browser

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import me.rerere.rikkahub.utils.JsonInstant
import java.io.File

@Serializable
data class BrowserBookmark(
    val url: String,
    val title: String = "",
    val createdAt: Long = System.currentTimeMillis(),
)

/**
 * 浏览器书签，存成文件区的 JSON。
 * 数据量很小（几十条），每次读写整份，不需要数据库。
 */
class BrowserBookmarks(private val context: Context) {

    private val file: File
        get() = File(context.filesDir, "browser_bookmarks.json")

    fun load(): List<BrowserBookmark> = runCatching {
        if (!file.isFile) emptyList()
        else JsonInstant.decodeFromString<List<BrowserBookmark>>(file.readText())
    }.getOrDefault(emptyList())

    fun save(bookmarks: List<BrowserBookmark>) {
        runCatching {
            file.writeText(JsonInstant.encodeToString(bookmarks))
        }
    }

    fun add(bookmark: BrowserBookmark): List<BrowserBookmark> {
        val current = load()
        if (current.any { it.url == bookmark.url }) return current
        val next = current + bookmark
        save(next)
        return next
    }

    fun remove(url: String): List<BrowserBookmark> {
        val next = load().filterNot { it.url == url }
        save(next)
        return next
    }
}