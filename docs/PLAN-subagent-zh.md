# RikkaHub+ 子代理（Subagent）功能计划书 v2

- 状态：**草案，待讨论**
- 选型结论：**以 OpenMinis 为蓝本**，吸收 Operit 的委派/白名单思路，Claude Code 作参照
- 相关代码：`ai/src/main/java/me/rerere/ai/agent/Agent.kt`（`runAgent` / `AgentRequest`）

---

## 0. 为什么选 OpenMinis

| 维度 | OpenMinis | Operit | dsh |
|---|---|---|---|
| 形态 | Android 端 Agent，proot 沙箱，与你场景几乎一致 | Android 端 AI 操作系统，团队/角色体系 | 服务器端单任务代理 |
| 子代理模型 | `spawn_agent` 协调者工具 + `tasks[]` 并行 | Leader + Worker 角色卡 + `delegate_task` | `delegate_task`，同一时刻只跑一个 |
| 粒度 | 4 种 kind：explore / plan / worker / general-purpose | 按「工作者角色」定义 | 无类型，交给对方自主执行 |
| 并行 | 一次派多个，失败互不影响，并发 1–8（默认 3） | 团队编排尚未接线 | 不支持 |
| 隔离 | 子代理禁止嵌套；worker 必须声明互不重叠的 `write_paths` | 每个 worker 绑定模型与工具白名单 | 独立进程 |
| 可观测 | 子代理卡片：任务、工具调用、最新输出，可 Steer / Stop | 历史按「项目→指挥者→工作者」树状展示 | 返回最终答复 |
| 成本控制 | 轮次按任务难度动态给，设置里是硬上限 | 无明确机制 | 无 |

**选 OpenMinis 的理由**

1. **同形态**：它也是 proot 工作区 + 工具调用的手机 Agent，它踩过的坑（并行写冲突、假并行、子代理卡片 UI）我们一定会踩。
2. **kind 比「角色」轻**：Operit 的 Leader/Worker 需要角色卡、团队卡、树状历史，是一整套产品设计；我们只是要「把一件事丢出去做完」，explore/plan/worker/general 四种标签就够。
3. **`write_paths` 是关键设计**：手机上多个子代理并行改同一个工作区，没有写路径声明必然互相踩。这是 Operit 和 Claude Code 都没解决得这么直接的点。
4. **禁止嵌套**：OpenMinis 干脆不允许子代理再派子代理，比 Claude Code 的 3 层更简单，也匹配我们「一次委派一次生命周期」的定位。
5. **成本控制靠轮次**：简单任务约 10 轮、复杂 40–60 轮，设置里的数字是硬上限，比固定 maxSteps 更合理。

Operit 值得吸收的点：`list_team_members` 这种「先看有哪些代理再用」的两步式；工具白名单按角色绑定。
Claude Code 值得吸收的点：工具 allowlist / denylist 的继承语义、后台 agent 强制白名单（不能弹权限）。

---

## 1. 目标与非目标

### 目标
主对话可以把一个完整子任务派给独立的子代理，子代理在自己的上下文里跑完，只把结论送回主对话。

典型场景：
- 调研一个库能不能用 → `explore` 子代理开浏览器翻文档，主对话只收结论
- 三个文件分别改 → 一次 `tasks[]` 派三个 `worker`，各自声明 `write_paths`
- 跑测试看哪里坏 → `general-purpose` 反复执行命令，主对话收修复建议

### 非目标
- 不做跨设备子代理
- 不做子代理之间互相通信（父子单向）
- 不做嵌套派生（M1 起就禁止）

---

## 2. 从 OpenMinis 抄什么

### 2.1 工具形态

单个协调者工具 `spawn_agent`，参数：

```jsonc
{
  "tasks": [                       // 一次可以派多个，并行执行
    {
      "kind": "explore",           // explore | plan | worker | general-purpose
      "task": "调研 X 库是否支持 Y",  // 子代理唯一可见的输入
      "write_paths": [],           // worker 必填：可写目录前缀，多个 worker 不能重叠
      "max_turns": 20              // 可选，不超过设置里的硬上限
    }
  ],
  "wait": true                     // 默认 true；false 则后台跑，结果通过通知/卡片回收
}
```

