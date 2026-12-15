package me.rerere.workspace

/**
 * 注入到 rootfs 内的环境变量。
 *
 * PRoot 的命令行本来就是 `env -i KEY=VALUE ... <shell>` 的形式，
 * 这些值以 argv 的形式原样交给 proot，不经过任何 shell 解析，所以不需要也不应该再加引号。
 */
data class ShellEnvVar(
    val name: String,
    val value: String,
) {
    companion object {
        /** POSIX 变量名规则，与 Kelivo 保持一致 */
        val NAME_REGEX = Regex("^[A-Za-z_][A-Za-z0-9_]*$")
    }
}

/** 过滤掉非法名字和含 NUL 的值，其余原样转成 `NAME=VALUE` 参数 */
fun List<ShellEnvVar>.toEnvArguments(): List<String> = mapNotNull { variable ->
    val name = variable.name.trim()
    when {
        !ShellEnvVar.NAME_REGEX.matches(name) -> null
        variable.value.isEmpty() -> null
        '\u0000' in variable.value -> null
        else -> "$name=${variable.value}"
    }
}
