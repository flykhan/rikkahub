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
                        put("description", "子任务类型：explore 只读侦察（可跑只读 shell）/ plan 只读方案 / worker 可写执行 / general 兜底")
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

    /** explore / plan 不给这些会改状态的工具；shell 另走只读守卫，允许 grep/find 这类命令 */
    private val WRITE_TOOL_NAMES = setOf(
        "workspace_write_file",
        "workspace_edit_file",
        "workspace_shell_output",
        "workspace_shell_kill",
        "spawn_agent",
    )

    /** 子代理一律不给浏览器：全局只有一个 WebView 会话，两个 worker 并行会互相踩页面 */
    private const val BROWSER_TOOL_NAME = "browser"

    /** 侦察兵能跑 shell，但这些明显会改状态的命令直接拒 */
    private val READONLY_DENY = listOf(
        // 只认命令位置（行首或 ; | && 之后），避免 grep -rn service 这类参数被误伤
        Regex("""(^|[;|&]\s*)(rm|mv|cp|chmod|chown|mkdir|touch|truncate|dd|kill|pkill|apt|apt-get|dnf|yum|apk|systemctl|service)\s"""),
        // 写文件的重定向；2>/dev/null 在 guard 里先剥掉，不算写
        Regex("""(?<!&)>{1,2}(?!&)\s*[^\s]"""),
        // tee 只在管道或命令位置才算写
        Regex("""(^|[;|&]\s*|\|\s*)tee\s"""),
        Regex("""\bsed\s+(-i|--in-place)"""),
        // git tag -l 是只读查询，不再拦 tag
        Regex("""\bgit\s+(commit|push|merge|reset|checkout|clean|stash|restore|apply)\b"""),
        Regex("""\bgit\s+branch\s+(-D|-d)\b"""),
        Regex("""\b(pip|pip3)\s+(install|uninstall)"""),
        Regex("""\b(npm|yarn|pnpm)\s+(i|install|add|remove)\b"""),
        Regex("""\bsudo\b"""),
        Regex("""\b(node|python3?|perl)\s+(-e|-c|-pi)\b"""),
        Regex("""\bfind\b.*\s-delete\b"""),
        Regex("""\b(curl|wget)\b.*\s(-o|-O)\s"""),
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
            你是队长，负责派活和汇总，不亲自下场做具体操作。子代理有独立上下文，看不到当前对话，
            只看到你写的 task；跑完只把结论交回来，中间过程不占你的上下文。
            角色分工：
            - explore 侦察兵：只读调研，可以跑只读 shell（grep/find/cat 等），适合查代码、查文档、摸清结构。
            - worker 士兵：真正动手的人，有 shell 和读写权限，只能改 write_paths 内的文件。
            第一次派 worker 会先由参谋出计划、等用户批准；批准后带 approved_plan_id 重新调用才执行，
            执行时计划正文会一起写进它的任务书。
            - plan 参谋：单独用是让参谋只出计划；worker 的审批流程已经包含这一步，一般不用手派。
            - general 兜底：不确定类型时的默认选项。
            子代理拿不到 browser（全局只有一个浏览器会话，多个子代理并行会互相踩页面）和 MCP 服务器工具。
            子代理的工具调用不需要审批，worker 的写入由 write_paths 兜住。
            不适用：一句话能答的、需要和用户来回确认的。
            tasks 里的每个元素：
            - kind: explore（只读侦察）/ plan（只读方案）/ worker（可写）/ general（兜底）
            - task: 任务描述，越具体越好，写清验收标准
            - write_paths: kind=worker 时必填，可写路径前缀，例如 ['/workspace/src']；超出范围会被拒绝，多个 worker 之间不能重叠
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

            // 计划闸门：只要有 worker 且没带批准 id → 先出计划，等用户批准
            // 多个 worker 必须逐个出计划，不能只规划第一个、其余直接放行
            val needsPlan = workers.isNotEmpty() && approvedPlanId == null
            if (needsPlan) {
                val planRunId = registry.start(groupKey, "plan", workers.first().task)
                val planOutcome = runner.run(
                    kind = SubagentKind.PLAN,
                    task = buildPlanRequest(workers),
                    tools = toolsFor(SubagentKind.PLAN, parentTools, sandboxOnly),
                    maxTurns = 8,
                    onProgress = { steps, tool ->
                        registry.update(planRunId, steps, tool)
                        !registry.isCancelled(planRunId)
                    },
                    takeInstructions = { registry.takeSteer(planRunId) },
                    runId = planRunId,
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
                val planId = runner.savePlan(
                    workers.joinToString("\n") { it.task },
                    planOutcome.text,
                    workerTasks = workers.map { it.task },
                )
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
            // 批准的计划必须真正交给 worker。原来这里只 consume（删文件），计划正文被丢掉，
            // 用户批完等于白看：worker 拿到的还是最初那句任务描述。
            val planRecord = approvedPlanId?.let { runner.loadPlanRecord(it) }
            val approvedPlan = planRecord?.plan?.takeIf { it.isNotBlank() }
            // 带了 plan_id 却取不回来（过期/已用过）不能静默当没批准就执行，那等于绕过审批
            if (approvedPlanId != null && approvedPlan == null) {
                return@Tool listOf(
                    UIMessagePart.Text(
                        "PLAN_EXPIRED: 计划已过期或已被使用（有效期 10 分钟）。" +
                            "请重新调用 spawn_agent（不带 approved_plan_id）重新出计划再批准。",
                    ),
                )
            }
            // 批准后派的人必须和出计划时一致，否则 A 的计划会落到 B 头上
            val plannedTasks = planRecord?.workerTasks.orEmpty().map { it.trim() }
            if (plannedTasks.isNotEmpty() && plannedTasks != workers.map { it.task.trim() }) {
                return@Tool listOf(
                    UIMessagePart.Text(
                        "PLAN_MISMATCH: 这次的任务清单和出计划时不一致（有人被增删或换了顺序），" +
                            "按位置套用计划会错配。请不带 approved_plan_id 重新出计划。",
                    ),
                )
            }
            val prepared = if (approvedPlan == null) {
                requests
            } else {
                var workerIndex = 0
                requests.map { request ->
                    if (request.kind == SubagentKind.WORKER) {
                        // 按 === TASK n === 分段把对应计划塞进该 worker 的任务书
                        request.copy(task = workerTask(request.task, planSectionFor(approvedPlan, workerIndex++, workers.size)))
                    } else {
                        request
                    }
                }
            }

            val semaphore = Semaphore(maxConcurrency.coerceAtLeast(1))
            val outcomes = coroutineScope {
                prepared.map { request ->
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
                                    runId = runId,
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

            // 计划一直留到这批 worker 全部跑完，中途失败还能原样重派；跑完再删
            if (approvedPlanId != null) runner.consumePlan(approvedPlanId)
            listOf(UIMessagePart.Text(render(outcomes)))
        },
    )

    private data class SubagentRequest(
        val kind: SubagentKind,
        val task: String,
        val writePaths: List<String>,
        val maxTurns: Int?,
    )

    /**
     * 一次给所有 worker 出计划。参谋（plan 子代理）按 === TASK n === 分段输出，
     * 批准后按同一格式切回去，一段对应一个执行者。
     */
    private fun buildPlanRequest(workers: List<SubagentRequest>): String = buildString {
        appendLine("为下面 ${workers.size} 个执行任务各写一份执行计划（只写计划，不要动手执行）。")
        appendLine("严格按格式输出：每个任务前单独一行写 === TASK <序号> ===，序号从 1 开始；")
        appendLine("正文写：分步动作、涉及的文件路径、验收方式（跑什么命令看什么结果）、风险和需要用户确认的点。")
        workers.forEachIndexed { index, worker ->
            appendLine()
            appendLine("=== TASK ${index + 1} ===")
            appendLine("任务：${worker.task}")
            if (worker.writePaths.isNotEmpty()) {
                appendLine("可写路径：${worker.writePaths.joinToString(", ")}")
            }
        }
    }

    /** 从整份计划里切出第 index 个任务的段落；没有分段标记时整份给，并标明需要自己挑相关段落 */
    private fun planSectionFor(plan: String, index: Int, workerCount: Int): String? {
        val marker = "=== TASK ${index + 1} ==="
        val start = plan.indexOf(marker)
        if (start < 0) {
            return if (workerCount == 1) {
                plan.trim()
            } else {
                // 参谋没按格式分段：宁可整份下发并提示，也不能让后面的人静默拿不到计划
                "（参谋没有按 === TASK n === 分段，下面是完整计划，请只执行与你这份任务相关的部分）\n\n" +
                    plan.trim()
            }
        }
        val next = plan.indexOf("=== TASK ", start + marker.length)
        return plan.substring(start + marker.length, if (next < 0) plan.length else next).trim()
    }

    /** worker 的任务书 = 原任务 + 用户已批准的计划 */
    private fun workerTask(task: String, planSection: String?): String = buildString {
        append(task.trim())
        if (!planSection.isNullOrBlank()) {
            appendLine()
            appendLine()
            appendLine("---")
            appendLine("用户已批准的执行计划（按它执行；和上面的任务描述冲突时以计划为准，并在回报里说明）")
            appendLine(planSection.trim())
        }
    }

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
        // ask_user 要人回答，子代理没人理，直接不给；browser 是全局单会话，多子代理并行会串台
        val withoutSelf = parentTools.filter {
            it.name != NAME && it.name != ASK_USER_TOOL_NAME && it.name != BROWSER_TOOL_NAME
        }
        // 默认把 MCP 服务器工具摘掉：子代理只在手机沙箱里干活，不会把 /workspace 当成服务器目录
        val scoped = if (sandboxOnly) withoutSelf.filter { !it.name.startsWith("mcp__") } else withoutSelf
        val allowed = when (kind) {
            SubagentKind.EXPLORE, SubagentKind.PLAN ->
                scoped.filter { it.name !in WRITE_TOOL_NAMES }
            SubagentKind.WORKER, SubagentKind.GENERAL -> scoped
        }
        // 侦察/规划可以跑 shell，但只能是只读命令
        val guarded = if (kind == SubagentKind.EXPLORE || kind == SubagentKind.PLAN) {
            allowed.map { it.withReadonlyShellGuard() }
        } else {
            allowed
        }
        // 子代理没有审批界面：需要审批的工具在这里标成 Pending 就等于永远跑不了，所以一律自动放行。
        // worker 的写入范围由下面的路径守卫兜住，越界直接返回错误而不是执行。
        return guarded.map { tool -> tool.withAutoApproval(kind, writePaths) }
    }

    /** 侦察/规划用的 shell：只读放行，命中写操作直接返回 READONLY_VIOLATION */
    private fun Tool.withReadonlyShellGuard(): Tool {
        if (name != "workspace_shell") return this
        return copy(
            needsApproval = { false },
            execute = { args ->
                val command = (args as? JsonObject)
                    ?.get("command")
                    ?.let { (it as? JsonPrimitive)?.contentOrNull }
                // 2>/dev/null、2>&1 只是丢弃输出，不是写文件；先剥掉再判，否则侦察兵大半命令跑不动
                val sanitized = command
                    ?.replace(Regex("""\d?>{1,2}\s*/dev/null"""), " ")
                    ?.replace(Regex("""\d?>&\d"""), " ")
                val hit = sanitized?.let { cmd -> READONLY_DENY.firstOrNull { it.containsMatchIn(cmd) } }
                if (!command.isNullOrBlank() && hit != null) {
                    listOf(
                        UIMessagePart.Text(
                            "READONLY_VIOLATION: 侦察/规划子代理只能跑只读命令，这条会改状态：$command\n" +
                                "需要动手改文件请让队长派 worker（带 write_paths）。",
                        ),
                    )
                } else {
                    this@withReadonlyShellGuard.execute(args)
                }
            },
        )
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
                if (outcome.kind == SubagentKind.WORKER) {
                    appendLine(verificationBadge(outcome.text))
                }
                appendLine()
                append(outcome.text.ifBlank { "(无输出)" })
            }
        }
    }

    /**
     * worker 回报契约：改动要点 / 验证证据 / 遗留问题。
     * 只说不验的当场标出来，别让「我改好了」当成成功。
     */
    private fun verificationBadge(text: String): String {
        // 「验证：未验证」里也含「验证」两个字，先认明确的否定词，别让它混成已验证
        val explicitlyUnverified = listOf("未验证", "没有验证", "没验证", "not verified")
            .any { text.contains(it, ignoreCase = true) }
        val hasChange = listOf("改动：", "修改：", "新增", "创建", "created", "updated", "wrote")
            .any { text.contains(it, ignoreCase = true) }
        val hasVerify = !explicitlyUnverified && listOf("验证：", "已跑", "测试通过", "构建成功", "exit code 0", "退出码 0")
            .any { text.contains(it, ignoreCase = true) }
        return when {
            !hasChange -> "⚠ 回报缺少改动说明"
            !hasVerify -> "⚠ 未提供验证证据：改完请至少跑一次 ls/cat/构建，把结果贴回来"
            else -> "✓ 改动与验证都有交代"
        }
    }
}