- 一次调用里多个 task 并行，**失败互不影响**，成功的照常返回
- `run_subagent`（单任务版本）保留为兼容入口，内部转成 `tasks` 只有一个元素
- 不提供「子代理列表」这一步的话，就把 kind 写进工具描述，让模型自己挑；Operit 的 `list_team_members` 适合角色很多的产品，我们只有 4 种 kind，不需要

### 2.2 四种 kind 的能力表

| kind | 用途 | 工具集 | 可写 | 默认轮次 |
|---|---|---|---|---|
| `explore` | 只读侦察：搜索、读网页、读文件 | 只读工具 | ❌ | 12 |
| `plan` | 只读设计：给方案不给代码 | 只读工具 + 推理 | ❌ | 16 |
| `worker` | 真正执行：改文件、跑命令 | 工作区读写 + shell | ✅ 需声明 write_paths | 30 |
| `general-purpose` | 兜底：不确定时用 | 继承父工具池 | ✅（可用 write_paths） | 24 |

### 2.3 轮次与上限

- 每个 kind 有默认轮次，模型可以传 `max_turns` 覆盖
- **设置里配置的数字是硬上限**（默认 40，最大 60），子代理不能突破
- 超限返回 `SUBAGENT_TURN_LIMIT`，主对话可以决定继续或换做法

### 2.4 并行与写冲突

- 并发上限可配：默认 3，范围 1–8
- 同一波并行里，多个 `worker` **必须声明互不重叠的 `write_paths`**，执行层校验，重叠直接拒绝整批
- 每个子代理有自己的工作目录上下文（不共享 shell 状态），避免「假并行」
- 失败槽位返回 `null` 语义的占位结果，不拖累其他槽位

### 2.5 可观测与干预

- **子代理卡片**：任务摘要、kind、`turn x/y`、当前工具、最新输出
- **Steer**：运行中给子代理追加一句引导（不打断，下一次请求模型时带上）
- **Stop**：单独停止某个子代理，不影响其他
- 全部停止 vs 只停当前，按 OpenMinis 的做法弹二次确认

### 2.6 超时与中断恢复

- 超时前给父代理一个「可延长」的提示（OpenMinis 的做法）
- 应用重启后，父对话能看到「上次被中断的子代理」，并选择恢复或放弃

---

## 3. 映射到 RikkaHub 的实现

### 3.1 内核不需要改

```kotlin
fun runAgent(request: AgentRequest, hooks: AgentHooks): Flow<AgentEvent>
```

子代理 = 一个工具，内部构造独立 `AgentRequest`（messages 只有一条 user），用 `runAgent` 跑，收集最终 assistant 文本。

### 3.2 工具子集（三层，照抄语义）

1. **全局**：`spawn_agent` 永远不给子代理（禁止嵌套）、`ask_user` 不给（后台没人回答）
2. **kind 白名单**：explore/plan 只给只读工具；worker/general 继承父工具池
3. **用户覆盖**（M2）：设置里可以给每种 kind 额外禁用某些工具

后台运行（`wait=false`）的子代理额外收紧：不允许需要审批的工具，直接失败并说明原因。

### 3.3 模型

- 设置 → 多智能体：每个**并发槽位**可以单独选模型（OpenMinis 的做法），默认沿用一个「子代理默认模型」
- 建议默认走 fastModel，复杂任务可以让用户在卡片上手动切

### 3.4 事件与 UI

- 工具结果返回结构化 JSON：每个 task 的 `ok`、`kind`、`turns`、`output`、`error`
- 聊天里渲染成子代理卡片组（沿用现有工具卡片的样式，加 kind 徽标）
- Steer / Stop 走现有的工具审批 UI 通道

### 3.5 深度

- 固定深度 1（子代理不能再派），比 Claude Code 的 3 层简单，也不会出现「套娃成本爆炸」

---

## 4. 数据模型

