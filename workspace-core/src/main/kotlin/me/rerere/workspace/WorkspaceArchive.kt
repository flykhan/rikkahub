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

    /**
     * 导出命令。归档里的路径就是 `etc/...`、`root/...`、`workspace/...`，
     * 导入时 `tar xzf -C /` 一次还原，不需要改路径。
     *
     * 用 rootfs 自带的 GNU tar，不引入额外的打包依赖。
     */
    fun exportCommand(
        mode: WorkspaceArchiveMode,
        rootPath: String = "/",
        /** 目标环境里实际存在的顶目录；桌面工作区没有 home/opt 之类，混进去 tar 会以退出码 2 收场 */
        presentSources: Set<String>? = null,
        /**
         * 让 tar 跟着符号链接走（`-h`）。
         * 桌面用它把 `workspace` 这个软链按目录打包——默认行为是只把软链本身存进归档。
         */
        dereferenceSymlinks: Boolean = false,
    ): String {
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
            listOf("etc", "root", "home", "usr/local", "opt", "workspace")
                .filter { presentSources == null || it in presentSources }
                .joinToString(" ")
        }
        // 安卓的 rootfs 根是 `/`；桌面上「根」是用户选的工作区目录，所以根路径要能换
        val root = rootPath.trimEnd('/')
        return buildString {
            append("mkdir -p $root/workspace/$DIR_NAME && ")
            append("rm -f $root/workspace/$DIR_NAME/$FILE_NAME && ")
            append("tar czf $root/workspace/$DIR_NAME/$FILE_NAME ")
            if (dereferenceSymlinks) append("-h ")
            append("$excludeArgs -C $root $sources")
        }
    }

    /**
     * 导入命令：先用 tar tzf 过一遍保证压缩包完整，再解到根目录。
     * 归档里是 `etc/...`、`root/...`、`workspace/...`，`-C /` 一次还原。
     */
    fun importCommand(rootPath: String = "/"): String {
        val root = rootPath.trimEnd('/')
        return buildString {
            append("set -e && ")
            append("tar tzf $root/workspace/$DIR_NAME/$IMPORT_FILE > /dev/null && ")
            append("tar xzf $root/workspace/$DIR_NAME/$IMPORT_FILE -C $root && ")
            append("rm -f $root/workspace/$DIR_NAME/$IMPORT_FILE")
        }
    }
}

/** 导出工作区归档；只有本地工作区支持，SSH 工作区由调用方拦截 */
fun WorkspaceManager.exportArchive(
    root: String,
    mode: WorkspaceArchiveMode,
    shellCompatibilityMode: Boolean = false,
    extraMounts: List<WorkspaceBindMount> = emptyList(),
    timeoutMillis: Long = EXPORT_TIMEOUT_MS,
    /**
     * 归档命令看到的"根"。安卓上是 PRoot 里的 `/`；
     * 桌面工作区没有 chroot，得传宿主上的真实目录，否则 `mkdir -p /workspace` 会贴到真根上。
     */
    rootPath: String = "/",
    /** 目标环境里真有的顶目录；安卓传 null（全都有），桌面只有 workspace */
    presentSources: Set<String>? = null,
    dereferenceSymlinks: Boolean = false,
): WorkspaceArchiveResult {
    val result = executeCommand(
        root = root,
        command = WorkspaceArchive.exportCommand(
            mode,
            rootPath = rootPath,
            presentSources = presentSources,
            dereferenceSymlinks = dereferenceSymlinks,
        ),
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
    rootPath: String = "/",
): WorkspaceArchiveResult {
    val result = executeCommand(
        root = root,
        command = WorkspaceArchive.importCommand(rootPath),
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
