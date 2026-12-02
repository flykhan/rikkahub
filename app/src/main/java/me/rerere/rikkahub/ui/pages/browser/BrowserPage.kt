package me.rerere.rikkahub.ui.pages.browser

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.ArrowTurnBackward
import me.rerere.hugeicons.stroke.BookOpen01
import me.rerere.hugeicons.stroke.Cancel01
import me.rerere.hugeicons.stroke.Clock01
import me.rerere.hugeicons.stroke.CloudDownload
import me.rerere.hugeicons.stroke.Earth
import me.rerere.hugeicons.stroke.MagicWand01
import me.rerere.hugeicons.stroke.PlusSign
import me.rerere.hugeicons.stroke.Settings03
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.ui.theme.CustomColors
import me.rerere.ui.toast.ToastType
import me.rerere.ui.webview.WebView
import me.rerere.ui.webview.rememberWebViewState

/**
 * 内置浏览器。布局参考 Kelivo：
 * 未打开页面时是「大标题 + 收藏 + 地址框」的首页，底部固定一条圆形地址栏工具条，
 * 更多菜单里放标签页、历史、下载、让 AI 处理此页、关闭。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BrowserPage() {
    val state = rememberWebViewState(url = "about:blank")
    val navController = LocalNavController.current
    val toaster = LocalToaster.current
    val clipboard = LocalClipboardManager.current

    var address by remember { mutableStateOf("") }
    var hasPage by remember { mutableStateOf(false) }
    var showMenu by remember { mutableStateOf(false) }
    val history = remember { mutableStateListOf<String>() }

    LaunchedEffect(state.currentUrl) {
        val url = state.currentUrl
        if (!url.isNullOrBlank() && url != "about:blank") {
            address = url
            hasPage = true
            if (history.lastOrNull() != url) history.add(url)
        }
    }

    fun open(raw: String) {
        val url = normalizeAddress(raw)
        state.loadUrl(url)
        address = url
        hasPage = true
    }

    Scaffold(
        bottomBar = {
            Surface(tonalElevation = 3.dp, color = MaterialTheme.colorScheme.surface) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    IconButton(
                        onClick = { state.goBack() },
                        enabled = hasPage && state.canGoBack,
                    ) {
                        Icon(HugeIcons.ArrowTurnBackward, contentDescription = "后退")
                    }
                    OutlinedTextField(
                        value = address,
                        onValueChange = { address = it },
                        modifier = Modifier.weight(1f),
                        singleLine = true,
                        placeholder = { Text("搜索或输入网址", style = MaterialTheme.typography.bodySmall) },
                        textStyle = MaterialTheme.typography.bodySmall,
                        leadingIcon = {
                            Icon(
                                imageVector = HugeIcons.Earth,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                        },
                        trailingIcon = {
                            IconButton(onClick = { if (hasPage) state.reload() else open(address) }) {
                                Text("⟳", style = MaterialTheme.typography.titleMedium)
                            }
                        },
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                        keyboardActions = KeyboardActions(onGo = { open(address) }),
                    )
                    IconButton(onClick = { showMenu = true }) {
                        Text("⋯", style = MaterialTheme.typography.titleLarge)
                    }
                }
            }
        }
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            if (hasPage) {
                Column(modifier = Modifier.fillMaxSize()) {
                    if (state.isLoading) {
                        LinearProgressIndicator(
                            progress = { state.loadingProgress },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    WebView(
                        state = state,
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                    )
                }
            } else {
                BrowserHome(
                    history = history,
                    onOpen = { open(it) },
                )
            }
        }
    }

    if (showMenu) {
        ModalBottomSheet(onDismissRequest = { showMenu = false }) {
            Column(modifier = Modifier.padding(bottom = 24.dp)) {
                BrowserMenuItem("新建标签页", HugeIcons.PlusSign) {
                    showMenu = false
                    state.loadUrl("about:blank")
                    hasPage = false
                    address = ""
                }
                BrowserMenuItem(
                    "历史记录",
                    HugeIcons.Clock01,
                    supporting = if (history.isEmpty()) "还没有访问记录" else "${history.size} 条记录",
                ) {
                    showMenu = false
                    if (history.isEmpty()) {
                        toaster.show("还没有访问记录")
                    } else {
                        // 直接回到最近一条记录
                        open(history.last())
                    }
                }
                BrowserMenuItem("下载", HugeIcons.CloudDownload, supporting = "暂不支持网页下载") {
                    showMenu = false
                    toaster.show("暂不支持网页下载", type = ToastType.Warning)
                }
                BrowserMenuItem("让 AI 处理此页", HugeIcons.MagicWand01) {
                    showMenu = false
                    if (address.isBlank()) {
                        toaster.show("先打开一个页面", type = ToastType.Warning)
                    } else {
                        clipboard.setText(AnnotatedString(address))
                        toaster.show("已复制网页地址，回到对话里让 AI 处理", type = ToastType.Success)
                    }
                }
                BrowserMenuItem("关闭浏览器", HugeIcons.Cancel01) {
                    showMenu = false
                    navController.popBackStack()
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 16.dp, start = 24.dp, end = 24.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                ) {
                    BrowserMenuFooter(
                        icon = HugeIcons.BookOpen01,
                        label = "标签页 (${if (hasPage) 1 else 0})",
                    )
                    BrowserMenuFooter(icon = HugeIcons.BookOpen01, label = "书签")
                    BrowserMenuFooter(icon = HugeIcons.Settings03, label = "浏览器设置")
                }
            }
        }
    }
}

@Composable
private fun BrowserHome(
    history: List<String>,
    onOpen: (String) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Spacer(Modifier.height(48.dp))
        Text(
            text = "RikkaHub+",
            style = MaterialTheme.typography.displaySmall,
            fontWeight = FontWeight.Bold,
        )
        Text(
            text = "个人收藏",
            style = MaterialTheme.typography.titleMedium,
        )
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(
                    imageVector = HugeIcons.BookOpen01,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = "收藏的网站会显示在这里。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                TextButton(onClick = { onOpen("") }) {
                    Text("搜索或输入网址")
                }
            }
        }

        if (history.isNotEmpty()) {
            Text("最近访问", style = MaterialTheme.typography.titleMedium)
            history.takeLast(5).reversed().forEach { url ->
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onOpen(url) }
                ) {
                    Text(
                        text = url,
                        modifier = Modifier.padding(16.dp),
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                    )
                }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun BrowserMenuItem(
    title: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    supporting: String? = null,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 24.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Icon(imageVector = icon, contentDescription = null)
        Column {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            supporting?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun BrowserMenuFooter(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(imageVector = icon, contentDescription = null, modifier = Modifier.size(22.dp))
        Text(label, style = MaterialTheme.typography.labelSmall)
    }
}

private fun normalizeAddress(raw: String): String {
    val trimmed = raw.trim()
    return when {
        trimmed.isEmpty() -> "https://www.bing.com"
        trimmed.startsWith("http://") || trimmed.startsWith("https://") || trimmed.startsWith("about:") ->
            trimmed
        trimmed.contains('.') && !trimmed.contains(' ') -> "https://$trimmed"
        else -> "https://www.bing.com/search?q=${java.net.URLEncoder.encode(trimmed, "UTF-8")}"
    }
}