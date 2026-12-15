package me.rerere.rikkahub.ui.theme

import kotlinx.serialization.Serializable
import kotlin.uuid.Uuid

/**
 * 用户自定义主题的配色种子。放在数据层是因为它是 Settings 的一部分 —— 只描述"用什么颜色",
 * 不负责画出来；真正生成 ColorScheme 的扩展函数在 :app 的 CustomTheme.kt 里。
 */
@Serializable
data class CustomTheme(
    val id: String = Uuid.random().toString(),
    val name: String = "",
    val primaryColorArgb: Long = 0xFF6750A4,
    val secondaryColorArgb: Long? = null,
    val tertiaryColorArgb: Long? = null,
)
