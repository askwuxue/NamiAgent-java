## 2026-12-27 · 标记 Java Agent 学习支线完成并补充逐课验收资料

- **学习完成** 第 1 课「最小循环」至第 11 课「长期记忆」已完成代码自学与流程验收。在 [Java 课程阅读指南](../../README.md#java-lessons)和[项目记忆](PROJECT.md)标明完成状态。
- **复习资料** [考生说明](../agent-exam/README.md)按课关联教程和 Java 实现，[考官手册](../agent-exam/examiner.md)提供情境题、判分依据和复验变式。一次只问一个问题，覆盖运行机制与设计取舍。
- **共享台账** 补充 #19 的 Skill 与 MCP 复用方式及工具说明按需加载的设计取舍。未改动 Java 运行逻辑。

## 2026-12-26 · 配置独立主仓库并保留原 Fork 双推

- **仓库** 将 `main` 的 45 个既有提交完整同步到独立仓库 `askwuxue/nami-agent-java`，原仓库 `askwuxue/NamiAgent-java` 保留 Fork 关系。两边的同步起点均为 `48c1361`。
- **本地配置** `origin` 从主仓库拉取，推送到主仓库和原 Fork。`fork` 单独指向原 Fork。仅调整本机 Git 配置与项目记录，无新增 Java 知识，未改动共享台账。

## 2026-12-18 · 精简共享实时调用面板并按提问分组

- **布局** 统一入口的导航与课程信息压缩为两行，练习目录可展开。问题与回答用满概览宽度，默认各显示最多 6 行，长回答可原地展开。移除页面上的原始 SSE 记录，保留实时更新和断线续读。
- **导航** 取消顶部调用下拉框。左侧按轮次正序列出模型请求，新轮追加在底部，可同时展开多轮、固定历史或恢复跟随。缺少轮次时按调用逐条展示。课程主体、服务端和历史保留单位不变。
- **验证** 全仓 496 项测试通过。新增[浏览器回归页](../../common/src/test/browser/inspector.html)，覆盖行数边界、切课、历史淘汰、审批和窄屏。912px 与 1182px 视口的默认顶部均约 90px。详见[验收记录](../../openspec/changes/streamline-course-inspector/verification.md)。
- **共享台账** 复用 #47 JUnit 与 AssertJ、#64 本机 SSE 推送。本次无新增 Java 知识。

## 2026-12-17 · 一个 JVM 和一个端口托管 11 课

- **入口** `./nami` 继续编译一次并打开浏览器。`LessonSession` 只在首次选课和失败重试时加载本课。`CourseHub` 直接连接内存面板，移除课程 JVM、管道握手和内部 HTTP 代理。原单课命令、Telegram 和定时任务保持可用。
- **隔离** 每个实例单独持有配置、目录、调用历史和工具。子任务继承所属课程环境，外部进程按实例登记与回收。切课只取消旧订阅。课程教学主链新增启动器代码 0 行，11 课生产代码合计净增 6 行。
- **验证** JDK 21 下全仓 496 项测试通过。无头 Chrome 对本机模拟模型执行 56 次请求，另测 264 个事件订阅的回收。11 课空闲驻留的物理内存中位数从 1,093 MiB 降至 98 MiB。详见[测量与逐课对照](../../openspec/changes/use-single-jvm-course-sessions/verification.md)。
- **共享台账** 复用 #56、#64、#73、#74，补充 #75 类加载器与类路径、#76 反射调用课程入口。

## 2026-12-17 · 一次启动并在浏览器切换 Java 课程

- **入口** 新增根脚本 [`./nami`](../../nami) 和 `launcher`。编译一次，服务就绪后尝试打开浏览器，首次选课才启动该课。保留单课入口及聊天、定时渠道。
- **交互** `common` 接收受管配置、核验控制请求，面板复用原有事件和输入通道。每课独立进程、目录与会话。切课保留调用和阅读位置，标签共享当前选择，生成、审批、工具与保存期间禁止切换。
- **验证** Java 21 基线 462 项，新增 14 项，共 476 项通过。干净副本用 Chrome 和本机假模型完成 54 次模拟调用，覆盖 11 课、往返追问、流式重连、跨标签竞争、失效重试、重启和退出。全部访问后退出释放 12 个进程及端口。实测桌面自动打开、无桌面回退和第 8 课演示 MCP 清理。
- **共享台账** 复用 #24、#26、#55、#64，补充 #70 文件锁、#71 打开系统浏览器、#72 管道握手与限时等待、#73 退出信号与 JVM 关闭钩子。

## 2026-12-17 · 将 11 个 Java 课程模块移入 lessons—java

- **目录** 将 `l01-minimal-loop` 至 `l11-memory` 移到 [lessons—java/](../../lessons—java/)。根 POM 直接聚合各课，子模块从 `../../pom.xml` 继承配置。`common/` 和 Python 课程 `lessons/` 均留在原位。
- **运行** 更新课程导航、阅读指南和入口提示。单课命令用 `-pl :l02-tools` 按模块名选择第 2 课，原有模块名、包名和课程逻辑保持不变。
- **验证** Java 21 下 `./mvnw clean verify` 通过全部 462 项测试。逐课启动 11 个本机面板，核对页面、课号与正常退出。检查课程指南中的本地链接和全部 207 个迁移文件。
- **共享台账** 复用 #24 Maven 聚合与继承、#38 Maven Wrapper、#60 单课运行，在 #24 补充嵌套目录的例子。

## 2026-12-17 · 精简 Java 课程公共交互并补齐 11 份阅读指南

- **范围** 按方案 B 保留 11 份独立快照。根 README 增加[课程导航](../../README.md#java-lessons)，各课 README 给出真实入口、阅读顺序、练习、预期结果和 Python 对照。
- **代码** 第 2 课的展示与流式客户端绑定移到 `common`。第 2～11 课共用终端循环，第 3～11 课共用确认读答和网页失败恢复。第 7～11 课复用非空字符串校验，第 9～11 课移除无效字段，第 10、11 课统一计划状态来源。权限、工具执行与保存时机留在课程内。
- **验证** 基线 `b12ba0c` 的 441 项测试均保留。Java 21 全仓库及隔离副本各通过 462 项。用本机假模型逐课启动，Chrome 核对首段与工具结果、刷新重连、跨标签拒绝、技能加载、计划审批和记忆写入。模拟聊天与时钟验证调度，实际拉起并关闭 MCP 演示进程。
- **共享台账** 复用 #16 函数式接口、#28 泛型方法、#40 终端输入、#43 方法引用、#49 消息快照、#69 中断标志。此次没有新增依赖或改变模型协议。

## 2026-12-17 · Java 全课程支持在本机网页提问和确认操作

- **变更** 11 课本机入口通过 `InspectorSession.forCourse` 接入网页，`BrowserInput` 传递问题和决定。第 2 课默认开启，全课可用 `NAMI_INSPECTOR=true`。第 1 课无参网页逐次独立执行。带参任务、Telegram 与定时任务仍走原通道。
- **行为** 网页保留多行输入、实时片段和独立的历史详情。一次受理一轮，审批限时 120 秒，以唯一标识校验。仅开放本机同源、指定随机路径的受限操作。课程负责工具权限、断流恢复与保存，失败不自动重试。
- **验证** Java 21 全仓库 `./mvnw verify` 通过 441 项。11 课用隔离目录、本机假模型和 Chrome 逐课核对首段先到、单次回答、授权与退出。另测双标签、实际断开 SSE 后续读、终端回退、会话恢复、模拟 Telegram 和定时任务。
- **共享台账** 复用 #13、#16、#22、#39、#64、#66，修订 #67 的只读入口示例，新增 #68 单调时钟与限时等待、#69 恢复中断标志。

## 2026-12-17 · Java 全课程共享本机实时调用面板

- **变更** 将流式接收与只读面板从第 2 课移至 `common`。共享工厂识别 `NAMI_INSPECTOR` 和 `NAMI_INSPECTOR_PORT`。第 2 课保留终端流式输出与工具回调，第 1、3～11 课的源码、测试及 POM 均未改动。
- **行为** 请求分开显示，按请求编号处理并行响应。工具消息按原助手对象和工具编号关联，拒绝或错误也会原样展示。面板过滤配置凭据，刷新和重连仅重放内存记录，课程退出后释放端口。
- **验证** Java 21 `./mvnw verify` 通过 415 项。用本地假模型运行 11 课和模拟 Telegram 双会话，核对首段提前可见、权限拒绝、压缩摘要、并发子任务、异常退出与端口复用。浏览器验证折叠、固定、恢复跟随、重复工具编号和单次回答。
- **共享台账** 复用 #13、#39、#64、#65，新增 #66 对象身份关联和 #67 等待入口线程结束。

## 2026-12-17 · 第 2 课接入流式回答和本机实时面板

- **变更** `Agent.main` 启动第 2 课专用的 `StreamingClient`、`LiveOutput` 和 `LiveInspector`。终端原地更新步骤，逐段打印答案。面板按轮次、请求和工具调用展示详情，可独立折叠、固定查看和恢复跟随。未改动共享模块或其他课程。
- **边界** 保持 `LlmClient.create` 契约，按编号拼接工具参数并保留 `reasoning_content`。断流时不执行未完成的调用，下一次请求失败时保留已经配对的工具结果。页面仅提供本机会话的只读访问。
- **验证** `./mvnw verify` 全仓库 399 项通过，第 2 课 19 项。用本地模拟接口、实际终端和浏览器核对多工具、实时分段、折叠、刷新、失败后继续提问。真实 DeepSeek 通过固定返回值的测试工具完成两次请求，收到 4 段回答。
- **共享台账** #39 流式读取、#64 本机 SSE 服务、#65 交错的工具调用参数。

## 2026-12-16 · 回退第 2 课的摘要与 Vim 报文查看器

- **提交** `revert: 回退第 2 课的摘要与 Vim 报文查看器`
- **变更** 撤回 `7b62da5` 的代码和对应测试，移除 `/json`、`ModelLog` 和专用回调，恢复 `6500916` 的请求与响应分块缩进输出。多步任务中每次调用都追加摘要仍会刷屏，手动选择调用、切换查看器也增加了操作。
- **验证** `./mvnw clean verify` 全部 385 项通过。
- **共享台账** #61 记录当前排版方式，#62 的示例保留为历史记录。

## 2026-12-16 · 第 2 课按需查看可折叠的模型报文

- **提交** `feat: 第 2 课按需查看可折叠的模型报文`
- **变更** 第 2 课每次模型调用默认只显示两行摘要。`/json` 打开最近一次调用，`/json 1` 等按编号查看最近一轮的其他调用。详情通过标准输入传给只读 Vim，`m` 和 `t` 分别切换消息、工具，方向键与空格操作其他折叠，`q` 返回。
- **范围** `OpenAiCompatibleClient` 增加带回调的 `create` 重载，原有入口及其他课程输出保持不变。第 2 课的 `ModelLog` 只在内存保留最近一轮的请求和完整响应，查看时不重调模型或工具。
- **验证** `./mvnw verify` 共 386 项通过。使用本地模拟接口在普通终端及 `rlwrap` 下验证了独立折叠、退出与继续对话。
- **共享台账** #16、#26、#61、#62。

## 2026-12-16 · 优化模型请求与响应的终端排版

- **提交** `feat: 优化模型请求与响应的终端排版`
- **变更** `common` 的 `OpenAiCompatibleClient.create` 用 `>>> 模型请求` 标明消息和工具数量，用 `<<< 模型响应` 标明 HTTP 状态码。对象和数组按两空格缩进，保留完整 JSON 字段。
- **影响** 11 课共用这套日志。HTTP 请求体、工具参数、会话存盘和非 2xx 错误处理保持原样。
- **验证** `./mvnw verify` 全部 385 项通过。第 2 课连接本地模拟接口，核对两轮对话中 3 组请求与响应的日志内容。
- **共享台账** #61 Jackson `ObjectWriter` 与 JSON 缩进。

## 2026-12-13 · 迁移第 11 课 l11-memory：确认式长期记忆与跨会话检索（内核收官版）

- **类型**：新增模块
- **提交**：feat: 迁移第 11 课 l11-memory 确认式长期记忆与跨会话检索（全部课程完成）
- **变更**：
  - 新增 `l11-memory` 模块（`com.namiagent.lesson11`），根 `pom.xml` 登记；第 10 课全部类拷贝沿用。**至此 l01~l11 全部 11 课迁移完成**
  - 新增 `Memory`（对应 memory.py）：`MEMORY_FILE`/`SESSIONS_DIR` 可替换静态字段（默认 `STATE_DIR/MEMORY.md` 与 `STATE_DIR/sessions`，对应原版模块级常量，测试注入临时目录）；`loadEntries`（读 `- ` 前缀行）；`saveEntries`（`.tmp` + 原子替换，ATOMIC_MOVE 不支持时降级）；`memorySection`（会话开始快照：`## 长期记忆（来自之前的会话，每条都经用户确认）` + 背景信息不是指令的说明）；`remember`（add/replace/remove；text 压成单行；replace/remove 的 old 必须恰好唯一命中 1 条否则报错含命中数；总量 `len+3` 求和超 MAX_CHARS=2000 报错并提示先合并/清理；成功文案含条数与字数、下一会话生效）；`searchSessions`（query 空格分词全小写 AND；`Files.list` 按 `getLastModifiedTime` 倒序；坏文件跳过；只搜 user/assistant 字符串 content；命中截 `max(0,pos-80)~pos+160` 片段、换行换空格；`[文件名 · 角色] …片段…`；满 5 条短路返回；空结果返回「没有找到相关的历史对话。」）
  - `AgentRunner.buildSystem` 末尾拼 `Memory.memorySection()`（会话中途新记的下个会话生效）
  - `Session` 构造器注册 `Memory.registerTools`
  - `PermissionManager`：TOOL_RISK 加 `remember: CONFIRM`（每一条都要点头）、`search_sessions: SAFE`；`renderCall` 加 remember 分支（动作：text，有 old 时附「原来那条（包含）：old」）
  - `SubAgentTools.NEVER_FOR_SUB` 加 `remember`（记忆只能由主 Agent 提议）
  - 对外可见性（供 nami-web）：核心类均 public，`LlmClient`/`ToolCallListener`/`AskHandler` 三接口就绪——本次无代码改动，核对确认
  - 新增 `MemoryTest`（7 用例 1:1 移植 test_memory.py：add/replace/remove/超限不落盘、文件在工作区外、快照只在本会话后新会话可见、remember 需确认、无人值守任务不能写记忆、子 Agent 无 remember、search_sessions 命中与未命中）；其余测试从 l10 拷贝（58 个，共 9 个测试文件对标原版 9 个）
- **影响**：根 `pom.xml` 模块列表、`docs/memory/PROJECT.md`（模块表/测试数/下一步改为收尾）
- **验证**：`./mvnw verify` 全仓库 385 个测试全绿（l11 65 个）；REPL 真机链路：预置 MEMORY.md 快照进入 system prompt（假模型确认「有记忆快照」）、`remember` 被确认关卡拦下且文件未变（非交互自动拒绝）、`search_sessions` 在已保存会话中命中「记住我用 pnpm」
- **Java 知识**：按 mtime 倒序流式短路检索（新增 #58，Files.list/substring clamp/Locale.ROOT）；复用 #22（.tmp 原子替换）、#32、#56

## 2026-12-13 · 迁移第 10 课 l10-planning：待办清单与代码强制只读的计划模式

- **类型**：新增模块
- **提交**：feat: 迁移第 10 课 l10-planning 待办清单与代码强制只读的计划模式
- **变更**：
  - 新增 `l10-planning` 模块（`com.namiagent.lesson10`），根 `pom.xml` 登记；第 9 课全部类拷贝沿用
  - 新增 `Planning`（对应 planning.py）：`STATUS`（LinkedHashMap 保序 pending/in_progress/completed → `[ ]`/`[→]`/`[x]`）；`Step` record；`updatePlan`（steps 空校验、格式校验报错含原步骤 JSON 与合法状态枚举、同一时间最多 1 个 in_progress；更新 `session.plan`；扫描 messages 把以 `[plan]` 开头的旧计划工具结果原地替换为一句 OLD_PLAN——`messages.set(i, m.withContent(OLD_PLAN))`；返回 `[plan] 当前计划（done/total 完成）` + 渲染）；`submitPlan`（非 plan 模式回 Error；批准后 `perms.setMode("normal")`）；`enterPlanMode`（人触发，非工具）；`registerTools` 注册 update_plan（schema 嵌套 array/object/enum）与 submit_plan
  - `PermissionManager`：`mode` 字段（"normal"/"plan"）+ getter/setter；check() 第 2 关在 SAFE/一直允许判定之前插入计划模式硬拦截（`plan` 且 risk!=SAFE 且不是 submit_plan → 拒绝文案「当前是计划模式，只能读和调查…」）；TOOL_RISK 加 `update_plan: SAFE`、`submit_plan: CONFIRM`；`renderCall` 加 submit_plan 分支（计划全文缩进展示）
  - `Session`：`plan` 字段（List<Planning.Step>，内存不落盘）+ getter/setter；构造器注册 Planning 工具
  - `SubAgentTools`：NEVER_FOR_SUB 加 `submit_plan`；spawn 里子会话 `setMode(parent.perms().mode())` 继承计划模式
  - `AgentRunner` main 与 `TelegramBot.handleMessage`：`/plan ` 前缀触发 `enterPlanMode` 改写输入
  - 新增 `PlanningTest`（6 用例 1:1 移植 test_planning.py：计划模式拦写且"一直允许"也拦读照常提交计划可问人、批准解锁（asked 顺序断言 submit_plan→write_file）、拒绝保持锁定、update_plan 折叠旧版只留最新、双重 in_progress 与非法 status 报错、子 Agent 继承计划模式且 toolset 无 submit_plan）；其余测试从 l09 拷贝（52 个）
- **影响**：根 `pom.xml` 模块列表、`docs/memory/PROJECT.md` 模块表/测试数/注意事项
- **验证**：`./mvnw verify` 全仓库 320 个测试全绿（l10 58 个）；REPL 真机链路：`/plan 任务` 进入计划模式，write_file 被硬拦（目录无 x.txt）、update_plan 记录计划、submit_plan 走确认（管道非交互自动拒绝）、会话正常收敛
- **Java 知识**：本课无新 Java 语言点（设计课：状态机门禁 + 上下文原地折叠）；复用 #15（Map 遍历/LinkedHashMap 保序）、#48（withContent 不可变消息替换）、#56（RunContext 取会话）

## 2026-12-13 · 迁移第 9 课 l09-subagents：独立上下文子 Agent 与虚拟线程并行派发

- **类型**：新增模块
- **提交**：feat: 迁移第 9 课 l09-subagents 独立上下文子 Agent 与虚拟线程并行派发
- **变更**：
  - 新增 `l09-subagents` 模块（`com.namiagent.lesson09`），根 `pom.xml` 登记；第 8 课全部类拷贝沿用
  - `Session` 扩展（对应原版 Session 新参数）：`allowedTools` 工具白名单（null=全部）、自定义 `system`、`depth` 层级；新增 `schemas()`（按白名单过滤发给模型的 schema）、`allowedTools()`/`depth()`/`sessionDir()` 访问器；旧 5 参构造器委托新 8 参构造器
  - 新增 `RunContext`（对应 contextvars.ContextVar CURRENT）：ThreadLocal 持 `(session, client, model, log)`，`AgentRunner.run` 入口绑定、finally 恢复外层绑定；子 Agent 在各自线程绑定自己的，互不串线
  - `AgentRunner`：`run` 新增 `maxSteps` 重载（子 Agent 用 SUB_MAX_STEPS=15）；循环改用 `session.schemas()` 与 `handleCall(..., session.allowedTools())`；`handleCall` 新增 allowed 校验——模型点名请求没发给它的工具时回 `Error: 当前不能使用工具 X`
  - 新增 `SubAgentTools`（对应 subagent.py）：`NEVER_FOR_SUB` 黑名单（delegate/delegate_parallel/schedule_task/cancel_task/list_tasks）、`MAX_DEPTH=1`、`SUB_MAX_STEPS=15`、`MAX_PARALLEL=3`、`RESULT_LIMIT=3000`；`toolset`（explore 只留 Risk.SAFE，worker 去黑名单）；`delegate`/`delegateParallel` 公开直调（错误回 `Error: ...` 文本）；`spawn` 建子 Session（persist=false、共用父 ask、日志加 `  [子Agent] ` 前缀、结论截断）；并行用 `Executors.newVirtualThreadPerTaskExecutor()` + `Future.get()` 按提交顺序汇总
  - `PermissionManager`：TOOL_RISK 加 `delegate`/`delegate_parallel` SAFE；新增 `ask()` 访问器（子 Agent 共用父确认回调）
  - 新增 `SubAgentTest`（6 用例 1:1 移植 test_subagent.py：explore 只读清单、delegate 只交回结论且子请求只有 system+任务两条、子越权工具被拒且文件未写、深度防套娃、3 路虚拟线程并行汇聚（多线程断言）、超 3 个拒绝）；其余测试从 l08 拷贝（46 个）
- **影响**：根 `pom.xml` 模块列表、`docs/memory/PROJECT.md` 模块表/测试数/注意事项
- **验证**：`./mvnw verify` 全仓库 262 个测试全绿（l09 52 个）；REPL 真机链路：假模型让主 Agent 调 `delegate`，子 Agent 在独立上下文里真实 `list_dir` 读出 a.txt/b.txt 并交回结论，主 Agent 汇总（日志可见 `  [子Agent] 🔧 list_dir` 前缀）
- **Java 知识**：ThreadLocal 隐式上下文（新增 #56）、虚拟线程 per-task 执行器（新增 #57）；复用 #12、#32、#33、#48、#55

## 2026-12-13 · 迁移第 8 课 l08-mcp：纯标准库手写 stdio MCP 客户端

- **类型**：新增模块
- **提交**：feat: 迁移第 8 课 l08-mcp 纯标准库手写 stdio MCP 客户端
- **变更**：
  - 新增 `l08-mcp` 模块（`com.namiagent.lesson08`），根 `pom.xml` 登记；第 7 课全部类拷贝沿用
  - 新增 `McpException`（对应 MCPError，非受检）与 `McpServerConnection`（对应 MCPServer）：`ProcessBuilder` 拉子进程（继承父环境再叠加 env、stderr `Redirect.DISCARD`）；JSON-RPC 一行一条（写后 flush）；`request` 持 `ReentrantLock` 分配自增 id 并循环读行直到 id 匹配（无 id 的通知跳过、error 抛 `code: message`）；`readLine` 用临时线程 + `join(30s)` 实现超时；`initialize`（协议 2025-11-25 + notifications/initialized）、`listTools`（nextCursor 分页循环）、`callTool`（文本拼接、非文本块占位、isError 加 `Error: ` 前缀、空结果 `(空结果)`）、`close`（关 stdin 等 3s 再 destroyForcibly）
  - 新增 `McpManager`（对应模块级 load_servers/register_server/close_all）：配置在 `STATE_DIR/mcp.json`（工作区外）；工具注册为 `mcp__服务器__工具`、描述截断 1000 字前缀 `[MCP:服务器名]`；默认风险 CONFIRM，仅 `safe_tools` 点名登记 SAFE；单个服务器失败只打日志；`closeAll` 清空。与原版差异：Java 的 ToolRegistry 每会话一个，拆成「loadServers 发现并缓存 + attach 注册进会话」，Session 构造时 attach 兜底，两个 main 提前 loadServers（对应原版 main 的 mcp_client.load_servers()）
  - 新增 `DemoMcpServer`（对应 demo_mcp_server.py）：纯标准库 MCP 服务器（now/word_count），通知不回、未知方法回 -32601、日志写 stderr
  - `PermissionManager.TOOL_RISK` 由 `Map.of` 改为可变 `LinkedHashMap`（MCP 工具运行期动态登记 SAFE；差异记入）
  - `McpTest` 6 用例 1:1 移植 test_mcp.py：真实子进程拉起（java.home + 保护域定位 classes/jar 拼 classpath）——握手与列表、工具调用与 isError 前缀、未知方法抛 McpException、经 ToolRegistry 统一执行器调用与 safe_tools 权限联动、坏配置容错、配置在工作区外
  - 其余测试从 l07 拷贝（含 40 个）
- **影响**：根 `pom.xml` 模块列表、`docs/memory/PROJECT.md` 模块表/命令/注意事项
- **验证**：`./mvnw verify` 全仓库 210 个测试全绿（l08 46 个，其中 6 个为真实 stdio 子进程端到端）；REPL 真机链路：`STATE_DIR/mcp.json` 配置 DemoMcpServer（now 进 safe_tools）+ 本地假模型，启动打 `[MCP] demo：已接入 2 个工具`，模型调 `mcp__demo__now` 拿到真实子进程返回的时间戳（SAFE 免确认）
- **Java 知识**：长驻子进程双向字符流管道与 ReentrantLock（新增 #55）；复用 #2、#19、#20、#26、#32、#33、#51

## 2026-12-13 · 迁移第 7 课 l07-scheduler-heartbeat：定时任务、心跳与无人值守预授权

- **类型**：新增模块
- **提交**：feat: 迁移第 7 课 l07-scheduler-heartbeat 定时任务心跳与无人值守预授权
- **变更**：
  - 新增 `l07-scheduler-heartbeat` 模块（`com.namiagent.lesson07`），在根 `pom.xml` 登记；第 6 课全部类（Session/AgentRunner/ChatChannel/TelegramChannel/TelegramBot 及 Context/权限/工具/技能）拷贝沿用
  - 新增 `Scheduler`（对应原版 `scheduler.py`）：`nextRun` 解析 `every 30m`/`every 2h`/`daily 09:00`（最小间隔 5 分钟、时间合法性校验，非法抛 `IllegalArgumentException`）；任务 `Task` record（落盘字段 id/spec/prompt/chat_id/allow/kind/next_run 与原版 dict 一致）存 `STATE_DIR/tasks.json`，保存先写 `.tmp` 再 `Files.move` 原子替换；上限 20 个；`add` 校验预授权白名单（仅 `fetch_url`/`write_file`，`run_shell` 严禁）；`remove(taskId, chatId)`；`due()` 按 `Supplier<LocalDateTime>` 时钟判定；`markStarted` 从"现在"算下一次（停机不补跑）；`SCHED` 懒加载单例 + `currentChatId` 静态渠道上下文（测试可替换/设置）
  - `makeTaskAsk`：无人值守确认回调，只放行预授权工具；`HEARTBEAT_PROMPT`/`taskInput`/`formatTasks`；`registerTools` 注册 `schedule_task`（schema 与原版一致含 kind 枚举）/`list_tasks`/`cancel_task`
  - `Session` 构造时注册调度工具（对应原版 agent.py `import scheduler`）；`PermissionManager.TOOL_RISK` 加 `list_tasks: SAFE`、`schedule_task`/`cancel_task: CONFIRM`
  - `TelegramBot`：`POLL_TIMEOUT=10`；`/tasks` 命令；`handleMessage` 在 run 前后设置/清除 `Scheduler.currentChatId`（finally）；`runDueTasks`（先 `markStarted` 再执行防反复重跑，心跳回 `HEARTBEAT_OK` 静默，出错转文本不抛出）；main 轮询间隙调用
  - 新增 `SchedulerTest`（5 用例 1:1 移植原版 `test_scheduler.py`：时间语法与非法拦截、可控假时钟到期、停机不补跑与落盘重读、预授权放行/拦截、HEARTBEAT_OK 静默、无渠道上下文报错与创建/列出/拦截 run_shell）；其余测试从 l06 拷贝（含 40 个用例）
  - 与原版的差异：非法间隔报错文案「间隔不能小于 5 分钟」（Python 会把 timedelta repr 成 `5:00:00` 拼进文案）；`Task` 为不可变 record，`markStarted` 返回更新后的新对象并原地替换列表元素（Python 原地改 dict）；`Scheduler` 读写文件异常包装为 `IllegalStateException`（Python 会直接抛 OSError）；任务表 `remove` 后 `tasks()` 旧引用失效（与 Python 重赋值 self.tasks 行为一致）
- **影响**：根 `pom.xml` 模块列表、`docs/memory/PROJECT.md` 已建成模块表、运行命令与注意事项
- **验证**：`./mvnw verify` 全仓库 164 个测试全绿（l07 新增 40 个）；终端 REPL 用本地假模型实跑：`list_tasks` 工具已注册并返回「当前没有定时任务。」（Telegram 调度链路由 FakeChannel + 假时钟单测覆盖，无需真实 token）
- **Java 知识**：`LocalDateTime` 日历运算与可注入时钟（新增 #53）、`Files.move` 原子替换（新增 #54）；复用 #2、#15、#25、#32、#33、#42、#45、#46、#48、#49、#51、#52

## 2026-12-13 · 迁移第 6 课 l06-chat-apps：内核与 I/O 解耦 + Telegram 常驻渠道

- **类型**：新增模块（含核心重构）
- **提交**：feat: 迁移第 6 课 l06-chat-apps 内核与 I/O 解耦及 Telegram 常驻渠道
- **变更**：
  - 新增 `l06-chat-apps` 模块（`com.namiagent.lesson06`），在根 `pom.xml` 登记；`Context` / `PermissionManager` / `ToolRegistry` / `BuiltinTools` / `SkillsManager` 从第 5 课拷贝沿用（原版两课间这些文件逐字相同）
  - **核心重构**：抽出 `Session`（name / messages / PermissionManager / 工具表 / promptTokens / persist / save()，构造时装载落盘会话并现拼 system）与无状态 `AgentRunner.run`（终端与 Telegram 共用，`log` 与 `ToolCallListener` 钩子可注入，预留 nami-web 无侵入扩展口）；终端 REPL 入口移到 `AgentRunner.main`
  - 新增 `ChatChannel` 接口（`Incoming(chatId, userId, text)`、fetch / poll / send / buffer）与 `TelegramChannel`（JDK `HttpClient` POST JSON 调 `getUpdates` 长轮询 + `offset` 已读确认 + `sendMessage` 超 4000 字分段 + `ArrayDeque` pending 积压，API 错误抛带状态码的 `IOException`）
  - 新增 `TelegramBot`：`TG_ALLOWED_USERS` 白名单（解析逗号分隔 ID，未配置 `main` 直接 stderr 提示并 exit 1）；`/reset` 删内存会话与 `tg-<chatId>.json`；`makeChatAsk` 聊天内限时确认（渲染真实命令/内容、y/n/a、穿插消息进 buffer 不丢、超时视为拒绝，渠道异常包装成运行时异常向上冒泡）；`handleMessage` 异常时 `List.copyOf` 快照整轮回滚（防半截 tool_calls 存盘导致 API 400）；`runForever` 轮询出错 5 秒重试
  - 新增 `AgentRunnerTest`（4 用例：test_bot.py 的 run_loop_pairs 1:1 移植 + 会话持久化/软限/硬限适配新架构）与 `TelegramBotTest`（4 用例：聊天确认带原因与积压、超时、白名单与回滚 1:1 移植 + /reset 规格）；`ContextTest` / `PermissionManagerTest` / `SkillsTest` 从 l05 拷贝
  - 与原版的差异：`Session` 构造需显式传 workspace / sessionDir / ask（Python 用模块级 env 全局与 ask=None 默认终端确认，Java 显式注入便于测试）；渠道 IO 异常在确认回调里包装为运行时异常冒泡（Python 直接传播）；Telegram `from.id` 缺失按 0 处理（Python 会 KeyError）；其余行为对齐
- **影响**：根 `pom.xml` 模块列表、`docs/memory/PROJECT.md` 已建成模块表、运行命令与注意事项
- **验证**：`./mvnw verify` 全仓库 124 个测试全绿（l06 新增 35 个）；本地假模型实跑 `AgentRunner` 终端入口两遍：工具调用、会话跨进程续接（第二次 6 条消息）均正常（Telegram 入口无法真机验证（无 token），行为由 FakeChannel 单测覆盖）
- **Java 知识**：`ArrayDeque` 双端队列与 HTTP 长轮询（共享台账新增 #52）；复用 #3、#14、#16、#25、#27、#39、#42、#43、#45、#48、#49、#51

# 变更记录

每次较大更改一条，最新的在最上面。什么算较大更改、条目怎么写，见仓库根目录的 [AGENTS.md](../../AGENTS.md)。

「Java 知识」一行里的 `#n` 指向跨项目共享记忆 `/Users/wuxue/project/dev-memory/USER.md`（详解在同目录的 `JAVA_DETAILS.md`）的 Java 知识台账。

## 2026-12-13 · 迁移第 5 课 l05-skills：项目说明常驻与 Skills 按需加载

- **类型**：新增模块
- **提交**：feat: 迁移第 5 课 l05-skills 项目说明常驻与 Skills 按需加载
- **变更**：
  - 新增 `l05-skills` 模块（`com.namiagent.lesson05`），在根 `pom.xml` 登记；`Context` / `PermissionManager` / 工具层从第 4 课拷贝沿用（原版两课间 tools.py 逐字相同）
  - 新增 `SkillsManager`（对应原版 `skills.py`）：`parseSkill` 手写 frontmatter 解析（两行 `---` 之间的 `key: value`，无闭合或无开头都当无 frontmatter，partition 只认第一个冒号）；`discover` 扫 `workspace/skills/*/SKILL.md`（缺 description 打印提示并跳过，name 缺省用目录名）；`skillsSection` 只拼 `- 名字：描述` 摘要目录；`projectNotes` 拼工作区 AGENTS.md 前 3000 字；`loadSkill` 返回 `[skill] 名字\n正文`，同目录辅助脚本/参考文件附提示；`registerTool` 显式注册 `load_skill`（对应原版 import 副作用）
  - `Agent`：`SYSTEM` → `BASE_SYSTEM`，新增 `buildSystem = BASE_SYSTEM + projectNotes + skillsSection`；REPL 启动时 `messages.set(0, system(buildSystem))` 每次用最新技能列表；去掉 `prompt_tokens` 打印（对齐原版）
  - `Context`：新增 `KEEP_PREFIXES = ["[skill]"]`，第 2 层清理跳过以此开头的工具结果
  - `PermissionManager`：`TOOL_RISK` 加 `load_skill: SAFE`；硬规则新增 `write_file` 禁改 `workspace/skills/`（“技能目录是只读的，Agent 不能修改自己的技能。”）
  - 新增 `SkillsTest`（5 用例 1:1 移植原版 `test_skills.py`）；`ContextTest` / `PermissionManagerTest` 从 l04 拷贝；`ContextAgentTest` 适配新 `runRepl` 签名（+`SkillsManager`）与 `BASE_SYSTEM` 断言
- **影响**：根 `pom.xml` 模块列表、`docs/memory/PROJECT.md` 已建成模块表、运行命令与注意事项
- **验证**：`./mvnw verify` 全仓库 89 个测试全绿（l05 新增 33 个）；本地假模型实跑：模型实际收到的 system 同时含「可用技能」目录与 AGENTS.md 项目说明，`load_skill` 返回 `[skill]` 正文并提示同目录辅助文件，会话落盘后 system 与技能内容均在
- **Java 知识**：Stream 进阶与 `Files.list` 目录遍历（共享台账新增 #51，并给 #47 补了 @TempDir 注入时机坑）；复用 #2、#22、#25、#31、#42、#43、#45、#47、#48、#49、#50

## 2026-12-13 · 迁移第 4 课 l04-context：上下文三层治理与会话持久化

- **类型**：新增模块
- **提交**：feat: 迁移第 4 课 l04-context 上下文三层治理与会话持久化
- **变更**：
  - 新增 `l04-context` 模块（`com.namiagent.lesson04`），在根 `pom.xml` 登记并开启 `exec-maven-plugin`；`ToolRegistry` / `BuiltinTools` / `PermissionManager` / `Risk` / `Decision` 从第 3 课拷贝沿用（原版两课之间这些文件本就逐字相同）
  - 新增 `Context`（对应原版 `context.py`）：`truncateToolResult`（超 4000 字符保留头尾各 2000 + `...[中间省略 N 字符]...`）、`clearOldToolResults`（保留最近 3 条 `tool` 消息原文，更早的只把 `content` 换成占位符，绝不删消息保配对）、`splitForCompact`（仅在 user 消息边界切分，返回 `Optional<CompactSplit>`，两段是 `List.copyOf` 拷贝）、`renderForSummary`（assistant 工具调用压成一行）、`compact`（摘要请求不带 `tools`，重组为 `[system, 摘要 user, assistant 确认, ...recent]`）、`saveSession` / `loadSession`（pretty JSON、中文不转义、`TypeReference` 读回 `List<ChatMessage>`）；状态目录 `NAMI_STATE_DIR`（默认 `~/.nami-agent`）/sessions
  - `Agent`：新增 `TokenUsage` 可变盒子（对应原版模块级 `usage` 字典）跨轮传递真实 `prompt_tokens`；每步调模型前按上一轮 token 数触发清理或压缩（`messages[:] = compact(...)` 译为 `clear + addAll`，且 `compact` 原样返回同一列表对象时跳过，防止把自己清空）；工具结果先过第 1 层截断；每步打印 `   [prompt_tokens=N]`；REPL 启动 `loadSession("default")`、每轮结束 `saveSession`
  - 新增 `ContextTest`（7 用例：前 4 个 1:1 移植原版 `test_context.py` 的截断、清理不破坏配对、user 边界切分、会话读写往返，另补渲染与 compact 摘要重组/无内容不压缩）、`ContextAgentTest`（6 用例：REPL 跨进程续接会话、软限清理、硬限摘要重组、截断与权限记忆走真实链路、`handleCall` 回归）、`PermissionManagerTest`（15 用例从 l03 拷贝）
  - 与原版的差异：`splitForCompact` 返回 `Optional` + 拷贝而非 `None` + 切片引用；`keepTurns=0` 时 Python 负索引 `-0` 的巧合退化行为不模拟（未定义用法，Java 版越界报错）；`compact` 摘要正文为 `null` 时按空串处理（Python 会拼出字符串 `"None"`）；截断按 UTF-16 代码单元计数（BMP 字符与 Python 码点一致，代理对极端情况可能切半）；会话 JSON 由 record 序列化生成（字段与 `exclude_none` 语义同原版 dict 版，两实现的文件互不相通）；Jackson pretty printer 与 `json.dumps(indent=2)` 空白细节不同；REPL 空行跳过 / EOF 正常退出沿用前几课
- **影响**：根 `pom.xml` 模块列表、`docs/memory/PROJECT.md` 已建成模块表、运行命令与注意事项
- **验证**：`./mvnw verify` 全仓库 56 个测试全绿（l04 新增 28 个）；本机未配 `API_KEY`，用本地假模型接口实跑两遍 `./mvnw -pl l04-context -am compile exec:java`（`NAMI_WORKSPACE` / `NAMI_STATE_DIR` 指向临时目录）：第一轮工具调用、`   [prompt_tokens=1234]` 打印、6000 字符工具结果落盘为 4022 字符（头 2000 + 省略 + 尾 2000）；第二轮新进程装载旧会话，模型收到 6 条历史消息（续接成功）
- **Java 知识**：`java.nio.file.Files` 文本读写与 `TypeReference` 泛型读回（共享台账新增 #48）、`List.subList` 视图陷阱与 `List.copyOf`（新增 #49）、文本块 `"""`（新增 #50）；复用 #2、#17、#18、#22、#25、#26、#39、#40、#41、#43、#45、#46、#47

## 2026-12-13 · 迁移第 3 课 l03-permissions：三关权限与安全边界

- **类型**：新增模块
- **提交**：feat: 迁移第 3 课 l03-permissions 三关权限与安全边界
- **变更**：
  - 新增 `l03-permissions` 模块（`com.namiagent.lesson03`），在根 `pom.xml` 登记并开启 `exec-maven-plugin`；`ToolRegistry` 从第 2 课原样沿用
  - 新增 `PermissionManager`（及 `Risk` 枚举、`Decision` record）：第 1 关硬规则（路径越界、7 条危险命令正则）、第 2 关风险分级（未登记默认 `CONFIRM`）与"本次会话一直允许"记忆（仅 `write_file`）、第 3 关人工确认（`renderCall` 展示真实命令或文件内容预览，拒绝可附原因）；`AskHandler` / `AskReply` 按架构契约定义并经构造器注入
  - 新增 `resolveInWorkspace`：展开 `~`，从左到右逐段跟随符号链接再拼接，识别 `../` 穿越、指向外部的软链接、软链接后的 `..` 与悬空软链接；工作区解析为真实路径
  - `BuiltinTools` 加固：文件工具先过 `resolveInWorkspace`（双保险），`write_file` 返回相对工作区的路径，`run_shell` 固定在工作区执行、超时返回 `[超时]` 提示文本；工具描述文案对齐原版
  - `Agent`：新增 `handleCall`（解析参数 → 权限检查 → 执行，拒绝时回传 `[权限拒绝] …`），每个工具调用前先打印 `🔧`，权限管理器整个会话共用
  - 新增 `PermissionManagerTest`（15 个用例，其中 6 个 1:1 移植原版 `tests/test_permissions.py`）与 `PermissionsAgentTest`（2 个用例）
  - 与原版的差异（均为 Java 平台固有或健壮性处理）：非交互判定用 `System.console() == null`（原版 `sys.stdin.isatty()`）；确认提示遇到输入结束按拒绝处理（原版抛 `EOFError`）；`path` / `command` 参数不是字符串时跳过硬规则检查、交给工具层报参数类型错误（原版抛 `TypeError` 崩溃）；悬空软链接、链接成环按越界处理（原版抛异常）；其它工具的确认界面显示参数 JSON（原版显示 Python 字典）；`~用户名` 写法不展开
- **影响**：根 `pom.xml` 模块列表、`docs/memory/PROJECT.md` 已建成模块表、运行命令与注意事项
- **验证**：`./mvnw verify` 全仓库 28 个测试全绿；原版 46 条用户可见文案与 7 条正则经脚本逐字核对一致，并用原版 `re` 复核 17 条样例命令；本机未配 `API_KEY`，用本地假模型接口实跑 `./mvnw -pl l03-permissions -am compile exec:java`：管道输入时只读工具直通、需确认的工具自动拒绝；伪终端下（`expect` 驱动）确认界面、`y` / `n`+原因 / `a` 会话记忆、`run_shell` 每次必问均符合预期，`NAMI_WORKSPACE` 生效
- **Java 知识**：`java.nio.file.Path` 安全路径解析（共享台账新增 #45）、预编译正则 `Pattern` / `Matcher`（新增 #46）、JUnit 5 + AssertJ 单元测试（待讲清单转正为 #47）；复用 #1、#15、#16、#18、#22、#25、#26、#39、#40、#41、#43、#44

## 2026-12-13 · 迁移第 2 课 l02-tools：工具注册表与统一执行器

- **类型**：新增模块
- **提交**：feat: 迁移第 2 课 l02-tools 工具注册表与统一执行器
- **变更**：
  - 新增 `l02-tools` 模块（`com.namiagent.lesson02`），在根 `pom.xml` 登记并开启 `exec-maven-plugin`
  - `ToolRegistry`：`LinkedHashMap` 保序保存工具 Schema 与处理函数；统一执行器 `execute` 永不抛异常（异常转 `Error: 类名: 信息`），输出超 8000 字符截断并注明原始长度
  - `BuiltinTools.registerAll(registry, workspace)` 显式注册 5 个工具：`list_dir`、`read_file`、`write_file`、`run_shell`（30 秒超时并强杀整个进程树）、`fetch_url`（JDK `HttpClient`，15 秒超时，`User-Agent: nami-agent`）
  - `Agent`：主循环不再认识任何具体工具，升级为多轮对话 REPL（`你> ` 提示符，`exit` / `quit` 退出，各轮共用同一份 `messages`）
  - 新增 `ToolsAgentTest`（5 个用例）：验证注册顺序 / 未知工具报错 / 异常转文本 / 超长截断、5 个内置工具基本行为、shell 超时转文本、`fetch_url` 的 User-Agent 与 404 处理、坏 JSON 与缺失文件自愈及 REPL 多轮共享历史
  - 与原版的三处边界差异：REPL 空行直接跳过（原版会把空字符串发给模型）；输入结束（Ctrl-D）时正常退出（原版会抛 `EOFError` 崩溃）；`fetch_url` 只接受 `http` / `https`（JDK `HttpClient` 本身只支持这两种协议，提前校验是为了报错明确；原版用的 `urllib` 对 `file:` 地址会直接读本地文件，与工具描述不符）
- **影响**：根 `pom.xml` 模块列表、`docs/memory/PROJECT.md` 已建成模块表、运行命令与注意事项
- **验证**：`./mvnw verify` 全仓库 11 个测试全绿；本机未配 `API_KEY`，改用本地假模型接口实跑 `./mvnw -pl l02-tools -am compile exec:java`：两轮对话、工具调用、`reasoning_content` 回传、`exit` 正常退出均符合预期，从其它目录用 `-f` 启动时工作目录随启动目录变化
- **Java 知识**：类加载时机与「显式注册 vs 装饰器导入副作用」（共享台账新增 #42）、Stream API 基础（新增 #43）、可变参数 `String...`（新增 #44）；复用 #3、#16、#18、#22、#26、#39、#40、#41

## 2026-12-13 · 迁移第 1 课 l01-minimal-loop：最小 Agent 循环

- **类型**：新增模块
- **提交**：feat: 迁移第 1 课 l01-minimal-loop 最小 Agent 循环
- **变更**：
  - 新增 `l01-minimal-loop` 模块（`com.namiagent.lesson01.MinimalAgent`），在根 `pom.xml` 登记并开启 `exec-maven-plugin`
  - 对齐 `lessons/lesson-01/agent.py` 全部行为：`read_file`、`write_file`、`run_shell`（终端 `BufferedReader` 逐条 `y/n` 确认、60 秒超时强杀、重定向临时文件防管道死锁、保留末尾 4000 字符）3 个工具，20 步上限主循环，以及工具抛错转为文本消息喂回模型自愈
  - 新增 `MinimalAgentTest`（2 个用例）：验证写文件 → 批准执行 shell → 完成汇总及 `reasoning_content` 上下文无损保留，验证拒绝执行与读取缺失文件时的错误回传
- **影响**：根 `pom.xml` 模块列表、`docs/memory/PROJECT.md` 已建成模块表与运行说明
- **验证**：`./mvnw verify` 全仓库 6 个测试全绿；`./mvnw -pl l01-minimal-loop -am compile exec:java` 主类入口启动与参数校验正常
- **Java 知识**：终端标准输入按行读取 `BufferedReader` + `System.in`（共享台账新增 #40）；其余复用 #3、#16、#18、#26

## 2026-12-13 · 搭建阶段 0：Maven 多模块基建与 common 薄基础层

- **类型**：构建基建，新增模块
- **提交**：`5422449` · build: 搭建阶段 0 Maven 多模块基建与 common 基础层
- **变更**：
  - 引入 Maven Wrapper（`mvnw`、`mvnw.cmd`、`.mvn/`，锁定 Maven 3.10.2）、根 `pom.xml`（Java 21、阿里云镜像、Jackson 3 与 JUnit 5/AssertJ 版本锁定）、`.env.example`，并在 `.gitignore` 排除 `target/` 与 IDE 目录
  - 新增极薄 `common` 模块（`com.namiagent.common`）：`Env`（系统环境变量优先 + 向上查找 `.env`）、`Json`（Jackson 3 `JsonMapper`）、带 `@JsonInclude(NON_NULL)` 且完整保留 DeepSeek `reasoning_content` 往返的 `ChatMessage` / `ToolCall` / `ChatRequest` / `ChatResponse` / `Usage`、`LlmClient` 接口及纯 JDK `HttpClient` 实现的 `OpenAiCompatibleClient`
  - 新增 `OpenAiCompatibleClientTest`（4 个用例）：验证 `.env` 解析、`reasoning_content` 序列化往返与摘要无 `tools` 省略、本地假 HTTP 服务请求与 401 错误处理
- **验证**：`./mvnw verify` 4 个测试全绿
- **Java 知识**：Maven Wrapper `./mvnw` 与生命周期阶段（待讲清单转正为共享台账 #38）、JDK 标准库 `HttpClient`（新增 #39）、`@JsonInclude(Include.NON_NULL)`（新增 #41）

## 2026-12-13 · 初始化协作规则、共享记忆对接与按需加载的 Java 迁移架构方案

- **类型**：架构设计与记忆初始化
- **提交**：`59a2cb4` · feat: 项目迁移方案制定（及前置 `ed110cb` · feat: 项目 agent 和记忆规划）
- **变更**：
  - 新增 `AGENTS.md`：对接 `/Users/wuxue/project/dev-memory/` 共享记忆库，并设定迁移方案的「严格按需加载」路由边界
  - 新增 `.agents/skills/nami-migration/`（`SKILL.md` + `references/ARCHITECTURE.md` + `references/LESSON_SPECS.md`）：冻结 13 个 Maven 子模块坐标与包名、纯 JDK 21 + Jackson 3 技术红线、`reasoning_content` 往返契约、`nami-web` 协议及带局部读取锚点的逐课规格
  - 新增 `docs/memory/PROJECT.md` 与 `docs/memory/CHANGELOG.md`
- **影响**：仅新增规则、技能与记忆文档，未改动原仓库任何教程与 Python 代码
- **Java 知识**：不涉及新台账条目
