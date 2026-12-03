package me.rerere.rikkahub.ui.components.message.tools

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.launch
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.ai.SubagentRun
import me.rerere.rikkahub.data.ai.SubagentRunStatus
import me.rerere.rikkahub.data.ai.SubagentTraceStore

/**
 * 子代理详情：全屏页，顶部横向切换同一次 spawn_agent 里的几个任务，
 * 内容是该子代理每一步的轨迹（任务 → 思考 → 工具调用/结果 → 结论）。
 */
@Composable
fun SubagentDetailDialog(
    runs: List<SubagentRun>,
    initialRunId: String,
    onDismiss: () -> Unit,
    onStop: (String) -> Unit,
    onSteer: (SubagentRun) -> Unit,
) {
    if (runs.isEmpty()) return
    val startPage = runs.indexOfFirst { it.id == initialRunId }.coerceAtLeast(0)
    val pagerState = rememberPagerState(initialPage = startPage) { runs.size }
    val scope = rememberCoroutineScope()
    val current = runs.getOrNull(pagerState.currentPage) ?: runs.first()

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            Column(modifier = Modifier.fillMaxSize().safeDrawingPadding()) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("子代理详情", style = MaterialTheme.typography.titleMedium)
                        Text(
                            statusLine(current),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    TextButton(onClick = onDismiss) { Text("关闭") }
                }

                if (runs.size > 1) {
                    LazyRow(
                        modifier = Modifier.fillMaxWidth(),
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        itemsIndexed(runs) { index, run ->
                            FilterChip(
                                selected = pagerState.currentPage == index,
                                onClick = { scope.launch { pagerState.animateScrollToPage(index) } },
                                label = {
                                    Text(
                                        "${index + 1} · ${detailKindLabel(run.kind)}",
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                },
                            )
                        }
                    }
                }

                HorizontalPager(state = pagerState, modifier = Modifier.weight(1f)) { page ->
                    SubagentTraceTimeline(run = runs[page])
                }

                if (current.running) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(
                            onClick = { onSteer(current) },
                            modifier = Modifier.weight(1f),
                        ) { Text("追加指令") }
                        Button(
                            onClick = { onStop(current.id) },
                            modifier = Modifier.weight(1f),
                        ) { Text("停止") }
                    }
                }
            }
        }
    }
}

@Composable
private fun SubagentTraceTimeline(run: SubagentRun) {
    val context = LocalContext.current
    // steps 每步都变，用它当 key 重读最后一行快照；读盘放 IO 线程，别卡 UI
    var messages by remember(run.id) { mutableStateOf<List<me.rerere.ai.ui.UIMessage>>(emptyList()) }
    androidx.compose.runtime.LaunchedEffect(run.id, run.steps, run.status) {
        messages = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            SubagentTraceStore.readLatest(context, run.id)
        }
    }
    val codeStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item { TaskHeader(run) }

        if (messages.isEmpty()) {
            item {
                Text(
                    text = "还没有步骤记录：子代理刚起步，或者这一版之前的任务没有落盘",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        messages.forEach { message ->
            message.parts.forEach { part ->
                when (part) {
                    is UIMessagePart.Text -> {
                        if (part.text.isNotBlank()) {
                            item { Text(part.text, style = MaterialTheme.typography.bodyMedium) }
                        }
                    }

                    is UIMessagePart.Reasoning -> {
                        if (part.reasoning.isNotBlank()) {
                            item { CollapsibleBlock("思考", part.reasoning, codeStyle, collapsedLines = 4) }
                        }
                    }

                    is UIMessagePart.Tool -> {
                        item { ToolTraceBlock(part, codeStyle) }
                    }

                    is UIMessagePart.Notice -> {
                        item {
                            Text(
                                text = part.title.ifBlank { "通知" },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }

                    else -> Unit
                }
            }
        }
    }
}

@Composable
private fun TaskHeader(run: SubagentRun) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = "${detailKindLabel(run.kind)} · 任务",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(run.task, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun ToolTraceBlock(tool: UIMessagePart.Tool, codeStyle: androidx.compose.ui.text.TextStyle) {
    var expanded by remember(tool.toolCallId) { mutableStateOf(false) }
    val outputText = tool.output
        .filterIsInstance<UIMessagePart.Text>()
        .joinToString("\n") { it.text }
    val collapsible = tool.input.length > 200 || outputText.length > 400

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = tool.toolName,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = if (tool.isExecuted) "✓" else "…",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (tool.isExecuted) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            }
            if (tool.input.isNotBlank()) {
                Text(
                    text = tool.input,
                    style = codeStyle,
                    maxLines = if (expanded) Int.MAX_VALUE else 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (outputText.isNotBlank()) {
                Text(
                    text = outputText,
                    style = codeStyle,
                    maxLines = if (expanded) Int.MAX_VALUE else 6,
                    overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (collapsible) {
                TextButton(
                    onClick = { expanded = !expanded },
                    contentPadding = PaddingValues(0.dp),
                ) {
                    Text(if (expanded) "收起" else "展开", style = MaterialTheme.typography.labelSmall)
                }
            }
        }
    }
}

@Composable
private fun CollapsibleBlock(
    title: String,
    body: String,
    codeStyle: androidx.compose.ui.text.TextStyle,
    collapsedLines: Int,
) {
    var expanded by remember(title, body) { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = body,
            style = codeStyle,
            maxLines = if (expanded) Int.MAX_VALUE else collapsedLines,
            overflow = TextOverflow.Ellipsis,
        )
        if (body.length > 200) {
            TextButton(
                onClick = { expanded = !expanded },
                contentPadding = PaddingValues(0.dp),
            ) {
                Text(if (expanded) "收起" else "展开", style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}

private fun detailKindLabel(kind: String): String = when (kind.lowercase()) {
    "explore" -> "侦察"
    "plan" -> "规划"
    "worker" -> "执行"
    "general" -> "通用"
    else -> kind
}

private fun statusLine(run: SubagentRun): String = when (run.status) {
    SubagentRunStatus.RUNNING -> buildString {
        append("运行中")
        if (run.steps > 0) append(" · ${run.steps} 步")
        run.lastTool?.let { append(" · $it") }
    }

    SubagentRunStatus.DONE -> "完成 · ${run.steps} 步"
    SubagentRunStatus.FAILED -> run.note?.let { "失败：${it.take(60)}" } ?: "失败"
    SubagentRunStatus.CANCELLED -> "已停止"
}