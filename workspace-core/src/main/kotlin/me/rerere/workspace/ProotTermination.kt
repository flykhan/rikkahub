package me.rerere.workspace

import java.io.File
import java.lang.reflect.Method
import java.util.concurrent.TimeUnit

private const val KILL_WAIT_MS = 2_000L
private const val KILL_ROUNDS = 10
private const val KILL_ROUND_WAIT_MS = 200L
private const val PID_WAIT_MS = 1_000L

/** Linux ABI 的信号编号，与 android.system.OsConstants.SIGTERM / SIGKILL 取值一致 */
private const val SIGTERM = 15
private const val SIGKILL = 9

/**
 * 终止 PRoot 及其中运行的所有进程, 阻塞到 PRoot 退出。
 *
 * PRoot 被 SIGKILL 后它跟踪的进程会脱离跟踪继续运行, 所以不能直接 [Process.destroyForcibly];
 * 也不能靠 PRoot 收到 SIGQUIT 后清理: 它从应用进程继承了屏蔽 SIGQUIT 的信号掩码, 信号一直挂起。
 * 做法是在 PRoot 还活着时 SIGKILL 它跟踪的所有进程, 最后一个退出后 PRoot 自己退出;
 * 命令可能正在派生新进程, 所以多扫几轮。
 * [graceMillis] 大于 0 时先给命令派生的进程发 SIGTERM, 留出这段时间让它们正常退出。
 *
 * 进程号由 shell 启动时写入 [pidFile] (`$$ $PPID`), 即 shell 自身与 PRoot 的进程号。
 *
 * 跨平台说明: 这个文件原来直接调 `android.system.Os.kill`, 是整个 workspace 模块唯一的
 * Android 依赖。现在改成运行时择路(见 [sendSignal]): 安卓仍走 `Os.kill` 保持行为不变,
 * 桌面 JVM 走 `java.lang.ProcessHandle`, 都没有时退化成结束子进程本身。
 * 两条路都用反射, 于是本模块既是纯 JVM 模块、又不需要任何 source set 分叉。
 */
internal fun terminateProot(process: Process, pidFile: File, graceMillis: Long = 0) {
    val pids = readPids(process, pidFile)
    if (pids == null) {
        process.destroyForcibly()
        process.waitFor(KILL_WAIT_MS, TimeUnit.MILLISECONDS)
        return
    }
    val (shellPid, prootPid) = pids
    if (graceMillis > 0) {
        // 命令本身先收到 SIGTERM; 直接结束 shell 会让 --kill-on-exit 立刻 SIGKILL 其余进程
        (traceesOf(prootPid) - shellPid).ifEmpty { listOf(shellPid) }.forEach { sendSignal(it, SIGTERM) }
        if (process.waitFor(graceMillis, TimeUnit.MILLISECONDS)) return
    }
    repeat(KILL_ROUNDS) {
        traceesOf(prootPid).forEach { sendSignal(it, SIGKILL) }
        if (process.waitFor(KILL_ROUND_WAIT_MS, TimeUnit.MILLISECONDS)) return
    }
    process.destroyForcibly()
    process.waitFor(KILL_WAIT_MS, TimeUnit.MILLISECONDS)
}

// 刚启动时 shell 可能还没写入进程号, 稍等片刻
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

/** 被 [tracerPid] 跟踪的进程, 即 PRoot 内运行的所有进程 (包括脱离了进程树的守护进程) */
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

/** 安卓: `android.system.Os.kill(int, int)`; 桌面: `java.lang.ProcessHandle.of(long).destroy*()` */
private val androidOsKill: Method? = runCatching {
    Class.forName("android.system.Os").getMethod("kill", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
}.getOrNull()

private val processHandleClass: Class<*>? = runCatching {
    Class.forName("java.lang.ProcessHandle")
}.getOrNull()

private val processHandleOf: Method? = processHandleClass?.let { handleClass ->
    runCatching { handleClass.getMethod("of", java.lang.Long.TYPE) }.getOrNull()
}

private val processHandleDestroy: Method? = processHandleClass?.let { handleClass ->
    runCatching { handleClass.getMethod("destroy") }.getOrNull()
}

private val processHandleDestroyForcibly: Method? = processHandleClass?.let { handleClass ->
    runCatching { handleClass.getMethod("destroyForcibly") }.getOrNull()
}

/**
 * 给任意进程号发信号, 失败(进程已退出 / 没权限 / 没有可用手段)一律静默 —— 原实现也只吞 ErrnoException。
 */
private fun sendSignal(pid: Int, signal: Int) {
    if (androidOsKill != null) {
        runCatching { androidOsKill.invoke(null, pid, signal) }
        return
    }
    if (processHandleOf != null) {
        runCatching {
            @Suppress("UNCHECKED_CAST")
            val optional = processHandleOf.invoke(null, pid.toLong()) as java.util.Optional<Any?>
            val handle = optional.orElse(null) ?: return
            val destroy = if (signal == SIGKILL) processHandleDestroyForcibly else processHandleDestroy
            destroy?.invoke(handle)
        }
    }
}
