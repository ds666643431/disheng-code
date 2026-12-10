# 架构融合设计（借鉴 MiniMax Code + DeepSeek Harness）

> 目标：把两个项目的省 token / 省注意力机制落到 `Operit-main`（Kotlin/Android）。
> 约束：API 走**中转站**（不支持 prompt cache），主用 MiniMax，副手 DeepSeek。
> 原则：**只搬设计，不搬代码**（对方是 TypeScript/Node）。

---

## 零、一个必须先说清的约束

中转站**不支持 prompt cache**。这直接砍掉 MiniMax 压缩设计的一半：

| MiniMax 原始设计 | 能否用 | 原因 |
|---|---|---|
| `requestShape: 'shared_prefix'` | ❌ **作废** | 靠复用前缀命中 cache，中转站没有 cache |
| `modelMode: 'cache_expired'` | ❌ **作废** | 靠判断 cache 是否过期来决定用不用便宜模型 |
| `defaultCacheTtlSeconds: 3600` | ❌ **作废** | 同上 |
| 保留可复用命令 + 失败路径 | ✅ **可用** | 纯内容质量优化，与 cache 无关 |
| `compactionTriggerAt` 按预算触发 | ✅ **可用** | 纯 token 计量 |
| 工具结果熔断 64KB / 32KB | ✅ **可用** | 与 cache 无关 |
| PTC 沙盒编排 | ✅ **可用** | 与 cache 无关 |

**结论：落点 3 降级为「结构化压缩」，不再做 cache 优化。** 省钱重点转移到落点 1、2、4。

---

## 一、落点 1：工具结果熔断（优先级 P0）

### 借鉴来源
MiniMax `tool-result-compaction-config.ts`：
```
maxInlineKiB: 64          // 单个工具结果进历史前上限
mcpDetailsMaxInlineKiB: 32 // MCP 原始细节上限
```

### Operit 现状
`AIToolHandler.executeTool()` 返回 `ToolResult` 后，调用方直接 `result.result.toString()` 拼进历史，**无任何体积闸门**。`ToolResultData` 有 60+ 子类，大文件/网页/终端输出会整块进上下文。

### 设计

**新增** `core/tools/ToolResultCompactor.kt`：

```kotlin
object ToolResultCompactor {
    const val MAX_INLINE_KIB = 64
    const val MCP_DETAILS_MAX_INLINE_KIB = 32

    fun compact(result: ToolResult, isMcpDetail: Boolean): ToolResult
}
```

**挂载点**：`AIToolHandler.executeTool()` 的返回出口，在 `notifyToolExecutionResult` 之前。

**行为**：
1. 序列化结果 → 量字节数（UTF-8）
2. 未超限 → 原样返回
3. 超限 → 全文写盘到 `OperitPaths.cleanOnExitPathSdcard()/tool_results/<sha1>.txt`
4. 返回**替换后的** `ToolResult`：
   - `result` = `StringResultData(摘要)`
   - 摘要格式：头 2KB + 尾 1KB + 中间省略标记 + 落盘路径 + 恢复提示
   - 保留 `toolName` / `success` / `error` 不变

**豁免清单**（这些工具不能熔断，否则功能坏掉）：
- `read_file`（模型明确要读全文，熔断后需二次读）
- `apply_file` / `write_file`（写操作结果必须完整）
- 本身已做摘要的：`visit_web`（已有 `persistVisitContentIfNeeded`）

**摘要提示词**（给模型看的）：
```
[结果过大已落盘] 完整内容: <path> (共 N 字节, 已截断)
如需全文请用 read_file 分段读取该路径。
如需检索请用 grep_code 搜该路径。
```

### 验证
- 单元测试：造 100KB `StringResultData` → 断言返回值 < 8KB 且含路径
- 造 10KB → 断言原样返回
- 断言 `read_file` 豁免

### 预期收益
省 20-40% token（取决于大文件/网页工具使用频率）

---

## 二、落点 4：失败 attempt 不进历史（优先级 P0）

### 借鉴来源
DeepSeek Harness `assistant/attempt`：失败、重试、取消、流错误的 attempt **只记日志，不进模型历史**。

