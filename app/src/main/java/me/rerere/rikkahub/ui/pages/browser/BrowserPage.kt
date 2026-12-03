package me.rerere.rikkahub.ui.pages.browser

import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.view.ViewGroup
import android.webkit.URLUtil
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.material3.CardDefaults
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.shape.RoundedCornerShape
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import me.rerere.hugeicons.stroke.ArrowRight01
import me.rerere.hugeicons.stroke.ArrowTurnBackward
import me.rerere.hugeicons.stroke.Book02
import me.rerere.hugeicons.stroke.Copy01
import me.rerere.hugeicons.stroke.Eraser
import me.rerere.hugeicons.stroke.Link01
import me.rerere.hugeicons.stroke.PlusSign
import me.rerere.hugeicons.stroke.Share04
import me.rerere.hugeicons.stroke.Book03
import me.rerere.hugeicons.stroke.Cancel01
import me.rerere.hugeicons.stroke.Clock01
import me.rerere.hugeicons.stroke.CloudDownload
import me.rerere.hugeicons.stroke.Earth
import me.rerere.hugeicons.stroke.MagicWand01
import me.rerere.hugeicons.stroke.Add01
import me.rerere.hugeicons.stroke.Settings03
import me.rerere.rikkahub.data.browser.BrowserBookmark
import android.webkit.CookieManager
import android.webkit.WebStorage
import me.rerere.rikkahub.data.browser.BrowserSessionState
import me.rerere.rikkahub.data.browser.BrowserStateStore
import me.rerere.rikkahub.data.browser.BrowserTabState
import me.rerere.rikkahub.data.browser.BrowserBookmarks
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.ui.toast.ToastType
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.viewinterop.AndroidView
import me.rerere.rikkahub.data.browser.BrowserAiHandoff
import me.rerere.rikkahub.data.browser.BrowserSession
import me.rerere.rikkahub.data.browser.BrowserSessionManager
import org.koin.compose.koinInject

private data class BrowserTab(
    val url: String = "about:blank",
    val title: String = "新标签页",
)

