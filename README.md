<div align="center">
  <img src="docs/icon.png" alt="App Icon" width="100" />
  <h1>RikkaHub+</h1>

> **RikkaHub+** is [flykhan](https://github.com/flykhan)'s personal fork of [RikkaHub](https://github.com/rikkahub/rikkahub).
> Separate package name `com.flykhan.rikkahub` so it can coexist with the official app.
> Adds global workspace environment variables (with output redaction), workspace archive export/import, a built-in browser shared with the user, and sub-agents with plan approval and a trace viewer.
> Download / auto-update: [Releases](https://github.com/flykhan/rikkahub/releases) · works with Obtainium.


A native Android LLM chat client that supports switching between different providers for
conversations 🤖💬

Click to join our Discord server 👉 [【RikkaHub】](https://discord.gg/9weBqxe5c4)

[简体中文](README_ZH_CN.md) | [繁體中文](README_ZH_TW.md) | English
</div>

<div align="center">
  <img src="docs/img/poster.png" alt="RikkaHub" width="800" />
</div>

## 🚀 Download

🔗 [Download RikkaHub+ from Releases](https://github.com/flykhan/rikkahub/releases) — package `com.flykhan.rikkahub`, add this repo to Obtainium for auto updates

🔗 Upstream RikkaHub: [GitHub](https://github.com/rikkahub/rikkahub) · [Website](https://rikka-ai.com/download)

> [!WARNING]
> There are many forked versions of RikkaHub. Issues with forks are unrelated to RikkaHub, so please use forks with caution to avoid privacy leaks or excessive permission requests.

## 🧩 RikkaHub+ 相对上游的完整变更

本仓库是 [RikkaHub](https://github.com/rikkahub/rikkahub) 的个人 fork。截至 2026-12-03，相对上游 master 共 100 个提交、约 120 个文件。下面写的是**实际行为**，不是计划。

### 1. 打包、签名与发布

| 项 | 说明 |
|---|---|
| 包名 | `com.flykhan.rikkahub`，可与官方版共存安装 |
| 应用名 | RikkaHub+ |
| 签名 | 自签名；签名参数只存在 GitHub Actions secrets，工作流运行时还原，仓库里没有明文密码 |
| 发版触发 | 推送 `v<上游版本>-fly.<序号>` 标签；只认带 `-fly.` 的标签，功能分支的临时标签不会触发 |
| 产物 | arm64-v8a / x86_64 / universal 三个 APK，命名 `RikkaHubPlus-<tag>-<abi>.apk` |
| 自动更新 | versionCode 按 fly 序号递增，Obtainium 能识别为更新 |
| CI | 新增 `CI Compile`：推 `feat/**`、`build/**` 自动编译 + 单测，不产 APK |
| 清理 | 删除上游的每日定时构建与废弃的 build-apk 工作流 |

### 2. 工作区环境变量

- 全局一套环境变量（不按工作区分），在「工作区 → 环境变量」里增删改
- 注入工作区 shell，普通命令与只读身份都能读到
- **输出脱敏**：工具输出里出现的密钥值会被 `WorkspaceEnvRedactor` 替换，避免被模型复述或写进日志
- 备份里的「环境变量」选项支持密码加密导出：
  - PBKDF2-HMAC-SHA256（12 万次迭代）派生密钥 + AES-256-GCM
  - 密文带 `enc:v1:` 前缀；密码本身不写进备份
  - 换机后需在新设备上设置同一个备份密码才能解开；密码不匹配只影响这些值，其它备份照常恢复
  - 恢复时会提示有多少个环境变量因密码不匹配被跳过

### 3. 工作区归档

- 导出 / 导入 tar.gz，默认文件名 `RikkaHubPlus-<工作区>-<日期>.tar.gz`
- 三个档位：
  - `FULL`：文件区 + rootfs 用户数据（etc/root/home/usr/local/opt），换机可直接恢复
  - `MINIMAL`：只打文件区，几百 KB，适合只备份项目文件
  - `PRIVATE`：完整档位再排除密钥、shell 历史与私密配置，适合放到共享存储
- 导出显示真实进度条，导入显示不确定进度；处理中显示旋转图标，结束后显示对勾或叉

### 4. 内置浏览器

**页面**
- 用户和 AI 共用同一个 WebView（不是隐藏副本），登录态、表单、滚动位置都是同一份
- 多标签、书签（可导出）、下载与下载记录、独立浏览器设置
- 入口在聊天输入面板；AI 操作时顶部显示提示条，可随时暂停或继续

**`browser` 工具**
- 动作：`open` `read` `html` `click` `type` `submit` `scroll` `wait_for` `evaluate` `exists` `links` `screenshot` `back` `reload` `close` `status`
- `read` 支持 `selector` 与 `max_chars`；`links` 直接列页面入口
- 点击/提交后不立即读页面：先观察 URL 与 DOM，检测到导航就等 `readyState=complete` 再稳定 600ms；只有 1.5 秒内毫无变化才判定「没跳转」
- 点不到元素时按 `text` 在页面里模糊匹配，返回**唯一 CSS 路径**作为候选，不让模型猜选择器
- `open` 会忽略上一页迟到的加载事件，避免把上一页标题/正文当新页；并发调用串行化
- 截图按视口比例、限制长边、JPEG 85%；WebView 不在前台时检测空白并返回文字提示，不再丢白块
- 「让 AI 处理此页」：抓正文（上限 8000 字）+ 前 20 个链接，退回对话自动发送，不需要复制粘贴

### 5. 子代理（`spawn_agent`）

**角色分工**

| 角色 | kind | 工具 | 产物 |
|---|---|---|---|
| 队长 | 主对话 | 只派活与汇总 | 任务书 |
| 参谋 | `plan` | 只读 + 只读 shell | 分步计划 |
| 士兵 | `worker` | shell + 读写，限 `write_paths` | 四段式回报 |
| 侦察兵 | `explore` | 只读 + 只读 shell | 事实结论 |

**审批链路**
- 派 worker 会先由参谋出计划，返回 `plan_id`（10 分钟有效），等用户批准
- 批准后重新调用时，计划正文按 `=== TASK n ===` 切段写进对应 worker 的任务书
- 计划带 worker 清单指纹：批准时派的人被增删或换序会返回 `PLAN_MISMATCH`，不会把 A 的计划套到 B 上
- 计划过期或已被使用返回 `PLAN_EXPIRED`，不会静默无计划执行

**边界**
- worker 必须声明 `write_paths`，多个 worker 之间路径不能重叠；写文件工具越界返回 `PATH_NOT_ALLOWED`
- explore/plan 的 shell 走只读守卫：`rm/mv/cp/mkdir/touch/apt/systemctl`、写文件重定向（`2>/dev/null` 放行）、`sed -i`、`git commit/push/reset`、`pip/npm install`、`sudo`、`node -e` 等返回 `READONLY_VIOLATION`
- 子代理默认不拿 MCP 服务器工具，也不给 `browser`（全局单 WebView，并行会串台）
- 单个子代理超时 10 分钟，轮次上限默认 40

**运行与查看**
- 并行执行，最多 3 个并发
- 每个子代理一张独立状态卡片：类型、步数、当前工具、耗时，可单独停止
- 运行中可追加指令，下一轮模型调用时带进去
- 每步轨迹落盘到 `files/subagent_traces/<runId>.jsonl`，单任务上限 2MB
- 卡片每行可点开全屏详情：时间线（任务 → 思考 → 工具调用/结果 → 结论），顶部 chips 切换同批任务，支持左右滑动

### 6. 品牌与图标

- 界面文案统一为 RikkaHub+，上游仍叫 RikkaHub 的地方全部改掉
- 新启动图标：黑底橙红兔子，含单色层
- 通知小图标换成橙红兔子
- 首页说明、海报、文档图标同步

### 7. 构建与发布

```bash
./gradlew assembleGithubRelease
```

发布走标签，工作流会编译、签名、发 Release：

```bash
git tag v3.3.4-fly.64
git push origin v3.3.4-fly.64
```

### 与上游同步

```bash
git remote add upstream https://github.com/rikkahub/rikkahub.git
git fetch upstream master
git rebase upstream/master
```

> 注意：本 fork 的 master 可能被强制推送过，同步前先 `git fetch` 确认上游位置，避免把旧基底的提交推上去。

## 💖 Sponsors

| Sponsor | Description |
|:---:|:---|
| <img src="docs/sponsors/yuncai.png" alt="云彩 AI" width="120" /><br /><b><a href="https://yuncai.chat/sign-up?utm_source=rik">云彩 AI☁️</a></b> | <b>云彩 AI — 让每一次心动，都在云彩相逢</b><br />站内主打 <b>AI RP（AI 角色扮演）</b>，稳定提供 <b>Claude、Gemini</b>，更有<b>自部署 DeepSeek 毫无限制</b>，畅聊无阻！价格实惠，<b>入站即送免费额度</b> 👉 <a href="https://yuncai.chat/sign-up?utm_source=rik">点击立即体验</a> |
| <img src="docs/sponsors/cheapai.png" alt="CheapAI" width="50" /><br /><b><a href="https://cheapai.info/sign-up?utm_source=rik">CheapAI💸</a></b> | <b>CheapAI — 人如其名，把 API 价格打下来</b><br />独创<b>动态倍率</b>机制，随号池实时调价，花更少的钱跑更多 Token。预算有限直接冲高折扣的<b>跌破底价</b>；需要高稳也有<b>Pro / 官 Key 分组</b>可选，支持多种便捷支付 👉 <a href="https://cheapai.info/sign-up?utm_source=rik">立马省钱</a> |
| <img src="docs/sponsors/sta1n.png" alt="STA1N API" width="50" /><br /><b><a href="https://sta1n.ai">STA1N API🍪</a></b> | 感谢<a href="https://sta1n.ai">STA1N API</a>对本项目的赞助！STA1N API 是一家专注于 RP（角色扮演）的 API 提供商。 |
| <img src="docs/sponsors/api-mart.png" alt="APIMart" width="50" /><br /><b><a href="https://go.apimart.ai/gh-rikkahub">APIMart</a></b> | Thanks to APIMart for sponsoring this project! APIMart is a low-cost API platform for AI image & video generation — GPT-Image-2 from $0.006/image, 160+ images per dollar. One async API covers both image and video: submit a task, get an ID, fetch results via polling or callback. Batch tens of thousands of images without timeouts, switch models without changing code. Pay-as-you-go with no monthly fee — <a href="https://go.apimart.ai/gh-rikkahub">sign up here</a> to get started. |
| <img src="docs/sponsors/naapi.png" alt="NaAPI 钠API" width="50" /><br /><b><a href="https://naapi.cc/register?aff=rikkahub">NaAPI 钠API</a></b> | 感谢<a href="https://naapi.cc/register?aff=rikkahub">NaAPI</a>（naapi.cc）对本项目的赞助！NaAPI 是一个兼容 OpenAI 的 LLM 网关，以优惠价格稳定提供 OpenAI、Anthropic、Google 等厂商的 300+ 款模型。只需一个 Base URL 和一个 Key 即可接入；多线路冗余、自动故障切换，长链路 SSE 不中断；严格按量付费，充值 1:1，无需订阅，无隐藏加价。 |
| <img src="docs/sponsors/maru.png" alt="MaruCode" width="50" /><br /><b><a href="https://api.muteki.site/register?aff=Rikkahub&promo=Rikkahub">MaruCode</a></b> | <b><a href="https://api.muteki.site/register?aff=Rikkahub&promo=Rikkahub">MaruCode</a></b> 是一家偶尔做做慈善的小破站 API，自营号池，主要提供 Codex、Claude Code、GPT Image 等主流模型，支持 Websocket 协议，明码标价(Codex 0.25x, CC 1.5x)，透明汇率(1:1)，<a href="https://api.muteki.site/register?aff=Rikkahub&promo=Rikkahub">新用户注册送 2 刀</a>。<a href="https://images-2.muteki.site">生图工作台🖼️</a> |

## ✨ Features

- 🎨 Material 3 Expressive design
- 📦 Workspace: a proot-based Linux agent environment
- 📱 Phone Use: let the AI operate your phone
- 🎬 Media generation (image and video)
- 🔄 Multiple AI Provider Support: custom API / URL / models (all OpenAI, Google, Anthropic compatible api)
- 🖥️ Web access for multi-platform use
- 🛠️ MCP and Skills support
- 📝 Markdown Rendering (with code highlighting, Latex formulas, tables, Mermaid)
- 🔍 Search capabilities (Exa, Tavily, Zhipu, LinkUp, Brave, Perplexity, etc.)
- 🧩 Prompt variables (model name, time, etc.)
- 🤳 QR code export and import for providers
- 🤖 Agent customization
- 🧠 File-based memory
- 📝 AI Translation
- 🌐 Custom HTTP request headers and request bodies
- 💌 Silly Tavern character card import

## ✨ Development

> [!IMPORTANT]
> This project does not accept pull requests (PRs).

This project is developed using [Android Studio](https://developer.android.com/studio).

Technology stack documentation:

- [Kotlin](https://kotlinlang.org/) (Development language)
- [Koin](https://insert-koin.io/) (Dependency Injection)
- [Jetpack Compose](https://developer.android.com/jetpack/compose) (UI framework)
- [DataStore](https://developer.android.com/topic/libraries/architecture/datastore) (Preference data
  storage)
- [Room](https://developer.android.com/training/data-storage/room) (Database)
- [Coil](https://coil-kt.github.io/coil/) (Image loading)
- [Material 3 Expressive](https://m3.material.io/) (UI design)
- [Navigation 3](https://developer.android.com/guide/navigation/navigation-3) (Navigation)
- [Okhttp](https://square.github.io/okhttp/) (HTTP client)
- [kotlinx.serialization](https://github.com/Kotlin/kotlinx.serialization) (JSON serialization)

> [!TIP]
> You need a `google-services.json` file at `app` folder to build the app.

## 💰 Donate

* [Ko-fi](https://ko-fi.com/reovodev)
* [爱发电](https://afdian.com/a/reovo)

## ⭐ Star History

If you like this project, please give it a star ⭐

<a href="https://www.star-history.com/?type=date&repos=re-ovo%2Frikkahub">
 <picture>
   <source media="(prefers-color-scheme: dark)" srcset="https://api.star-history.com/chart?repos=re-ovo/rikkahub&type=date&theme=dark&legend=top-left&sealed_token=qSytWeq7LkzQQViTjK0MYlvvA_qkfuwjOxOqgbRpLUZZwok5rO6LXhpVL7Mq-q3o89BfKpzE7g66BCy18H6eiqTsD8czD0J-HejLqmHy-npcvCTHu11wZw" />
   <source media="(prefers-color-scheme: light)" srcset="https://api.star-history.com/chart?repos=re-ovo/rikkahub&type=date&legend=top-left&sealed_token=qSytWeq7LkzQQViTjK0MYlvvA_qkfuwjOxOqgbRpLUZZwok5rO6LXhpVL7Mq-q3o89BfKpzE7g66BCy18H6eiqTsD8czD0J-HejLqmHy-npcvCTHu11wZw" />
   <img alt="Star History Chart" src="https://api.star-history.com/chart?repos=re-ovo/rikkahub&type=date&legend=top-left&sealed_token=qSytWeq7LkzQQViTjK0MYlvvA_qkfuwjOxOqgbRpLUZZwok5rO6LXhpVL7Mq-q3o89BfKpzE7g66BCy18H6eiqTsD8czD0J-HejLqmHy-npcvCTHu11wZw" />
 </picture>
</a>

## 📄 License

This project is licensed under the [GNU Affero General Public License v3.0](LICENSE) (AGPL-3.0).
