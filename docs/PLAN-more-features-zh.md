# RikkaHub+ 后续功能计划书（四项）

- 状态：草案，待讨论
- 日期：2026-12-03

---

## 一、子代理「先计划后执行」

### 现状
`spawn_agent` 已实现：四种 kind、并行、write_paths 校验、10 分钟超时、sidechain 记录。
但 worker 被派出去就直接改文件，没有「先看计划再批准」这一步。

### 方案：计划闸门
1. **触发条件**：`kind == WORKER` 且声明了 write_paths
2. **第一步只跑规划**：用 PLAN 模式跑一次，产出「要改哪些文件、怎么改、风险」
3. **返回主对话**：工具结果带 `awaiting_approval: true` + 计划正文
4. **用户批准**：对话里点「批准」→ 主对话带 `approved_plan_id` 再次调用，这次才执行
5. **拒绝**：点「拒绝」→ 返回「用户拒绝，请调整方案」
6. 侦察/规划 kind 不走闸门（本来就只读）

### 实现要点
- 计划缓存 `files/subagent_plans/<id>.json`，10 分钟过期
- `spawn_agent` 参数增加 `approved_plan_id`
- 工具卡片加「批准执行 / 改方案」按钮，复用现有审批 UI 模式

### 工作量
1-2 天，主要成本在 UI 按钮与状态回传。

### 决策点
- 只对写操作过闸门，还是所有 worker？建议只对写。
- 计划过期时间：建议 10 分钟，避免用旧计划执行。

---

## 二、定时任务

### 现状
全仓**没有任何定时调度**（无 WorkManager / AlarmManager），只有通知提醒，不跑任务。

### 目标
固定时间让 AI 跑预设任务：检查上游更新、汇总昨天对话、定时抓网页变化。

### 方案
1. **调度**：`WorkManager` + `PeriodicWorkRequest`（最小 15 分钟）
   - 优点：系统统一调度、重启保留
   - 缺点：国产 ROM 会杀后台，触发可能延迟
2. **保活**：引导加入电池白名单/自启动白名单；任务执行时用前台服务 + 常驻通知
3. **数据模型**：
   ```kotlin
   data class ScheduledTask(
       val id: Uuid, val name: String, val prompt: String,
       val assistantId: Uuid, val hour: Int, val minute: Int,
       val repeat: Repeat(daily/weekly/days),
       val enabled: Boolean, val lastRunAt: Long?, val lastResult: String?,
   )
   ```
4. **执行**：Worker 里跑一次 runAgent，结果存库 + 通知
5. **UI**：设置 → 定时任务，列表 + 新建

### 限制（提前说清）
- 休眠时任务可能延后，WorkManager 只保证「最终会跑」
- 强杀后台后要等系统再次调度
- 长任务必须前台服务

### 工作量
3-4 天。

### 决策点
- WorkManager（省心、可能延迟）还是 AlarmManager（准点、费电）？建议 WorkManager + 前台服务。
- 失败是否通知？建议通知。

---

## 三、浏览器与 AI 的实时联动

### 现状
AI 的浏览器是 headless，用户在聊天里只看到工具记录，看不到它在看什么。可见的 BrowserPage 与 AI 会话是两个实例，仅共享 Cookie。

### 目标
对话里能看到 AI 正在操作什么：截图缩略图、元素高亮、操作摘要。

### 方案
**A. 截图快照（推荐）**
- 每次 browser 工具执行后截图，缩到 300px 宽
- 存 `files/browser_snapshots/<toolCallId>.png`
- 工具结果带 snapshot 路径，聊天工具卡片渲染缩略图，点开放大

**B. 元素高亮**
- click/type 前注入 JS 给目标元素加 `outline: 3px solid red`，截图后再执行
- 每次多约 200ms

**C. 共享实体会话（不推荐）**
- 让用户看到的页面就是 AI 操作的那个 WebView
- 难点：WebView 不能同时挂在两个 Compose 树；切换丢状态

### 推荐
A + B 轻量版，不做共享实例。

### 工作量
2-3 天。

### 决策点
- 截图存本地并定期清理（保留最近 100 张）？
- 高亮要不要做？多 1 天，但调试 AI 行为很直观。

---

## 四、语音对话模式

### 现状（**已实现大部分**）
`VoiceMode.kt` + `VoiceSessionController.kt` 已有：
- 服务端 VAD 流式 ASR（DashScope / OpenAI Realtime / 火山）
- 回复自动 TTS，支持只读引号、去括号
- `listenWhileReplying`：AI 说话时继续收音
- 音频焦点、切后台停止、权限申请

### 真正缺的
1. **打断**：用户开口时立刻停 TTS（接口已有，未接 VAD 事件）
2. **唤醒词**：本地小模型常驻（Vosk / sherpa-onnx），耗电、体积
3. **离线兜底**：系统 SpeechRecognizer 作为 fallback
4. **语音历史**：语音转写混在聊天里，没有单独视图
5. **耳机按键**：MediaSession 接耳机线控

### 方案与工作量
- 打断：0.5 天（收益最大）
- 唤醒词：3-5 天（选型 + 常驻服务 + 省电）
- 离线兜底：1 天
- 耳机按键：1 天

### 决策点
- 唤醒词值不值得？常驻收音耗电明显，建议先做打断 + 耳机按键。

---

## 汇总排序

| 功能 | 价值 | 工作量 | 建议 |
|---|---|---|---|
| 语音打断 | 高 | 0.5 天 | 先做 |
| 子代理计划闸门 | 高 | 1-2 天 | 第二 |
| 浏览器截图联动 | 中高 | 2-3 天 | 第三 |
| 定时任务 | 中 | 3-4 天 | 第四 |
| 唤醒词 | 中 | 3-5 天 | 可选 |