# 变更记录

每次较大更改一条，最新的在最上面。什么算较大更改、条目怎么写，见仓库根目录的 [AGENTS.md](../../AGENTS.md)。

「Java 知识」一行里的 `#n` 指向跨项目共享记忆 `/Users/wuxue/project/dev-memory/USER.md`（详解在同目录的 `JAVA_DETAILS.md`）的 Java 知识台账。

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
