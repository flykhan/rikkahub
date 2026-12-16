package me.rerere.rikkahub.data.db.fts

import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.model.Conversation
import kotlin.time.Instant

data class MessageSearchResult(
    val nodeId: String,
    val messageId: String,
    val conversationId: String,
    val title: String,
    val updateAt: Instant,
    val snippet: String,
)

enum class MessageSearchSort(val orderBy: String) {
    RELEVANCE("message_fts.rank, conversation.update_at DESC"),
    NEWEST_FIRST("conversation.update_at DESC, message_fts.rank"),
    OLDEST_FIRST("conversation.update_at ASC, message_fts.rank"),
}

/**
 * 消息全文索引。两端共用同一套逻辑，差异只在 [FtsSession]（驱动）与 [FtsDialect]（分词方言）。
 */
class MessageFtsManager(
    private val driver: FtsDriver,
    private val dialect: FtsDialect,
) {
    /** 每次打开库时调用，建表是幂等的。 */
    suspend fun ensureTables() = driver.withWriterSession { it.ensureFtsTables(dialect) }

    /**
     * 增量更新会话的索引：只重写新增或内容变了的消息，删掉已不存在的消息。
     * 每次保存会话都会调用，长会话里大部分消息没变，不必整份删掉重新分词。
     */
    suspend fun indexConversation(conversation: Conversation) = driver.withWriterSession { session ->
        val conversationId = conversation.id.toString()
        val indexed = HashMap<String, IndexedMessage>()
        val stale = mutableListOf<Long>()
        val rows = session.query(
            """
            SELECT f.rowid, f.node_id, f.message_id, f.text
            FROM message_fts_rowid AS r JOIN message_fts AS f ON f.rowid = r.fts_rowid
            WHERE r.conversation_id = ?
            """.trimIndent(),
            arrayOf(conversationId),
        ) { row ->
            IndexedMessage(row.getLong(0), row.getString(1).orEmpty(), row.getString(3).orEmpty())
                .also { it.messageId = row.getString(2).orEmpty() }
        }
        rows.forEach { row -> if (indexed.putIfAbsent(row.messageId, row) != null) stale.add(row.rowid) }
        conversation.messageNodes.forEach { node ->
            val nodeId = node.id.toString()
            node.messages.forEach { message ->
                val text = message.extractFtsText()
                val existing = indexed.remove(message.id.toString())
                if (existing != null && existing.nodeId == nodeId && existing.text == text) return@forEach
                existing?.let { stale.add(it.rowid) }
                if (text.isNotBlank()) {
                    session.exec(
                        "INSERT INTO message_fts(text, node_id, message_id, conversation_id) VALUES (?, ?, ?, ?)",
                        arrayOf(text, nodeId, message.id.toString(), conversationId),
                    )
                    session.exec(
                        "INSERT OR REPLACE INTO message_fts_rowid(fts_rowid, conversation_id) VALUES (last_insert_rowid(), ?)",
                        arrayOf(conversationId),
                    )
                }
            }
        }
        indexed.values.forEach { stale.add(it.rowid) }
        stale.forEach { rowid ->
            session.exec("DELETE FROM message_fts WHERE rowid = ?", arrayOf(rowid))
            session.exec("DELETE FROM message_fts_rowid WHERE fts_rowid = ?", arrayOf(rowid))
        }
    }

    suspend fun deleteConversation(conversationId: String) = driver.withWriterSession { session ->
        session.exec(
            "DELETE FROM message_fts WHERE rowid IN (SELECT fts_rowid FROM message_fts_rowid WHERE conversation_id = ?)",
            arrayOf(conversationId),
        )
        session.exec("DELETE FROM message_fts_rowid WHERE conversation_id = ?", arrayOf(conversationId))
    }

    suspend fun deleteAll() = driver.withWriterSession { session ->
        session.exec("DELETE FROM message_fts")
        session.exec("DELETE FROM message_fts_rowid")
    }

    suspend fun search(
        keyword: String,
        sort: MessageSearchSort = MessageSearchSort.RELEVANCE,
        // 只搜这些助手的对话，null 表示不限
        assistantIds: Collection<String>? = null,
    ): List<MessageSearchResult> = driver.withWriterSession { session ->
        if (assistantIds != null && assistantIds.isEmpty()) return@withWriterSession emptyList()
        if (keyword.isBlank()) return@withWriterSession emptyList()
        val matchQuery = dialect.matchQuery(session, keyword)
        // MATCH 走索引；方言处理不了的关键词（桌面上不足 3 个字的词）退化成整表扫描的 LIKE
        val filter = if (matchQuery != null) {
            "message_fts.text MATCH ?"
        } else {
            "message_fts.text LIKE ? ESCAPE '\\'"
        }
        val filterArg = matchQuery ?: "%${keyword.trim().escapeLike()}"
        val assistantFilter = if (assistantIds != null) {
            "AND conversation.assistant_id IN (${assistantIds.joinToString { "?" }})"
        } else {
            ""
        }
        // 标题和更新时间以会话表为准：改标题、发消息都不用改写索引
        session.query(
            """
            SELECT message_fts.node_id, message_fts.message_id, message_fts.conversation_id,
                   conversation.title, conversation.update_at,
                   ${dialect.snippetExpr} AS snippet
            FROM message_fts
            JOIN conversationentity AS conversation ON conversation.id = message_fts.conversation_id
            WHERE $filter
            $assistantFilter
            ORDER BY ${sort.orderBy}
            LIMIT 50
            """.trimIndent(),
            arrayOf(filterArg, *assistantIds.orEmpty().toTypedArray()),
        ) { row ->
            MessageSearchResult(
                nodeId = row.getString(0).orEmpty(),
                messageId = row.getString(1).orEmpty(),
                conversationId = row.getString(2).orEmpty(),
                title = row.getString(3).orEmpty(),
                updateAt = Instant.fromEpochMilliseconds(row.getLong(4)),
                snippet = row.getString(5).orEmpty(),
            )
        }
    }
}

