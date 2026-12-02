package me.rerere.workspace

import java.io.File

/**
 * 工作区归档档位。
 *
 * - [FULL]：文件区 + rootfs 用户数据（etc/root/home/usr/local/opt），换机能直接恢复
 * - [MINIMAL]：只打包文件区，几百 KB 级别，适合只备份项目文件
 * - [PRIVATE]：完整档位再排除密钥、shell 历史与私密配置，适合把归档放到共享存储
 */
enum class WorkspaceArchiveMode {
    FULL,
    MINIMAL,
    PRIVATE,
}

data class WorkspaceArchiveResult(
    val exitCode: Int,
    val stdout: String,
    val stderr: String,
    val archive: File?,
) {
    val succeeded: Boolean get() = exitCode == 0 && archive != null
}

object WorkspaceArchive {
    /** 归档临时目录，落在文件区里，导出后由 App 侧拿走再清理 */
    const val DIR_NAME = ".rikkahub-archive"
    const val FILE_NAME = "backup.tar.gz"
    const val IMPORT_FILE = "import.tar.gz"

    /** 归档附带元数据（环境变量等）的目录与文件名，位于文件区内，随 tar 一起打包 */
    const val META_DIR = ".rikkahub-meta"
    const val META_FILE = "env.json"

    /**
     * 导出命令。归档里的路径就是 `etc/...`、`root/...`、`workspace/...`，
     * 导入时 `tar xzf -C /` 一次还原，不需要改路径。
     *
     * 用 rootfs 自带的 GNU tar，不引入额外的打包依赖。
     */
    fun exportCommand(mode: WorkspaceArchiveMode): String {
        val excludes = buildList {
            add("workspace/$DIR_NAME")
            // 机器级文件：换机后由 RootfsPatcher 重新生成
            add("etc/shadow")
            add("etc/gshadow")
            add("etc/machine-id")
            add("etc/resolv.conf")
            add("etc/ssh/ssh_host_*")
            if (mode == WorkspaceArchiveMode.PRIVATE) {
                add("root/.ssh")
                add("root/.bash_history")
                add("root/.rikka.env")
                add("*.jks")
                add("*.keystore")
                add("*.pem")
                add("*.key")
            }
        }
        val excludeArgs = excludes.joinToString(" ") { "--exclude='$it'" }
        val sources = if (mode == WorkspaceArchiveMode.MINIMAL) {
            "workspace"
        } else {
            "etc root home usr/local opt workspace"
        }
        return buildString {
            append("mkdir -p /workspace/$DIR_NAME && ")
            append("rm -f /workspace/$DIR_NAME/$FILE_NAME && ")
            append("tar czf /workspace/$DIR_NAME/$FILE_NAME $excludeArgs -C / $sources")
        }
    }

    /**
     * 导入命令：先用 tar tzf 过一遍保证压缩包完整，再解到根目录。
     * 归档里是 `etc/...`、`root/...`、`workspace/...`，`-C /` 一次还原。
     */
    fun importCommand(): String = buildString {
        append("set -e && ")
        append("tar tzf /workspace/$DIR_NAME/$IMPORT_FILE > /dev/null && ")
        append("tar xzf /workspace/$DIR_NAME/$IMPORT_FILE -C / && ")
        append("rm -f /workspace/$DIR_NAME/$IMPORT_FILE")
    }
}

/** 导出工作区归档；只有本地工作区支持，SSH 工作区由调用方拦截 */
fun WorkspaceManager.exportArchive(
    root: String,
    mode: WorkspaceArchiveMode,
    shellCompatibilityMode: Boolean = false,
    extraMounts: List<WorkspaceBindMount> = emptyList(),
    timeoutMillis: Long = EXPORT_TIMEOUT_MS,
): WorkspaceArchiveResult {
    val result = executeCommand(
        root = root,
        command = WorkspaceArchive.exportCommand(mode),
        timeoutMillis = timeoutMillis,
        shellCompatibilityMode = shellCompatibilityMode,
        extraMounts = extraMounts,
    )
    val archive = File(filesDir(root), "${WorkspaceArchive.DIR_NAME}/${WorkspaceArchive.FILE_NAME}")
        .takeIf { it.isFile && it.length() > 0 }
    return WorkspaceArchiveResult(
        exitCode = result.exitCode,
        stdout = result.stdout,
        stderr = result.stderr,
        archive = archive,
    )
}

/** 导入归档；文件由调用方先写到 files/.rikkahub-archive/import.tar.gz */
fun WorkspaceManager.importArchive(
    root: String,
    shellCompatibilityMode: Boolean = false,
    extraMounts: List<WorkspaceBindMount> = emptyList(),
    timeoutMillis: Long = EXPORT_TIMEOUT_MS,
): WorkspaceArchiveResult {
    val result = executeCommand(
        root = root,
        command = WorkspaceArchive.importCommand(),
        timeoutMillis = timeoutMillis,
        shellCompatibilityMode = shellCompatibilityMode,
        extraMounts = extraMounts,
    )
    return WorkspaceArchiveResult(
        exitCode = result.exitCode,
        stdout = result.stdout,
        stderr = result.stderr,
        archive = null,
    )
}

private const val EXPORT_TIMEOUT_MS = 30 * 60 * 1000L