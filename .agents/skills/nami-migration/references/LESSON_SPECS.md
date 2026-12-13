# NamiAgent-java 分阶段与逐课迁移规格（按锚点局部读取）

> **局部读取指引（省上下文）**：
> 迁移某一个模块前，先运行 `grep -n "^## \[" .agents/skills/nami-migration/references/LESSON_SPECS.md` 查出各节行号，**只读取当前要迁移的那一节**，无需把全部 13 个模块的规格一次性读入上下文。

---

## [STAGE-0] Maven 多模块基建与 `common` 薄基础层
- **模块与包名**：根 `pom.xml` + `common`（`com.namiagent.common`）
- **实现清单**：
  1. 从 `/Users/wuxue/project/agent-java/` 复制 `mvnw`、`mvnw.cmd`、`.mvn/` 到本仓库根目录（保持 Maven 3.10.2 一致，无需联网重下 wrapper）；更新 `.gitignore` 追加 `target/`、`.idea/`、`*.iml`。
  2. 根 `pom.xml`：继承 `spring-boot-starter-parent:4.2.0`（仅管依赖版本与 `spring-boot-starter-test`），配置阿里云镜像、`java.version=21`、`exec-maven-plugin`（默认 `skip=true`）；初始 `<modules>` 先登记 `common`。新增 `.env.example`（列出 `API_KEY`、`BASE_URL`、`MODEL`、`NAMI_WORKSPACE`、`NAMI_STATE_DIR`、`TG_BOT_TOKEN`、`TG_ALLOWED_USERS`）。
  3. `common` 实现：`Env`、`Json`（Jackson 3 `ObjectMapper`）、`ChatMessage` / `ToolCall` / `ChatRequest` / `ChatResponse` / `Usage`（**完整保留 `reasoning_content` 往返**，且 `tools == null` 时请求体不输出 `tools` 字段）、`LlmClient` 接口、`OpenAiCompatibleClient`（JDK `HttpClient`）。
- **验证**：用 JDK 内置 `HttpServer` 在 `common/src/test` 写本地假上游单测，验证请求序列化（含 `reasoning_content` 回传、`tools` 可选省略）、响应解析与非 2xx 错误信息；`./mvnw verify` 全绿。
- **台账联动**：复用 `#1` `#2` `#14` `#24` `#25` `#27`；重点新讲/转正 **Maven Wrapper `./mvnw` 与生命周期阶段（`compile`/`test`/`verify`/`package`）**。

---

## [L01] `l01-minimal-loop`：最小 Agent 循环
- **原版参考**：`lessons/lesson-01/agent.py`（及教程 `docs/01-minimal-loop.md`）
- **模块与包名**：`l01-minimal-loop`（`com.namiagent.lesson01`，主类 `MinimalAgent`）
- **实现清单**：
  1. 保持单文件约 130~160 行高可读性：`read_file`、`write_file`、`run_shell`（执行前终端提示 `[需要确认] 执行命令：... 允许？(y/n)`，超时 60s，输出保留末尾 4000 字符防撑爆上下文）。
  2. 工具 Schema 构建与 `MAX_STEPS = 20` 的核心 `for/while` 循环：调模型 → 追加 `assistant` 消息 → 无 `tool_calls` 则打印完成并结束 → 有则逐个执行（捕获一切异常转为 `"工具执行出错：..."` 文本返回给模型自愈）并追加 `tool` 消息。
  3. `main(String[] args)` 接收命令行任务参数，模块 `pom.xml` 开启 `exec-maven-plugin` 并绑定 `exec.mainClass`。
- **验证**：补一个基于假 `LlmClient` 的最小闭环测试 +（若有密钥）真实跑一次 `"在临时目录创建 hello.txt 并读取"`。
- **台账联动**：复用 `#3` `#26`；新讲 **Java 终端标准输入交互（`Scanner` / `BufferedReader(InputStreamReader)` 与非交互终端检测 `System.console()`）**。

---

