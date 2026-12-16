package me.rerere.workspace

import java.io.File
import java.util.concurrent.TimeUnit

/**
 * 桌面上的命令执行：宿主机的 `sh -c`，工作目录由调用方给。
 *
 * 与 [HostShellRunner] 的差别只有两点，都是桌面必须的：
 * - 环境变量真的注入进程（[HostShellRunner] 只把它们放在 context 里，proot 那边是自己在 argv 里拼的）
 * - 用 `sh` 而不是硬编码 `/bin/sh` 的存在性判断（macOS 与 Linux 都走 `/bin/sh`，Windows 留给以后）
 */
class DesktopShellRunner : WorkspaceShellRunner {

    override fun execute(context: WorkspaceShellContext): WorkspaceCommandResult {
        val builder = ProcessBuilder(hostShell(), "-c", context.command)
            .directory(context.workingDir)
        applyEnv(builder, context)
        val process = builder.start()
        return process.readResult(context.timeoutMillis, context.stdin)
    }

    override fun startBackground(context: WorkspaceShellContext, id: String): WorkspaceBackgroundCommand {
        val logFile = File(context.tempDir, "background-$id.log").also { it.parentFile?.mkdirs() }
        val builder = ProcessBuilder(hostShell(), "-c", context.command)
            .directory(context.workingDir)
            .redirectErrorStream(true)
            .redirectOutput(ProcessBuilder.Redirect.appendTo(logFile))
        applyEnv(builder, context)
        val process = builder.start()
        return HostBackgroundCommand(process, logFile)
    }

    private fun applyEnv(builder: ProcessBuilder, context: WorkspaceShellContext) {
        val env = builder.environment()
        context.envVars.toEnvArguments().forEach { argument ->
            val separator = argument.indexOf('=')
            if (separator > 0) {
                env[argument.substring(0, separator)] = argument.substring(separator + 1)
            }
        }
        // 桌面上的命令经常要找到用户自己的工具链（node、python、gh…），
        // 所以不全清空 PATH，只把工作区目录放到最前面
        env["PWD"] = context.workingDir.path
    }

    companion object {
        fun hostShell(): String = when {
            File("/bin/sh").exists() -> "/bin/sh"
            File("/system/bin/sh").exists() -> "/system/bin/sh"
            else -> "sh"
        }
    }
}

/** 宿主机上的后台命令：日志直接落在工作区的 `/tmp` 里，模型可以用 shell 读 */
internal class HostBackgroundCommand(
    private val process: Process,
    private val logFile: File,
) : WorkspaceBackgroundCommand {

    override val logPath: String = "/tmp/${logFile.name}"

    override fun waitFor(): Int = process.waitFor()

    override fun outputSize(): Long = logFile.length()

    override fun readOutput(offset: Long, maxBytes: Int): ByteArray {
        if (!logFile.isFile) return ByteArray(0)
        return java.io.RandomAccessFile(logFile, "r").use { file ->
            val available = (file.length() - offset).coerceAtLeast(0)
            val buffer = ByteArray(minOf(available, maxBytes.toLong()).toInt())
            file.seek(offset)
            file.readFully(buffer)
            buffer
        }
    }

    override fun kill() {
        process.descendants().forEach { it.destroy() }
        process.destroy()
        if (!process.waitFor(2, TimeUnit.SECONDS)) {
            process.descendants().forEach { it.destroyForcibly() }
            process.destroyForcibly()
        }
    }
}
