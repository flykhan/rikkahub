# RikkaHub 定制分支开发计划（环境变量 / 内置浏览器 / 工作区导出导入）

- 仓库：https://github.com/flykhan/rikkahub（fork 自 rikkahub/rikkahub）
- 分支：`feat/env-browser-backup`
- 基线：master @ 2026-12-02
- 状态：**草案，待讨论**。确认后再动手，未经确认不改代码。

---

## 0. 三个阶段与总目标

| 编号 | 功能 | 一句话 |
|---|---|---|
| A | 环境变量 | 在 App 里配变量，所有工作区共用，AI 工具输出自动遮蔽密钥 |
| B | 内置可操作浏览器 | AI 能开网页、点击、输入、滚动、截图；用户能看能接管 |
| C | 工作区导出导入 | 一键打包整个工作区（文件 + rootfs 用户数据 + 工具清单），一键还原 |

参考实现：
- A：Kelivo「设置 → 环境变量」页（隐私模式 + 添加变量，所有工作区共用）
- B：Kelivo 浏览器（标签页 / 历史 / 下载 / 让 AI 处理此页 / 浏览器设置）、ExTV/rikkahub-agent 的内置浏览器
- C：Vstory/RikkaHub-X 的工作区归档（`rikkahub-workspace` v2 格式）

---

## 1. 现状调研（都是代码事实，不是猜的）

### 1.1 proot 的启动方式

`workspace/src/main/java/me/rerere/workspace/ProotShellRunner.kt`

- 非交互命令：`buildCommand()` 拼出 `libproot_exec.so --root-id --link2symlink --kill-on-exit -r <linuxDir> -w <cwd> -b <filesDir>:/workspace ... <shell> -l -c <script>`
- rootfs 内的变量用**命令行位置参数**传，不走 ProcessBuilder 的 env：
  ```kotlin
  command += ROOTFS_ENV          // PATH/HOME/TERM/LANG 等
  command += listOf("CI=true", "NO_COLOR=1", "PAGER=cat", shell, "-l", "-c", script, ...)
  ```
- 交互终端：`terminalLaunch()`，`args += ROOTFS_ENV` 之后跟 `USER=root`、`SHELL=<shell>`。
- ProcessBuilder 的 env 只放 proot 自身的：`PROOT_LOADER`、`PROOT_TMP_DIR`、`TMPDIR`、`PROOT_NO_SECCOMP`。

**结论：加自定义变量的注入点非常明确，就是把 `KEY=VALUE` 追加到 `ROOTFS_ENV` 后面，命令和终端两处都改。**

### 1.2 设置存储

- `app/.../data/datastore/Settings.kt`：`data class Settings`，字段如 `webServerEnabled`、`webServerPort`
- `app/.../data/datastore/PreferencesStore.kt`：DataStore Preferences，已有 `PreferenceStoreV1..V5Migration`
- **加新字段要写 V6 迁移**，否则老用户升级会丢配置。

### 1.3 浏览器

- 已有 Compose WebView 封装：`ui/src/main/java/me/rerere/ui/webview/WebView.kt`，`WebViewState` 支持 `loadUrl()`、`loadData()`、`interfaces`（JS bridge）
- 已有完整页面 `WebViewPage`（RouteActivity 里 `Screen.WebView`），工作区文件编辑器也用它预览 HTML
- **没有的**：地址栏 / 标签页 / 历史 / 下载；`WebViewState` 也没暴露 `evaluateJavascript` 的公开方法
- 结论：底子在，缺的是「会话管理 + JS 执行 + 截图 + AI 工具」这层。

### 1.4 工作区导出

- 官方只有「文件页导入导出」，没有整体打包
- 目录结构：`<baseDir>/<root>/{files/, linux/, tmp/}`，`files/` 挂到 proot 的 `/workspace`
- `RootfsInstaller` 已有 tar 解包能力（gzip/xz），`WorkspaceManager` 管目录

---

## 2. 功能 A：环境变量

### 2.1 目标

- 在「设置 → 扩展管理 → 工作区 → ⋮ → 环境变量」里增删改
- **所有工作区共用**（与 Kelivo 一致），修改对新的 Agent 命令和新建的终端会话生效
- 「隐私模式」开关：开启后，工具输出回给模型前，**长度 ≥ 5 字符**的变量值替换成 `[REDACTED]`；短值不遮蔽（避免误伤 `1`、`true` 这类开关值）
- 本地日志保留原文

### 2.2 数据模型

```kotlin
data class WorkspaceEnvVar(
    val key: String,
    val value: String,
    val secret: Boolean = true,   // 参与遮蔽
)
```
- 存进 Settings：`val workspaceEnvVars: List<WorkspaceEnvVar> = emptyList()`
- PreferencesStore 加 `stringPreferencesKey("workspaceEnvVars")`，JSON 序列化 + V6 迁移

### 2.3 注入

