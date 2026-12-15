package me.rerere.workspace

import java.io.File
import java.util.concurrent.TimeUnit

// ─── 探针替身（probe only）───────────────────────────────────────────────
// 真实实现 workspace/src/main/java/me/rerere/workspace/ProotTermination.kt 用的是
// android.system.Os.kill / OsConstants，JVM 上没有。整个 workspace 模块离开 Android
// 的阻碍就只有这一个函数（ProotShellRunner.kt:36、WorkspaceBackgroundCommand.kt:50 在调）。
// 这里用 ProcessHandle 复刻同样的语义：先给 tracing 目标 SIGTERM 宽限，多轮 SIGKILL，
// 最后 destroyForcibly 兜底。/proc 扫描（traceesOf）在 Linux 上完全通用，原实现照搬。
private const val KILL_WAIT_MS = 2_000L
private const val KILL_ROUNDS = 10
private const val KILL_ROUND_WAIT_MS = 200L
private const val PID_WAIT_MS = 1_000L

internal fun terminateProot(process: Process, pidFile: File, graceMillis: Long = 0) {
    val pids = readPids(process, pidFile)
    if (pids == null) {
        process.destroyForcibly()
        process.waitFor(KILL_WAIT_MS, TimeUnit.MILLISECONDS)
        return
    }
    val (shellPid, prootPid) = pids
    if (graceMillis > 0) {
        (traceesOf(prootPid) - shellPid).ifEmpty { listOf(shellPid) }.forEach { signalTerm(it) }
        if (process.waitFor(graceMillis, TimeUnit.MILLISECONDS)) return
    }
    repeat(KILL_ROUNDS) {
        traceesOf(prootPid).forEach { signalKill(it) }
        if (process.waitFor(KILL_ROUND_WAIT_MS, TimeUnit.MILLISECONDS)) return
    }
    process.destroyForcibly()
    process.waitFor(KILL_WAIT_MS, TimeUnit.MILLISECONDS)
}

private fun readPids(process: Process, pidFile: File): Pair<Int, Int>? {
    val deadline = System.currentTimeMillis() + PID_WAIT_MS
    while (true) {
        val pids = runCatching { pidFile.readText() }.getOrNull()
            ?.trim()
            ?.split(' ')
            ?.mapNotNull { it.toIntOrNull() }
        if (pids != null && pids.size == 2) return pids[0] to pids[1]
        if (!process.isAlive || System.currentTimeMillis() > deadline) return null
        Thread.sleep(50)
    }
}

private fun traceesOf(tracerPid: Int): List<Int> =
    File("/proc").listFiles().orEmpty().mapNotNull { dir ->
        val pid = dir.name.toIntOrNull() ?: return@mapNotNull null
        val tracer = runCatching {
            File(dir, "status").useLines { lines ->
                lines.firstOrNull { it.startsWith("TracerPid:") }?.substringAfter(':')?.trim()?.toIntOrNull()
            }
        }.getOrNull()
        pid.takeIf { tracer == tracerPid }
    }

/** ProcessHandle.destroy() 发 SIGTERM */
private fun signalTerm(pid: Int) {
    runCatching { ProcessHandle.of(pid.toLong()).ifPresent { it.destroy() } }
}

/** ProcessHandle.destroyForcibly() 发 SIGKILL */
private fun signalKill(pid: Int) {
    runCatching { ProcessHandle.of(pid.toLong()).ifPresent { it.destroyForcibly() } }
}