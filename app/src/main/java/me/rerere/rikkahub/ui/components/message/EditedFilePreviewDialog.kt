package me.rerere.rikkahub.ui.components.message

import android.content.ClipData
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.rerere.bettertext.highlight.HighlightTextColorPalette
import me.rerere.bettertext.highlight.rememberHighlightedCode
import me.rerere.bettertext.text.BetterText
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.ArrowDown01
import me.rerere.hugeicons.stroke.ArrowUp01
import me.rerere.hugeicons.stroke.Cancel01
import me.rerere.hugeicons.stroke.Copy01
import me.rerere.hugeicons.stroke.Search01
import me.rerere.rikkahub.data.repository.WorkspaceRepository
import me.rerere.rikkahub.ui.components.richtext.SelectableContent
import me.rerere.rikkahub.ui.theme.AtomOneDarkPalette
import me.rerere.rikkahub.ui.theme.AtomOneLightPalette
import me.rerere.rikkahub.ui.theme.JetbrainsMono
import me.rerere.rikkahub.ui.theme.LocalDarkMode
import org.koin.compose.koinInject
import java.io.ByteArrayOutputStream
import java.util.Locale

/** 预览读取上限：超过就不读，文件还是可以用导出/分享拿走 */
private const val MAX_PREVIEW_BYTES = 2L * 1024 * 1024

/** 判断是不是二进制文件时只看开头这么多字节 */
private const val BINARY_SNIFF_BYTES = 8000

/** 扩展名 → highlight.js 风格的语言名；认不出的按纯文本显示 */
private val LANGUAGE_BY_EXTENSION = mapOf(
    "kt" to "kotlin", "kts" to "kotlin",
    "java" to "java",
    "py" to "python",
    "js" to "javascript", "mjs" to "javascript", "cjs" to "javascript", "jsx" to "javascript",
    "ts" to "typescript", "tsx" to "typescript",
    "json" to "json", "jsonc" to "json",
    "sh" to "bash", "bash" to "bash", "zsh" to "bash",
    "html" to "xml", "htm" to "xml", "xml" to "xml", "svg" to "xml",
    "css" to "css", "scss" to "scss", "less" to "less",
    "md" to "markdown", "markdown" to "markdown",
    "yml" to "yaml", "yaml" to "yaml",
    "c" to "c", "h" to "c",
    "cpp" to "cpp", "cc" to "cpp", "cxx" to "cpp", "hpp" to "cpp",
    "go" to "go",
    "rs" to "rust",
    "sql" to "sql",
    "php" to "php",
    "rb" to "ruby",
    "swift" to "swift",
    "dart" to "dart",
    "lua" to "lua",
    "pl" to "perl",
    "r" to "r",
    "groovy" to "groovy", "gradle" to "groovy",
    "ini" to "ini", "cfg" to "ini", "conf" to "ini", "toml" to "ini",
    "tex" to "latex",
    "diff" to "diff", "patch" to "diff",
)

/** 没有扩展名的常见文件 */
private val LANGUAGE_BY_FILE_NAME = mapOf(
    "dockerfile" to "dockerfile",
    "makefile" to "makefile",
)

private fun languageOfFileName(fileName: String): String {
    val lower = fileName.lowercase()
    LANGUAGE_BY_FILE_NAME[lower]?.let { return it }
    return LANGUAGE_BY_EXTENSION[lower.substringAfterLast('.', "")] ?: ""
}

private fun formatSize(bytes: Long): String = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
    else -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
}

/**
 * 「AI 改过的文件」的预览：全屏，按扩展名做语法高亮，带行号、搜索、复制全文和自动换行开关。
 *
 * 导出和分享留在原来的面板里，这里只负责看。
 */
