---
name: nami-migration
description: >-
  Authoritative Java 21 architecture spec and step-by-step SOP for migrating NamiAgent
  lessons (Stage 0 Maven setup, l01-minimal-loop through l11-memory, and nami-web).
  Activate ONLY when scaffolding modules, porting/rewriting a lesson, or handling
  "完成下一个" / "迁移第X课". Do NOT activate for general Q&A, reading/explaining existing
  code, or answering standalone Java questions.
---

# NamiAgent-java 课程迁移规范（仅迁移任务激活）

> **防上下文爆炸铁律**：
> 1. 本技能及 `references/` 下的架构文档**仅在执行「搭建 Maven 基建 / 迁移或重写某一课 / 开发 `nami-web` / 执行『完成下一个』」时加载**；普通问答、讲解已有代码、修小错时严禁读取。
> 2. 即使在迁移任务中，也**不要整份全读** `references/LESSON_SPECS.md`——用 `grep -n "^## \["` 定位当前要做的那一个模块锚点（如 `## [STAGE-0]`、`## [L01]`、`## [WEB]`），只按行号局部读取当前模块的那一小节！

## 一、架构总纲速览（红线不可违背）

1. **目录无损共存**：原仓库的 `lessons/lesson-01..11`（Python 参考原码）、`docs/01..18-*.md`（原教程）和 `web/index.html`（前端单页）**必须原样保留、严禁删改**。Java 课程 `l01-minimal-loop` 至 `l11-memory` 统一放在 `lessons—java/` 下。根 `pom.xml`、`common` 和规划中的 `nami-web` 位于仓库根目录。
2. **每课独立快照**：`l01` ~ `l11` 每课都是**完整可独立运行、可独立测试**的快照模块（除均依赖极薄的 `common` 外，**课程模块之间严禁互相依赖**，例如 `l04` 绝不能依赖 `l03`，应将上一课代码拷入新包 `com.namiagent.lesson04` 后增量演进，以便相邻两课直接 `diff`）。唯一跨课依赖是 `nami-web` 依赖 `l11-memory` + `common`。
3. **零重型框架**：
   - 运行期**严禁引入** Spring Boot 容器/Web、Lombok、第三方 OpenAI SDK、官方 MCP SDK、OkHttp 等。
   - **唯一允许的运行期第三方库**：Jackson 3（`tools.jackson.core:jackson-databind`）+ 可选 SLF4J/Logback（或纯标准输出，注意第 8 课 MCP 子进程日志必须走 `stderr`）。
   - HTTP 客户端用 JDK 21 `java.net.http.HttpClient`；第 8 课 MCP 用 `ProcessBuilder` + stdio 按行手写 JSON-RPC 2.0；`nami-web` 用 JDK 内置 `com.sun.net.httpserver.HttpServer` + 虚拟线程直推 SSE 并托管 `../web/index.html`。
4. **极薄 `common` 边界**：`common` 只放 `Env`（环境变量与 `.env` 读取）、`Json`（Jackson 3 单例）、支持 DeepSeek `reasoning_content` 原样往返的 `LlmClient` 接口及 HTTP 实现。工具注册表、权限、上下文压缩、Session 等 Agent 业务器官**严禁抽进 `common`**，必须在对应课程里逐课长出来。

详细接口签名、Maven 坐标、Jackson 3 避坑指南与 `nami-web` 三钩子/SSE 协议契约，**动手写代码前必读**：
- [references/ARCHITECTURE.md](references/ARCHITECTURE.md)

## 二、单课迁移 6 步标准流程（SOP）

每次只推进**一个阶段/一课**（除非使用者明确要求连做多步）：

1. **精准加载当前课规格与原码**：
   - 读 [references/ARCHITECTURE.md](references/ARCHITECTURE.md) 确认包名、依赖红线与接口契约。
   - 在 [references/LESSON_SPECS.md](references/LESSON_SPECS.md) 中检索当前目标锚点（如 `## [L03]`），**只局部读取该小节**（约 20~30 行）。
   - 通读原仓库 `lessons/lesson-0X/` 下的全部 `.py` 原码与 `tests/`（若有），逐项对齐输入输出、提示词文案、阈值常量与边界行为。
2. **中途取舍检查**：
   - 若发现原码有潜在 bug 需要决定修不修、或存在架构未覆盖的分歧，**立即停下**，先调用 `/Users/wuxue/project/dev-memory/scripts/notify-mail.sh "【NamiAgent-java】需要你确认：..." "..."` 发通知邮件，再在对话中向使用者提问确认，严禁自作主张。
3. **编码与模块登记**：
   - 创建子模块 `pom.xml` 并在根 `pom.xml` 的 `<modules>` 中登记。
   - Java 代码采用显式工具注册（如 `BuiltinTools.registerAll(registry)`），不搞隐式 `static {}` 副作用；从 `main` 入口顺着一条清晰调用链即可读懂全流程。
4. **双重验证（零成本单测 + 真机/演示验证）**：
   - 移植该课全部 `pytest` 用例为 JUnit 5 + AssertJ 测试（使用 `FakeLlmClient` / `FakeChannel`，不打真实网络），执行 `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./mvnw verify` 确保全仓库测试 100% 通过。
   - 若有命令行或 Web 入口且本机配了 `.env` / `API_KEY`（或 `--demo`），实跑一次验证（注意 Maven 单模块运行必带 `-am compile`，如 `./mvnw -pl :l02-tools -am compile exec:java`）。
5. **更新两层记忆与密钥扫描**：
   - 更新本项目 `docs/memory/PROJECT.md`（原地改写当前已建成模块表与现状）和 `docs/memory/CHANGELOG.md`（顶部追加一条）。
   - 对照 `/Users/wuxue/project/dev-memory/USER.md` 速查表做 Java 知识检查：台账没有的新概念，先按使用者偏好讲解（先整体后细节、顺着 `main` 调用链讲、用 TypeScript 类比不用 Python 类比），再同步写入共享 `USER.md` 速查表与 `JAVA_DETAILS.md`（例子统一标 `` `[NamiAgent-java]` ``）。
   - 提交前在暂存区扫描 `sk-` 等密钥格式，确认 `.gitignore` 已排除 `target/` 与 `.env`。
6. **按固定三段式汇报**：
   - `1. 新的 Java 知识`（是什么 / TypeScript 对应什么 / 本课代码哪里用到；若本课全为台账已有概念则简短点出复用了哪些 `#编号`） → `2. 改了什么与怎么验证的` → `3. 更新了哪些记忆文件`。
