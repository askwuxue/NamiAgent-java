# 变更记录

每次较大更改一条，最新的在最上面。什么算较大更改、条目怎么写，见仓库根目录的 [AGENTS.md](../../AGENTS.md)。

「Java 知识」一行里的 `#n` 指向跨项目共享记忆 `/Users/wuxue/project/dev-memory/USER.md`（详解在同目录的 `JAVA_DETAILS.md`）的 Java 知识台账。

## 2026-12-13 · 初始化协作规则、共享记忆对接与按需加载的 Java 迁移架构方案

- **类型**：架构设计与记忆初始化
- **提交**：（待提交）初始化 NamiAgent-java 协作规则与按需加载的课程迁移架构方案
- **变更**：
  - 新增 `AGENTS.md`：对接 `/Users/wuxue/project/dev-memory/` 共享记忆库，并设定迁移方案的「严格按需加载」路由边界（普通对话零加载，迁移任务强制遵守）
  - 新增 `.agents/skills/nami-migration/`（`SKILL.md` + `references/ARCHITECTURE.md` + `references/LESSON_SPECS.md`）：冻结 13 个 Maven 子模块坐标与包名、纯 JDK 21 + Jackson 3 极简技术红线、`reasoning_content` 往返契约、`nami-web` 三扩展口/SSE 协议，以及带 `[STAGE-0]`~`[WEB]` 局部读取锚点的逐课规格
  - 新增 `docs/memory/PROJECT.md` 与 `docs/memory/CHANGELOG.md`：记录当前基线与下一步起点
- **影响**：仅新增规则、技能与记忆文档，未改动原仓库任何教程与 Python 代码
- **Java 知识**：不涉及新台账条目
