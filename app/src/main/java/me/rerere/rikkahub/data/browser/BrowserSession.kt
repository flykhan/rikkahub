package me.rerere.rikkahub.data.browser

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.util.Log
import android.view.View
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.coroutines.resume

private const val TAG = "BrowserSession"

/**
 * 一个无界面的 WebView 会话。
 *
 * 用 Application context 创建，不依赖 Activity，所以 AI 在后台也能操作页面。
 * 所有 WebView 调用都必须发生在主线程，这里统一用 [Dispatchers.Main] 切换。
 */
class BrowserSession(private val appContext: Context) {

    private var webView: WebView? = null

    var currentUrl: String = ""
        private set

    var title: String = ""
        private set

    @SuppressLint("SetJavaScriptEnabled")
    private fun ensureWebView(): WebView {
        webView?.let { return it }
        val view = WebView(appContext)
        view.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            loadWithOverviewMode = true
            useWideViewPort = true
            builtInZoomControls = false
            displayZoomControls = false
            mediaPlaybackRequiresUserGesture = true
            // 站点内容给模型看到的是数据，不允许它自己弹窗
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(false)
        }
        view.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                currentUrl = url.orEmpty()
                title = view?.title.orEmpty()
            }
        }
        webView = view
        return view
    }

    /** 打开 URL，等待 onPageFinished；超时抛异常 */
    suspend fun open(url: String, timeoutMillis: Long = 20_000L): String = withContext(Dispatchers.Main) {
        val view = ensureWebView()
        withTimeout(timeoutMillis) {
            suspendCancellableCoroutine { continuation ->
                view.webViewClient = object : WebViewClient() {
                    override fun onPageFinished(wv: WebView?, finishedUrl: String?) {
                        currentUrl = finishedUrl.orEmpty()
                        title = wv?.title.orEmpty()
                        if (continuation.isActive) continuation.resume(title)
                    }

                    override fun onReceivedError(
                        wv: WebView?,
                        request: android.webkit.WebResourceRequest?,
                        error: android.webkit.WebResourceError?,
                    ) {
                        if (request?.isForMainFrame == true && continuation.isActive) {
                            continuation.resume("LOAD_ERROR: ${error?.description}")
                        }
                    }
                }
                view.loadUrl(url)
            }
        }
    }

    /** 执行 JS 并返回结果（WebView 会给 JSON 字符串） */
    suspend fun evaluate(script: String, timeoutMillis: Long = 15_000L): String = withContext(Dispatchers.Main) {
        val view = ensureWebView()
        withTimeout(timeoutMillis) {
            suspendCancellableCoroutine { continuation ->
                view.evaluateJavascript(script) { result ->
                    if (continuation.isActive) continuation.resume(result ?: "")
                }
            }
        }
    }

    /** 当前页面正文 */
    suspend fun readText(): String = evaluate(
        "(function(){try{return document.body?document.body.innerText:''}catch(e){return ''}})()"
    ).let { jsonUnquote(it) }

    /** 页面 HTML，截断到 64KB */
    suspend fun readHtml(): String = evaluate(
        "(function(){try{return document.documentElement.outerHTML}catch(e){return ''}})()"
    ).let { jsonUnquote(it) }.take(64 * 1024)

    /** 点击匹配的第一个元素 */
    suspend fun click(selector: String): String {
        val sel = jsonQuote(selector)
        return jsonUnquote(
            evaluate(
                "(function(){try{var el=document.querySelector($sel);" +
                    "if(!el)return 'NOT_FOUND';el.scrollIntoView({block:'center'});el.click();return 'OK'}catch(e){return 'ERROR:'+e}})()"
            )
        )
    }

    /** 给输入框填值并触发 input 事件，不提交表单 */
    suspend fun type(selector: String, text: String): String {
        val sel = jsonQuote(selector)
        val value = jsonQuote(text)
        return jsonUnquote(
            evaluate(
                "(function(){try{var el=document.querySelector($sel);if(!el)return 'NOT_FOUND';" +
                    "el.focus();el.value=$value;" +
                    "el.dispatchEvent(new Event('input',{bubbles:true}));" +
                    "el.dispatchEvent(new Event('change',{bubbles:true}));" +
                    "return el.value===$value?'OK':'MISMATCH'}catch(e){return 'ERROR:'+e}})()"
            )
        )
    }

    /** 滚动页面，返回新的 scrollY */
    suspend fun scroll(dy: Int): String = jsonUnquote(
        evaluate("(function(){try{window.scrollBy(0,$dy);return String(window.scrollY)}catch(e){return 'ERROR:'+e}})()")
    )

    /** 页面尺寸 */
    suspend fun pageSize(): Pair<Int, Int> = withContext(Dispatchers.Main) {
        val view = ensureWebView()
        val contentHeight = runCatching {
            view.contentHeight
        }.getOrDefault(0)
        val width = view.width.takeIf { it > 0 } ?: 1080
        width to contentHeight.coerceIn(1, 20000)
    }

    /** 把当前页面画成位图（headless 也能画） */
    suspend fun screenshot(maxHeight: Int = 4000): Bitmap? = withContext(Dispatchers.Main) {
        val view = ensureWebView()
        runCatching {
            val width = view.width.takeIf { it > 0 } ?: 1080
            val height = (view.contentHeight.takeIf { it > 0 } ?: 1920).coerceIn(1, maxHeight)
            if (view.width == 0) {
                view.measure(
                    View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY),
                )
                view.layout(0, 0, width, height)
            }
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(bitmap))
            bitmap
        }.onFailure { Log.w(TAG, "screenshot failed", it) }.getOrNull()
    }

    /** 缩略截图：宽 360，用于工具结果里给用户看 AI 在操作什么 */
    suspend fun screenshotThumbnail(maxWidth: Int = 360): Bitmap? {
        val full = screenshot() ?: return null
        return runCatching {
            val ratio = maxWidth.toFloat() / full.width
            val width = maxWidth.coerceAtMost(full.width)
            val height = (full.height * ratio).toInt().coerceAtLeast(1)
            Bitmap.createScaledBitmap(full, width, height, true)
        }.getOrNull()
    }

    /** 给元素加高亮，截图里能看到 AI 点的是哪个 */
    suspend fun highlight(selector: String): String {
        val sel = jsonQuote(selector)
        return jsonUnquote(
            evaluate(
                "(function(){try{var el=document.querySelector($sel);if(!el)return 'NOT_FOUND';" +
                    "el.style.outline='3px solid #ff5722';el.style.outlineOffset='2px';" +
                    "el.scrollIntoView({block:'center'});return 'OK'}catch(e){return 'ERROR:'+e}})()"
            )
        )
    }

    suspend fun clearHighlight(selector: String): String {
        val sel = jsonQuote(selector)
        return jsonUnquote(
            evaluate(
                "(function(){try{var el=document.querySelector($sel);if(!el)return 'NOT_FOUND';" +
                    "el.style.outline='';el.style.outlineOffset='';return 'OK'}catch(e){return 'ERROR:'+e}})()"
            )
        )
    }

    suspend fun goBack(): String = withContext(Dispatchers.Main) {
        val view = ensureWebView()
        if (view.canGoBack()) {
            view.goBack()
            currentUrl = view.url.orEmpty()
            "OK"
        } else {
            "NO_HISTORY"
        }
    }

    suspend fun reload(): String = withContext(Dispatchers.Main) {
        val view = ensureWebView()
        view.reload()
        "OK"
    }

    fun close() {
        webView?.let { view ->
            runCatching {
                view.stopLoading()
                view.loadUrl("about:blank")
                view.destroy()
            }
        }
        webView = null
        currentUrl = ""
        title = ""
    }

    companion object {
        /** JS 字符串字面量 */
        fun jsonQuote(value: String): String = org.json.JSONObject.quote(value)

        /** WebView 的 JS 结果本身是 JSON 字符串字面量，去掉外层引号与转义 */
        fun jsonUnquote(raw: String): String {
            val trimmed = raw.trim()
            if (trimmed.length < 2 || !trimmed.startsWith("\"") || !trimmed.endsWith("\"")) return trimmed
            return runCatching {
                org.json.JSONTokener(trimmed).nextValue() as? String ?: trimmed
            }.getOrDefault(trimmed)
        }
    }
}