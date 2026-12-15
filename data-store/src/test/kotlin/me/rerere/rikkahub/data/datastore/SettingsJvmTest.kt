package me.rerere.rikkahub.data.datastore

import androidx.datastore.preferences.core.emptyPreferences
import me.rerere.rikkahub.utils.JsonInstant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 这些测试跑在纯 JVM 上（`./gradlew :data-store:test`），证明配置层真的离开了 Android：
 * 同一个 Settings、同一张键名表，桌面和手机能写出字节一致的 preferences。
 */
class SettingsJvmTest {
    @Test
    fun `default settings can round trip through json`() {
        // 注意：这里比的是「编码后的 JSON 稳定」，不是 data class 的 equals。
        // Settings 上有 @Transient 字段（如 init），它们本来就不进 wire format，
        // 解码回来后是默认值而不是原值 —— 用 equals 断言会假失败。
        val settings = Settings()
        val json = JsonInstant.encodeToString(settings)
        val back = JsonInstant.decodeFromString<Settings>(json)
        assertEquals(json, JsonInstant.encodeToString(back))
    }

    @Test
    fun `default theme id matches the sakura preset`() {
        // Settings.themeId 的默认值原来是 PresetThemes[0].id（Compose 才能拿到），
        // 搬进纯 JVM 层后改成字面量，这里的断言就是防止它悄悄漂走。
        assertEquals("sakura", Settings().themeId)
    }

    @Test
    fun `default settings carry built in assistants`() {
        val settings = Settings()
        assertTrue(settings.assistants.isNotEmpty(), "内置助手不该为空")
        assertEquals(DEFAULT_ASSISTANT_ID, settings.assistants.first().id)
    }

    @Test
    fun `settings survive a preferences round trip`() {
        // Preferences 是 DataStore 的落盘形状：能在这里写进去再读出来，说明桌面端的
        // SettingsStore 只要换个"文件在哪"，键名和编解码逻辑可以直接复用。
        val settings = Settings().copy(themeId = "ocean", developerMode = true)
        val prefs = emptyPreferences().toMutablePreferences().apply { putSettings(settings) }
        val restored = prefs.toPreferences().toSettings()

        assertEquals("ocean", restored.themeId)
        assertTrue(restored.developerMode)
        assertEquals(settings.assistants.map { it.id }, restored.assistants.map { it.id })
    }

    @Test
    fun `normalization fills in the built in provider flags`() {
        val settings = Settings()
        val normalized = settings.copy(providers = settings.providers.map { it.copyProvider(builtIn = false) })
            .withBuiltInDefaults()
        assertTrue(normalized.providers.any { it.builtIn }, "内置提供商应被还原为 builtIn")
    }
}