/**
 * 内置浏览器。布局参考 Kelivo：
 * 未打开页面时是大标题首页（收藏 + 最近访问），底部固定地址栏工具条，
 * 更多菜单里放标签页、历史、下载、让 AI 处理此页、关闭。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BrowserPage() {
    val browserManager: BrowserSessionManager = koinInject()
    // 和 AI 的 browser 工具是同一个 WebView：你看到的页面就是它在操作的页面
    val session: BrowserSession = remember { browserManager.session() }
    val navController = LocalNavController.current
    val toaster = LocalToaster.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    // 抓正文是异步的，防止连点两次菜单各发一遍
    var handingOff by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val bookmarks = remember { BrowserBookmarks(context) }
    val stateStore = remember { BrowserStateStore(context) }
    val savedSession = remember { stateStore.load() }
    var bookmarkList by remember { mutableStateOf(bookmarks.load()) }

    var address by remember { mutableStateOf("") }
    var hasPage by remember { mutableStateOf(false) }
    var showMenu by remember { mutableStateOf(false) }
    var showBookmarks by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }
    var showDownloads by remember { mutableStateOf(false) }
    var showTabs by remember { mutableStateOf(false) }
    var showHistory by remember { mutableStateOf(false) }
    var downloads by remember { mutableStateOf<List<Triple<String, String, Long>>>(emptyList()) }
    var searchEngine by remember { mutableStateOf(savedSession.searchEngine) }
    val history = remember {
        mutableStateListOf<String>().apply { addAll(savedSession.history.takeLast(50)) }
    }
    val tabs = remember {
        mutableStateListOf<BrowserTab>().apply {
            savedSession.tabs.forEach { add(BrowserTab(it.url, it.title)) }
            if (isEmpty()) add(BrowserTab())
        }
    }
    var currentTab by remember {
        mutableIntStateOf(savedSession.currentIndex.coerceIn(0, tabs.lastIndex))
    }

    LaunchedEffect(showDownloads) {
        if (!showDownloads) return@LaunchedEffect
        downloads = withContext(Dispatchers.IO) {
            runCatching {
                val dm = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
                val query = DownloadManager.Query()
                dm.query(query)?.use { cursor ->
                    buildList {
                        while (cursor.moveToNext()) {
                            val title = cursor.getString(
                                cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_TITLE)
                            ) ?: "未知文件"
                            val status = cursor.getInt(
                                cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)
                            )
                            val size = cursor.getLong(
                                cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)
                            )
                            val label = when (status) {
                                DownloadManager.STATUS_SUCCESSFUL -> "已完成"
                                DownloadManager.STATUS_RUNNING -> "下载中"
                                DownloadManager.STATUS_PAUSED -> "已暂停"
                                DownloadManager.STATUS_PENDING -> "等待中"
                                else -> "失败"
                            }
                            add(Triple(title, label, size))
                        }
                    }
                } ?: emptyList()
            }.getOrDefault(emptyList())
        }
    }

    // 首次进来：AI 已经导航过就跟着它，否则恢复上次的标签页
    LaunchedEffect(Unit) {
        val sessionUrl = session.url
        if (sessionUrl.isNotBlank() && sessionUrl != "about:blank") {
            address = sessionUrl
            hasPage = true
        } else {
            val tab = tabs[currentTab]
            if (tab.url != "about:blank") {
                session.loadUrl(tab.url)
                address = tab.url
                hasPage = true
            }
        }
    }

    // 下载走系统下载管理器，用户点的和 AI 触发的都从这里走
    DisposableEffect(session) {
        session.setDownloadHandler { request ->
            runCatching {
                val downloadRequest = DownloadManager.Request(Uri.parse(request.url)).apply {
                    setMimeType(request.mimeType)
                    addRequestHeader("User-Agent", request.userAgent)
                    setNotificationVisibility(
                        DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED
                    )
                    setDestinationInExternalPublicDir(
                        Environment.DIRECTORY_DOWNLOADS,
                        URLUtil.guessFileName(request.url, request.contentDisposition, request.mimeType),
                    )
                }
                val manager = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
                manager.enqueue(downloadRequest)
            }.onSuccess {
                toaster.show("已加入下载队列", type = ToastType.Success)
            }.onFailure {
                toaster.show("下载失败：${it.message}", type = ToastType.Error)
            }
        }
        onDispose { session.setDownloadHandler(null) }
    }

    // 标签页/历史/搜索引擎变化就落盘
    LaunchedEffect(tabs.toList(), currentTab, history.toList(), searchEngine) {
        stateStore.save(
            BrowserSessionState(
                tabs = tabs.map { BrowserTabState(it.url, it.title) },
                currentIndex = currentTab,
                history = history.takeLast(50),
                searchEngine = searchEngine,
            )
        )
    }

    // AI 导航、页面内跳转都会更新 session.url，地址栏和标签页跟着它走
    LaunchedEffect(session.url, session.pageTitle) {
        val url = session.url
        if (url.isNotBlank() && url != "about:blank") {
            address = url
            hasPage = true
            if (history.lastOrNull() != url) history.add(url)
            tabs[currentTab] = tabs[currentTab].copy(
                url = url,
                title = session.pageTitle.ifBlank { url },
            )
        }
    }

    fun open(raw: String) {
        val url = normalizeAddress(raw, searchEngine)
        session.loadUrl(url)
        address = url
        hasPage = true
    }

    fun openInExternalBrowser() {
        if (address.isBlank()) return
        runCatching {
            context.startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse(address)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }.onFailure {
            toaster.show("没有可用的浏览器", type = ToastType.Error)
        }
    }

    fun shareCurrentPage() {
        if (address.isBlank()) return
        runCatching {
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, tabs[currentTab].title)
                putExtra(Intent.EXTRA_TEXT, address)
            }
            context.startActivity(
                Intent.createChooser(send, "分享页面").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }.onFailure {
            toaster.show("分享失败：${it.message}", type = ToastType.Error)
        }
    }

    fun newTab() {
        tabs.add(BrowserTab())
        currentTab = tabs.lastIndex
        session.loadUrl("about:blank")
        hasPage = false
        address = ""
    }

    fun switchTab(index: Int) {
        if (index == currentTab) return
        currentTab = index
        val tab = tabs[index]
        if (tab.url == "about:blank") {
            session.loadUrl("about:blank")
            hasPage = false
            address = ""
        } else {
            open(tab.url)
        }
    }

    fun closeTab(index: Int) {
        if (tabs.size <= 1) {
            newTab()
            tabs.removeAt(0)
            currentTab = 0
            return
        }
        tabs.removeAt(index)
        currentTab = currentTab.coerceAtMost(tabs.lastIndex)
        switchTab(currentTab)
    }

    Scaffold(
        bottomBar = {
            Surface(
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    IconButton(
                        onClick = { session.goBackPage() },
                        enabled = hasPage && session.canGoBack,
                    ) {
                        Icon(HugeIcons.ArrowTurnBackward, contentDescription = "后退")
                    }
                    IconButton(
                        onClick = { session.goForwardPage() },
                        enabled = hasPage && session.canGoForward,
                    ) {
                        Icon(HugeIcons.ArrowRight01, contentDescription = "前进")
                    }
                    Surface(
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(50),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.92f),
                        border = androidx.compose.foundation.BorderStroke(
                            1.dp,
                            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
                        ),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = HugeIcons.Earth,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            BasicTextField(
                                value = address,
                                onValueChange = { address = it },
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(horizontal = 10.dp),
                                singleLine = true,
                                textStyle = MaterialTheme.typography.bodyMedium.copy(
                                    color = MaterialTheme.colorScheme.onSurface,
                                ),
                                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                                keyboardActions = KeyboardActions(onGo = { open(address) }),
                                decorationBox = { innerTextField ->
                                    if (address.isEmpty()) {
                                        Text(
                                            text = "搜索或输入网址",
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    innerTextField()
                                },
                            )
                            IconButton(onClick = { if (hasPage) session.reloadPage() else open(address) }) {
                                Text("⟳", style = MaterialTheme.typography.titleMedium)
                            }
                        }
                    }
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
                    if (session.aiAction != null || session.aiPaused) {
                        AiOperatingBar(
                            action = session.aiAction,
                            paused = session.aiPaused,
                            onToggle = {
                                if (session.aiPaused) session.resumeAi() else session.pauseAi()
                            },
                        )
                    }
                    if (session.isLoading) {
                        LinearProgressIndicator(
                            progress = { session.progress },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    AndroidView(
                        factory = {
                            session.ensureView()
                            // 同一个容器被反复挂载：先摘掉旧的父节点，避免 already has a parent
                            session.container.apply {
                                (parent as? ViewGroup)?.removeView(this)
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                    )
                }
            } else {
                BrowserHome(
                    history = history,
                    bookmarks = bookmarkList,
                    onOpen = { open(it) },
                )
            }
        }
    }

    if (showMenu) {
        ModalBottomSheet(onDismissRequest = { showMenu = false }) {
            Column(modifier = Modifier.padding(bottom = 24.dp)) {
                BrowserMenuItem("标签页", HugeIcons.Book02, supporting = "当前 ${tabs.size} 个") {
                    showMenu = false
                    showTabs = true
                }
                BrowserMenuItem("历史记录", HugeIcons.Clock01, supporting = "${history.size} 条记录") {
                    showMenu = false
                    showHistory = true
                }
                BrowserMenuItem("书签", HugeIcons.Book03, supporting = "${bookmarkList.size} 条") {
                    showMenu = false
                    showBookmarks = true
                }
                BrowserMenuItem("下载", HugeIcons.CloudDownload, supporting = "系统下载管理器") {
                    showMenu = false
                    showDownloads = true
                }
                BrowserMenuItem(
                    "让 AI 处理此页",
                    HugeIcons.MagicWand01,
                    supporting = "抓正文，回对话直接发送",
                ) {
                    showMenu = false
                    if (handingOff) {
                        toaster.show("正在交接当前页，稍等一下", type = ToastType.Warning)
                    } else if (address.isBlank()) {
                        toaster.show("先打开一个页面", type = ToastType.Warning)
                    } else {
                        val pageUrl = address
                        val pageTitle = tabs[currentTab].title
                        handingOff = true
                        toaster.show("正在把页面交给 AI…")
                        scope.launch {
                            try {
                                val raw = try {
                                    session.readText()
                                } catch (e: kotlinx.coroutines.CancellationException) {
                                    throw e   // 页面被退出去时不能吞掉取消，否则会拿着空正文继续投递
                                } catch (e: Exception) {
                                    ""
                                }.trim()
                                val body = if (raw.length > BrowserAiHandoff.MAX_TEXT_CHARS) {
                                    raw.take(BrowserAiHandoff.MAX_TEXT_CHARS) + "\n…（正文过长，已截断）"
                                } else {
                                    raw
                                }
                                // 顺手带上前 20 个链接：有些页面正文抓不全，AI 还能顺着链接继续
                                val links = try {
                                                                    val json = session.evaluate(
                                                                        "(function(){try{var o=[];var as=document.querySelectorAll('a[href]');" +
                                                                            "for(var i=0;i<as.length&&o.length<20;i++){var a=as[i];" +
                                                                            "var t=((a.innerText||a.title||'')+'').trim().replace(/\\s+/g,' ').slice(0,60);" +
                                                                            "if(!t)continue;o.push(t+' -> '+a.href)}return JSON.stringify(o)}catch(e){return '[]'}})()"
                                                                    )
                                                                    val arr = org.json.JSONArray(BrowserSession.jsonUnquote(json))
                                                                    (0 until arr.length()).map { arr.getString(it) }
                                                                } catch (e: kotlinx.coroutines.CancellationException) {
                                                                    throw e
                                                                } catch (e: Exception) {
                                                                    emptyList()
                                                                }
                                if (body.isBlank()) {
                                    toaster.show("正文为空，只把地址和链接交给 AI", type = ToastType.Warning)
                                }
                                BrowserAiHandoff.offer(
                                    BrowserAiHandoff.Payload(
                                        url = pageUrl,
                                        title = pageTitle,
                                        text = body,
                                        links = links,
                                    )
                                )
                                navController.popBackStack()
                            } finally {
                                handingOff = false
                            }
                        }
                    }
                }
                // 真打开了页面才给这些操作，空白标签页上没意义
                if (hasPage && address.isNotBlank()) {
                    BrowserMenuItem("分享此页", HugeIcons.Share04) {
                        showMenu = false
                        shareCurrentPage()
                    }
                    BrowserMenuItem("复制链接", HugeIcons.Copy01) {
                        showMenu = false
                        clipboard.setText(AnnotatedString(address))
                        toaster.show("链接已复制", type = ToastType.Success)
                    }
                    BrowserMenuItem("用外部浏览器打开", HugeIcons.Link01) {
                        showMenu = false
                        openInExternalBrowser()
                    }
                }
                BrowserMenuItem("浏览器设置", HugeIcons.Settings03) {
                    showMenu = false
                    showSettings = true
                }
            }
        }
    }

    if (showTabs) {
        ModalBottomSheet(onDismissRequest = { showTabs = false }) {
            LazyColumn(modifier = Modifier.padding(bottom = 24.dp)) {
                item {
                    BrowserMenuItem("新建标签页", HugeIcons.Add01, supporting = "当前 ${tabs.size} 个") {
                        newTab()
                        showTabs = false
                    }
                }
                itemsIndexed(tabs) { index, tab ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                showTabs = false
                                switchTab(index)
                            }
                            .padding(horizontal = 24.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = tab.title.ifBlank { "新标签页" },
                                maxLines = 1,
                                color = if (index == currentTab) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                },
                            )
                            Text(
                                text = tab.url.ifBlank { "about:blank" },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                            )
                        }
                        IconButton(onClick = { closeTab(index) }) {
                            Icon(HugeIcons.Cancel01, contentDescription = "关闭标签页")
                        }
                    }
                }
            }
        }
    }

    if (showHistory) {
        ModalBottomSheet(onDismissRequest = { showHistory = false }) {
            LazyColumn(modifier = Modifier.padding(bottom = 24.dp)) {
                item {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 24.dp, end = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "历史记录（${history.size}）",
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.titleMedium,
                        )
                        TextButton(
                            onClick = {
                                history.clear()
                                toaster.show("已清除历史记录")
                            },
                        ) { Text("清空") }
                    }
                }
                if (history.isEmpty()) {
                    item {
                        Text(
                            text = "还没有访问记录",
                            modifier = Modifier.padding(24.dp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                items(history.reversed()) { url ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                showHistory = false
                                open(url)
                            }
                            .padding(horizontal = 24.dp, vertical = 12.dp),
                    ) {
                        Text(url, maxLines = 1)
                    }
                }
            }
        }
    }

    if (showSettings) {
        ModalBottomSheet(onDismissRequest = { showSettings = false }) {
            Column(modifier = Modifier.padding(bottom = 24.dp)) {
                Text(
                    text = "搜索引擎",
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
                    style = MaterialTheme.typography.titleMedium,
                )
                listOf(
                    "bing" to "Bing",
                    "google" to "Google",
                    "baidu" to "百度",
                    "duckduckgo" to "DuckDuckGo",
                ).forEach { (key, label) ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { searchEngine = key }
                            .padding(horizontal = 24.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(label, modifier = Modifier.weight(1f))
                        if (searchEngine == key) {
                            Text("✓", color = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
                BrowserMenuItem("清除 Cookie 与站点数据", HugeIcons.Eraser) {
                    CookieManager.getInstance().removeAllCookies(null)
                    WebStorage.getInstance().deleteAllData()
                    toaster.show("已清除站点数据，需要重新登录", type = ToastType.Success)
                }
            }
        }
    }

    if (showDownloads) {
        ModalBottomSheet(onDismissRequest = { showDownloads = false }) {
            LazyColumn(modifier = Modifier.padding(bottom = 24.dp)) {
                item {
                    Text(
                        text = "下载记录",
                        modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp),
                        style = MaterialTheme.typography.titleMedium,
                    )
                }
                if (downloads.isEmpty()) {
                    item {
                        Text(
                            text = "还没有下载记录",
                            modifier = Modifier.padding(24.dp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                items(downloads) { (title, status, size) ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 24.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(title, maxLines = 1)
                            Text(
                                text = status + if (size > 0) " · ${size / 1024} KB" else "",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }

    if (showBookmarks) {
        ModalBottomSheet(onDismissRequest = { showBookmarks = false }) {
            LazyColumn(modifier = Modifier.padding(bottom = 24.dp)) {
                item {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 24.dp, end = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "书签（${bookmarkList.size}）",
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.titleMedium,
                        )
                        TextButton(
                            onClick = {
                                clipboard.setText(
                                    AnnotatedString(
                                        me.rerere.rikkahub.utils.JsonInstant.encodeToString(bookmarkList)
                                    )
                                )
                                toaster.show("书签已复制到剪贴板", type = ToastType.Success)
                            },
                        ) { Text("导出") }
                        TextButton(
                            onClick = {
                                bookmarks.save(emptyList())
                                bookmarkList = emptyList()
                                toaster.show("已清除书签")
                            },
                        ) { Text("清空") }
                    }
                }
                item {
                    val saved = address.isNotBlank() && bookmarkList.any { it.url == address }
                    BrowserMenuItem(
                        title = if (saved) "移除此页书签" else "添加此页到书签",
                        icon = HugeIcons.PlusSign,
                        supporting = address.ifBlank { "先打开一个页面" },
                    ) {
                        if (address.isBlank()) {
                            toaster.show("先打开一个页面", type = ToastType.Warning)
                        } else if (saved) {
                            bookmarkList = bookmarks.remove(address)
                            toaster.show("已移除书签")
                        } else {
                            bookmarkList = bookmarks.add(
                                BrowserBookmark(url = address, title = tabs[currentTab].title)
                            )
                            toaster.show("已添加书签", type = ToastType.Success)
                        }
                    }
                }
                if (bookmarkList.isEmpty()) {
                    item {
                        Text(
                            text = "还没有书签",
                            modifier = Modifier.padding(24.dp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                items(bookmarkList, key = { it.url }) { bookmark ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                showBookmarks = false
                                open(bookmark.url)
                            }
                            .padding(horizontal = 24.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(bookmark.title.ifBlank { bookmark.url }, maxLines = 1)
                            Text(
                                text = bookmark.url,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                            )
                        }
                        IconButton(onClick = { bookmarkList = bookmarks.remove(bookmark.url) }) {
                            Icon(HugeIcons.Cancel01, contentDescription = "移除")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BrowserHome(
    history: List<String>,
    bookmarks: List<BrowserBookmark>,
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
            text = if (bookmarks.isEmpty()) "个人收藏" else "个人收藏（${bookmarks.size}）",
            style = MaterialTheme.typography.titleMedium,
        )
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(28.dp),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ),
            border = androidx.compose.foundation.BorderStroke(
                1.dp,
                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
            ),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (bookmarks.isEmpty()) {
                    Icon(
                        imageVector = HugeIcons.Book03,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = "收藏的网站会显示在这里。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    bookmarks.take(4).forEach { bookmark ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onOpen(bookmark.url) },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = HugeIcons.Earth,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                text = bookmark.title.ifBlank { bookmark.url },
                                modifier = Modifier.padding(start = 12.dp),
                                maxLines = 1,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                    }
                }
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
                        .clickable { onOpen(url) },
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                    ),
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

private fun normalizeAddress(raw: String, engine: String): String {
    val trimmed = raw.trim()
    val query = java.net.URLEncoder.encode(trimmed, "UTF-8")
    val searchBase = when (engine) {
        "google" -> "https://www.google.com/search?q=$query"
        "baidu" -> "https://www.baidu.com/s?wd=$query"
        "duckduckgo" -> "https://duckduckgo.com/?q=$query"
        else -> "https://www.bing.com/search?q=$query"
    }
    return when {
        trimmed.isEmpty() -> when (engine) {
            "google" -> "https://www.google.com"
            "baidu" -> "https://www.baidu.com"
            "duckduckgo" -> "https://duckduckgo.com"
            else -> "https://www.bing.com"
        }
        trimmed.startsWith("http://") || trimmed.startsWith("https://") || trimmed.startsWith("about:") ->
            trimmed
        trimmed.contains('.') && !trimmed.contains(' ') -> "https://$trimmed"
        else -> searchBase
    }
}

/** 浏览器页顶部的「AI 正在操作」提示条 */
@Composable
private fun AiOperatingBar(
    action: String?,
    paused: Boolean,
    onToggle: () -> Unit,
) {
    Surface(
        color = if (paused) {
            MaterialTheme.colorScheme.surfaceContainerHighest
        } else {
            MaterialTheme.colorScheme.primaryContainer
        },
        contentColor = if (paused) {
            MaterialTheme.colorScheme.onSurfaceVariant
        } else {
            MaterialTheme.colorScheme.onPrimaryContainer
        },
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 14.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = if (paused) "已暂停 AI 操作" else "AI 正在操作 · ${actionLabel(action)}",
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onToggle) {
                Text(
                    text = if (paused) "继续" else "停止",
                    style = MaterialTheme.typography.labelMedium,
                )
            }
        }
    }
}

private fun actionLabel(action: String?): String = when (action) {
    "open" -> "打开网页"
    "read" -> "读取页面"
    "html" -> "读取源码"
    "click" -> "点击"
    "type" -> "填表"
    "scroll" -> "滚动"
    "screenshot" -> "截图"
    "back" -> "后退"
    "reload" -> "刷新"
    "close" -> "清空页面"
    "status" -> "查看状态"
    else -> action.orEmpty()
}
