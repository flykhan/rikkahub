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
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.withContext
import me.rerere.ai.agent.AgentEvent
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.db.AppDatabase
import me.rerere.rikkahub.data.db.ConversationStore
import me.rerere.rikkahub.data.db.toEntity
import me.rerere.rikkahub.data.db.DesktopDatabase
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.MessageNode
import me.rerere.rikkahub.data.model.WorkspaceEnvVar
import me.rerere.workspace.DesktopShellRunner
import me.rerere.workspace.ShellEnvVar
import me.rerere.workspace.WorkspaceArchive
import me.rerere.workspace.WorkspaceArchiveMode
import me.rerere.workspace.WorkspaceManager
import me.rerere.workspace.exportArchive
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
    suspend fun currentSettings(): Settings = settings.first().also { refreshEnvVars(it) }

    suspend fun saveSettings(settings: Settings) {
        store.save(settings)
        refreshEnvVars(settings)
    }

    /**
     * 工作区：桌面上没有 rootfs，也没有 proot，文件就是 [dataDir]/workspaces 下的普通目录，
     * 命令用宿主机的 sh 跑（`:workspace-core` 的 HostWorkspaceBackend / DesktopShellRunner）。
     */
    val workspaceManager: WorkspaceManager by lazy {
        WorkspaceManager(
            baseDir = File(dataDir, "workspaces"),
            shellRunner = DesktopShellRunner(),
            // 环境变量现取：设置里改完，下一条命令就能读到（缓存由 open/保存时刷新）
            envVarsProvider = { cachedEnvVars },
        )
    }

    /** 发消息用的 provider 管理器；没有登录态，带账号的提供商会在发送时明确报错。 */
    private val chat = DesktopChat()

    @Volatile
    private var cachedEnvVars: List<ShellEnvVar> = emptyList()

    /** 设置变了就刷一遍，供 [WorkspaceManager] 的同步取用口（它必须是同步的）。 */
    internal fun refreshEnvVars(settings: Settings) {
        cachedEnvVars = settings.workspaceEnvVars.map { ShellEnvVar(name = it.name, value = it.value) }
    }

    suspend fun workspaceEnvVars(): List<WorkspaceEnvVar> = currentSettings().workspaceEnvVars

    /**
     * 用户眼里的「工作区目录」= 容器里的 `/workspace`，也就是 `<root>/files`。
     * 别直接把 `<root>` 给出去——那里还躺着 linux/（rootfs）和 tmp/，不是用户该看的地方。
     */
    suspend fun workspaceDir(): File = withContext(Dispatchers.IO) {
        File(workspaceManager.ensureWorkspace(DEFAULT_WORKSPACE), "files").also { it.mkdirs() }
    }

    /**
     * 导出归档。
     *
     * 归档命令是按"安卓 rootfs"写的：它要一个根目录，下面有 `workspace/` 子目录。
     * 桌面上文件躺在 `<工作区>/files` 里，名字对不上，所以临时搭一个 staging 根，
     * 用符号链接把 `workspace` 指过去——tar 命令行上的符号链接会照常进目录，归档里的路径
     * 依然是 `workspace/...`，和安卓导出的结构一致，导入时不用改路径。
     *
     * 顺手先删上一轮产物：`exportArchive` 只判"文件存在且非空"，不删就会把旧的当本次结果。
     */
    suspend fun exportWorkspace(mode: WorkspaceArchiveMode): WorkspaceExport = withContext(Dispatchers.IO) {
        val dir = workspaceManager.ensureWorkspace(DEFAULT_WORKSPACE)
        val filesDir = File(dir, "files").also { it.mkdirs() }
        File(File(filesDir, WorkspaceArchive.DIR_NAME), WorkspaceArchive.FILE_NAME).delete()

        val stage = File(dataDir, "exports/.stage").also {
            it.deleteRecursively()
            it.mkdirs()
        }
        val link = File(stage, "workspace")
        try {
            java.nio.file.Files.createSymbolicLink(link.toPath(), filesDir.toPath())
        } catch (e: Exception) {
            java.nio.file.Files.deleteIfExists(link.toPath())
            stage.delete()
            return@withContext WorkspaceExport(
                mode = mode.name,
                exitCode = -1,
                archivePath = null,
                bytes = 0,
                sha256 = null,
                stderr = "建不了符号链接（$e）——导出用的 tar 需要一个名为 workspace 的入口",
                tookMillis = 0,
            )
        }

        val startedAt = System.currentTimeMillis()
        val result = workspaceManager.exportArchive(
            root = DEFAULT_WORKSPACE,
            mode = mode,
            rootPath = stage.absolutePath,
            presentSources = setOf("workspace"),
            dereferenceSymlinks = true,
        )
        // 注意别用 deleteRecursively：它会把符号链接当目录跟进去，把工作区文件一起删了
        java.nio.file.Files.deleteIfExists(link.toPath())
        stage.delete()
        val archive = result.archive
        WorkspaceExport(
            mode = mode.name,
            exitCode = result.exitCode,
            archivePath = archive?.let { copyOut(it, mode) },
            bytes = archive?.length() ?: 0L,
            sha256 = archive?.let { sha256Of(it) },
            stderr = result.stderr.trim(),
            tookMillis = System.currentTimeMillis() - startedAt,
        )
    }

    /** 把本次产物拷到用户找得到的目录，文件区里那份只是中间产物。 */
    private fun copyOut(archive: File, mode: WorkspaceArchiveMode): String {
        val exports = File(dataDir, "exports").also { it.mkdirs() }
        val stamp = java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")
            .format(java.time.LocalDateTime.now())
        val target = File(exports, "workspace-${mode.name.lowercase()}-$stamp.tar.gz")
        archive.copyTo(target, overwrite = true)
        return target.absolutePath
    }

    private fun sha256Of(file: File): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(8192)
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /** 会话实体列表（UI 与冒烟都用它，一次读全表）。 */
    suspend fun conversationList(): List<me.rerere.rikkahub.data.db.entity.ConversationEntity> =
        withContext(Dispatchers.IO) { conversations.observeAll().first() }

    /**
     * 发一条消息：先把用户消息落库，再把模型回复的流式事件交给调用方。
     *
     * 返回的 flow 收集结束时由调用方决定是收尾（[saveAssistantMessage]）还是取消——
     * 取消时已收到的内容就在最后一个 `MessageUpdated` 里，和手机端语义一致。
     */
    fun sendMessage(
        conversation: Conversation,
        settings: Settings,
        text: String,
    ): Flow<AgentEvent> = chat.send(conversation, settings, text)

    /** 把用户那句话写成新节点并落库，返回更新后的会话。 */
    suspend fun appendUserMessage(conversation: Conversation, text: String): Conversation =
        withContext(Dispatchers.IO) {
            val updated = conversation.copy(
                messageNodes = conversation.messageNodes + MessageNode(
                    messages = listOf(
                        UIMessage(role = MessageRole.USER, parts = listOf(UIMessagePart.Text(text)))
                    )
                ),
                updateAt = java.time.Instant.now(),
            )
            conversations.replaceNodes(updated)
            updated
        }

    /** 把这一轮助手消息落库（标题跟着第一条用户消息走，和手机端一致）。 */
    suspend fun saveAssistantMessage(conversation: Conversation, message: UIMessage): Conversation =
        withContext(Dispatchers.IO) {
            val updated = conversation.copy(
                messageNodes = conversation.messageNodes + MessageNode(messages = listOf(message)),
                updateAt = java.time.Instant.now(),
                title = conversation.title.ifBlank {
                    conversation.messageNodes.firstOrNull()
                        ?.messages?.firstOrNull()
                        ?.parts?.filterIsInstance<UIMessagePart.Text>()
                        ?.joinToString("") { it.text }
                        ?.take(24)
                        ?: ""
                },
            )
            conversations.replaceNodes(updated)
            updated
        }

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
        val files = workspaceDir()
        File(files, "README.md").takeIf { !it.exists() }?.writeText(
            """# 桌面工作区

这里的文件就是 `:workspace-core` 眼里的 `/workspace`，没有 rootfs，也没有 proot。
命令走宿主机的 sh，环境变量由设置里的工作区变量注入。
""".trimIndent()
        )
        File(File(files, "notes"), "todo.md").apply { parentFile?.mkdirs() }.writeText("- 把设置屏补上\n- 导入安卓备份\n")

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
    var section by remember { mutableStateOf(Section.Conversations) }

    Surface(modifier = Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Section.entries.forEach { entry ->
                    val selected = entry == section
                    Text(
                        text = entry.label,
                        style = MaterialTheme.typography.labelLarge,
                        color = if (selected) MaterialTheme.colorScheme.onSecondaryContainer
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .background(
                                color = if (selected) MaterialTheme.colorScheme.secondaryContainer
                                else MaterialTheme.colorScheme.surface,
                                shape = RoundedCornerShape(10.dp),
                            )
                            .clickable { section = entry }
                            .padding(horizontal = 14.dp, vertical = 6.dp),
                    )
                }
            }
            HorizontalDivider()
            when (section) {
                Section.Conversations -> Row(Modifier.fillMaxSize()) {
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
                Section.Workspace -> WorkspacePane(data)
                Section.Settings -> SettingsPane(data)
            }
        }
    }
}

