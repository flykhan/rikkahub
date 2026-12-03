package me.rerere.rikkahub.data.ai.tools

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.putJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import me.rerere.ai.core.InputSchema
import me.rerere.ai.core.Tool
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.ai.SubagentRunRegistry
import me.rerere.rikkahub.data.ai.SubagentRunStatus
import me.rerere.rikkahub.data.ai.SubagentRunner
import me.rerere.rikkahub.data.ai.tools.local.ASK_USER_TOOL_NAME
import me.rerere.rikkahub.data.model.SubagentKind
import me.rerere.rikkahub.data.model.SubagentOutcome
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/**
 * 子代理协调工具：主对话把子任务派给一个独立的子代理，只收回结论。
 *
 * M1 串行执行 tasks，每个子代理有自己的上下文和工具子集，不能再派子代理。
 */
/**
 * spawn_agent 的参数 schema。
 *
 * 必须是严格合法的 JSON Schema：百炼（DashScope）会逐节点校验 tool 的 parameters，
 * 顶层不是 object、array 缺 items、节点不是对象，都会让整个请求 400。抽成函数方便单测守。
 */
internal fun subagentToolSchema(): InputSchema = InputSchema.Obj(
    properties = buildJsonObject {
        putJsonObject("tasks") {
            put("type", "array")
            put("description", "要执行的子任务列表")
            putJsonObject("items") {
                put("type", "object")
                putJsonObject("properties") {
                    putJsonObject("kind") {
                        put("type", "string")
                        put("description", "子任务类型：explore 只读侦察 / plan 只读方案 / worker 可写 / general 兜底")
                        putJsonArray("enum") {
                            add(JsonPrimitive("explore"))
                            add(JsonPrimitive("plan"))
                            add(JsonPrimitive("worker"))
                            add(JsonPrimitive("general"))
                        }
                    }
                    putJsonObject("task") {
                        put("type", "string")
                        put("description", "子任务描述，越具体越好")
                    }
                    putJsonObject("write_paths") {
                        put("type", "array")
                        put("description", "kind=worker 时的可写路径前缀，例如 [\"/workspace/src\"]")
                        putJsonObject("items") { put("type", "string") }
                    }
                    putJsonObject("max_turns") {
                        put("type", "integer")
                        put("description", "轮次上限")
                    }
                }
                putJsonArray("required") { add(JsonPrimitive("task")) }
            }
        }
        putJsonObject("approved_plan_id") {
            put("type", "string")
            put("description", "用户批准计划后带回 plan_id，这次才真正执行")
        }
    },
    required = listOf("tasks"),
)

object SubagentTools {

    const val NAME = "spawn_agent"

    /** explore / plan 不给这些会改状态或执行命令的工具 */
    private val WRITE_TOOL_NAMES = setOf(
        "workspace_write_file",
        "workspace_edit_file",
        "workspace_shell",
        "workspace_shell_output",
        "workspace_shell_kill",
        "spawn_agent",
    )

