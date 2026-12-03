package me.rerere.rikkahub.data.ai

import android.content.Context
import me.rerere.ai.ui.UIMessage
import me.rerere.rikkahub.utils.JsonInstant
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer

/**
 * 子代理轨迹存储：每步把完整的 messages 快照追加一行到 files/subagent_traces/<runId>.jsonl。
 *
 * 为什么存全量快照而不是增量：UIMessage 的 part 会被 finishStep 改写，
 * 增量对不齐；读的时候只要最后一行，就是当前完整历史。
 */
object SubagentTraceStore {

    private const val DIR = "subagent_traces"

    /** 单个任务最多留 2MB，超了就不再追加，避免长工具输出把存储撑爆 */
    private const val MAX_BYTES = 2L * 1024 * 1024

    private val serializer = ListSerializer(UIMessage.serializer())

    suspend fun append(context: Context, runId: String, messages: List<UIMessage>) {
        runCatching {
            withContext(Dispatchers.IO) {
                val dir = File(context.filesDir, DIR).apply { mkdirs() }
                val file = File(dir, "$runId.jsonl")
                if (file.length() > MAX_BYTES) return@withContext
                val line = JsonInstant.encodeToString(serializer, messages)
                file.appendText(line + "\n")
            }
        }
    }

    /** 读最后一行；运行中也能拿到当前进度，解析失败就当没有（调用方自己切 IO 线程） */
    fun readLatest(context: Context, runId: String): List<UIMessage> = runCatching {
        val file = File(File(context.filesDir, DIR), "$runId.jsonl")
        if (!file.isFile) return emptyList()
        val lastLine = file.readLines().lastOrNull { it.isNotBlank() } ?: return emptyList()
        JsonInstant.decodeFromString(serializer, lastLine)
    }.getOrDefault(emptyList())

    fun delete(context: Context, runId: String) {
        runCatching { File(File(context.filesDir, DIR), "$runId.jsonl").delete() }
    }
}