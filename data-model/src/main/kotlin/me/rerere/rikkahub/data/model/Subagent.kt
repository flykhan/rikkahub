package me.rerere.rikkahub.data.model

import kotlinx.serialization.Serializable
import kotlin.uuid.Uuid

/**
 * 子代理类型，对齐 OpenMinis 的四种 kind：
 * - EXPLORE / PLAN 只拿只读工具
 * - WORKER 可写，但必须声明 write_paths
 * - GENERAL 兜底，继承父级工具池
 */
@Serializable
enum class SubagentKind {
    EXPLORE,
    PLAN,
    WORKER,
    GENERAL,
}

@Serializable
data class SubagentSettings(
    /** 默认关闭，开启后主对话才会拿到 spawn_agent 工具 */
    val enabled: Boolean = false,
    /** 一次最多并行几个子代理（M1 串行，预留） */
    val maxConcurrency: Int = 3,
    /** 轮次硬上限，模型传的 max_turns 不能超过它 */
    val hardTurnLimit: Int = 40,
    /** 每个并发槽位一个模型；空则用 fastModel */
    val slotModelIds: List<Uuid> = emptyList(),
    val defaultKind: SubagentKind = SubagentKind.GENERAL,
    /**
     * 子代理只拿沙箱工具，不给 mcp__* 服务器工具。
     * 开着时 /workspace 只会指手机沙箱，不会和服务器上的同名路径混在一起。
     */
    val sandboxOnly: Boolean = true,
)

/** 单个子代理的执行结果 */
data class SubagentOutcome(
    val kind: SubagentKind,
    val task: String,
    val ok: Boolean,
    val text: String,
    val steps: Int,
    val error: String? = null,
    val runId: String? = null,
)
