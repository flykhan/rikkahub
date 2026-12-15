package me.rerere.rikkahub.data.db

import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO

/**
 * 桌面端的数据库入口。
 *
 * 安卓那份在 `app/src/main/java/me/rerere/rikkahub/data/db/AppDatabaseFactory.kt`，
 * 走 requery 的 openHelperFactory 好让 `libsimple.so` 提供 FTS5 的 simple 分词器；
 * 桌面没有那个 .so，改用 sqlite-bundled 驱动（库直接编进 jar）。
 *
 * @param name 数据库文件名，不带 `.db` 后缀，Room 会自己补。
 */
object DesktopDatabase {
    fun open(name: String = "rikka_hub"): AppDatabase =
        Room.databaseBuilder<AppDatabase>(name = name)
            .setDriver(BundledSQLiteDriver())
            .setQueryCoroutineContext(Dispatchers.IO)
            .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
            .build()
}
