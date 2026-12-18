package me.rerere.rikkahub.data.browser

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

private const val TAG = "BrowserSession"

/**
 * 应用级浏览器会话：**同一个 WebView 既给用户看，也给 AI 操作**。
 *
 * 之前是「用户一个 WebView、AI 一个隐藏 WebView」，只能靠 CookieManager 共享登录态，
 * 页面内容、滚动位置、表单、SPA 内存态都不共享，因此 AI 看到的和你看到的经常不是一页。
 * 现在改成一份实例：浏览器页打开时把它挂进 Compose，关掉时容器仍留在这里、WebView 不销毁，
 * AI 继续在这个页面上干活，下次进来还是那一页。
 *
 * 所有 WebView 调用都必须在主线程，这里统一用 [Dispatchers.Main] 切换。
 */
class BrowserSession(private val appContext: Context) {

    data class DownloadRequest(
        val url: String,
        val userAgent: String,
        val contentDisposition: String,
        val mimeType: String,
    )

    /** 承载 WebView 的容器：UI 打开时交给 Compose，关掉时容器回到这里，WebView 保持存活 */
    val container: FrameLayout by lazy {
        FrameLayout(appContext).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
        }
    }

    private var webView: WebView? = null
    private val pageFinishedWaiters = mutableListOf<CancellableContinuation<String>>()
    private var downloadHandler: ((DownloadRequest) -> Unit)? = null

    // —— 同一份状态，UI 和工具都读它 ——
    var url by mutableStateOf("")
        private set
    var pageTitle by mutableStateOf("")
        private set
    var isLoading by mutableStateOf(false)
        private set
    var progress by mutableFloatStateOf(0f)
        private set
    var canGoBack by mutableStateOf(false)
        private set
    var canGoForward by mutableStateOf(false)
        private set

    /** open() 期间用来识别旧页面迟到事件的地址 */
    private var staleUrlAtOpen: String? = null
    private var pendingOpenTarget: String? = null

    /** open 串行化：waiter 列表和上面两个字段都是单槽的，并发 open 会互相唤醒/清标记 */
    private val openMutex = Mutex()

    val currentUrl: String get() = url
    val title: String get() = pageTitle

    fun setDownloadHandler(handler: ((DownloadRequest) -> Unit)?) {
        downloadHandler = handler
    }

    @SuppressLint("SetJavaScriptEnabled")
    fun ensureView(): WebView {
        webView?.let { return it }
        val view = WebView(appContext)
        view.setBackgroundColor(Color.WHITE)
        view.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            loadWithOverviewMode = true
            useWideViewPort = true
            builtInZoomControls = true
            displayZoomControls = false
            mediaPlaybackRequiresUserGesture = true
            // 站点内容给模型看到的是数据，不允许它自己弹窗；target=_blank 也在本页打开
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(false)
            // 不少站点的主资源是 http，混用会被直接拦掉
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            // 本地文件：默认 allowFileAccess=false，file:// 一律 ERR_ACCESS_DENIED，
            // 「预览自己生成/下载的 HTML」这条路直接断掉。这里放开 file 与 content，
            // 但不开 universal —— file 页面不能借这个身份去访问网络，免得多一个偷数据的口子。
            allowFileAccess = true
            allowContentAccess = true
            allowFileAccessFromFileURLs = true
        }
        CookieManager.getInstance().apply {
            setAcceptCookie(true)
            // 登录态常常在 iframe 里种，第三方 cookie 关掉的话「登了等于没登」
            setAcceptThirdPartyCookies(view, true)
        }

        view.webViewClient = object : WebViewClient() {
            override fun onPageStarted(wv: WebView?, startedUrl: String?, favicon: Bitmap?) {
                super.onPageStarted(wv, startedUrl, favicon)
                startedUrl?.takeIf { it != "about:blank" }?.let { url = it }
                isLoading = true
                syncNavState()
            }

            override fun onPageFinished(wv: WebView?, finishedUrl: String?) {
                super.onPageFinished(wv, finishedUrl)
                // open() 等待期间，旧页面迟到的 finished 不能算数：否则会把上一页的标题和正文读回来
                val stalePrevious = finishedUrl != null &&
                    sameUrl(finishedUrl, staleUrlAtOpen) &&
                    !sameUrl(finishedUrl, pendingOpenTarget)
                if (stalePrevious) {
                    Log.d(TAG, "ignore stale onPageFinished: $finishedUrl")
                    return
                }
                finishedUrl?.takeIf { it != "about:blank" }?.let { url = it }
                pageTitle = wv?.title.orEmpty()
                isLoading = false
                progress = 0f
                syncNavState()
                drainPageFinished(pageTitle)
            }

            override fun onReceivedError(
                wv: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?,
            ) {
                if (request?.isForMainFrame == true) {
                    isLoading = false
                    drainPageFinished("LOAD_ERROR: ${error?.description}")
                }
            }

            override fun doUpdateVisitedHistory(wv: WebView?, visitedUrl: String?, isReload: Boolean) {
                super.doUpdateVisitedHistory(wv, visitedUrl, isReload)
                visitedUrl?.takeIf { it != "about:blank" }?.let { url = it }
                syncNavState()
            }

            override fun shouldOverrideUrlLoading(
                wv: WebView?,
                request: WebResourceRequest?,
            ): Boolean = false
        }

        view.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(wv: WebView?, newProgress: Int) {
                progress = newProgress / 100f
                isLoading = newProgress < 100
            }

            override fun onReceivedTitle(wv: WebView?, title: String?) {
                super.onReceivedTitle(wv, title)
                pageTitle = title.orEmpty()
            }
        }

        view.setDownloadListener { downloadUrl, userAgent, contentDisposition, mimeType, _ ->
            downloadHandler?.invoke(
                DownloadRequest(downloadUrl, userAgent, contentDisposition, mimeType)
            )
        }

        container.addView(
            view,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )
        webView = view
        return view
    }

    private fun syncNavState() {
        val view = webView ?: return
        canGoBack = view.canGoBack()
        canGoForward = view.canGoForward()
    }

    private fun drainPageFinished(result: String) {
        if (pageFinishedWaiters.isEmpty()) return
        val waiters = pageFinishedWaiters.toList()
        pageFinishedWaiters.clear()
        waiters.forEach { if (it.isActive) it.resume(result) }
    }

    /** 打开 URL，等待 onPageFinished；超时返回 TIMEOUT，加载失败返回 LOAD_ERROR: ... */
    suspend fun open(target: String, timeoutMillis: Long = 25_000L): String = openMutex.withLock {
        withContext(Dispatchers.Main) {
            val view = ensureView()
            // 记下进入 open 之前的地址：旧页面在 loadUrl 之后迟到的 finished 事件要按这个认出来
            staleUrlAtOpen = url
            pendingOpenTarget = target
            try {
                withTimeoutOrNull(timeoutMillis) {
                    suspendCancellableCoroutine<String> { continuation ->
                        pageFinishedWaiters.add(continuation)
                        continuation.invokeOnCancellation { pageFinishedWaiters.remove(continuation) }
                        view.loadUrl(target)
                    }
                } ?: "TIMEOUT"
            } finally {
                pendingOpenTarget = null
                staleUrlAtOpen = null
            }
        }
    }

    /** UI 直接导航（不等待） */
    fun loadUrl(target: String) {
        url = if (target == "about:blank") "" else target
        if (target == "about:blank") {
            pageTitle = ""
            isLoading = false
            progress = 0f
        }
        ensureView().loadUrl(target)
    }

    fun reloadPage() {
        ensureView().reload()
    }

    fun goBackPage() {
        val view = ensureView()
        if (view.canGoBack()) view.goBack()
    }

    fun goForwardPage() {
        val view = ensureView()
        if (view.canGoForward()) view.goForward()
    }

    /** 执行 JS 并返回结果（WebView 会给 JSON 字符串） */
    suspend fun evaluate(script: String, timeoutMillis: Long = 15_000L): String =
        withContext(Dispatchers.Main) {
            val view = ensureView()
            withTimeoutOrNull(timeoutMillis) {
                suspendCancellableCoroutine<String> { continuation ->
                    view.evaluateJavascript(script) { result ->
                        if (continuation.isActive) continuation.resume(result ?: "")
                    }
                }
            } ?: ""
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

    /**
     * 等页面安定：readyState 就绪 + DOM 签名连续两次一致（至少 400ms）。
     * 点击/提交之后用它替换「立刻读页面」，否则读到的还是旧 DOM。
     */
    suspend fun waitSettled(timeoutMillis: Long = 3_000L): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMillis
        var last = ""
        var stableSince = 0L
        while (System.currentTimeMillis() < deadline) {
            val sig = jsonUnquote(
                evaluate(
                    "(function(){var d=document;return (d.readyState||'')+'|'+(d.body?d.body.innerHTML.length:0)+'|'+location.href})()"
                )
            )
            if (sig.startsWith("ERROR")) return false
            if (sig == last) {
                if (stableSince == 0L) stableSince = System.currentTimeMillis()
                if (System.currentTimeMillis() - stableSince >= 400L) return true
            } else {
                last = sig
                stableSince = 0L
            }
            delay(250)
        }
        return false
    }

    /**
     * 人机验证页要等它自己过去再读，不然工具拿到的「正文」其实是「正在确认你是不是机器人」。
     *
     * 现在只认 Anubis（工作量证明，页面自己算，不用点）；页面不是验证页或已经过去返回 null，
     * 过不去时返回原因，给工具层拼提示用。
     */
    suspend fun awaitBotCheck(timeoutMillis: Long = 90_000L): String? {
        val deadline = System.currentTimeMillis() + timeoutMillis
        var sawChallenge = false
        var reloaded = false
        while (System.currentTimeMillis() < deadline) {
            val state = jsonUnquote(
                evaluate(
                    "(function(){try{" +
                        "var has=!!document.getElementById('anubis_challenge')||!!document.getElementById('anubis-main')||" +
                        "!!document.querySelector('script[src*=\"anubis/static/js/main.mjs\"]');" +
                        "if(!has)return 'CLEAR';" +
                        "var err=document.getElementById('anubis-script-error');" +
                        "if(err&&getComputedStyle(err).display!=='none')return 'SCRIPT_ERROR';" +
                        "return 'CHALLENGE'" +
                        "}catch(e){return 'CLEAR'}})()"
                )
            )
            when (state) {
                "CLEAR" -> {
                    // 第一次看就不是验证页：别为了等稳定白花时间
                    if (!sawChallenge) return null
                    // 验证页跳走之后新页面可能还没加载完，等它稳一下
                    waitSettled(5_000L)
                    return null
                }

                "SCRIPT_ERROR" -> {
                    // 验证脚本没加载出来（多半是站点过载），刷新一次再等；还不行就不等了
                    if (reloaded) return "验证脚本加载失败（站点过载），刷新后仍然不行"
                    reloaded = true
                    sawChallenge = true
                    reloadPage()
                    delay(2_000L)
                }

                else -> {
                    // 还在算，或者正在跳转读不到结果
                    sawChallenge = true
                    delay(1_000L)
                }
            }
        }
        return "等了 ${timeoutMillis / 1000} 秒验证还没通过"
    }

    suspend fun exists(selector: String): Boolean = jsonUnquote(
        evaluate(
            "(function(){try{return document.querySelector(${jsonQuote(selector)})?'true':'false'}catch(e){return 'false'}})()"
        )
    ) == "true"

    /** 等某个元素出现，最多 timeoutMillis */
    suspend fun waitFor(selector: String, timeoutMillis: Long = 8_000L): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMillis
        while (System.currentTimeMillis() < deadline) {
            if (exists(selector)) return true
            delay(250)
        }
        return false
    }

    /** 提交表单：元素本身是 form，或通过 form 属性归属某个 form */
    suspend fun submit(selector: String): String = jsonUnquote(
        evaluate(
            "(function(){try{var el=document.querySelector(${jsonQuote(selector)});if(!el)return 'NOT_FOUND';" +
                "var f=el.tagName==='FORM'?el:el.form;if(!f)return 'NO_FORM';" +
                "if(f.requestSubmit)f.requestSubmit();else f.submit();return 'OK'}catch(e){return 'ERROR:'+e}})()"
        )
    )

    /** click 找不到时按可见文本找候选元素，返回 "唯一 CSS 路径 :: 文本"，别让模型瞎猜 */
        suspend fun findCandidates(text: String, limit: Int = 5): List<String> {
            if (text.isBlank()) return emptyList()
            val raw = jsonUnquote(
                evaluate(
                    "(function(){try{var t=${jsonQuote(text)};var out=[];" +
                        "function cssPath(el){var p=[];var node=el;while(node&&node.nodeType===1&&p.length<5){" +
                        "var s=node.tagName.toLowerCase();" +
                        "if(node.id){p.unshift('#'+node.id);break}" +
                        "var i=1;var prev=node;while((prev=prev.previousElementSibling)){if(prev.tagName===node.tagName)i++}" +
                        "if(node.parentElement)s+=':nth-of-type('+i+')';" +
                        "p.unshift(s);node=node.parentElement}return p.join(' > ')}" +
                        "var all=document.querySelectorAll('a,button,input,[role=button],li,span,div');" +
                        "for(var i=0;i<all.length&&out.length<$limit;i++){var el=all[i];" +
                        "var s=((el.innerText||el.value||'')+'').trim().replace(/\\s+/g,' ');" +
                        "if(!s||s.length>80||s.indexOf(t)<0)continue;" +
                        "out.push(cssPath(el)+' :: '+s.slice(0,60))}" +
                        "return JSON.stringify(out)}catch(e){return '[]'}})()"
                )
            )
            return runCatching {
                val array = org.json.JSONArray(raw)
                (0 until array.length()).map { array.getString(it) }
            }.getOrDefault(emptyList())
        }

    /** 页面指纹：URL + readyState + DOM 长度 + 标题，用来判断一次点击到底改了什么 */
    suspend fun pageSignature(): String = jsonUnquote(
        evaluate(
            "(function(){var d=document;return (location.href||'')+'|'+(d.readyState||'')+'|'" +
                "+(d.body?d.body.innerHTML.length:0)+'|'+((d.title||'').length)})()"
        )
    )

    data class ActionSettle(
        val urlChanged: Boolean,
        val contentChanged: Boolean,
        val settled: Boolean,
        val currentUrl: String,
    )

    /**
     * 点击/提交之后的等待。不能像 waitSettled 那样一上来就采样：
     * 导航还没发起时 DOM 本来就是稳的，会误报「地址未变」。
     * 先给 1.2s 观察窗，看到 URL 或内容变化后才等 readyState 完成 + 签名稳定。
     */
    suspend fun waitAfterAction(
        beforeUrl: String,
        beforeSignature: String,
        timeoutMillis: Long = 5_000L,
    ): ActionSettle {
        val start = System.currentTimeMillis()
        var lastSig = beforeSignature
        var changeDetectedAt = 0L
        var stableSince = 0L
        var navigated = false
        while (true) {
            val elapsed = System.currentTimeMillis() - start
            if (elapsed > timeoutMillis) break
            val sig = pageSignature()
            if (sig.startsWith("ERROR")) break
            val url = sig.substringBefore('|')
            val ready = sig.split('|').getOrNull(1) == "complete"
            if (url != beforeUrl) navigated = true
            if (sig != beforeSignature && changeDetectedAt == 0L) {
                changeDetectedAt = System.currentTimeMillis()
            }
            if (navigated) {
                // 导航开始后，等 readyState 完成 + 签名连续 600ms 一致再返回
                if (ready && sig == lastSig) {
                    if (stableSince == 0L) stableSince = System.currentTimeMillis()
                    if (System.currentTimeMillis() - stableSince >= 600L) {
                        return ActionSettle(true, true, true, url)
                    }
                } else {
                    lastSig = sig
                    stableSince = 0L
                }
            } else {
                // 没看到导航：内容变了也再观察 1.5s，避免「内容先变、随后才跳转」被当成局部刷新
                if (changeDetectedAt != 0L) {
                    if (System.currentTimeMillis() - changeDetectedAt >= 1_500L) {
                        return ActionSettle(false, true, ready, url)
                    }
                } else if (elapsed >= 1_500L) {
                    return ActionSettle(false, false, ready, url)
                }
            }
            delay(200)
        }
        val settledUrl = currentUrl
        return ActionSettle(settledUrl != beforeUrl, changeDetectedAt != 0L, false, settledUrl)
    }

    /** 页面尺寸 */
    suspend fun pageSize(): Pair<Int, Int> = withContext(Dispatchers.Main) {
        val view = ensureView()
        val contentHeight = runCatching { view.contentHeight }.getOrDefault(0)
        val width = view.width.takeIf { it > 0 }
            ?: (view.resources.displayMetrics.widthPixels.takeIf { it > 0 } ?: 1080)
        width to contentHeight.coerceIn(1, 20000)
    }

    /** 上一次截图没成功的原因，给工具层拼提示用：模型据此判断该等下加载还是该请用户打开浏览器页 */
    var lastScreenshotNote: String? = null
        private set

    /** 把当前页面画成位图（页面已经挂到窗口上时才可靠） */
    suspend fun screenshot(maxHeight: Int = 4000): Bitmap? = withContext(Dispatchers.Main) {
        val view = ensureView()
        lastScreenshotNote = null
        runCatching {
            val metrics = view.resources.displayMetrics
            val attached = view.isAttachedToWindow
            // 视口尺寸，不再拿 contentHeight 拉整页：整页会把图扯成细长条，未挂载时还不准
            val width = if (attached) {
                view.width.coerceAtLeast(1)
            } else {
                view.width.takeIf { it > 0 } ?: (metrics.widthPixels.takeIf { it > 0 } ?: 1080)
            }
            val height = if (attached) {
                view.height.coerceAtLeast(1)
            } else {
                ((width * 4) / 3).coerceAtLeast(480)
            }.coerceIn(1, maxHeight)
            // 只在自己摆尺寸时 layout；用户正看着浏览器页时不许改它的尺寸
            if (!attached && (view.width != width || view.height != height)) {
                view.measure(
                    View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY),
                )
                view.layout(0, 0, width, height)
            }
            // WebView 默认是硬件加速层，直接 draw 到软件 Canvas 会得到白图；临时切软件层再画
            // 必须 try/finally 恢复：draw 抛异常时如果停在软件层，挂着的 WebView 会一直卡
            val previousLayer = view.layerType
            val shot = try {
                view.setLayerType(View.LAYER_TYPE_SOFTWARE, null)
                val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bitmap)
                canvas.drawColor(Color.WHITE)
                view.draw(canvas)
                // 未挂载时画出来全是白/透明，说明这张图没有内容：返回 null 让上层给文字，别扔白块。
                // 已挂载的页面不判空白——它可能本来就是白底，误判成失败更糟
                if (!attached && bitmap.isBlankShot()) {
                    lastScreenshotNote = "WebView 没有挂在窗口上（浏览器页没打开），离屏画出来是空白"
                    Log.w(TAG, "screenshot is blank (webview not attached?)")
                    null
                } else {
                    bitmap
                }
            } finally {
                view.setLayerType(previousLayer, null)
            }
            shot
        }.onFailure {
            lastScreenshotNote = "绘制抛异常：${it.javaClass.simpleName} ${it.message.orEmpty()}".trim()
            Log.w(TAG, "screenshot failed", it)
        }.getOrNull()
    }

    /** 忽略协议与尾斜杠的 URL 比较：重定向到同一地址时不该误判成「旧页面」 */
    private fun sameUrl(a: String?, b: String?): Boolean {
        if (a == null || b == null) return false
        fun norm(u: String) = u.trim()
            .removePrefix("https://")
            .removePrefix("http://")
            .removeSuffix("/")
            .lowercase()
        return norm(a) == norm(b)
    }

    /** 抽样 10×10 个点，全白或全透明就当没画出来 */
    private fun Bitmap.isBlankShot(): Boolean {
        val stepX = (width / 10).coerceAtLeast(1)
        val stepY = (height / 10).coerceAtLeast(1)
        var x = stepX / 2
        while (x < width) {
            var y = stepY / 2
            while (y < height) {
                val color = getPixel(x, y)
                if (color != Color.WHITE && color != Color.TRANSPARENT) return false
                y += stepY
            }
            x += stepX
        }
        return true
    }

    /** 缩略截图：宽高都设上限，避免长页面被拉成一根条 */
    suspend fun screenshotThumbnail(maxWidth: Int = 360, maxHeight: Int = 640): Bitmap? {
        val full = screenshot() ?: return null
        return runCatching {
            val ratio = minOf(maxWidth.toFloat() / full.width, maxHeight.toFloat() / full.height)
            val width = (full.width * ratio).toInt().coerceAtLeast(1)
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
        val view = ensureView()
        if (view.canGoBack()) {
            view.goBack()
            syncNavState()
            "OK"
        } else {
            "NO_HISTORY"
        }
    }

    suspend fun reload(): String = withContext(Dispatchers.Main) {
        ensureView().reload()
        "OK"
    }

    /** 把页面清空回 about:blank，但 WebView 本身保留（AI 的 close 走这里，不能把你正看的页销毁） */
    suspend fun reset(): String = withContext(Dispatchers.Main) {
        val view = ensureView()
        view.stopLoading()
        view.loadUrl("about:blank")
        view.clearHistory()
        url = ""
        pageTitle = ""
        isLoading = false
        progress = 0f
        syncNavState()
        "OK"
    }

    // —— AI 操作状态：浏览器页顶部据此显示提示条 ——
    /** 非空 = AI 正在操作，值是当前动作（open / click / type ...） */
    var aiAction by mutableStateOf<String?>(null)
        private set

    /** 用户点了「停止」：AI 的 browser 工具会被拒绝，直到用户点「继续」 */
    var aiPaused by mutableStateOf(false)
        private set

    fun beginAiAction(action: String): Boolean {
        if (aiPaused) return false
        aiAction = action
        return true
    }

    fun endAiAction() {
        aiAction = null
    }

    fun pauseAi() {
        aiPaused = true
        aiAction = null
        webView?.stopLoading()
    }

    fun resumeAi() {
        aiPaused = false
    }

    fun close() {
        val action = {
            webView?.let { view ->
                runCatching {
                    container.removeView(view)
                    view.stopLoading()
                    view.loadUrl("about:blank")
                    view.destroy()
                }
            }
            webView = null
            url = ""
            pageTitle = ""
            isLoading = false
            progress = 0f
            canGoBack = false
            canGoForward = false
        }
        if (Looper.myLooper() == Looper.getMainLooper()) action()
        else Handler(Looper.getMainLooper()).post(action)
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