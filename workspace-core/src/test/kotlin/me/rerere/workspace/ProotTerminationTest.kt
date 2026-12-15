package me.rerere.workspace

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit

/**
 * [terminateProot] 在 JVM 上的行为：这是把它从 Android 依赖里拔出来后唯一新写的实现，
 * 必须有独立的用例盯着，否则桌面端的"停止命令"就是个没人验过的黑洞。
 */
class ProotTerminationTest {

    private val procDir = File("/proc")

    @Test
    fun `gracefully terminates the shell described by the pid file`() {
        assumeTrue("需要 /proc 才能扫 TracerPid", procDir.isDirectory)
        val dir = Files.createTempDirectory("proot-terminate").toFile()
        val pidFile = File(dir, "pid")
        // 模拟 ProotShellRunner 的启动方式：shell 把自己的 pid 与父进程 pid 写进 pidFile
        val process = ProcessBuilder("sh", "-c", "echo \$\$ \$PPID > '${pidFile.path}'; sleep 30")
            .redirectErrorStream(true)
            .start()
        try {
            val pids = awaitPids(pidFile) ?: error("pid 文件没写出来")
            val shellPid = pids[0]

            terminateProot(process, pidFile, graceMillis = 1_000)

            assertTrue("进程应在宽限期内退出", process.waitFor(5, TimeUnit.SECONDS))
            assertTrue("shell 本身也必须消失", !isAlive(shellPid))
        } finally {
            process.destroyForcibly()
            dir.deleteRecursively()
        }
    }

    @Test
    fun `falls back to forcible kill when the pid file never appears`() {
        val process = ProcessBuilder("sh", "-c", "sleep 30").redirectErrorStream(true).start()
        val missing = File(System.getProperty("java.io.tmpdir"), "rikkahub-no-such-pid-file")
        try {
            terminateProot(process, missing)
            assertTrue("没有 pid 文件时也要结束掉子进程", process.waitFor(5, TimeUnit.SECONDS))
        } finally {
            process.destroyForcibly()
        }
    }

    @Test
    fun `terminating an already exited process is harmless`() {
        val process = ProcessBuilder("sh", "-c", "exit 0").redirectErrorStream(true).start()
        process.waitFor(5, TimeUnit.SECONDS)
        val missing = File(System.getProperty("java.io.tmpdir"), "rikkahub-no-such-pid-file")
        terminateProot(process, missing)
        assertNotNull("已经退出的进程不该抛异常", process.exitValue())
    }

    private fun awaitPids(pidFile: File): List<Int>? {
        val deadline = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < deadline) {
            val pids = runCatching {
                pidFile.readText().trim().split(' ').mapNotNull { it.toIntOrNull() }
            }.getOrNull()
            if (pids != null && pids.size == 2) return pids
            Thread.sleep(50)
        }
        return null
    }

    /** 用 `kill -0` 独立确认进程是否还在，不依赖被测的 ProcessHandle 路径 */
    private fun isAlive(pid: Int): Boolean = runCatching {
        ProcessBuilder("kill", "-0", pid.toString()).start().waitFor() == 0
    }.getOrDefault(false)
}
