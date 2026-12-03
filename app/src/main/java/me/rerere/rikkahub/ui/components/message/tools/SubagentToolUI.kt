package me.rerere.rikkahub.ui.components.message.tools

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Cancel01
import me.rerere.hugeicons.stroke.Tools
import me.rerere.rikkahub.data.ai.SubagentRun
import me.rerere.rikkahub.data.ai.SubagentRunRegistry
import me.rerere.rikkahub.data.ai.SubagentRunStatus
import org.koin.compose.koinInject

/**
 * spawn_agent 的卡片：列出每个子代理的实时状态（类型、任务、步数、当前工具、耗时），
 * 运行中的可以追加指令（steer）或单独停止。
 */
object SubagentToolUI : ToolUIRenderer {
    override val toolName: String = "spawn_agent"

    override fun icon(context: ToolUIContext): ImageVector = HugeIcons.Tools

    @Composable
    override fun title(context: ToolUIContext): String {
        val count = taskCount(context)
        return if (count > 0) "子代理 · $count 个任务" else "子代理"
    }

    // 进度是运行中才出现的，所以总是展开摘要，由摘要自己订阅状态
    override fun hasSummary(context: ToolUIContext): Boolean = true

    @Composable
    override fun Summary(context: ToolUIContext) {
        val registry: SubagentRunRegistry = koinInject()
        val runs by registry.runs.collectAsState()
        val groupKey = context.arguments.toString().hashCode().toString()
        val mine = runs.filter { it.groupKey == groupKey }
        if (mine.isEmpty()) return

        var steerTarget by remember { mutableStateOf<SubagentRun?>(null) }
        var detailRunId by remember { mutableStateOf<String?>(null) }

        // 运行中的行需要一个走动的时钟
        val anyRunning = mine.any { it.running }
        val now by produceState(System.currentTimeMillis(), anyRunning) {
            value = System.currentTimeMillis()
            while (anyRunning) {
                delay(1000)
                value = System.currentTimeMillis()
            }
        }

        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (mine.size > 1) {
                val running = mine.count { it.running }
                val done = mine.count { it.status == SubagentRunStatus.DONE }
                Text(
                    text = buildString {
                        append("${mine.size} 个任务")
                        if (running > 0) append(" · $running 运行中")
                        if (done > 0) append(" · $done 完成")
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            mine.forEach { run ->
                SubagentRunRow(
                    run = run,
                    now = now,
                    onOpen = { detailRunId = run.id },
                    onStop = { registry.cancel(run.id) },
                    onSteer = { steerTarget = run },
                )
            }
        }

        steerTarget?.let { run ->
            SteerDialog(
                run = run,
                onDismiss = { steerTarget = null },
                onSend = { text ->
                    registry.steer(run.id, text)
                    steerTarget = null
                },
            )
        }

        detailRunId?.let { id ->
            SubagentDetailDialog(
                runs = mine,
                initialRunId = id,
                onDismiss = { detailRunId = null },
                onStop = { registry.cancel(it) },
                onSteer = { run ->
                    detailRunId = null
                    steerTarget = run
                },
            )
        }
    }

    private fun taskCount(context: ToolUIContext): Int =
        ((context.arguments as? JsonObject)?.get("tasks") as? JsonArray)?.size ?: 0
}

@Composable
private fun SubagentRunRow(
    run: SubagentRun,
    now: Long,
    onOpen: () -> Unit,
    onStop: () -> Unit,
    onSteer: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onOpen),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "${kindLabel(run.kind)} · ${run.task}",
                style = MaterialTheme.typography.labelMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = statusText(run, now),
                style = MaterialTheme.typography.labelSmall,
                color = when (run.status) {
                    SubagentRunStatus.RUNNING -> MaterialTheme.colorScheme.primary
                    SubagentRunStatus.FAILED -> MaterialTheme.colorScheme.error
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (run.running) {
            TextButton(
                onClick = onSteer,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                modifier = Modifier.height(28.dp),
            ) {
                Text("指令", style = MaterialTheme.typography.labelSmall)
            }
            IconButton(onClick = onStop, modifier = Modifier.size(28.dp)) {
                Icon(
                    imageVector = HugeIcons.Cancel01,
                    contentDescription = "停止子代理",
                    modifier = Modifier.size(14.dp),
                )
            }
        }
        Text(
            text = "›",
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun SteerDialog(run: SubagentRun, onDismiss: () -> Unit, onSend: (String) -> Unit) {
    var text by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("给子代理追加指令") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = run.task,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    placeholder = { Text("例如：只查 2026 年的提交，别动 README") },
                    minLines = 3,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    text = "下一轮模型调用时带进去，不打断当前这一步",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onSend(text) }, enabled = text.isNotBlank()) { Text("发送") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}

private fun kindLabel(kind: String): String = when (kind.lowercase()) {
    "explore" -> "侦察"
    "plan" -> "规划"
    "worker" -> "执行"
    "general" -> "通用"
    else -> kind
}

private fun statusText(run: SubagentRun, now: Long): String = when (run.status) {
    SubagentRunStatus.RUNNING -> buildString {
        append("运行中 · ${formatDuration((run.finishedAt ?: now) - run.startedAt)}")
        if (run.steps > 0) append(" · ${run.steps} 步")
        run.lastTool?.let { append(" · $it") }
        if (run.steers > 0) append(" · 已追加 ${run.steers} 条指令")
    }

    SubagentRunStatus.DONE -> buildString {
        append("完成 · ${run.steps} 步")
        run.finishedAt?.let { append(" · ${formatDuration(it - run.startedAt)}") }
    }

    SubagentRunStatus.FAILED -> buildString {
        append("失败")
        run.note?.let { append("：${it.take(40)}") }
    }

    SubagentRunStatus.CANCELLED -> "已停止"
}

private fun formatDuration(millis: Long): String {
    val seconds = (millis / 1000).coerceAtLeast(0)
    return if (seconds < 60) {
        "${seconds}s"
    } else {
        "${seconds / 60}m${seconds % 60}s"
    }
}