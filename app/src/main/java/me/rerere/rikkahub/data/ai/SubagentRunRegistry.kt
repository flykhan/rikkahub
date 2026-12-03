package me.rerere.rikkahub.data.ai

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlin.uuid.Uuid

enum class SubagentRunStatus { RUNNING, DONE, FAILED, CANCELLED }

/** 一个正在跑的（或刚跑完的）子代理，给聊天里的 spawn_agent 卡片显示状态 */
data class SubagentRun(
    val id: String,
    /** 对应哪一次 spawn_agent 调用（用入参的 hash 对齐） */
    val groupKey: String,
    val kind: String,
    val task: String,
    val status: SubagentRunStatus = SubagentRunStatus.RUNNING,
    val steps: Int = 0,
    val lastTool: String? = null,
    /** 运行中追加过几条指令 */
    val steers: Int = 0,
    val note: String? = null,
    val startedAt: Long = System.currentTimeMillis(),
    val finishedAt: Long? = null,
) {
    val running: Boolean get() = status == SubagentRunStatus.RUNNING
}

/**
 * 子代理运行状态的内存注册表。
 *
 * 只有一份、只活在内存里：App 重启就没了（完整记录另存在 files/subagent_runs/）。
 * 聊天的 spawn_agent 卡片订阅 [runs]，按 groupKey 取自己的那几条。
 */
class SubagentRunRegistry {

    private val _runs = MutableStateFlow<List<SubagentRun>>(emptyList())
    val runs: StateFlow<List<SubagentRun>> = _runs

    private val cancelled = mutableSetOf<String>()

    /** 等下一次模型调用时交给子代理的追加指令 */
    private val pendingSteer = mutableMapOf<String, MutableList<String>>()

    /** 最多留 20 条，超了从最旧的开始丢 */
    private val maxRuns = 20

    fun start(groupKey: String, kind: String, task: String): String {
        val id = Uuid.random().toString()
        _runs.update { list -> (list + SubagentRun(id, groupKey, kind, task)).takeLast(maxRuns) }
        return id
    }

    fun update(id: String, steps: Int, lastTool: String?) {
        _runs.update { list ->
            list.map { if (it.id == id) it.copy(steps = steps, lastTool = lastTool) else it }
        }
    }

    fun finish(id: String, status: SubagentRunStatus, note: String?) {
        cancelled -= id
        synchronized(pendingSteer) { pendingSteer.remove(id) }
        _runs.update { list ->
            list.map {
                if (it.id == id) {
                    it.copy(status = status, note = note, finishedAt = System.currentTimeMillis())
                } else {
                    it
                }
            }
        }
    }

    /** 用户点了「停止」：下一次进度回调时子代理会自己停下 */
    fun cancel(id: String) {
        cancelled += id
    }

    fun isCancelled(id: String): Boolean = id in cancelled

    /** 用户往运行中的子代理里追加一句话：下一次模型调用前会带进去 */
    fun steer(id: String, text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        synchronized(pendingSteer) {
            pendingSteer.getOrPut(id) { mutableListOf() }.add(clean)
        }
        _runs.update { list -> list.map { if (it.id == id) it.copy(steers = it.steers + 1) else it } }
    }

    /** runner 每轮取走并清空待注入的指令 */
    fun takeSteer(id: String): List<String> = synchronized(pendingSteer) {
        pendingSteer.remove(id)?.toList().orEmpty()
    }

    fun runsFor(groupKey: String): List<SubagentRun> = _runs.value.filter { it.groupKey == groupKey }
}