/** LIKE 里的通配符要转义，用户搜 "100%" 不该变成前缀匹配。 */
private fun String.escapeLike(): String =
    replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")

private class IndexedMessage(val rowid: Long, val nodeId: String, val text: String) {
    var messageId: String = ""
}

internal val QUERY_RUN = Regex("[A-Za-z0-9]+|[^\\sA-Za-z0-9]+")

/** 关键词里的英文/数字段（要交给方言的 SQL 函数处理，得先在挂起上下文里算好）。 */
internal fun asciiRuns(keyword: String): List<String> =
    QUERY_RUN.findAll(keyword).map { it.value }.filter { it.first().isAsciiLetterOrDigit() }.toList()

// 中文片段各字之间最多允许夹几个额外的字（如标点、"的"），再大就容易把散落各处的字也算作命中
private const val CJK_NEAR_SLACK = 2

/**
 * 把搜索词拼成 FTS5 查询，各段之间用 AND 连接：
 * 关键词怎么拼由 [FtsDialect.matchQuery] 决定（安卓走 simple_query，支持拼音与前缀匹配）；
 * 索引按单字切分中文，所以中文等连续片段拆成单字，用 NEAR 要求它们挨得足够近，
 * 效果接近按词匹配，又不需要分词词典。
 * 没有可搜索的内容时返回 null。
 */
internal fun buildFtsMatchQuery(keyword: String, asciiQuery: (String) -> String): String? {
    val terms = QUERY_RUN.findAll(keyword).mapNotNull { match ->
        val text = match.value
        val term = if (text.first().isAsciiLetterOrDigit()) asciiQuery(text) else nearQuery(text)
        term.takeIf { it.isNotBlank() }
    }.toList()
    return terms.takeIf { it.isNotEmpty() }?.joinToString(" AND ")
}

private fun nearQuery(text: String): String {
    // 按码点切分：emoji 之类是代理对，按 Char 切会拆成两个半字符，查询直接失效
    val chars = text.splitCodePoints().map { "\"${it.replace("\"", "\"\"")}\"" }
    if (chars.size == 1) return chars.single()
    return "NEAR(${chars.joinToString(" ")}, ${chars.size - 2 + CJK_NEAR_SLACK})"
}

private fun Char.isAsciiLetterOrDigit(): Boolean = this in 'a'..'z' || this in 'A'..'Z' || this in '0'..'9'

private fun UIMessage.extractFtsText(): String =
    parts.filterIsInstance<UIMessagePart.Text>()
        .joinToString("\n") { it.text }
        .take(10_000)
