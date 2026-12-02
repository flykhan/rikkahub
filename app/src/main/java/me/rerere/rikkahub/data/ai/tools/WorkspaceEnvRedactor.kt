package me.rerere.rikkahub.data.ai.tools

import me.rerere.rikkahub.data.model.WorkspaceEnvSnapshot

/**
 * 工具输出回给模型前的环境变量遮蔽，规则对齐 Kelivo 的 EnvironmentOutputRedactor：
 *
 * - 隐私模式关闭时不遮蔽；
 * - 只处理长度 >= 5 的值，避免把 `true`、`1` 这类开关值误伤；
 * - 多行值按行拆开，每一行也参与匹配（读取文件时会带行号，整段值匹配不上）；
 * - 按长度降序拼接成一个正则，长值先替换，防止短值命中后长值漏网；
 * - 同时遮蔽 JSON 转义后的形式，因为工具输出大多是 JSON 字符串，值里的引号和换行会被转义。
 *
 * 本地的日志和界面预览不经过这里，保留原文。
 */
class WorkspaceEnvRedactor private constructor(
    private val pattern: Regex?,
) {
    val isNoop: Boolean get() = pattern == null

    fun redact(text: String): String = pattern?.replace(text, MASK) ?: text

    companion object {
        const val MASK = "[REDACTED]"
        private const val MIN_LENGTH = 5

        val NOOP = WorkspaceEnvRedactor(null)

        fun create(snapshot: WorkspaceEnvSnapshot): WorkspaceEnvRedactor {
            if (!snapshot.privacyMode) return NOOP
            val values = linkedSetOf<String>()
            for (variable in snapshot.variables) {
                val raw = variable.value
                if (raw.length >= MIN_LENGTH) values += raw
                raw.lineSequence()
                    .filter { it.length >= MIN_LENGTH }
                    .forEach { values += it }
                val escaped = raw.jsonEscape()
                if (escaped.length >= MIN_LENGTH) values += escaped
            }
            if (values.isEmpty()) return NOOP
            val alternation = values
                .sortedByDescending { it.length }
                .joinToString("|") { Regex.escape(it) }
            return WorkspaceEnvRedactor(Regex(alternation))
        }

        private fun String.jsonEscape(): String = buildString(length) {
            for (char in this@jsonEscape) {
                when (char) {
                    '"' -> append("\\\"")
                    '\\' -> append("\\\\")
                    '\n' -> append("\\n")
                    '\r' -> append("\\r")
                    '\t' -> append("\\t")
                    else -> append(char)
                }
            }
        }
    }
}