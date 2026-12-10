# 二改说明（MODIFICATIONS）

本仓库是 **帝盛code**，基于 [AAswordman/Operit](https://github.com/AAswordman/Operit) 的本地二改版本。

- **上游基线**：`AAswordman/Operit` @ `main`（2026-12-10 快照，versionCode 53 / versionName 1.12.2+2）
- **上游许可**：LGPL-3.0（本仓库完整保留 `LICENSE`）
- **本版本许可**：LGPL-3.0
- **子模块**：`terminal` 来自 `AAswordman/OperitTerminalCore` @ `e4646680663789002b43bbfffa6e69e65c35e614`

---

## 一、身份与版本

| 项 | 上游 | 本仓库 |
|---|---|---|
| 应用名 | Operit AI | **帝盛code** |
| applicationId | `com.ai.assistance.operit` | **`com.disheng.code`** |
| versionCode | 53 | **1** |
| versionName | `1.12.2+2` | **`1.0.0`** |
| namespace | `com.ai.assistance.operit` | 不变（与 applicationId 解耦） |

`namespace` 保持不变是刻意设计：`R` 类生成位置与 Manifest 中 `.Xxx` 相对类名的解析基准不受影响，避免重命名 1500+ Kotlin 文件带来的回归风险。

## 二、移除的官方远程机制

### 1. 远程插件黑名单
- 文件：`app/src/main/java/com/ai/assistance/operit/data/security/PluginDenylistRepository.kt`
- 上游行为：联网拉取 `https://operit.app/plugin-denylist/latest.json`，按 SHA-256 静默拒绝导入插件
- 本仓库：整个文件重写为占位实现，`refreshFromRemote()` 恒 `false`、`findDeniedImport()` 恒 `null`、`cacheSignature()` 恒 `"disabled"`
- 调用方 `OperitApp.kt`、`PackageManager.kt` 零改动

### 2. 用户协议门禁
- 文件：`app/src/main/java/com/ai/assistance/operit/data/preferences/AgreementPreferences.kt`
- 上游行为：首次启动强制弹出协议页，未同意不进入主界面
- 本仓库：`isAgreementAccepted()` 恒返 `true`

## 三、安全修复

### 全局 TLS 校验关闭（高危）
- 文件：`app/src/main/java/com/ai/assistance/operit/api/chat/llmprovider/UnsafeModelSsl.kt`
- 上游行为：**无条件**关闭证书链与主机名校验（`checkServerTrusted` 空实现 + `hostnameVerifier { _,_ -> true }`），覆盖**所有**模型请求（`AIServiceFactory.SharedHttpClient`）
- 风险：API Key、对话内容、模型响应可被中间人明文截获与篡改
- 本仓库：改为 `allowInsecure` 开关，**默认 `false` 走系统 CA 校验**；需要自签中转站时手动开启

### 无障碍服务设置入口指向不存在的类
- 文件：`app/src/main/res/xml/accessibility_service_config.xml`
- 上游：`settingsActivity="com.ai.assistance.operit.MainActivity"`（该类不存在）
- 本仓库：修正为 `com.ai.assistance.operit.ui.main.MainActivity`

## 四、包名变更的连带同步

改 `applicationId` 后必须同步的运行时引用，已全部处理：

1. **`AndroidManifest.xml`** — 8 个 Intent action + `<queries>` 包声明
2. **Kotlin 常量** — 12 个文件中的 action 字符串（receiver 与 sender 必须一致，否则广播断链）：
   `ScriptExecutionReceiver`、`PackageDebugRefreshReceiver`、`ToolPkgComposeDslDebugDumpReceiver`、`ToolPkgDebugInstallReceiver`、`ExternalChatReceiver`、`WorkflowTaskerReceiver`、`ShowerBinderReceiver`、`ExternalHttpChatSettingsScreen`、`WorkflowViewModel`、`MainActivity`、`AIForegroundService`(9 个)、`FloatingChatService`(4 个)、`ScreenCaptureService`
3. **`app/src/main/res/xml/shortcuts.xml`** — 3 个快捷方式的 `action` + `targetPackage`
4. **`app/src/main/assets/packages/operit_editor.js`** — 外部包目录、js 临时目录、两个 component 名
5. **8 个语言目录** — `navigate_to_external_files` 提示文本中的路径

未使用 `${applicationId}` 占位符的 authority/路径已确认为用 `context.packageName` 动态拼接，自动适配。

## 五、未改动项（保留上游原文）

- 远程公告 `operit.app/announcements/latest.json`
- 插件市场 `api.operit.app` / `static.operit.app`
- GitHub OAuth broker `api.operit.app`
- 全部 25 个 LLM Provider
- 5 档工具权限体系（standard / accessibility / admin / debugger / root）
- 本地推理（MNN / llama.cpp）、3D 形象（DragonBones/MMD/FBX）、虚拟显示（showerclient）、内置 Ubuntu 终端

## 六、关于上游 bug 的核查结论

扫描时对照 `docs/TODO/` 下 141 个条目逐项核实代码，结论：**上游 v1.12.2+2 已修复下列问题，代码中均有对应实现**，本仓库不重复修改以免引入回归：

| 问题 | 代码证据 |
|---|---|
| 悬浮窗 NaN 无限重启 | `FloatingWindowState.kt` `isFinite()` 校验 + `FloatingChatService.kt` 崩溃计数持久化 |
| 思考正则 ANR | `ChatUtils.kt` `thinkContentPattern` 对象级预编译 |
| NUL 截断消息 | `ChatContentDao.kt` 改用 `CAST(content AS BLOB)` + `DocumentConversionUtil.stripNullCharacters()` |
| 流式回滚偏移错乱 | `TextStreamEvent` 带 `contentLength`/`discardedLength`，`shiftedBy()` 跨请求平移 |
| Gemini 空 Part 400 | `GeminiProvider.buildPartsArray()` 的 `else if (text.isNotBlank())` |
| MCP 参数 U+FFFD | `MCPToolExecutor.findArgumentIntegrityViolation()` 调用前拦截 |
| Android 16 前台通知 | `libs.versions.toml` 中 app 实际使用 `coreKtx=1.18.0` |
| 待发队列丢失 | `ChatViewModel.pendingMessageQueueStates` 按 chatId 归属 |

唯一残留：`libs.versions.toml` 中 `coreKtxVersion = "1.12.0"` 定义了但全项目零引用（死配置，无害）。

## 七、已知限制

- `tools/hotbuild/OperitNightlyRelease` 是空子模块（上游用 SSH 协议），热更新流程不可用
- 本仓库未做编译验证（`AGENTS.md` 默认禁止自动构建）
- 构建前需从 `local.properties.example` 复制出 `local.properties` 并填入 `sdk.dir`
