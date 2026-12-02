package me.rerere.rikkahub.ui.pages.browser

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.ArrowRight01
import me.rerere.hugeicons.stroke.ArrowTurnBackward
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.theme.CustomColors
import me.rerere.ui.webview.WebView
import me.rerere.ui.webview.rememberWebViewState

private const val DEFAULT_HOME = "https://www.bing.com"

/**
 * 用户可见的浏览器页。
 *
 * 和 AI 用的无界面会话共享同一个应用的 WebView 存储（Cookie、localStorage），
 * 所以这里登录过的站点，AI 那边也能直接用。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BrowserPage() {
    val state = rememberWebViewState(url = DEFAULT_HOME)
    var address by remember { mutableStateOf(DEFAULT_HOME) }

    LaunchedEffect(state.currentUrl) {
        state.currentUrl?.takeIf { it.isNotBlank() && it != "about:blank" }?.let { address = it }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = state.pageTitle ?: "浏览器",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = { BackButton() },
                colors = CustomColors.topBarColors,
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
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

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                IconButton(onClick = { state.goBack() }, enabled = state.canGoBack) {
                    Icon(HugeIcons.ArrowTurnBackward, contentDescription = "后退")
                }
                IconButton(onClick = { state.goForward() }, enabled = state.canGoForward) {
                    Icon(HugeIcons.ArrowRight01, contentDescription = "前进")
                }
                OutlinedTextField(
                    value = address,
                    onValueChange = { address = it },
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodySmall,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                    keyboardActions = KeyboardActions(onGo = { state.loadUrl(normalizeAddress(address)) }),
                )
                TextButton(
                    onClick = { state.reload() },
                    enabled = !state.isLoading,
                ) {
                    Text("刷新", style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}

private fun normalizeAddress(raw: String): String {
    val trimmed = raw.trim()
    return when {
        trimmed.isEmpty() -> DEFAULT_HOME
        trimmed.startsWith("http://") || trimmed.startsWith("https://") || trimmed.startsWith("about:") ->
            trimmed
        // 看起来像域名就补协议，否则当搜索词
        trimmed.contains('.') && !trimmed.contains(' ') -> "https://$trimmed"
        else -> "https://www.bing.com/search?q=${java.net.URLEncoder.encode(trimmed, "UTF-8")}"
    }
}