## [L02] `l02-tools`：工具注册表与统一执行器
- **原版参考**：`lessons/lesson-02/agent.py`、`tools.py`
- **模块与包名**：`l02-tools`（`com.namiagent.lesson02`）
- **实现清单**：
  1. `ToolRegistry`：用 `LinkedHashMap<String, RegisteredTool>` 保序保存工具 Schema 与 `@FunctionalInterface ToolFunction`；提供 `register(...)`、`getSchemas()`、`execute(name, argsNode)`（永不往外抛异常，统一捕获转为 `"Error: ..."` 字符串，超过 `MAX_OUTPUT = 8000` 字符自动截断）。
  2. `BuiltinTools.registerAll(registry, workspace)`：显式注册 5 个工具——`list_dir`、`read_file`、`write_file`、`run_shell`（限时 30s，输出 `[exit N]\n...`）、`fetch_url`（JDK `HttpClient` 抓网页文本，15s 超时，带 `User-Agent: nami-agent`）。
  3. 交互式 REPL `main` 循环（`你> ` 提示符，`exit`/`quit` 退出，支持连续多轮对话共用同一份 `messages`）。
- **验证**：JUnit 单测验证未知工具报错、工具抛异常转文本、超 8000 字截断、5 个内置工具基本行为。
- **台账联动**：复用 `#16` `#18`；新讲 **Java 类加载时机与「显式注册器 vs 动态语言装饰器导入副作用」**。

---

## [L03] `l03-permissions`：三关权限与安全边界
- **原版参考**：`lessons/lesson-03/`（`agent.py`、`tools.py`、`permissions.py`、`tests/test_permissions.py`）
- **模块与包名**：`l03-permissions`（`com.namiagent.lesson03`）
- **实现清单**：
  1. 工作区锁定：`NAMI_WORKSPACE`（默认启动目录）解析为规范真实路径；实现 `resolveInWorkspace(workspace, pathStr)`（展开 `~`、解析相对路径、检查已存在祖先或目标的真实路径防软链逃逸与 `../../` 穿越，越界返回 `Optional.empty()`；工具层与权限层双保险拦截）。
  2. `Risk` 枚举（`SAFE`、`CONFIRM`、`DENY`）、`TOOL_RISK` 映射表（未登记默认 `CONFIRM`）、`REMEMBERABLE`（仅 `write_file` 允许 `[a] 本次会话一直允许`，`run_shell` 每次必问）、`SHELL_DENY_PATTERNS`（7 条高危正则预编译）。
  3. `PermissionManager`（构造器可注入 `AskHandler`）：**第 1 关硬规则**（人也无法放行）→ **第 2 关风险分级与会话记忆** → **第 3 关人工确认**（`renderCall` 展示将执行的真实命令或文件内容预览，拒绝时可附带 `note` 拼入拒绝提示引导模型换方案，返回 `[权限拒绝] ...`）。
- **验证**：1:1 移植 `lessons/lesson-03/tests/` 全部用例（路径穿越、软链越界、高危 shell 拦截、`SAFE` 直通、`CONFIRM` 同意/拒绝带原因/`a` 会话记住、非 TTY 默认拒绝）。
- **台账联动**：复用 `#15` `#16`；新讲/转正 **`java.nio.file.Path` 安全路径解析（`normalize` / `toRealPath` / `startsWith`）**、预编译正则 `Pattern`、**JUnit 5 (`@TempDir`) + AssertJ 单元测试（待讲清单转正）**。

---

## [L04] `l04-context`：上下文三层治理与会话持久化
- **原版参考**：`lessons/lesson-04/`（新增 `context.py`、`tests/test_context.py`）
- **模块与包名**：`l04-context`（`com.namiagent.lesson04`）
- **实现清单**：
  1. 状态目录隔离：`STATE_DIR` 默认 `~/.nami-agent`（可用 `NAMI_STATE_DIR` 覆盖，必须在工作区外），会话存 `STATE_DIR/sessions/<name>.json`。
  2. **第 1 层（单次截断）**：`truncateToolResult(text, 4000)`——超长时保留头 2000 + `\n...[中间省略 X 字符]...\n` + 尾 2000（首尾信息最关键）。
  3. **第 2 层（软限清理，`promptTokens > 16000`）**：`clearOldToolResults(messages, keep=3)`——保留最近 3 条 `tool` 消息原文，更早的 `tool` 消息只把 `content` 替换为 `"[旧工具结果已清理，如需要请重新调用工具]"`，**绝不删除消息节点**（否则破坏 `assistant.tool_calls` 与 `tool` 的配对导致 API 400）。
  4. **第 3 层（硬限摘要压缩，`promptTokens > 24000`）**：`splitForCompact(messages, keepTurns=2)` **严格在 `role == "user"` 边界切分**，调 `client.create`（不带 `tools`）用 `SUMMARY_PROMPT` 生成摘要，重组为 `[system, user("[以下是此前对话的摘要]\n..."), assistant("好的，我已了解之前的进展，继续。"), ...recent]`。
  5. `saveSession` / `loadSession` JSON 持久化，每轮对话结束自动保存。