- `WorkspaceShellContext` / `WorkspaceTerminalContext` 增加 `envVars: List<WorkspaceEnvVar>`
- `ProotShellRunner` 在 `ROOTFS_ENV` 后追加 `KEY=VALUE`，值用单引号包裹并转义内嵌单引号（`'` → `'\''`），避免空格/`$`/反引号导致解析错误
- key 校验：`^[A-Za-z_][A-Za-z0-9_]*$`，非法直接拒绝并在 UI 报错
- SSH 工作区：`SshShell` 的 exec 命令前拼 `export KEY=...;`（JSch 的 `setEnv` 服务端不一定放行，用 export 更稳）

### 2.4 遮蔽

- 位置：工具结果回填给模型前统一处理（`GenerationHandler` 拿 `WorkspaceCommandResult` 的地方），而不是在 UI 层，避免模型看到明文
- 策略：开关开启 → 取 secret 变量、按值长度降序替换（长的先替换，防止短值先命中导致长值漏网）→ 值长度 < 5 跳过
- 边界：只处理工具输出（stdout/stderr/文件内容），不处理用户手动输入

### 2.5 UI

仿 Kelivo 截图：顶部「隐私模式」开关 + 说明文字；下面列表（空态文案「还没有环境变量」）；底部「+ 添加变量」；每项右侧编辑/删除。字段：变量名、值（默认密码框，可切换明文）。

### 2.6 验收

1. 终端里 `echo $GITHUB_TOKEN` 有值
2. AI 跑 `env | grep GITHUB` 时，工具结果里是 `[REDACTED]`
3. 关掉隐私模式后能看到原文
4. 重启 App 后变量还在
5. 值里带空格、引号、`$` 的命令正常执行

### 2.7 已知取舍

- 变量通过命令行传给 proot，因此 **rootfs 内 `ps` 能看到完整命令行**。工作区只有自己用，暂时接受；若你要更严，可改为写入临时 env 文件 + `set -a; . file`，代价是多一次文件读写和清理。
- 备份导出（RikkaHub 自带的 settings.json）会带明文变量值，和现在 apiKey 的处理口径一致。若要加密需另做，见决策点。

---

## 3. 功能 B：内置可操作浏览器

### 3.1 目标

AI 能：打开 URL → 读取正文/HTML → querySelector 点击/填表 → 滚动 → 截图 → 读多图；用户能：看到同一个页面、自己接管、翻历史。

### 3.2 技术路线

**主路线（应用内 headless WebView）**

- 新增 `BrowserSessionManager`（Application 作用域单例），管理 N 个 `BrowserSession`
- 每个 session 持有一个用 **Application context + 主线程 Looper** 创建的 WebView，不依赖页面存活
- 需要的封装（扩展现有 `ui/webview`）：
  - `evaluateJavascript(script, onResult)`：`WebViewState` 对外暴露
  - `snapshot()`：`measure()` + `layout()` + `draw(Canvas(Bitmap))` 出图
  - Cookie / UA / JS 开关沿用 WebSettings
- AI 工具（前缀 `browser_`，默认需要审批，可配置）：

| 工具 | 入参 | 返回 |
|---|---|---|
| `browser_open` | url | 标题 + 正文摘要 + 当前 url |
| `browser_read` | selector? | 目标区域 innerText |
| `browser_html` | selector? | outerHTML（截断 64KB） |
| `browser_query` | selector | 命中元素的简要属性列表（数量上限 30） |
| `browser_click` | selector | 是否命中 + 点击后 url |
| `browser_type` | selector, text | 是否命中 |
| `browser_scroll` | dy 或 top/bottom | 当前 scrollY |
| `browser_screenshot` | fullPage? | 图片（多模态返回） |
| `browser_back` / `browser_close` / `browser_tabs` | – | 状态 |

- 工具实现：JS 片段由 Kotlin 拼接，selector 走 `JSONObject.quote()` 转义，禁止把模型给的字符串直接当 JS 代码执行（只当选择器参数）

**备选路线（零改动）**：MCP 挂一个 headless 浏览器（Playwright / browser-use），跑在服务器上。不改 App、不占手机内存，缺点是依赖网络和服务器。**建议先做这个当过渡，同时开发主路线**。

### 3.3 用户侧页面

- 新 `BrowserPage`：地址栏、前进/后退、刷新、标签页列表、历史、（可选）下载
- 从聊天里的工具卡片点进去 → 直接看 AI 正在看的那个页面（按 tab id 关联）
- 「让 AI 处理此页」按钮：把当前页面文本塞进输入框作为上下文

### 3.4 分期

- **B1 只读**：open / read / html / screenshot + 只读浏览页（3 天量级）
- **B2 交互**：query / click / type / scroll / back（2-3 天）
- **B3 会话**：多标签、历史、下载、让 AI 处理此页（2-3 天）

### 3.5 风险