@Composable
internal fun EditedFilePreviewDialog(
    workspaceId: String,
    path: String,
    onDismiss: () -> Unit,
) {
    val workspaceRepository: WorkspaceRepository = koinInject()
    val fileName = remember(path) { path.substringAfterLast('/') }
    val language = remember(fileName) { languageOfFileName(fileName) }

    var loading by remember { mutableStateOf(true) }
    var failure by remember { mutableStateOf<String?>(null) }
    var content by remember { mutableStateOf<String?>(null) }
    var sizeBytes by remember { mutableStateOf(0L) }

    LaunchedEffect(workspaceId, path) {
        loading = true
        failure = null
        content = null
        runCatching {
            val size = workspaceRepository.absoluteFileSize(workspaceId, path)
            sizeBytes = size
            if (size > MAX_PREVIEW_BYTES) {
                error("文件过大（${formatSize(size)}），超过 ${formatSize(MAX_PREVIEW_BYTES)} 上限，不支持预览")
            }
            val bytes = withContext(Dispatchers.IO) {
                ByteArrayOutputStream().also { out ->
                    workspaceRepository.exportAbsoluteFile(workspaceId, path, out)
                }.toByteArray()
            }
            // 含 NUL 字节就当成二进制，硬按 UTF-8 解出来全是乱码
            if (bytes.take(BINARY_SNIFF_BYTES).any { it == 0.toByte() }) {
                error("二进制文件，不支持预览")
            }
            String(bytes, Charsets.UTF_8)
        }.onSuccess {
            content = it
            loading = false
        }.onFailure {
            failure = it.message ?: "读取文件失败"
            loading = false
        }
    }

    val text = content.orEmpty()
    val lines = remember(text) { if (text.isEmpty()) emptyList() else text.lines() }

    var wrap by remember { mutableStateOf(false) }
    var searchVisible by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var currentMatch by remember { mutableStateOf(0) }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboard.current

    // 命中的行号；换了关键词就从头开始
    val matchLines = remember(lines, query) {
        if (query.isBlank()) {
            emptyList()
        } else {
            lines.mapIndexedNotNull { index, line ->
                if (line.contains(query, ignoreCase = true)) index else null
            }
        }
    }
    LaunchedEffect(matchLines) { currentMatch = 0 }
    LaunchedEffect(currentMatch, matchLines) {
        matchLines.getOrNull(currentMatch)?.let { listState.animateScrollToItem(it) }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            Column(modifier = Modifier.fillMaxSize().safeDrawingPadding()) {
                // 顶栏：关闭、文件名、搜索、复制全文
                Row(
                    modifier = Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = onDismiss) {
                        Icon(HugeIcons.Cancel01, contentDescription = "关闭")
                    }
                    Text(
                        text = fileName,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(
                        onClick = {
                            searchVisible = !searchVisible
                            if (!searchVisible) query = ""
                        }
                    ) {
                        Icon(HugeIcons.Search01, contentDescription = "搜索")
                    }
                    IconButton(
                        onClick = {
                            scope.launch {
                                clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(fileName, text)))
                            }
                        },
                        enabled = content != null,
                    ) {
                        Icon(HugeIcons.Copy01, contentDescription = "复制全文")
                    }
                }

                // 信息行：语言 · 行数 · 大小，右边是自动换行开关
                Row(
                    modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = buildString {
                            append(language.ifBlank { "纯文本" })
                            if (lines.isNotEmpty()) {
                                append(" · ")
                                append(lines.size)
                                append(" 行")
                            }
                            if (sizeBytes > 0) {
                                append(" · ")
                                append(formatSize(sizeBytes))
                            }
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = { wrap = !wrap }) {
                        Text(if (wrap) "不换行" else "自动换行")
                    }
                }

                if (searchVisible) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        TextField(
                            value = query,
                            onValueChange = { query = it },
                            singleLine = true,
                            placeholder = { Text("搜索") },
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = when {
                                query.isBlank() -> ""
                                matchLines.isEmpty() -> "无匹配"
                                else -> "${currentMatch + 1}/${matchLines.size}"
                            },
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        IconButton(
                            onClick = {
                                if (matchLines.isNotEmpty()) {
                                    currentMatch = (currentMatch - 1 + matchLines.size) % matchLines.size
                                }
                            },
                            enabled = matchLines.isNotEmpty(),
                        ) {
                            Icon(HugeIcons.ArrowUp01, contentDescription = "上一个")
                        }
                        IconButton(
                            onClick = {
                                if (matchLines.isNotEmpty()) {
                                    currentMatch = (currentMatch + 1) % matchLines.size
                                }
                            },
                            enabled = matchLines.isNotEmpty(),
                        ) {
                            Icon(HugeIcons.ArrowDown01, contentDescription = "下一个")
                        }
                    }
                }

                when {
                    loading -> {
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator()
                        }
                    }

                    failure != null -> {
                        Box(
                            modifier = Modifier.fillMaxSize().padding(24.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = failure!!,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }

                    else -> {
                        FileCodeView(
                            lines = lines,
                            language = language,
                            wrap = wrap,
                            query = query,
                            listState = listState,
                        )
                    }
                }
            }
        }
    }
}

/** 逐行高亮的文件内容：左边行号，右边代码；不换行时整列横向滚动 */
@Composable
private fun FileCodeView(
    lines: List<String>,
    language: String,
    wrap: Boolean,
    query: String,
    listState: LazyListState,
) {
    val colorPalette = if (LocalDarkMode.current) AtomOneDarkPalette else AtomOneLightPalette
    val horizontalScrollState = rememberScrollState()
    val lineNumberWidth = remember(lines.size) { lines.size.toString().length }
    val codeStyle = TextStyle(fontSize = 13.sp, lineHeight = 18.sp)
    val matchColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)

    SelectableContent {
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .then(if (wrap) Modifier else Modifier.horizontalScroll(horizontalScrollState)),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
        ) {
            itemsIndexed(lines) { index, line ->
                Row {
                    Text(
                        text = (index + 1).toString().padStart(lineNumberWidth, ' '),
                        style = codeStyle.copy(
                            fontFamily = JetbrainsMono,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f),
                        ),
                        softWrap = false,
                        modifier = Modifier.padding(end = 12.dp),
                    )
                    BetterText(
                        text = highlightedLine(line, language, colorPalette, query, matchColor),
                        style = codeStyle.merge(
                            TextStyle(
                                color = MaterialTheme.colorScheme.onSurface,
                                fontFamily = JetbrainsMono,
                                fontFeatureSettings = "'calt' 0, 'liga' 0, 'clig' 0",
                            )
                        ),
                        // 换行时按可用宽度折行；不换行时在横向滚动里宽度不受限
                        modifier = if (wrap) Modifier.weight(1f) else Modifier,
                    )
                }
            }
        }
    }
}

/** 一行的高亮结果；有搜索词时给命中的片段加底色 */
@Composable
private fun highlightedLine(
    line: String,
    language: String,
    colorPalette: HighlightTextColorPalette,
    query: String,
    matchColor: Color,
): AnnotatedString {
    val highlighted = rememberHighlightedCode(line, language, colorPalette)
    if (query.isBlank()) return highlighted
    return remember(highlighted, query, matchColor) {
        // 在高亮后的文本里找，位置一定对得上
        val text = highlighted.text
        AnnotatedString.Builder().apply {
            append(highlighted)
            var start = text.indexOf(query, 0, ignoreCase = true)
            while (start >= 0) {
                val end = (start + query.length).coerceAtMost(text.length)
                addStyle(SpanStyle(background = matchColor), start, end)
                start = text.indexOf(query, end, ignoreCase = true)
            }
        }.toAnnotatedString()
    }
}