- **验证**：完整移植 `test_context.py`（首尾截断、软限清理不破坏 tool_call 配对、硬限仅在 user 边界切分、FakeLlmClient 摘要重组、JSON 会话读写往返）。
- **台账联动**：复用 `#2` `#31`；新讲 **`java.nio.file.Files` 读写与 `List.subList` 视图陷阱（对比 JS `Array.prototype.slice`）**。

---

## [L05] `l05-skills`：项目说明常驻与 Skills 按需加载
- **原版参考**：`lessons/lesson-05/`（新增 `skills.py`、`tests/test_skills.py`）
- **模块与包名**：`l05-skills`（`com.namiagent.lesson05`）
- **实现清单**：
  1. `projectNotes(workspace)`：若工作区存在 `AGENTS.md`，截取前 3000 字拼入 system prompt。
  2. `SkillsManager`：扫描 `workspace/skills/*/SKILL.md`，手写轻量 frontmatter 解析（`---` 之间的 `key: value`，无闭合 `---` 当无 frontmatter；缺 `description` 跳过）；`skillsSection()` 只把 `- <name>：<description>` 摘要目录拼入 system prompt。
  3. `load_skill` 工具（`Risk.SAFE`）：返回 `"[skill] " + name + "\n" + body`（若同目录还有辅助脚本/参考文件，在末尾附提示）；同时联动两处保护：
     - `context` 第 2 层清理旧工具结果时，跳过以 `"[skill]"` 开头的内容；
     - `permissions` 第 1 关硬规则禁止 `write_file` 修改 `workspace/skills/` 下的任何文件（Agent 不能篡改自己的技能）。
- **验证**：完整移植 `test_skills.py`（frontmatter 解析与畸形兜底、目录发现、渐进式加载、`[skill]` 免清理、禁止写技能目录）。
- **台账联动**：复用 `#25`；新讲 **Java `Stream` 流式集合处理（`filter`/`map`/`sorted`/`Collectors.joining`，对比 TS 数组链式操作）与目录遍历**。

---

## [L06] `l06-chat-apps`：内核与 I/O 解耦 + Telegram 常驻渠道
- **原版参考**：`lessons/lesson-06/`（重构 `agent.py` 抽出 `Session`，新增 `telegram.py`、`bot.py`、`tests/test_bot.py`）
- **模块与包名**：`l06-chat-apps`（`com.namiagent.lesson06`）
- **实现清单**：
  1. **核心重构**：抽出 `Session` 类（封装 `name`、`messages`、`PermissionManager`、`promptTokens`、`persist`）和无状态的 `AgentRunner.run(session, userInput, client, ...)`，并预留可选的 `ToolCallListener` 钩子（供后续 `nami-web` 无侵入复用）。命令行入口与聊天机器人入口共用同一个 `AgentRunner`。
  2. `ChatChannel` 接口 + `TelegramChannel` 实现（基于 JDK `HttpClient` 调 `getUpdates` 长轮询与 `sendMessage` 超 4000 字自动分段发送，维护 `offset` 与 `ArrayDeque` `pending` 积压消息队列）。
  3. `TelegramBot`：`TG_ALLOWED_USERS` 白名单强校验（未配置直接拒绝启动！）、`/reset` 重置会话、`makeChatAsk` 聊天内限时 120s 确认（等待期间收到的其他消息推入 `pending` 不丢失）、运行抛异常时**回滚 `session.messages` 快照**防止留下未配对的 `tool_calls`。
- **验证**：完整移植 `test_bot.py`（使用内存 `FakeChannel` + `FakeLlmClient`，零网络验证白名单拦截、聊天内 `y/n/a` 确认、确认期间穿插消息不丢、报错消息回滚、`/reset`）。
- **台账联动**：复用 `#14` `#27`；新讲 **HTTP 长轮询（Long Polling）机制与双端队列 `ArrayDeque`**。

---