### Operit 现状
`TextStreamRevisionTracker` 处理**单次请求内**的回滚（`SAVEPOINT`/`ROLLBACK`），但一次完整的失败请求（HTTP 报错、流中断、超时）产生的 `aiMessage` 仍可能留在 `ChatHistoryManager` 里，下一轮被 `deriveMessages` 类逻辑带进上下文。

### 设计

**新增** `core/chat/FailedAttemptFilter.kt`：

```kotlin
object FailedAttemptFilter {
    fun filterForModelHistory(messages: List<ChatMessage>): List<ChatMessage>
}
```

**挂载点**：历史送入 provider 前的最后一道，即 `EnhancedAIService` 构造请求消息处。

**判定条件**（满足任一即剔除）：
- `role == assistant` 且 `content` 为空/纯空白
- 标记为 `stream error` / `cancelled` / `timeout` 的 assistant 消息
- 该消息的 `toolCalls` 全部失败且无有效 `toolResult` 配对

**必须保留**：
- 有 `toolResult` 配对的 assistant 消息（否则工具调用链断裂，provider 会报 400）
- 用户消息（永不剔除）

### 风险点
**工具调用配对完整性**。剔除 assistant 消息时，它名下的 `toolResult` 也必须一并剔除，否则 OpenAI/Claude 协议会因孤立的 tool result 报 400。实现时按 `toolCallId` 双向匹配。

### 验证
- 造「assistant(空) + user + assistant(正常)」→ 断言中间空消息被剔除
- 造「assistant(带 toolCall) + toolResult」→ 断言成对保留
- 造「assistant(带 toolCall) 无 toolResult」→ 断言整对剔除

### 预期收益
重试场景省 5-15% token

---

## 三、落点 2：PTC 沙盒工具编排（优先级 P1，最大工程量）

### 借鉴来源
MiniMax `run_code`：模型在 QuickJS 沙盒里写 JS，单轮并发编排多个工具，**沙盒内过滤聚合，只回精简结论**。

### Operit 现状
- ✅ **地基现成**：`JsEngine.kt`（115KB）已有 `callTool` / `callToolAsync` / `callToolAsyncStreaming` 桥接，支持 Promise + `CompletableFuture`
- ❌ **缺编排层**：没有「让模型写 JS 调 Operit 工具」的入口工具和系统提示

### 设计

**新增工具** `run_code`（注册进 `ToolRegistration.kt`）：

```kotlin
handler.registerTool(
    name = "run_code",
    descriptionGenerator = { /* 引导模型写 JS 编排 */ },
    executor = { tool -> PtcToolExecutor(context).execute(tool) }
)
```

**新增** `core/tools/ptc/PtcToolExecutor.kt`：
- 提取 `code` 参数
- 注入 PTC 运行时 JS（封装 `read`/`grep`/`glob`/`webFetch` 等 API，底层走现有 `toolCall` 桥）
- 调 `JsEngine.executeScriptCode()`，超时 60s
- 沙盒内返回值**在 JS 侧就要控制大小**（给模型提供 `truncate()` / `summarize()` 辅助函数）
- 返回 `StringResultData(最终聚合结论)`

**关键设计：结果大小由 JS 侧负责**
MiniMax 的做法是「在沙盒内完成大输出过滤」。所以 PTC 脚本里模型自己调 `read()` 拿到全文、在 JS 里过滤、只 `return` 结论。Kotlin 侧只做兜底熔断（复用落点 1 的 64KB）。

**新增 JS 运行时** `app/src/main/assets/quickjs/init/ptc-runtime.js`：
```js
// 暴露给模型用的编排 API
globalThis.ptc = {
  read(path) { return toolCall('file', 'read_file', {path}) },
  grep(pattern, path) { ... },
  glob(pattern) { ... },
  webFetch(url) { ... },
  store(key, value) { ... },   // 会话级缓存
  load(key) { ... },
  truncate(s, n) { ... },
}
```

**系统提示词改动**（`SystemToolPromptsInternal.kt`，357KB 巨型文件，谨慎）：
在工具说明区加一段「何时用 `run_code` 而非逐个调工具」：
> 当你需要连续执行 2 个以上工具、且中间结果不需要全部进入上下文时，用 `run_code` 写一段 JS 一次性完成，在脚本内过滤掉无关内容，只 return 你需要的结论。逐个调用工具会让每个中间结果都占用上下文。

