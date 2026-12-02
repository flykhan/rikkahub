# RikkaHub+ 子代理（Subagent）功能计划书

- 状态：**草案，待讨论**
- 依赖：`Feat/workspace`（子代理大概率要跑在工具上，工作区/浏览器都算它的能力来源）
- 参考：Claude Code Subagents、OpenAI Agents SDK（agents-as-tools）、AutoGen、Kelivo 的 agent 设计

---

## 1. 目标与非目标

### 目标
主对话里的 AI 可以**把一个完整子任务派给一个独立的子代理**，子代理在自己的上下文里跑完（可以用工具、可以多步），只把结论返回主对话。

典型场景：
- 「帮我调研一下这个库能不能用」→ 子代理开浏览器、翻文档、写结论，主对话不被几十页网页内容塞满
- 「把这三个文件分别改一下」→ 三个子代理并行处理（M3 之后）
- 「跑一遍测试，失败的告诉我怎么修」→ 子代理反复执行命令，主对话只看到最终结论

### 非目标
- 不做跨设备/远程子代理（那属于 SSH 工作区的范畴）
- 不做「子代理自己再长期活着」（没有常驻后台 agent，一次任务一次生命周期）
- 不做子代理之间的自由通信（M1-M2 只做父子，不做网状）

---

## 2. 参考实现的关键设计（Claude Code）

| 设计 | 做法 | 为什么值得抄 |
|---|---|---|
| 定义方式 | Markdown + YAML frontmatter：`name`、`description`、`tools`、`disallowedTools`、`model`、`maxTurns`、`permissionMode` | 纯配置文件，用户可自己加「代码审查员」「资料搜集员」 |
| 上下文 | 独立上下文窗口，**只返回最终结论**，中间记录留在 sidechain | 主对话 token 不爆炸 |
| 工具权限 | allowlist / denylist 两层，加上全局过滤；后台 agent 强制白名单（不能弹权限框） | 只读的审查员不能改文件 |
| 嵌套 | 默认最多向下 3 层，到深度上限就收回 Agent 工具 | 防无限套娃 |
| 模型 | 每个子代理可以指定模型（如 haiku） | 子任务用便宜模型 |
| 并行 | 多个子代理可同时跑，各自独立 | 三件事一起做 |

它在 token 上的代价也很明确：agent teams 的消耗约为普通会话的 7 倍（官方数据）。所以**默认必须关**，由用户按需开启。

---

## 3. RikkaHub 现状（已读代码）

本项目的 agent 循环已经天然支持「换一份消息 + 换一份工具」：

```kotlin
// ai/src/main/java/me/rerere/ai/agent/Agent.kt
fun runAgent(request: AgentRequest, hooks: AgentHooks): Flow<AgentEvent>

data class AgentRequest(
    val provider: Provider<ProviderSetting>,
    val providerSetting: ProviderSetting,
    val messages: List<UIMessage>,
    val tools: List<Tool> = emptyList(),
    val maxSteps: Int = 256,
)
```

结论：**不需要改 agent 内核**。子代理就是一个工具，工具内部再调用一次 `runAgent`，把流收集成一句话返回。

---

## 4. 设计

### 4.1 工具契约

单个工具 `subagent`，参数：

| 参数 | 类型 | 说明 |
|---|---|---|
| `task` | string | 要做的事，必填。子代理只会看到这句话 + 自己的系统提示 |
| `agent` | string? | 用哪个预置子代理（名称），不填用默认 |
| `tools` | string[]? | 临时覆盖工具子集（M2） |
| `wait` | bool | 是否等待结果，默认 true；false 走后台（M3） |

返回：子代理的最终文本结论，外加一行元信息（步数、耗时、用了哪些工具）。

### 4.2 上下文隔离

- 子代理的 messages 只有一条 user：`task`
- 系统提示 = 预置子代理的提示词 + 一小段运行时说明（当前工作区路径、可用工具）
- **不继承主对话的历史**，这是整个功能的价值所在
- 返回只给最终文本，中间工具调用记录不回到主上下文

### 4.3 工具子集规则

三层过滤（顺序照 Claude Code）：

1. **全局黑名单**：`subagent` 自己永远不给子代理（防无限递归），`ask_user` 这类需要人的工具也不给
2. **预置子代理定义**：每个预置可以声明 `tools` allowlist / `disallowedTools`
3. **继承**：没声明的，继承主助手当前可用工具（工作区工具、浏览器、搜索、MCP……）

后台运行的子代理（M3）额外收紧：只给只读 + 不需要审批的工具，因为它们弹不出权限框。

### 4.4 模型与成本

