package me.rerere.rikkahub.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.db.AppDatabase
import me.rerere.rikkahub.data.db.ConversationStore
import me.rerere.rikkahub.data.db.toEntity
import me.rerere.rikkahub.data.db.DesktopDatabase
import me.rerere.rikkahub.data.model.Conversation
import java.io.File
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val TIME_FORMAT: DateTimeFormatter =
    DateTimeFormatter.ofPattern("MM-dd HH:mm").withZone(ZoneId.systemDefault())

/**
 * 桌面入口。
 *
 * 两个模式：
 * - 默认：开窗口，左边会话列表、右边对话内容
 * - `--headless`：不碰 UI，只把数据目录里的库和设置读一遍再退出——CI 用它做冒烟
 */
fun main(args: Array<String>) {
    val options = DesktopOptions.parse(args)
    val data = DesktopData.open(options.dataDir)

    if (options.seedDemo) {
        runBlocking { data.seedDemoConversations() }
    }

    if (options.headless) {
        val summary = runBlocking { data.summary() }
        println(summary)
        data.close()
        return
    }

    application {
        Window(onCloseRequest = ::exitApplication, title = "RikkaHub+") {
            MaterialTheme {
                DesktopApp(data)
            }
        }
    }
    data.close()
}

private class DesktopOptions(
    val dataDir: File,
    val headless: Boolean,
    /** 开发用：往空数据目录里塞两条示范会话，方便看界面。 */
    val seedDemo: Boolean,
) {
    companion object {
        fun parse(args: Array<String>): DesktopOptions {
            var dataDir = File(System.getProperty("user.home"), ".rikkahub")
            var headless = false
            var seedDemo = false
            var index = 0
            while (index < args.size) {
                when (val argument = args[index]) {
                    "--headless" -> headless = true
                    "--seed-demo" -> seedDemo = true
                    "--data-dir" -> {
                        index++
                        require(index < args.size) { "--data-dir 后面要跟目录" }
                        dataDir = File(args[index])
                    }
                    else -> error("未知参数：$argument")
                }
                index++
            }
            return DesktopOptions(dataDir.absoluteFile, headless, seedDemo)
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
    val conversations: ConversationStore,
    private val store: DesktopSettingsStore,
    private val settings: Flow<Settings>,
) : java.io.Closeable {
    suspend fun currentSettings(): Settings = settings.first()

    suspend fun saveSettings(settings: Settings) = store.save(settings)

    /** 会话实体列表（UI 与冒烟都用它，一次读全表）。 */
    suspend fun conversationList(): List<me.rerere.rikkahub.data.db.entity.ConversationEntity> =
        withContext(Dispatchers.IO) { conversations.observeAll().first() }

    suspend fun summary(): String {
        val settings = currentSettings()
        val list = withContext(Dispatchers.IO) { conversations.observeAll().first() }
        return buildString {
            appendLine("数据目录：$dataDir")
            appendLine("会话数：${list.size}")
            appendLine("助手数：${settings.assistants.size}")
            appendLine("主题：${settings.themeId}")
            list.take(5).forEach { appendLine("  · ${it.title}") }
        }.trim()
    }

    /** 只在空库里造数据，已经有会话就什么都不做。 */
    suspend fun seedDemoConversations() = withContext(Dispatchers.IO) {
        val existing = conversations.observeAll().first()
        if (existing.isNotEmpty()) return@withContext

        val now = java.time.Instant.now()
        val demo = listOf(
            "桌面端第一次开窗" to listOf(
                MessageRole.USER to "你好，这个版本能读我手机上的对话吗？",
                MessageRole.ASSISTANT to "能。库结构和手机上完全一致——version 34，identity_hash 都一模一样，所以直接读就行。",
                MessageRole.USER to "那搜索呢？",
                MessageRole.ASSISTANT to "桌面用的是 trigram 分词，中文按子串匹配；少于三个字的词退化成 LIKE。",
            ),
            "工作区归档" to listOf(
                MessageRole.USER to "帮我看看 PRIVATE 模式会导出什么",
                MessageRole.ASSISTANT to "PRIVATE 会跳过 root/.ssh、.bash_history、.rikka.env 和 *.jks，其余照常打包。",
            ),
        )

        demo.forEachIndexed { conversationIndex, (title, turns) ->
            val conversationId = kotlin.uuid.Uuid.random()
            val nodes = turns.mapIndexed { index, (role, text) ->
                me.rerere.rikkahub.data.model.MessageNode(
                    messages = listOf(
                        UIMessage(
                            role = role,
                            parts = listOf(UIMessagePart.Text(text)),
                            modelSnapshot = if (role == MessageRole.ASSISTANT) {
                                me.rerere.ai.ui.ModelSnapshot(modelId = "demo", displayName = "deepseek-v4")
                            } else null,
                        )
                    )
                )
            }
            val conversation = Conversation(
                id = conversationId,
                assistantId = me.rerere.rikkahub.data.model.DEFAULT_ASSISTANT_ID,
                title = title,
                messageNodes = nodes,
                createAt = now.minusSeconds(3600L * (conversationIndex + 1)),
                updateAt = now.minusSeconds(600L * conversationIndex),
            )
            database.conversationDao().insert(conversation.toEntity())
            database.messageNodeDao().insertAll(nodes.mapIndexed { index, node -> node.toEntity(conversationId.toString(), index) })
        }
    }

    override fun close() {
        database.close()
    }

    companion object {
        fun open(dataDir: File): DesktopData {
            dataDir.mkdirs()
            val database = DesktopDatabase.openAt(File(dataDir, "rikka_hub.db"))
            val store = DesktopSettingsStore(File(dataDir, "datastore/settings.preferences_pb"))
            return DesktopData(
                dataDir = dataDir,
                database = database,
                conversations = ConversationStore(database),
                store = store,
                settings = store.settings,
            )
        }
    }
}

@Composable
private fun DesktopApp(data: DesktopData) {
    Surface(modifier = Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxSize()) {
            ConversationListPane(
                data = data,
                modifier = Modifier.width(320.dp).fillMaxHeight(),
            )
            HorizontalDivider(Modifier.fillMaxHeight().width(1.dp))
            ConversationDetailPane(
                data = data,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

@Composable
private fun ConversationListPane(data: DesktopData, modifier: Modifier = Modifier) {
    var conversations by remember { mutableStateOf<List<ConversationSummary>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        runCatching {
            withContext(Dispatchers.IO) {
                data.conversations.observeAll().first().map {
                    ConversationSummary(it.id, it.title, it.updateAt, it.isPinned)
                }
            }
        }.onSuccess { conversations = it }
            .onFailure { error = it.message ?: it.toString() }
    }

    Column(modifier.padding(horizontal = 12.dp, vertical = 12.dp)) {
        Text("会话", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
        val list = conversations
        Box(Modifier.fillMaxSize().padding(top = 8.dp)) {
            when {
                error != null -> Text("读取会话失败：$error")
                list == null -> CircularProgressIndicator()
                list.isEmpty() -> Text("还没有会话", color = MaterialTheme.colorScheme.onSurfaceVariant)
                else -> LazyColumn(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    items(list, key = { it.id }) { summary ->
                        ConversationRow(
                            summary = summary,
                            selected = summary.id == SelectedConversationId,
                            onClick = { SelectedConversationId = summary.id },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ConversationRow(
    summary: ConversationSummary,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .background(
                color = if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface,
                shape = RoundedCornerShape(12.dp),
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        Text(
            text = summary.title.ifBlank { "未命名会话" },
            style = MaterialTheme.typography.bodyLarge,
            maxLines = 1,
        )
        Text(
            text = TIME_FORMAT.format(java.time.Instant.ofEpochMilli(summary.updateAt)),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun ConversationDetailPane(data: DesktopData, modifier: Modifier = Modifier) {
    val selectedId = SelectedConversationId
    var conversation by remember(selectedId) { mutableStateOf<Conversation?>(null) }
    var error by remember(selectedId) { mutableStateOf<String?>(null) }

    LaunchedEffect(selectedId) {
        conversation = null
        error = null
        val id = selectedId ?: return@LaunchedEffect
        runCatching { withContext(Dispatchers.IO) { data.conversations.load(id) } }
            .onSuccess { conversation = it }
            .onFailure { error = it.message ?: it.toString() }
    }

    Column(modifier.padding(20.dp)) {
        when {
            selectedId == null -> Text(
                "左边挑一个会话",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            error != null -> Text("读出错了：$error")
            conversation == null -> CircularProgressIndicator()
            else -> {
                val current = conversation!!
                Text(
                    current.title.ifBlank { "未命名会话" },
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    "${current.messageNodes.size} 个节点 · ${TIME_FORMAT.format(current.updateAt)}",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp, bottom = 16.dp),
                )
                Column(
                    Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    current.messageNodes.forEach { node ->
                        val message = node.messages.getOrNull(node.selectIndex) ?: return@forEach
                        MessageBubble(message)
                    }
                }
            }
        }
    }
}

@Composable
private fun MessageBubble(message: UIMessage) {
    val text = message.parts
        .filterIsInstance<UIMessagePart.Text>()
        .joinToString("\n") { it.text }
        .trim()
    if (text.isEmpty()) return

    val fromUser = message.role == MessageRole.USER
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = if (fromUser) Arrangement.End else Arrangement.Start,
    ) {
        Surface(
            color = if (fromUser) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth(if (fromUser) 0.75f else 0.9f),
        ) {
            Column(Modifier.padding(14.dp)) {
                Text(
                    text = if (fromUser) "你" else message.modelSnapshot?.displayName ?: "助手",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 4.dp))
            }
        }
    }
}

private data class ConversationSummary(
    val id: String,
    val title: String,
    val updateAt: Long,
    val isPinned: Boolean,
)

private var SelectedConversationId: String? by mutableStateOf(null)