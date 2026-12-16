package me.rerere.rikkahub.data.db.fts

/** 查询结果中一行数据的只读视图，只开放搜索真正用到的取值方法。 */
interface FtsRow {
    fun getString(index: Int): String?
    fun getLong(index: Int): Long
}

/**
 * FTS 层与具体 SQLite 驱动之间的最小接口。
 *
 * 安卓侧由 `SupportSQLiteDatabase` 实现（带 requery 的 `libsimple` 扩展），
 * 桌面侧由 sqlite-bundled 的 `PooledConnection` 实现——后者的语句执行是挂起式的，
 * 所以这里的方法全都是 `suspend`。
 */
interface FtsSession {
    suspend fun exec(sql: String, args: Array<Any?>? = null)
    suspend fun <R> query(sql: String, args: Array<Any?>? = null, mapper: (FtsRow) -> R): List<R>
}

/**
 * 把「怎么拿到一个 session」交给平台侧：安卓的库是同步的 `SupportSQLiteDatabase`，
 * 桌面的语句是挂起式的 `PooledConnection`，两者的生命周期管理不同。
 */
interface FtsDriver {
    /** 在写事务里执行，[FtsSession] 只在 block 内有效。 */
    suspend fun <R> withWriterSession(block: suspend (FtsSession) -> R): R
}

/**
 * 两端分词与高亮的方言差异。
 *
 * 安卓用 `simple`（拼音展开 + 前缀匹配 + 自定义高亮），这几样能力来自 `libsimple.so`，
 * 桌面上没有等价物，所以桌面走 `unicode61` 与 FTS5 内置的 `snippet()`：
 * 中文按字切分、英文按词切分，够用，但**拼音/同音搜索在桌面不做**。
 */
interface FtsDialect {
    /** CREATE VIRTUAL TABLE 里的 tokenize 子句，例如 `simple` 或 `unicode61`。 */
    val tokenizer: String

    /** 搜索时取高亮片段的表达式，例如 `simple_snippet(message_fts, 0, '[', ']', '...', 30)`。 */
    val snippetExpr: String

    /**
     * 把用户输入转成 MATCH 表达式；返回 null 表示这个关键词方言处理不了，
     * 由 [MessageFtsManager.search] 退化成 LIKE 查询。
     */
    suspend fun matchQuery(session: FtsSession, keyword: String): String?
}

/** 按 Unicode 码点切分，代理对保持完整。 */
internal fun String.splitCodePoints(): List<String> {
    val result = ArrayList<String>(length)
    var index = 0
    while (index < length) {
        val high = this[index]
        if (high.isHighSurrogate() && index + 1 < length && this[index + 1].isLowSurrogate()) {
            result.add(substring(index, index + 2))
            index += 2
        } else {
            result.add(high.toString())
            index += 1
        }
    }
    return result
}

/**
 * 建立消息索引表，每次打开数据库时调用。
 *
 * message_fts 是 FTS5 虚表，除 rowid 外都无法用索引定位，按会话删除会扫描全部消息；
 * 所以另用普通表 message_fts_rowid 记录每行索引属于哪个会话。
 * title / update_at 两列已不写入（标题与时间以会话表为准），保留是为了老索引不必重建。
 */
suspend fun FtsSession.ensureFtsTables(dialect: FtsDialect) {
    exec(
        """
        CREATE VIRTUAL TABLE IF NOT EXISTS message_fts USING fts5(
            text,
            node_id UNINDEXED,
            message_id UNINDEXED,
            conversation_id UNINDEXED,
            title UNINDEXED,
            update_at UNINDEXED,
            tokenize = '${dialect.tokenizer}'
        )
        """.trimIndent()
    )
    val hasRowidTable = query("SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'message_fts_rowid'") {
        it.getLong(0)
    }.isNotEmpty()
    if (hasRowidTable) return
    exec("CREATE TABLE message_fts_rowid(fts_rowid INTEGER PRIMARY KEY, conversation_id TEXT NOT NULL)")
    exec("CREATE INDEX index_message_fts_rowid_conversation_id ON message_fts_rowid(conversation_id)")
    // 旧版本建好的索引只需补上对应关系，读一遍内容表即可，不用重新分词
    exec("INSERT INTO message_fts_rowid(fts_rowid, conversation_id) SELECT rowid, conversation_id FROM message_fts")
}