## [L07] `l07-scheduler-heartbeat`：定时任务、心跳与无人值守预授权
- **原版参考**：`lessons/lesson-07/`（新增 `scheduler.py`，更新 `bot.py`、`tests/test_scheduler.py`）
- **模块与包名**：`l07-scheduler-heartbeat`（`com.namiagent.lesson07`）
- **实现清单**：
  1. 时间规则解析 `nextRun(spec, after)`：支持 `every 30m`、`every 2h`（最小间隔 5 分钟）与 `daily 09:00`（当天已过则推到次日）。
  2. `Scheduler`（构造器接受 `Path tasksFile` 和可注入时钟 `Supplier<LocalDateTime> clock`）：持久化到 `STATE_DIR/tasks.json`（先写 `.tmp` 再 `Files.move` 原子替换），上限 20 个任务；`markStarted` 从「当前时刻」算下一次（停机错过不补跑）。
  3. 无人值守安全模型：`PREAUTHORIZABLE` 仅允许 `fetch_url` 与 `write_file`（**`run_shell` 严禁预授权**）；到期任务创建不持久化的临时 `Session`，注入 `makeTaskAsk(task)`；`kind="heartbeat"` 时若模型只回复 `HEARTBEAT_OK` 则静默不打扰用户。
  4. 注册 `schedule_task`（`CONFIRM`）、`list_tasks`（`SAFE`）、`cancel_task`（`CONFIRM`）三个工具，并在 `TelegramBot` 增加 `/tasks` 命令与轮询间隙 `runDueTasks`。
- **验证**：完整移植 `test_scheduler.py`（时间语法与非法拦截、可控假时钟到期触发、停机不狂补、预授权放行与拦截、`HEARTBEAT_OK` 静默 vs 有事告警）。
- **台账联动**：复用 `#32`；新讲 **`LocalDateTime` 本地日历运算**、**`Files.move` 原子替换防写盘崩溃损坏**、**可注入时钟 `Supplier<LocalDateTime>` 测试技巧**。

---

## [L08] `l08-mcp`：纯标准库手写最小 stdio MCP 客户端（禁引 SDK）
- **原版参考**：`lessons/lesson-08/`（新增 `mcp_client.py`、`demo_mcp_server.py`、`tests/test_mcp.py`）
- **模块与包名**：`l08-mcp`（`com.namiagent.lesson08`）
- **实现清单**：
  1. **严禁引入官方 MCP SDK**：本课目标是亲手用约 160 行 Java 标准库写穿 MCP stdio JSON-RPC 2.0 协议。
  2. `McpServerConnection`：`ProcessBuilder` 拉起子进程（`stderr` 丢弃或定向诊断流，绝不混入 `stdout`），持 `ReentrantLock` 保护 `id` 自增与按行请求/响应匹配（忽略无 `id` 的服务端主动通知；单行读取带 30s 超时防卡死）；实现 `initialize`（`2025-11-25`）+ `notifications/initialized`、`listTools`（支持 `nextCursor` 循环分页）、`callTool`（文本拼接、非文本块占位、`isError` 前缀 `Error: `）、`close`（先关子进程 `stdin` 等 3s 优雅退出，超时再 `destroyForcibly`）。
  3. `McpManager`：从工作区外的 `STATE_DIR/mcp.json` 加载配置，把工具注册为 `mcp__<server>__<tool>`（描述截断 1000 字），默认风险均为 `CONFIRM`，仅配置在 `safe_tools` 里的才标 `Risk.SAFE`；单个服务启动失败只打日志，不拖垮主进程。
  4. `DemoMcpServer`：同一个模块内提供一个纯标准库带 `main` 的测试用 MCP Server（提供 `now` 和 `word_count` 两个工具，日志写 `System.err`），单测通过 `java -cp ... DemoMcpServer` 真实拉起子进程端到端验证！
- **验证**：完整移植 `test_mcp.py`（真实 stdio 子进程握手、分页发现、工具调用、未知方法报错、`safe_tools` 权限联动、坏配置容错、优雅关闭）。
- **台账联动**：复用 `#19` `#20` `#26`；新讲 **长驻子进程双向字符流管道（`BufferedWriter`/`BufferedReader` + `flush`）与 `ReentrantLock` 并发保护**。

---