### 分期
- **P1-a（本次）**：`run_code` 工具 + PTC JS 运行时 + 基础 API（read/grep/glob）+ 提示词。**不含** store/load、脚本复用。
- **P1-b（后续）**：`store`/`load` 会话级缓存、可复用脚本库。

### 风险
- QuickJS 单线程，`run_code` 内并发靠 Promise，工具调用本身是异步的，**要验证 `callToolAsync` 在 QuickJS 里的并发行为**
- 模型可能滥用 `run_code` 跑任意 JS —— 沙盒本身隔离，但 `toolCall` 桥能调所有工具，**权限走原有的 `ToolPermissionSystem`，不额外开洞**
- 提示词改动影响所有对话，需 A/B 观察

### 验证
- 单元测试：给一段 `run_code` 脚本，断言能调 `read` 并返回过滤后的结果
- 断言超时 60s 生效
- 断言 PTC 结果仍受 64KB 熔断约束

### 预期收益
多步工具任务省 30-60% token

---

## 四、落点 3：结构化上下文压缩（优先级 P2，已降级）

### 借鉴来源
MiniMax 压缩设计的**可用部分**（cache 部分因中转站作废）。

### Operit 现状
`MessageCoordinationDelegate.summarizeHistory()` → `AIMessageManager.summarizeMemory()`：
- 全量总结，**不保留可复用命令和失败路径**
- 触发条件有（`shouldGenerateSummary` 按 token 阈值），这块可用

### 设计

**改** `FunctionalPrompts.kt` 的总结提示词，从「泛泛总结」改成「结构化保留」：

```
总结必须包含以下小节，缺一不可：

## 可直接复用的命令与路径
（列出已经验证可用的命令、文件路径、API 端点，保留原始参数）

## 已排除的失败路径
（列出已经试过但失败的方法及失败原因，避免后续重复尝试）

## 已确认的结论
（关键事实、已完成的修改、当前状态）

## 待办
（尚未完成的事项）

禁止：把「试过 X 但报错 Y」压缩成「做了一些尝试」——失败原因必须保留原文。
```

**为什么这条重要**：普通总结会把失败路径抹掉，模型下一轮重走死路，白烧 token。保留失败原因能直接砍掉重复试错。

**触发阈值**：`compactionTriggerAt` 概念已由现有 `summaryTokenThreshold` 覆盖，不重复造。

### 不做的
- ❌ `shared_prefix` / `cache_expired` / `defaultCacheTtlSeconds`（中转站无 cache）
- ❌ 独立压缩模型（引入复杂度，收益被中转站抵消）

### 验证
- 造一段含「试过 A 报错 B、试过 C 成功」的对话 → 总结后断言 B 的报错原文仍在
- 断言总结 token 数 < 原始 30%

### 预期收益
省 10-20% token（主要来自避免重复试错）

---

## 五、实施顺序

```
P0  落点 1（工具结果熔断）      ← 先做这个，验证快、收益直接
P0  落点 4（失败 attempt 过滤） ← 同批做，都在小范围
P2  落点 3（结构化压缩提示词）  ← 只改提示词，最低风险
P1  落点 2（PTC run_code）      ← 最大工程量，最后做
```

每一步独立可验证、可单独上线，互不依赖。

## 六、统一开关

所有新机制走一个总开关 + 分项开关，存 `SharedPreferences`，默认**全部开启**（除 PTC 默认关闭，需手动开）：

```kotlin
object EfficiencyPreferences {
    val toolResultCompaction: Boolean  // 默认 true
    val failedAttemptFilter: Boolean   // 默认 true
    val structuredCompaction: Boolean  // 默认 true
    val ptcEnabled: Boolean            // 默认 false（风险最高）
}
```

出问题时可单项关闭回退，不影响其他机制。

## 七、不搬的（明确排除）

| 项 | 原因 |
|---|---|
| Cordis 插件框架 | TS 运行时特性，JVM 无等价物，硬搬=重写 app |
| Profile/组合包分层 | 依赖 Cordis |
| Bunny 协调器 | SQLite 账本 + TUI，手机需完全重做 |
| prompt cache 三件套 | 中转站不支持 |
| `Retry-After` 遵循 | 中转站通常不透传该头 |
| `/btw` 旁路提问 | TUI 交互，手机 UI 需重新设计 |
| TypeScript/Python SDK | 无关 |
