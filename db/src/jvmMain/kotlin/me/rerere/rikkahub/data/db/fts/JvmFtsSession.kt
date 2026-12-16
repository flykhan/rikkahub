package me.rerere.rikkahub.data.db.fts

import androidx.room.PooledConnection
import androidx.room.immediateTransaction
import androidx.room.useWriterConnection
import androidx.sqlite.SQLiteStatement
import me.rerere.rikkahub.data.db.AppDatabase

/**
 * 桌面侧驱动适配：Room 的 `PooledConnection`（底下是 sqlite-bundled）。
 *
 * KMP 版 Room 没有 room-ktx 的 `withTransaction`（那个只有 Android 变体），
 * 等价物是 `useWriterConnection` + `immediateTransaction`，
 * 它给的 `TransactionScope` 就是一个 `PooledConnection`，语句通过 `usePrepared` 执行。
 */
class DesktopFtsDriver(private val database: AppDatabase) : FtsDriver {
    override suspend fun <R> withWriterSession(block: suspend (FtsSession) -> R): R =
        database.useWriterConnection { transactor ->
            transactor.immediateTransaction { block(JvmFtsSession(this)) }
        }
}

/**
 * 桌面侧 session：`androidx.sqlite` 的参数绑定是 **1 基**下标，这里统一转过去。
 */
class JvmFtsSession(private val connection: PooledConnection) : FtsSession {
    override suspend fun exec(sql: String, args: Array<Any?>?) {
        connection.usePrepared(sql) { statement ->
            statement.bind(args)
            statement.step()
        }
    }

    override suspend fun <R> query(sql: String, args: Array<Any?>?, mapper: (FtsRow) -> R): List<R> =
        connection.usePrepared(sql) { statement ->
            statement.bind(args)
            val result = ArrayList<R>()
            while (statement.step()) {
                result.add(
                    mapper(
                        object : FtsRow {
                            override fun getString(index: Int): String? =
                                if (statement.isNull(index)) null else statement.getText(index)

                            override fun getLong(index: Int): Long = statement.getLong(index)
                        }
                    )
                )
            }
            result
        }

    private fun SQLiteStatement.bind(args: Array<Any?>?) {
        args ?: return
        args.forEachIndexed { index, value ->
            val position = index + 1
            when (value) {
                null -> bindNull(position)
                is String -> bindText(position, value)
                is Int -> bindLong(position, value.toLong())
                is Long -> bindLong(position, value)
                is Boolean -> bindLong(position, if (value) 1L else 0L)
                else -> bindText(position, value.toString())
            }
        }
    }
}

/**
 * 桌面的分词方言：FTS5 自带的 `unicode61` 与内置 `snippet()`。
 *
 * 与安卓的差距：没有 `simple_query` 的拼音展开与同音匹配，英文/数字只做前缀匹配。
 * 中文按字切分，配合 [buildFtsMatchQuery] 的 NEAR 仍然够用。
 */
object TrigramFtsDialect : FtsDialect {
    override val tokenizer: String = "trigram"
    override val snippetExpr: String = "snippet(message_fts, 0, '[', ']', '...', 30)"

    /**
     * trigram 分词器把每个三字符滑窗都建进索引，所以引号包住的词就是**子串**匹配，
     * 中文不用分词、也不用 NEAR 凑近义——这正是桌面上最省事的中文搜索方案。
     * 代价是少于 3 个码点的词它搜不了（返回 null，由调用方退化成 LIKE）。
     */
    override suspend fun matchQuery(session: FtsSession, keyword: String): String? {
        val terms = keyword.trim().split(' ').filter { it.isNotBlank() }
        if (terms.isEmpty()) return null
        if (terms.any { it.splitCodePoints().size < 3 }) return null
        // 引号在 FTS 查询串里是语法字符，先转义
        return terms.joinToString(" AND ") { "\"${it.replace("\"", "\"\"")}\"" }
    }
}

/** 打开库时建索引表。 */
suspend fun createMessageFtsTables(database: AppDatabase) {
    DesktopFtsDriver(database).withWriterSession { it.ensureFtsTables(TrigramFtsDialect) }
}
