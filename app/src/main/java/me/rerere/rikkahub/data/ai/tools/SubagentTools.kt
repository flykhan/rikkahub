package me.rerere.rikkahub.data.ai.tools

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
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
import me.rerere.rikkahub.data.ai.SubagentRunner
import me.rerere.rikkahub.data.model.SubagentKind
import me.rerere.rikkahub.data.model.SubagentOutcome

/**
 * 子代理协调工具：主对话把子任务派给一个独立的子代理，只收回结论。
 *
 * M1 串行执行 tasks，每个子代理有自己的上下文和工具子集，不能再派子代理。
 */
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
    ): Tool = Tool(
        name = NAME,
        description = """
            把一个完整子任务派给独立子代理执行。子代理有自己的上下文，看不到当前对话历史，
            只会看到你写的 task；它跑完后只把结论返回，中间过程不占用当前上下文。
            适用：需要大量搜索/阅读的资料调研、独立的代码修改、需要反复试错的执行任务。
            不适用：一句话能答的、需要和用户来回确认的。
            tasks 里的每个元素：
            - kind: explore（只读侦察）/ plan（只读方案）/ worker（可写）/ general（兜底）
            - task: 任务描述，越具体越好
            - write_paths: kind=worker 时的可写路径前缀，例如 ["/workspace/src"]
            - max_turns: 可选，轮次上限
        """.trimIndent().replace("\n", " "),
        parameters = {
            InputSchema.Obj(
                properties = buildJsonObject {
                    putJsonArray("tasks") {
                        addJsonObject {
                            put("kind", buildJsonObject {
                                put("type", "string")
                                put("enum", buildJsonArray {
                                    add(JsonPrimitive("explore"))
                                    add(JsonPrimitive("plan"))
                                    add(JsonPrimitive("worker"))
                                    add(JsonPrimitive("general"))
                                })
                            })
                            put("task", buildJsonObject {
                                put("type", "string")
                                put("description", "子任务描述")
                            })
                            put("write_paths", buildJsonObject {
                                put("type", "array")
                                put("description", "worker 可写路径前缀")
                            })
                            put("max_turns", buildJsonObject {
                                put("type", "integer")
                                put("description", "轮次上限")
                            })
                        }
                    }
                },
                required = listOf("tasks"),
            )
        },
        needsApproval = { false },
        execute = { input ->
            val params = input.jsonObject
            val elements = params["tasks"]?.jsonArray ?: buildJsonArray { }
            val outcomes = buildList {
                for (element in elements) {
                    val obj = element.jsonObject
                    val kind = obj["kind"]?.jsonPrimitive?.contentOrNull
                        ?.let { runCatching { SubagentKind.valueOf(it.uppercase()) }.getOrNull() }
                        ?: defaultKind
                    val task = obj["task"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    if (task.isEmpty()) continue
                    val maxTurns = obj["max_turns"]?.jsonPrimitive?.intOrNull
                    add(runner.run(kind, task, toolsFor(kind, parentTools), maxTurns))
                }
            }
            listOf(UIMessagePart.Text(render(outcomes)))
        },
    )

    private fun toolsFor(kind: SubagentKind, parentTools: List<Tool>): List<Tool> {
        val withoutSelf = parentTools.filter { it.name != NAME }
        return when (kind) {
            SubagentKind.EXPLORE, SubagentKind.PLAN ->
                withoutSelf.filter { it.name !in WRITE_TOOL_NAMES }
            SubagentKind.WORKER, SubagentKind.GENERAL -> withoutSelf
        }
    }

    private fun render(outcomes: List<SubagentOutcome>): String {
        if (outcomes.isEmpty()) return "没有可执行的子任务"
        return outcomes.joinToString("\n\n") { outcome ->
            buildString {
                appendLine("## ${outcome.kind.name.lowercase()} · ${outcome.task.take(60)}")
                appendLine("ok=${outcome.ok} steps=${outcome.steps}")
                outcome.error?.let { appendLine("note: $it") }
                appendLine()
                append(outcome.text.ifBlank { "(无输出)" })
            }
        }
    }
}