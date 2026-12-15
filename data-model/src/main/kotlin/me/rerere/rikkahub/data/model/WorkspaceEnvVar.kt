package me.rerere.rikkahub.data.model

import kotlinx.serialization.Serializable

/**
 * 工作区的全局环境变量。
 *
 * 与 Kelivo 的口径一致：所有工作区共用一套；[note] 只是备忘，不参与执行。
 * 变量名必须是合法的 POSIX 变量名；值不能为空、不能含 NUL。
 */
@Serializable
data class WorkspaceEnvVar(
    val name: String,
    val value: String,
    val note: String = "",
) {
    companion object {
        /** 界面上对值的占位显示 */
        const val MASKED_VALUE = "••••••"

        val NAME_REGEX = Regex("^[A-Za-z_][A-Za-z0-9_]*$")

        /** 校验失败时返回错误描述，通过返回 null */
        fun validate(
            name: String,
            value: String,
            existing: Collection<WorkspaceEnvVar>,
            previousName: String? = null,
        ): String? {
            val trimmed = name.trim()
            return when {
                !NAME_REGEX.matches(trimmed) -> "变量名只能包含字母、数字和下划线，且不能以数字开头"
                value.isEmpty() -> "变量值不能为空"
                '\u0000' in value -> "变量值不能包含空字符"
                existing.any { it.name == trimmed && it.name != previousName } -> "变量名已存在"
                else -> null
            }
        }
    }
}

/** 遮蔽时用的不可变快照：执行和遮蔽共用同一份，避免改了一半 */
data class WorkspaceEnvSnapshot(
    val variables: List<WorkspaceEnvVar>,
    val privacyMode: Boolean,
)
