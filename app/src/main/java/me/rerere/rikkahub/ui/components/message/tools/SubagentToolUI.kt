package me.rerere.rikkahub.ui.components.message.tools

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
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
 * spawn_agent 的卡片：列出每个子代理的实时状态（类型、任务、跑到第几步、正在用哪个工具），
 * 运行中的可以单独停止。
 */
object SubagentToolUI : ToolUIRenderer {
    override val toolName: String = "spawn_agent"

    override fun icon(context: ToolUIContext): ImageVector = HugeIcons.Tools

    @Composable
    override fun title(context: ToolUIContext): String {
        val count = taskCount(context)
        return if (count > 0) "子代理 · $count 个任务" else "子代理"
    }

    // 子代理的进度是运行中才出现的，所以总是展开摘要，由摘要自己订阅状态
    override fun hasSummary(context: ToolUIContext): Boolean = true

    @Composable
    override fun Summary(context: ToolUIContext) {
        val registry: SubagentRunRegistry = koinInject()
        val runs by registry.runs.collectAsState()
        val groupKey = context.arguments.toString().hashCode().toString()
        val mine = runs.filter { it.groupKey == groupKey }
        if (mine.isEmpty()) return

        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            mine.forEach { run ->
                SubagentRunRow(run = run, onStop = { registry.cancel(run.id) })
            }
        }
    }

    private fun taskCount(context: ToolUIContext): Int =
        ((context.arguments as? JsonObject)?.get("tasks") as? JsonArray)?.size ?: 0
}

@Composable
private fun SubagentRunRow(run: SubagentRun, onStop: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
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
                text = statusText(run),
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
            IconButton(onClick = onStop, modifier = Modifier.size(28.dp)) {
                Icon(
                    imageVector = HugeIcons.Cancel01,
                    contentDescription = "停止子代理",
                    modifier = Modifier.size(14.dp),
                )
            }
        }
    }
}

private fun kindLabel(kind: String): String = when (kind.lowercase()) {
    "explore" -> "侦察"
    "plan" -> "规划"
    "worker" -> "执行"
    "general" -> "通用"
    else -> kind
}

private fun statusText(run: SubagentRun): String = when (run.status) {
    SubagentRunStatus.RUNNING -> buildString {
        append("运行中")
        if (run.steps > 0) append(" · ${run.steps} 步")
        run.lastTool?.let { append(" · $it") }
    }

    SubagentRunStatus.DONE -> "完成 · ${run.steps} 步"
    SubagentRunStatus.FAILED -> run.note?.take(40)?.let { "失败：$it" } ?: "失败"
    SubagentRunStatus.CANCELLED -> "已停止"
}