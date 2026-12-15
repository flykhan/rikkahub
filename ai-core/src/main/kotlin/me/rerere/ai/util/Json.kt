package me.rerere.ai.util

import kotlinx.serialization.json.Json

/**
 * 全局的宽松 Json 配置。
 *
 * 原来是 `internal`：同一个模块里谁都能用，一旦 :ai 和消息模型分到两个模块就看不见了
 * （internal 是按模块算的）。它本来就是个无状态的配置对象，公开出去更合适。
 */
val json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    explicitNulls = false
}
