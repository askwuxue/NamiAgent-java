# 变更记录

每次较大更改一条，最新的在最上面。什么算较大更改、条目怎么写，见仓库根目录的 [AGENTS.md](../../AGENTS.md)。

「Java 知识」一行里的 `#n` 指向跨项目共享记忆 `/Users/wuxue/project/dev-memory/USER.md`（详解在同目录的 `JAVA_DETAILS.md`）的 Java 知识台账。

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
