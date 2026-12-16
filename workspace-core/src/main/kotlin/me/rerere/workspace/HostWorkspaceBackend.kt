package me.rerere.workspace

import java.io.File
import java.io.InputStream
import java.io.OutputStream

/**
 * 桌面上的工作区后端：文件就是宿主机上的普通目录，命令用宿主机的 sh 执行。
 *
 * AI 与 shell 看到的环境路径与 PRoot 侧完全一致（`/workspace`、`/upload`、`/tmp`），
 * 差别只在物理位置——它们都是 [rootDir] 下的同名子目录。这样工具层的路径判断、
 * 审批规则、提示词全部不用改。
 *
 * 与 [LocalWorkspaceBackend] 的关键区别：没有 rootfs，也没有 proot，
 * 所以不需要安装环境，也不需要 libproot_exec.so。
 */
class HostWorkspaceBackend(
    rootDir: File,
    private val envVars: List<ShellEnvVar> = emptyList(),
    private val runner: WorkspaceShellRunner = DesktopShellRunner(),
    private val fileSystem: WorkspaceFileSystem = WorkspaceFileSystem(),
) : WorkspaceBackend {

    private val root: File = rootDir.absoluteFile.also { it.mkdirs() }

    /** 文件区（`/workspace`）在宿主机上的目录 */
    private val filesRoot: File get() = resolveEnvPath(WORKSPACE_DIR)

    /** 临时区（`/tmp`）在宿主机上的目录 */
    private val tempRoot: File get() = resolveEnvPath(TEMP_DIR)

    private val homeDir: File get() = resolveEnvPath(HOME_DIR)

    override val layout: WorkspaceLayout = WorkspaceLayout(
        workspaceDir = WORKSPACE_DIR,
        writableRoots = listOf(WORKSPACE_DIR, TEMP_DIR),
    )

    override fun shell(): String = DesktopShellRunner.hostShell()

    override fun listFiles(area: WorkspaceStorageArea, path: String): List<WorkspaceFileEntry> =
        fileSystem.list(rootOf(area), path)

    override fun readText(path: String): String = fileSystem.readText(filesRoot, path)

    override fun writeText(path: String, text: String, overwrite: Boolean): WorkspaceFileEntry =
        fileSystem.writeText(filesRoot, path, text, overwrite)

    override fun importFile(
        area: WorkspaceStorageArea,
        destinationPath: String,
        fileName: String,
        inputStream: InputStream,
    ): WorkspaceFileEntry {
        val target = if (destinationPath.isBlank()) fileName else "$destinationPath/$fileName"
        return fileSystem.importBytes(rootOf(area), target, inputStream)
    }

    override fun fileSize(area: WorkspaceStorageArea, path: String): Long =
        resolveIn(rootOf(area), path).length()

    override fun exportFile(area: WorkspaceStorageArea, path: String, outputStream: OutputStream) {
        resolveIn(rootOf(area), path).inputStream().use { it.copyTo(outputStream) }
    }

    override fun deleteFile(area: WorkspaceStorageArea, path: String, recursive: Boolean): Boolean =
        fileSystem.delete(rootOf(area), path, recursive)

    override fun absoluteFileSize(path: String): Long = resolveEnvPath(path).length()

    override fun exportAbsoluteFile(path: String, outputStream: OutputStream) {
        resolveEnvPath(path).inputStream().use { it.copyTo(outputStream) }
    }

    override fun writeAbsoluteText(path: String, text: String, overwrite: Boolean): WorkspaceFileEntry {
        val file = resolveEnvPath(path)
        require(!file.exists() || overwrite) { "File already exists: $path" }
        require(!file.exists() || file.isFile) { "Path is not a file: $path" }
        file.parentFile?.mkdirs()
        file.writeText(text, Charsets.UTF_8)
        return WorkspaceFileEntry(
            path = path,
            name = file.name,
            isDirectory = false,
            sizeBytes = file.length(),
            updatedAt = file.lastModified(),
        )
    }

    override fun localFile(area: WorkspaceStorageArea, path: String): File = resolveIn(rootOf(area), path)

    override fun localAbsoluteFile(path: String): File = resolveEnvPath(path)

    override fun executeCommand(
        command: String,
        cwd: String,
        timeoutMillis: Long,
        stdin: ByteArray?,
    ): WorkspaceCommandResult {
        val workingDir = resolveIn(filesRoot, cwd).also { it.mkdirs() }
        return runner.execute(
            WorkspaceShellContext(
                root = root.path,
                command = command,
                cwd = workingDir.path,
                filesDir = filesRoot,
                linuxDir = root,
                tempDir = tempRoot,
                workingDir = workingDir,
                timeoutMillis = timeoutMillis,
                stdin = stdin,
                envVars = envVars + ShellEnvVar("HOME", homeDir.path),
            )
        )
    }

    override fun startBackgroundCommand(command: String, cwd: String, id: String): WorkspaceBackgroundCommand =
        runner.startBackground(
            WorkspaceShellContext(
                root = root.path,
                command = command,
                cwd = cwd,
                filesDir = filesRoot,
                linuxDir = root,
                tempDir = tempRoot,
                workingDir = resolveIn(filesRoot, cwd).also { it.mkdirs() },
                timeoutMillis = WorkspaceManager.DEFAULT_COMMAND_TIMEOUT_MS,
                envVars = envVars + ShellEnvVar("HOME", homeDir.path),
            ),
            id,
        )

    /** 导出归档：命令里的「根」换成宿主目录，其余与安卓完全同一套 [WorkspaceArchive] */
    fun exportArchive(
        mode: WorkspaceArchiveMode,
        timeoutMillis: Long = DEFAULT_ARCHIVE_TIMEOUT_MS,
    ): WorkspaceArchiveResult {
        val result = executeCommand(
            command = WorkspaceArchive.exportCommand(
                mode = mode,
                rootPath = root.path,
                presentSources = FULL_SOURCES.filter { File(root, it).isDirectory }.toSet(),
            ),
            cwd = "",
            timeoutMillis = timeoutMillis,
            stdin = null,
        )
        val archive = File(filesRoot, "${WorkspaceArchive.DIR_NAME}/${WorkspaceArchive.FILE_NAME}")
            .takeIf { result.exitCode == 0 && it.isFile && it.length() > 0 }
        return WorkspaceArchiveResult(
            exitCode = result.exitCode,
            stdout = result.stdout,
            stderr = result.stderr,
            archive = archive,
        )
    }

    private fun rootOf(area: WorkspaceStorageArea): File = when (area) {
        WorkspaceStorageArea.FILES -> filesRoot
        WorkspaceStorageArea.LINUX -> root
    }

    /** 存储区内的相对路径 → 宿主文件，越界直接抛错 */
    private fun resolveIn(areaRoot: File, path: String): File {
        val file = File(areaRoot, path.trim('/')).normalize()
        val base = areaRoot.normalize()
        require(file.path == base.path || file.path.startsWith(base.path + File.separator)) {
            "Path escapes workspace: $path"
        }
        return file
    }

    /** 环境内绝对路径（AI 与 shell 看到的）→ 宿主文件 */
    private fun resolveEnvPath(path: String): File {
        require(path.startsWith("/")) { "Path must be absolute: $path" }
        return resolveIn(root, path)
    }

    private companion object {
        /** 与 Rootfs 内保持一致的目录约定，见 [WorkspaceManager.ROOTFS_WORKSPACE_DIR] */
        const val WORKSPACE_DIR = "/workspace"
        const val TEMP_DIR = "/tmp"
        const val HOME_DIR = "/root"

        /** 桌面工作区不会像 rootfs 那样自带这些目录，导出前得挑出真实存在的 */
        val FULL_SOURCES = listOf("etc", "root", "home", "usr/local", "opt", "workspace")

        /** 与 [WorkspaceManager] 的导出超时保持一致：大工作区打 tar 本来就慢 */
        const val DEFAULT_ARCHIVE_TIMEOUT_MS = 30 * 60 * 1000L
    }
}
