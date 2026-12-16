package me.rerere.rikkahub.data.db.fts

import androidx.room.withTransaction
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.runBlocking
import me.rerere.rikkahub.data.db.AppDatabase

/**
 * 安卓侧驱动适配：requery 的 `SupportSQLiteDatabase`（带 `libsimple` 扩展）。
 *
 * 用 `withTransaction` 包一层，与改造前 `MessageFtsManager` 自带的事务行为一致；
 * 索引本身是自愈的（下次保存会补上），事务只用来避免中途失败留下半份索引。
 */
class AndroidFtsDriver(private val database: AppDatabase) : FtsDriver {
    override suspend fun <R> withWriterSession(block: suspend (FtsSession) -> R): R =
        database.withTransaction { block(AndroidFtsSession(database.openHelper.writableDatabase)) }
}

class AndroidFtsSession(private val database: SupportSQLiteDatabase) : FtsSession {
    override suspend fun exec(sql: String, args: Array<Any?>?) {
        database.execSQL(sql, args ?: emptyArray())
    }

    override suspend fun <R> query(sql: String, args: Array<Any?>?, mapper: (FtsRow) -> R): List<R> {
        val result = ArrayList<R>()
        database.query(sql, args ?: emptyArray()).use { cursor ->
            while (cursor.moveToNext()) {
                result.add(
                    mapper(
                        object : FtsRow {
                            override fun getString(index: Int): String? = cursor.getString(index)
                            override fun getLong(index: Int): Long = cursor.getLong(index)
                        }
                    )
                )
            }
        }
        return result
    }
}

/**
 * 安卓的分词方言：`simple` 由 `libsimple.so` 提供（拼音展开、前缀匹配、`simple_snippet` 高亮）。
 * **不能换掉**——换了之后用户既有库里的 FTS 表会报 `no such tokenizer: simple`。
 */
object SimpleFtsDialect : FtsDialect {
    override val tokenizer: String = "simple"
    override val snippetExpr: String = "simple_snippet(message_fts, 0, '[', ']', '...', 30)"

    override suspend fun matchQuery(session: FtsSession, keyword: String): String? {
        // simple_query 是 libsimple 提供的 SQL 函数（拼音展开 + 前缀匹配），得先算好再拼查询串
        val ascii = asciiRuns(keyword).associateWith { text ->
            session.query("SELECT simple_query(?)", arrayOf(text)) { it.getString(0) }.firstOrNull().orEmpty()
        }
        return buildFtsMatchQuery(keyword) { ascii[it].orEmpty() }
    }
}

/**
 * 打开库时建索引表。Room 的 `onOpen` 回调是同步的，这里直接阻塞——
 * 建表语句本身是同步执行，没有跨线程调度，不会卡住回调线程。
 */
fun createMessageFtsTables(database: SupportSQLiteDatabase) {
    runBlocking { AndroidFtsSession(database).ensureFtsTables(SimpleFtsDialect) }
}
