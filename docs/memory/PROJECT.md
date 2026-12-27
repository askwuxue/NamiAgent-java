# 项目记忆：NamiAgent-java

这份文件只描述项目**当前**已建成的真实状态（保持轻量，每次会话必读）。历史在 [CHANGELOG.md](CHANGELOG.md)，更新纪律在 [AGENTS.md](../../AGENTS.md)，使用者与 Java 台账在 `/Users/wuxue/project/dev-memory/USER.md`。

> **架构与迁移蓝图位置（按需加载）**：完整的 Java 重写架构契约与 13 个模块逐课规格已落档至 [`.agents/skills/nami-migration/`](../../.agents/skills/nami-migration/SKILL.md)——**仅在执行课程迁移/新建模块任务时按需读取，普通问答与读代码严禁加载**。

- **学习状态 · 已完成（2026-12-27）**。Java 版 Agent 流程学习支线已完成第 1～11 课的代码自学与逐课验收，至「长期记忆」结束，无待补课。
- 11 课已迁移并接入[统一启动器与课程阅读指南](../../README.md#java-lessons)，可从浏览器切换课程、继续对话和按提问查看调用历史。
- 主仓库为 [askwuxue/nami-agent-java](https://github.com/askwuxue/nami-agent-java)，原 [askwuxue/NamiAgent-java](https://github.com/askwuxue/NamiAgent-java) 保留与 [aa1143/NamiAgent](https://github.com/aa1143/NamiAgent) 的 Fork 关系。
- 本机这份克隆的 `main` 跟踪主仓库的 `origin/main`。`git pull` 从主仓库拉取，`git push` 依次推送到主仓库和原 Fork。两次推送独立执行，可用 `git remote get-url --push --all origin` 核对目标，只有 Fork 失败时可用 `git push fork main` 单独重试。重新克隆不会继承双推配置。

## 1. 背景与架构概要

- **复习方式**：从每课的 `main` 出发，沿一次任务跟踪模型请求、工具执行、结果回传和循环终止，再看后续课程在哪一步增加了什么能力。
- **是什么**：基于开源 Python 教程与本地 Agent 项目「NamiAgent」（原基线 commit `13cdae0`），用纯 Java 21 标准库 + Jackson 3 逐课快照重写。
- **目录与技术边界**：
  - 原仓库 `lessons/lesson-01..11`、`docs/01..18-*.md`、`web/index.html` 原地保留不删改。
  - [lessons—java/](../../lessons—java/) 集中存放 11 个 Java 课程模块。根 `pom.xml` 直接列出各课子目录，课程通过 `../../pom.xml` 继承根配置。共享模块 `common/` 留在根目录。
  - 根 `pom.xml`（`com.namiagent:nami-agent-java`）继承 `spring-boot-starter-parent:4.2.0` 仅用于锁定 Jackson 3 与 JUnit 5 / AssertJ 版本，配置阿里云 Maven 镜像；所有子模块运行期零 Spring 容器。

## 2. 当前已建成模块

每课根目录的 `README.md` 从 `main` 介绍本课新增的调用路径、可跳过的文件、启动命令与验证练习。各课独立依赖 `common`，工具注册、权限、上下文和会话仍在各课。共享的 `com.namiagent.interaction` 负责第 2～11 课的终端读行、第 3～11 课的确认读答和网页失败恢复。只有第 2 课用 `LiveOutput` 把工具执行事件与流式回答关联起来。

| 模块 | 对应原课 | 形态与主入口 | 核心内容 | 测试数 |
|---|---|---|---|---|
| `launcher` | Java 本机课程目录 | `./nami` → `com.namiagent.launcher.Launcher` | 只依赖 `common`，一个 JVM 和一个本机 HTTP 入口，按需加载各课，管理目录锁、跨标签选课、会话及回收 | 18 |
| `common` | 基础底座 | 共享库（无 `main`） | `Env`（环境变量优先 + 向上查找 `.env`）、`Json`（Jackson 3 单例）、保留 DeepSeek `reasoning_content` 且省略 `null` 字段的消息/请求模型、`LlmClient` 接口与基于 JDK `HttpClient` 的 `OpenAiCompatibleClient`。可选共享 `StreamingClient` + `InspectorSession`，由独立包 `com.namiagent.inspector` 提供面板状态 `PanelSession` 和 `BrowserInput`。`CourseRuntime` 隔离受管配置，`CourseTools` 管理工作目录与外部进程。`Terminal`、`Confirmations`、`MessageRecovery`、`LiveOutput` 处理交互，`Json.requireNonEmptyString` 供非空字符串参数校验使用 | 68 |
| `l01-minimal-loop` | `lessons/lesson-01` | 无参网页或带参单次任务 `com.namiagent.lesson01.MinimalAgent` | 单文件最小 Agent 循环（`MAX_STEPS=20`）：`read_file`、`write_file`、`run_shell`（执行前逐条确认、60s 超时、临时文件重定向防管道死锁、保留末尾 4000 字）+ 工具报错转文本回传自愈 | 5 |
| `l02-tools` | `lessons/lesson-02` | 默认网页交互，可切回终端 `com.namiagent.lesson02.Agent` | `ToolRegistry` 保序注册 5 个工具、报错回传、输出限 8000 字符，`run_shell` 限时 30 秒。多轮共用消息。通过 `common` 中的 `StreamingClient` 和 `LiveOutput` 在终端模式显示单行进度和流式回答，将真实工具事件关联到当前请求 | 12 |
| `l03-permissions` | `lessons/lesson-03` | 本机终端或网页 `com.namiagent.lesson03.Agent` | 在第 2 课基础上加三关权限（`ToolRegistry` 原样沿用）：工作区锁定（`NAMI_WORKSPACE`，默认启动目录；`resolveInWorkspace` 逐段跟随符号链接，识别 `../` 穿越、外部软链接、软链接后的 `..`）+ `PermissionManager`（硬规则 → 风险分级与"本次会话一直允许"记忆 → 人工确认，`AskHandler` 可注入）+ 工具层双保险；`run_shell` 超时返回 `[超时]` 提示文本 | 18 |
| `l04-context` | `lessons/lesson-04` | 本机终端或网页 `com.namiagent.lesson04.Agent` | 第 3 课的权限/工具全部沿用，新增上下文三层治理与会话持久化：第 1 层 `truncateToolResult`（工具结果超 4000 字符保留头尾各 2000 + 中间省略说明）；第 2 层 `clearOldToolResults`（上轮真实 `prompt_tokens > 16000` 时把更早的 `tool` 消息 `content` 换成占位符，只改内容绝不删消息）；第 3 层 `compact`（`> 24000` 时仅在 user 消息边界切分旧对话、不带 `tools` 调模型生成摘要后重组为 `[system, 摘要 user, assistant 确认, ...最近两轮]`）；终端模式每步打印 `   [prompt_tokens=N]`；会话存 `NAMI_STATE_DIR`（默认 `~/.nami-agent`）下 `sessions/default.json`，启动时装载、每轮结束自动保存 | 29 |
| `l05-skills` | `lessons/lesson-05` | 本机终端或网页 `com.namiagent.lesson05.Agent` | 第 4 课全部沿用，新增技能机制：`SkillsManager` 扫描 `workspace/skills/*/SKILL.md`（手写 frontmatter 解析，缺 description 跳过），AGENTS.md 前 3000 字与技能摘要目录每次启动拼进 system prompt（`buildSystem`，摘要渐进披露）；`load_skill` 工具按需读正文（前缀 `[skill]`，同目录辅助文件有提示）；第 2 层清理跳过 `[skill]` 开头的工具结果；`write_file` 禁改 `workspace/skills/`（技能只读） | 34 |
| `l06-chat-apps` | `lessons/lesson-06` | 两个入口：本机 `com.namiagent.lesson06.AgentRunner`（默认）；Telegram `com.namiagent.lesson06.TelegramBot`（`-Dexec.mainClass` 切换，需 `TG_BOT_TOKEN`） | 核心重构：`Session`（messages+权限+工具表+promptTokens+persist）与无状态 `AgentRunner.run` 分离，预留 `ToolCallListener` 钩子（本机面板通过模型事件工作）；`ChatChannel` 接口 + `TelegramChannel`（getUpdates 长轮询+offset、sendMessage 4000 字分段、pending 积压）；`TelegramBot`：`TG_ALLOWED_USERS` 白名单（未配置拒绝启动）、`/reset`、聊天内限时 120s 确认（穿插消息进积压不丢）、异常回滚 messages 快照防半截 tool_calls | 37 |
| `l07-scheduler-heartbeat` | `lessons/lesson-07` | 同 l06 双入口：本机 `AgentRunner`（默认）与 `TelegramBot` | 第 6 课全部沿用，新增 `Scheduler`：时间规则 `every 30m` / `every 2h` / `daily 09:00`（最小间隔 5 分钟）；任务存 `STATE_DIR/tasks.json`（先写 .tmp 再原子替换，上限 20 个）；`markStarted` 从现在算下一次（停机不补跑）；无人值守只允许预授权 `fetch_url`/`write_file`（`run_shell` 严禁）；`runDueTasks` 在轮询间隙执行到期任务，心跳任务回 `HEARTBEAT_OK` 时静默；`Session` 注册 `schedule_task`/`list_tasks`/`cancel_task`；`TelegramBot` 加 `/tasks` 命令并把轮询缩到 10s | 42 |
| `l08-mcp` | `lessons/lesson-08` | 同 l07 双入口：本机 `AgentRunner`（默认）与 `TelegramBot` | 第 7 课全部沿用，新增纯标准库 stdio MCP 客户端：`McpServerConnection`（ProcessBuilder 拉子进程、stderr 丢弃、一行一条 JSON-RPC、ReentrantLock 保护、30s 读超时、initialize+listTools 分页+callTool、优雅关闭）；`McpManager`（读 `STATE_DIR/mcp.json`、工具注册为 `mcp__服务器__工具`、默认 CONFIRM 仅 `safe_tools` 点名 SAFE、坏服务器只打日志）；`DemoMcpServer`（now/word_count，可被真实拉起）；`Session` 构造时 `McpManager.attach`，两个 main 提前 `loadServers` | 48 |
| `l09-subagents` | `lessons/lesson-09` | 同 l08 双入口：本机 `AgentRunner`（默认）与 `TelegramBot` | 第 8 课全部沿用，新增子 Agent：`Session` 支持工具白名单/自定义 system/depth；`RunContext`（ThreadLocal）在 `run` 入口绑定运行四要素供 `delegate` 读取；`SubAgentTools` 注册 `delegate`（explore 只读/worker 可写、共用父确认回调）与 `delegate_parallel`（≤3 个只读子 Agent，虚拟线程并行、按序汇总）；`NEVER_FOR_SUB` 黑名单防套娃（MAX_DEPTH=1）；子 Agent 步数上限 15、结论截 3000 字 | 55 |
| `l10-planning` | `lessons/lesson-10` | 同 l09 双入口：本机 `AgentRunner`（支持 `/plan 任务`）与 `TelegramBot`（聊天里 `/plan`） | 第 9 课全部沿用，新增 `Planning`：`update_plan`（SAFE，校验步骤/状态/最多 1 个 in_progress，旧版计划在上下文中原地折叠成一句 `[plan] 这是旧版计划...`）；计划模式（`PermissionManager.mode` plan/normal）：plan 下非 SAFE 非 submit_plan 的工具在第 2 关直接硬拒绝（问都不问，"一直允许"也拦）；`submit_plan`（CONFIRM，renderCall 展示计划全文缩进）批准后切回 normal；子 Agent 继承父 mode 且 NEVER_FOR_SUB 加 submit_plan | 60 |
| `l11-memory` | `lessons/lesson-11` | 同 l10 双入口：本机 `AgentRunner`（默认）与 `TelegramBot` | 第 10 课全部沿用，新增 `Memory`：`MEMORY.md`（`STATE_DIR` 下，工作区外）会话启动时整份快照拼入 system prompt（会话中途新记的下个会话生效）；`remember`（CONFIRM，renderCall 原文展示动作/新旧条目；add/replace/remove，old 必须恰好唯一命中 1 条；单条压单行，总量 2000 字上限；`.tmp` 原子替换写盘）；`search_sessions`（SAFE，按会话文件 mtime 倒序，空格分词 AND 大小写不敏感，截 `-80~+160` 片段，最多 5 条）；子 Agent NEVER_FOR_SUB 加 remember；核心类均 public、`LlmClient`/`ToolCallListener`/`AskHandler` 三接口就绪供 nami-web 组合 | 70 |

### Java 统一入口

- 从仓库根执行 [`./nami`](../../nami)。Java 21 下用 Wrapper 和 `nami-launcher` profile 编译一次，打印本机随机链接并尝试打开系统浏览器。需 `API_KEY`，复用 `BASE_URL`、`MODEL`、`NAMI_INSPECTOR_PORT`。此入口固定使用网页。
- 选课时从 [Course](../../launcher/src/main/java/com/namiagent/launcher/Course.java) 取主类，[LessonSession](../../launcher/src/main/java/com/namiagent/launcher/LessonSession.java) 为每个新实例绑定运行环境，用独立类加载器和课程线程调用原 `main`，到 `InspectorSession.interact` 才就绪。最多 11 个会话，共用启动器 JVM 和 HTTP 端口。单课失败可重试，整个 JVM 崩溃会影响全部内存会话。
- 所有标签共享当前选择，只有空闲时可以切课。选择版本拦截旧操作，实例标识恢复阅读位置，各课独立维护交互版本和审批。
- 练习目录默认 `~/.nami-agent/launcher/work/lesson-XX`，状态目录默认 `~/.nami-agent/launcher/state/lesson-XX`。`NAMI_WORKSPACE` 和 `NAMI_STATE_DIR` 分别覆盖两个前缀 `~/.nami-agent`。不迁移单课数据。每个根目录分别加锁，拒绝目录重叠及自动加载路径中的软链接。
- 切回存活课程保留会话、权限与有界调用记录，同页还原固定详情、展开、滚动和草稿。第 1 课各题独立，刷新只恢复服务端现有状态和历史。关标签可重连。「退出全部」或 Ctrl+C 回收课程、附属进程及端口。重启时第 4～11 课按原规则恢复已保存的会话。

### Java 单课入口与共享实时面板

- 11 课本机入口都可通过 `NAMI_INSPECTOR=true` 在网页提问、确认操作、看实时回答。未配置时仅第 2 课默认开启。非空环境变量优先于 `.env`。`false`、非法开关或启动失败时回到终端。第 1 课带参、Telegram、定时任务的面板只读，沿用原输入和授权渠道。
- 终端只公布本机链接和必要诊断。网页 Enter 发送，Shift + Enter 换行。一次受理一个问题，工具、摘要、并发子任务及原保存步骤结束后才能继续。刷新和断线重连只恢复状态与历史。操作确认限时 120 秒，超时或中断拒绝。可记忆的授权只对原会话有效。
- [共享页面](../../common/src/main/resources/inspector/inspector.html) 的统一入口在桌面用两行显示导航、已启动课数和可展开的练习目录。问题和回答概览各预览最多 6 行，长回答可展开。前端继续订阅 SSE，不展示原始事件列表。
- 左侧按提问轮次正序分组，新轮追加在底部。组内调用和没有可靠轮次的独立请求均按发起顺序排列。可同时展开多轮，选择调用或展开 `messages`、`tools` 固定详情，点「跟随最新调用」恢复。切课保留阅读位置，审批只对应当前任务。
- 展示分组与历史保留单位独立。第 2 课按轮保留实际工具事件，其他课按请求保留，只有后续消息能确认关联时显示「已回传」。拒绝和错误也可能回传。并发请求按 `requestId` 分开。课程结果来自主循环。
- 仅监听 `127.0.0.1`，默认随机端口，可设 `NAMI_INSPECTOR_PORT`。每次启动生成新路径。持有交互链接可以提交任务和决定，请勿分享。面板仅在内存保留当前快照和近期调用，历史保留最近 10 个结束组、约 8 MiB，保护进行中的请求。关闭标签页可重连，空闲时点「退出课程」释放端口。

### 常用运行与验证命令

- 全量编译与单测（零 API 费用）用 `./mvnw verify`，当前共 496 个测试全绿。通常使用 `./nami` 选课，以下命令用于独立运行某一课。
- 浏览器回归单独运行。在 `common/src` 下执行 `python3 -m http.server 8000 --bind 127.0.0.1`，打开 [面板回归页](http://127.0.0.1:8000/test/browser/inspector.html) 查看结果。页面使用模拟事件，无需 API 密钥。
- 第 1 课无参网页每次提交都是独立任务。各课需在环境变量或仓库根目录的 `.env` 配置 `API_KEY`。
  `NAMI_INSPECTOR=true ./mvnw -pl :l01-minimal-loop -am compile exec:java`
- 第 1 课带参单次执行，终端确认和输出。
  `./mvnw -pl :l01-minimal-loop -am compile exec:java -Dexec.args="你的任务"`
- 第 2 课默认网页输入。设置 `NAMI_INSPECTOR=false` 可在终端逐段输出，在终端输入 `exit` 或 `quit` 退出。
  `./mvnw -pl :l02-tools -am compile exec:java`
- 第 3～11 课以下命令默认使用终端，在命令前加 `NAMI_INSPECTOR=true` 可切换至网页。
- 运行第 3 课（同样需要 `API_KEY`；工作区默认是启动目录，可用环境变量 `NAMI_WORKSPACE` 指定；需确认的操作会打印提示并等待输入 `y` / `n`，`write_file` 还可以答 `a`）：
  `./mvnw -pl :l03-permissions -am compile exec:java`
- 运行第 4 课（同样需要 `API_KEY`；`NAMI_WORKSPACE` / `NAMI_STATE_DIR` 同上；会话会持久化到 `NAMI_STATE_DIR`/sessions/default.json（默认 `~/.nami-agent`），重启程序后接着上次的对话继续，输入 `exit` 或 `quit` 退出）：
  `./mvnw -pl :l04-context -am compile exec:java`
- 运行第 5 课（同样需要 `API_KEY`；技能放工作区 `skills/<名字>/SKILL.md`、项目说明放工作区 `AGENTS.md`，system prompt 每次启动自动拼装；其余同第 4 课）：
  `./mvnw -pl :l05-skills -am compile exec:java`
- 运行第 6 课本机入口（同第 5 课，行为一致但内核已重构为 Session/AgentRunner）：
  `./mvnw -pl :l06-chat-apps -am compile exec:java`
- 运行第 6 课 Telegram 机器人（另需 `TG_BOT_TOKEN` 与 `TG_ALLOWED_USERS`（逗号分隔用户 ID，不配置直接拒绝启动））：
  `./mvnw -pl :l06-chat-apps -am compile exec:java -Dexec.mainClass=com.namiagent.lesson06.TelegramBot`
- 第 7 课入口与第 6 课完全相同，把 `-pl` 后的模块选择器换成 `:l07-scheduler-heartbeat`、`-Dexec.mainClass` 换成 `com.namiagent.lesson07.TelegramBot` 即可；定时任务经聊天里的 `schedule_task` 工具创建，`/tasks` 查看，任务文件在 `STATE_DIR/tasks.json`
- 第 8 课 MCP 接入：在 `STATE_DIR/mcp.json` 写 `{"servers": {"名字": {"command": "...", "args": [...], "safe_tools": ["工具名"]}}}`，启动日志会打 `[MCP] 名字：已接入 N 个工具`；未配置则行为与第 7 课完全一致。MCP 工具默认每次都要确认，`safe_tools` 里点名的只读工具直接放行
- 第 9 课子 Agent：模型可调 `delegate`（explore 只读 / worker 可写但每个危险操作照样过确认）与 `delegate_parallel`（最多 3 个只读并行）；子 Agent 有独立上下文，父只收最终结论
- 第 10 课计划模式：网页、终端或聊天输入 `/plan 任务` 进入只读调查模式，写操作被代码硬拦（用户说允许也不行），模型 `submit_plan` 提交计划需人工批准后才解锁；`update_plan` 随时记录分步进度
- 第 11 课记忆：`STATE_DIR/MEMORY.md`（工作区外）整份进 system prompt；`remember` 每条都要用户确认；`search_sessions` 搜历史会话原文

## 3. 已知注意事项

- **单模块运行必带 `-am compile`**：用 `-pl :l02-tools` 按模块名选课，省略冒号时需写完整相对路径 `-pl lessons—java/l02-tools`。子模块依赖 `common`，执行 `exec:java` 时不可省略 `-am compile`。
- **第 1、2 课尚无工作区路径沙箱**：与原版一致，`write_file` / `run_shell` 在第 3 课之前还没有工作区目录边界保护，真机实验请在专门的测试目录或安全任务下运行。
- **第 2 课的 `run_shell` 不再逐条确认**：对齐原版 `lesson-02`，第 1 课那种执行前 `y/n` 的人工确认被去掉了（第 3 课才建立正式的权限系统），模型要执行的命令会直接运行。
- **第 3 课起有工作区边界，但 shell 不是沙箱**：`read_file` / `write_file` / `list_dir` 被限制在工作区内（权限层与工具层双重拦截）；`run_shell` 只是固定在工作区目录启动并拦截 7 类危险命令（原版注释：这是安全带，不是边界），命令里的 `cd ..` 或绝对路径仍能碰到工作区外。使用终端模式时，需确认的操作在非交互终端（`System.console() == null`，如管道输入）一律自动拒绝。
- **工作目录就是启动 `./mvnw` 时所在的目录**：`exec:java` 不会切换目录，第 2 课的 `list_dir`（`.`）、相对路径和 `run_shell` 都相对它解析。想在别的目录做实验：第 3 课起直接设环境变量 `NAMI_WORKSPACE=<实验目录>`；第 2 课没有这个开关，只能从那个目录启动：
  `cd <实验目录> && <仓库路径>/mvnw -f <仓库路径>/pom.xml -pl :l02-tools -am compile exec:java`
  （`Env` 向上查找 `.env` 也是从当前目录开始的，这种启动方式读不到仓库根目录的 `.env`，需改用环境变量提供 `API_KEY`。）
- **隐私与密钥保护**：`.env` 与 `target/` 已由 `.gitignore` 排除；提交前务必扫描暂存区确保无 `sk-` 密钥或私人信息。
- **第 4 课的软/硬限是演示值**：`SOFT_LIMIT=16000` / `HARD_LIMIT=24000` 是原版注释里"方便你复现"的小值，实际按模型窗口比例设置；阈值判断用的是上一轮 API 返回的真实 `prompt_tokens`（存在 `TokenUsage` 盒子里跨轮共享，重启进程后从 0 重新积累）。
- **第 4 课的会话文件在工作区外**：状态目录默认 `~/.nami-agent`（`NAMI_STATE_DIR` 可覆盖），会话存在 `sessions/<name>.json`，Agent 的文件工具碰不到（设计如此，防误改）；真机跑过后可在该目录查看 pretty JSON。压缩摘要那一次模型调用不带 `tools`。

## 4. 学习范围与复习

- 本阶段目标是理解 Java 版 Agent 的运行流程和设计原因。第 12～18 篇产品分析与对比不在本阶段范围内。独立实现和生产环境设计能力未在本次考试中评估。
- 如需复习或重考，按[考生说明](../agent-exam/README.md)和[考官手册](../agent-exam/examiner.md)进行。每次只问一个问题，等用户回答再继续。聚焦 Agent 机制，不考语法、API 和配置，交卷后统一讲评。
- 可选后续：**`nami-web`**（阶段 4，浏览器双栏实时可视化 + `--demo` 剧本模式，规格在 `LESSON_SPECS.md` 的 `## [WEB]` 锚点）——用户尚未批准，未开工。