    fun create(
        runner: SubagentRunner,
        parentTools: List<Tool>,
        defaultKind: SubagentKind,
        maxConcurrency: Int = 3,
        sandboxOnly: Boolean = true,
        registry: SubagentRunRegistry,
    ): Tool = Tool(
        name = NAME,
        description = """
            把一个完整子任务派给独立子代理执行。子代理有自己的上下文，看不到当前对话历史，
            只会看到你写的 task；它跑完后只把结论返回，中间过程不占用当前上下文。
            适用：需要大量搜索/阅读的资料调研、独立的代码修改、需要反复试错的执行任务。
            子代理的工具调用不需要你或用户再审批（worker 的写入限定在 write_paths 内）。
            不适用：一句话能答的、需要和用户来回确认的。
            tasks 里的每个元素：
            - kind: explore（只读侦察）/ plan（只读方案）/ worker（可写）/ general（兜底）
            - task: 任务描述，越具体越好
            - write_paths: kind=worker 时的可写路径前缀，例如 ['/workspace/src']；超出范围的写入会被拒绝
            - max_turns: 可选，轮次上限，侦察/核查类任务建议 12-20，8 轮往往跑不完
        """.trimIndent().replace("\n", " "),
        parameters = { subagentToolSchema() },
        needsApproval = { false },
        execute = { input ->
            val params = input.jsonObject
            // 和聊天卡片的 groupKey 对齐：同一份入参 → 同一个 key
            val groupKey = input.toString().hashCode().toString()
            val approvedPlanId = params["approved_plan_id"]?.jsonPrimitive?.contentOrNull
            val elements = params["tasks"]?.jsonArray ?: buildJsonArray { }
            val requests = elements.mapNotNull { element ->
                val obj = element.jsonObject
                val kind = obj["kind"]?.jsonPrimitive?.contentOrNull
                    ?.let { runCatching { SubagentKind.valueOf(it.uppercase()) }.getOrNull() }
                    ?: defaultKind
                val task = obj["task"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                if (task.isEmpty()) return@mapNotNull null
                val writePaths = obj["write_paths"]?.jsonArray
                    ?.mapNotNull { it.jsonPrimitive.contentOrNull }
                    ?.filter { it.isNotBlank() }
                    .orEmpty()
                val maxTurns = obj["max_turns"]?.jsonPrimitive?.intOrNull
                SubagentRequest(kind, task, writePaths, maxTurns)
            }

            if (requests.isEmpty()) return@Tool listOf(UIMessagePart.Text("没有可执行的子任务"))

            // worker 必须声明可写路径，且多个 worker 之间不能重叠
            val workers = requests.filter { it.kind == SubagentKind.WORKER }
            workers.firstOrNull { it.writePaths.isEmpty() }?.let {
                return@Tool listOf(
                    UIMessagePart.Text("WRITE_PATHS_REQUIRED: worker 子任务必须声明 write_paths，例如 ['/workspace/src']"),
                )
            }
            val conflict = findWritePathConflict(workers)
            if (conflict != null) {
                return@Tool listOf(
                    UIMessagePart.Text("WRITE_PATH_CONFLICT: $conflict，同一批 worker 的可写路径不能重叠"),
                )
            }

            // 计划闸门：worker 且没带批准 id → 先出计划，等用户批准
            val needsPlan = workers.isNotEmpty() && approvedPlanId == null
            if (needsPlan) {
                val target = workers.first()
                val planRunId = registry.start(groupKey, "plan", target.task)
                val planOutcome = runner.run(
                    kind = SubagentKind.PLAN,
                    task = "为下面任务写一份执行计划（只写计划，不要动手执行）：\n${target.task}",
                    tools = toolsFor(SubagentKind.PLAN, parentTools, sandboxOnly),
                    maxTurns = 8,
                    onProgress = { steps, tool ->
                        registry.update(planRunId, steps, tool)
                        !registry.isCancelled(planRunId)
                    },
                    takeInstructions = { registry.takeSteer(planRunId) },
                )
                registry.finish(
                    id = planRunId,
                    status = when {
                        registry.isCancelled(planRunId) -> SubagentRunStatus.CANCELLED
                        planOutcome.ok -> SubagentRunStatus.DONE
                        else -> SubagentRunStatus.FAILED
                    },
                    note = planOutcome.error,
                )
                val planId = runner.savePlan(target.task, planOutcome.text)
                return@Tool listOf(
                    UIMessagePart.Text(
                        buildString {
                            appendLine("awaiting_approval: true")
                            appendLine("plan_id: $planId")
                            appendLine()
                            appendLine(planOutcome.text.ifBlank { "(计划为空)" })
                            appendLine()
                            append("用户批准后，带 approved_plan_id=$planId 重新调用 spawn_agent 才会真正执行；10 分钟内有效。")
                        }
                    ),
                )
            }
            if (approvedPlanId != null) runner.consumePlan(approvedPlanId)

            val semaphore = Semaphore(maxConcurrency.coerceAtLeast(1))
            val outcomes = coroutineScope {
                requests.map { request ->
                    async {
                        semaphore.withPermit {
                            val runId = registry.start(
                                groupKey = groupKey,
                                kind = request.kind.name.lowercase(),
                                task = request.task,
                            )
                            try {
                                val outcome = runner.run(
                                    kind = request.kind,
                                    task = request.task,
                                    tools = toolsFor(request.kind, parentTools, sandboxOnly, request.writePaths),
                                    maxTurns = request.maxTurns,
                                    writePaths = request.writePaths,
                                    onProgress = { steps, tool ->
                                        registry.update(runId, steps, tool)
                                        !registry.isCancelled(runId)
                                    },
                                    takeInstructions = { registry.takeSteer(runId) },
                                )
                                registry.finish(
                                    id = runId,
                                    status = when {
                                        registry.isCancelled(runId) -> SubagentRunStatus.CANCELLED
                                        outcome.ok -> SubagentRunStatus.DONE
                                        else -> SubagentRunStatus.FAILED
                                    },
                                    note = outcome.error,
                                )
                                outcome
                            } catch (e: kotlinx.coroutines.CancellationException) {
                                registry.finish(runId, SubagentRunStatus.CANCELLED, "已取消")
                                throw e
                            }
                        }
                    }
                }.awaitAll()
            }

            listOf(UIMessagePart.Text(render(outcomes)))
        },
    )

    private data class SubagentRequest(
        val kind: SubagentKind,
        val task: String,
        val writePaths: List<String>,
        val maxTurns: Int?,
    )

    private fun findWritePathConflict(workers: List<SubagentRequest>): String? {
        val all = workers.flatMap { worker -> worker.writePaths.map { it.trimEnd('/') } }
        for (i in all.indices) {
            for (j in i + 1 until all.size) {
                val a = all[i]
                val b = all[j]
                if (a == b || a.startsWith("$b/") || b.startsWith("$a/")) {
                    return "$a 与 $b"
                }
            }
        }
        return null
    }

    private fun toolsFor(
        kind: SubagentKind,
        parentTools: List<Tool>,
        sandboxOnly: Boolean,
        writePaths: List<String> = emptyList(),
    ): List<Tool> {
        // ask_user 要人回答，子代理没人理，直接不给
        val withoutSelf = parentTools.filter { it.name != NAME && it.name != ASK_USER_TOOL_NAME }
        // 默认把 MCP 服务器工具摘掉：子代理只在手机沙箱里干活，不会把 /workspace 当成服务器目录
        val scoped = if (sandboxOnly) withoutSelf.filter { !it.name.startsWith("mcp__") } else withoutSelf
        val allowed = when (kind) {
            SubagentKind.EXPLORE, SubagentKind.PLAN ->
                scoped.filter { it.name !in WRITE_TOOL_NAMES }
            SubagentKind.WORKER, SubagentKind.GENERAL -> scoped
        }
        // 子代理没有审批界面：需要审批的工具在这里标成 Pending 就等于永远跑不了，所以一律自动放行。
        // worker 的写入范围由下面的路径守卫兜住，越界直接返回错误而不是执行。
        return allowed.map { tool -> tool.withAutoApproval(kind, writePaths) }
    }

    private fun Tool.withAutoApproval(kind: SubagentKind, writePaths: List<String>): Tool {
        val guardWrites = kind == SubagentKind.WORKER &&
            writePaths.isNotEmpty() &&
            (name.contains("write") || name.contains("edit"))
        if (!guardWrites) return copy(needsApproval = { false })
        return copy(
            needsApproval = { false },
            execute = { args ->
                val path = (args as? JsonObject)
                    ?.get("path")
                    ?.let { (it as? JsonPrimitive)?.contentOrNull }
                if (!path.isNullOrBlank() && writePaths.none { root -> path.startsWith(root.trimEnd('/')) }) {
                    listOf(
                        UIMessagePart.Text(
                            "PATH_NOT_ALLOWED: $path 不在允许范围 ${writePaths.joinToString(", ")}",
                        ),
                    )
                } else {
                    this@withAutoApproval.execute(args)
                }
            },
        )
    }

    private fun render(outcomes: List<SubagentOutcome>): String {
        if (outcomes.isEmpty()) return "没有可执行的子任务"
        return outcomes.joinToString("\n\n") { outcome ->
            buildString {
                appendLine("## ${outcome.kind.name.lowercase()} · ${outcome.task.take(60)}")
                appendLine("ok=${outcome.ok} steps=${outcome.steps}${outcome.runId?.let { " run=$it" }.orEmpty()}")
                outcome.error?.let { appendLine("note: $it") }
                appendLine()
                append(outcome.text.ifBlank { "(无输出)" })
            }
        }
    }
}