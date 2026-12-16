package me.rerere.workspace

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * 桌面执行层：文件是宿主目录、命令是宿主 sh、归档还是同一套 tar 命令。
 *
 * 这几个用例就是 P3 的验收标准——它们跑在纯 JVM 上，和桌面应用用的是同一份代码。
 */
class HostWorkspaceBackendTest {

    private fun newRoot(): File = Files.createTempDirectory("rikkahub-host-ws").toFile()

    @Test
    fun `files live on the host filesystem and are listed through the workspace api`() {
        val root = newRoot()
        val backend = HostWorkspaceBackend(root)

        backend.writeText("notes/今天.md", "# 标题\n\n正文", overwrite = false)

        assertTrue(File(root, "workspace/notes/今天.md").isFile)
        assertEquals("# 标题\n\n正文", backend.readText("notes/今天.md"))
        assertEquals(listOf("notes"), backend.listFiles(WorkspaceStorageArea.FILES, "").map { it.name })
        assertEquals(
            listOf("今天.md"),
            backend.listFiles(WorkspaceStorageArea.FILES, "notes").map { it.name },
        )
    }

    @Test
    fun `commands run in the host directory with the requested working directory`() {
        val root = newRoot()
        val backend = HostWorkspaceBackend(root)
        backend.writeText("pkg/hello.txt", "hi", overwrite = true)

        val result = backend.executeCommand(
            command = "pwd && cat hello.txt",
            cwd = "pkg",
            timeoutMillis = 10_000,
            stdin = null,
        )

        assertEquals(0, result.exitCode)
        assertTrue(result.stdout, result.stdout.contains("hello.txt").not() && result.stdout.contains("hi"))
        assertTrue(result.stdout, result.stdout.contains("${root.path}/workspace/pkg"))
    }

    @Test
    fun `injected environment variables reach the shell`() {
        val root = newRoot()
        val backend = HostWorkspaceBackend(
            root,
            envVars = listOf(ShellEnvVar("RIKKAHUB_TEST_TOKEN", "s3cret")),
        )

        val result = backend.executeCommand(
            command = "printf '%s' \"\$RIKKAHUB_TEST_TOKEN\"",
            cwd = "",
            timeoutMillis = 10_000,
            stdin = null,
        )

        assertEquals(0, result.exitCode)
        assertEquals("s3cret", result.stdout)
    }

    @Test
    fun `stdin is piped into the command`() {
        val root = newRoot()
        val backend = HostWorkspaceBackend(root)

        val result = backend.executeCommand(
            command = "cat > from-stdin.txt && wc -c < from-stdin.txt",
            cwd = "",
            timeoutMillis = 10_000,
            stdin = "五字节".toByteArray(),
        )

        assertEquals(0, result.exitCode)
        assertEquals("五字节", backend.readText("from-stdin.txt"))
    }

    @Test
    fun `paths cannot escape the workspace`() {
        val root = newRoot()
        val backend = HostWorkspaceBackend(root)
        File(root.parentFile, "outside.txt").writeText("outside")

        val error = runCatching { backend.readText("../../outside.txt") }.exceptionOrNull()

        assertTrue("越界路径必须被拒绝，实际是 $error", error is IllegalArgumentException)
    }

    @Test
    fun `archive export packs the workspace next to it and honours the privacy mode`() {
        val root = newRoot()
        val backend = HostWorkspaceBackend(root)
        backend.writeText("报告.md", "内容", overwrite = true)
        File(root, "root").mkdirs()
        File(root, "root/.ssh").mkdirs()
        File(root, "root/.ssh/id_ed25519").writeText("PRIVATE KEY")
        File(root, "etc").mkdirs()
        File(root, "etc/shadow").writeText("root:*:19000:0:99999:7:::")
        File(root, "etc/hostname").writeText("desktop")

        val private = backend.exportArchive(WorkspaceArchiveMode.PRIVATE)

        assertTrue(private.stderr, private.succeeded)
        val archive = private.archive!!
        assertTrue(archive.length() > 0)

        val listing = listEntries(archive)
        assertTrue("工作区文件必须在归档里: $listing", listing.any { it == "workspace/报告.md" })
        assertTrue("普通系统文件要保留: $listing", listing.any { it == "etc/hostname" })
        assertFalse("etc/shadow 必须排除: $listing", listing.any { it == "etc/shadow" })
        assertFalse("私钥必须排除: $listing", listing.any { it.startsWith("root/.ssh") })
    }

