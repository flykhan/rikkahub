package me.rerere.rikkahub.desktop

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.toSettings
import me.rerere.rikkahub.data.db.AppDatabase
import me.rerere.rikkahub.data.db.DesktopDatabase
import me.rerere.rikkahub.data.db.entity.ConversationEntity
import java.io.File

/**
 * 桌面入口。
 *
 * 两个模式：
 * - 默认：开窗口，列出发件箱里的会话
 * - `--headless`：不碰 UI，只把数据目录里的库和设置读一遍再退出——CI 用它做冒烟
 */
fun main(args: Array<String>) {
    val options = DesktopOptions.parse(args)
    val data = DesktopData.open(options.dataDir)

    if (options.headless) {
        val summary = runBlocking { data.summary() }
        println(summary)
        data.close()
        return
    }

    application {
        Window(onCloseRequest = ::exitApplication, title = "RikkaHub+") {
            MaterialTheme {
                ConversationList(data)
            }
        }
    }
    data.close()
}

private class DesktopOptions(
    val dataDir: File,
    val headless: Boolean,
) {
    companion object {
        fun parse(args: Array<String>): DesktopOptions {
            var dataDir = File(System.getProperty("user.home"), ".rikkahub")
            var headless = false
            var index = 0
            while (index < args.size) {
                when (val argument = args[index]) {
                    "--headless" -> headless = true
                    "--data-dir" -> {
                        index++
                        require(index < args.size) { "--data-dir 后面要跟目录" }
                        dataDir = File(args[index])
                    }
                    else -> error("未知参数：$argument")
                }
                index++
            }
            return DesktopOptions(dataDir.absoluteFile, headless)
        }
    }
}

/**
 * 桌面版的数据入口：一个数据目录同时装着库和设置。
 *
 * 安卓那边这两样由 Context 决定位置（`filesDir/databases` 与 `filesDir/datastore`），
 * 桌面上换成用户可见的目录，其余逻辑完全一致。
 */
class DesktopData private constructor(
    val dataDir: File,
    val database: AppDatabase,
    private val store: DesktopSettingsStore,
    private val settings: Flow<Settings>,
) : java.io.Closeable {
    suspend fun currentSettings(): Settings = settings.first()

    suspend fun saveSettings(settings: Settings) = store.save(settings)

    suspend fun conversations(): List<ConversationEntity> = database.conversationDao().getAll().first()

    suspend fun summary(): String {
        val settings = currentSettings()
        val conversations = conversations()
        return buildString {
            appendLine("数据目录：$dataDir")
            appendLine("会话数：${conversations.size}")
            appendLine("助手数：${settings.assistants.size}")
            appendLine("主题：${settings.themeId}")
            conversations.take(5).forEach { appendLine("  · ${it.title}") }
        }.trim()
    }

    override fun close() {
        database.close()
    }

    companion object {
        fun open(dataDir: File): DesktopData {
            dataDir.mkdirs()
            val database = DesktopDatabase.openAt(File(dataDir, "rikka_hub.db"))
            val store = DesktopSettingsStore(File(dataDir, "datastore/settings.preferences_pb"))
            return DesktopData(dataDir, database, store, store.settings)
        }
    }
}

@androidx.compose.runtime.Composable
private fun ConversationList(data: DesktopData) {
    var conversations by remember { mutableStateOf<List<ConversationEntity>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        runCatching { data.conversations() }
            .onSuccess { conversations = it }
            .onFailure { error = it.message ?: it.toString() }
    }

    Surface(modifier = Modifier.fillMaxSize()) {
        val list = conversations
        when {
            error != null -> Text("读取会话失败：$error", modifier = Modifier.padding(24.dp))
            list == null -> CircularProgressIndicator(modifier = Modifier.padding(24.dp))
            list.isEmpty() -> Text("还没有会话", modifier = Modifier.padding(24.dp))
            else -> LazyColumn(
                modifier = Modifier.fillMaxSize().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(list, key = { it.id }) { conversation ->
                    Card {
                        Column(Modifier.padding(16.dp)) {
                            Text(conversation.title, style = MaterialTheme.typography.titleMedium)
                            Text(
                                conversation.updateAt.toString(),
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                }
            }
        }
    }
}
