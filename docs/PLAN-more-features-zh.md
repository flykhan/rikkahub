# RikkaHub+ 后续四项功能计划书（调研版 v2）

- 状态：草案，待讨论
- 日期：2026-12-03
- 参考：OpenMinis（iOS/Android）、Operit AI（Android）、Claude Code、项目现有代码

---

## 零、参考项目速查

### OpenMinis 的做法
| 功能 | 它的实现 | 值得抄的点 |
|---|---|---|
| 定时任务 | AlarmManager 驱动；单次/每天/工作日/自定义；**任务卡片显示下次触发时间，可立即执行/跳过/取消**；每个任务有详情页（参数、状态、历史）；**App 被杀后错过的运行会补跑**；AI 可通过 `minis-schedule` 自己建任务 | 卡片化 + 补跑 + AI 自建任务 |
| 语音 | Send 等识别结果，卡住可重试或换模型；音量滑块；语音修正（把口误还原成英文术语）；Fish Audio 音色克隆 | 失败重试与换模型、音量控制 |
| 浏览器 | 多标签、**用户可随时接管**；本地 HTML 全屏预览；浮窗收起 | 接管 + 预览 |
| 子代理 | 完成的子代理可继续派活；Stop 只结束当前回合 | 可续派、粒度化停止 |
| 计划板 | AI 有独立任务列表（加/改/删/查）；**文件改动前打检查点，可回滚** | 计划板 + 文件检查点 |

### Operit 的做法
| 功能 | 它的实现 | 值得抄的点 |
|---|---|---|
| 工作流 | 可视化节点（触发/执行/条件/提取）；5 种触发：手动、定时（含 cron）、Tasker、意图、语音、App 启动 | 触发方式全、条件节点 |
| 计划模式 | v1.12 的 Plan-mode IPC：Agent 显式「先想后做」 | 计划与执行分离 |
| 语音 | 连续对话、本地 STT、**语音唤醒（关键词）**、多 TTS 供应商 | 唤醒词、本地识别 |

### Claude Code
- Plan mode / ExitPlanMode：先出计划，用户批准后才动手
- 子代理：工具 allowlist、禁止嵌套、独立上下文

---

## 一、子代理「先计划后执行」

### 现状
`spawn_agent` 已实现：四种 kind、并行、write_paths 校验、10 分钟超时、sidechain 记录。
worker 一被派出就直接改文件。

### 方案（融合 OpenMinis 计划板 + Claude Code plan mode）

**A. 计划闸门**
1. `kind == WORKER` 且声明 write_paths 时，先以 PLAN 模式跑一次，产出：要改哪些文件、怎么改、风险
2. 工具结果返回 `awaiting_approval: true` + 计划正文 + `plan_id`
3. 用户点「批准」→ 主对话带 `approved_plan_id` 再调一次，这次真正执行
4. 拒绝则返回「用户拒绝，请调整方案」
5. 计划缓存 10 分钟过期

**B. 计划板（可选，OpenMinis 的做法）**
- 给主对话一个轻量任务列表（`plan_add / plan_update / plan_list`），存在 `files/plans/<conversationId>.json`
- 在对话顶部显示「当前计划 3 项，完成 1」
- 让长任务有显式进度，而不是埋在工具调用里

### 实现要点
- 计划存 `files/subagent_plans/<id>.json`
- 工具卡片加「批准执行 / 改方案」按钮（复用现有工具审批 UI 的交互样式）
- 侦察/规划 kind 不走闸门

### 工作量
1-2 天（闸门）；计划板另 1-2 天。

### 决策点
- 只对写操作过闸门，还是所有 worker？建议只对写。
- 计划板要不要一起做？我建议先只做闸门，计划板看需求。

---

## 二、定时任务

### 现状
项目里**没有任何调度能力**（无 WorkManager / AlarmManager）。

### 方案（照 OpenMinis 的体验做，用 Android 的调度）

1. **调度层**：`AlarmManager.setExactAndAllowWhileIdle`（OpenMinis 用的也是 AlarmManager，比 WorkManager 更准点）
   - 需要 `SCHEDULE_EXACT_ALARM` / `USE_EXACT_ALARM` 权限（Android 12+）
   - 抢不到精确闹钟时降级到 `setAndAllowWhileIdle`
2. **补跑**：每次启动检查「上次预定时间 < 现在 且 未跑」→ 标记 `missed`，在任务卡片上提示「有 1 次错过，补跑？」（OpenMinis 的错过后补上）
3. **任务模型**：
   ```kotlin
   data class ScheduledTask(
       val id: Uuid,
       val name: String,
       val prompt: String,
       val assistantId: Uuid,
       val mode: RunMode,        // NEW_CONVERSATION / APPEND_TO_EXISTING / RERUN_LAST
       val repeat: Repeat,       // ONCE / DAILY(hh:mm) / WEEKDAYS / WEEKLY(days, hh:mm) / INTERVAL(minutes)
       val enabled: Boolean,
       val lastRunAt: Long?,
       val lastResult: String?,
       val missedRuns: Int,
   )
   ```
4. **执行**：闹钟触发 → 前台服务跑一次 `runAgent` → 结果存库 + 通知；失败重试 2 次
5. **UI**（照 OpenMinis 的卡片）：
   - 设置 → 定时任务：列表 + 新建
   - 聊天页顶部小胶囊：倒计时到下次运行、可立即执行/跳过/取消
   - 每个任务有详情页：参数、状态、运行历史