    @Test
    fun `minimal archive only contains the workspace`() {
        val root = newRoot()
        val backend = HostWorkspaceBackend(root)
        backend.writeText("a.txt", "a", overwrite = true)
        File(root, "etc").mkdirs()
        File(root, "etc/hostname").writeText("desktop")

        val result = backend.exportArchive(WorkspaceArchiveMode.MINIMAL)

        assertTrue(result.stderr, result.succeeded)
        val listing = listEntries(result.archive!!)
        assertTrue(listing.toString(), listing.any { it == "workspace/a.txt" })
        assertFalse("MINIMAL 不该带系统目录: $listing", listing.any { it.startsWith("etc/") })
    }

    @Test
    fun `background command writes a log the model can read back`() {
        val root = newRoot()
        val backend = HostWorkspaceBackend(root)

        val command = backend.startBackgroundCommand(
            command = "echo started; sleep 0.2; echo done",
            cwd = "",
            id = "test-bg",
        )
        assertEquals(0, command.waitFor())

        val output = String(command.readOutput(0, 4096))
        assertTrue(output, output.contains("started") && output.contains("done"))
        assertTrue(command.outputSize() > 0)
        assertTrue("日志要落在工作区的 /tmp 里，模型能用 shell 读到", command.logPath.startsWith("/tmp/"))
        assertTrue(File(root, "tmp").listFiles().orEmpty().any { it.name.contains("test-bg") })
    }

    @Test
    fun `deleting files respects the recursive flag`() {
        val root = newRoot()
        val backend = HostWorkspaceBackend(root)
        backend.writeText("dir/inner.txt", "x", overwrite = true)

        val rejected = runCatching {
            backend.deleteFile(WorkspaceStorageArea.FILES, "dir", recursive = false)
        }.exceptionOrNull()
        assertTrue("目录删除必须显式 recursive，实际是 $rejected", rejected is IllegalArgumentException)

        assertTrue(backend.deleteFile(WorkspaceStorageArea.FILES, "dir", recursive = true))
        assertFalse(File(root, "workspace/dir").exists())
    }

    @Test
    fun `absolute writes create parent directories and reject overwrite when asked`() {
        val root = newRoot()
        val backend = HostWorkspaceBackend(root)

        backend.writeAbsoluteText("/upload/2026/report.md", "内容", overwrite = false)
        assertEquals("内容", File(root, "upload/2026/report.md").readText())

        val error = runCatching {
            backend.writeAbsoluteText("/upload/2026/report.md", "again", overwrite = false)
        }.exceptionOrNull()
        assertTrue("不允许覆盖时必须报错，实际是 $error", error is IllegalArgumentException)
        assertEquals("内容", File(root, "upload/2026/report.md").readText())
    }

    @Test
    fun `unsupported absolute path outside the jail is rejected`() {
        val root = newRoot()
        val backend = HostWorkspaceBackend(root)
        var error: Throwable? = null
        error = runCatching { backend.localAbsoluteFile("/../etc/passwd") }.exceptionOrNull()
        assertTrue("越界绝对路径必须被拒绝，实际是 $error", error is IllegalArgumentException)
        assertNull(backend.localFile(WorkspaceStorageArea.FILES, "missing.txt").takeIf { it.exists() })
    }

    private fun listEntries(archive: File): List<String> {
        val process = ProcessBuilder("tar", "tzf", archive.path).redirectErrorStream(true).start()
        val text = process.inputStream.bufferedReader().readText()
        assertEquals(text, 0, process.waitFor())
        return text.lines().filter { it.isNotBlank() }
    }
}
