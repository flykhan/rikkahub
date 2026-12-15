package me.rerere.rikkahub.data.datastore

import android.content.Context
import android.util.Log
import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataStore
import androidx.datastore.core.IOException
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import me.rerere.ai.core.ReasoningLevel
import me.rerere.rikkahub.AppScope
import me.rerere.rikkahub.data.datastore.migration.PreferenceStoreV1Migration
import me.rerere.rikkahub.data.datastore.migration.PreferenceStoreV2Migration
import me.rerere.rikkahub.data.datastore.migration.PreferenceStoreV3Migration
import me.rerere.rikkahub.data.datastore.migration.PreferenceStoreV4Migration
import me.rerere.rikkahub.data.datastore.migration.PreferenceStoreV5Migration
import me.rerere.rikkahub.data.model.Assistant
import java.io.File
import kotlin.time.Duration.Companion.milliseconds
import kotlin.uuid.Uuid

private const val TAG = "PreferencesStore"

private const val SETTINGS_STORE_NAME = "settings"

// 读取失败时的最大重试次数
private const val READ_MAX_RETRIES = 3

@Volatile
private var settingsDataStore: DataStore<Preferences>? = null

// 进程内单例, 同一文件只能存在一个 DataStore 实例
private val Context.settingsStore: DataStore<Preferences>
    get() = settingsDataStore ?: synchronized(SettingsStore::class) {
        settingsDataStore ?: createSettingsDataStore(applicationContext).also { settingsDataStore = it }
    }

private fun createSettingsDataStore(context: Context): DataStore<Preferences> {
    val file = context.preferencesDataStoreFile(SETTINGS_STORE_NAME)
    return PreferenceDataStoreFactory.create(
        corruptionHandler = ReplaceFileCorruptionHandler { exception ->
            // 文件已损坏无法解析, 先留一份原文件用于排查/抢救, 再重建为空
            Log.e(TAG, "Settings datastore corrupted, resetting", exception)
            runCatching {
                file.copyTo(File(file.parentFile, "${file.name}.corrupt-${System.currentTimeMillis()}"))
            }.onFailure {
                Log.e(TAG, "Failed to backup corrupted settings file", it)
            }
            emptyPreferences()
        },
        migrations = listOf(
            PreferenceStoreV1Migration(),
            PreferenceStoreV2Migration(),
            PreferenceStoreV3Migration(),
            PreferenceStoreV4Migration(),
            PreferenceStoreV5Migration(),
        ),
        produceFile = { file },
    )
}

/**
 * 应用设置的读写入口。
 *
 * 磁盘只在启动时读一次，加载完成后内存里的 [settingsFlow] 就是唯一的事实来源，所有修改都先改内存再落盘。
 * 不把写完的值从盘上读回内存：读回来的是旧值，会盖掉这期间的新修改。
 */
