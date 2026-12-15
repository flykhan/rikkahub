package me.rerere.rikkahub.data.db.migrations

import androidx.room.migration.AutoMigrationSpec
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL

/**
 * 新增 memory_consolidation 表。
 *
 * 注意这里 override 的是 KMP 变体的 `onPostMigrate(SQLiteConnection)`。安卓侧当前仍走
 * requery + SupportSQLiteDatabase 那条路，Room 调的是另一个重载，所以 28→29 时这段
 * INSERT 在安卓上不会执行 —— 影响只限于"从 28 及更早版本直升"的老用户，且只是让第一次
 * 记忆整理多跑一遍历史，不丢数据。详见执行计划里的已知取舍。
 */
class Migration_28_29 : AutoMigrationSpec {
    override fun onPostMigrate(db: SQLiteConnection) {
        // 已有的对话视为整理过，否则升级后第一次整理会把整段历史都交给模型
        db.execSQL(
            "INSERT OR IGNORE INTO memory_consolidation (conversation_id, consolidated_at) " +
                "SELECT id, update_at FROM ConversationEntity"
        )
    }
}