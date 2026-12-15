package me.rerere.rikkahub.data.datastore

import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey

/**
 * 设置项在 DataStore 里的键名表。
 *
 * 单独放成一object而不是藏在 PreferencesStore 的 companion 里，是因为这一层要跨到桌面：
 * 键名与"存在哪个文件"是两件事，桌面端会用同一个键名表写自己的文件。
 */
object SettingsKeys {
// 版本号
    val VERSION = intPreferencesKey("data_version")

// UI设置
    val DYNAMIC_COLOR = booleanPreferencesKey("dynamic_color")
    val THEME_ID = stringPreferencesKey("theme_id")
    val CUSTOM_THEMES = stringPreferencesKey("custom_themes")
    val DISPLAY_SETTING = stringPreferencesKey("display_setting")
    val NETWORK_SETTING = stringPreferencesKey("network_setting")
    val DEVELOPER_MODE = booleanPreferencesKey("developer_mode")

// 模型选择
    val FAVORITE_MODELS = stringPreferencesKey("favorite_models")
    val SELECT_MODEL = stringPreferencesKey("chat_model")
    val FAST_MODEL = stringPreferencesKey("fast_model")
    val FAST_MODEL_REASONING_LEVEL = stringPreferencesKey("fast_model_reasoning_level")
    val MEMORY_MODEL = stringPreferencesKey("memory_model")
    val MEMORY_MODEL_REASONING_LEVEL = stringPreferencesKey("memory_model_reasoning_level")
    val TRANSLATE_MODEL = stringPreferencesKey("translate_model")
    val ENABLE_SUGGESTION = booleanPreferencesKey("enable_suggestion")
    val IMAGE_GENERATION_MODEL = stringPreferencesKey("image_generation_model")
    val ENABLE_AUTO_TITLE = booleanPreferencesKey("enable_auto_title")
    val TITLE_PROMPT = stringPreferencesKey("title_prompt")
    val TRANSLATION_PROMPT = stringPreferencesKey("translation_prompt")
    val TRANSLATE_THINKING_BUDGET = intPreferencesKey("translate_thinking_budget")
    val TRANSLATE_TARGET_LANGUAGE = stringPreferencesKey("translate_target_language")
    val SUGGESTION_PROMPT = stringPreferencesKey("suggestion_prompt")
    val OCR_MODEL = stringPreferencesKey("ocr_model")
    val OCR_PROMPT = stringPreferencesKey("ocr_prompt")

// 自动压缩
    val ENABLE_AUTO_COMPRESS = booleanPreferencesKey("enable_auto_compress")
    val AUTO_COMPRESS_THRESHOLD = floatPreferencesKey("auto_compress_threshold")

// 提供商
    val PROVIDERS = stringPreferencesKey("providers")

// 助手
    val SELECT_ASSISTANT = stringPreferencesKey("select_assistant")
    val ASSISTANTS = stringPreferencesKey("assistants")
    val ASSISTANT_TAGS = stringPreferencesKey("assistant_tags")

// 搜索
    val SEARCH_SERVICES = stringPreferencesKey("search_services")
    val SEARCH_COMMON = stringPreferencesKey("search_common")
    val SEARCH_SELECTED = intPreferencesKey("search_selected")

// MCP
    val MCP_SERVERS = stringPreferencesKey("mcp_servers")

// WebDAV
    val WEBDAV_CONFIG = stringPreferencesKey("webdav_config")

// S3
    val S3_CONFIG = stringPreferencesKey("s3_config")
    val UPLOAD_S3_CONFIG = stringPreferencesKey("upload_s3_config")

// 媒体生成
    val MEDIA_GENERATION_PROVIDERS = stringPreferencesKey("media_generation_providers")

// TTS
    val TTS_PROVIDERS = stringPreferencesKey("tts_providers")
    val SELECTED_TTS_PROVIDER = stringPreferencesKey("selected_tts_provider")
    val DEFAULT_TTS_PLAYBACK_SPEED = floatPreferencesKey("default_tts_playback_speed")

// ASR
    val ASR_PROVIDERS = stringPreferencesKey("asr_providers")
    val SELECTED_ASR_PROVIDER = stringPreferencesKey("selected_asr_provider")

// Web Server
    val WEB_SERVER_ENABLED = booleanPreferencesKey("web_server_enabled")
    val WEB_SERVER_PORT = intPreferencesKey("web_server_port")
    val WEB_SERVER_JWT_ENABLED = booleanPreferencesKey("web_server_jwt_enabled")
    val WEB_SERVER_ACCESS_PASSWORD = stringPreferencesKey("web_server_access_password")
    val WEB_SERVER_LOCALHOST_ONLY = booleanPreferencesKey("web_server_localhost_only")

// 提示词注入
    val MODE_INJECTIONS = stringPreferencesKey("mode_injections")
    val LOREBOOKS = stringPreferencesKey("lorebooks")
    val QUICK_MESSAGES = stringPreferencesKey("quick_messages")

// 备份提醒
    val BACKUP_REMINDER_CONFIG = stringPreferencesKey("backup_reminder_config")

// 统计
    val LAUNCH_COUNT = intPreferencesKey("launch_count")

// 赞助提醒
    val SPONSOR_ALERT_DISMISSED_AT = intPreferencesKey("sponsor_alert_dismissed_at")

// 工作区全局环境变量
    val WORKSPACE_ENV_VARS = stringPreferencesKey("workspace_env_vars")
    val WORKSPACE_ENV_PRIVACY_MODE = booleanPreferencesKey("workspace_env_privacy_mode")
    val BACKUP_PASSWORD = stringPreferencesKey("backup_password")
    val SUBAGENT = stringPreferencesKey("subagent")
}
