# 内置浏览器：离屏截图设计

状态：设计稿（未实现）
日期：2026-12-04
相关提交：`c1fb7fb5`（v3.3.4-fly.64 已把失败原因说清，但没有真正拍出画面）

## 1. 问题

`BrowserSession.screenshot()` 用 `view.draw(Canvas(bitmap))` 取画面。WebView 的绘制依赖
ViewRootImpl → Surface → Chromium 合成器这一条链，View 没 attach 到窗口时这条链不存在，
`draw()` 只能画出白底。

所以浏览器页没打开时（AI 在聊天里操作），截图必然空。

`b9b07756` 的处理是「未挂载 + 抽样全白 → 返回 null + 文字提示」，`c1fb7fb5` 把提示细化为
「WebView 没有挂在窗口上」。两者都只是把失败说清楚，没有解决。

## 2. 目标

- 浏览器页没打开时，`browser.screenshot` 也能返回当前页面的真实画面（≤ 900ms 额外开销）
- 不改变用户可见行为：不闪一下、不抢焦点、不动滚动位置、不打断页面
- 失败时仍然给出可操作结论，不返回白块

**非目标（一期不做）**：App 完全切到后台时截图。这个要常驻可见的 overlay 窗口，见 §4 方案 B。

## 3. 前提（已确认）

- 单 Activity 架构：`RouteActivity` 承载 Compose，浏览器页是其中一个路由
- `BrowserPage.kt` 里 `AndroidView(factory = { session.container.apply { (parent as? ViewGroup)?.removeView(this) } })`，
  说明 container 本来就支持在父节点之间搬家，摘挂是既有行为，不是新引入的
- `RikkaHubApp : Application()`，可在此注册 `ActivityLifecycleCallbacks`
- 目前没有任何「当前 Activity」的记录（grep `currentActivity` 无结果），需要新建

## 4. 方案对比

| 方案 | 做法 | 额外权限 | 后台可用 | 主要副作用 | 结论 |
|---|---|---|---|---|---|
| **A. decorView 离屏挂载** | container 挂到当前 Activity 的 decorView，定位到屏幕外 | 无 | 否 | 触发一次尺寸变化/重排 | **推荐，一期** |
| B. WindowManager overlay | `TYPE_APPLICATION_OVERLAY` 悬浮窗承载 | `SYSTEM_ALERT_WINDOW` | 是 | 要权限弹窗、打扰用户、层级问题 | 二期可选 |
| C. 不可见 Dialog | Dialog 内挂 container，show 后画 | 无 | 否 | 抢焦点、输入法抖动、动画 | 备选 |
| D. PrintDocumentAdapter | 生成 PDF 再栅格化 | 无 | 未验证 | 输出是打印布局不是屏幕布局，链路重 | 不采用 |
| E. 只给文字 | 维持现状 | — | — | 模型看不到布局 | 兜底保留 |

选 A 的理由：不需要新权限、不新增窗口层级、复用现有 container 搬家的机制，改动集中在一个新类里。
C 被排除是因为 Dialog 会走窗口焦点变化，在聊天界面弹一个不可见窗口风险更高，收益相同。

## 5. 一期详细设计（方案 A）

### 5.1 组件

**`ActivityTracker`（新增，`data/browser/ActivityTracker.kt`）**

```kotlin
object ActivityTracker : Application.ActivityLifecycleCallbacks {
    @Volatile private var resumed: WeakReference<Activity>? = null
    fun install(app: Application) = app.registerActivityLifecycleCallbacks(this)
    fun current(): Activity?   // 仅返回 !isFinishing && !isDestroyed 的 resumed Activity
}
```

在 `RikkaHubApp.onCreate()` 里 `ActivityTracker.install(this)`。
只跟踪 `onActivityResumed/Paused`，用 WeakReference，不持有强引用。

**`BrowserOffscreenHost`（新增，`data/browser/BrowserOffscreenHost.kt`）**

职责单一：把一个 View 临时挂到窗口上、等它真的能画、回调、再摘掉。

```kotlin
class BrowserOffscreenHost {
    /** 挂到当前窗口并保证至少画过一帧；返回 null 表示挂不上（没有 Activity / 超时） */
    suspend fun <T> withAttached(
        view: View,
        size: IntSize,
        timeoutMs: Long = 900,
        block: () -> T,
    ): T?
}
```

内部流程（全部主线程）：

1. `if (view.isAttachedToWindow) return block()` —— 已经挂着就直通
2. 取 Activity，没有 → 返回 null（记 `NO_ACTIVITY`）
3. `decor = activity.window.decorView as ViewGroup`，`decor.addView(view, FrameLayout.LayoutParams(w, h).apply { leftMargin = -w - 8 })`
   —— 完全放到屏幕左侧外，避免闪一下
4. 等两帧 + 60ms（`Choreographer.postFrameCallback` 两次 → `delay(60)`），给 Chromium 合成器出图的时间
5. 执行 `block()`（draw 到 Bitmap）
6. `finally { (view.parent as? ViewGroup)?.removeView(view) }`