## [L09] `l09-subagents`：独立上下文子 Agent 与虚拟线程并行派发
- **原版参考**：`lessons/lesson-09/`（新增 `subagent.py`，扩展 `Session`、`tests/test_subagent.py`）
- **模块与包名**：`l09-subagents`（`com.namiagent.lesson09`）
- **实现清单**：
  1. `Session` 扩展：支持 `allowedTools`（工具名白名单，`null` 表示全部；`handleCall` 额外校验防模型偷调未授权工具）、自定义 `system`、`depth` 层级。
  2. 运行时上下文 `RunContext`：用 `ThreadLocal<RunContext>`（或 Java 21 `ScopedValue`）在 `AgentRunner.run` 入口绑定 `(session, client, model, log)`，`finally` 清理——对应 Python `contextvars.ContextVar`，支持并发子线程拿到各自的父上下文。
  3. `SubAgentTools`：
     - `NEVER_FOR_SUB` 黑名单（禁掉派生、定时任务，以及后续第 10/11 课的 `submit_plan`、`remember`）；`MAX_DEPTH = 1`（子 Agent 禁止再派子 Agent）；`SUB_MAX_STEPS = 15`；返回结论截断 `RESULT_LIMIT = 3000` 字。
     - `delegate(task, kind)`：`explore` 只给 `Risk.SAFE` 工具，`worker` 给除黑名单外全部工具（共用父 `PermissionManager.ask` 审批）。
     - `delegate_parallel(tasks)`：最多 `MAX_PARALLEL = 3` 个只读 `explore` 子 Agent，使用 `Executors.newVirtualThreadPerTaskExecutor()` 并行执行并按顺序汇总结论。
- **验证**：完整移植 `test_subagent.py`（父子上下文隔离不污染、`explore` 禁写、`worker` 写操作照样过父确认、深度防套娃、3 路并行汇聚与超上限拒绝）。
- **台账联动**：复用 `#12`；新讲 **`ThreadLocal` / `ScopedValue` 调用链隐式上下文传递（对比 Node.js `AsyncLocalStorage`）**。

---

## [L10] `l10-planning`：待办清单与代码强制只读的计划模式
- **原版参考**：`lessons/lesson-10/`（新增 `planning.py`，更新 `permissions.py`、`agent.py`、`bot.py`、`tests/test_planning.py`）
- **模块与包名**：`l10-planning`（`com.namiagent.lesson10`）
- **实现清单**：
  1. `update_plan` 工具（`Risk.SAFE`）：校验步骤非空、状态合法（`pending` / `in_progress` / `completed`）、**同一时刻最多 1 个 `in_progress`**；更新 `session.plan`，并扫描 `session.messages` 把之前所有以 `"[plan]"` 开头的旧计划工具结果替换为一句 `"[plan] 这是旧版计划，已被后面的版本取代"` 节省上下文。
  2. 计划模式（`/plan <任务>` 由用户在 CLI 或 Bot 显式触发，绝不交给模型自进）：`PermissionManager.mode` 设为 `"plan"`（派出的子 Agent 同步继承该 `mode`！）；在 `mode == "plan"` 下，除 `Risk.SAFE` 工具与 `submit_plan` 外，**一切有副作用工具在权限第 2 关直接硬拒绝，问都不问用户**。
  3. `submit_plan` 工具（`Risk.CONFIRM`，`renderCall` 展示计划全文）：用户按 `y` 批准后才走到工具函数体内，将 `session.perms.mode` 切回 `"normal"` 放行后续修改。
- **验证**：完整移植 `test_planning.py`（多 `in_progress` 校验、旧计划折叠替换、计划模式硬拦写操作与子 Agent 写操作、`submit_plan` 批准解锁与拒绝保持锁定）。
- **台账联动**：复用 `#15`；巩固状态机门禁与上下文原地折叠技巧。

---