```kotlin
enum class SubagentKind { EXPLORE, PLAN, WORKER, GENERAL }

@Serializable
data class SubagentSettings(
    val enabled: Boolean = false,
    val maxConcurrency: Int = 3,       // 1..8
    val hardTurnLimit: Int = 40,       // 1..60，模型传的 max_turns 不能超过它
    val slotModelIds: List<Uuid> = emptyList(), // 每个并发槽位一个模型，空则用 fastModel
    val defaultKind: SubagentKind = SubagentKind.GENERAL,
)

// Settings 新增
val subagent: SubagentSettings = SubagentSettings(),
```

不新增「角色卡」这种重模型，也没有独立的 profile 文件 —— kind 是枚举，够用。

---

## 4.5 实现状态（2026-12-03）

| 项 | 状态 |
|---|---|
| `SubagentSettings`（开关/并发/轮次/槽位模型/默认 kind） | ✅ 完成，默认关闭 |
| `SubagentRunner`（复用 runAgent、独立上下文、只回结论） | ✅ 完成 |
| `spawn_agent` 工具 + tasks[] 并行 | ✅ 完成（信号量限流，并发默认 3） |
| worker 的 write_paths 校验（必填 + 前缀重叠拒绝） | ✅ 完成 |
| explore/plan 只读（剔除写文件与 shell） | ✅ 完成 |
| 禁止嵌套（工具列表不含自身） | ✅ 完成 |
| 设置页（扩展管理 → 子代理） | ✅ 完成 |
| 结果卡片 UI（Steer/Stop） | ⬜ 未做，目前结果以工具文本展示 |
| 超时延长提示、重启后恢复、sidechain 记录 | ⬜ 未做 |

## 5. 分期

| 里程碑 | 内容 | 预估 |
|---|---|---|
| M1 | `spawn_agent` 工具（串行单任务）+ 四 kind 工具集 + 设置开关 + 结果卡片 | 2 天 |
| M2 | `tasks[]` 并行 + `write_paths` 校验 + 并发上限 | 2 天 |
| M3 | 子代理卡片交互：Steer / Stop、进度条、二次确认 | 2-3 天 |
| M4 | 超时延长提示、重启后恢复、槽位模型选择 | 2 天 |

M1 就能用，M2 才是 OpenMinis 的核心价值。

---

## 6. 风险

1. **并行写冲突**：靠 `write_paths` 强制声明 + 执行层校验，重叠直接拒绝
2. **成本**：并发 3 × 40 轮可能一次吃掉几毛钱，开关默认关、卡片显示累计 token
3. **假并行**：每个子代理独立上下文与工作目录，不共享可变状态
4. **子代理卡死**：硬超时 10 分钟，Stop 要能真正杀掉（参考 OpenMinis 的取消语义问题）
5. **结果质量**：结论限制 2000 字，超了截断并标 `TRUNCATED`

---

## 7. 需要你拍板

1. **选型**：确认按 OpenMinis 这套走（单工具 `spawn_agent` + 4 kind + write_paths + 并行），还是你想要 Operit 那种「角色卡 + 团队」的形态？
2. **默认值**：并发默认 3、硬上限 40 轮，可以接受吗？
3. **模型槽位**：M1 就做「每个槽位选模型」，还是先统一用 fastModel？
4. **Steer**：M1 就要能中途引导，还是先只做 Stop？
5. **并行**：M1 先串行（简单），M2 上并行 —— 还是 M1 直接做并行？
6. **和现有功能**：worker kind 能不能动工作区/浏览器？我建议能，靠 write_paths 约束写范围。

---

## 8. 参考来源

- OpenMinis 1.14–1.26 的 release notes：`spawn_agent`、`tasks[]`、四种 kind、`write_paths`、子代理卡片与 Steer/Stop、并发 6 对话 × 3 子代理
- Operit 的 `docs/TEAM_ARCHITECTURE.md`：Leader/Worker、`delegate_task`、`list_team_members`、工具白名单
- Claude Code Subagents 文档：allowlist/denylist、嵌套层数、sidechain 记录
- 本项目：`AgentRequest` / `runAgent` / `AgentHooks`