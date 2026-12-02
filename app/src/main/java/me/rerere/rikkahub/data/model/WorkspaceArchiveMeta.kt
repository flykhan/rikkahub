package me.rerere.rikkahub.data.model

import kotlinx.serialization.Serializable

/**
 * 工作区归档附带的元数据。
 *
 * 环境变量存在 App 的设置里（DataStore），不在 rootfs 内，所以单独写一份进归档：
 * 导出时写到文件区的 `.rikkahub-meta/env.json`，让它随 tar 一起打包；
 * 导入解包后读回来应用到设置，再把这个文件删掉。
 */
@Serializable
data class WorkspaceArchiveMeta(
    val envVars: List<WorkspaceEnvVar> = emptyList(),
    val envPrivacyMode: Boolean = true,
)