- WebView 在后台被系统回收 → 会话丢失，需要重建并提示
- 重页面内存占用大（4 个标签 ≈ 几百 MB），限制并发标签数（默认 3）
- 反爬/登录墙：用 WebView 自带 Cookie，登录一次可用；需注意不要把凭据外泄给模型
- 截图对 canvas/视频页面可能空白（硬件合成层），必要时退回 DOM 文本

---

## 4. 功能 C：工作区导出导入

### 4.1 目标

一个 `.tar.gz` 装下整个工作区，换机、备份、修坏掉的工作区都用它。

### 4.2 归档内容

```
manifest.json          # 格式标识/版本/工作区 id/名称/创建时间/App 版本
files/                 # 工作区文件区（用户项目）
rootfs/etc, root, home, usr/local, opt
                       # rootfs 用户数据层
tools/tools.txt        # apt 手工包、pip3、npm -g、/usr/local/bin 清单
tools/restore-tools.sh # 一键补装
```

**不打包**：rootfs 系统本体（`/usr/bin`、`/usr/lib` 等，由安装 Rootfs 复现）、`/tmp`、`/var/cache`、`/var/lib/apt/lists`。
**排除的敏感/机器级文件**：`etc/shadow`、`etc/gshadow`、`etc/machine-id`、`etc/resolv.conf`、`ssh_host_*_key`。

### 4.3 导入

- 先预览：工作区名、工具数、是否含文件区、是否含用户数据、将覆盖还是新建
- 解包到 staging → 校验 → 合并（同 id 覆盖，无 id 新建）
- 安全限制（照抄 X 版的做法，这些是被验证过的坑）：
  - 解压总量 ≤ min(可用空间 × 40%, 8 GiB)
  - 条目数 ≤ 200,000
  - 路径前缀校验，拒绝通过符号链接逃逸
  - 解包前先确认目标工作区 rootfs 已就绪

### 4.4 分期

- **C1** 导出（1-2 天）——先能备份，最急
- **C2** 导入覆盖同一工作区（1-2 天）
- **C3** 跨机迁移 + 环境未装时暂存（1 天）

### 4.5 与 X 版的关系

字段尽量对齐 `rikkahub-workspace` 格式，争取做到「我们的包 X 版能读」。是否反向兼容，见决策点。

---

## 5. 工程安排

- **分支**：建议一个功能一个分支（`feat/env-vars`、`feat/workspace-archive`、`feat/browser`），都从 `master` 切，分别可回滚。现在开的 `feat/env-browser-backup` 当集成分支。
- **跟上游**：每功能尽量新增文件，只在上游文件里做**最小 hook**（`ProotShellRunner` 2 处、`Settings` 1 处、`WorkspacePage` 1 处、`GenerationHandler` 1 处、`RouteActivity` 1 处），方便 rebase。
- **构建**：仓库已有 `.github/workflows/daily-build.yml`、`release.yml`；新功能不开源到 Actions 之外，用自己的 workflow 出 APK 并签名（沿用现有 keystore）。
- **测试**：
  - 单元测试：env 参数拼装（含引号/空格）、遮蔽替换、归档路径校验
  - 手动清单：见各功能「验收」
- **国际化**：新增文案全部走 `strings.xml`，中英各一份（上游只收英文 PR，见决策点）。

---

## 6. 里程碑（工作量按业余时间估，非承诺）

| 里程碑 | 内容 | 估时 |
|---|---|---|
| M1 | 环境变量全链路（数据 + 注入 + 遮蔽 + UI + 测试） | 1-2 天 |
| M2 | 工作区导出 + 导入 | 3-4 天 |
| M3 | 浏览器 B1（只读） | 3 天 |
| M4 | 浏览器 B2（交互） | 2-3 天 |
| M5 | 浏览器 B3（标签/历史/下载） | 2-3 天 |

每个里程碑出一个可安装 APK，你把问题攒着一起反馈，比边改边装更省事。

---

## 7. 需要你拍板的点

1. **分支结构**：三个功能分开三个分支（能单独回滚），还是全在一个分支（好一次性装）？
2. **环境变量范围**：全局共用（Kelivo 做法，简单）还是每个工作区一套（更灵活，UI 和数据都复杂一档）？
3. **变量加密**：现在 `settings.json` 导出是明文，apiKey 也是这样。环境变量按同样口径（明文）可以吗？还是要求加密存储？
4. **浏览器做到哪一步**：只读（B1）够用，还是必须能点击/填表（B1+B2）？后者多 3 天，且要处理登录态。
5. **先做哪个**：我建议顺序 A → C → B（A 最快见效，C 是备份刚需，B 最费劲）。你有不同优先级吗？
6. **是否给上游提 PR**：只自己用（可以随意加中文、不用管代码风格），还是准备提 PR（要英文文案、要单测、要跟维护者沟通）？

---

## 8. 明确不做

- 不做 iOS / 桌面端适配
- 不做 rootfs 系统本体备份（可重装，体积大）
- 不做云端同步（工作区归档只落本地/共享存储）
- 不在浏览器功能里做账号密码托管（登录仍由用户在 WebView 里手动完成）