超时用 `withTimeoutOrNull(timeoutMs)` 包住 3~5 步，任何异常都走 finally 摘除。

### 5.2 尺寸策略

页面按什么尺寸渲染，就按什么尺寸截图。优先级：

1. `lastViewport`：上一次 attach 时的实际尺寸（用户真看到的样子），存到 BrowserSession
2. 屏幕宽 × 屏幕高 × 0.78（估浏览器页视口：去掉状态栏、地址栏、标签栏）
3. `displayMetrics` 兜底

一期只截视口，不截长图——长图在离屏渲染里会被裁成空白（`draw` 只出可视区）。

### 5.3 与现有代码的接缝

`BrowserSession.screenshot()` 改为：

```kotlin
suspend fun screenshot(maxHeight: Int = 4000): Bitmap? = withContext(Dispatchers.Main) {
    if (view.isAttachedToWindow) return@withContext drawNow(view)   // 原逻辑
    val size = lastViewport ?: estimateViewport()
    host.withAttached(view, size) { drawNow(view) }?.also {
        if (it.isBlankShot()) lastScreenshotNote = "挂上了但画出来还是空白"
    } ?: run { lastScreenshotNote = host.lastFailure; null }
}
```

`lastScreenshotNote` 增加三种取值：
- `NO_ACTIVITY`：App 不在前台/没有窗口，请用户打开浏览器页
- `ATTACH_TIMEOUT`：挂载超时，重试一次
- `BLANK_AFTER_ATTACH`：挂上了仍空白（页面本身是空白页或渲染异常）

`BrowserTools.screenshot` 的文案不变，直接透传 `lastScreenshotNote`。

### 5.4 并发

- 截图全过程加 `Mutex`，防两次截图同时挂载（`click` 分支也会调 `screenshotThumbnail`）
- 挂载期间设 `aiAction = "screenshot"`，UI 顶部提示条已能显示，用户能看到 AI 在操作
- 挂载期间其他 `browser` action 直接返回 `BUSY`，不排队——避免导航与截图交叉

### 5.5 副作用与恢复

| 副作用 | 处理 |
|---|---|
| 尺寸变化触发页面重排 | 用 `lastViewport` 保持和用户看的一致；只截视口 |
| 滚动位置可能被 clamp | 进入前记 `scrollY`，出来用 `evaluate` 恢复 |
| 页面 resize 事件（canvas/图表） | 只截视口、用完立刻摘，影响窗口 < 1s |
| 用户正好在看浏览器页 | `isAttachedToWindow == true` 时直通，不搬动 |

## 6. 代码改动清单

| 文件 | 类型 | 改动 |
|---|---|---|
| `data/browser/ActivityTracker.kt` | 新增 | resumed Activity 弱引用 |
| `data/browser/BrowserOffscreenHost.kt` | 新增 | 挂载/等帧/超时/摘除 |
| `RikkaHubApp.kt` | 改 | `ActivityTracker.install(this)`，约 2 行 |
| `data/browser/BrowserSession.kt` | 改 | screenshot 分支、`lastViewport`、失败原因枚举 |
| `data/ai/tools/BrowserTools.kt` | 改 | 文案透传（已有 lastScreenshotNote 通道） |
| `app/src/test/.../BrowserOffscreenHostTest.kt` | 新增 | 挂上/摘除、超时、已挂载直通 |

估：新增约 200 行，改动约 60 行。

## 7. 风险与回滚

| 风险 | 概率 | 缓解 |
|---|---|---|
| 挂载瞬间页面重排，用户看到跳动 | 低（挂载时用户不在浏览器页） | 屏幕外定位 + 用完立即摘 |
| 某些 ROM 对屏幕外区域不绘制 | 中 | 实测；兜底改为屏幕内 1×1 偏移 + alpha 0.02 |
| 与用户操作竞争 | 低 | Mutex + `BUSY` |
| attach 失败导致容器残留在 decorView | 低 | `finally` 摘除 + 超时兜底 |

回滚：加一个 `Settings.browserOffscreenScreenshot`（默认开），出问题一键关，退回文字诊断。

## 8. 验收标准

1. 浏览器页未打开时 `screenshot` 返回真实画面（颜色非全白，含页面主色）
2. 截图前后 `scrollY`、DOM 元素数量不变（`evaluate` 对比）
3. 用户正看浏览器页时截图**不**触发挂载（日志确认走直通分支）
4. 连续 5 次截图后 `decorView.childCount` 回到原值（不残留）
5. App 完全在后台时返回 `NO_ACTIVITY` 文案，不崩溃
6. 单测覆盖：已挂载直通、挂载后摘除、超时返回 null

## 9. 分期

- **一期**（本文档）：方案 A，覆盖「App 在前台、用户在看聊天」这个真实场景，也就是 AI 99% 的工作状态
- **二期**（可选）：方案 B overlay 窗口，覆盖 App 切后台的情况；需要用户授予悬浮窗权限，收益有限，先不做