## [L11] `l11-memory`：确认式长期记忆与跨会话检索（内核收官版）
- **原版参考**：`lessons/lesson-11/`（新增 `memory.py` 及全套 9 个测试文件共 49 个用例）
- **模块与包名**：`l11-memory`（`com.namiagent.lesson11`）
- **实现清单**：
  1. `MEMORY.md`（位于工作区外的 `STATE_DIR/MEMORY.md`）：会话启动 `buildSystem()` 时读取一次快照拼入 system prompt（会话中途新记的条目写盘，下个会话生效，保持当前会话 prompt 稳定）。
  2. `remember` 工具（**`Risk.CONFIRM`**，`renderCall` 原文展示动作与新旧条目，且列入 `NEVER_FOR_SUB`）：支持 `add`、`replace`（`old` 必须**恰好唯一匹配 1 条**，0 条或多条均报错）、`remove`；单条压成单行，总字数严格限制 `MAX_CHARS = 2000`（超限提示模型先 `replace` 合并或 `remove` 清理）；`.tmp` 原子替换写盘。
  3. `search_sessions` 工具（`Risk.SAFE`）：按文件最后修改时间倒序扫描 `STATE_DIR/sessions/*.json`，只搜 `user` 和 `assistant` 文本，空格分词**全部命中（AND 语义，大小写不敏感）**才算，截取命中词前后片段（`-80` ~ `+160`），最多返回 `MAX_HITS = 5` 条。
  4. **对外可见性整理**：`l11-memory` 的核心类（`Session`、`AgentRunner`、`PermissionManager`、`McpManager`、`Planning` 等）设为 `public`，并留好 `LlmClient`、`ToolCallListener`、`AskHandler` 三个干净接口，供下一阶段 `nami-web` 直接导入组合！
- **验证**：确认 `l11-memory` 包含并跑通从第 3 课累积到第 11 课的**全套 49+ 个 JUnit 测试用例**（对标原版 `lessons/lesson-11/tests/` 全部 9 个测试文件），再用真实 DeepSeek 跑一次 CLI 验证。
- **台账联动**：复用 `#22` `#32`；新讲 **按文件修改时间（`Files.getLastModifiedTime`）倒序流式短路检索**。

---

## [WEB] `nami-web`：浏览器双栏实时可视化与 `--demo` 剧本模式
- **原版参考**：`web/app.py`、`web/demo.py`、`web/index.html`
- **模块与包名**：`nami-web`（`com.namiagent.web`，依赖 `l11-memory` + `common`，主类 `NamiWebServer`）
- **实现清单**：
  1. **不改 `l11-memory` 与 `web/index.html` 任何代码**：启动时自动定位仓库根目录下的 `web/index.html`（兼容从仓库根目录或 `nami-web/` 子目录启动）。
  2. **三接口包装**：
     - `TracingLlmClient` 包装真实客户端或 `DemoLlmClient`（复刻 `web/demo.py` 4 步剧本、0.8s 思考延迟与 `reasoningContent`，`--demo` 模式自动将工作区与状态目录指向临时目录，无需 `API_KEY`），推送 `llm_request`（含 `purpose = step/summary`、`messages`、`session`、`depth`）和 `llm_response`（含 `seconds`、`content`、`reasoning`、`tool_calls`、`prompt_tokens`、`completion_tokens`）。
     - `ToolCallListener` 推送 `tool_start` 与 `tool_result`（含 `denied` 布尔标记）。
     - `webAsk`：生成 8 位 `confirm_id`，存入 `ConcurrentHashMap<String, CompletableFuture<AskReply>>`，推 `confirm_request`（含 `rendered`、`rememberable`），`future.get(600, SECONDS)` 等待弹窗确认，完成后推 `confirm_result`。
  3. **JDK `HttpServer` + 虚拟线程 + SSE 事件总线**：
     - `HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0)` 绑定 `Executors.newVirtualThreadPerTaskExecutor()`。
     - 实现 `ARCHITECTURE.md` 第 4 节列出的全部 6 个路由（`/`、`/api/state`、`/api/events`、`/api/chat`、`/api/confirm`、`/api/reset`），SSE 连接先重放历史事件再阻塞消费 `BlockingQueue`（`poll(15, SECONDS)` 空闲发 `: ping\n\n` 心跳）。
- **验证**：
  1. JUnit 集成测试：随机空闲端口启动 `NamiWebServer --demo`，用 JDK `HttpClient` 验证 `GET /`、`GET /api/state`、订阅 `/api/events`、发 `POST /api/chat` → 收到 `confirm_request` → 发 `POST /api/confirm` (`y`) → 跑完剧本收到 `done` 全链路闭环！
  2. 本地启动 `--demo` 实测 `http://localhost:8765` 页面响应正常。
- **台账联动**：复用 `#12` `#13` `#29`；重点新讲/转正 **JDK 内置 `HttpServer` 与原生 SSE 流推送（待讲清单转正）**、**`CompletableFuture` 跨线程异步审批挂起与唤醒**、**装饰器模式（`TracingLlmClient`）**。