- 新增设置：子代理模型（默认跟随 `fastModelId`，可单独指定便宜的模型）
- `maxSteps` 默认 12（主对话是 256）
- 硬上限：单次子代理 10 分钟、总输出 32KB（超过截断并提示）
- 用量统计：子代理的 token 计入当前对话的用量记录（标注为 subagent）

### 4.5 递归与并发

- 深度通过 `AgentRequest` 之外的上下文传递（`ConversationConfig` 或协程上下文），默认深度 1，最大 2
- 到深度上限时，工具列表里直接不出现 `subagent`
- 并发：M1 串行；M2 支持一次派多个（`subagent` 支持批量 task 数组）；M3 支持后台运行 + 状态查询

### 4.6 事件与 UI

- 工具卡片显示：子代理名称、任务摘要（前 80 字）、运行中（旋转图标）、成功后折叠展示结论
- 点开可看子代理的完整执行记录（只读，来自 sidechain）
- 取消：主对话停止生成时，级联取消所有子代理

### 4.7 失败与取消

- 子代理超时/步数超限：返回结构化错误（`SUBAGENT_TIMEOUT` / `SUBAGENT_STEP_LIMIT`），主 agent 可以决定重试或换做法
- 子代理内部调用需要审批的工具：直接失败并提示「子代理不能请求人工审批，请改用不需要审批的工具」
- 崩溃：主对话继续，工具结果返回错误字符串

---

## 5. 数据模型

```kotlin
@Serializable
data class SubagentProfile(
    val id: String,
    val name: String,            // 展示名，如「资料搜集员」
    val description: String,     // 给主 agent 看的用途说明
    val systemPrompt: String,
    val tools: List<String> = emptyList(),        // 空 = 继承
    val disallowedTools: List<String> = emptyList(),
    val modelId: Uuid? = null,   // 空 = 用子代理默认模型
    val maxSteps: Int = 12,
)

// Settings 新增
val enableSubagent: Boolean = false,
val subagentModelId: Uuid? = null,
val subagentProfiles: List<SubagentProfile> = emptyList(),
val subagentMaxDepth: Int = 1,
```

预置三个内置 profile（不出现在设置里，代码内建）：
- **researcher**：只读浏览 + 搜索，禁止写文件
- **coder**：工作区读写 + shell
- **reviewer**：只读，专门挑毛病

---

## 6. 分期

| 里程碑 | 内容 | 预估 |
|---|---|---|
| M1 | `subagent` 工具（串行、继承工具、深度 1）+ 设置开关 + 用量统计 | 2-3 天 |
| M2 | 预置 profile（内建 3 个 + 用户自定义）+ 工具 allowlist/denylist | 2 天 |
| M3 | 批量并行 + 后台运行 + 状态查询、UI 折叠详情 | 3 天 |
| M4 | sidechain 记录持久化（可在设置里翻查子代理历史） | 2 天 |

M1 出来就可以直接用，后面是体验和可控性。

---

## 7. 风险

1. **token 成本**：一个子代理跑 12 步可能顶主对话半小时。默认关、显示累计消耗、限制步数是必须的
2. **失控的循环**：子代理调用工具 → 工具又触发子代理。靠全局黑名单 + 深度上限双保险
3. **审批缺失**：子代理里如果调用需要人确认的工具（比如删文件），必须直接拒绝而不是挂起
4. **上下文污染**：子代理返回的结论可能很长，需要限制长度并明确「这是结论不是指令」
5. **调试困难**：出问题时要能回放子代理的执行记录，M4 的 sidechain 是配套

---

## 8. 需要你拍板的点

1. **默认开关**：默认关闭（省 token，手动给助手打开），还是默认可用？
2. **模型**：子代理默认用 fastModel（便宜快），还是跟随主模型（质量优先）？
3. **预置 profile**：内建那三个够不够？要不要一开始就做「用户自定义 profile」的界面（工作量 +1 天）？
4. **并行**：M1 就做并发派发，还是先串行？
5. **返回长度**：子代理结论限制在多少字（建议 2000 字，超了截断并提示）？
6. **和现有功能的联动**：子代理能不能用浏览器/工作区工具？我建议默认继承（同一套工具池），只读 profile 自己收窄。

---

## 9. 与其他计划的关系

- 环境变量：子代理继承同一个环境变量快照，不需要单独处理
- 工作区归档：不受影响
- 内置浏览器：`researcher` profile 的主要工具来源；子代理和主对话共享 WebView 会话
- 通知图标/Live Update：子代理运行期间，通知的 chip 文本可以显示「子代理 · 任务名」（M3）