private enum class Section(val label: String) {
    Conversations("会话"),
    Workspace("工作区"),
    Settings("设置"),
}

@Composable
private fun WorkspacePane(data: DesktopData) {
    val scope = rememberCoroutineScope()
    var root by remember { mutableStateOf<File?>(null) }
    var envVars by remember { mutableStateOf<List<WorkspaceEnvVar>?>(null) }
    var last by remember { mutableStateOf<WorkspaceExport?>(null) }
    var running by remember { mutableStateOf<WorkspaceArchiveMode?>(null) }

    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            root = data.workspaceDir()
            envVars = data.workspaceEnvVars()
        }
    }

    Column(Modifier.fillMaxSize().padding(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text("工作区", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
        Text(
            "桌面上没有 rootfs，也没有 proot：文件就是磁盘上的普通目录，命令用系统的 sh 跑。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            root?.absolutePath ?: "…",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            WorkspaceArchiveMode.entries.forEach { mode ->
                Button(
                    onClick = {
                        running = mode
                        scope.launch {
                            last = runCatching { data.exportWorkspace(mode) }
                                .getOrElse {
                                    WorkspaceExport(
                                        mode = mode.name,
                                        exitCode = -1,
                                        archivePath = null,
                                        bytes = 0,
                                        sha256 = null,
                                        stderr = it.message ?: it.toString(),
                                        tookMillis = 0,
                                    )
                                }
                            running = null
                        }
                    },
                    enabled = running == null,
                ) {
                    Text(
                        when (mode) {
                            WorkspaceArchiveMode.FULL -> "完整导出"
                            WorkspaceArchiveMode.MINIMAL -> "精简导出"
                            WorkspaceArchiveMode.PRIVATE -> "隐私导出"
                        }
                    )
                }
            }
            if (running != null) CircularProgressIndicator(Modifier.width(20.dp).padding(start = 4.dp))
        }

        last?.let { result ->
            Surface(
                color = if (result.ok) MaterialTheme.colorScheme.secondaryContainer
                else MaterialTheme.colorScheme.errorContainer,
                shape = RoundedCornerShape(14.dp),
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        "${result.mode} · ${if (result.ok) "导出成功" else "失败（exit ${result.exitCode}）"}",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        "${formatBytes(result.bytes)} · ${result.tookMillis} ms",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    result.sha256?.let {
                        Text("sha256 ${it.take(16)}…", style = MaterialTheme.typography.bodySmall)
                    }
                    result.archivePath?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall)
                    }
                    if (result.stderr.isNotBlank()) {
                        Text(result.stderr, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                "环境变量（${envVars?.size ?: 0}）",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            val vars = envVars
            when {
                vars == null -> CircularProgressIndicator(Modifier.width(18.dp))
                vars.isEmpty() -> Text(
                    "没有配置。安卓端在「设置 → 工作区环境变量」里加，导出的值会原样注入 shell。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                else -> vars.forEach { variable ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(variable.name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                        Text(
                            WorkspaceEnvVar.MASKED_VALUE,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (variable.note.isNotBlank()) {
                            Text(
                                variable.note,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun formatBytes(bytes: Long): String = when {
    bytes >= 1024 * 1024 -> "%.1f MB".format(bytes / 1024.0 / 1024.0)
    bytes >= 1024 -> "%.1f KB".format(bytes / 1024.0)
    else -> "$bytes B"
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
    var draft by remember(selectedId) { mutableStateOf("") }
    var streamingText by remember(selectedId) { mutableStateOf<String?>(null) }
    var sendError by remember(selectedId) { mutableStateOf<String?>(null) }
    var job by remember(selectedId) { mutableStateOf<Job?>(null) }
    val scope = rememberCoroutineScope()
    val listState = rememberScrollState()

    LaunchedEffect(selectedId) {
        conversation = null
        error = null
        streamingText = null
        sendError = null
        val id = selectedId ?: return@LaunchedEffect
        runCatching { withContext(Dispatchers.IO) { data.conversations.load(id) } }
            .onSuccess { conversation = it }
            .onFailure { error = it.message ?: it.toString() }
    }

    // 新消息进来、或者流式在长，都跟到底部——否则发完一句什么都看不见，得自己往下拖
    LaunchedEffect(conversation?.messageNodes?.size, streamingText?.length) {
        listState.animateScrollTo(listState.maxValue)
    }

    fun send() {
        val current = conversation ?: return
        val text = draft.trim()
        if (text.isEmpty() || job?.isActive == true) return
        draft = ""
        sendError = null
        streamingText = ""
        job = scope.launch {
            val base = runCatching { data.appendUserMessage(current, text) }
                .onFailure { sendError = "写入失败：${it.message}" }
                .getOrElse { return@launch }
            conversation = base
            val settings = runCatching { data.currentSettings() }
                .onFailure { sendError = "读设置失败：${it.message}" }
                .getOrElse { return@launch }
            runCatching {
                data.sendMessage(base, settings, text).collect { event ->
                    when (event) {
                        is AgentEvent.MessageUpdated -> {
                            streamingText = event.message.parts
                                .filterIsInstance<UIMessagePart.Text>()
                                .joinToString("\n") { it.text }
                        }

                        is AgentEvent.Retrying -> sendError = "正在重试：${event.attempt}"
                        is AgentEvent.Finished -> {
                            streamingText = null
                            conversation = data.saveAssistantMessage(base, event.message)
                        }
                    }
                }
            }.onFailure {
                // 取消不算错误；真出错时保留已经收到的内容，只是不落库
                streamingText = null
                if (it !is kotlinx.coroutines.CancellationException) {
                    sendError = it.message ?: it.toString()
                }
            }
        }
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
                    Modifier.weight(1f).fillMaxWidth().verticalScroll(listState),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    current.messageNodes.forEach { node ->
                        val message = node.messages.getOrNull(node.selectIndex) ?: return@forEach
                        MessageBubble(message)
                    }
                    streamingText?.let { text ->
                        if (text.isNotEmpty()) {
                            MessageBubble(
                                UIMessage(
                                    role = MessageRole.ASSISTANT,
                                    parts = listOf(UIMessagePart.Text(text)),
                                ),
                                label = "正在回复…"
                            )
                        }
                    }
                }
                sendError?.let {
                    Text(
                        it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
                Row(
                    Modifier.fillMaxWidth().padding(top = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedTextField(
                        value = draft,
                        onValueChange = { draft = it },
                        modifier = Modifier.weight(1f),
                        placeholder = { Text("说点什么…（Enter 发送）") },
                        maxLines = 4,
                        enabled = job?.isActive != true,
                    )
                    if (job?.isActive == true) {
                        OutlinedButton(onClick = { job?.cancel() }) { Text("停止") }
                    } else {
                        Button(onClick = ::send, enabled = draft.isNotBlank()) { Text("发送") }
                    }
                }
            }
        }
    }
}

@Composable
private fun MessageBubble(message: UIMessage, label: String? = null) {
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
                    text = label ?: if (fromUser) "你" else message.modelSnapshot?.displayName ?: "助手",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 4.dp))
            }
        }
    }
}

/** 一次导出的结果，直接喂给界面显示。 */
data class WorkspaceExport(
    val mode: String,
    val exitCode: Int,
    val archivePath: String?,
    val bytes: Long,
    val sha256: String?,
    val stderr: String,
    val tookMillis: Long,
) {
    val ok: Boolean get() = exitCode == 0 && archivePath != null && bytes > 0
}

private const val DEFAULT_WORKSPACE = "default"

private data class ConversationSummary(
    val id: String,
    val title: String,
    val updateAt: Long,
    val isPinned: Boolean,
)

private var SelectedConversationId: String? by mutableStateOf(null)