package me.rerere.rikkahub.desktop

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.putSettings
import me.rerere.rikkahub.data.datastore.toSettings
import okio.Path.Companion.toPath
import java.io.File
import java.io.IOException

/**
 * 桌面上的设置存储。
 *
 * 手机端那份（`app/.../datastore/PreferencesStore.kt`）绑着 `Context` 与
 * `preferencesDataStoreFile`，这里只把"文件在哪"换掉：键名表、编解码、
 * 五个 pb 迁移全都在 :data-store 里，一行没改。
 */
class DesktopSettingsStore(settingsFile: File) {

    private val store: DataStore<Preferences> = storeFor(settingsFile)

    val settings: Flow<Settings> = store.data
        .catch { error ->
            // 首次启动没有文件是正常的；真正的 IO 错误要暴露出去
            if (error is IOException) emit(emptyPreferences()) else throw error
        }
        .map { preferences: Preferences -> preferences.toSettings() }

    /** 写回：键名与编解码沿用 :data-store 的那套，桌面侧不另立门户。 */
    suspend fun save(settings: Settings) {
        store.edit { preferences -> preferences.putSettings(settings) }
    }

    companion object {
        /**
         * 同一个文件只允许有一个 DataStore——它内部有写队列，
         * 两个实例同时开一个文件会直接抛 `There are multiple DataStores active for the same file`。
         */
        private val stores = HashMap<String, DataStore<Preferences>>()

        private fun storeFor(settingsFile: File): DataStore<Preferences> {
            val path = settingsFile.absoluteFile
            return synchronized(stores) {
                stores.getOrPut(path.path) {
                    PreferenceDataStoreFactory.createWithPath(
                        // 桌面端不做自动纠错：坏掉的 pb 直接报出来比悄悄重置强
                        corruptionHandler = null,
                        scope = CoroutineScope(Dispatchers.IO + SupervisorJob()),
                    ) {
                        path.parentFile?.mkdirs()
                        // datastore 1.3 的 createWithPath 要的是 okio.Path，不是 java.nio 的
                        path.absolutePath.toPath()
                    }
                }
            }
        }
    }
}