class SettingsStore internal constructor(
    private val dataStore: DataStore<Preferences>,
    scope: CoroutineScope,
) {
    constructor(context: Context, scope: AppScope) : this(context.settingsStore, scope)

    companion object {
        val VERSION = SettingsKeys.VERSION
        val DYNAMIC_COLOR = SettingsKeys.DYNAMIC_COLOR
        val THEME_ID = SettingsKeys.THEME_ID
        val CUSTOM_THEMES = SettingsKeys.CUSTOM_THEMES
        val DISPLAY_SETTING = SettingsKeys.DISPLAY_SETTING
        val NETWORK_SETTING = SettingsKeys.NETWORK_SETTING
        val DEVELOPER_MODE = SettingsKeys.DEVELOPER_MODE
        val FAVORITE_MODELS = SettingsKeys.FAVORITE_MODELS
        val SELECT_MODEL = SettingsKeys.SELECT_MODEL
        val FAST_MODEL = SettingsKeys.FAST_MODEL
        val FAST_MODEL_REASONING_LEVEL = SettingsKeys.FAST_MODEL_REASONING_LEVEL
        val MEMORY_MODEL = SettingsKeys.MEMORY_MODEL
        val MEMORY_MODEL_REASONING_LEVEL = SettingsKeys.MEMORY_MODEL_REASONING_LEVEL
        val TRANSLATE_MODEL = SettingsKeys.TRANSLATE_MODEL
        val ENABLE_SUGGESTION = SettingsKeys.ENABLE_SUGGESTION
        val IMAGE_GENERATION_MODEL = SettingsKeys.IMAGE_GENERATION_MODEL
        val ENABLE_AUTO_TITLE = SettingsKeys.ENABLE_AUTO_TITLE
        val TITLE_PROMPT = SettingsKeys.TITLE_PROMPT
        val TRANSLATION_PROMPT = SettingsKeys.TRANSLATION_PROMPT
        val TRANSLATE_THINKING_BUDGET = SettingsKeys.TRANSLATE_THINKING_BUDGET
        val TRANSLATE_TARGET_LANGUAGE = SettingsKeys.TRANSLATE_TARGET_LANGUAGE
        val SUGGESTION_PROMPT = SettingsKeys.SUGGESTION_PROMPT
        val OCR_MODEL = SettingsKeys.OCR_MODEL
        val OCR_PROMPT = SettingsKeys.OCR_PROMPT
        val ENABLE_AUTO_COMPRESS = SettingsKeys.ENABLE_AUTO_COMPRESS
        val AUTO_COMPRESS_THRESHOLD = SettingsKeys.AUTO_COMPRESS_THRESHOLD
        val PROVIDERS = SettingsKeys.PROVIDERS
        val SELECT_ASSISTANT = SettingsKeys.SELECT_ASSISTANT
        val ASSISTANTS = SettingsKeys.ASSISTANTS
        val ASSISTANT_TAGS = SettingsKeys.ASSISTANT_TAGS
        val SEARCH_SERVICES = SettingsKeys.SEARCH_SERVICES
        val SEARCH_COMMON = SettingsKeys.SEARCH_COMMON
        val SEARCH_SELECTED = SettingsKeys.SEARCH_SELECTED
        val MCP_SERVERS = SettingsKeys.MCP_SERVERS
        val WEBDAV_CONFIG = SettingsKeys.WEBDAV_CONFIG
        val S3_CONFIG = SettingsKeys.S3_CONFIG
        val UPLOAD_S3_CONFIG = SettingsKeys.UPLOAD_S3_CONFIG
        val MEDIA_GENERATION_PROVIDERS = SettingsKeys.MEDIA_GENERATION_PROVIDERS
        val TTS_PROVIDERS = SettingsKeys.TTS_PROVIDERS
        val SELECTED_TTS_PROVIDER = SettingsKeys.SELECTED_TTS_PROVIDER
        val DEFAULT_TTS_PLAYBACK_SPEED = SettingsKeys.DEFAULT_TTS_PLAYBACK_SPEED
        val ASR_PROVIDERS = SettingsKeys.ASR_PROVIDERS
        val SELECTED_ASR_PROVIDER = SettingsKeys.SELECTED_ASR_PROVIDER
        val WEB_SERVER_ENABLED = SettingsKeys.WEB_SERVER_ENABLED
        val WEB_SERVER_PORT = SettingsKeys.WEB_SERVER_PORT
        val WEB_SERVER_JWT_ENABLED = SettingsKeys.WEB_SERVER_JWT_ENABLED
        val WEB_SERVER_ACCESS_PASSWORD = SettingsKeys.WEB_SERVER_ACCESS_PASSWORD
        val WEB_SERVER_LOCALHOST_ONLY = SettingsKeys.WEB_SERVER_LOCALHOST_ONLY
        val MODE_INJECTIONS = SettingsKeys.MODE_INJECTIONS
        val LOREBOOKS = SettingsKeys.LOREBOOKS
        val QUICK_MESSAGES = SettingsKeys.QUICK_MESSAGES
        val BACKUP_REMINDER_CONFIG = SettingsKeys.BACKUP_REMINDER_CONFIG
        val LAUNCH_COUNT = SettingsKeys.LAUNCH_COUNT
        val SPONSOR_ALERT_DISMISSED_AT = SettingsKeys.SPONSOR_ALERT_DISMISSED_AT
        val WORKSPACE_ENV_VARS = SettingsKeys.WORKSPACE_ENV_VARS
        val WORKSPACE_ENV_PRIVACY_MODE = SettingsKeys.WORKSPACE_ENV_PRIVACY_MODE
        val BACKUP_PASSWORD = SettingsKeys.BACKUP_PASSWORD
        val SUBAGENT = SettingsKeys.SUBAGENT

        // Uses the same DataStore singleton without starting settings flows or requiring Koin.
        internal suspend fun restoreBeforeInitialization(context: Context, settings: Settings, launchCount: Int) {
            require(!settings.init) { "Cannot restore uninitialized settings" }
            // 启动次数和设置在同一次写入里落盘
            context.settingsStore.edit { preferences ->
                preferences[LAUNCH_COUNT] = launchCount
                preferences.putSettings(settings.normalized())
            }
        }
    }

    // 读取失败时绝不能回退为空配置, 否则默认值会被当成用户数据写回, 覆盖全部设置
    // 偶发 IO 错误重试, 仍失败则向上抛出 (文件损坏由 corruptionHandler 处理)
    private val preferencesFlow = dataStore.data
        .retryWhen { cause, attempt ->
            val shouldRetry = cause is IOException && cause !is CorruptionException && attempt < READ_MAX_RETRIES
            if (shouldRetry) {
                Log.w(TAG, "Failed to read settings, retrying (${attempt + 1}/$READ_MAX_RETRIES)", cause)
                delay((100L shl attempt.toInt()).milliseconds)
            }
            shouldRetry
        }

    private val state = MutableStateFlow(Settings.dummy())

    /** 当前设置。加载完成前是 [Settings.dummy]，需要真实设置时用 [awaitLoaded]。 */
    val settingsFlow: StateFlow<Settings> = state.asStateFlow()

    /** 等启动时的读盘完成后返回当前设置，不会返回 [Settings.dummy]。已经加载完时直接返回。 */
    suspend fun awaitLoaded(): Settings = state.first { !it.init }

    private val stateLock = Any()

    // 已经落盘的那一份，只在持有 persistMutex 时读写。
    // 启动后第一次写入前是 null，那一次整份写入：读盘时规整过、补出来的值要固定到盘上，不能只留在内存里
    private var persisted: Settings? = null
    private val persistMutex = Mutex()

    init {
        // 整份设置的 JSON 解码很重，不能放在主线程
        scope.launch(Dispatchers.Default) {
            state.value = try {
                preferencesFlow.first().toSettings().normalized()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                // 读不出设置就不能带着占位值继续运行：界面上是一份默认设置，而任何修改都落不了盘
                Log.e(TAG, "Failed to load settings", e)
                Runtime.getRuntime().halt(1)
                throw e
            }
        }
    }

    // 启动次数每次启动都会变，不放进 Settings，否则刚进入应用所有读取设置的界面就要重组一遍
    val launchCountFlow: Flow<Int> = preferencesFlow
        .map { preferences -> preferences[LAUNCH_COUNT] ?: 0 }
        .distinctUntilChanged()

    /**
     * 基于最新的设置做修改，返回时修改已经落盘。
     *
     * [fn] 拿到的一定是最新值，并发的修改不会互相覆盖。修改在调用线程上立即生效（[settingsFlow] 马上能读到），
     * 落盘在后台进行，调用方中途被取消也会写完。
     *
     * 没有「传入整份设置」的版本：界面手里的那份可能已经过时，整份写回会盖掉这期间别处的修改。
     */
    suspend fun update(fn: (Settings) -> Settings) {
        // 加载完成前的修改等真实设置出来再应用。已加载时这里不能挂起：输入框、slider 依赖修改同步生效
        if (state.value.init) awaitLoaded()
        synchronized(stateLock) {
            val updated = fn(state.value)
            if (updated.init) {
                Log.w(TAG, "Cannot update dummy settings")
                return
            }
            // 规整会重建提供商、助手等对象，而界面按引用判断它们有没有变：规整没改动任何东西时保留传入的实例
            val normalized = updated.normalized()
            state.value = if (normalized == updated) updated else normalized
        }
        persist()
    }

    // 连续修改只写最新的一份：排队等锁的调用拿到锁时，它的修改多半已经被前一次写盘带上了。
    // 不跟着调用方取消：页面关闭（viewModelScope 取消）时修改已经在内存里生效，不能只差落盘这一步。
    // DataStore 在调用方的上下文里执行编码，所以要在这里切到后台线程
    private suspend fun persist() {
        withContext(NonCancellable + Dispatchers.Default) {
            persistMutex.withLock {
                val latest = state.value
                val base = persisted
                if (latest !== base) {
                    dataStore.edit { preferences -> preferences.putSettings(latest, base) }
                    persisted = latest
                }
            }
        }
    }

    /**
     * 盘上占用不小于 [minChars] 个字符的字段：key 名和字符数，从大到小。
     *
     * 只看盘上的原始字符串长度，不做解码，给安全模式找出撑爆内存的数据用。
     */
    fun largeStoredFieldsFlow(minChars: Int): Flow<List<Pair<String, Int>>> = preferencesFlow
        .map { preferences ->
            SETTINGS_FIELDS
                .mapNotNull { field -> (preferences[field.key] as? String)?.let { field.key.name to it.length } }
                .filter { (_, chars) -> chars >= minChars }
                .sortedByDescending { (_, chars) -> chars }
        }
        .distinctUntilChanged()

    /** 把 [keyName] 对应的字段恢复成默认值，返回时已经落盘。认不出的 key 不做任何事。 */
    suspend fun resetStoredField(keyName: String) {
        val field = SETTINGS_FIELDS.find { it.key.name == keyName } ?: return
        update { field.reset(it) }
    }

    // 只原子地修改单个 key，不经过 Settings
    suspend fun incrementLaunchCount(): Int {
        var count = 0
        dataStore.edit { preferences ->
            count = (preferences[LAUNCH_COUNT] ?: 0) + 1
            preferences[LAUNCH_COUNT] = count
        }
        return count
    }

    suspend fun setLaunchCount(count: Int) {
        dataStore.edit { preferences -> preferences[LAUNCH_COUNT] = count }
    }

    /** 切换当前选中的助手。 */
    suspend fun selectAssistant(assistantId: Uuid) {
        update { it.copy(assistantId = assistantId) }
    }

    private suspend fun updateAssistant(assistantId: Uuid, transform: (Assistant) -> Assistant) {
        update { settings ->
            settings.copy(
                assistants = settings.assistants.map { assistant ->
                    if (assistant.id == assistantId) transform(assistant) else assistant
                }
            )
        }
    }

    suspend fun updateAssistantModel(assistantId: Uuid, modelId: Uuid) {
        updateAssistant(assistantId) { it.copy(chatModelId = modelId) }
    }

    suspend fun updateAssistantReasoningLevel(assistantId: Uuid, reasoningLevel: ReasoningLevel) {
        updateAssistant(assistantId) { it.copy(reasoningLevel = reasoningLevel) }
    }

    suspend fun updateAssistantWebSearch(assistantId: Uuid, enabled: Boolean) {
        updateAssistant(assistantId) { it.copy(enableWebSearch = enabled) }
    }

    suspend fun updateAssistantMcpServers(assistantId: Uuid, mcpServers: Set<Uuid>) {
        updateAssistant(assistantId) { it.copy(mcpServers = mcpServers) }
    }

    suspend fun updateAssistantInjections(
        assistantId: Uuid,
        modeInjectionIds: Set<Uuid>,
        lorebookIds: Set<Uuid>,
        quickMessageIds: Set<Uuid> = emptySet(),
    ) {
        updateAssistant(assistantId) {
            it.copy(
                modeInjectionIds = modeInjectionIds,
                lorebookIds = lorebookIds,
                quickMessageIds = quickMessageIds,
            )
        }
    }
}