6. **AI 自建任务**：给一个 `schedule_task` 工具，让 AI 按自然语言创建（OpenMinis 的 `minis-schedule`）

### 已知道的问题
- 国产 ROM 会杀后台：需要引导加电池白名单 + 自启动
- 长任务必须有前台服务
- 精确闹钟权限被拒时只能「大致准点」

### 工作量
3-4 天（调度 + 补跑 + 卡片 + 详情页 + 工具）。

### 决策点
- AlarmManager（准点）还是 WorkManager（省电、可能延迟）？建议 AlarmManager + 前台服务。
- 要不要 `schedule_task` 工具让 AI 自己建？建议要，和你的用法很搭（比如「每天检查上游更新」）。

---

## 三、浏览器与 AI 的实时联动

### 现状（2026-12-03 已改造）

**已改成一份 WebView**：浏览器页和 `browser` 工具用的是同一个 `BrowserSession`。
用户在浏览器页看到的就是 AI 正在操作的页面，登录态、表单、滚动位置、SPA 内存态天然一致。

- `BrowserSession` 持有一个 `FrameLayout` 容器，页面打开时挂进 Compose，关掉时容器留在 session 里、WebView 不销毁
- 状态（url／标题／进度／前进后退）用 compose state 暴露，地址栏和工具读同一份
- 打开第三方 cookie、允许混合内容，`target=_blank` 在本页打开
- `browser` 工具的 `close` 是 `reset()`：只清页面，不销毁 WebView

改造前的问题是两个独立 WebView 只共享 Cookie：你在 Bing 上，AI 在豆包上；你登录了，AI 那边还是未登录。

### 还能补的

- **AI 操作时同步打开浏览器页**：现在要用户自己点开才会看到（可做「自动显示」开关）
- **AI 正在操作的提示**：浏览器页顶部一条细提示条（「AI 正在操作」+ 停止按钮）
- **多标签**：目前 UI 有标签页列表但底层仍是一个 WebView（切标签 = loadUrl），要真多标签得改成 WebView 池

### 工作量

已完成约 1 天（含顶部「AI 正在操作」提示条 + 停止/继续）。剩余自动显示约半天，真多标签 2-3 天。

---

## 四、语音对话模式

### 现状（**已实现大部分**）
`VoiceMode.kt` + `VoiceSessionController.kt`：
- 服务端 VAD 流式 ASR（DashScope / OpenAI Realtime / 火山）
- 回复自动 TTS，支持只读引号、去括号
- `listenWhileReplying`：AI 说话时继续收音
- 音频焦点、切后台停止、权限申请

### 缺的（对照 OpenMinis / Operit）
| 能力 | OpenMinis | Operit | 我们 |
|---|---|---|---|
| 打断（开口即停 TTS） | ✅ | ✅ | 接口有，未接 VAD |
| Send 等待识别 + 失败重试/换模型 | ✅ | — | ❌ |
| 音量滑块 | ✅ | — | ❌ |
| 语音修正（口误还原术语） | ✅ | — | ❌ |
| 唤醒词 | 快捷指令 | ✅ 关键词唤醒 | ❌ |
| 离线识别兜底 | — | ✅ 本地 STT | ❌ |
| 耳机线控 | — | — | ❌ |

### 方案与工作量
1. **打断**（0.5 天）：监听 ASR 的 `speech_started` → `stopSpeaking()`
2. **Send 等待 + 重试/换模型**（1 天）：发送时等识别结果，超时可重试或切到下一个 ASR 供应商
3. **音量滑块**（0.5 天）：TTS 播放时显示
4. **耳机线控**（1 天）：MediaSession 接播放/暂停
5. **离线兜底**（1 天）：系统 SpeechRecognizer 作为 fallback
6. **唤醒词**（3-5 天）：本地小模型常驻（Vosk / sherpa-onnx），耗电明显

### 决策点
- 唤醒词值不值得？建议先做 1-4，唤醒词看耗电接受度。

---

## 汇总排序

| 功能 | 价值 | 工作量 | 参考 |
|---|---|---|---|
| 语音打断 + Send 重试 | 高 | 1.5 天 | OpenMinis |
| 子代理计划闸门 | 高 | 1-2 天 | Claude Code / Operit plan mode |
| 浏览器截图 + 高亮 + 接管 | 中高 | 2-3 天 | OpenMinis |
| 定时任务（卡片 + 补跑 + AI 自建） | 中 | 3-4 天 | OpenMinis |
| 计划板 | 中 | 1-2 天 | OpenMinis |
| 唤醒词 | 中 | 3-5 天 | Operit |

建议顺序：**语音打断 → 子代理闸门 → 浏览器联动 → 定时任务 → 计划板 → 唤醒词**。

---

## 附：参考资料

- OpenMinis 更新日志（1.14–1.16、2.0.50）：定时任务卡片、补跑、语音 Send 重试、多标签浏览器、计划板 + 文件检查点、子代理续派
- Operit README / TEAM_ARCHITECTURE / 工作流文档：5 种触发方式、Plan-mode IPC、语音唤醒、并行工具
- Claude Code Subagents / Plan mode：allowlist、禁止嵌套、ExitPlanMode
- 本项目：`VoiceMode.kt`、`VoiceSessionController.kt`、`SubagentRunner.kt`、`BrowserSession.kt`